package jodoo.core.bdd;

import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.store.ConnectionPool;
import jodoo.core.runtime.FakeJdbc;
import jodoo.core.store.JdbcStore;
import jodoo.core.runtime.PgRegistrySignal;
import jodoo.core.store.PoolConfig;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.http.RegistryPresets;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/sql_injection.feature. */
public class SqlInjectionBddTest {
    private static final String HOSTILE_MODEL = "sale.order' OR 1=1; DROP TABLE jodoo_record; --";
    private static final String HOSTILE_VALUE = "Robert'); DROP TABLE jodoo_seq; --";
    private static final String ATOMIC_INSERT =
            "WITH seq AS (INSERT INTO jodoo_seq (model, last_id) VALUES (?, 1) "
            + "ON CONFLICT (model) DO UPDATE SET last_id = jodoo_seq.last_id + 1 "
            + "RETURNING last_id) "
            + "INSERT INTO jodoo_record (model, id, data, rev) "
            + "SELECT ?, seq.last_id, "
            + "(jsonb_set(?::jsonb, '{id}', to_jsonb(seq.last_id)))::text, 1 "
            + "FROM seq RETURNING id";

    @Before
    public void reset() { FakeJdbc.resetAll(); }

    private static boolean bindsFragment(FakeJdbc.Database db, String fragment) {
        return db.calls().stream().anyMatch(c -> c.params().stream()
                .anyMatch(p -> String.valueOf(p).contains(fragment)));
    }

    private static void assertParameterized(FakeJdbc.Database db) {
        for (FakeJdbc.SqlCall call : db.calls()) {
            isTrue(!call.sql().contains("DROP TABLE") && !call.sql().contains("OR 1=1")
                            && !call.sql().contains("--") && !call.sql().contains("';"),
                    "hostile SQL payload embedded in statement: " + call.sql());
            isTrue(call.sql().startsWith("CREATE TABLE ")
                            || call.sql().startsWith("CREATE OR REPLACE FUNCTION jodoo_record_notify()")
                            || call.sql().startsWith("DROP TRIGGER IF EXISTS jodoo_record_change ")
                            || call.sql().startsWith("CREATE TRIGGER jodoo_record_change ")
                            || call.sql().equals("LISTEN jodoo_store_change")
                            || call.sql().equals("ALTER TABLE jodoo_record ADD COLUMN rev BIGINT NOT NULL DEFAULT 0")
                            || call.sql().equals(ATOMIC_INSERT)
                            || call.sql().startsWith("SELECT ")
                            || call.sql().startsWith("UPDATE ") || call.sql().startsWith("INSERT INTO ")
                            || call.sql().startsWith("DELETE FROM "),
                    "unexpected raw statement: " + call.sql());
        }
    }

