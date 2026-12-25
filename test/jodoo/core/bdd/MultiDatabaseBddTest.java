package jodoo.core.bdd;

import jodoo.core.config.ServerConfig;
import jodoo.core.db.DatabaseCatalog;
import jodoo.core.http.DatabaseManager;
import jodoo.core.http.JodooServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.module.ModuleManager;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R19 multiple databases and R20 dbfilter. */
public class MultiDatabaseBddTest {
    private static final String ALPHA_MODEL = "alpha.note";

    private static DatabaseManager.Holder holder(String name) {
        Store store = new MemoryStore();
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.baseModels());
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);
        return new DatabaseManager.Holder(name, store, mgr, modules, null, rpc);
    }

    private static DatabaseManager manager(DatabaseCatalog catalog, String filter,
                                           String pinned, String list) {
        return new DatabaseManager(catalog, filter, pinned, list, 8,
                MultiDatabaseBddTest::holder, c -> null, c -> null);
    }

    @Test("Given a database catalog with alpha and beta; when I list, check existence, create gamma and drop gamma; then hostile names are rejected")
    public void catalogOperationsAndIdentifierAllowlist() throws Exception {
        DatabaseCatalog.Memory catalog = new DatabaseCatalog.Memory("alpha", "beta");
        eq(catalog.list(), List.of("alpha", "beta"));
        eq(catalog.exists("alpha"), true);
        eq(catalog.exists("missing"), false);
        catalog.create("gamma", "alpha");
        eq(catalog.exists("gamma"), true);
        catalog.drop("gamma");
        eq(catalog.exists("gamma"), false);
        for (String bad : List.of("../etc", "Alpha", "a-b", "a;DROP DATABASE x", "", "1abc")) {
            throwsOf(IllegalArgumentException.class, () -> DatabaseCatalog.validate(bad));
            throwsOf(IllegalArgumentException.class, () -> catalog.exists(bad));
            throwsOf(IllegalArgumentException.class, () -> catalog.create(bad, null));
        }
        throwsOf(IllegalArgumentException.class, () -> catalog.create("alpha", null));
        throwsOf(IllegalArgumentException.class, () -> catalog.drop("missing"));
        eq(DatabaseCatalog.jdbcUrlFor("jdbc:postgresql://127.0.0.1:5432/postgres?sslmode=disable", "alpha"),
                "jdbc:postgresql://127.0.0.1:5432/alpha?sslmode=disable");
    }

    @Test("Given a database manager with alpha and beta; when I add a model and a row only to alpha; then beta stays isolated")
    public void isolatedDatabasesWithDistinctModelsAndRows() throws Exception {
        DatabaseManager dbs = manager(new DatabaseCatalog.Memory("alpha", "beta"), "^.*$", "", "");
        DatabaseManager.Holder a = dbs.resolve("alpha");
        DatabaseManager.Holder b = dbs.resolve("beta");
        isTrue(a.store() != b.store(), "stores must be isolated");
        isTrue(a.manager() != b.manager(), "registries must be isolated");
        a.manager().addModel(ModelDef.define("alpha", ALPHA_MODEL)
                .field(FieldDef.of("name", FieldType.CHAR).build()).build());
        int id = new Env(a.manager().current(), a.store()).create(ALPHA_MODEL, Map.of("name", "only in alpha"));
        eq(new Env(a.manager().current(), a.store()).read(ALPHA_MODEL, id, "name"), "only in alpha");
        isTrue(b.manager().current().model(ALPHA_MODEL) == null, "beta must not see alpha's model");
        eq(b.store().ids(ALPHA_MODEL).size(), 0);
    }

    @Test("Given a database manager with an allow-list dbfilter; when I list and resolve names; then only permitted databases are visible")
    public void dbfilterAllowDenyAndHostileNames() throws Exception {
        DatabaseManager dbs = manager(new DatabaseCatalog.Memory("alpha", "beta", "gamma"),
                "^(alpha|beta)$", "", "");
        eq(dbs.list(), List.of("alpha", "beta"));
        eq(dbs.resolve("alpha").name(), "alpha");
        eq(dbs.resolve("beta").name(), "beta");
        throwsOf(IllegalArgumentException.class, () -> dbs.resolve("gamma"));
        throwsOf(IllegalArgumentException.class, () -> dbs.resolve("../secret"));
        throwsOf(IllegalArgumentException.class, () -> dbs.resolve("ALPHA"));
        throwsOf(IllegalArgumentException.class, () -> dbs.resolve("unknown"));

        DatabaseManager staticList = manager(new DatabaseCatalog.Memory("alpha", "beta", "gamma"),
                "^.*$", "", "alpha,gamma");
        eq(staticList.list(), List.of("alpha", "gamma"));
        throwsOf(IllegalArgumentException.class, () -> staticList.resolve("beta"));

        DatabaseManager single = manager(new DatabaseCatalog.Memory("alpha", "beta"), "^.*$", "", "");
        throwsOf(IllegalArgumentException.class, () -> single.resolve(null));
        DatabaseManager onlyOne = manager(new DatabaseCatalog.Memory("alpha"), "^.*$", "", "");
        eq(onlyOne.resolve(null).name(), "alpha");
    }

    @Test("Given a running JodooServer with multi-database routing; when I call the selector and per-request JSON-RPC; then each db reaches its isolated store")
    public void httpRoutingAndDatabaseSelector() throws Exception {
        DatabaseCatalog.Memory catalog = new DatabaseCatalog.Memory("alpha", "beta");
        DatabaseManager dbs = manager(catalog, "^.*$", "", "");
        Store alphaStore = dbs.resolve("alpha").store();
        Store betaStore = dbs.resolve("beta").store();
        int alphaId = new Env(dbs.resolve("alpha").manager().current(), alphaStore)
                .create("res.partner", Map.of("name", "Alpha Partner"));
        int betaId = new Env(dbs.resolve("beta").manager().current(), betaStore)
                .create("res.partner", Map.of("name", "Beta Partner"));
        eq(alphaId, 1);
        eq(betaId, 1);

        RpcServer root = new RpcServer(dbs.resolve("alpha").manager(), alphaStore,
                dbs.resolve("alpha").modules(), true, true, true);
        JodooServer server = new JodooServer(root, ServerConfig.builder()
                .busEnabled(false).directDispatch(true).build(), null, dbs);
        int port = server.start();
        HttpClient client = HttpClient.newHttpClient();
        try {
            String list = get(client, port, "/web/database/list");
            eq(((Map<?, ?>) Json.object(list)).get("result"), List.of("alpha", "beta"));
            String selector = get(client, port, "/web/database/selector");
            eq(((Map<?, ?>) Json.object(selector).get("result")).get("databases"),
                    List.of("alpha", "beta"));

            String create = post(client, port, "/web/database/create",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"name\":\"gamma\",\"template\":\"alpha\"}}");
            eq(Json.object(create).get("result"), "gamma");
            eq(catalog.exists("gamma"), true);
            String drop = post(client, port, "/web/database/drop",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"name\":\"gamma\"}}");
            eq(Json.object(drop).get("result"), true);
            eq(catalog.exists("gamma"), false);

            String a = post(client, port, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"db\":\"alpha\","
                            + "\"model\":\"res.partner\",\"method\":\"read\",\"args\":[[" + alphaId + "],[\"name\"]]}}");
            eq(((List<?>) Json.object(a).get("result")).get(0), Map.of("id", alphaId, "name", "Alpha Partner"));
            String b = post(client, port, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"db\":\"beta\","
                            + "\"model\":\"res.partner\",\"method\":\"read\",\"args\":[[" + betaId + "],[\"name\"]]}}");
            eq(((List<?>) Json.object(b).get("result")).get(0), Map.of("id", betaId, "name", "Beta Partner"));

            String hostile = post(client, port, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"db\":\"../secret\","
                            + "\"model\":\"res.partner\",\"method\":\"search_read\",\"args\":[]}}");
            isTrue(String.valueOf(Json.object(hostile).get("error")).contains("invalid database name"),
                    hostile);
            String badCreate = post(client, port, "/web/database/create",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{\"name\":\"Bad-Name\"}}");
            isTrue(String.valueOf(Json.object(badCreate).get("error")).contains("invalid database name"),
                    badCreate);
        } finally {
            server.stop();
        }
    }

    @Test("Given a database manager pinned to alpha; when I route a request with no db or with db=alpha; then it reaches alpha and rejects others")
    public void pinnedSingleDatabaseCompatibility() throws Exception {
        DatabaseManager dbs = manager(new DatabaseCatalog.Memory("alpha", "beta"), "^.*$", "alpha", "");
        eq(dbs.resolve(null).name(), "alpha");
        eq(dbs.resolve("alpha").name(), "alpha");
        throwsOf(IllegalArgumentException.class, () -> dbs.resolve("beta"));
        throwsOf(IllegalArgumentException.class, () -> dbs.create("gamma", null));
        throwsOf(IllegalArgumentException.class, () -> dbs.drop("beta"));
        eq(dbs.holderCount(), 1);
    }

    private static String get(HttpClient client, int port, String path) throws Exception {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        eq(r.statusCode(), 200);
        return r.body();
    }

    private static String post(HttpClient client, int port, String path, String body) throws Exception {
        HttpResponse<String> r = client.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        return r.body();
    }
}
