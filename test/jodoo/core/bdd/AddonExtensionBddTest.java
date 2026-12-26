package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.worker.WorkerDefs;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/addon_extension.feature. */
public class AddonExtensionBddTest {
    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;

    @Before
    public void setup() {
        mgr = RegistryPresets.withResModels(WorkerDefs.defs());
        store = new MemoryStore();
        modules = new ModuleManager(mgr, store);
        AddonPackage.registerAll(modules);
    }

    private Env env() { return new Env(mgr.current(), store); }

    @Test("Given a registered extension addon that declares a field on res.partner; when the addon is installed through ModuleManager; then the composed partner model exposes the field and reads and writes it under the caller's ACL")
    public void addonAddsFieldToExistingCoreModel() throws Exception {
        isFalse(mgr.current().model("res.partner").fields.containsKey("loyalty_level"),
                "the core model must start without the addon field");
        long before = mgr.generation();
        eq(modules.install("extension_demo"), List.of("extension_demo"));
        isTrue(mgr.generation() > before, "install must publish a new generation");
        Model partner = mgr.current().model("res.partner");
        isTrue(partner.fields.containsKey("loyalty_level"), "additive field is missing");
        isTrue(partner.mods.contains("extension_demo"), "module attribution is missing");
        isTrue(mgr.current().defs().stream().anyMatch(d -> d.isExtension()
                && "extension_demo".equals(d.module)
                && "res.partner".equals(d.target())), "extension delta is missing");

        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada"));
        eq(env.read("res.partner", id, "loyalty_level"), 0);
        env.write("res.partner", List.of(id), Map.of("loyalty_level", 7));
        eq(env.read("res.partner", id, "loyalty_level"), 7);
        Env restricted = new Env(mgr.current(), store, 9, new AclService());
        throwsOf(AccessError.class, () -> restricted.write("res.partner", List.of(id),
                Map.of("loyalty_level", 9)));
        eq(env.read("res.partner", id, "loyalty_level"), 7);
    }

    @Test("Given the installed extension addon with a method layer on res.partner; when the inherited method is invoked through the composed registry; then the outermost addon layer delegates to the base layer and decorates its result")
    public void addonOverridesInheritedBaseMethodWithInvokeSuper() throws Exception {
        modules.install("extension_demo");
        eq(mgr.current().model("res.partner").methodChain("get_vat_label"),
                List.of("base", "extension_demo"));
        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada"));
        eq(env.invoke("res.partner", List.of(id), "get_vat_label"), "VAT/extension_demo");
    }

    @Test("Given an installed extension addon with a field, a method layer and a partner record; when the addon is uninstalled; then the field, method layer and addon module metadata are withdrawn while the partner record survives, and a fresh generation is published without the addon delta")
    public void uninstallWithdrawsExtensionDelta() throws Exception {
        modules.install("extension_demo");
        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada", "loyalty_level", 4));
        long installed = mgr.generation();
        Registry withdrawn = modules.uninstall("extension_demo");
        eq(withdrawn.generation, installed + 1);
        isTrue(mgr.generation() > installed, "uninstall must publish a new generation");
        Model partner = mgr.current().model("res.partner");
        isFalse(partner.fields.containsKey("loyalty_level"), "additive field was not withdrawn");
        eq(partner.methodChain("get_vat_label"), List.of("base"));
        isFalse(partner.mods.contains("extension_demo"), "module metadata was not withdrawn");
        isFalse(mgr.current().defs().stream().anyMatch(d -> d.isExtension()
                && "extension_demo".equals(d.module)), "extension delta survived uninstall");
        notNull(store.get("res.partner", id), "the foreign model's records must survive");
        eq(modules.installed(), List.of());
        Env after = env();
        eq(after.read("res.partner", id, "name"), "Ada");
        eq(after.invoke("res.partner", List.of(id), "get_vat_label"), "VAT");
    }

    @Test("Given an installed extension addon declaring both method kinds; when the methods are called through Env, JSON-RPC, the webclient protocol and addon controller routes; then model methods dispatch once with an empty recordset and no self field reads, and record methods receive the caller ids, reject an empty recordset and preserve the kind through invokeSuper")
    public void declaredMethodKindsGovernDispatch() throws Exception {
        modules.install("extension_demo");
        Model partner = mgr.current().model("res.partner");
        eq(partner.methodKind("extension_summary"), MethodKind.MODEL);
        eq(partner.methodKind("extension_label"), MethodKind.RECORD);
        eq(partner.methodKind("get_vat_label"), MethodKind.RECORD);
        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada"));
        eq(env.invoke("res.partner", List.of(id), "extension_summary"), "summary:MODEL:0");
        eq(env.invoke("res.partner", List.of(id), "extension_label"), "label:RECORD:1:Ada");
        eq(env.invoke("res.partner", List.of(id), "get_vat_label"), "VAT/extension_demo");
        throwsOf(IllegalStateException.class,
                () -> env.invoke("res.partner", List.of(id), "extension_self"));
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("res.partner", List.of(), "extension_label"));

        AclService acl = new AclService();
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true, null, acl, null);
        eq(Json.object(rpc.handleJsonRpc(rpcCall("extension_summary", "[]")).json())
                .get("result"), "summary:MODEL:0");
        eq(Json.object(rpc.handleJsonRpc(rpcCall("extension_label", "[[" + id + "]]")).json())
                .get("result"), "label:RECORD:1:Ada");
        eq(rpc.handleJsonRpc(rpcCall("extension_label", "[[]]")).status(), 400);

        modules.install("web");
        WebApp app = new WebApp(mgr, store, modules, acl);
        eq(Json.object(app.handle("POST", "/web/dataset/call_kw", null,
                webCall("extension_summary", "[]")).body()).get("result"), "summary:MODEL:0");
        eq(Json.object(app.handle("POST", "/web/dataset/call_kw", null,
                webCall("extension_label", "[[" + id + "]]")).body()).get("result"),
                "label:RECORD:1:Ada");
        eq(app.handle("POST", "/web/dataset/call_kw", null,
                webCall("extension_label", "[[]]")).status(), 400);

        AddonRouter router = new AddonRouter(mgr, store, modules, acl);
        AddonRouter.Result summary = router.dispatch("GET", "/extension/summary", null, null);
        eq(summary.status(), 200);
        eq(Json.object(summary.body()).get("result"), "summary:MODEL:0");
        AddonRouter.Result label = router.dispatch("GET", "/extension/label/" + id, null, null);
        eq(label.status(), 200);
        eq(Json.object(label.body()).get("result"), "label:RECORD:1:Ada");

        throwsOf(IllegalArgumentException.class, () -> new AddonCode.MethodSpec(
                "res.partner", "create", (c, a) -> 0, MethodKind.MODEL));
        throwsOf(IllegalArgumentException.class, () -> new AddonCode.MethodSpec(
                "res.partner", "extension_summary", (c, a) -> 0, null));
    }

    private static String rpcCall(String method, String args) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"res.partner\",\"method\":\"" + method + "\",\"args\":" + args + "}}";
    }

    private static String webCall(String method, String args) {
        return "{\"model\":\"res.partner\",\"method\":\"" + method + "\","
                + "\"args\":" + args + ",\"kwargs\":{},\"uid\":1}";
    }
}
