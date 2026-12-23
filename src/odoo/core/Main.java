package odoo.core;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Demonstration and self-test vector for the minimal pure-Java Odoo core.
 * Run: javac -d out src/odoo/core/*.java && java -cp out odoo.core.Main
 */
public final class Main {
    static int pass = 0, fail = 0;

    static void check(String name, Object actual, Object expected) {
        boolean ok = java.util.Objects.equals(actual, expected);
        if (ok) pass++; else fail++;
        System.out.printf("%s %-46s actual=%s expected=%s%n",
                ok ? "PASS" : "FAIL", name, actual, expected);
    }

    static void checkThrows(String name, Runnable fn) {
        try { fn.run(); check(name, "no exception", "exception"); }
        catch (Exception e) { check(name, "exception", "exception"); }
    }

    public static void main(String[] argv) throws Exception {
        RegistryManager mgr = new RegistryManager(baseModels());
        Store store = new MemoryStore();
        Env env = new Env(mgr.current(), store);
        check("initial generation", mgr.generation(), 1L);

        // 1. Metadata composition and CRUD
        int acme = env.create("res.partner", Map.of("name", "Acme", "email", "a@acme.test"));
        check("partner default", env.read("res.partner", acme, "active"), Boolean.TRUE);
        int order = env.create("sale.order", Map.of("name", "SO-1", "partner_id", acme));
        int l1 = env.create("sale.order.line", Map.of("order_id", order, "product_name", "A", "qty", 2, "price", 5.0));
        int l2 = env.create("sale.order.line", Map.of("order_id", order, "product_name", "B", "qty", 3, "price", 5.0));
        check("line compute subtotal", env.read("sale.order.line", l1, "subtotal"), 10.0);
        check("order aggregate rank > line rank",
                mgr.current().rankOf("sale.order", "amount_total")
                        > mgr.current().rankOf("sale.order.line", "subtotal"), true);
        check("order compute total", env.read("sale.order", order, "amount_total"), 25.0);
        int user = env.create("res.users", Map.of("login", "admin", "partner_id", acme));
        check("_inherits proxy read", env.read("res.users", user, "name"), "Acme");
        check("_inherits proxy default", env.read("res.users", user, "active"), Boolean.TRUE);

        // 2. Cascade recompute through inverse relation
        env.write("sale.order.line", List.of(l1), Map.of("qty", 4));
        check("line recompute", env.read("sale.order.line", l1, "subtotal"), 20.0);
        check("parent cascade recompute", env.read("sale.order", order, "amount_total"), 35.0);

        // 3. Domain & dot-path
        check("domain & with aggregate", env.search("sale.order",
                List.of("&", List.of("state", "=", "draft"), List.of("amount_total", ">", 30))), List.of(order));
        check("domain dot-path any-match", env.search("sale.order",
                List.of(List.of("partner_id.name", "ilike", "acme"))), List.of(order));
        check("domain negation", env.search("sale.order",
                List.of("!", List.of("state", "=", "done"))), List.of(order));

        // 4. Constraint and method chain with super
        checkThrows("constraint rejects negative qty", () -> {
            try { env.write("sale.order.line", List.of(l1), Map.of("qty", -1)); }
            catch (Exception e) { throw new RuntimeException(e); }
        });
        check("method chain has 2 layers", mgr.current().model("sale.order").methodChain("action_confirm").size(), 2);
        Object res = env.invoke("sale.order", List.of(order), "action_confirm");
        check("method super result", res, "confirmed+");
        check("method super state", env.read("sale.order", order, "state"), "confirmed");

        // 5. Online dynamic model evolution with generation pinning
        Env oldEnv = new Env(mgr.current(), store);
        mgr.addField("res.partner", FieldDef.of("x_score", FieldType.INTEGER).defaultValue(0).build());
        mgr.setCompute("res.partner", "x_score", "if(active, 10, 0)", "active");
        check("generation advanced", mgr.generation(), 3L);
        check("old Env pinned to old generation",
                oldEnv.reg.model("res.partner").fields.containsKey("x_score"), false);
        Env newEnv = Env.bootstrap(mgr.current(), store);
        check("bootstrap computes new field", newEnv.read("res.partner", acme, "x_score"), 10);
        newEnv.write("res.partner", List.of(acme), Map.of("active", false));
        check("dynamic compute reacts to write", newEnv.read("res.partner", acme, "x_score"), 0);
        check("old Env still unaffected", oldEnv.reg.model("res.partner").fields.containsKey("x_score"), false);

        // 6. Brand-new model at runtime, no DDL
        mgr.addModel(ModelDef.define("dyn", "x.custom")
                .field(FieldDef.of("x_name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("x_qty", FieldType.INTEGER).defaultValue(1).build()).build());
        Env e2 = new Env(mgr.current(), store);
        int custom = e2.create("x.custom", Map.of("x_name", "Hello"));
        check("runtime model create", e2.read("x.custom", custom, "x_name"), "Hello");
        check("runtime model default", e2.read("x.custom", custom, "x_qty"), 1);
        checkThrows("runtime model required check", () -> {
            try { e2.create("x.custom", Map.of()); }
            catch (Exception e) { throw new RuntimeException(e); }
        });

        // 7. JSON codec
        Map<String, Object> doc = Map.of("a", 1, "b", List.of("x", "y"), "c", true);
        check("JSON roundtrip", Json.stringify(Json.parse(Json.stringify(doc))), Json.stringify(doc));

        // 8. HTTP JSON-RPC + admin endpoints
        RpcServer srv = new RpcServer(mgr, store);
        int port = srv.start(0);
        try {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        String rpcBody = "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                + "\"model\":\"sale.order\",\"method\":\"search_read\","
                + "\"args\":[[[\"name\",\"=\",\"SO-1\"]],[\"name\",\"amount_total\"]]}}";
        HttpResponse<String> r1 = http.send(HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + "/jsonrpc"))
                .POST(HttpRequest.BodyPublishers.ofString(rpcBody)).build(), HttpResponse.BodyHandlers.ofString());
        Map<String, Object> j1 = Json.object(r1.body());
        check("RPC status", r1.statusCode(), 200);
        List<?> rows = (List<?>) j1.get("result");
        check("RPC search_read size", rows.size(), 1);
        check("RPC result fields", ((Map<?, ?>) rows.get(0)).get("amount_total"), 35.0);

        String adminBody = "{\"action\":\"add_field\",\"model\":\"res.partner\","
                + "\"field\":{\"name\":\"x_note\",\"type\":\"char\"}}";
        HttpResponse<String> r2 = http.send(HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + "/admin"))
                .POST(HttpRequest.BodyPublishers.ofString(adminBody)).build(), HttpResponse.BodyHandlers.ofString());
        check("admin status", r2.statusCode(), 200);
        check("admin generation switch", Json.object(r2.body()).get("generation"), 5);
        HttpResponse<String> r3 = http.send(HttpRequest.newBuilder(new URI("http://127.0.0.1:" + port + "/health"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        check("health models", Json.object(r3.body()).get("models"), 5);
        } finally { srv.stop(); }

        System.out.printf("%nRESULT: %d PASS / %d FAIL%n", pass, fail);
        if (fail > 0) System.exit(1);
    }

    static List<ModelDef> baseModels() {
        List<ModelDef> out = new ArrayList<>();
        out.add(ModelDef.define("base", "res.partner")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("email", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("vip", FieldType.BOOLEAN).defaultValue(false).build())
                .build());
        out.add(ModelDef.define("base", "res.users")
                .delegate("res.partner", "partner_id")
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner").required(true).build())
                .field(FieldDef.of("login", FieldType.CHAR).required(true).build())
                .build());
        out.add(ModelDef.define("sale", "sale.order")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "confirmed", "done").defaultValue("draft").build())
                .field(FieldDef.of("order_line_ids", FieldType.ONE2MANY)
                        .comodel("sale.order.line").inverse("order_id").build())
                .field(FieldDef.of("amount_total", FieldType.FLOAT)
                        .compute("sum(order_line_ids.subtotal)", "order_line_ids.subtotal").build())
                .method("action_confirm", (c, a) -> {
                    c.env.write(c.model.name, c.ids, Map.of("state", "confirmed"));
                    return "confirmed";
                })
                .build());
        out.add(ModelDef.define("sale", "sale.order.line")
                .field(FieldDef.of("order_id", FieldType.MANY2ONE).comodel("sale.order").build())
                .field(FieldDef.of("product_name", FieldType.CHAR).build())
                .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("price", FieldType.FLOAT).build())
                .field(FieldDef.of("subtotal", FieldType.FLOAT)
                        .compute("qty * price", "qty", "price").build())
                .method("_check_qty", (c, a) -> {
                    for (int id : c.ids) {
                        Object q = c.env.read("sale.order.line", id, "qty");
                        if (q != null && Values.num(q) <= 0)
                            throw new IllegalArgumentException("qty must be positive");
                    }
                    return true;
                })
                .constraint(List.of("qty"), "_check_qty")
                .build());
        out.add(ModelDef.extend("sale.order")
                .method("action_confirm", (c, a) -> {
                    Object r = c.invokeSuper(a);
                    return r + "+";
                })
                .build());
        return out;
    }
}
