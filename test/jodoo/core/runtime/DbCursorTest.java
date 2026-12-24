package jodoo.core.runtime;

import jodoo.core.meta.RegistryManager;
import jodoo.core.meta.CallContext;
import jodoo.core.orm.Env;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.Cursor;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.Json;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.PoolStats;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Odoo-style sql_db.Cursor contract over the pooled JDBC store. */
public final class DbCursorTest {
    private record Rig(FakeJdbc.Database db, ConnectionPool pool, JdbcStore store, Env env) {}

    private static Rig rig(String name) {
        FakeJdbc.resetAll();
        String url = FakeJdbc.url(name);
        ConnectionPool pool = new ConnectionPool(url, "sa", "",
                new PoolConfig.Builder().minIdle(0).testWhileIdle(false).build());
        JdbcStore store = new JdbcStore(pool);
        Env env = new Env(new RegistryManager(Fixtures.baseModels()).current(), store);
        return new Rig(FakeJdbc.db(url), pool, store, env);
    }

    @Test("Cursor executes parameterized queries, fetches rows and formats mogrify literals without executing")
    public void cursorExecuteFetchAndMogrify() throws Exception {
        Rig r = rig("cursor-fetch");
        int a = r.env().create("res.partner", Map.of("name", "A"));
        int b = r.env().create("res.partner", Map.of("name", "B"));
        String sql = "SELECT model, id, data FROM jodoo_record WHERE model=?";
        Cursor used;
        try (Cursor cr = r.env().cr()) {
            used = cr;
            notNull(cr);
            eq(cr.execute(sql, "res.partner"), 2);
            eq(cr.rowcount(), 2);
            List<Object> first = cr.fetchone();
            eq(first.get(0), "res.partner");
            eq(first.get(1), String.valueOf(a));
            size(cr.fetchall(), 1);
            isNull(cr.fetchone());

            eq(cr.execute(sql, "res.partner"), 2);
            List<Map<String, Object>> dicts = cr.dictfetchall();
            size(dicts, 2);
            isTrue(dicts.get(0).containsKey("model") && dicts.get(0).containsKey("id")
                    && dicts.get(0).containsKey("data"));
            isTrue(dicts.get(1).get("data").toString().contains("B"));
            eq(String.valueOf(dicts.get(1).get("id")), String.valueOf(b));

            int callsBeforeMogrify = r.db().calls().size();
            String literal = "res'); DROP TABLE jodoo_record; --";
            String mogrified = cr.mogrify(sql, literal);
            isTrue(mogrified.contains("'res''); DROP TABLE jodoo_record; --'"));
            eq(r.db().calls().size(), callsBeforeMogrify);
            isTrue(cr.autocommit());
        }
        PoolStats stats = r.pool().getStats();
        eq(stats.active, 0);
        isTrue(stats.returnCount >= 1);
        Throwable closed = throwsOf(IllegalStateException.class, used::fetchone);
        isTrue(closed.getMessage().contains("cursor is closed"));
        r.pool().close();
    }

    @Test("Cursor rejects stacked statements, comments and parameter mismatches and evicts fatal connections")
    public void cursorRejectsInjectionAndEvictsFatalConnection() throws Exception {
        Rig r = rig("cursor-injection");
        throwsOf(IllegalArgumentException.class,
                () -> Cursor.validate("SELECT 1; DROP TABLE jodoo_record", 0));
        throwsOf(IllegalArgumentException.class,
                () -> Cursor.validate("SELECT 1 -- comment", 0));
        throwsOf(IllegalArgumentException.class,
                () -> Cursor.validate("/* hint */ SELECT 1", 0));
        throwsOf(IllegalArgumentException.class,
                () -> Cursor.validate("DROP TABLE jodoo_record", 0));
        throwsOf(IllegalArgumentException.class,
                () -> Cursor.validate("SELECT model FROM jodoo_record WHERE model=?", 0));
        long evictions = r.pool().getStats().evictionCount;
        try (Cursor cr = r.env().cr()) {
            String mogrified = cr.mogrify("UPDATE jodoo_record SET data=? WHERE model=?",
                    "'; DELETE FROM jodoo_record; --", "res.partner");
            isTrue(mogrified.contains("'''; DELETE FROM jodoo_record; --'"));
            r.db().fatalMessage = "connection reset by peer";
            Throwable fatal = throwsOf(SQLException.class, () -> cr.execute("SELECT 1"));
            eq(fatal instanceof SQLException se ? se.getSQLState() : null, "08006");
        }
        isTrue(r.pool().getStats().evictionCount > evictions);
        r.pool().close();
    }

    @Test("Cursor direct writes invalidate the JDBC read cache and Env-bound cursors keep transaction boundaries")
    public void cursorDirectWriteInvalidatesCache() throws Exception {
        Rig r = rig("cursor-cache");
        int id = r.env().create("res.partner", Map.of("name", "Before"));
        eq(r.env().read("res.partner", id, "name"), "Before");
        try (Cursor cr = r.env().cr()) {
            eq(cr.execute("UPDATE jodoo_record SET data=? WHERE model=? AND id=?",
                    Json.stringify(Map.of("name", "After", "active", true, "vip", false)),
                    "res.partner", id), 1);
        }
        eq(r.env().read("res.partner", id, "name"), "After");
        eq(r.env().read("res.partner", id, "active"), true);

        CallContext ctx = CallContext.class.cast(r.env());
        notNull(ctx.cr());
        r.env().inTransaction(() -> {
            try (Cursor cr = r.env().cr()) {
                throwsOf(IllegalStateException.class, () -> cr.autocommit(false));
            }
            return true;
        });
        r.pool().close();
    }
}
