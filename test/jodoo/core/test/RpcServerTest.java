package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.runtime.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.Store;
import jodoo.core.runtime.MemoryStore;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** HTTP JSON-RPC, online admin actions and health endpoint integration tests. */
public class RpcServerTest {
    private RegistryManager mgr;
    private Store store;
    private RpcServer srv;
    private HttpClient http;
    private String base;
    private int partnerId, orderId, lineId;

    @Before
    public void setup() throws Exception {
        mgr = new RegistryManager(Fixtures.baseModels());
        store = new MemoryStore();
        Env env = new Env(mgr.current(), store);
        partnerId = Fixtures.partner(env, "Acme");
        orderId = Fixtures.order(env, "SO-1", partnerId);
        lineId = env.create("sale.order.line",
                Map.of("order_id", orderId, "qty", 2, "price", 5.0));
        srv = new RpcServer(mgr, store);
        int port = srv.start(0);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        base = "http://127.0.0.1:" + port;
    }

    @After
    public void teardown() {
        if (srv != null) srv.stop();
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> rpc(String method, String args) throws Exception {
        return post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                + "\"model\":\"sale.order\",\"method\":\"" + method + "\",\"args\":" + args + "}}");
    }

    @Test("health reports current generation and model count")
    public void health() throws Exception {
        HttpResponse<String> r = get("/health");
        eq(r.statusCode(), 200);
        Map<String, Object> j = Json.object(r.body());
        eq(j.get("generation"), 1);
        eq(j.get("models"), 4);
    }

    @Test("search_read and search honor domain and projection")
    public void rpcSearch() throws Exception {
        HttpResponse<String> r = rpc("search_read",
                "[[[\"name\",\"=\",\"SO-1\"]],[\"name\",\"amount_total\"]]");
        eq(r.statusCode(), 200);
        Map<String, Object> j = Json.object(r.body());
        eq(j.get("jsonrpc"), "2.0");
        eq(j.get("generation"), 1);
        List<?> rows = (List<?>) j.get("result");
        eq(rows.size(), 1);
        numEq(((Map<?, ?>) rows.get(0)).get("amount_total"), 10.0);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "SO-1");