    @Test("Given a JDBC store backed by a fresh in-memory database; when I store, read, list, allocate ids and delete records with model names and JSON payloads containing SQL metacharacters; then every executed statement is a fixed parameterized SQL template, hostile strings appear only in bound parameters and never in SQL text, and unrelated models and rows remain intact")
    public void jdbcStoreParameterizesHostileInputs() throws Exception {
        String url = FakeJdbc.url("sqli-store");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            store.put("res.partner", 7, Map.of("name", "Safe"));
            eq(store.nextId(HOSTILE_MODEL), 1);
            store.put(HOSTILE_MODEL, 1, Map.of("name", HOSTILE_VALUE));
            eq(store.get(HOSTILE_MODEL, 1), Map.of("name", HOSTILE_VALUE));
            eq(store.ids(HOSTILE_MODEL), List.of(1));
            eq(store.nextId(HOSTILE_MODEL), 2);
            eq(store.get("res.partner", 7), Map.of("name", "Safe"));
            store.delete(HOSTILE_MODEL, 1);
            isNull(store.get(HOSTILE_MODEL, 1));
            eq(store.get("res.partner", 7), Map.of("name", "Safe"));
            assertParameterized(db);
            isTrue(db.calls().stream().anyMatch(c -> c.binds(HOSTILE_MODEL)),
                    "hostile model identifier must be bound as a parameter");
            isTrue(bindsFragment(db, HOSTILE_VALUE),
                    "hostile JSON payload must be bound as a parameter");
        }
    }

    @Test("Given a JDBC store with an installed web application and sample partner rows; when I send SQL payloads through domains, field values, model names and call_kw arguments; then no unexpected SQL statement is executed and no row outside the allowed model is modified, and literal quoted values round-trip without executing SQL")
    public void httpAndRpcInputsNeverInterpolateIntoSql() throws Exception {
        String url = FakeJdbc.url("sqli-http");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store store = new JdbcStore(pool);
            RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
            new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
            ModuleManager modules = new ModuleManager(mgr, store);
            new ModuleMetaAdmin(mgr, store, modules);
            modules.register(WebBackend.manifest());
            modules.install(WebBackend.NAME);
            WebApp app = new WebApp(mgr, store, modules, new AclService());
            RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);

            WebApp.Response created = app.handle("POST", "/web/dataset/call_kw", null,
                    Json.stringify(Map.of("model", "res.partner", "method", "create",
                            "args", List.of(Map.of("name", HOSTILE_VALUE)), "kwargs", Map.of())));
            eq(created.status(), 200);
            int id = ((Number) Json.object(created.body()).get("result")).intValue();

            String domain = Json.stringify(List.of(List.of("name", "=", HOSTILE_VALUE)));
            WebApp.Response read = app.handle("GET", "/web/dataset/search_read",
                    "model=res.partner&domain=" + java.net.URLEncoder.encode(domain,
                            java.nio.charset.StandardCharsets.UTF_8), null);
            eq(read.status(), 200);
            List<?> rows = (List<?>) Json.object(read.body()).get("records");
            eq(rows.size(), 1);
            eq(((Map<?, ?>) rows.get(0)).get("name"), HOSTILE_VALUE);

            eq(app.handle("GET", "/web/dataset/search_read",
                    "model=" + java.net.URLEncoder.encode(HOSTILE_MODEL,
                            java.nio.charset.StandardCharsets.UTF_8), null).status(), 400);
            eq(app.handle("GET", "/web/dataset/search_read",
                    "model=res.partner&domain=" + java.net.URLEncoder.encode(
                            "[\"name\",\"=\",\"' OR 1=1 --\"]",
                            java.nio.charset.StandardCharsets.UTF_8), null).status(), 400);

            RpcServer.Reply rpcCreate = rpc.handleJsonRpc(Json.stringify(Map.of(
                    "jsonrpc", "2.0", "method", "call",
                    "params", Map.of("model", "res.partner", "method", "create",
                            "args", List.of(Map.of("name", "O'Brien'; --"))))));
            eq(rpcCreate.status(), 200);
            assertParameterized(db);
            isTrue(db.records().get("res.partner").containsKey(id));
            isTrue(bindsFragment(db, HOSTILE_VALUE),
                    "HTTP payload must be bound, never concatenated");
            isTrue(bindsFragment(db, "O'Brien'; --"),
                    "JSON-RPC payload must be bound, never concatenated");
        }
    }

    @Test("Given a JDBC database with sample rows; when I configure notify channels and connection validation queries containing SQL injection payloads; then stacked statements, comments, quotes and non-SELECT validation queries are rejected, and valid read-only SELECT probes and safe lowercase channel identifiers remain accepted")
    public void channelsAndValidationQueriesRejectSqlPayloads() throws Exception {
        String url = FakeJdbc.url("sqli-config");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            JdbcStore store = new JdbcStore(pool);
            store.put("res.partner", 1, Map.of("name", "Safe"));
            for (String channel : List.of("jodoo_registry'; DROP TABLE jodoo_record; --",
                    "JODOO_REGISTRY", "ok;", "a-b", "1channel", ""))
                throwsOf(IllegalArgumentException.class,
                        () -> new PgRegistrySignal(() -> null, channel, 100));
            throwsOf(IllegalArgumentException.class,
                    () -> RegistrySyncConfig.builder().notifyChannel(HOSTILE_MODEL).build());
            eq(new PgRegistrySignal(() -> null, "jodoo_registry", 100).channel(), "jodoo_registry");

            for (String query : List.of("SELECT 1; DROP TABLE jodoo_record",
                    "SELECT 1 -- comment", "SELECT 1 /* x */", "DROP TABLE jodoo_record",
                    "DELETE FROM jodoo_record", "SELECT data FROM jodoo_record",
                    "SELECT 1 UNION SELECT 1", "' OR 1=1 --"))
                throwsOf(IllegalArgumentException.class,
                        () -> PoolConfig.builder().validationQuery(query).build());
            eq(PoolConfig.builder().validationQuery("SELECT 1").build().validationQuery, "SELECT 1");
            eq(PoolConfig.builder().validationQuery("select 1 from dual").build().validationQuery,
                    "select 1 from dual");
            eq(store.get("res.partner", 1), Map.of("name", "Safe"));
            assertParameterized(db);
        }
    }
}
