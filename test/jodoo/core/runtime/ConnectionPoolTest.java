package jodoo.core.runtime;

import jodoo.core.orm.Env;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.PoolStats;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicReference;

import static jodoo.core.test.Assert.eq;
import static jodoo.core.test.Assert.isFalse;
import static jodoo.core.test.Assert.isTrue;
import static jodoo.core.test.Assert.numEq;
import static jodoo.core.test.Assert.size;
import static jodoo.core.test.Assert.throwsOf;

public final class ConnectionPoolTest {
    private static String url(String name) { return FakeJdbc.PREFIX + name; }

    @Before
    public void reset() { FakeJdbc.resetAll(); }

    @Test("config rejects invalid bounds and timeouts")
    public void configValidation() {
        throwsOf(IllegalArgumentException.class, () -> PoolConfig.builder().minIdle(3).maxSize(2).build());
        throwsOf(IllegalArgumentException.class, () -> PoolConfig.builder().maxSize(0).build());
        throwsOf(IllegalArgumentException.class, () -> PoolConfig.builder().borrowTimeoutMs(-1).build());
        throwsOf(IllegalArgumentException.class, () -> PoolConfig.builder().idleTimeoutMs(100).maxLifetimeMs(50).build());
        throwsOf(IllegalArgumentException.class, () -> PoolConfig.builder().validationTimeoutSec(0).build());
        eq(PoolConfig.defaults().maxSize, 10);
    }

