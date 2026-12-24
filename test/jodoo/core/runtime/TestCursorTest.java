package jodoo.core.runtime;

import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.Cursor;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.Json;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** R16 test-scoped connection pool and TestCursor savepoint/rollback semantics. */
public final class TestCursorTest {
    private static final String INSERT =
            "INSERT INTO jodoo_record (model, id, data) VALUES (?, ?, ?)";
    private static final String SELECT =
            "SELECT model, id, data FROM jodoo_record WHERE model=?";

    @Test("TestCursor pins one connection, rolls back nested savepoints and the outer transaction without leaking rows")
    public void nestedSavepointsAndOuterTeardownRollback() throws Exception {
        ConnectionPool pool = TestPool.fake("test-cursor-rollback");
        JdbcStore store = new JdbcStore(pool);
        Env env = new Env(new RegistryManager(Fixtures.baseModels()).current(), store);
        int seeded = env.create("res.partner", Map.of("name", "Seeded"));
        eq(pool.getStats().active, 0);

        try (TestCursor cr = TestPool.cursor(pool, store)) {
            eq(pool.getStats().active, 1);
            eq(cr.execute(INSERT, "res.partner", 100,
                    Json.stringify(Map.of("name", "Outer"))), 1);
            eq(cr.execute(SELECT, "res.partner"), 2);
            throwsOf(IllegalStateException.class, () -> cr.autocommit(false));
            try (TestCursor.Savepoint sp = cr.savepoint()) {
                eq(cr.execute(INSERT, "res.partner", 101,
                        Json.stringify(Map.of("name", "Inner"))), 1);
                eq(cr.execute(SELECT, "res.partner"), 3);
                sp.rollback();
            }
            eq(cr.execute(SELECT, "res.partner"), 2);
            List<Map<String, Object>> rows = cr.dictfetchall();
            isTrue(rows.stream().anyMatch(r -> "100".equals(r.get("id"))));
            isTrue(rows.stream().noneMatch(r -> "101".equals(r.get("id"))));
        }
        eq(pool.getStats().active, 0);
        eq(store.ids("res.partner"), List.of(seeded));
        isTrue(FakeJdbc.db(FakeJdbc.url("test-cursor-rollback")).rollbacks() >= 1);

        // A consecutive test cursor sees no rows from the previous test.
        try (TestCursor next = TestPool.cursor(pool, store)) {
            eq(next.execute(SELECT, "res.partner"), 1);
            eq(next.fetchone().get(1), String.valueOf(seeded));
        }
        pool.close();
    }

    @Test("TestPool works with Env.inTransaction and invalidates the JdbcStore cache on direct writes")
    public void envTransactionAndCacheInvalidation() throws Exception {
        ConnectionPool pool = TestPool.fake("test-cursor-env");
        JdbcStore store = new JdbcStore(pool);
        Env env = new Env(new RegistryManager(Fixtures.baseModels()).current(), store);
        int id = env.create("res.partner", Map.of("name", "Before"));
        eq(env.read("res.partner", id, "name"), "Before");

        env.inTransaction(() -> {
            try (Cursor cr = env.cr()) {
                eq(cr.execute(SELECT, "res.partner"), 1);
            }
            return true;
        });

        AtomicInteger invalidations = new AtomicInteger();
        try (TestCursor cr = TestCursor.pin(pool, invalidations::incrementAndGet)) {
            eq(cr.execute("UPDATE jodoo_record SET data=? WHERE model=? AND id=?",
                    Json.stringify(Map.of("name", "After", "active", true, "vip", false)),
                    "res.partner", id), 1);
            eq(invalidations.get(), 1);
            cr.rollback();
            eq(cr.execute(SELECT, "res.partner"), 1);
        }
        eq(env.read("res.partner", id, "name"), "Before");
        pool.close();
    }
}
