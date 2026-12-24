package jodoo.core.runtime;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Zero-dependency JDBC connection pool with bounded size, borrow timeout,
 * idle/lifetime eviction, validation and lifecycle metrics.
 * Borrowed connections are proxies whose {@code close()} returns them to the pool.
 */
public final class ConnectionPool implements AutoCloseable {
    @FunctionalInterface
    public interface ConnectionFactory {
        Connection create() throws SQLException;
    }

    private final ConnectionFactory factory;
    private final PoolConfig cfg;
    private final ConnectionValidator validator;
    private final ReentrantLock lock;
    private final Condition available;
    private final ArrayDeque<PoolEntry> idle = new ArrayDeque<>();
    private final Set<PoolEntry> active = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Thread evictor;

    private int creating;
    private int waiting;
    private boolean closed;
    private long borrowCount;
    private long returnCount;
    private long evictionCount;
    private long validationFailures;
    private long timeoutCount;
    private int maxActive;
    private long totalWaitNanos;

    public ConnectionPool(String url, String user, String password) {
        this(url, user, password, PoolConfig.defaults());
    }

    public ConnectionPool(String url, String user, String password, PoolConfig cfg) {
        this(() -> DriverManager.getConnection(url, user, password), cfg);
    }

    public ConnectionPool(ConnectionFactory factory, PoolConfig cfg) {
        this.factory = java.util.Objects.requireNonNull(factory, "factory");
        this.cfg = java.util.Objects.requireNonNull(cfg, "cfg");
        cfg.validate();
        this.validator = new ConnectionValidator(cfg);
        this.lock = new ReentrantLock(cfg.fair);
        this.available = lock.newCondition();
        fillMinIdle();
        this.evictor = cfg.evictionPeriodMs > 0 ? startEvictor() : null;
    }