    @Test("DriverManager borrow reuses idle connections and closes proxy")
    public void borrowAndReuse() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("reuse"));
        try (ConnectionPool pool = new ConnectionPool(url("reuse"), "", "",
                PoolConfig.builder().minIdle(2).maxSize(2).evictionPeriodMs(0).build())) {
            eq(db.created.get(), 2);
            try (Connection c = pool.borrow()) {
                isFalse(c.isClosed());
                isTrue(c.isValid(1));
                isTrue(c.unwrap(Connection.class) != null);
            }
            PoolStats st = pool.getStats();
            eq(st.active, 0);
            eq(st.idle, 2);
            eq(st.borrowCount, 1L);
            eq(st.returnCount, 1L);
            eq(st.evictionCount, 0L);
            eq(db.created.get(), 2);
        }
        eq(db.closed.get(), 2);
        eq(db.active.get(), 0);
    }

    @Test("maxSize bounds borrows and timeout is counted")
    public void maxSizeAndTimeout() throws Exception {
        FakeJdbc.db(url("bound"));
        try (ConnectionPool pool = new ConnectionPool(url("bound"), "", "",
                PoolConfig.builder().minIdle(0).maxSize(2).borrowTimeoutMs(30).evictionPeriodMs(0).build())) {
            Connection c1 = pool.borrow();
            Connection c2 = pool.borrow();
            eq(pool.getStats().active, 2);
            throwsOf(SQLException.class, pool::borrow);
            eq(pool.getStats().timeoutCount, 1L);
            c1.close();
            try (Connection c3 = pool.borrow()) {
                isTrue(c3 != null);
                eq(pool.getStats().active, 2);
            }
            c2.close();
            eq(pool.getStats().active, 0);
        }
    }

    @Test("concurrent borrows never exceed maxSize")
    public void concurrentBorrow() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("concurrent"));
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        AtomicReference<Throwable> error = new AtomicReference<>();
        try (ConnectionPool pool = new ConnectionPool(url("concurrent"), "", "",
                PoolConfig.builder().minIdle(0).maxSize(3).borrowTimeoutMs(5000).evictionPeriodMs(0).build())) {
            List<Thread> workers = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Thread t = new Thread(() -> {
                    try {
                        barrier.await();
                        try (Connection c = pool.borrow()) {
                            isFalse(c.isClosed());
                            Thread.sleep(10);
                        }
                    } catch (Throwable e) { error.compareAndSet(null, e); }
                });
                workers.add(t);
                t.start();
            }
            for (Thread t : workers) t.join();
            isTrue("concurrent failure: " + error.get(), error.get() == null);
            PoolStats st = pool.getStats();
            eq(st.borrowCount, (long) threads);
            eq(st.returnCount, (long) threads);
            eq(st.active, 0);
            isTrue("maxActive <= maxSize", st.maxActive <= 3);
            isTrue("created <= maxSize", db.created.get() <= 3);
            isTrue("active <= maxSize", db.active.get() <= 3);
        }
        eq(db.active.get(), 0);
    }

    @Test("idleTimeout evicts stale idle connections and replenishes minIdle")
    public void idleEviction() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("idle"));
        try (ConnectionPool pool = new ConnectionPool(url("idle"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(1).idleTimeoutMs(1)
                        .maxLifetimeMs(60_000).evictionPeriodMs(0).build())) {
            eq(db.created.get(), 1);
            Thread.sleep(25);
            eq(pool.evict(), 1);
            eq(db.closed.get(), 1);
            eq(db.created.get(), 2);
            eq(pool.getStats().idle, 1);
            eq(pool.getStats().evictionCount, 1L);
        }
    }

    @Test("maxLifetime evicts aged connections even when recently used")
    public void maxLifetimeEviction() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("lifetime"));
        try (ConnectionPool pool = new ConnectionPool(url("lifetime"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(1).idleTimeoutMs(0)
                        .maxLifetimeMs(1).evictionPeriodMs(0).build())) {
            Thread.sleep(25);
            eq(pool.evict(), 1);
            eq(db.closed.get(), 1);
            eq(db.created.get(), 2);
        }
    }

    @Test("validationQuery rejects invalid connections and counts failures")
    public void validationQuery() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("valid"));
        try (ConnectionPool pool = new ConnectionPool(url("valid"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(1).validationQuery("SELECT 1")
                        .testOnBorrow(true).testWhileIdle(true).evictionPeriodMs(0).build())) {
            try (Connection c = pool.borrow()) { isTrue(c != null); }
            db.valid = false;
            throwsOf(SQLException.class, pool::borrow);
            PoolStats st = pool.getStats();
            isTrue("validationFailures > 0", st.validationFailures > 0);
            isTrue("evictionCount > 0", st.evictionCount > 0);
            db.valid = true;
            try (Connection c = pool.borrow()) { isTrue(c.isValid(1)); }
        }
    }

    @Test("fatal SQLState marks borrowed connection for eviction on return")
    public void brokenConnectionDiscarded() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("broken"));
        try (ConnectionPool pool = new ConnectionPool(url("broken"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(1).testOnBorrow(false)
                        .testWhileIdle(false).evictionPeriodMs(0).build())) {
            Connection c = pool.borrow();
            db.fatalMessage = "link failure";
            throwsOf(SQLException.class, () -> c.prepareStatement("SELECT 1"));
            db.fatalMessage = null;
            c.close();
            eq(pool.getStats().evictionCount, 1L);
            eq(db.closed.get(), 1);
            try (Connection next = pool.borrow()) { isTrue(next != null); }
            eq(db.created.get(), 2);
        }
    }

    @Test("close rejects new borrows and closes idle connections")
    public void closeSemantics() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("close"));
        ConnectionPool pool = new ConnectionPool(url("close"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(1).evictionPeriodMs(0).build());
        Connection borrowed = pool.borrow();
        pool.close();
        eq(db.closed.get(), 0); // no idle connections at close time
        isTrue(pool.getStats().closed);
        throwsOf(SQLException.class, pool::borrow);
        borrowed.close();
        eq(db.closed.get(), 1);
        eq(db.active.get(), 0);
    }

    @Test("stats snapshot reflects peak usage and average wait")
    public void statsSnapshot() throws Exception {
        FakeJdbc.db(url("stats"));
        try (ConnectionPool pool = new ConnectionPool(url("stats"), "", "",
                PoolConfig.builder().minIdle(0).maxSize(2).borrowTimeoutMs(50).evictionPeriodMs(0).build())) {
            try (Connection a = pool.borrow(); Connection b = pool.borrow()) {
                eq(pool.getStats().maxActive, 2);
                eq(pool.getStats().total, 2);
                eq(pool.getStats().waiting, 0);
            }
            PoolStats st = pool.getStats();
            eq(st.borrowCount, 2L);
            eq(st.returnCount, 2L);
            eq(st.maxSize, 2);
            isTrue(st.avgWaitMs() >= 0);
            isTrue(st.toString().contains("active=0"));
        }
    }

    @Test("JdbcStore supports Env CRUD, computed fields, queries and rollback")
    public void jdbcStoreWithEnv() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("orm"));
        try (ConnectionPool pool = new ConnectionPool(url("orm"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
            Env env = new Env(mgr.current(), store);
            int p = env.create("res.partner", Map.of("name", "Acme"));
            int o = env.create("sale.order", Map.of("name", "SO-1", "partner_id", p));
            int l = env.create("sale.order.line", Map.of("order_id", o, "qty", 2, "price", 3.5));
            numEq(env.read("sale.order", o, "amount_total"), 7.0);
            eq(store.ids("sale.order.line"), List.of(l));
            eq(env.search("sale.order", List.of(List.of("partner_id", "=", p))), List.of(o));
            eq(env.searchRead("sale.order", List.of(List.of("name", "=", "SO-1")), List.of("name")).size(), 1);

            throwsOf(IllegalArgumentException.class, () -> env.create("sale.order.line",
                    Map.of("order_id", o, "qty", -1, "price", 1.0)));
            eq(store.ids("sale.order.line"), List.of(l));

            Env boot = Env.bootstrap(mgr.current(), store);
            numEq(boot.read("sale.order", o, "amount_total"), 7.0);
            eq(boot.read("res.partner", p, "active"), true);

            env.unlink("sale.order", List.of(o));
            eq(store.get("sale.order", o), null);
            size(store.ids("sale.order.line"), 0);

            PoolStats st = pool.getStats();
            eq(st.active, 0);
            isTrue(st.total <= 4);
        }
        eq(db.active.get(), 0);
    }

    @Test("JdbcStore.getAll fetches many rows in one parameterised query")
    public void jdbcStoreBatchGet() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("batch"));
        try (ConnectionPool pool = new ConnectionPool(url("batch"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            List<Integer> ids = new ArrayList<>();
            for (int i = 1; i <= 20; i++) {
                store.put("res.partner", i, Map.of("id", i, "name", "P" + i));
                ids.add(i);
            }
            int before = db.calls().size();
            Map<Integer, Map<String, Object>> rows = store.getAll("res.partner", ids);
            eq(rows.size(), 20);
            eq(rows.get(7).get("name"), "P7");
            eq(db.calls().size() - before, 1);
            FakeJdbc.SqlCall call = db.calls().get(db.calls().size() - 1);
            isTrue(call.sql().contains("IN"));
            isTrue(call.binds(7));
            isTrue(call.binds("res.partner"));
        }
        eq(db.active.get(), 0);
    }

    @Test("background evictor removes expired idle connections")
    public void backgroundEvictor() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("evictor"));
        try (ConnectionPool pool = new ConnectionPool(url("evictor"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).idleTimeoutMs(1)
                        .evictionPeriodMs(10).testWhileIdle(true).build())) {
            long deadline = System.nanoTime() + 500_000_000L;
            while (pool.getStats().evictionCount == 0 && System.nanoTime() < deadline)
                Thread.sleep(5);
            isTrue("background eviction occurred", pool.getStats().evictionCount > 0);
            isTrue("expired connection closed", db.closed.get() > 0);
            isTrue("idle within maxSize", pool.getStats().idle <= 2);
        }
    }

    @Test("factory failure releases reserved capacity")
    public void factoryFailureRecovery() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db(url("factory"));
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        try (ConnectionPool pool = new ConnectionPool(() -> {
            if (attempts.getAndIncrement() < 2) throw new SQLException("transient failure", "08001");
            return java.sql.DriverManager.getConnection(url("factory"), "", "");
        }, PoolConfig.builder().minIdle(0).maxSize(1).borrowTimeoutMs(50)
                .testOnBorrow(false).evictionPeriodMs(0).build())) {
            throwsOf(SQLException.class, pool::borrow);
            throwsOf(SQLException.class, pool::borrow);
            eq(pool.getStats().creating, 0);
            try (Connection c = pool.borrow()) { isTrue(c.isValid(1)); }
            eq(pool.getStats().active, 0);
            eq(db.created.get(), 1);
        }
    }

    @Test("JdbcStore pushes equality domains to a parameterised field index")
    public void jdbcFieldIndexPushdown() throws Exception {
        String u = url("index");
        FakeJdbc.Database db = FakeJdbc.db(u);
        try (ConnectionPool pool = new ConnectionPool(u, "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            RegistryManager mgr = new RegistryManager(Fixtures.tinyModels());
            Env env = Env.bootstrap(mgr.current(), store);
            int a = env.create("t.item", Map.of("name", "Alpha", "qty", 1));
            int b = env.create("t.item", Map.of("name", "Beta", "qty", 2));

            int callsBefore = db.calls().size();
            eq(env.search("t.item", List.of(List.of("name", "=", "Alpha"))), List.of(a));
            eq(env.search("t.item", List.of(List.of("qty", "=", 2))), List.of(b));
            for (int i = callsBefore; i < db.calls().size(); i++) {
                String sql = db.calls().get(i).sql();
                isTrue("no full-table id scan: " + sql,
                        !sql.startsWith("SELECT id FROM jodoo_record WHERE model=? ORDER BY id"));
                if (sql.startsWith("SELECT id FROM jodoo_record WHERE model=?"))
                    isTrue("JSONB candidate lookup is parameterised",
                            sql.contains("data::jsonb") && !sql.contains("'Alpha'")
                                    && !sql.contains("'Beta'"));
            }

            env.write("t.item", List.of(a), Map.of("name", "Beta"));
            eq(env.search("t.item", List.of(List.of("name", "=", "Alpha"))), List.of());
            eq(env.search("t.item", List.of(List.of("name", "=", "Beta"))), List.of(a, b));
            throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
                env.write("t.item", List.of(b), Map.of("name", "Gamma"));
                throw new IllegalStateException("abort");
            }));
            eq(env.search("t.item", List.of(List.of("name", "=", "Beta"))), List.of(a, b));
            env.unlink("t.item", List.of(a));
            eq(env.search("t.item", List.of(List.of("name", "=", "Beta"))), List.of(b));

            // A new generation backfills declared fields without rescanning existing rows.
            Env boot = Env.bootstrap(mgr.current(), store);
            eq(boot.search("t.item", List.of(List.of("name", "=", "Beta"))), List.of(b));
        }
        eq(db.active.get(), 0);
    }

    @Test("JdbcStore rows survive pool close and reopen")
    public void jdbcStorePersistence() throws Exception {
        String u = url("persist");
        try (ConnectionPool pool = new ConnectionPool(u, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            store.put("t.note", 7, Map.of("id", 7, "title", "persisted"));
            eq(store.nextId("t.note"), 8);
        }
        try (ConnectionPool pool = new ConnectionPool(u, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            eq(store.get("t.note", 7).get("title"), "persisted");
            eq(store.ids("t.note"), List.of(7));
            eq(store.nextId("t.note"), 9);
        }
    }

    @Test("JdbcStore binds one JDBC transaction to the Env undo boundary with cross-connection isolation")
    public void jdbcTransactionIsolationWithEnv() throws Exception {
        String u = url("tx-isolation");
        FakeJdbc.Database db = FakeJdbc.db(u);
        try (ConnectionPool pool = new ConnectionPool(u, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            Env env = new Env(new RegistryManager(Fixtures.baseModels()).current(), store);
            int base = env.create("res.partner", Map.of("name", "Base"));

            throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
                env.create("res.partner", Map.of("name", "Pending"));
                eq("own transaction sees pending row", store.ids("res.partner"), List.of(base, base + 1));
                try (Connection other = pool.borrow();
                     PreparedStatement ps = other.prepareStatement(
                             "SELECT id FROM jodoo_record WHERE model=? ORDER BY id")) {
                    ps.setString(1, "res.partner");
                    try (ResultSet rs = ps.executeQuery()) {
                        isTrue("another connection sees the committed base row", rs.next());
                        eq(rs.getInt(1), base);
                        isFalse("another connection cannot see uncommitted rows", rs.next());
                    }
                }
                throw new IllegalStateException("abort");
            }));
            eq("undo boundary rolls back JDBC writes", store.ids("res.partner"), List.of(base));
            eq(db.rollbacks.get(), 1);
            eq(pool.getStats().active, 0);

            int commitsBefore = db.commits();
            int committed = env.inTransaction(() -> env.inTransaction(() ->
                    env.create("res.partner", Map.of("name", "Committed"))));
            eq("nested inTransaction commits once at outermost depth", db.commits(), commitsBefore + 1);
            eq(store.ids("res.partner"), List.of(base, committed));
            eq(pool.getStats().active, 0);
            isTrue("pinned connection is returned to the pool with autoCommit restored",
                    db.created.get() <= 3);

            throwsOf(IllegalArgumentException.class, () -> env.inTransaction(() -> {
                Fixtures.partner(env, "Doomed");
                env.create("sale.order.line", Map.of("order_id", 9999, "qty", -1, "price", 1.0));
                return null;
            }));
            eq("constraint failure rolls back every JDBC write", db.rollbacks.get(), 2);
            eq(store.ids("res.partner"), List.of(base, committed));
            eq(pool.getStats().active, 0);

            db.fatalMessage = "connection reset";
            throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
                Fixtures.partner(env, "Broken");
                return null;
            }));
            db.fatalMessage = null;
            int recovered = Fixtures.partner(env, "Recovered");
            isTrue("broken transaction connection is evicted on return",
                    pool.getStats().evictionCount >= 1);
            eq(env.read("res.partner", recovered, "name"), "Recovered");
            eq(pool.getStats().active, 0);
        }
        eq(db.active.get(), 0);
    }

    @Test("JdbcStore batches cascade candidate lookups across multi-id unlink")
    public void jdbcBatchedCascadeLookup() throws Exception {
        String u = url("batch-cascade");
        FakeJdbc.Database db = FakeJdbc.db(u);
        try (ConnectionPool pool = new ConnectionPool(u, "", "",
                PoolConfig.builder().minIdle(1).maxSize(3).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
            Env env = Env.bootstrap(mgr.current(), store);
            int partner = env.create("res.partner", Map.of("name", "Acme"));
            List<Integer> orders = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                int order = env.create("sale.order", Map.of("name", "SO-" + i, "partner_id", partner));
                orders.add(order);
                env.create("sale.order.line", Map.of("order_id", order, "qty", 1, "price", 2.0));
                env.create("sale.order.line", Map.of("order_id", order, "qty", 2, "price", 3.0));
            }
            db.calls().clear();
            env.unlink("sale.order", orders);
            long candidateQueries = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT id FROM jodoo_record WHERE model=? AND ("))
                    .count();
            isTrue("cascade lookups are batched across ids: " + candidateQueries,
                    candidateQueries <= 2);
            size(store.ids("sale.order"), 0);
            size(store.ids("sale.order.line"), 0);
            eq(store.ids("res.partner"), List.of(partner));

            int keep = env.create("res.partner", Map.of("name", "Keep"));
            int order = env.create("sale.order", Map.of("name", "SO-R", "partner_id", keep));
            env.create("sale.order.line", Map.of("order_id", order, "qty", 1, "price", 1.0));
            throwsOf(IllegalArgumentException.class, () -> env.inTransaction(() -> {
                env.unlink("res.partner", List.of(partner, keep));
                env.create("sale.order.line", Map.of("order_id", 9999, "qty", -1, "price", 1.0));
                return null;
            }));
            eq("batched cascade rollback restores both partners", store.ids("res.partner"),
                    List.of(partner, keep));
            eq("set-null cascade is undone on rollback", env.read("sale.order", order, "partner_id"),
                    keep);
            size(store.ids("sale.order.line"), 1);
        }
        eq(db.active.get(), 0);
    }
}
