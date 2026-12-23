package jodoo.core.runtime;

import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.test.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Unit coverage for PostgreSQL LISTEN/NOTIFY wakeup signaling and its configuration. */
public class PgRegistrySignalTest {
    private static final class FakeJdbc {
        final List<String> statements = new CopyOnWriteArrayList<>();
        final List<String[]> notifyCalls = new CopyOnWriteArrayList<>();
        final AtomicInteger closes = new AtomicInteger();

        Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setAutoCommit": return null;
                            case "createStatement": return statement();
                            case "prepareStatement": return prepared((String) args[0]);
                            case "close": closes.incrementAndGet(); return null;
                            default: return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                        }
                    });
        }

        private Statement statement() {
            return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(),
                    new Class<?>[]{Statement.class}, (proxy, method, args) -> {
                        if ("execute".equals(method.getName())) statements.add((String) args[0]);
                        return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                    });
        }

        private PreparedStatement prepared(String sql) {
            String[] call = new String[2];
            return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "setString":
                                call[((Integer) args[0]) - 1] = (String) args[1];
                                return null;
                            case "execute":
                                statements.add(sql);
                                notifyCalls.add(call);
                                return Boolean.TRUE;
                            default:
                                return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
                        }
                    });
        }
    }

    @Test("Notify payloads parse only well-formed generation hints")
    public void parsePayloads() {
        PgRegistrySignal.Notification n = PgRegistrySignal.parse("7:vm-a");
        notNull(n);
        eq(n.generation(), 7L);
        eq(n.node(), "vm-a");
        isTrue(n.timestamp() > 0);
        isNull(PgRegistrySignal.parse(null));
        isNull(PgRegistrySignal.parse("no-colon"));
        isNull(PgRegistrySignal.parse("0:vm-a"));
        isNull(PgRegistrySignal.parse("abc:vm-a"));
        isNull(PgRegistrySignal.parse(":vm-a"));
    }

    @Test("Channel and notify poll interval are strictly validated")
    public void signalValidation() {
        FakeJdbc jdbc = new FakeJdbc();
        throwsOf(IllegalArgumentException.class, () -> new PgRegistrySignal(jdbc::connection, "Bad-Channel", 100));
        throwsOf(IllegalArgumentException.class, () -> new PgRegistrySignal(jdbc::connection, "ok", 9));
        throwsOf(IllegalArgumentException.class, () -> new PgRegistrySignal(jdbc::connection, "ok", 5001));
        PgRegistrySignal signal = new PgRegistrySignal(jdbc::connection);
        eq(signal.mode(), "pg_notify");
        eq(signal.channel(), PgRegistrySignal.DEFAULT_CHANNEL);
        isTrue(signal.push());
        eq(signal.stats().get("mode"), "pg_notify");
    }

    @Test("Publish executes pg_notify with the configured channel and generation payload")
    public void publishUsesPgNotify() {
        FakeJdbc jdbc = new FakeJdbc();
        PgRegistrySignal signal = new PgRegistrySignal(jdbc::connection, "vm_registry", 50);
        signal.publish(4, "node-a");
        eq(jdbc.statements.size(), 1);
        eq(jdbc.statements.get(0), "SELECT pg_notify(?, ?)");
        eq(jdbc.notifyCalls.size(), 1);
        eq(jdbc.notifyCalls.get(0)[0], "vm_registry");
        eq(jdbc.notifyCalls.get(0)[1], "4:node-a");
        numEq(signal.stats().get("published"), 1);
    }

    @Test("Listen issues LISTEN, drains payloads through the reader and stops cleanly on close")
    public void listenDrainsAndCloses() throws Exception {
        FakeJdbc jdbc = new FakeJdbc();
        CountDownLatch got = new CountDownLatch(2);
        List<String> delivered = new CopyOnWriteArrayList<>();
        AtomicInteger reads = new AtomicInteger();
        PgRegistrySignal signal = new PgRegistrySignal(jdbc::connection, "vm_registry", 20,
                c -> reads.getAndIncrement() == 0
                        ? List.of("2:node-a", "bad-payload", "3:node-b") : List.of());
        signal.listen(n -> {
            delivered.add(n.generation() + ":" + n.node());
            got.countDown();
        });
        try {
            isTrue(got.await(3, TimeUnit.SECONDS));
            eq(delivered.size(), 2);
            isTrue(jdbc.statements.contains("LISTEN vm_registry"));
            isTrue(jdbc.statements.contains("SELECT 1"));
            eq(signal.stats().get("listening"), true);
            numEq(signal.stats().get("received"), 2);
        } finally {
            signal.close();
        }
        eq(signal.stats().get("listening"), false);
        isTrue(jdbc.closes.get() >= 1);
    }

    @Test("RegistrySyncConfig validates notify mode, channel and interval with toBuilder copy")
    public void notifyConfigBuilder() {
        RegistrySyncConfig cfg = RegistrySyncConfig.builder()
                .notifyMode("pg_notify").notifyChannel("vm_registry").notifyPollMillis(80).build();
        eq(cfg.notifyMode(), RegistrySyncConfig.NotifyMode.PG_NOTIFY);
        eq(cfg.notifyChannel(), "vm_registry");
        numEq(cfg.notifyPollMillis(), 80);
        eq(cfg.toBuilder().notifyMode("poll").build().notifyMode(), RegistrySyncConfig.NotifyMode.POLL);
        throwsOf(IllegalArgumentException.class, () -> RegistrySyncConfig.builder().notifyMode("kafka").build());
        throwsOf(IllegalArgumentException.class, () -> RegistrySyncConfig.builder().notifyChannel("Bad-Name").build());
        throwsOf(IllegalArgumentException.class, () -> RegistrySyncConfig.builder().notifyPollMillis(9).build());
        Map<String, Object> pollStats = new PollRegistrySignal().stats();
        eq(pollStats.get("mode"), "poll");
        eq(pollStats.get("push"), false);
    }
}
