package jodoo.core.runtime;

import jodoo.core.store.ConnectionPool;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * PostgreSQL {@code LISTEN}/{@code NOTIFY} wakeup channel for cross-VM registry sync.
 *
 * <p>Uses only standard JDBC types at compile time; the PostgreSQL JDBC driver is
 * loaded reflectively at runtime to drain {@code PGConnection.getNotifications()}.
 * Each notification payload is a small {@code "<generation>:<node>"} hint; the full
 * declarative snapshot is always read from {@link RegistryJournal}. A dedicated
 * listener connection holds {@code LISTEN <channel>}; publish uses a short-lived
 * connection executing {@code SELECT pg_notify(?, ?)}.</p>
 *
 * <p>The listener polls its connection every {@code notifyPollMillis} to flush
 * incoming notifications and reconnects with bounded exponential backoff on
 * connection failure. The periodic {@link RegistrySync} poll remains the safety
 * net for lost or missed notifications.</p>
 */
public final class PgRegistrySignal implements RegistrySignal {
    public static final String DEFAULT_CHANNEL = "jodoo_registry";
    public static final long DEFAULT_POLL_MILLIS = 100L;

    /** Extracts raw NOTIFY payload strings from a JDBC connection. */
    @FunctionalInterface
    public interface NotificationReader {
        List<String> read(Connection connection) throws Exception;
    }

    private final ConnectionPool.ConnectionFactory factory;
    private final String channel;
    private final long pollMillis;
    private final NotificationReader reader;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicLong received = new AtomicLong();
    private final AtomicLong published = new AtomicLong();
    private volatile String lastError;
    private volatile Connection listenConn;

    public PgRegistrySignal(ConnectionPool.ConnectionFactory factory) {
        this(factory, DEFAULT_CHANNEL, DEFAULT_POLL_MILLIS);
    }

    public PgRegistrySignal(ConnectionPool.ConnectionFactory factory, String channel, long pollMillis) {
        this(factory, channel, pollMillis, PgRegistrySignal::readPgNotifications);
    }

    /** Injectable reader for driver-free tests or alternative PostgreSQL adapters. */
    public PgRegistrySignal(ConnectionPool.ConnectionFactory factory, String channel,
                            long pollMillis, NotificationReader reader) {
        if (factory == null || reader == null)
            throw new IllegalArgumentException("factory and reader are required");
        if (channel == null || !channel.matches("[a-z_][a-z0-9_]{0,62}"))
            throw new IllegalArgumentException("invalid PostgreSQL notify channel: " + channel);
        if (pollMillis < 10 || pollMillis > 5000)
            throw new IllegalArgumentException("invalid notify poll interval: " + pollMillis);
        this.factory = factory;
        this.channel = channel;
        this.pollMillis = pollMillis;
        this.reader = reader;
    }

    @Override public String channel() { return channel; }
    @Override public String mode() { return "pg_notify"; }

    @Override
    public void publish(long generation, String node) {
        jodoo.core.integration.Neutralization.assertEgressAllowedConfig("registry.signal");
        String payload = generation + ":" + (node == null ? "" : node);
        try (Connection c = factory.create();
             PreparedStatement ps = c.prepareStatement("SELECT pg_notify(?, ?)")) {
            ps.setString(1, channel);
            ps.setString(2, payload);
            ps.execute();
            published.incrementAndGet();
            lastError = null;
        } catch (Exception e) {
            lastError = "publish: " + e.getMessage();
            throw new IllegalStateException("pg_notify failed on channel " + channel, e);
        }
    }

    @Override
    public synchronized void listen(Consumer<Notification> listener) {
        Objects.requireNonNull(listener, "listener");
        if (running.get()) return;
        Connection c = openListeningConnection();
        running.set(true);
        listenConn = c;
        Thread t = new Thread(() -> loop(c, listener), "jodoo-registry-notify");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public synchronized void close() {
        running.set(false);
        Connection c = listenConn;
        listenConn = null;
        closeQuietly(c);
    }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode());
        out.put("channel", channel);
        out.put("push", true);
        out.put("listening", running.get());
        out.put("pollMillis", pollMillis);
        out.put("published", published.get());
        out.put("received", received.get());
        out.put("lastError", lastError);
        return out;
    }

    private void loop(Connection initial, Consumer<Notification> listener) {
        Connection c = initial;
        while (running.get()) {
            try {
                try (Statement st = c.createStatement()) { st.execute("SELECT 1"); }
                for (String payload : reader.read(c)) {
                    Notification n = parse(payload);
                    if (n != null) {
                        received.incrementAndGet();
                        listener.accept(n);
                    }
                }
                lastError = null;
            } catch (Exception e) {
                lastError = String.valueOf(e.getMessage());
                closeQuietly(c);
                c = null;
                long backoff = 500L;
                while (running.get() && c == null) {
                    if (!sleep(backoff)) return;
                    if (!running.get()) break;
                    try {
                        c = openListeningConnection();
                        listenConn = c;
                    } catch (Exception re) {
                        lastError = String.valueOf(re.getMessage());
                        closeQuietly(c);
                        c = null;
                        backoff = Math.min(backoff * 2, 5000L);
                    }
                }
                if (c == null) return;
            }
            if (!sleep(pollMillis)) return;
        }
        closeQuietly(c);
    }

    private Connection openListeningConnection() {
        try {
            Connection c = factory.create();
            c.setAutoCommit(true);
            try (Statement st = c.createStatement()) { st.execute("LISTEN " + channel); }
            return c;
        } catch (SQLException e) {
            throw new IllegalStateException("LISTEN " + channel + " failed", e);
        }
    }

    private static boolean sleep(long millis) {
        try { Thread.sleep(millis); return true; }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    private static void closeQuietly(Connection c) {
        if (c == null) return;
        try { c.close(); }
        catch (Exception ignored) {}
    }

    /** Parses a wakeup hint; malformed payloads are ignored because polling is authoritative. */
    public static Notification parse(String payload) {
        if (payload == null) return null;
        int colon = payload.indexOf(':');
        if (colon <= 0) return null;
        try {
            long generation = Long.parseLong(payload.substring(0, colon));
            if (generation < 1) return null;
            return new Notification(generation, payload.substring(colon + 1), System.currentTimeMillis());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Reflective drain of {@code org.postgresql.PGConnection#getNotifications()}. */
    static List<String> readPgNotifications(Connection c) throws Exception {
        Class<?> pg = Class.forName("org.postgresql.PGConnection");
        Object unwrapped = c.unwrap(pg);
        Object array = pg.getMethod("getNotifications").invoke(unwrapped);
        int len = Array.getLength(array);
        List<String> out = new ArrayList<>(len);
        for (int i = 0; i < len; i++) {
            Object n = Array.get(array, i);
            out.add(parameterOf(n));
        }
        return out;
    }

    private static String parameterOf(Object n) throws Exception {
        try { return (String) n.getClass().getMethod("getParameter").invoke(n); }
        catch (NoSuchMethodException e) {
            Field field = n.getClass().getField("parameter");
            return (String) field.get(n);
        }
    }
}
