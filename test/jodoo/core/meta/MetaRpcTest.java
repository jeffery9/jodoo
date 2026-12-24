package jodoo.core.meta;

import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.module.ModuleManager;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** HTTP endpoints for meta-model introspection and record-driven evolution. */
public class MetaRpcTest {
    private RegistryManager mgr;
    private Store store;
    private RpcServer srv;
    private HttpClient http;
    private String base;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withMetaModels(Fixtures.tinyModels());
        store = new MemoryStore();
        srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true);
        int port = srv.start(0);
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        base = "http://127.0.0.1:" + port;
    }

    @After
    public void teardown() { if (srv != null) srv.stop(); }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> rpc(String model, String method, String args) throws Exception {
        return post("/jsonrpc", "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                + "\"model\":\"" + model + "\",\"method\":\"" + method + "\",\"args\":" + args + "}}");
    }

    private int modelId(String model) {
        for (Map<String, Object> row : new Env(mgr.current(), store)
                .searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (model.equals(row.get("model"))) return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    @Test("meta rpc reads introspection and evolves schema through ir.model records")
    public void metaRpcEvolution() throws Exception {
        HttpResponse<String> read = rpc("ir.model", "search_read",
                "[[[\"model\",\"=\",\"ir.model\"]],[\"model\",\"state\"]]");
        eq(read.statusCode(), 200);
        List<?> rows = (List<?>) Json.object(read.body()).get("result");
        size(rows, 1);
        eq(((Map<?, ?>) rows.get(0)).get("state"), "base");

        HttpResponse<String> create = rpc("ir.model", "create",
                "[{\"model\":\"x.ticket\",\"name\":\"Ticket\",\"rec_name\":\"title\","
                        + "\"fields\":[{\"name\":\"title\",\"ttype\":\"char\",\"required\":true},"
                        + "{\"name\":\"priority\",\"ttype\":\"integer\",\"default\":1}]}]");
        eq(create.statusCode(), 200);
        eq(Json.object(create.body()).get("generation"), 2);
        notNull(mgr.current().model("x.ticket"));
        HttpResponse<String> created = rpc("x.ticket", "create", "[{\"title\":\"T-1\"}]");
        eq(created.statusCode(), 200);
        int tid = ((Number) Json.object(created.body()).get("result")).intValue();
        eq(Json.object(rpc("x.ticket", "read", "[[" + tid + "],[\"priority\"]]").body())
                .get("result") instanceof List<?> l ? ((Map<?, ?>) l.get(0)).get("priority") : null, 1);

        HttpResponse<String> fieldCreate = rpc("ir.model.fields", "create",
                "[{\"model_id\":" + modelId("x.ticket")
                        + ",\"name\":\"x_flag\",\"ttype\":\"boolean\"}]");
        eq(fieldCreate.statusCode(), 200);
        eq(Json.object(fieldCreate.body()).get("generation"), 3);
        notNull(mgr.current().model("x.ticket").fields.get("x_flag"));

        HttpResponse<String> fieldWrite = rpc("ir.model.fields", "write",
                "[[" + fieldId("x.ticket", "x_flag") + "],{\"field_description\":\"Flag\"}]");
        eq(fieldWrite.statusCode(), 200);
        eq(mgr.current().model("x.ticket").fields.get("x_flag").label, "Flag");

        HttpResponse<String> fieldUnlink = rpc("ir.model.fields", "unlink",
                "[[" + fieldId("x.ticket", "x_flag") + "]]");
        eq(fieldUnlink.statusCode(), 200);
        isNull(mgr.current().model("x.ticket").fields.get("x_flag"));

        HttpResponse<String> bad = rpc("ir.model.fields", "create",
                "[{\"model_id\":" + modelId("x.ticket")
                        + ",\"name\":\"bad\",\"ttype\":\"selection\"}]");
        eq(bad.statusCode(), 400);
        eq(mgr.generation(), 5L);
        isNull(mgr.current().model("x.ticket").fields.get("bad"));
    }

    @Test("admin meta actions describe, define, sync and reload")
    public void adminMetaActions() throws Exception {
        HttpResponse<String> describe = post("/admin", "{\"action\":\"get_meta_models\"}");
        eq(describe.statusCode(), 200);
        isTrue(((List<?>) Json.object(describe.body()).get("meta_models")).size() > 0);

        HttpResponse<String> define = post("/admin", "{\"action\":\"define_model\","
                + "\"model\":\"x.log\",\"fields\":[{\"name\":\"msg\",\"ttype\":\"text\"}]}");
        eq(define.statusCode(), 200);
        eq(Json.object(define.body()).get("generation"), 2);
        notNull(mgr.current().model("x.log"));

        HttpResponse<String> sync = post("/admin", "{\"action\":\"meta_sync\"}");
        eq(sync.statusCode(), 200);
        HttpResponse<String> reload = post("/admin", "{\"action\":\"meta_reload\"}");
        eq(reload.statusCode(), 200);
        eq(Json.object(reload.body()).get("generation"), 3);
        notNull(mgr.current().model("x.log"));
    }

    private int fieldId(String model, String field) {
        int mid = modelId(model);
        for (Map<String, Object> row : new Env(mgr.current(), store)
                .searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of()))
            if (((Number) row.get("model_id")).intValue() == mid && field.equals(row.get("name")))
                return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing field row: " + field);
    }
}