    /** Borrows a connection, waiting up to {@link PoolConfig#borrowTimeoutMs}. */
    public Connection borrow() throws SQLException {
        long start = System.nanoTime();
        long deadline = start + cfg.borrowTimeoutMs * 1_000_000L;
        lock.lock();
        try {
            for (;;) {
                if (closed) throw new SQLException("connection pool is closed");
                PoolEntry pooled = idle.pollFirst();
                if (pooled != null) {
                    if (pooled.expiredLifetime(cfg.maxLifetimeMs, System.nanoTime())
                            || (cfg.testOnBorrow && !validate(pooled.conn))) {
                        destroyLocked(pooled);
                        continue;
                    }
                    activate(pooled, start);
                    return PooledConnection.wrap(pooled.conn,
                            () -> release(pooled, false), () -> markBroken(pooled));
                }
                if (totalLocked() < cfg.maxSize) {
                    creating++;
                    break;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    timeoutCount++;
                    throw new SQLException("timeout waiting for connection after "
                            + cfg.borrowTimeoutMs + "ms");
                }
                waiting++;
                try {
                    available.await(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("interrupted waiting for connection", e);
                } finally {
                    waiting--;
                }
            }
        } finally {
            lock.unlock();
        }

        Connection raw;
        try {
            raw = factory.create();
        } catch (SQLException | RuntimeException e) {
            lock.lock();
            try { creating--; available.signal(); } finally { lock.unlock(); }
            throw e;
        }
        lock.lock();
        try {
            creating--;
            if (closed) {
                closeQuietly(raw);
                available.signalAll();
                throw new SQLException("connection pool is closed");
            }
            PoolEntry fresh = new PoolEntry(raw, System.nanoTime());
            if (cfg.testOnBorrow && !validate(raw)) {
                closeQuietly(raw);
                available.signal();
                throw new SQLException("new connection failed validation");
            }
            activate(fresh, start);
            return PooledConnection.wrap(fresh.conn,
                    () -> release(fresh, false), () -> markBroken(fresh));
        } finally {
            lock.unlock();
        }
    }

    /** Returns a borrowed connection to the pool, or discards it when invalid. */
    void release(PoolEntry e, boolean broken) {
        lock.lock();
        try {
            if (!active.remove(e)) return;
            returnCount++;
            boolean autocommit = true;
            try {
                if (!e.conn.getAutoCommit()) e.conn.setAutoCommit(true);
            } catch (SQLException ex) {
                autocommit = false;
            }
            if (broken || e.broken || !autocommit || closed
                    || e.expiredLifetime(cfg.maxLifetimeMs, System.nanoTime())
                    || (cfg.testOnReturn && !validate(e.conn))) {
                destroyLocked(e);
            } else {
                e.borrowed = false;
                e.lastUsedAt = System.nanoTime();
                idle.addLast(e);
            }
            available.signal();
        } finally {
            lock.unlock();
        }
    }

    void markBroken(PoolEntry e) {
        lock.lock();
        try { e.broken = true; } finally { lock.unlock(); }
    }

    /** Evicts expired/invalid idle connections and replenishes minIdle. Returns evicted count. */
    public int evict() {
        int removed = 0;
        long now = System.nanoTime();
        lock.lock();
        try {
            Iterator<PoolEntry> it = idle.iterator();
            while (it.hasNext()) {
                PoolEntry e = it.next();
                if (e.expiredIdle(cfg.idleTimeoutMs, now)
                        || e.expiredLifetime(cfg.maxLifetimeMs, now)
                        || (cfg.testWhileIdle && !validate(e.conn))) {
                    it.remove();
                    destroyLocked(e);
                    removed++;
                }
            }
            available.signalAll();
        } finally {
            lock.unlock();
        }
        fillMinIdle();
        return removed;
    }

    public PoolStats getStats() {
        lock.lock();
        try {
            return new PoolStats(idle.size(), active.size(), creating, waiting, cfg.maxSize,
                    borrowCount, returnCount, evictionCount, validationFailures, timeoutCount,
                    maxActive, totalWaitNanos, closed);
        } finally { lock.unlock(); }
    }

    @Override
    public void close() {
        List<PoolEntry> toClose;
        lock.lock();
        try {
            if (closed) return;
            closed = true;
            toClose = new ArrayList<>(idle);
            idle.clear();
            available.signalAll();
        } finally { lock.unlock(); }
        for (PoolEntry e : toClose) closeQuietly(e.conn);
        if (evictor != null) evictor.interrupt();
    }

    private void activate(PoolEntry e, long borrowStart) {
        e.borrowed = true;
        e.lastUsedAt = System.nanoTime();
        active.add(e);
        borrowCount++;
        totalWaitNanos += System.nanoTime() - borrowStart;
        if (active.size() > maxActive) maxActive = active.size();
    }

    private int totalLocked() { return idle.size() + active.size() + creating; }

    private boolean validate(Connection c) {
        boolean ok = validator.isValid(c);
        if (!ok) validationFailures++;
        return ok;
    }

    private void destroyLocked(PoolEntry e) {
        closeQuietly(e.conn);
        evictionCount++;
    }

    private static void closeQuietly(Connection c) {
        try { c.close(); } catch (SQLException ignored) { }
    }

    private void fillMinIdle() {
        while (true) {
            lock.lock();
            try {
                if (closed || totalLocked() >= cfg.minIdle) return;
                creating++;
            } finally { lock.unlock(); }
            Connection raw;
            try {
                raw = factory.create();
            } catch (SQLException | RuntimeException e) {
                lock.lock();
                try { creating--; available.signal(); } finally { lock.unlock(); }
                return;
            }
            lock.lock();
            try {
                creating--;
                if (closed) {
                    closeQuietly(raw);
                    available.signalAll();
                    return;
                }
                if (cfg.testWhileIdle && !validate(raw)) {
                    closeQuietly(raw);
                    available.signal();
                    return;
                }
                idle.addLast(new PoolEntry(raw, System.nanoTime()));
                available.signal();
            } finally { lock.unlock(); }
        }
    }

    private Thread startEvictor() {
        Thread t = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try { Thread.sleep(cfg.evictionPeriodMs); }
                catch (InterruptedException e) { break; }
                try { evict(); } catch (RuntimeException ignored) { }
            }
        }, "jodoo-pool-evictor");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
