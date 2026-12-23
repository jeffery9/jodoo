package jodoo.core.bdd;

import jodoo.core.Json;
import jodoo.core.RpcServer;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;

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
}