        HttpResponse<String> r2 = rpc("search", "[[[\"state\",\"=\",\"draft\"]]]");
        eq(Json.object(r2.body()).get("result"), List.of(orderId));
    }

    @Test("read, create, write and unlink roundtrip over JSON-RPC")
    public void rpcCrud() throws Exception {
        HttpResponse<String> created = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"create\","
                + "\"args\":[{\"name\":\"Beta\"}]}}");
        eq(created.statusCode(), 200);
        int beta = ((Number) Json.object(created.body()).get("result")).intValue();
        isTrue(beta > partnerId);

        HttpResponse<String> read = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"read\","
                + "\"args\":[[" + beta + "],[\"name\",\"active\"]]}}");
        eq(read.statusCode(), 200);
        List<?> rows = (List<?>) Json.object(read.body()).get("result");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "Beta");
        eq(((Map<?, ?>) rows.get(0)).get("active"), true);

        HttpResponse<String> write = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"write\","
                + "\"args\":[[" + beta + "],{\"name\":\"Beta2\"}]}}");
        eq(Json.object(write.body()).get("result"), true);

        HttpResponse<String> unlink = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"unlink\","
                + "\"args\":[[" + beta + "]]}}");
        eq(Json.object(unlink.body()).get("result"), true);
        isNull(store.get("res.partner", beta));
    }

    @Test("fields_get exposes metadata including computed readonly flags")
    public void fieldsGet() throws Exception {
        HttpResponse<String> r = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"fields_get\",\"args\":[]}}");
        eq(r.statusCode(), 200);
        Map<?, ?> fields = (Map<?, ?>) Json.object(r.body()).get("result");
        Map<?, ?> amount = (Map<?, ?>) fields.get("amount_total");
        eq(amount.get("type"), "float");
        eq(amount.get("compute"), true);
        eq(amount.get("readonly"), true);
        eq(((Map<?, ?>) fields.get("name")).get("required"), false);
    }

    @Test("custom model methods dispatch with super chain")
    public void customMethod() throws Exception {
        HttpResponse<String> r = rpc("action_confirm", "[[" + orderId + "]]");
        eq(r.statusCode(), 200);
        eq(Json.object(r.body()).get("result"), "confirmed+");
        eq(store.get("sale.order", orderId).get("state"), "confirmed");
    }

    @Test("RPC errors return 400 with an error payload and do not crash the server")
    public void rpcErrors() throws Exception {
        HttpResponse<String> badModel = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"ghost\",\"method\":\"search\",\"args\":[[]]}}");
        eq(badModel.statusCode(), 400);
        isTrue(String.valueOf(Json.object(badModel.body()).get("error")).contains("unknown model"));
        HttpResponse<String> badJson = post("/jsonrpc", "{not json");
        eq(badJson.statusCode(), 400);
        eq(get("/health").statusCode(), 200);
    }

    @Test("admin add_model and add_field publish new generations visible to RPC")
    public void adminAddModelAndField() throws Exception {
        HttpResponse<String> m = post("/admin", "{\"action\":\"add_model\",\"model\":\"x.ticket\","
                + "\"fields\":[{\"name\":\"x_title\",\"type\":\"char\",\"required\":true},"
                + "{\"name\":\"x_priority\",\"type\":\"integer\",\"default\":3}]}");
        eq(m.statusCode(), 200);
        eq(Json.object(m.body()).get("generation"), 2);
        eq(Json.object(m.body()).get("models"), 5);

        HttpResponse<String> created = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"x.ticket\",\"method\":\"create\","
                + "\"args\":[{\"x_title\":\"Issue\"}]}}");
        eq(created.statusCode(), 200);
        int id = ((Number) Json.object(created.body()).get("result")).intValue();
        HttpResponse<String> read = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"x.ticket\",\"method\":\"read\","
                + "\"args\":[[" + id + "],[\"x_title\",\"x_priority\"]]}}");
        Map<?, ?> row = (Map<?, ?>) ((List<?>) Json.object(read.body()).get("result")).get(0);
        eq(row.get("x_title"), "Issue");
        eq(row.get("x_priority"), 3);

        HttpResponse<String> f = post("/admin", "{\"action\":\"add_field\",\"model\":\"res.partner\","
                + "\"field\":{\"name\":\"x_note\",\"type\":\"text\"}}");
        eq(Json.object(f.body()).get("generation"), 3);
        isTrue(mgr.current().model("res.partner").fields.containsKey("x_note"));
    }

    @Test("admin set_compute and add_constraint publish and take effect")
    public void adminComputeAndConstraint() throws Exception {
        HttpResponse<String> f = post("/admin", "{\"action\":\"add_field\",\"model\":\"res.partner\","
                + "\"field\":{\"name\":\"x_flag\",\"type\":\"integer\",\"default\":0}}");
        eq(Json.object(f.body()).get("generation"), 2);
        HttpResponse<String> c = post("/admin", "{\"action\":\"set_compute\",\"model\":\"res.partner\","
                + "\"field\":\"x_flag\",\"expr\":\"if(active, 10, 0)\",\"depends\":[\"active\"]}");
        eq(Json.object(c.body()).get("generation"), 3);
        HttpResponse<String> read = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"read\","
                + "\"args\":[[" + partnerId + "],[\"x_flag\"]]}}");
        Map<?, ?> row = (Map<?, ?>) ((List<?>) Json.object(read.body()).get("result")).get(0);
        eq(row.get("x_flag"), 10);

        HttpResponse<String> k = post("/admin", "{\"action\":\"add_constraint\","
                + "\"model\":\"sale.order.line\",\"fields\":[\"qty\"],\"method\":\"_check_qty\"}");
        eq(Json.object(k.body()).get("generation"), 4);
        eq(mgr.current().model("sale.order.line").constraints().size(), 2);
        HttpResponse<String> badWrite = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order.line\",\"method\":\"write\","
                + "\"args\":[[" + lineId + "],{\"qty\":-2}]}}");
        eq(badWrite.statusCode(), 400);
        eq(store.get("sale.order.line", lineId).get("qty"), 2);
    }

    @Test("admin rejects unknown actions with 400")
    public void adminErrors() throws Exception {
        HttpResponse<String> r = post("/admin", "{\"action\":\"drop_database\"}");
        eq(r.statusCode(), 400);
        isTrue(String.valueOf(Json.object(r.body()).get("error")).contains("unknown admin action"));
        eq(Json.object(get("/health").body()).get("generation"), 1);
    }

    @Test("admin add_fields, get_fields and get_models expose dynamic schema")
    public void adminAddFieldsAndIntrospection() throws Exception {
        HttpResponse<String> add = post("/admin", "{\"action\":\"add_fields\",\"model\":\"res.partner\","
                + "\"fields\":[{\"name\":\"x_tag\",\"type\":\"char\"},"
                + "{\"name\":\"x_rank\",\"type\":\"integer\",\"default\":1}]}");
        eq(add.statusCode(), 200);
        eq(Json.object(add.body()).get("generation"), 2);

        HttpResponse<String> fields = post("/admin", "{\"action\":\"get_fields\",\"model\":\"res.partner\"}");
        eq(fields.statusCode(), 200);
        Map<?, ?> f = (Map<?, ?>) Json.object(fields.body()).get("fields");
        eq(((Map<?, ?>) f.get("x_rank")).get("type"), "integer");
        eq(((Map<?, ?>) f.get("x_rank")).get("default"), 1);
        eq(((Map<?, ?>) f.get("email")).get("proxy"), false);

        HttpResponse<String> models = post("/admin", "{\"action\":\"get_models\"}");
        eq(models.statusCode(), 200);
        Map<?, ?> all = (Map<?, ?>) Json.object(models.body()).get("models");
        eq(all.size(), 4);
        Map<?, ?> users = (Map<?, ?>) all.get("res.users");
        Map<?, ?> usersFields = (Map<?, ?>) users.get("fields");
        eq(((Map<?, ?>) usersFields.get("email")).get("proxy"), true);
        isFalse(((List<?>) users.get("methods")).contains("action_confirm"));

        HttpResponse<String> bad = post("/admin", "{\"action\":\"add_field\",\"model\":\"ghost\","
                + "\"field\":{\"name\":\"x_v\",\"type\":\"char\"}}");
        eq(bad.statusCode(), 400);
        isTrue(String.valueOf(Json.object(bad.body()).get("error")).contains("unknown model"));
        HttpResponse<String> dup = post("/admin", "{\"action\":\"add_model\",\"model\":\"res.partner\"}");
        eq(dup.statusCode(), 400);
        isTrue(String.valueOf(Json.object(dup.body()).get("error")).contains("already exists"));
        eq(Json.object(get("/health").body()).get("generation"), 2);
    }

    @Test("admin add_model/add_inherits expose _inherit/_inherits and proxy writes via RPC")
    public void adminInheritAndInherits() throws Exception {
        HttpResponse<String> proto = post("/admin", "{\"action\":\"add_model\","
                + "\"model\":\"x.vip_order\",\"inherit\":[\"sale.order\"],"
                + "\"fields\":[{\"name\":\"x_level\",\"type\":\"integer\",\"default\":2}]}");
        eq(proto.statusCode(), 200);
        Map<?, ?> all = (Map<?, ?>) Json.object(post("/admin", "{\"action\":\"get_models\"}").body())
                .get("models");
        Map<?, ?> vip = (Map<?, ?>) all.get("x.vip_order");
        eq(vip.get("inherit"), List.of("sale.order"));
        isTrue(((Map<?, ?>) vip.get("fields")).containsKey("amount_total"));

        HttpResponse<String> inh = post("/admin", "{\"action\":\"add_inherits\","
                + "\"model\":\"sale.order\",\"delegate\":\"res.partner\",\"link\":\"partner_id\"}");
        eq(inh.statusCode(), 200);
        Map<?, ?> so = (Map<?, ?>) ((Map<?, ?>) Json.object(post("/admin",
                "{\"action\":\"get_models\"}").body()).get("models")).get("sale.order");
        eq(so.get("inherits"), Map.of("res.partner", "partner_id"));
        Map<?, ?> soFields = (Map<?, ?>) so.get("fields");
        eq(((Map<?, ?>) soFields.get("email")).get("proxy"), true);
        eq(((Map<?, ?>) soFields.get("email")).get("related"), "partner_id.email");

        HttpResponse<String> fieldsGet = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"fields_get\",\"args\":[[]]}}");
        eq(((Map<?, ?>) ((Map<?, ?>) Json.object(fieldsGet.body()).get("result")).get("email"))
                .get("proxy"), true);

        HttpResponse<String> created = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"create\","
                + "\"args\":[{\"name\":\"SO-P\",\"partner_id\":" + partnerId
                + ",\"email\":\"so@acme.com\"}]}}");
        eq(created.statusCode(), 200);
        eq(store.get("res.partner", partnerId).get("email"), "so@acme.com");
        HttpResponse<String> read = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"read\","
                + "\"args\":[[" + Json.object(created.body()).get("result") + "],[\"email\"]]}}");
        eq(((Map<?, ?>) ((List<?>) Json.object(read.body()).get("result")).get(0)).get("email"),
                "so@acme.com");
    }

    @Test("admin add_mixin / apply_mixin enforce AbstractModel and expose mixins introspection")
    public void adminMixinLifecycle() throws Exception {
        HttpResponse<String> mix = post("/admin", "{\"action\":\"add_mixin\",\"model\":\"mail.thread\","
                + "\"fields\":[{\"name\":\"x_note\",\"type\":\"char\",\"default\":\"N/A\"}]}");
        eq(mix.statusCode(), 200);
        eq(Json.object(mix.body()).get("generation"), 2);
        Map<?, ?> all = (Map<?, ?>) Json.object(post("/admin", "{\"action\":\"get_models\"}")
                .body()).get("models");
        eq(((Map<?, ?>) all.get("mail.thread")).get("abstract"), true);

        HttpResponse<String> badCreate = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"mail.thread\",\"method\":\"create\","
                + "\"args\":[{\"x_note\":\"X\"}]}}");
        eq(badCreate.statusCode(), 400);
        isTrue(String.valueOf(Json.object(badCreate.body()).get("error"))
                .contains("abstract model cannot hold records"));

        HttpResponse<String> apply = post("/admin", "{\"action\":\"apply_mixin\","
                + "\"model\":\"sale.order\",\"mixins\":[\"mail.thread\"]}");
        eq(apply.statusCode(), 200);
        eq(Json.object(apply.body()).get("generation"), 3);
        Map<?, ?> so = (Map<?, ?>) ((Map<?, ?>) Json.object(post("/admin",
                "{\"action\":\"get_models\"}").body()).get("models")).get("sale.order");
        eq(so.get("abstract"), false);
        eq(so.get("mixins"), List.of("mail.thread"));
        eq(((Map<?, ?>) ((Map<?, ?>) so.get("fields")).get("x_note")).get("default"), "N/A");

        HttpResponse<String> read = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"read\","
                + "\"args\":[[" + orderId + "],[\"x_note\"]]}}");
        eq(((Map<?, ?>) ((List<?>) Json.object(read.body()).get("result")).get(0)).get("x_note"),
                "N/A");

        HttpResponse<String> abstractModel = post("/admin", "{\"action\":\"add_model\","
                + "\"model\":\"x.abstract\",\"abstract\":true,\"fields\":[]}");
        eq(abstractModel.statusCode(), 200);
        eq(Json.object(abstractModel.body()).get("generation"), 4);
        eq(((Map<?, ?>) Json.object(post("/admin", "{\"action\":\"get_fields\","
                + "\"model\":\"x.abstract\"}").body())).get("abstract"), true);

        HttpResponse<String> badApply = post("/admin", "{\"action\":\"apply_mixin\","
                + "\"model\":\"sale.order\",\"mixins\":[\"res.partner\"]}");
        eq(badApply.statusCode(), 400);
        eq(Json.object(get("/health").body()).get("generation"), 4);
    }

    @Test("JSON-RPC exposes search_count, read_group, name_get, name_search and query kwargs")
    public void rpcOrmQueryApi() throws Exception {
        Env ormEnv = new Env(mgr.current(), store);
        int p2 = Fixtures.partner(ormEnv, "Zeta");
        int o2 = Fixtures.order(ormEnv, "SO-Z", p2);
        ormEnv.create("sale.order.line", Map.of("order_id", o2, "qty", 3, "price", 4.0));

        HttpResponse<String> count = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"search_count\","
                + "\"args\":[[]]}}");
        eq(count.statusCode(), 200);
        eq(Json.object(count.body()).get("result"), 2);

        HttpResponse<String> ordered = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order\",\"method\":\"search_read\","
                + "\"args\":[[]],\"kwargs\":{\"order\":\"name desc\",\"limit\":1,\"fields\":[\"name\"]}}}");
        Map<?, ?> first = (Map<?, ?>) ((List<?>) Json.object(ordered.body()).get("result")).get(0);
        eq(first.get("name"), "SO-Z");
        eq(((Map<?, ?>) first).size(), 2);

        HttpResponse<String> group = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"sale.order.line\",\"method\":\"read_group\","
                + "\"args\":[[]],\"kwargs\":{\"groupby\":[\"order_id\"],"
                + "\"aggregates\":[\"subtotal:sum\"]}}}");
        List<?> rows = (List<?>) Json.object(group.body()).get("result");
        eq(rows.size(), 2);
        boolean found = false;
        for (Object r : rows) {
            Map<?, ?> row = (Map<?, ?>) r;
            if (row.get("order_id").equals(o2)) {
                numEq(row.get("subtotal:sum"), 12.0);
                found = true;
            }
        }
        isTrue(found);

        HttpResponse<String> names = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"name_get\","
                + "\"args\":[[" + p2 + "]]}}");
        eq(((Map<?, ?>) ((List<?>) Json.object(names.body()).get("result")).get(0)).get("name"), "Zeta");

        HttpResponse<String> nameSearch = post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"res.partner\",\"method\":\"name_search\","
                + "\"args\":[\"zet\",[],10]}}");
        eq(((List<?>) Json.object(nameSearch.body()).get("result")).size(), 1);
    }
}
