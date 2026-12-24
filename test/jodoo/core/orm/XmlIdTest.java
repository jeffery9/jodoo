package jodoo.core.orm;

import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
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

/** Odoo external identifiers (ir.model.data / xmlid) and their RPC / module integration. */
public class XmlIdTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    @Before
    public void setup() {
        mgr = RegistryPresets.withMetaModels(Fixtures.baseModels());
        store = new MemoryStore();
        env = new Env(mgr.current(), store);
    }

    private int partner(String name) throws Exception {
        return env.create("res.partner", Map.of("name", name));
    }

    @Test("ir.model.data is a queryable meta model with computed complete_name and reference")
    public void irModelDataShape() throws Exception {
        notNull(mgr.current().model(XmlIds.MODEL));
        isTrue(MetaModelDefs.isMetaModel(XmlIds.MODEL));
        isFalse(MetaModelDefs.isDeclarationModel(XmlIds.MODEL));
        int pid = partner("P1");
        XmlIds.Ref ref = XmlIds.register(env, "base.partner_1", "res.partner", pid, false);
        int id = ref.rowId();
        eq(env.read(XmlIds.MODEL, id, "complete_name"), "base.partner_1");
        eq(env.read(XmlIds.MODEL, id, "reference"), "res.partner," + pid);
        eq(env.read(XmlIds.MODEL, id, "noupdate"), false);
        notNull(env.read(XmlIds.MODEL, id, "date_init"));
        eq(env.nameGet(XmlIds.MODEL, List.of(id)).get(0).get("name"), "base.partner_1");
    }

    @Test("register and env.ref resolve module-qualified and __main__ xmlids")
    public void registerAndRef() throws Exception {
        int p1 = partner("P1");
        int p2 = partner("P2");
        XmlIds.Ref a = XmlIds.register(env, "base.partner_1", "res.partner", p1, false);
        XmlIds.Ref b = XmlIds.register(env, "custom_partner", "res.partner", p2, false);
        eq(a.module(), "base");
        eq(a.name(), "partner_1");
        eq(a.completeName(), "base.partner_1");
        eq(a.reference(), "res.partner," + p1);
        eq(b.module(), XmlIds.MAIN_MODULE);
        eq(b.completeName(), "__main__.custom_partner");

        eq(env.ref("base.partner_1").resId(), p1);
        eq(env.refId("base.partner_1"), p1);
        eq(env.ref("custom_partner").resId(), p2);
        eq(XmlIds.objectReference(env, "base.partner_1"), List.of("res.partner", p1));
        eq(XmlIds.find(env, "custom_partner").completeName(), "__main__.custom_partner");
        isNull(XmlIds.find(env, "base.missing"));
        throwsOf(IllegalArgumentException.class, () -> env.ref("base.missing"));
        eq(a.recordSet(env).ensureOne(), p1);
        eq(a.recordSet(env).read("name").get(0).get("name"), "P1");
    }

    @Test("externalId reverse lookup prefers module xmlids over __main__")
    public void reverseLookup() throws Exception {
        int p1 = partner("P1");
        XmlIds.register(env, "base.partner_1", "res.partner", p1, false);
        XmlIds.register(env, "alias_partner", "res.partner", p1, false);
        eq(XmlIds.externalId(env, "res.partner", p1), "base.partner_1");
        isNull(XmlIds.externalId(env, "res.partner", 9999));
        size(XmlIds.all(env), 2);
    }

    @Test("register upserts, noupdate is sticky, and protected targets cannot be retargeted")
    public void upsertAndNoupdate() throws Exception {
        int p1 = partner("P1");
        int p2 = partner("P2");
        XmlIds.Ref first = XmlIds.register(env, "base.partner_1", "res.partner", p1, false);
        XmlIds.Ref same = XmlIds.register(env, "base.partner_1", "res.partner", p1, false);
        eq(same.rowId(), first.rowId());
        eq(same.resId(), p1);

        XmlIds.Ref moved = XmlIds.register(env, "base.partner_1", "res.partner", p2, false);
        eq(moved.rowId(), first.rowId());
        eq(moved.resId(), p2);

        XmlIds.Ref locked = XmlIds.register(env, "base.locked", "res.partner", p1, true);
        isTrue(locked.noupdate());
        XmlIds.Ref stillLocked = XmlIds.register(env, "base.locked", "res.partner", p1, false);
        isTrue(stillLocked.noupdate());
        throwsOf(IllegalStateException.class,
                () -> XmlIds.register(env, "base.locked", "res.partner", p2, false));
        eq(env.ref("base.locked").resId(), p1);
    }

    @Test("register and direct write reject invalid names, models and missing targets")
    public void validation() throws Exception {
        int p1 = partner("P1");
        throwsOf(IllegalArgumentException.class, () -> XmlIds.split(""));
        throwsOf(IllegalArgumentException.class, () -> XmlIds.split("BadModule.name"));
        throwsOf(IllegalArgumentException.class, () -> XmlIds.split("base.bad name"));
        throwsOf(IllegalArgumentException.class,
                () -> XmlIds.register(env, "base.p", "unknown.model", p1, false));
        throwsOf(IllegalArgumentException.class,
                () -> XmlIds.register(env, "base.p", XmlIds.MODEL, 9999, false));
        isNull(XmlIds.find(env, "base.p"));

        XmlIds.Ref x = XmlIds.register(env, "base.p", "res.partner", p1, false);
        throwsOf(IllegalArgumentException.class, () -> XmlIds.validateWrite(env, List.of(x.rowId()),
                Map.of("model", "unknown.model")));
        throwsOf(IllegalArgumentException.class, () -> XmlIds.validateWrite(env, List.of(x.rowId()),
                Map.of("res_id", 9999)));
        env.write(XmlIds.MODEL, List.of(x.rowId()), Map.of("noupdate", true));
        throwsOf(IllegalStateException.class, () -> XmlIds.validateWrite(env, List.of(x.rowId()),
                Map.of("res_id", partner("P2"))));
    }

    @Test("unlink and forget remove mappings without deleting target records")
    public void unlinkAndForget() throws Exception {
        int p1 = partner("P1");
        XmlIds.register(env, "base.p1", "res.partner", p1, false);
        XmlIds.register(env, "alias_p1", "res.partner", p1, false);
        isTrue(XmlIds.unlink(env, "base.p1"));
        isFalse(XmlIds.unlink(env, "base.p1"));
        isNull(XmlIds.find(env, "base.p1"));
        eq(XmlIds.externalId(env, "res.partner", p1), "__main__.alias_p1");
        eq(XmlIds.forget(env, "res.partner", p1), 1);
        size(XmlIds.all(env), 0);
        eq(env.read("res.partner", p1, "name"), "P1");
    }

    @Test("module data xmlids survive upgrade with noupdate and are removed on uninstall")
    public void moduleDataIntegration() throws Exception {
        ModuleManager modules = new ModuleManager(mgr, store);
        modules.register(ModuleManifest.builder("demo")
                .data("partner_1", "res.partner", Map.of("name", "Alice"))
                .data("partner_locked", "res.partner", Map.of("name", "Bob"), true)
                .build());
        modules.install("demo");
        Env e = new Env(mgr.current(), store);
        int a = e.ref("demo.partner_1").resId();
        int b = e.ref("demo.partner_locked").resId();
        eq(e.read("res.partner", a, "name"), "Alice");
        eq(e.read("res.partner", b, "name"), "Bob");
        eq(e.read(XmlIds.MODEL, e.ref("demo.partner_locked").rowId(), "noupdate"), true);

        modules.update(ModuleManifest.builder("demo")
                .data("partner_1", "res.partner", Map.of("name", "Alice v2"))
                .data("partner_locked", "res.partner", Map.of("name", "Bob v2"), true)
                .data("partner_new", "res.partner", Map.of("name", "Carol"))
                .build());
        e = new Env(mgr.current(), store);
        eq(e.read("res.partner", a, "name"), "Alice v2");
        eq(e.read("res.partner", b, "name"), "Bob");
        int c = e.ref("demo.partner_new").resId();
        eq(e.read("res.partner", c, "name"), "Carol");

        modules.uninstall("demo");
        e = new Env(mgr.current(), store);
        isNull(e.store.get("res.partner", a));
        isNull(e.store.get("res.partner", b));
        isNull(e.store.get("res.partner", c));
        size(XmlIds.all(e), 0);
    }

    @Test("jsonrpc exposes Odoo xmlid methods and ir.model.data CRUD")
    public void rpcEndpoints() throws Exception {
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            int pid = partner("P1");

            HttpResponse<String> created = rpc(http, base, XmlIds.MODEL, "create",
                    "[{\"module\":\"base\",\"name\":\"partner_1\",\"model\":\"res.partner\",\"res_id\":" + pid + "}]");
            eq(created.statusCode(), 200);
            int rowId = ((Number) Json.object(created.body()).get("result")).intValue();
            notNull(env.store.get(XmlIds.MODEL, rowId));

            HttpResponse<String> dup = rpc(http, base, XmlIds.MODEL, "create",
                    "[{\"module\":\"base\",\"name\":\"partner_1\",\"model\":\"res.partner\",\"res_id\":" + pid + "}]");
            eq(dup.statusCode(), 400);

            HttpResponse<String> toId = rpc(http, base, XmlIds.MODEL, "xmlid_to_res_id",
                    "[\"base.partner_1\"]");
            eq(toId.statusCode(), 200);
            eq(Json.object(toId.body()).get("result"), pid);

            HttpResponse<String> ref = rpc(http, base, "ir.model.data", "ref", "[\"base.partner_1\"]");
            eq(ref.statusCode(), 200);
            eq(((Map<?, ?>) Json.object(ref.body()).get("result")).get("complete_name"), "base.partner_1");

            HttpResponse<String> objRef = rpc(http, base, XmlIds.MODEL, "get_object_reference",
                    "[\"base\", \"partner_1\"]");
            eq(objRef.statusCode(), 200);
            eq(Json.object(objRef.body()).get("result"), List.of("res.partner", pid));

            HttpResponse<String> rev = rpc(http, base, XmlIds.MODEL, "get_xml_id",
                    "[\"res.partner\", " + pid + "]");
            eq(rev.statusCode(), 200);
            eq(Json.object(rev.body()).get("result"), "base.partner_1");

            HttpResponse<String> reg = rpc(http, base, XmlIds.MODEL, "register_xmlid",
                    "[\"base.partner_2\", \"res.partner\", " + pid + ", true]");
            eq(reg.statusCode(), 200);
            isTrue((Boolean) ((Map<?, ?>) Json.object(reg.body()).get("result")).get("noupdate"));

            HttpResponse<String> badWrite = rpc(http, base, XmlIds.MODEL, "write",
                    "[[" + rowId + "], {\"res_id\": 9999}]");
            eq(badWrite.statusCode(), 400);

            HttpResponse<String> unlinked = rpc(http, base, XmlIds.MODEL, "unlink_xmlid",
                    "[\"base.partner_2\"]");
            eq(unlinked.statusCode(), 200);
            eq(Json.object(unlinked.body()).get("result"), true);
            isNull(XmlIds.find(new Env(mgr.current(), store), "base.partner_2"));
        } finally {
            srv.stop();
        }
    }

    @Test("xmlid operations fail fast when ir.model.data is not registered")
    public void requiresMetaModels() {
        RegistryManager plain = new RegistryManager(Fixtures.tinyModels());
        Env e = new Env(plain.current(), new MemoryStore());
        throwsOf(IllegalArgumentException.class, () -> XmlIds.ref(e, "base.partner_1"));
        throwsOf(IllegalArgumentException.class,
                () -> XmlIds.register(e, "base.p", "t.item", 1, false));
    }

    private static HttpResponse<String> rpc(HttpClient http, String base, String model,
                                            String method, String args) throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + "/jsonrpc"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                                + "\"params\":{\"model\":\"" + model + "\",\"method\":\"" + method
                                + "\",\"args\":" + args + "}}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
