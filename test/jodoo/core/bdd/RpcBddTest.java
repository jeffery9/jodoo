package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.DecimalPrecisionDefs;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/rpc.feature. */
public class RpcBddTest {
    @Test("Given a meta-enabled server and partner P1; when I call xmlid_to_res_id; then status 200 and P1 id")
    public void rpcResolveXmlid() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            HttpResponse<String> res = post(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.model.data\",\"method\":\"xmlid_to_res_id\","
                            + "\"args\":[\"base.partner_p1\"]}}");
            eq(res.statusCode(), 200);
            eq(((Number) Json.object(res.body()).get("result")).intValue(), pid);
        } finally {
            srv.stop();
        }
    }

    @Test("Given a duplicate xmlid; when I call ir.model.data create; then status 400 and generation unchanged")
    public void rpcRejectDuplicateXmlid() throws Exception {
        Fixtures.Runtime r = meta();
        int p1 = Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p1, false);
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            HttpResponse<String> res = post(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.model.data\",\"method\":\"create\","
                            + "\"args\":[{\"module\":\"base\",\"name\":\"partner_p1\","
                            + "\"model\":\"res.partner\",\"res_id\":" + p2 + "}]}}");
            eq(res.statusCode(), 400);
            eq(r.mgr().generation(), 1L);
        } finally {
            srv.stop();
        }
    }

    @Test("Given a meta-enabled server; when I post get_meta_models to /admin; then ir.model.data is described")
    public void rpcAdminDescribeMetaModels() throws Exception {
        Fixtures.Runtime r = meta();
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpResponse<String> res = post(http, "http://127.0.0.1:" + port, "/admin",
                    "{\"action\":\"get_meta_models\"}");
            eq(res.statusCode(), 200);
            isTrue(res.body().contains("ir.model.data"));
        } finally {
            srv.stop();
        }
    }

    /** Delegating store that records ids() scans performed by Env.bootstrap. */
    private static final class CountingStore implements Store {
        final Store delegate;
        int idsCalls;
        int getCalls;

        CountingStore(Store delegate) { this.delegate = delegate; }

        @Override public Map<String, Object> get(String model, int id) {
            getCalls++;
            return delegate.get(model, id);
        }
        @Override public void put(String model, int id, Map<String, Object> row) {
            delegate.put(model, id, row);
        }
        @Override public int nextId(String model) { return delegate.nextId(model); }
        @Override public List<Integer> ids(String model) {
            idsCalls++;
            return delegate.ids(model);
        }
        @Override public void delete(String model, int id) { delegate.delete(model, id); }
    }

    @Test("Given a meta-enabled server and partner P1; when I call read twice; then bootstrap scans only once and a new generation re-settles")
    public void rpcSettlesGenerationOncePerStore() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        CountingStore counting = new CountingStore(r.store());
        RpcServer srv = new RpcServer(r.mgr(), counting,
                new ModuleManager(r.mgr(), counting), true);
        String read = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"read\","
                + "\"args\":[[" + pid + "],[\"name\"]]}}";
        RpcServer.Reply first = srv.handleJsonRpc(read);
        eq(first.status(), 200);
        isTrue("first request must run bootstrap scans", counting.idsCalls > 0);
        counting.idsCalls = 0;
        counting.getCalls = 0;
        RpcServer.Reply second = srv.handleJsonRpc(read);
        eq(second.status(), 200);
        eq("repeat request must not run bootstrap scans", 0, counting.idsCalls);
        eq("repeat request reads only the requested row", 1, counting.getCalls);

        r.mgr().addField("res.partner",
                FieldDef.of("x_boot_flag", FieldType.BOOLEAN).defaultValue(true).build());
        counting.idsCalls = 0;
        RpcServer.Reply settled = srv.handleJsonRpc(read);
        eq(settled.status(), 200);
        isTrue("new generation must run bootstrap scans", counting.idsCalls > 0);
        String flagRead = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"read\","
                + "\"args\":[[" + pid + "],[\"x_boot_flag\"]]}}";
        RpcServer.Reply check = srv.handleJsonRpc(flagRead);
        eq(check.status(), 200);
        List<?> rows = (List<?>) Json.object(check.json()).get("result");
        eq("backfill returns one row", 1, rows.size());
        isTrue("new field default is backfilled and readable",
                Boolean.TRUE.equals(((Map<?, ?>) rows.get(0)).get("x_boot_flag")));
    }

    @Test("Given JSON-RPC params context; when active_test and default_vip are supplied; then search and create honour context")
    public void rpcContextPropagatesActiveTestAndDefaults() throws Exception {
        Fixtures.Runtime r = Fixtures.base();
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), false);
        String create = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"create\","
                + "\"args\":[{\"name\":\"%s\"}],\"context\":{\"default_vip\":true}}}";
        int p1 = ((Number) Json.object(srv.handleJsonRpc(String.format(create, "A")).json())
                .get("result")).intValue();
        int p2 = ((Number) Json.object(srv.handleJsonRpc(String.format(create, "B")).json())
                .get("result")).intValue();
        RpcServer.Reply read = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"read\","
                + "\"args\":[[" + p1 + "],[\"vip\"]]}}");
        eq(read.status(), 200);
        isTrue("default_vip from context is applied on create",
                Boolean.TRUE.equals(((Map<?, ?>) ((List<?>) Json.object(read.json()).get("result")).get(0))
                        .get("vip")));

        srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"write\","
                + "\"args\":[[" + p2 + "],{\"active\":false}]}}");
        String search = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"search\",\"args\":[[]]%s}}";
        String activeOnly = Json.object(srv.handleJsonRpc(String.format(search, "")).json())
                .get("result").toString();
        isTrue("default search excludes archived row", activeOnly.contains(String.valueOf(p1))
                && !activeOnly.contains(String.valueOf(p2)));
        String all = Json.object(srv.handleJsonRpc(
                String.format(search, ",\"context\":{\"active_test\":false}")).json())
                .get("result").toString();
        isTrue("context active_test=false includes archived row",
                all.contains(String.valueOf(p1)) && all.contains(String.valueOf(p2)));
    }

    @Test("Given JSON-RPC default_get, name_create and onchange; then defaults, display name and onchange value are returned")
    public void rpcDefaultGetNameCreateAndOnchange() throws Exception {
        Fixtures.Runtime r = Fixtures.base();
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), false);
        RpcServer.Reply defaults = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"default_get\","
                + "\"args\":[[\"vip\",\"active\"]],\"context\":{\"default_vip\":true}}}");
        eq(defaults.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> def = (Map<String, Object>) Json.object(defaults.json()).get("result");
        eq(def.get("vip"), true);
        eq(def.get("active"), true);

        RpcServer.Reply created = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"name_create\",\"args\":[\"Quick\"]}}");
        eq(created.status(), 200);
        List<?> pair = (List<?>) Json.object(created.json()).get("result");
        eq(pair.size(), 2);
        eq(pair.get(1), "Quick");
        eq(r.env().read("res.partner", ((Number) pair.get(0)).intValue(), "name"), "Quick");

        RpcServer.Reply changed = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"onchange\","
                + "\"args\":[[{\"name\":\"Changed\"}],\"name\",{}]}}");
        eq(changed.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) Json.object(changed.json()).get("result");
        isTrue("onchange returns value", result.containsKey("value"));
    }

    @Test("Given a res-enabled server with a decimal.precision row; when I call precision_get; then configured digits and error for unknown names are returned")
    public void rpcPrecisionGet() throws Exception {
        Fixtures.Runtime r = res();
        Env env = resEnv(r);
        env.create(DecimalPrecisionDefs.MODEL, Map.of("name", "Account", "digits", 4));
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), false);
        RpcServer.Reply ok = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"decimal.precision\",\"method\":\"precision_get\","
                + "\"args\":[[],\"Account\"]}}");
        eq(ok.status(), 200);
        eq(Json.object(ok.json()).get("result"), 4);

        RpcServer.Reply missing = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"decimal.precision\",\"method\":\"precision_get\","
                + "\"args\":[\"Unknown Precision\"]}}");
        eq(missing.status(), 400);
        isTrue(String.valueOf(Json.object(missing.json()).get("error")).contains("unknown decimal precision"));
    }

    @Test("Given a res-enabled server with partners named Acme and Acme Tools; when I call name_search with ilike, = and an unsupported operator; then ilike matches both partners, = matches only the exact name, and the unsupported operator returns an error")
    public void rpcNameSearchOperator() throws Exception {
        Fixtures.Runtime r = res();
        Env env = resEnv(r);
        env.create("res.partner", Map.of("name", "Acme"));
        env.create("res.partner", Map.of("name", "Acme Tools"));
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), false);
        String defaultOp = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"name_search\",\"args\":[\"Acme\",[],10]}}";
        eq(((List<?>) Json.object(srv.handleJsonRpc(defaultOp).json()).get("result")).size(), 2);
        String exact = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"name_search\","
                + "\"args\":[\"Acme\",[],10,\"=\"]}}";
        List<?> rows = (List<?>) Json.object(srv.handleJsonRpc(exact).json()).get("result");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "Acme");
        String kwOp = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"name_search\","
                + "\"args\":[\"acme\",[],10],\"kwargs\":{\"operator\":\"=ilike\"}}}";
        eq(((List<?>) Json.object(srv.handleJsonRpc(kwOp).json()).get("result")).size(), 1);
        String bad = "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"name_search\","
                + "\"args\":[\"Acme\",[],10,\"in\"]}}";
        RpcServer.Reply denied = srv.handleJsonRpc(bad);
        eq(denied.status(), 400);
        isTrue(String.valueOf(Json.object(denied.json()).get("error"))
                .contains("unsupported name_search operator"));
    }

    @Test("Given a JSON-RPC server with meta models; when I post envelopes with truncated escapes, trailing content, non-object roots and deep nesting; then every response is 400 with a parseable JSON error and no stack trace or hostile echo, the generation is unchanged and a well-formed request still returns 200")
    public void rpcHostileEnvelopesFailClosed() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            List<String> hostile = List.of(
                    "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"x\\",
                    "{\"params\":{\"args\":[\"\\u12\"]}}",
                    "{\"params\":{\"args\":[\"\\uZZZZ\"]}}",
                    "[]", "42", "null", "{} {}",
                    "{" + "\"a\":".repeat(65) + "1" + "}".repeat(65),
                    "{\"params\":{\"args\":[1e999]}}",
                    "{\"params\":{\"args\":[\"a\u0001b\"]}}");
            for (String body : hostile) {
                HttpResponse<String> res = post(http, base, "/jsonrpc", body);
                eq(body, res.statusCode(), 400);
                Map<String, Object> error = Json.object(res.body());
                isTrue(error.containsKey("error"), res.body());
                String message = String.valueOf(error.get("error"));
                isFalse(message.contains("\tat ") || message.contains("at jodoo")
                        || message.contains("Exception"), message);
                isFalse(message.contains("under radix 16")
                        || message.contains("String index out of range")
                        || message.contains("cannot be cast"), message);
            }
            eq(r.mgr().generation(), 1L);
            eq(r.store().ids("res.partner").size(), 1);
            HttpResponse<String> ok = post(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.model.data\",\"method\":\"xmlid_to_res_id\","
                            + "\"args\":[\"base.partner_p1\"]}}");
            eq(ok.statusCode(), 200);
            eq(((Number) Json.object(ok.body()).get("result")).intValue(), pid);
        } finally {
            srv.stop();
        }
    }

    @Test("Given a JSON-RPC server with an echo method; when I echo non-finite numbers, raw control characters and unicode escapes; then non-finite numbers and raw control characters are rejected, and every response body is valid JSON without bare Infinity or NaN tokens")
    public void rpcHostilePayloadsNeverEmitInvalidJson() throws Exception {
        Fixtures.Runtime r = meta();
        r.mgr().addMethod("sale.order", "echo", (call, args) -> args.length == 0 ? "ok" : args[0]);
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true);
        String prefix = "{\"jsonrpc\":\"2.0\",\"params\":{\"model\":\"sale.order\","
                + "\"method\":\"echo\",\"args\":[[],";
        List<String> rejected = List.of("1e999", "-1e999", "\"a\u0001b\"");
        for (String payload : rejected) {
            RpcServer.Reply reply = srv.handleJsonRpc(prefix + payload + "]}}");
            eq(payload, reply.status(), 400);
            isTrue(Json.object(reply.json()).containsKey("error"), reply.json());
        }
        List<String> accepted = List.of("\"\\u0041\"", "\"line\\n\\t\"", "12", "-2.5");
        for (String payload : accepted) {
            RpcServer.Reply reply = srv.handleJsonRpc(prefix + payload + "]}}");
            eq(payload, reply.status(), 200);
            notNull(Json.object(reply.json()).get("result"));
        }
        List<String> bodies = new java.util.ArrayList<>();
        for (String payload : rejected) bodies.add(srv.handleJsonRpc(prefix + payload + "]}}").json());
        for (String payload : accepted) bodies.add(srv.handleJsonRpc(prefix + payload + "]}}").json());
        for (String body : bodies) {
            isFalse(body.contains(":Infinity") || body.contains(":NaN")
                    || body.contains("[Infinity") || body.contains("[NaN"), body);
            Json.object(body);
        }
    }
}
