package jodoo.core.web;

import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrDefs;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;
import jodoo.core.res.ResDefs;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Unit-level verification of the webclient protocol endpoints and guards. */
public class WebClientProtocolTest {
    private static WebApp app() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService());
    }

    @Test("The session endpoint rejects invalid actions and non-positive uid")
    public void sessionGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("POST", "/web/session", null,
                "{\"action\":\"drop_database\"}").status(), 400);
        eq(a.handle("POST", "/web/session", null,
                "{\"action\":\"set_uid\",\"uid\":0}").status(), 400);
        eq(a.handle("GET", "/web/session", "uid=abc", null).status(), 200);
        eq(Json.object(a.handle("GET", "/web/session", "uid=abc", null).body()).get("uid"), 1);
    }

    @Test("The action endpoint rejects unknown action models and missing ids")
    public void actionGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web/action/load", "action_model=no.such.action&action_id=1", null).status(), 400);
        eq(a.handle("GET", "/web/action/load", "action_model=" + IrDefs.IR_ACTIONS_ACT_WINDOW, null).status(), 400);
    }

    @Test("Dataset search_read validates domain, limit and offset")
    public void datasetQueryGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web/dataset/search_read", "model=res.partner&domain=not-json", null).status(), 400);
        eq(a.handle("GET", "/web/dataset/search_read", "model=res.partner&limit=-1", null).status(), 400);
        eq(a.handle("GET", "/web/dataset/search_read", "model=res.partner&offset=-1", null).status(), 400);
        eq(a.handle("GET", "/web/dataset/read_group", "model=res.partner", null).status(), 400);
        eq(a.handle("GET", "/web/dataset/load_views", "model=res.partner&views=unknown", null).status(), 400);
    }

    @Test("Dataset call_kw rejects malformed payloads and empty bodies")
    public void callKwPayloadGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("POST", "/web/dataset/call_kw", null, "").status(), 400);
        eq(a.handle("POST", "/web/dataset/call_kw", null,
                Json.stringify(Map.of("model", "res.partner"))).status(), 400);
        eq(a.handle("POST", "/web/dataset/call_kw", null,
                Json.stringify(Map.of("model", "res.partner", "method", "create",
                        "args", List.of()))).status(), 400);
    }

    @Test("The web client protocol rejects write methods over GET")
    public void methodGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web/dataset/call_kw", null, null).status(), 405);
        eq(a.handle("POST", "/web/dataset/search_read", null, "{}").status(), 405);
    }

    @Test("The profile endpoint requires an explicit uid matching the session uid")
    public void profileUidGuard() throws Exception {
        WebApp a = app();
        eq(a.handle("POST", "/web/profile", null,
                "{\"values\":{\"name\":\"Anon\"}}").status(), 400);
        eq(a.handle("POST", "/web/profile", "uid=1",
                "{\"uid\":2,\"values\":{\"name\":\"Other\"}}").status(), 400);
        eq(a.handle("POST", "/web/profile", "uid=bad",
                "{\"uid\":1,\"values\":{\"name\":\"Self\"}}").status(), 400);
    }

    @Test("The profile endpoint serves a virtual superuser identity when no res.users row exists")
    public void virtualSuperuserProfile() throws Exception {
        WebApp a = app();
        WebApp.Response read = a.handle("GET", "/web/profile", "uid=1", null);
        eq(read.status(), 200);
        Map<String, Object> profile = Json.object(read.body());
        eq(profile.get("uid"), 1);
        isTrue("Administrator".equals(profile.get("name")),
                "virtual superuser must expose a friendly display name");
        isTrue(String.valueOf(profile.get("arch")).contains("name"),
                "virtual superuser profile must still provide an editable form arch");
        WebApp.Response write = a.handle("POST", "/web/profile", "uid=1",
                "{\"uid\":1,\"values\":{\"name\":\"Chief Admin\",\"email\":\"admin@example.com\"}}");
        eq(write.status(), 200);
        Map<String, Object> updated = Json.object(write.body());
        eq(updated.get("name"), "Chief Admin");
        eq(updated.get("email"), "admin@example.com");
    }

    @Test("Dataset call_kw uses the shared method dispatcher for metadata, defaults and name search")
    public void callKwSharedDispatch() throws Exception {
        WebApp a = app();
        Map<String, Object> fieldsGet = Map.of("model", ResDefs.RES_PARTNER, "method", "fields_get",
                "args", List.of(), "kwargs", Map.of(), "uid", 1);
        WebApp.Response fg = a.handle("POST", "/web/dataset/call_kw", null, Json.stringify(fieldsGet));
        eq(fg.status(), 200);
        Object fgResult = Json.object(fg.body()).get("result");
        isTrue(fgResult instanceof Map<?, ?>);
        isTrue(((Map<?, ?>) fgResult).get("name") instanceof Map<?, ?>,
                "fields_get returns field metadata keyed by field name");

        Map<String, Object> defaults = Map.of("model", ResDefs.RES_PARTNER, "method", "default_get",
                "args", List.of(List.of("name")), "kwargs", Map.of(), "uid", 1);
        WebApp.Response dg = a.handle("POST", "/web/dataset/call_kw", null, Json.stringify(defaults));
        eq(dg.status(), 200);
        isTrue(Json.object(dg.body()).get("result") instanceof Map<?, ?>);

        Map<String, Object> nameSearch = Map.of("model", ResDefs.RES_PARTNER, "method", "name_search",
                "args", List.of(""), "kwargs", Map.of("operator", "ilike"), "uid", 1);
        WebApp.Response ns = a.handle("POST", "/web/dataset/call_kw", null, Json.stringify(nameSearch));
        eq(ns.status(), 200);
        isTrue(Json.object(ns.body()).get("result") instanceof List<?>);
    }
}
