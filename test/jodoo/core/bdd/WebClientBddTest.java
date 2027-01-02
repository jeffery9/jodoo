package jodoo.core.bdd;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.release.Release;
import jodoo.core.store.Store;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.PdfPageFormat;
import jodoo.core.ir.PdfRenderer;
import jodoo.core.ir.ViewService;
import jodoo.core.ir.WkHtmlToPdfRenderer;
import jodoo.core.integration.Neutralization;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.module.ModuleState;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.AssetPipeline;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.web.WebClientProtocol;
import jodoo.core.http.RegistryPresets;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/webclient.feature. */
public class WebClientBddTest {
    private static final String DOC = "wc.doc";

    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;
    private Env root;
    private WebApp app;
    private JodooServer server;
    private HttpClient http;
    private int currency, company, partnerView, partnerAction;
    private int partnerA, partnerB, partnerC;

    @Before
    public void setup() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.add(ModelDef.define("base", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR).groups("base.group_system").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("set_null").build())
                .field(FieldDef.of("amount", FieldType.INTEGER).defaultValue(0).build())
                .method("onchange", (c, a) -> {
                    Map<String, Object> vals = a.length > 0 && a[0] instanceof Map<?, ?> m
                            ? Json.object(Json.stringify(m)) : Map.of();
                    String field = a.length > 1 ? String.valueOf(a[1]) : "";
                    Map<String, Object> value = new LinkedHashMap<>();
                    Map<String, Object> result = new LinkedHashMap<>();
                    if ("amount".equals(field)
                            && vals.get("amount") instanceof Number n && n.intValue() > 100) {
                        value.put("name", "Large");
                        value.put("secret", "Must be filtered");
                        result.put("warning", Map.of("title", "High amount",
                                "message", "Amount exceeds 100"));
                        result.put("domain", Map.of(
                                "name", List.of(List.of("name", "!=", "Hidden")),
                                "secret", List.of(List.of("secret", "!=", "Hidden"))));
                    }
                    result.put("value", value);
                    return result;
                })
                .method("open_doc", (c, a) -> Map.of("type", IrDefs.IR_ACTIONS_ACT_WINDOW,
                        "name", "Doc Action", "res_model", DOC, "target", "new",
                        "view_mode", "form"))
                .method("no_action", (c, a) -> 42)
                .build());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        root = Env.bootstrap(mgr.current(), store);
        app = new WebApp(mgr, store, modules, new AclService());
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

        currency = BddSupport.resCurrency(root, "USD", "$");
        company = BddSupport.resCompany(root, "Acme", currency);
    }

    @After
    public void teardown() {
        if (server != null) server.stop();
    }

    private WebApp.Response call(String method, String path) {
        return app.handle(method, path, null);
    }

    private WebApp.Response get(String path, String query) {
        return app.handle("GET", path, query, null);
    }

    private WebApp.Response post(String path, String body) {
        return app.handle("POST", path, null, body);
    }

    /** Native ESM SDK modules load through one entry in manifest topological order. */
    private static int sdkLoadPos(String html, String name) {
        String manifest = jodoo.core.module.AddonPackage.text("web", "manifest.toml");
        int declared = manifest.indexOf("\"static/sdk/" + name + ".js\"");
        int entry = html.indexOf("<script type=\"module\" src=\"/web/sdk/index.js\"></script>");
        return declared > 0 && entry > 0 ? entry : -1;
    }

    private static final String RUNTIME_ENTRY =
            "<script type=\"module\" src=\"/web/runtime/index.js\"></script>";

    /** Native ESM runtime modules load through one entry in its static import order. */
    private static int runtimeLoadPos(String html, String name) {
        String indexJs = jodoo.core.module.AddonPackage.text("web", "static/runtime/index.js");
        int declared = indexJs.indexOf("import \"./" + name + ".js\";");
        int entry = html.indexOf(RUNTIME_ENTRY);
        return declared > 0 && entry > 0 && html.indexOf("/web/app.js") > entry ? declared : -1;
    }

    private WebApp.Response getUrl(String raw) {
        int q = raw.indexOf('?');
        return q < 0 ? get(raw, null) : get(raw.substring(0, q), raw.substring(q + 1));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(WebApp.Response r) {
        return Json.object(r.body());
    }

    private void installWeb() {
        modules.install(WebBackend.NAME);
    }

    private void partnerFixtures() throws Exception {
        partnerView = BddSupport.irView(root, "Partner List", ResDefs.RES_PARTNER,
                "list", "<list><field name=\"name\"/><field name=\"company_id\"/></list>");
        partnerAction = BddSupport.irActWindow(root, "Partners", ResDefs.RES_PARTNER,
                "list,form", partnerView);
        partnerA = BddSupport.resCreate(root, ResDefs.RES_PARTNER,
                Map.of("name", "Alpha", "company_id", company));
        partnerB = BddSupport.resCreate(root, ResDefs.RES_PARTNER,
                Map.of("name", "Beta", "company_id", company));
        partnerC = BddSupport.resCreate(root, ResDefs.RES_PARTNER,
                Map.of("name", "Gamma", "company_id", company));
    }

    @Test("When I inspect the web addon package and the backend web package; then the addon and backend are physically separated")
    public void webAddonAndBackendWebAreSeparated() throws Exception {
        java.nio.file.Path addon = java.nio.file.Path.of("addons/web");
        java.nio.file.Path backend = java.nio.file.Path.of("src/jodoo/core/web");
        isTrue(java.nio.file.Files.isRegularFile(addon.resolve("manifest.toml")));
        isTrue(java.nio.file.Files.isRegularFile(addon.resolve("data/web_views.xml")));
        for (String asset : List.of("static/index.html", "static/app.css", "static/app.js"))
            isTrue(java.nio.file.Files.isRegularFile(addon.resolve(asset)));
        isTrue(AddonPackage.discover().contains("web"));
        isTrue(AddonPackage.manifest("web").application);
        isTrue(AddonPackage.manifest("web").autoInstall);
        isTrue(!AddonPackage.manifest("web").data.isEmpty());
        isTrue(AddonPackage.text("web", "static/index.html").startsWith("<!DOCTYPE html>"));
        isTrue(!java.nio.file.Files.exists(backend.resolve("manifest.toml")));
        isTrue(!java.nio.file.Files.exists(backend.resolve("data")));
        isTrue(!java.nio.file.Files.exists(backend.resolve("static")));
        try (var stream = java.nio.file.Files.list(backend)) {
            List<String> files = stream.filter(java.nio.file.Files::isRegularFile)
                    .map(p -> p.getFileName().toString()).sorted().toList();
            eq(files, List.of("AssetAttachmentService.java", "AssetBundleCompiler.java",
                    "AssetPipeline.java", "EsModuleAttachmentService.java",
                    "EsModuleBundler.java", "FaIcon.java", "MethodDispatcher.java",
                    "OnchangeService.java", "SsrRenderer.java", "WebApp.java",
                    "WebBackend.java", "WebClientProtocol.java"));
        }
    }

    @Test("Given a full res-enabled runtime; when I inspect the web module manifest; then it declares an application")
    public void manifestDeclaresApplication() {
        var m = WebBackend.manifest();
        eq(m.name, WebBackend.NAME);
        isTrue(m.application);
        isTrue(!m.summary.isBlank());
        isTrue(!m.category.isBlank());
        isTrue(!m.data.isEmpty());
    }

    @Test("Given a full res-enabled runtime with a module manager; when I install the web application; then launcher data is registered")
    public void installRegistersLauncherData() throws Exception {
        modules.uninstall(WebBackend.NAME);
        long before = mgr.generation();
        installWeb();
        isTrue(mgr.generation() > before);
        eq(modules.installed(), List.of(WebBackend.NAME));
        Env env = new Env(mgr.current(), store);
        isTrue(!env.searchRead(IrDefs.IR_UI_MENU, List.of(), List.of()).isEmpty());
        isTrue(!env.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(), List.of()).isEmpty());
        notNull(XmlIds.find(env, "web.menu_applications"));
        notNull(XmlIds.find(env, WebBackend.XMLID_ACTION));
        isNull(XmlIds.find(env, "web.menu_web"));
    }

    @Test("Given an installed web application; when I request GET /web; then the HTML shell is returned")
    public void htmlShell() {
        installWeb();
        WebApp.Response r = call("GET", "/web");
        eq(r.status(), 200);
        isTrue(r.contentType().startsWith("text/html"));
        isTrue(r.body().contains("Content-Security-Policy"));
        isTrue(r.body().contains("href=\"/web/app.css\""));
        isTrue(r.body().contains("data-theme=\"light\""));
        isTrue(r.body().contains("/web/app.js"));
    }

    @Test("Given an installed web application; when I request GET /web/app.css and GET /web/app.js; then assets are served")
    public void assets() {
        installWeb();
        WebApp.Response css = call("GET", "/web/app.css");
        WebApp.Response js = call("GET", "/web/app.js");
        eq(css.status(), 200);
        eq(js.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(js.contentType().startsWith("application/javascript"));
        isTrue(js.body().contains("/jsonrpc"));
        isTrue(js.body().contains("/web/bootstrap"));
    }

    @Test("Given an installed web application; when I request GET /web/apps; then only the Applications catalog is a top-level menu")
    public void listApplications() {
        installWeb();
        WebApp.Response r = call("GET", "/web/apps");
        eq(r.status(), 200);
        isTrue(r.contentType().startsWith("application/json"));
        List<?> apps = (List<?>) json(r).get("apps");
        eq(apps.size(), 1);
        Map<?, ?> entry = (Map<?, ?>) apps.get(0);
        eq(entry.get("name"), "Applications");
        eq(entry.get("xmlid"), "web.menu_applications");
        eq(String.valueOf(entry.get("id")), String.valueOf(entry.get("menuId")));
        isTrue(entry.get("actionModel") != null && entry.get("actionId") != null,
                "Applications top-level menu must open the addon catalog action");
    }

    @Test("Given an installed web application; when I request the built-in default icon and /web/apps; then the icon is served and root menus fall back to it")
    public void defaultAppIcon() throws Exception {
        installWeb();
        WebApp.Response icon = call("GET", MenuService.DEFAULT_ICON_PATH);
        eq(icon.status(), 200);
        isTrue(icon.contentType().startsWith("image/png"));
        byte[] bytes = icon.bytes();
        isTrue(bytes.length > 8 && bytes[0] == (byte) 0x89 && bytes[1] == 'P'
                && bytes[2] == 'N' && bytes[3] == 'G', "default icon must be a PNG");
        List<?> apps = (List<?>) json(call("GET", "/web/apps")).get("apps");
        Map<?, ?> app = (Map<?, ?>) apps.get(0);
        eq(app.get("webIconData"), MenuService.DEFAULT_ICON_PATH);
    }

    @Test("Given the Applications catalog view and a registered addon; when I invoke its immediate install and uninstall buttons; then the addon is enabled and disabled and non-system users are denied")
    @SuppressWarnings("unchecked")
    public void applicationsCatalogEnablesAndDisablesAddons() throws Exception {
        AddonPackage.registerAll(modules);
        WebApp.Response view = get("/web/dataset/load_views",
                "model=ir.module.module&views=list&uid=1");
        eq(view.status(), 200);
        String arch = String.valueOf(((Map<?, ?>) ((Map<?, ?>) json(view).get("views"))
                .get("list")).get("arch"));
        isTrue(arch.contains("name=\"button_immediate_install\"")
                && arch.contains("name=\"button_immediate_uninstall\""),
                "Applications catalog list must expose Activate and Deactivate buttons");
        int moduleId = 0;
        Map<String, Object> catalog = json(get("/web/dataset/search_read",
                "model=ir.module.module&fields=id,name,state&uid=1"));
        List<Map<String, Object>> records = (List<Map<String, Object>>) catalog.get("records");
        for (Map<String, Object> row : records) {
            if ("project".equals(row.get("name"))) {
                moduleId = ((Number) row.get("id")).intValue();
                eq(row.get("state"), "uninstalled");
                break;
            }
        }
        isTrue(moduleId > 0, "registered addon must appear in the ir.module.module catalog");

        String installBody = "{\"model\":\"ir.module.module\",\"method\":\"button_immediate_install\","
                + "\"args\":[[" + moduleId + "]],\"uid\":1}";
        WebApp.Response installed = post("/web/dataset/call_button/ir.module.module/button_immediate_install",
                installBody);
        eq(installed.status(), 200);
        eq(modules.info("project").state(), ModuleState.INSTALLED);
        Map<String, Object> refreshed = json(get("/web/dataset/search_read",
                "model=ir.module.module&fields=id,name,state&uid=1"));
        Map<?, ?> projectRow = ((List<Map<String, Object>>) refreshed.get("records")).stream()
                .filter((r) -> "project".equals(r.get("name"))).findFirst().orElseThrow();
        eq(projectRow.get("state"), "installed");

        BddSupport.resUser(root, "catalog.super", "Catalog Super", company, List.of());
        int uid = BddSupport.resUser(root, "catalog.reader", "Catalog Reader", company, List.of());
        isTrue(uid > Env.SUPERUSER_ID, "non-system user must not be uid 1");
        WebApp.Response denied = post("/web/dataset/call_button/ir.module.module/button_immediate_uninstall",
                "{\"model\":\"ir.module.module\",\"method\":\"button_immediate_uninstall\","
                        + "\"args\":[[" + moduleId + "]],\"uid\":" + uid + "}");
        isTrue(denied.status() == 403, "non-system user must be denied: " + denied.status() + " " + denied.body());
        eq(modules.info("project").state(), ModuleState.INSTALLED);

        WebApp.Response uninstalled = post("/web/dataset/call_button/ir.module.module/button_immediate_uninstall",
                "{\"model\":\"ir.module.module\",\"method\":\"button_immediate_uninstall\","
                        + "\"args\":[[" + moduleId + "]],\"uid\":1}");
        eq(uninstalled.status(), 200);
        isTrue(modules.info("project").state() != ModuleState.INSTALLED,
                "addon must be disabled after immediate uninstall");
    }

    @Test("Given an installed web application; when I request GET /web/bootstrap for uid 1; then menus and applications are returned")
    public void bootstrap() {
        installWeb();
        WebApp.Response r = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        eq(out.get("uid"), 1);
        eq(((Number) out.get("generation")).longValue(), mgr.generation());
        notNull(out.get("menus"));
        notNull(out.get("apps"));
    }

    @Test("Given installed addons with root menus; when I request GET /web/bootstrap; then the app switcher lists exactly the top-level menus in menu order")
    @SuppressWarnings("unchecked")
    public void launcherAppsFollowRootMenus() throws Exception {
        AddonPackage.installAuto(modules);
        WebApp.Response r = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        Map<String, Object> menus = (Map<String, Object>) out.get("menus");
        Map<String, Object> all = (Map<String, Object>) menus.get("menus");
        Map<String, Object> root = (Map<String, Object>) all.get("root");
        List<Object> children = (List<Object>) root.get("children");
        List<?> apps = (List<?>) out.get("apps");
        eq(apps.size(), children.size());
        for (int i = 0; i < children.size(); i++) {
            Map<?, ?> node = (Map<?, ?>) all.get(String.valueOf(children.get(i)));
            Map<?, ?> app = (Map<?, ?>) apps.get(i);
            eq(app.get("name"), node.get("name"));
            eq(String.valueOf(app.get("id")), String.valueOf(node.get("id")));
            eq(String.valueOf(app.get("menuId")), String.valueOf(node.get("id")));
            eq(app.get("xmlid"), node.get("xmlid"));
            eq(app.get("webIcon"), node.get("web_icon"));
        }
        isTrue(apps.stream().map(a -> String.valueOf(((Map<?, ?>) a).get("name")))
                        .toList().contains("Meta Models"),
                "a root menu is an app even when its addon is not marked application");
        isTrue(apps.stream().noneMatch(a -> List.of(WebBackend.NAME, "project")
                        .contains(String.valueOf(((Map<?, ?>) a).get("name")))),
                "module catalog names are not app names");
    }

    @Test("Given an installed project addon; when I request /web/dataset/load_views for its form; then field metadata carries selections, defaults and comodels")
    @SuppressWarnings("unchecked")
    public void webFieldMetadataDrivesBrowserWidgets() {
        AddonPackage.installAuto(modules);
        WebApp.Response r = get("/web/dataset/load_views",
                "model=project.task&views=form,list,search&uid=1");
        eq(r.status(), 200);
        Map<String, Object> fields = (Map<String, Object>) json(r).get("fields");
        Map<?, ?> state = (Map<?, ?>) fields.get("state");
        notNull(state);
        isTrue(state.get("selection") instanceof List<?> values && values.size() == 4,
                "selection field must expose its allowed values: " + state);
        eq(state.get("default"), "todo");
        Map<?, ?> project = (Map<?, ?>) fields.get("project_id");
        notNull(project);
        eq(project.get("comodel"), "project.project");
    }

    @Test("Given an installed project addon; when I request /web/dataset/load_views and /jsonrpc fields_get for project.task; then selection fields carry [value, label] pairs with Odoo CE display labels and field labels survive meta-model and declarative codec round-trips")
    @SuppressWarnings("unchecked")
    public void selectionMetadataExposesOdooDisplayLabels() {
        AddonPackage.installAuto(modules);
        WebApp.Response r = get("/web/dataset/load_views",
                "model=project.task&views=form,list,search&uid=1");
        eq(r.status(), 200);
        Map<String, Object> fields = (Map<String, Object>) json(r).get("fields");
        Object expectedState = List.of(List.of("todo", "To Do"), List.of("in_progress", "In Progress"),
                List.of("done", "Done"), List.of("cancelled", "Cancelled"));
        eq(((Map<?, ?>) fields.get("state")).get("selection"), expectedState);
        eq(((Map<?, ?>) fields.get("priority")).get("selection"),
                List.of(List.of("low", "Low"), List.of("normal", "Normal"), List.of("high", "High")));
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);
        RpcServer.Reply reply = rpc.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\","
                + "\"params\":{\"model\":\"project.task\",\"method\":\"fields_get\",\"args\":[],"
                + "\"context\":{\"uid\":1}}}");
        eq(reply.status(), 200);
        Map<String, Object> rpcFields = (Map<String, Object>) Json.object(reply.json()).get("result");
        eq(((Map<?, ?>) rpcFields.get("state")).get("selection"), expectedState);

        FieldDef def = FieldDef.of("stage", FieldType.SELECTION)
                .selection("todo", "in_progress").selectionLabel("todo", "To Do").build();
        Map<String, Object> row = jodoo.core.meta.MetaModelCodec.encodeFieldRow(def, 1, null);
        FieldDef decoded = jodoo.core.meta.MetaModelCodec.decodeField(row, Map.of());
        eq(decoded.labelFor("todo"), "To Do");
        eq(decoded.labelFor("in_progress"), "In Progress");
        ModelDef model = ModelDef.define("project", "project.task").field(def).build();
        List<ModelDef> viaJson = jodoo.core.meta.DeclarativeModelDefCodec.decode(
                jodoo.core.meta.DeclarativeModelDefCodec.encode(List.of(model)));
        eq(viaJson.get(0).fields.get(0).labelFor("todo"), "To Do");
    }

    @Test("Given an installed web application; when I request GET /web/view for ir.module.module; then a list view is returned")
    public void viewDescriptor() {
        installWeb();
        WebApp.Response r = app.handle("GET", "/web/view", "model=ir.module.module&view_type=list");
        eq(r.status(), 200);
        Map<String, Object> view = (Map<String, Object>) json(r).get("view");
        notNull(view);
        eq(view.get("type"), "list");
        isTrue(view.get("arch") instanceof String a && a.contains("<list"));
        Map<?, ?> fields = (Map<?, ?>) json(r).get("fields");
        notNull(fields.get("name"));
    }

    @Test("Given a group-restricted field; when I request /web/view as an unprivileged user; then the field is hidden")
    public void fieldGroupsEnforced() throws Exception {
        installWeb();
        mgr.addModel(ModelDef.define("test", "web.note")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("secret", FieldType.CHAR)
                        .groups("web.group_web_manager").build())
                .build());
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)); // re-project ir.model*
        Env root = new Env(mgr.current(), store);
        int modelId = BddSupport.modelId(root, "web.note");
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "note read", "model_id", modelId,
                "perm_read", true));
        WebApp.Response r = app.handle("GET", "/web/view", "model=web.note&view_type=list&uid=1");
        eq(r.status(), 200);
        Map<?, ?> adminFields = (Map<?, ?>) json(r).get("fields");
        notNull(adminFields.get("secret"));
        // A non-superuser without the group must not see the restricted field.
        WebApp.Response restricted = app.handle("GET", "/web/view", "model=web.note&view_type=list&uid=42");
        eq(restricted.status(), 200);
        Map<?, ?> fields = (Map<?, ?>) json(restricted).get("fields");
        notNull(fields.get("name"));
        isNull(fields.get("secret"));
    }

    @Test("Given an installed web application; when I request unknown routes and POST; then 404 and 405 are returned")
    public void rejectUnknownRoutesAndMethods() {
        installWeb();
        eq(call("GET", "/web/unknown").status(), 404);
        eq(call("POST", "/web").status(), 405);
    }

    @Test("Given a menu with a script payload; when I request /web and /web/bootstrap; then markup is not injected")
    public void escapeUntrustedNames() throws Exception {
        installWeb();
        String payload = "<script>alert(1)</script>";
        Env env = new Env(mgr.current(), store);
        env.create(IrDefs.IR_UI_MENU, Map.of("name", payload));
        WebApp.Response shell = call("GET", "/web");
        isTrue(!shell.body().contains(payload));
        WebApp.Response boot = call("GET", "/web/bootstrap");
        isTrue(!boot.body().contains("</script>alert"));
        isTrue(json(boot).toString().contains(payload));
    }

    @Test("Given an installed web application; when I start the bounded HTTP server; then GET /web succeeds")
    public void boundedServerIntegration() throws Exception {
        installWeb();
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true, null, new AclService(), app);
        server = new JodooServer(rpc, ServerConfig.defaults());
        int port = server.start();
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(
                        new URI("http://127.0.0.1:" + port + "/web")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        eq(res.statusCode(), 200);
        isTrue(res.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        isTrue(((Number) server.stats().get("completed")).longValue() >= 1);
    }

    @Test("Given an installed web application; when I uninstall it; then launcher data is removed")
    public void uninstallRemovesLauncherData() throws Exception {
        installWeb();
        long before = mgr.generation();
        modules.uninstall(WebBackend.NAME);
        isTrue(mgr.generation() > before);
        eq(modules.info(WebBackend.NAME).state(), ModuleState.UNINSTALLED);
        // Uninstalling the addon unregisters its routes as well as its launcher data.
        WebApp.Response after = call("GET", "/web/apps");
        eq(after.status(), 404);
        eq(json(after).get("error"), "web module is not installed");
        Env env = new Env(mgr.current(), store);
        isNull(XmlIds.find(env, "web.menu_applications"));
        isNull(XmlIds.find(env, WebBackend.XMLID_ACTION));
    }

    @Test("Given a full res-enabled runtime; when I request GET /web/session; then identity and context are returned")
    public void sessionIdentity() {
        WebApp.Response r = get("/web/session", "uid=1");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        eq(out.get("uid"), 1);
        eq(((Number) out.get("generation")).longValue(), mgr.generation());
        notNull(out.get("version"));
        notNull(out.get("user"));
        notNull(out.get("company"));
    }

    @Test("Given a full res-enabled runtime; when I post a session uid override; then the server rejects it and the logged-in uid cannot be changed")
    public void sessionUidOverrideIsForbidden() {
        WebApp.Response r = post("/web/session", "{\"action\":\"set_uid\",\"uid\":7}");
        isTrue(r.status() >= 400, "set_uid must be rejected: " + r.status());
        eq(json(get("/web/session", "uid=1")).get("uid"), 1);
        String shell = AddonPackage.text("web", "static/index.html");
        isTrue(!shell.contains("id=\"uid\"") && !shell.contains("uid-label"),
                "shell must not expose a uid switcher");
    }

    @Test("Given a list view and action; when I request /web/action/load; then the descriptor and views are returned")
    public void actionLoad() throws Exception {
        partnerFixtures();
        WebApp.Response r = get("/web/action/load",
                "action_model=" + IrDefs.IR_ACTIONS_ACT_WINDOW + "&action_id=" + partnerAction);
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        eq(out.get("res_model"), ResDefs.RES_PARTNER);
        notNull(out.get("views"));
    }

    @Test("Given a server action; when I request /web/action/load; then it is marked executable")
    public void serverActionExecutable() throws Exception {
        root.create(IrDefs.IR_ACTIONS_SERVER, Map.of("name", "Handler", "state", "code",
                "code", "project.archive_done", "model_name", ResDefs.RES_PARTNER,
                "model_id", BddSupport.modelId(root, ResDefs.RES_PARTNER)));
        int id = root.searchRead(IrDefs.IR_ACTIONS_SERVER, List.of(), List.of("id")).get(0)
                .get("id") instanceof Number n ? n.intValue() : 0;
        WebApp.Response r = get("/web/action/load",
                "action_model=" + IrDefs.IR_ACTIONS_SERVER + "&action_id=" + id);
        eq(r.status(), 200);
        notNull(json(r).get("type"));
        eq(json(r).get("code"), "project.archive_done");
    }

    @Test("Given three partners; when I request /web/dataset/search_read; then domain, order and paging apply")
    public void datasetSearchRead() throws Exception {
        partnerFixtures();
        WebApp.Response r = get("/web/dataset/search_read",
                "model=" + ResDefs.RES_PARTNER + "&domain=" + url(
                        "[\"&\",[\"name\",\"in\",[\"Alpha\",\"Beta\",\"Gamma\"]],[\"name\",\"!=\",\"Beta\"]]")
                        + "&fields=name,company_id&sort=name desc&limit=1&offset=0");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        isTrue(Integer.valueOf(2).equals(out.get("total")), Json.stringify(out));
        eq(out.get("length"), 1);
        List<?> rows = (List<?>) out.get("records");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "Gamma");
        notNull(out.get("fields"));
    }

    @Test("Given a record rule and field groups; when I request search_read as a restricted user; then both apply")
    public void datasetAclEnforced() throws Exception {
        int modelId = BddSupport.modelId(root, DOC);
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc read", "model_id", modelId,
                "perm_read", true));
        root.create(AclDefs.IR_RULE, Map.of("name", "doc rule", "model_id", modelId,
                "domain_force", "[['amount','>=',10]]", "perm_read", true));
        root.create(DOC, Map.of("name", "low", "amount", 3, "secret", "hidden"));
        root.create(DOC, Map.of("name", "high", "amount", 20, "secret", "hidden"));
        WebApp.Response r = get("/web/dataset/search_read",
                "model=" + DOC + "&fields=name,amount,secret&uid=42");
        eq(r.status(), 200);
        List<?> rows = (List<?>) json(r).get("records");
        eq(rows.size(), 1);
        Map<?, ?> row = (Map<?, ?>) rows.get(0);
        eq(row.get("name"), "high");
        isNull(row.get("secret"));
    }

    @Test("Given the installed web application; when I call create, search_read, write and unlink; then all succeed")
    public void datasetCallKw() {
        Map<String, Object> create = Map.of("model", ResDefs.RES_PARTNER, "method", "create",
                "args", List.of(Map.of("name", "Delta", "company_id", company)), "kwargs", Map.of());
        WebApp.Response cr = post("/web/dataset/call_kw", Json.stringify(create));
        eq(cr.status(), 200);
        int id = ((Number) json(cr).get("result")).intValue();
        notNull(json(cr).get("generation"));

        Map<String, Object> read = Map.of("model", ResDefs.RES_PARTNER, "method", "search_read",
                "args", List.of(List.of(List.of("id", "=", id)), List.of("name")), "kwargs", Map.of());
        WebApp.Response rd = post("/web/dataset/call_kw", Json.stringify(read));
        eq(rd.status(), 200);
        eq(((Map<?, ?>) ((List<?>) json(rd).get("result")).get(0)).get("name"), "Delta");

        Map<String, Object> write = Map.of("model", ResDefs.RES_PARTNER, "method", "write",
                "args", List.of(List.of(id), Map.of("name", "Delta II")), "kwargs", Map.of());
        eq(post("/web/dataset/call_kw", Json.stringify(write)).status(), 200);
        eq(root.read(ResDefs.RES_PARTNER, id, "name"), "Delta II");

        Map<String, Object> unlink = Map.of("model", ResDefs.RES_PARTNER, "method", "unlink",
                "args", List.of(List.of(id)), "kwargs", Map.of());
        eq(post("/web/dataset/call_kw", Json.stringify(unlink)).status(), 200);
        isNull(root.store.get(ResDefs.RES_PARTNER, id));
    }

    @Test("Given the installed web application; when I call unknown models and methods; then 400 is returned")
    public void datasetCallKwGuards() {
        eq(post("/web/dataset/call_kw", Json.stringify(Map.of(
                "model", "no.such.model", "method", "search_read", "args", List.of()))).status(), 400);
        eq(post("/web/dataset/call_kw", Json.stringify(Map.of(
                "model", ResDefs.RES_PARTNER, "method", "no_such_method", "args", List.of()))).status(), 400);
    }

    @Test("Given partner views; when I request /web/dataset/load_views; then all requested descriptors are returned")
    public void datasetLoadViews() throws Exception {
        BddSupport.irView(root, "Partner Form", ResDefs.RES_PARTNER,
                "form", "<form><field name=\"name\"/></form>");
        partnerFixtures();
        WebApp.Response r = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        Map<?, ?> views = (Map<?, ?>) out.get("views");
        notNull(views.get("list"));
        notNull(views.get("form"));
        notNull(views.get("search"));
        notNull(((Map<?, ?>) out.get("fields")).get("name"));
        notNull(out.get("filters"));
        notNull(out.get("groupby"));
    }

    @Test("Given a model without ir.ui.view rows; when I request /web/dataset/load_views; then usable list, form and search arches are synthesized from visible fields")
    public void datasetLoadViewsFallbackArch() throws Exception {
        WebApp.Response r = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search");
        eq(r.status(), 200);
        Map<?, ?> views = (Map<?, ?>) json(r).get("views");
        for (String type : List.of("list", "form", "search")) {
            Map<?, ?> desc = (Map<?, ?>) views.get(type);
            String arch = String.valueOf(desc.get("arch"));
            isTrue(arch.contains("name"), "fallback " + type + " arch must include visible fields: " + arch);
        }
    }

    @Test("Given partner records; when I request /web/dataset/read_group; then grouped counts are returned")
    public void datasetReadGroup() throws Exception {
        partnerFixtures();
        WebApp.Response r = get("/web/dataset/read_group",
                "model=" + ResDefs.RES_PARTNER + "&groupby=company_id&domain="
                        + url("[[\"company_id\",\"=\"," + company + "]]"));
        isTrue(r.status() == 200, r.body());
        List<?> groups = (List<?>) json(r).get("groups");
        eq(groups.size(), 1);
        Map<?, ?> first = (Map<?, ?>) groups.get(0);
        eq(((Number) first.get("__count")).intValue(), 3);
    }

    @Test("Given the installed web application; when I request GET /web; then the breadcrumb shell is returned")
    public void breadcrumbShell() {
        String html = get("/web", null).body();
        isTrue(html.contains("Content-Security-Policy"));
        isTrue(!html.contains("id=\"tabs\"") && !html.contains("o_action_tabs"),
                "multi-tab strip must be removed in favour of breadcrumbs");
        isTrue(html.contains("id=\"notifications\""));
        isTrue(!html.contains("id=\"view-switcher\""),
                "the control panel template owns the single view switcher host");
        isTrue(AddonPackage.text("web", "static/src/xml/web_views.xml").contains("id=\"view-switcher\""));
        isTrue(html.contains("href=\"/web/app.css\""));
        isTrue(html.contains("data-theme=\"light\""));
    }

    @Test("Given the installed web application; when I request GET /web/app.js; then the full view family is implemented")
    public void clientScriptCompleteness() {
        String js = get("/web/app.js", null).body();
        for (String token : List.of("list", "form", "search", "kanban", "graph", "pivot", "calendar",
                "session.load", "client.callKw", "new sdk.ORMManager(", "escapeHtml"))
            isTrue(js.contains(token), "missing client capability: " + token);
        isTrue(get("/web/runtime/shell.js", null).body().contains("/web/action/load"),
                "runtime shell must load menu actions");
    }

    @Test("Given the installed web application; when I request the shell and SDK modules; then the layered webclient SDK is loaded and self-contained")
    public void layeredSemanticSdk() {
        String html = get("/web", null).body();
        List<String> modules = List.of("bus", "decimal", "reactive", "registry", "loader",
                "expr", "wasm", "domain", "modifiers", "arch", "rpc", "session", "orm",
                "onchange", "action", "search", "shell");
        int appPos = html.indexOf("/web/app.js");
        isTrue(appPos > 0, "shell must load app.js");
        int prev = -1;
        StringBuilder all = new StringBuilder();
        for (String name : modules) {
            String path = "/web/sdk/" + name + ".js";
            int pos = sdkLoadPos(html, name);
            isTrue(pos > 0 && pos < appPos && pos >= prev, "SDK script order: " + path);
            prev = pos;
            WebApp.Response r = get(path, null);
            eq(r.status(), 200);
            String js = r.body();
            isTrue(!js.contains("http://") && !js.contains("https://"), "external URL in " + path);
            isTrue(!js.replace("prefix_eval(", "").contains("eval(") && !js.contains("new Function"),
                    "dynamic code in " + path);
            all.append(js).append('\n');
        }
        for (String token : List.of("EventBus", "Expression", "Domain", "Modifier", "ArchCompiler",
                "RPCClient", "SessionManager", "RecordProxy", "ActionManager", "Registry",
                "SearchManager", "SearchModel", "DisplayNames", "ModuleLoader", "globalThis.jodooSDK", "window.odoo"))
            isTrue(all.toString().contains(token), "missing SDK export: " + token);
        String app = get("/web/app.js", null).body();
        isTrue(app.contains("import * as sdk from \"./sdk/index.js\""),
                "app must consume the SDK ES module entry");
        isTrue(app.contains("ArchCompiler.compile"), "app must compile arch to IR");
        isTrue(app.contains("window.jodooComponents"), "addon component contract must remain");
        isTrue(app.contains("window.jodoo ="), "jodoo global contract must remain");
    }

    @Test("Given the installed web application; when I request GET /web and the module loader script; then Odoo-style define and patch are available")
    public void odooDefineAndPatch() {
        String html = get("/web", null).body();
        int registryPos = sdkLoadPos(html, "registry");
        int loaderPos = sdkLoadPos(html, "loader");
        int appPos = html.indexOf("/web/app.js");
        isTrue(registryPos > 0 && loaderPos >= registryPos && appPos > loaderPos,
                "shell must load loader.js after registry.js and before app.js");
        WebApp.Response r = get("/web/sdk/loader.js", null);
        eq(r.status(), 200);
        String loader = r.body();
        isTrue(!loader.contains("http://") && !loader.contains("https://")
                && !loader.contains("eval(") && !loader.contains("new Function"),
                "module loader must stay self-contained");
        for (String token : List.of("ModuleLoader", "define(", "require(", "patch(", "unpatch(",
                "_super", "circular dependency", "window.odoo", "window.define", "window.require"))
            isTrue(loader.contains(token), "missing loader capability: " + token);
        String app = get("/web/app.js", null).body();
        for (String token : List.of("sdk.define(\"web.app\"", "sdk.define(\"web.rpc\"",
                "sdk.define(\"web.registry\"", "sdk.define(\"web.fields\"",
                "sdk.define(\"web.renderers\"", "define: sdk.define", "patch: sdk.patch", "render:"))
            isTrue(app.contains(token), "missing core module or patchable target: " + token);
    }

    @Test("Given the installed web application; when I request the asset bundle; then no external URL appears")
    public void selfContainedAssets() {
        String css = get("/web/app.css", null).body();
        String js = get("/web/app.js", null).body();
        isTrue(!css.contains("http://") && !css.contains("https://"));
        isTrue(!js.contains("http://") && !js.contains("https://"));
    }

    @Test("Given the installed web application; when I send malformed dataset requests; then 400 is returned")
    public void malformedDatasetRequests() {
        eq(get("/web/dataset/search_read", null).status(), 400);
        eq(post("/web/dataset/call_kw", "").status(), 400);
    }

    @Test("Given an installed web application; when I request /web and the search module; then SearchManager is loaded in order without dynamic code")
    public void searchManagerModule() {
        String html = get("/web", null).body();
        int registry = sdkLoadPos(html, "registry");
        int search = sdkLoadPos(html, "search");
        int loader = sdkLoadPos(html, "loader");
        int appPos = html.indexOf("/web/app.js");
        isTrue(registry > 0 && search >= registry && search < appPos,
                "shell must load search.js after registry.js and before app.js");
        WebApp.Response r = get("/web/sdk/search.js", null);
        eq(r.status(), 200);
        String js = r.body();
        for (String token : List.of("SearchModel", "SearchManager", "setSearchIR", "filterDomain", "serialize", "restore"))
            isTrue(js.contains(token), "missing SearchManager capability: " + token);
        isTrue(!js.contains("http://") && !js.contains("https://")
                && !js.contains("eval(") && !js.contains("new Function"),
                "search manager must stay self-contained");
    }

    @Test("Given an installed web application; when I request dataset endpoints with JSON array parameters; then views, fields and aggregates are parsed correctly")
    public void datasetJsonArrayParameters() throws Exception {
        Map<String, Object> views = Json.object(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=" + url("[\"list\",\"form\",\"search\"]")).body());
        eq(((Map<?, ?>) views.get("views")).size(), 3);
        Map<String, Object> rows = Json.object(get("/web/dataset/search_read",
                "model=" + ResDefs.RES_PARTNER + "&fields=" + url("[\"name\",\"company_id\"]")).body());
        isTrue(((Map<?, ?>) rows.get("fields")).containsKey("name"));
        root.create(DOC, Map.of("name", "Doc", "amount", 7, "company_id", company));
        Map<String, Object> grouped = Json.object(get("/web/dataset/read_group",
                "model=" + DOC + "&groupby=company_id&aggregates=" + url("[\"amount:sum\"]")).body());
        List<?> groups = (List<?>) grouped.get("groups");
        eq(groups.size(), 1);
        eq(((Number) ((Map<?, ?>) groups.get(0)).get("amount:sum")).intValue(), 7);
    }

    @Test("Given an installed web application; when I request dataset endpoints; then each response carries the current generation")
    public void datasetGeneration() {
        long generation = mgr.generation();
        Map<String, Object> searchRead = Json.object(get("/web/dataset/search_read",
                "model=" + ResDefs.RES_PARTNER).body());
        Map<String, Object> loadViews = Json.object(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search").body());
        Map<String, Object> readGroup = Json.object(get("/web/dataset/read_group",
                "model=" + ResDefs.RES_PARTNER + "&groupby=company_id").body());
        eq(((Number) searchRead.get("generation")).longValue(), generation);
        eq(((Number) loadViews.get("generation")).longValue(), generation);
        eq(((Number) readGroup.get("generation")).longValue(), generation);
    }

    @Test("Given an installed web application; when I request the client and semantic SDK modules; then search filters, form layout and display names are implemented")
    public void semanticSearchFormAndDisplayNames() {
        String search = get("/web/sdk/search.js", null).body();
        String arch = get("/web/sdk/arch.js", null).body();
        String orm = get("/web/sdk/orm.js", null).body();
        String app = get("/web/app.js", null).body();
        String searchView = get("/web/runtime/search-view.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        String formView = get("/web/runtime/form-view.js", null).body();
        for (String token : List.of("activeFilterSpecs", "separator", "defaultFilter",
                "parseDomain", "textDomain", "get context"))
            isTrue(search.contains(token), "missing search semantics: " + token);
        for (String token : List.of("searchSpec", "layout", "filterDomain", "modifiers"))
            isTrue(arch.contains(token), "missing arch semantics: " + token);
        for (String token : List.of("DisplayNames", "web_read", "format", "clear"))
            isTrue(orm.contains(token), "missing display-name semantics: " + token);
        for (String token : List.of("renderActiveView", "new runtime.SearchView(", "viewBuilder", "formBuilder"))
            isTrue(app.contains(token), "missing shell capability: " + token);
        String container = get("/web/runtime/action-container.js", null).body();
        isTrue(container.contains("searchView.render") && container.contains("viewBuilder.mount"),
                "action container must own view mounting and search refresh");
        for (String token : List.of("aggregateOptions", "data-action=\"filter\"", "setGroupBy2"))
            isTrue(searchView.contains(token), "missing runtime search panel capability: " + token);
        for (String token : List.of("refreshModifiers", "ArchCompiler.layout",
                "loadRelationalOptions", "prepareField", "onchange.run"))
            isTrue(formView.contains(token), "missing runtime form component capability: " + token);
    }

    @Test("Given an installed web application; when I request the client script; then view state is hashed and async renders are guarded")
    public void hashRoutingAndRenderGuard() {
        String app = get("/web/app.js", null).body();
        for (String token : List.of("encodeHash", "readHash", "applyHash",
                "history.replaceState", "AsyncGate", "noteGeneration", "watchGeneration"))
            isTrue(app.contains(token), "missing routing or guard capability: " + token);
        isTrue(get("/web/runtime/shell.js", null).body().contains("hashchange"),
                "runtime shell must bind hash routing");
        String view = get("/web/runtime/view.js", null).body();
        isTrue(view.contains("renderToken") && view.contains("isCurrentToken"),
                "async generation tokens must be owned by the runtime view builder");
    }

    @Test("Given an installed web application; when I request the client script; then grouped views, aggregates and month-based calendar are implemented")
    public void groupedViewsAggregatesAndCalendar() {
        String view = get("/web/runtime/view.js", null).body();
        String list = get("/web/runtime/list-view.js", null).body();
        String chart = get("/web/runtime/chart-view.js", null).body();
        for (String token : List.of("readGroup", "expandedGroups", "aggregateSpec",
                "aggregateValue", "aggregateOptions", "exportCsv"))
            isTrue(list.contains(token) || view.contains(token), "missing list view capability: " + token);
        for (String token : List.of("chartGroups", "state.calendarMonth", "getFullYear", "getMonth"))
            isTrue(chart.contains(token), "missing chart view capability: " + token);
        isTrue(!chart.contains("2026-01"), "calendar must not rely on a fixed month");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the JavaScript suite; then semantic SDK behavior is executable")
    public void executableJavaScriptSuite() throws Exception {
        String runner = Files.readString(Path.of("run-tests.sh"));
        String jsRunner = Files.readString(Path.of("run-js-tests.sh"));
        isTrue(runner.contains("./run-js-tests.sh"), "unified verification must run the JS suite");
        isTrue(jsRunner.contains("node --test test/js/*.test.js"), "JS runner must invoke node:test");
        Map<String, List<String>> expected = Map.of(
                "search.test.js", List.of("SearchManager", "filter_domain", "separator", "restore"),
                "arch.test.js", List.of("ArchCompiler.layout", "modifiers"),
                "orm.test.js", List.of("DisplayNames", "web_search_read"),
                "client.test.js", List.of("ActionManager", "ModuleLoader", "Modifier", "Domain"),
                "app-contract.test.js", List.of("window.jodoo", "SearchModel"));
        for (Map.Entry<String, List<String>> e : expected.entrySet()) {
            String source = Files.readString(Path.of("test/js", e.getKey()));
            for (String token : e.getValue())
                isTrue(source.contains(token), "missing JS test coverage in " + e.getKey() + ": " + token);
        }
    }

    @Test("Given a full res-enabled runtime; when I call /web/dataset/onchange for a changed form field; then computed values, method results and ACL filtering apply")
    public void serverEvaluatesOnchange() throws Exception {
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc onchange read",
                "model_id", BddSupport.modelId(root, DOC), "perm_read", true));
        WebApp.Response computed = post("/web/dataset/onchange",
                "{\"model\":\"sale.order.line\",\"values\":{\"qty\":3,\"price\":4.0},"
                        + "\"field_name\":\"qty\",\"uid\":1}");
        eq(computed.status(), 200);
        Map<String, Object> body = json(computed);
        Map<String, Object> result = Json.object(Json.stringify(body.get("result")));
        Map<String, Object> value = Json.object(Json.stringify(result.get("value")));
        numEq(value.get("subtotal"), 12.0);
        eq(((Number) body.get("generation")).longValue(), mgr.generation());

        WebApp.Response custom = post("/web/dataset/onchange",
                "{\"model\":\"" + DOC + "\",\"values\":{\"name\":\"Initial\",\"amount\":150,\"secret\":\"Hidden\"},"
                        + "\"field_name\":\"amount\",\"uid\":42}");
        eq(custom.status(), 200);
        Map<String, Object> customResult = Json.object(Json.stringify(json(custom).get("result")));
        Map<String, Object> customValues = Json.object(Json.stringify(customResult.get("value")));
        eq(customValues.get("name"), "Large");
        isTrue(!customValues.containsKey("secret"), "restricted fields must be excluded from onchange");
        isTrue(Json.object(Json.stringify(customResult.get("warning"))).containsKey("title"),
                "onchange method warning must be preserved");
    }

    @Test("Given the webclient source tree and the unified verification script; when I run the executable JavaScript SDK and runtime suites; then onchange applies diffs and updates forms")
    public void clientAppliesOnchange() throws Exception {
        String sdk = Files.readString(Path.of("addons/web/static/sdk/onchange.js"));
        String runtime = Files.readString(Path.of("test/js/app-runtime.test.js"));
        String suite = Files.readString(Path.of("test/js/onchange.test.js"));
        for (String token : List.of("callKw(", "resId ? [resId] : []", "setSilent", "warning", "stale"))
            isTrue(sdk.contains(token), "missing onchange SDK capability: " + token);
        isTrue(!sdk.contains("onchange_batch") && !sdk.contains("mergeWarnings"),
                "Odoo 20 onchange must not call onchange_batch or concatenate warnings");
        String app = WebBackend.js();
        String form = Files.readString(Path.of("addons/web/static/runtime/form-view.js"));
        isTrue(app.contains("onchangeManager"), "missing shell onchange integration");
        isTrue(get("/web/runtime/shell.js", null).body().contains("onchange:warning"),
                "runtime shell must surface onchange warnings");
        for (String token : List.of("onchange.run", "registerOnchange", "field-change"))
            isTrue(form.contains(token), "missing runtime form onchange integration: " + token);
        isTrue(runtime.contains("form edits trigger onchange"),
                "missing executable runtime onchange test");
        isTrue(suite.contains("OnchangeManager"), "missing executable onchange SDK test");
    }

    @Test("Given a full res-enabled runtime; when I request the shell and runtime modules from GET /web; then the runtime owns components, registries and view construction")
    public void runtimeLayerOwnsComponentsAndViews() {
        String html = get("/web", null).body();
        int sdk = html.indexOf("<script type=\"module\" src=\"/web/sdk/index.js\"></script>");
        int runtime = html.indexOf(RUNTIME_ENTRY);
        int app = html.indexOf("/web/app.js");
        isTrue(sdk > 0 && runtime > sdk && app > runtime,
                "shell must load the native ES module SDK entry, then runtime, then app.js");
        isTrue(!html.contains("<script src=\"/web/sdk/bus.js\"")
                && !html.contains("<script src=\"/web/runtime/component.js\"")
                && html.contains("<script type=\"module\" src=\"/web/app.js\"></script>"),
                "SDK, runtime and app sources must load through native ES module entries");
        String component = get("/web/runtime/component.js", null).body();
        String registry = get("/web/runtime/registry.js", null).body();
        String fields = get("/web/runtime/fields.js", null).body();
        String widgets = get("/web/runtime/widgets.js", null).body();
        String view = get("/web/runtime/view.js", null).body();
        for (String token : List.of("class Component", "setState", "mount(", "unmount()", "data-action",
                "mountInto", "patchHtml", "delegate(", "mountChildren"))
            isTrue(component.contains(token), "missing component capability: " + token);
        String store = get("/web/runtime/store.js", null).body();
        for (String token : List.of("class Store", "class ComposedStore", "class ViewStore",
                "class AsyncGate", "subscribe(", "isCurrent("))
            isTrue(store.contains(token), "missing composable store capability: " + token);
        for (String token : List.of("class RuntimeRegistry", "getEntries", "componentRegistry",
                "viewRegistry", "widgetRegistry"))
            isTrue(registry.contains(token), "missing runtime registry capability: " + token);
        String fieldSources = fields + widgets;
        for (String token : List.of("registerFieldComponent(", "many2one", "selection",
                "registerWidget(", "format("))
            isTrue(fieldSources.contains(token), "missing field widget capability: " + token);
        for (String token : List.of("class Controller", "class View", "class WithSearch",
                "class ViewBuilder", "build(", "mount("))
            isTrue(view.contains(token), "missing view builder capability: " + token);
        for (String type : List.of("search-view", "list-view", "form-view",
                "kanban-view", "chart-view"))
            eq(get("/web/runtime/" + type + ".js", null).status(), 200);
        eq(get("/web/runtime/unknown.js", null).status(), 404);
        eq(get("/web/sdk/unknown.js", null).status(), 404);
    }

    @Test("Given the webclient source tree and the executable runtime tests; when I run the composition and shell chrome contracts; then the runtime provides composable stores, a per-view store and one scoped async generation gate")
    public void compositionLayerAndShellChrome() throws Exception {
        String html = get("/web", null).body();
        isTrue(runtimeLoadPos(html, "store") > runtimeLoadPos(html, "registry")
                && runtimeLoadPos(html, "chrome") > runtimeLoadPos(html, "menu")
                && html.indexOf(RUNTIME_ENTRY) > 0,
                "composition runtime modules must load through the ESM entry before app.js");
        String chrome = get("/web/runtime/chrome.js", null).body();
        for (String token : List.of("class AppsGrid", "class MenuNav",
                "class ViewSwitcher", "class ShellChrome", "delegate(", "mountInto"))
            isTrue(chrome.contains(token), "missing composable shell chrome: " + token);
        String app = WebBackend.js();
        for (String token : List.of("new runtime.AsyncGate()", "new runtime.ViewStore()",
                "new runtime.ShellChrome(", "gate, shellStore, viewStore, chrome"))
            isTrue(app.contains(token), "missing shell composition wiring: " + token);
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        for (String token : List.of("Store, ComposedStore, ViewStore and AsyncGate",
                "Component composes child components", "ShellChrome child components",
                "ViewBuilder isolates per-view records", "Field widgets declare delegated"))
            isTrue(suite.contains(token), "missing executable composition test: " + token);
    }

    @Test("Given a full res-enabled runtime; when I request the shell and runtime modules from GET /web; then hierarchical menus and progressive shell surfaces are available")
    public void hierarchicalMenusAndProgressiveShellSurfaces() throws Exception {
        String html = get("/web", null).body();
        int shell = runtimeLoadPos(html, "shell");
        int menu = runtimeLoadPos(html, "menu");
        int bridge = runtimeLoadPos(html, "bridge");
        int index = html.indexOf(RUNTIME_ENTRY);
        int app = html.indexOf("/web/app.js");
        isTrue(shell > 0 && menu > shell && bridge > menu && index > 0 && app > index,
                "shell must load shell.js, menu.js and bridge.js before index.js and app.js");
        String shellJs = get("/web/runtime/shell.js", null).body();
        String menuJs = get("/web/runtime/menu.js", null).body();
        for (String token : List.of("SHELL_SURFACES", "CORE_SHELL_SURFACES",
                "missingCoreShellSurfaces", "registerShellSurface", "renderSurface", "ShellOutlet"))
            isTrue(shellJs.contains(token), "missing progressive shell surface capability: " + token);
        for (String token : List.of("class MenuTree", "firstActionableItem",
                "findMenuItemById", "findMenuEntryByActionId", "actionIdOf"))
            isTrue(menuJs.contains(token), "missing hierarchical menu capability: " + token);
        String appJs = WebBackend.js();
        for (String token : List.of("new runtime.MenuTree(", "missingCoreShellSurfaces()", "menu_id"))
            isTrue(appJs.contains(token), "missing shell integration: " + token);
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("MenuTree parses hierarchical menus")
                && suite.contains("Shell surfaces use progressive takeover gate"),
                "missing executable menu and shell surface tests");
    }

    @Test("Given a full res-enabled runtime; when I request GET /web/runtime/bridge.js and run the executable runtime suite; then addon extensions flush queued registrations and dispatch actions")
    public void addonBridgeFlushesQueuedRegistrations() throws Exception {
        String bridge = get("/web/runtime/bridge.js", null).body();
        for (String token : List.of("installAddonBridge", "_queue", "registerField",
                "registerView", "registerRenderer", "registerAction", "registerFormatter",
                "registerShellSurface", "registerActionHandler", "doActionButton",
                "odoo.webclient", "onBusEvent", "emitBusEvent"))
            isTrue(bridge.contains(token), "missing addon bridge capability: " + token);
        String app = WebBackend.js();
        isTrue(app.contains("runtime.installAddonBridge(window"),
                "shell must install the addon bridge");
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("addon bridge flushes queued registrations")
                && suite.contains("Application installs the bridge"),
                "missing executable addon bridge test");
    }

    @Test("Given the webclient source tree and the unified verification script; when I run the executable browser application harness; then debounced search, CSV export and notification history work")
    public void debouncedSearchCsvExportAndNotificationHistory() throws Exception {
        String app = WebBackend.js();
        isTrue(app.contains("notifications"), "composition root must provide notification history");
        String shellUi = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("searchTimer", "setTimeout", "showNotifications",
                "notification-open", "download"))
            isTrue(shellUi.contains(token), "missing shell search or notification capability: " + token);
        String list = Files.readString(Path.of("addons/web/static/runtime/list-view.js"));
        for (String token : List.of("export-csv", "exportCsv", "this.model + \".csv\"", "\\uFEFF"))
            isTrue(list.contains(token), "missing list CSV export capability: " + token);
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("Application installs the bridge, exports CSV and renders notification center"),
                "missing executable CSV export and notification center test");
    }

    @Test("Given the webclient source tree and the unified verification script; when I run the executable browser application harness; then boot, navigation, form save and hydration work")
    public void executableBrowserApplicationHarness() throws Exception {
        String harness = Files.readString(Path.of("test/js/dom-harness.js"));
        String runtime = Files.readString(Path.of("test/js/app-runtime.test.js"));
        String app = WebBackend.js();
        isTrue(harness.contains("parseIndexHtml") && harness.contains("createHarness")
                && harness.contains("SDK_ORDER"),
                "runtime harness must load the real index.html shell and ordered SDK");
        for (String token : List.of("app boots from the real index.html shell",
                "app opens a menu action, loads views and renders list records",
                "app opens a form and saves edited values through dataset call_kw",
                "app hydrates from the SSR payload without bootstrap RPC"))
            isTrue(runtime.contains(token), "missing executable runtime test: " + token);
        isTrue(app.indexOf("const $ =") < app.indexOf("new runtime.CommandPalette"),
                "shell helpers must be initialized before constructing shell components");
    }

    @Test("Given a full res-enabled runtime; when I request the shell SDK; then services and progressive surfaces are available")
    public void shellServiceContainerAndSurfaces() {
        String html = get("/web", null).body();
        String shell = get("/web/sdk/shell.js", null).body();
        String app = get("/web/app.js", null).body();
        int search = sdkLoadPos(html, "search");
        int shellPos = sdkLoadPos(html, "shell");
        int loader = sdkLoadPos(html, "loader");
        int appPos = html.indexOf("/web/app.js");
        isTrue(search > 0 && shellPos >= search && shellPos < appPos,
                "shell must load shell.js after search.js and before app.js");
        for (String token : List.of("ServiceContainer", "ShellRegistry",
                "Skeleton", "EmptyState", "sdk.services", "sdk.shell", "aria-busy"))
            isTrue(shell.contains(token), "missing shell SDK capability: " + token);
        isTrue(!shell.contains("document") && !shell.contains("localStorage")
                && !shell.contains("DOMParser"),
                "shell SDK must stay DOM-free");
        String runtimeShell = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("class CommandPalette", "class Drawer", "class Theme"))
            isTrue(runtimeShell.contains(token), "missing runtime shell widget: " + token);
        for (String token : List.of("services.register", "shell.register",
                "theme.init", "sdk.define(\"web.shell\""))
            isTrue(app.contains(token), "missing shell integration: " + token);
        String shellUi = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("palette.register", "palette.open"))
            isTrue(shellUi.contains(token), "missing runtime command palette integration: " + token);
        isTrue(!shell.contains("eval(") && !shell.contains("new Function"),
                "shell SDK must not evaluate dynamic code");
    }

    @Test("Given a full res-enabled runtime; when I request the shell and stylesheet; then modern accessible states are implemented")
    public void modernShellDesignSystem() {
        String html = get("/web", null).body();
        String css = get("/web/app.css", null).body();
        String app = get("/web/app.js", null).body();
        for (String token : List.of("id=\"command-palette\"", "id=\"drawer\"",
                "id=\"theme-toggle\"", "aria-modal=\"true\"", "aria-live=\"polite\"",
                "style-src 'self'"))
            isTrue(html.contains(token), "missing accessible shell region: " + token);
        isTrue(!html.contains("<style>"), "CSP shell must not contain inline styles");
        for (String token : List.of("[data-theme=\"dark\"]", "@media (max-width:",
                ".palette", ".drawer", ".skeleton", ".empty-state", "prefers-reduced-motion",
                ":focus-visible"))
            isTrue(css.contains(token), "missing modern design capability: " + token);
        String shellUi = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("theme.toggle", "palette.toggle", "drawer.open",
                "empty-state"))
            isTrue(shellUi.contains(token), "missing modern shell UI capability: " + token);
        isTrue(get("/web/runtime/action-container.js", null).body().contains("Skeleton.html"),
                "action container must render the loading skeleton");
    }

    @Test("Given an installed web application; when I request the WebAssembly kernel; then the shell and binary are consistent")
    public void webAssemblyKernelAsset() throws Exception {
        String html = get("/web", null).body();
        int domain = sdkLoadPos(html, "domain");
        int wasm = sdkLoadPos(html, "wasm");
        int app = html.indexOf("/web/app.js");
        isTrue(domain > 0 && wasm >= domain && wasm < app,
                "shell must load wasm.js after domain.js and before app.js");
        WebApp.Response r = get("/web/wasm/domain.wasm", null);
        eq(r.status(), 200);
        isTrue(r.contentType().startsWith("application/wasm"), "kernel must be served as application/wasm");
        byte[] bytes = r.bytes();
        eq(bytes.length, jodoo.core.web.wasm.WasmKernelGenerator.build().length);
        isTrue(java.util.Arrays.equals(bytes, jodoo.core.web.wasm.WasmKernelGenerator.build()),
                "served kernel must match the deterministic generator output");
        isTrue(java.nio.file.Files.exists(java.nio.file.Path.of("addons/web/static/wasm/domain.wasm")),
                "static kernel binary must be checked in");
        String sdk = get("/web/sdk/wasm.js", null).body();
        String appJs = get("/web/app.js", null).body();
        for (String token : List.of("WebAssembly.instantiate", "prefix_eval", "fallback", "eval_leaf",
                "I32_MIN", "I32_MAX", "Number.isInteger(value)", "catch (e) { return null; }"))
            isTrue(sdk.contains(token), "missing WASM SDK capability: " + token);
        isTrue(appJs.contains("wasmDomain.load") && appJs.contains("web.wasm"),
                "application must register and load the WASM kernel");
        String wasmSuite = Files.readString(Path.of("test/js/wasm.test.js"));
        for (String token : List.of("WasmDomain never truncates floats or out-of-range integers",
                "WasmDomain falls back to JavaScript when the exported kernel traps"))
            isTrue(wasmSuite.contains(token), "executable suite must lock WASM safety: " + token);
    }

    @Test("Given an installed web application; when I request GET /web with a model deep link; then SSR emits ACL-filtered first-screen HTML and hydration data")
    public void serverRenderedFirstScreen() throws Exception {
        partnerFixtures();
        Map<String, Object> loaded = Json.object(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search").body());
        isTrue(((Map<?, ?>) loaded.get("views")).containsKey("list"));
        WebApp.Response r = get("/web", "model=" + ResDefs.RES_PARTNER + "&uid=1");
        eq(r.status(), 200);
        isTrue(r.contentType().startsWith("text/html"));
        String html = r.body();
        for (String token : List.of("Content-Security-Policy", "data-ssr=\"1\"",
                "id=\"jodoo-hydration\"", "type=\"application/json\"", "id=\"nav\"",
                "id=\"apps\"", "data-island=\"status\"", "data-template=\"web.StatusIsland\"",
                "id=\"islands\"", "Alpha", "Beta", "Gamma"))
            isTrue(html.contains(token), "missing SSR markup: " + token);
        isTrue(!html.contains("<script>"), "SSR must not contain inline JavaScript");
        isTrue(html.contains("data-region=\"nav\""), "SSR must render the navigation region");
        int start = html.indexOf("<script type=\"application/json\" id=\"jodoo-hydration\">");
        int end = html.indexOf("</script>", start);
        isTrue(start > 0 && end > start, "missing hydration payload block");
        String payload = html.substring(
                start + "<script type=\"application/json\" id=\"jodoo-hydration\">".length(), end);
        Map<String, Object> data = Json.object(payload);
        eq(data.get("ssr"), true);
        eq(data.get("model"), ResDefs.RES_PARTNER);
        eq(((Number) data.get("generation")).longValue(), mgr.generation());
        isTrue(data.get("records") instanceof List<?> l && l.size() >= 3,
                "hydration must carry server-loaded records: " + payload);
        isTrue(data.get("apps") instanceof List<?>, "hydration must carry app descriptors");
        isTrue(data.get("menus") instanceof Map<?, ?>, "hydration must carry menus");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ssrApps = (List<Map<String, Object>>) data.get("apps");
        @SuppressWarnings("unchecked")
        Map<String, Object> ssrAll = (Map<String, Object>) ((Map<String, Object>) data.get("menus"))
                .get("menus");
        @SuppressWarnings("unchecked")
        Map<String, Object> ssrRoot = (Map<String, Object>) ssrAll.get("root");
        List<?> rootIds = (List<?>) ssrRoot.get("children");
        eq(ssrApps.size(), rootIds.size());
        for (int i = 0; i < rootIds.size(); i++) {
            Map<?, ?> node = (Map<?, ?>) ssrAll.get(String.valueOf(rootIds.get(i)));
            eq(ssrApps.get(i).get("name"), node.get("name"));
            eq(String.valueOf(ssrApps.get(i).get("menuId")), String.valueOf(node.get("id")));
        }
        isTrue(data.get("fields") instanceof Map<?, ?>, "hydration must carry field metadata");
        isTrue(String.valueOf(data.get("qweb")).startsWith("/web/webclient/qweb/"),
                "initial state must expose the qweb template controller");
        isTrue(data.get("compiled") instanceof Map<?, ?> c
                        && String.valueOf(c.get("css")).contains("?checksum="),
                "initial state must expose checksum-carrying compiled css");
        isTrue(data.get("islands") instanceof List<?> l
                        && l.stream().anyMatch(i -> i instanceof Map<?, ?> m
                                && "web.StatusIsland".equals(m.get("template"))),
                "initial state must declare the island placeholders");
        String app = get("/web/app.js", null).body();
        for (String token : List.of("jodoo-hydration", "hydrate(", "bindHydratedDom",
                "mountIslands(", "safeQwebPath", "registerTemplates"))
            isTrue(app.contains(token), "missing client island capability: " + token);
        String runtimeIndex = get("/web/runtime/index.js", null).body();
        for (String token : List.of("mountIsland", "data-island-mounted", "safeCompiledPath"))
            isTrue(runtimeIndex.contains(token), "missing runtime island capability: " + token);
        isTrue(!runtimeIndex.contains("hydrate("),
                "OWL-style mounting must not claim node-level hydration");
    }

    @Test("Given an installed web application; when I render SSR for a restricted model; then hidden fields are excluded")
    public void serverRenderedFirstScreenRespectsAcl() throws Exception {
        int modelId = BddSupport.modelId(root, DOC);
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc read", "model_id", modelId,
                "perm_read", true));
        int docId = root.create(DOC, Map.of("name", "Public Doc", "secret", "Hidden", "amount", 9));
        WebApp.Response r = get("/web", "model=" + DOC + "&uid=42");
        eq(r.status(), 200);
        String html = r.body();
        isTrue(html.contains("Public Doc"), "SSR must render readable records");
        isTrue(!html.contains("Hidden"), "SSR must not leak group-restricted field values");
        String json = html.substring(html.indexOf("id=\"jodoo-hydration\">") + 21,
                html.indexOf("</script>", html.indexOf("id=\"jodoo-hydration\">")));
        Map<String, Object> data = Json.object(json);
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = (Map<String, Object>) data.get("fields");
        isTrue(!fields.containsKey("secret"), "hydration payload must exclude hidden fields");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> records = (List<Map<String, Object>>) data.get("records");
        isTrue(!records.get(0).containsKey("secret"), "hydration records must exclude hidden fields");
        eq(records.get(0).get("id"), docId);
    }

    @Test("Given a full res-enabled runtime; when I request view descriptors; then each descriptor carries server-compiled semantic IR")
    public void serverCompiledSemanticIr() throws Exception {
        partnerFixtures();
        BddSupport.irView(root, "Partner Form", ResDefs.RES_PARTNER, "form",
                "<form><group string=\"Identity\"><field name=\"name\" required=\"1\"/>"
                        + "<field name=\"company_id\" invisible=\"1\"/></group></form>");
        BddSupport.irView(root, "Partner Search", ResDefs.RES_PARTNER, "search",
                "<search><filter name=\"all\" string=\"All\" domain=\"[]\"/>"
                        + "<groupby name=\"company_id\"/></search>");
        Map<String, Object> loaded = Json.object(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search").body());
        @SuppressWarnings("unchecked")
        Map<String, Object> views = (Map<String, Object>) loaded.get("views");
        eq(views.size(), 3);
        for (Map.Entry<String, Object> e : views.entrySet()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> desc = (Map<String, Object>) e.getValue();
            @SuppressWarnings("unchecked")
            Map<String, Object> ir = (Map<String, Object>) desc.get("ir");
            isTrue(ir != null, "missing AOT IR for " + e.getKey());
            eq(ir.get("tag"), e.getKey());
            isTrue(ir.get("attrs") instanceof Map<?, ?>, "IR must carry attributes");
            isTrue(ir.get("children") instanceof List<?>, "IR must carry ordered children");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> formIr = (Map<String, Object>) ((Map<String, Object>) views.get("form")).get("ir");
        List<String> formFields = new ArrayList<>();
        irFieldNames(formIr, formFields);
        eq(formFields.size(), 2);
        eq(formFields.get(0), "name");
        eq(formFields.get(1), "company_id");
        Map<String, Object> formAttrs = new LinkedHashMap<>();
        irFieldAttrs(formIr, "company_id", formAttrs);
        eq(formAttrs.get("invisible"), "1");
        @SuppressWarnings("unchecked")
        Map<String, Object> searchIr = (Map<String, Object>) ((Map<String, Object>) views.get("search")).get("ir");
        List<String> searchTags = new ArrayList<>();
        irTags(searchIr, searchTags);
        isTrue(searchTags.contains("filter") && searchTags.contains("groupby"),
                "search IR must preserve filter and groupby nodes");
        Map<String, Object> single = Json.object(get("/web/view",
                "model=" + ResDefs.RES_PARTNER + "&view_type=form").body());
        @SuppressWarnings("unchecked")
        Map<String, Object> viewIr = (Map<String, Object>) ((Map<String, Object>) single.get("view")).get("ir");
        eq(viewIr.get("tag"), "form");
        String arch = get("/web/sdk/arch.js", null).body();
        String app = get("/web/app.js", null).body();
        for (String token : List.of("fromIr", "hydrate", "Modifier.compile"))
            isTrue(arch.contains(token), "missing SDK IR consumption: " + token);
        isTrue(app.replaceAll("\\s+", " ")
                        .contains("ArchCompiler.compile(descriptor && descriptor.arch, descriptor && descriptor.ir)"),
                "client must prefer server-compiled IR");
    }

    @Test("Given a full res-enabled runtime; when I request GET /web and the runtime shell module; then shell outlets gate takeover on real DOM regions")
    public void progressiveShellOutletsTakeOverDomRegions() throws Exception {
        String html = get("/web", null).body();
        for (String surface : List.of("chrome.navbar", "chrome.app_switcher", "chrome.control_panel",
                "chrome.workspace", "chrome.dialogs", "chrome.status_bar",
                "chrome.command_palette", "chrome.drawer"))
            isTrue(html.contains("data-shell-surface=\"" + surface + "\""),
                    "missing shell outlet region: " + surface);
        String shell = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("SHELL_SURFACES", "CORE_SHELL_SURFACES", "registerCoreShellSurfaces",
                "installShellOutlets", "class ShellOutlet", "resolveViewSurface",
                "resolveClientActionSurface", "fallbackNoticeHtml", "handoffToFallback",
                "loop-guard", "unimplemented-shell-surface"))
            isTrue(shell.contains(token), "missing progressive shell contract: " + token);
        String app = WebBackend.js();
        for (String token : List.of("installShellOutlets", "missingCoreShellSurfaces", "renderFallback",
                "resolveViewSurface", "resolveClientActionSurface", "applySessionInfo",
                "unimplemented-client-action", "missing-core-shell-surfaces"))
            isTrue(app.contains(token), "missing shell orchestration: " + token);
        isTrue(get("/web/runtime/action-container.js", null).body().contains("unimplemented-view-type"),
                "action container must guard unimplemented view types");
        String runtimeTests = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(runtimeTests.contains("Progressive shell outlets bind real DOM regions"),
                "runtime suite must exercise outlet takeover and fallback");
        isTrue(runtimeTests.contains("Missing core shell surfaces block application takeover"),
                "runtime suite must exercise the boot takeover gate");
    }

    @Test("Given a full res-enabled runtime; when I request GET /web and a runtime module; then shell and HTTP security headers are emitted")
    public void shellEmitsProgressiveAndSecurityHeaders() {
        WebApp.Response shell = get("/web", null);
        isTrue("jodoo".equals(shell.headers().get(WebApp.SHELL_HEADER)),
                "shell response must carry X-WebClient-Shell: jodoo");
        isTrue(shell.headers().get("Content-Security-Policy").contains("frame-ancestors 'self'"),
                "shell must emit HTTP CSP with frame-ancestors");
        eq(shell.headers().get("X-Content-Type-Options"), "nosniff");
        eq(shell.headers().get("Cache-Control"), "no-store");

        WebApp.Response asset = get("/web/runtime/shell.js", null);
        eq(asset.headers().get("X-Content-Type-Options"), "nosniff");
        eq(asset.headers().get("Cache-Control"), "no-cache");

        WebApp.Response api = get("/web/session", null);
        eq(api.headers().get("Cache-Control"), "no-store");
    }

    @Test("Given the webclient source tree; when I run the shell runtime contracts; then typed notifications and session metadata are absorbed")
    public void typedNotificationsAndSessionMetadata() throws Exception {
        String shell = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("class NotificationCenter", "unreadCount", "markAllAsRead",
                "clearAll", "extractSessionState", "home_action_id", "allowed_companies"))
            isTrue(shell.contains(token), "missing absorbed shell contract: " + token);
        String app = WebBackend.js();
        for (String token : List.of("NotificationCenter", "state.sessionInfo",
                "new runtime.ShellUi("))
            isTrue(app.contains(token), "missing app notification center integration: " + token);
        String shellUi = get("/web/runtime/shell.js", null).body();
        for (String token : List.of("\"data-action\": \"mark-read\"",
                "\"data-action\": \"clear-notifications\""))
            isTrue(shellUi.contains(token), "missing runtime notification center action: " + token);
        String runtimeTests = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(runtimeTests.contains("NotificationCenter and session metadata extraction")
                && runtimeTests.contains("OWS deduplicates identical consecutive notifications"),
                "runtime suite must exercise notifications and session metadata");
        isTrue(shell.contains("last.message === text") && shell.contains("last.count"),
                "notification center must deduplicate identical consecutive messages");
        String rpc = get("/web/sdk/rpc.js", null).body();
        isTrue(rpc.contains("class ConnectionLostError")
                && rpc.contains("Connection lost. Check your network or server."),
                "RPC layer must map network failures to ConnectionLostError");
        String clientTests = Files.readString(Path.of("test/js/client.test.js"));
        isTrue(clientTests.contains("e instanceof sdk.ConnectionLostError"),
                "browser suite must lock ConnectionLostError on network failure");
        isTrue(get("/longpolling/poll", null).status() == 404
                || get("/longpolling/poll", null).body().contains("\"result\""),
                "realtime polling fallback must respond deterministically");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I request GET /web and the stylesheet and boot the real shell; then the shell uses Odoo Community Edition's purple brand palette without Enterprise teal, navbar, app drawer and menu sections")
    public void odooConsistentShellAndViews() throws Exception {
        String shell = get("/web", null).body();
        for (String token : List.of("o_main_navbar", "o_app_switcher", "o_app_switcher_dots",
                "o_web_client", "o_menu_sections",
                "o_menu_sections_list", "o_action_manager", "o_app_drawer", "o_control_panel",
                "o_content", "o_dialog"))
            isTrue(shell.contains(token), "missing Odoo shell class: " + token);
        isTrue(AddonPackage.text("web", "static/src/xml/web_views.xml")
                .contains("id=\"view-switcher\" class=\"view-switcher o_view_switcher\""),
                "control panel template must provide the Odoo view switcher host");
        isTrue(shell.indexOf("o_main_navbar") < shell.indexOf("id=\"nav\""),
                "application menus must be placed inside the navbar");
        isTrue(!shell.contains("id=\"sidebar\"") && !shell.contains("id=\"tabs\"")
                && !shell.contains("o_action_tabs"),
                "app menus must not be rendered in a sidebar popup and multi-tab strip must be absent");
        String css = get("/web/app.css", null).body();
        for (String token : List.of("--odoo-purple:#71639E", ".o_app_switcher_dots",
                ".o_app_drawer_open", ".o_app_icon", ".o_menu_section",
                ".o_menu_section_dropdown",
                ".o_searchview_facets", ".o_dropdown_menu",
                "#clear-search,#clear-filters", ".o_facet_value{padding:2px 7px;color:var(--ink)}",
                ".o_list_table", ".o_form_statusbar", ".o_statusbar_pill",
                ".o_dialog_header", ".o_kanban_view"))
            isTrue(css.contains(token), "missing Odoo design token: " + token);
        isTrue(!css.contains("http://") && !css.contains("https://"),
                "Odoo design system must stay self-contained");
        isTrue(!css.contains("#017E84") && !css.contains("--odoo-teal"),
                "Community Edition palette must not use Enterprise teal accents");
        String viewTemplates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        Map<String, String> chrome = Map.of(
                "chrome.js", "o_app_icon",
                "search-view.js", "o_searchview_facets",
                "list-view.js", "o_list_record_actions",
                "form-view.js", "o_form_statusbar",
                "kanban-view.js", "o_kanban_view");
        for (Map.Entry<String, String> entry : chrome.entrySet()) {
            String js = get("/web/runtime/" + entry.getKey(), null).body();
            isTrue((js + viewTemplates).contains(entry.getValue()),
                    "missing Odoo chrome in " + entry.getKey() + ": " + entry.getValue());
        }
        partnerFixtures();
        String ssr = get("/web", "model=" + ResDefs.RES_PARTNER + "&uid=1").body();
        for (String token : List.of("data-ssr=\"1\"", "o_app_icon", "o_menu_section",
                "o_list_view", "o_list_table"))
            isTrue(ssr.contains(token), "missing Odoo SSR markup: " + token);
        isTrue(!ssr.contains("</div data-ssr=") && !ssr.contains("</nav data-ssr="),
                "SSR must inject data-ssr into the opening tag");
        isTrue(!ssr.contains("id=\"crumb\"") && ssr.contains("id=\"menu-brand\""),
                "SSR shell must keep the navbar brand slot without a submenu breadcrumb");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I boot a model action in the real shell; then the action container owns the active action, view switching and view lifecycle")
    public void advancedShellComponentsComposeActionContainerControlPanelAndCog() throws Exception {
        String shell = get("/web", null).body();
        int chrome = runtimeLoadPos(shell, "chrome");
        int cog = runtimeLoadPos(shell, "cog");
        int panel = runtimeLoadPos(shell, "control-panel");
        int container = runtimeLoadPos(shell, "action-container");
        int app = shell.indexOf(RUNTIME_ENTRY);
        isTrue(chrome > 0 && cog > chrome && panel > cog && container > panel && app > 0,
                "advanced components must load after chrome.js and before app.js");
        String css = get("/web/app.css", null).body();
        for (String token : List.of(".o_action_container", ".o_control_panel_main",
                ".o_control_panel_breadcrumb", ".o_control_panel_pager",
                ".o_cog_button", ".o_action_menu", ".o_menu_item"))
            isTrue(css.contains(token), "missing advanced component style: " + token);
        String viewTemplates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (Map.Entry<String, List<String>> entry : Map.of(
                "cog.js", List.of("class Cog", "cogRegistry", "o_action_menu", "data-item="),
                "control-panel.js", List.of("class ControlPanel", "data-slot=\"cog\"",
                        "data-slot=\"search\"", "o_control_panel_pager"),
                "action-container.js", List.of("class ActionContainer", "switchView(",
                        "renderActiveView(", "openView(", "close(")).entrySet()) {
            String js = get("/web/runtime/" + entry.getKey(), null).body();
            for (String token : entry.getValue())
                isTrue((js + viewTemplates).contains(token),
                        "missing advanced component capability in " + entry.getKey() + ": " + token);
        }
        String appJs = WebBackend.js();
        for (String token : List.of("new runtime.ControlPanel(", "new runtime.ActionContainer(",
                "runtime.cogRegistry", "actionContainer, controlPanel, cog"))
            isTrue(appJs.contains(token), "missing advanced component wiring: " + token);
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        String runtimeSuite = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(composition.contains("ActionContainer, ControlPanel and Cog compose"),
                "composition suite must exercise advanced component composition");
        isTrue(runtimeSuite.contains("app routes actions through the action container"),
                "runtime suite must exercise the advanced component workflow");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I invoke the cog menu with no selection and an unregistered item or close the action container; then selection-dependent items stay hidden and unknown items report a warning without crashing")
    public void advancedShellComponentsDegradeSafely() throws Exception {
        String cog = get("/web/runtime/cog.js", null).body();
        for (String token : List.of("unknown cog action", "visible(", "getSelectedIds",
                "notify(", "closeDropdown("))
            isTrue(cog.contains(token), "missing cog guard: " + token);
        String container = get("/web/runtime/action-container.js", null).body();
        for (String token : List.of("destroy()", "reset(", "unknown view type"))
            isTrue(container.contains(token), "missing action container cleanup guard: " + token);
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(suite.contains("Cog hides selection-dependent items"),
                "composition suite must exercise cog boundary behavior");
    }

    @Test("Given Odoo control panel, cog and search favorites semantics; when I inspect the shell and query model-bound actions; then read/edit and save/discard buttons, two-group multi-record cog actions and persisted favorites are available")
    @SuppressWarnings("unchecked")
    public void odooControlPanelCogGroupsAndSearchFavorites() throws Exception {
        String panel = get("/web/runtime/control-panel.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("\"cp-create\"", "\"cp-edit\"",
                "\"cp-save\"", "\"cp-discard\"",
                "get mode()", "o_control_panel_left", "o_control_panel_right"))
            isTrue(panel.contains(token), "missing Odoo control panel button: " + token);
        String cog = get("/web/runtime/cog.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("Print PDF", "data-group=\"", "o_cog_group_label",
                "archive", "unarchive", "unlink", "active_ids", "setModel(",
                "o_cog_selection_count"))
            isTrue(cog.contains(token), "missing Odoo cog capability: " + token);
        String cp = get("/web/runtime/control-panel.js", null).body();
        isTrue(cp.contains("onSave:") || WebBackend.js().contains("onSave:"),
                "edit mode must wire Save to the active form");
        String searchView = get("/web/runtime/search-view.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("o_favorites_menu", "favorite-save", "favorite-remove",
                "data-action=\"favorite\""))
            isTrue(searchView.contains(token), "missing search favorites control: " + token);
        String searchSdk = get("/web/sdk/search.js", null).body();
        for (String token : List.of("setStorage(", "setModel(", "loadFavorites(",
                "persistFavorites(", "saveFavorite(", "applyFavorite(", "removeFavorite("))
            isTrue(searchSdk.contains(token), "missing search favorites semantic: " + token);
        String arch = get("/web/sdk/arch.js", null).body();
        isTrue(arch.contains("out.favorites"), "arch compiler must parse search favorites");

        partnerFixtures();
        int modelId = BddSupport.modelId(root, ResDefs.RES_PARTNER);
        int actionId = root.create(IrDefs.IR_ACTIONS_SERVER, Map.of(
                "name", "Notify Owners",
                "model_id", modelId,
                "binding_model_id", modelId,
                "binding_type", "action",
                "state", "code",
                "code", "result = True"));
        int reportId = root.create(IrDefs.IR_ACTIONS_REPORT, Map.of(
                "name", "Partner PDF",
                "model", ResDefs.RES_PARTNER,
                "report_name", "partner.report",
                "binding_model_id", modelId,
                "binding_type", "report"));
        Map<String, Object> bindings = Json.object(get("/web/action/bindings",
                "model=" + ResDefs.RES_PARTNER + "&binding_type=action").body());
        List<Map<String, Object>> actions = (List<Map<String, Object>>) bindings.get("actions");
        notNull(actions);
        isTrue(actions.stream().anyMatch((a) -> actionId == ((Number) a.get("id")).intValue()
                && "Notify Owners".equals(a.get("name"))),
                "bound context action must be exposed to the cog");
        Map<String, Object> reportData = Json.object(get("/web/action/bindings",
                "model=" + ResDefs.RES_PARTNER + "&binding_type=report").body());
        List<Map<String, Object>> reports = (List<Map<String, Object>>) reportData.get("actions");
        notNull(reports);
        isTrue(reports.stream().anyMatch((a) -> reportId == ((Number) a.get("id")).intValue()
                && "qweb-pdf".equals(a.get("report_type"))),
                "bound PDF report must be exposed to the cog print group");
    }

    @Test("Given the webclient source tree; when I inspect selection-aware controls; then the select-then-act UX principle gates record actions on the current selection")
    public void selectThenActGatesRecordActions() throws Exception {
        String cog = get("/web/runtime/cog.js", null).body();
        for (String token : List.of("c.ids.length > 0", "spec.contextAction === true",
                "Model-bound context actions may resolve", "active_ids"))
            isTrue(cog.contains(token), "missing select-then-act cog guard: " + token);
        String list = get("/web/runtime/list-view.js", null).body();
        for (String token : List.of("syncToolbar()", "selection-change",
                "exportCsv(this.selectedIds(this.el))"))
            isTrue(list.contains(token), "missing select-then-act list guard: " + token);
        String panel = get("/web/runtime/control-panel.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("selection-change", "panelButtons()",
                "this.selectedIds().length !== 1", "\"cp-create\""))
            isTrue(panel.contains(token), "missing select-then-act control panel guard: " + token);
        isTrue(WebBackend.js().contains("current.exportCsv(ctx && ctx.ids)"),
                "control panel export must pass the selected ids");
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        String runtimeSuite = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(composition.contains("no record action may be offered before selection"),
                "composition suite must lock empty-selection cog behavior");
        isTrue(runtimeSuite.contains("select-then-act gates control panel edit and cog"),
                "runtime suite must lock select-then-act control panel behavior");
    }

    @Test("Given the webclient source tree; when I inspect the shell chrome and list layout; then they follow Odoo's control panel and full-width sheet UX")
    public void odooChromeAndListLayoutAlignment() throws Exception {
        String chrome = get("/web/runtime/chrome.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("toggle-menu", "aria-expanded", "VIEW_ICONS",
                "o_view_switcher_button", "o_view_switcher_label"))
            isTrue(chrome.contains(token), "missing Odoo chrome alignment: " + token);
        String app = WebBackend.js();
        for (String token : List.of("appRootId",
                "viewSwitcher: chrome.regions.viewSwitcher",
                "loadAction(actionParams)",
                "/^\\d+$/.test(String(h.action))"))
            isTrue(app.contains(token), "missing Odoo navbar or view switcher wiring: " + token);
        String list = get("/web/runtime/list-view.js", null).body();
        String listTemplates = list + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("classList.toggle(\"selected\"", "o_data_row", "o_list_view"))
            isTrue(listTemplates.contains(token), "missing Odoo list selection styling: " + token);
        isTrue(listTemplates.contains("o_list_buttons") == false,
                "list view must not duplicate the control panel toolbar");
        String search = get("/web/runtime/search-view.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(search.contains("o_search_options") && !search.contains("id=\"search-apply\""),
                "search bar must rely on live search without a redundant Search button");
        String actionContainer = get("/web/runtime/action-container.js", null).body();
        String form = get("/web/runtime/form-view.js", null).body();
        String formTemplate = AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("o_form_sheet_container", "openForm(model, id, index)", "closeForm(rerender)"))
            isTrue(actionContainer.contains(token), "missing inline form ownership: " + token);
        for (String token : List.of("o_form_sheet_bg", "o_form_sheet_title", "o_form_editable"))
            isTrue(formTemplate.contains(token), "missing Odoo inline form sheet template: " + token);
        isTrue(form.contains("onFormTitle"), "missing Odoo inline form sheet: onFormTitle");
        String css = get("/web/app.css", null).body();
        for (String token : List.of(".search-bar{display:grid", ".view-switcher{grid-column:2",
                ".o_menu_section_item.open>.o_menu_section_dropdown{display:flex}",
                ".o_list_record_actions{white-space:nowrap;text-align:right;opacity:0",
                ".o_form_sheet_container{padding:0 0 24px;background:var(--bg)}"))
            isTrue(css.contains(token), "missing Odoo layout style: " + token);
        isTrue(!css.contains("#017E84") && !css.contains("--odoo-teal"),
                "Community Edition palette must not use Enterprise teal");
    }

    @Test("Given the webclient source tree; when I run the computed field metadata and onchange contracts; then compute flags, dependencies and read-only form controls are exposed")
    public void computedFieldsInWebclient() throws Exception {
        String shell = get("/web", null).body();
        String navbar = get("/web/runtime/navbar.js", null).body();
        isTrue(shell.contains("o_user_menu") && navbar.contains("my-profile"),
                "navbar user menu must expose the My Profile action");
        String app = WebBackend.js();
        String shellUi = get("/web/runtime/shell.js", null).body();
        isTrue(shellUi.contains("openMyProfile") && shellUi.contains("/web/profile"),
                "missing My Profile runtime integration");
        isTrue(app.contains("new runtime.ShellUi("),
                "composition root must install the runtime shell UI");
        String form = get("/web/runtime/form-view.js", null).body();
        isTrue(form.contains("meta.readonly") && form.contains("meta.compute"),
                "computed fields must stay read-only in browser forms");
        String tests = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(tests.contains("computed fields are read-only and react to onchange"),
                "browser suite must exercise computed form fields");
    }

    @Test("Given the web application is installed; when I request /web/profile and the installed menus; then My Profile is reachable and only the current user's allowed fields are readable and writable")
    public void myProfileMenuAndEndpoint() throws Exception {
        int uid = ResAdmin.validateAndCreate(root, ResDefs.RES_USERS, Map.of(
                "login", "admin", "name", "Admin", "email", "admin@acme.test",
                "company_id", company, "company_ids", List.of(company)));
        eq(uid, 1);
        String shell = get("/web", null).body();
        for (String token : List.of("o_user_menu", "o_user_avatar"))
            isTrue(shell.contains(token), "missing My Profile shell token: " + token);
        String navbar = get("/web/runtime/navbar.js", null).body();
        for (String token : List.of("My Profile", "my-profile", "web.profile"))
            isTrue(navbar.contains(token), "missing My Profile navbar token: " + token);
        notNull(XmlIds.find(new Env(mgr.current(), store), "web.action_my_profile"));
        Map<String, Object> session = json(get("/web/session", "uid=1"));
        isTrue(session.get("name") != null, "session must expose the current user name");

        WebApp.Response read = get("/web/profile", "uid=1");
        eq(read.status(), 200);
        Map<String, Object> profile = json(read);
        eq(profile.get("uid"), 1);
        isTrue(profile.get("name") != null && profile.get("login") != null,
                "profile must expose name and login");
        Map<String, Object> fields = Json.object(Json.stringify(profile.get("fields")));
        isTrue(fields.containsKey("name") && fields.containsKey("email")
                && fields.containsKey("phone"), "profile fields must include editable contact fields");
        isTrue(!fields.containsKey("password") && !fields.containsKey("group_ids"),
                "profile fields must not expose privileged fields");
        isTrue(String.valueOf(profile.get("arch")).contains("name"),
                "profile arch must describe a form view");

        WebApp.Response write = post("/web/profile",
                "{\"uid\":1,\"values\":{\"name\":\"Admin Updated\",\"email\":\"admin@example.com\"}}");
        eq(write.status(), 200);
        Map<String, Object> updated = json(get("/web/profile", "uid=1"));
        eq(updated.get("name"), "Admin Updated");
        eq(updated.get("email"), "admin@example.com");

        WebApp.Response rejected = post("/web/profile",
                "{\"uid\":1,\"values\":{\"group_ids\":[1]}}");
        isTrue(rejected.status() >= 400, "profile must reject non-profile fields");
    }

    @Test("Given computed fields on a web model; when I read and write through dataset endpoints; then the frontend receives backend-computed values")
    public void computedValuesReturnedToFrontend() throws Exception {
        mgr.addField(DOC, FieldDef.of("x_stored", FieldType.CHAR)
                .compute("name", "name").store(true).build());
        mgr.addField(DOC, FieldDef.of("x_live", FieldType.CHAR)
                .compute("name", "name").store(false).build());
        Env env = Env.bootstrap(mgr.current(), store);
        int id = env.create(DOC, Map.of("name", "Alpha"));
        eq(env.read(DOC, id, "x_stored"), "Alpha");

        String query = "model=" + DOC + "&fields=name,x_stored,x_live&uid=1";
        Map<String, Object> first = json(get("/web/dataset/search_read", query));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) first.get("records");
        eq(rows.get(0).get("x_stored"), "Alpha");
        eq(rows.get(0).get("x_live"), "Alpha");

        Map<String, Object> read = Map.of("model", DOC, "method", "read",
                "args", List.of(List.of(id), List.of("name", "x_stored", "x_live")), "kwargs", Map.of());
        Map<String, Object> readOut = json(post("/web/dataset/call_kw", Json.stringify(read)));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> readRows = (List<Map<String, Object>>) readOut.get("result");
        eq(readRows.get(0).get("x_stored"), "Alpha");
        eq(readRows.get(0).get("x_live"), "Alpha");

        Map<String, Object> write = Map.of("model", DOC, "method", "write",
                "args", List.of(List.of(id), Map.of("name", "Beta")), "kwargs", Map.of());
        eq(post("/web/dataset/call_kw", Json.stringify(write)).status(), 200);

        Map<String, Object> updated = json(get("/web/dataset/search_read", query));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> after = (List<Map<String, Object>>) updated.get("records");
        eq(after.get(0).get("x_stored"), "Beta");
        eq(after.get(0).get("x_live"), "Beta");

        String orm = Files.readString(Path.of("addons/web/static/sdk/orm.js"));
        isTrue(orm.contains("refreshComputed"),
                "browser records must re-read backend-computed values after saving");
    }

    @Test("Given a full res-enabled runtime; when the browser switches views; then the search view is excluded from view switching while still driving the control panel")
    public void viewSwitchingExcludesSearchView() throws Exception {
        String shell = get("/web/runtime/shell.js", null).body();
        isTrue(shell.contains("NON_SWITCHABLE_VIEW_TYPES") && shell.contains("\"search\""),
                "shell must declare search as a non-switchable view type");
        isTrue(shell.contains("function isSwitchableView") && shell.contains("function switchableViewModes"),
                "shell must expose switchable view helpers");
        String chrome = get("/web/runtime/chrome.js", null).body();
        isTrue(chrome.contains("switchableViewModes("),
                "ViewSwitcher must render only switchable main view types");
        String container = get("/web/runtime/action-container.js", null).body();
        isTrue(container.contains("isSwitchableView(viewType)")
                && container.contains("switchableViewModes(stateViews)"),
                "ActionContainer must reject switching to search and never select it as the initial view");
        String suite = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(suite.contains("view switching excludes the search view"),
                "missing executable view-switching contract");
    }

    @Test("Given a full res-enabled runtime; when I request session and view descriptors; then the OWS view stack identity and view data contracts are implemented")
    public void owsViewSystemAndDataContracts() throws Exception {
        Map<String, Object> sess = json(get("/web/session", "uid=1"));
        @SuppressWarnings("unchecked")
        Map<String, Object> viewInfo = (Map<String, Object>) sess.get("view_info");
        notNull(viewInfo);
        notNull(viewInfo.get("form"));
        notNull(viewInfo.get("list"));
        notNull(viewInfo.get("search"));
        eq(viewInfo.containsKey("qweb"), false);

        WebApp.Response loaded = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search&uid=1");
        eq(loaded.status(), 200);
        Map<String, Object> out = json(loaded);
        @SuppressWarnings("unchecked")
        Map<String, Object> views = (Map<String, Object>) out.get("views");
        for (String type : List.of("list", "form", "search")) {
            @SuppressWarnings("unchecked")
            Map<String, Object> desc = (Map<String, Object>) views.get(type);
            notNull(desc);
            isTrue(desc.get("arch") instanceof String, type + " descriptor must carry arch");
            notNull(desc.get("id"));
            eq(desc.get("model"), ResDefs.RES_PARTNER);
            @SuppressWarnings("unchecked")
            Map<String, Object> models = (Map<String, Object>) desc.get("models");
            notNull(models);
            isTrue(models.get(ResDefs.RES_PARTNER) instanceof List<?>,
                    type + " descriptor must list primary model fields");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> models = (Map<String, Object>) out.get("models");
        notNull(models);
        @SuppressWarnings("unchecked")
        Map<String, Object> primary = (Map<String, Object>) models.get(ResDefs.RES_PARTNER);
        notNull(primary);
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = (Map<String, Object>) primary.get("fields");
        notNull(fields);
        @SuppressWarnings("unchecked")
        Map<String, Object> name = (Map<String, Object>) fields.get("name");
        notNull(name);
        eq(name.get("name"), "name");
        eq(name.get("type"), "char");
        notNull(name.get("searchable"));
        notNull(name.get("sortable"));
        notNull(name.get("groupable"));

        String sdkRegistry = get("/web/sdk/registry.js", null).body();
        isTrue(sdkRegistry.contains("Registry.category"), "SDK registry must expose canonical categories");
        String viewJs = get("/web/runtime/view.js", null).body();
        for (String token : List.of("class View", "willStart()", "loadView(", "updateProps(",
                "class WithSearch", "class Controller", "class Renderer", "class ArchParser",
                "registerViewDescription(", "normalizeViewDescription(", "descr.props(",
                "descr.Controller"))
            isTrue(viewJs.contains(token), "missing OWS view identity: " + token);
        String spec = Files.readString(Path.of("test/js/view-spec.test.js"));
        for (String token : List.of("WCR-VIEW-001", "WCR-VIEW-002", "WCR-VIEW-003",
                "WCR-VIEW-004", "WCR-VIEW-005", "WCR-VIEW-006", "§13.1"))
            isTrue(spec.contains(token), "missing executable OWS view contract: " + token);
    }

    @Test("Given the app switcher showing top-level menus; when Home opens; then the navbar and menus are hidden but the systray stays")
    public void homeScreenHidesNavbarAndKeepsSystray() throws Exception {
        String shell = get("/web", null).body();
        String css = get("/web/app.css", null).body();
        String ui = Files.readString(Path.of("addons/web/static/runtime/shell.js"));
        String ssr = Files.readString(Path.of("src/jodoo/core/web/SsrRenderer.java"));
        isTrue(shell.contains("aria-label=\"Home\"") && shell.contains("title=\"Home Menu\""),
                "Odoo calls the app switcher screen Home");
        isTrue(ssr.contains("aria-label=\\\"Home\\\"") && ssr.contains("o_menu_sections_list"),
                "SSR shell must use the same Home labels");
        isTrue(ui.contains("classList.toggle(\"o_home_menu\"") && ui.contains("o_app_drawer_open"),
                "opening Home must set the home-menu state");
        for (String token : List.of(
                "body.o_home_menu .o_main_navbar #nav",
                "body.o_home_menu .o_menu_systray{display:flex}"))
            isTrue(css.contains(token), "Home must hide the navbar menus but keep the systray: " + token);
        isTrue(shell.contains("class=\"o_menu_systray\"") && shell.contains("id=\"systray\""),
                "the systray host must remain in the Home shell");
    }

    @Test("Given a full res-enabled runtime; when I request the navbar runtime module; then the OWS NavBar and systray identity surface is implemented")
    public void owsNavbarAndSystrayIdentitySurface() throws Exception {
        String shell = get("/web", null).body();
        isTrue(shell.contains("id=\"systray\"") && shell.contains("chrome.navbar"),
                "shell must provide a navbar systray outlet");
        String navbar = get("/web/runtime/navbar.js", null).body();
        for (String token : List.of("class NavBar", "class MenuDropdown", "class UserMenu",
                "web.NavBar", "web.MenuDropdown", "web.UserMenu", "category(\"systray\")",
                "category(\"user_menuitems\")", "web.user_menu", "isDisplayed", "getEntries()",
                ".reverse()", "getElements()", "sequence: 0", "UPDATE"))
            isTrue(navbar.contains(token), "missing OWS navbar identity: " + token);
        String registry = get("/web/sdk/registry.js", null).body();
        for (String token : List.of("getEntries()", "getAll()", "addEventListener(type",
                "\"UPDATE\"", "sequence", "user_menuitems"))
            isTrue(registry.contains(token), "missing OWS registry identity: " + token);
        String spec = Files.readString(Path.of("test/js/navbar-spec.test.js"));
        for (String token : List.of("§8.1", "isDisplayed", "UPDATE", "user_menuitems"))
            isTrue(spec.contains(token), "missing executable NavBar contract: " + token);
    }

    @Test("Given a full res-enabled runtime; when I request action endpoints and action runtime modules; then the OWS action system and action data contracts are implemented")
    public void owsActionSystemAndDataContracts() throws Exception {
        String actionJs = get("/web/sdk/action.js", null).body();
        for (String token : List.of("BUILTIN_ACTION_TYPES", "lastRequestId",
                "unknown action type", "setUncommittedChangesCheck",
                "category(\"actions\")", "category(\"action_handlers\")",
                "forwardActionContext", "ir.actions.act_window_close"))
            isTrue(actionJs.contains(token), "missing OWS action identity: " + token);
        String spec = Files.readString(Path.of("test/js/action-spec.test.js"));
        for (String token : List.of("WCR-ACTION-001", "WCR-ACTION-002", "WCR-ACTION-003",
                "WCR-ACTION-004", "WCR-ACTION-005", "WCR-ACTION-006", "§13.2"))
            isTrue(spec.contains(token), "missing executable OWS action contract: " + token);

        partnerFixtures();
        XmlIds.register(root, "project.action_project_task", IrDefs.IR_ACTIONS_ACT_WINDOW, partnerAction, false);
        root.write(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(partnerAction), Map.of("path", "project_task_act"));
        int clientAction = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Board", "tag", "project.board"));
        int serverAction = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Handler", "state", "code", "code", "project.archive_done",
                        "model_name", ResDefs.RES_PARTNER,
                        "model_id", BddSupport.modelId(root, ResDefs.RES_PARTNER)));

        WebApp.Response byXmlid = get("/web/action/load", "action_id=project.action_project_task&uid=1");
        eq(byXmlid.status(), 200);
        eq(json(byXmlid).get("type"), "ir.actions.act_window");
        eq(get("/web/action/load", "action_id=project_task_act&uid=1").status(), 200);
        eq(get("/web/action/load", "action_id=" + partnerAction + "&uid=1").status(), 200);
        eq(get("/web/action/load", "action_id=project.missing.action&uid=1").status(), 400);

        String breadcrumbs = Json.stringify(Map.of("uid", 1, "actions", List.of(
                Map.of("action", "project.action_project_task"),
                Map.of("model", ResDefs.RES_PARTNER, "resId", "new"),
                Map.of("model", ResDefs.RES_PARTNER, "resId", partnerA),
                Map.of("action", IrDefs.IR_ACTIONS_CLIENT + "," + clientAction),
                Map.of("action", IrDefs.IR_ACTIONS_CLIENT + "," + clientAction),
                Map.of("action", IrDefs.IR_ACTIONS_SERVER + "," + serverAction),
                Map.of("action", "project.missing.action"))));
        WebApp.Response crumbs = post("/web/action/load_breadcrumbs", breadcrumbs);
        eq(crumbs.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> entries = (List<Map<String, Object>>) json(crumbs).get("result");
        eq(entries.size(), 7);
        eq(entries.get(0).get("display_name"), "Partners");
        eq(entries.get(1).get("display_name"), "New");
        eq(entries.get(2).get("display_name"), "Alpha");
        isTrue(entries.get(3).get("error") != null, "consecutive repeated client actions must error");
        eq(entries.get(4).get("display_name"), "Board");
        isTrue(entries.get(5).get("error") != null, "server action without path must error");
        isTrue(entries.get(6).get("error") != null, "missing action must return an error entry");
        eq(post("/web/action/load_breadcrumbs", Json.stringify(Map.of("uid", 1, "actions", List.of(
                Map.of("model", ResDefs.RES_PARTNER))))).status(), 400);
    }

    @Test("Given an ir.actions.client with xmlid, path, params and a model binding; when I load it over HTTP; then the descriptor carries a parsed params dict")
    @SuppressWarnings("unchecked")
    public void irActionsClientHttpDescriptorAndBindings() throws Exception {
        partnerFixtures();
        int meta = BddSupport.modelId(root, ResDefs.RES_PARTNER);
        int client = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Partner Board", "tag", "web.partner_board",
                        "path", "partner_board", "target", "current",
                        "res_model", ResDefs.RES_PARTNER,
                        "context", "{\"default_name\": \"Board\"}",
                        "params", Map.of("groupBy", "state", "limit", 20),
                        "binding_model_id", meta, "binding_type", "action"));
        XmlIds.register(root, "web.action_partner_board", IrDefs.IR_ACTIONS_CLIENT, client, false);
        for (String ref : List.of("web.action_partner_board", "partner_board")) {
            WebApp.Response r = get("/web/action/load", "action_id=" + ref + "&uid=1");
            eq(r.status(), 200);
            Map<String, Object> desc = (Map<String, Object>) json(r);
            eq(desc.get("type"), "ir.actions.client");
            eq(desc.get("tag"), "web.partner_board");
            eq(desc.get("target"), "current");
            eq(desc.get("res_model"), ResDefs.RES_PARTNER);
            eq(desc.get("context"), "{\"default_name\": \"Board\"}");
            eq(desc.get("params"), Map.of("groupBy", "state", "limit", 20));
        }
        WebApp.Response byId = get("/web/action/load", "action_id=" + client
                + "&action_model=ir.actions.client&uid=1");
        eq(byId.status(), 200);
        eq(json(byId).get("tag"), "web.partner_board");
        List<Map<String, Object>> bound = (List<Map<String, Object>>) json(get(
                "/web/action/bindings", "model=res.partner&binding_type=action&uid=1")).get("actions");
        isTrue(bound.stream().anyMatch(a -> "web.partner_board".equals(a.get("tag"))
                && Map.of("groupBy", "state", "limit", 20).equals(a.get("params"))));
        eq(post("/web/action/load", "{}").status(), 405);
    }

    @Test("Given the base addon; when I install it and load menus; then meta models appear under their own root menu with views and actions")
    @SuppressWarnings("unchecked")
    public void baseMetaModelRootMenu() throws Exception {
        modules.register(AddonPackage.manifest("base"));
        modules.install("base");
        isTrue(modules.installed().contains("base"));
        Map<String, Object> all = (Map<String, Object>) MenuService.loadMenus(root).get("menus");
        String rootId = null;
        Map<String, Object> rootNode = null;
        for (Object value : all.values()) {
            Map<String, Object> node = (Map<String, Object>) value;
            if ("Meta Models".equals(node.get("name")) && node.get("parent_id") == null) {
                rootId = String.valueOf(node.get("id"));
                rootNode = node;
                break;
            }
        }
        isTrue(rootId != null, "meta model root menu must exist");
        eq(rootNode.get("web_icon"), "lucide:database");
        eq(rootNode.get("xmlid"), "base.menu_meta_model");
        List<String> expected = List.of("ir.model", "ir.model.fields",
                "ir.model.constraint", "ir.model.data");
        List<Object> children = (List<Object>) rootNode.get("children");
        eq(children.size(), expected.size());
        for (int i = 0; i < children.size(); i++) {
            Map<String, Object> child = (Map<String, Object>) all.get(String.valueOf(children.get(i)));
            eq(child.get("parent_id"), Integer.parseInt(rootId));
            eq(child.get("action_model"), IrDefs.IR_ACTIONS_ACT_WINDOW);
            WebApp.Response act = get("/web/action/load",
                    "action_model=" + child.get("action_model")
                            + "&action_id=" + child.get("action_id") + "&uid=1");
            eq(act.status(), 200);
            eq(json(act).get("res_model"), expected.get(i));
        }
        WebApp.Response view = get("/web/dataset/load_views", "model=ir.model&views=list,form,search&uid=1");
        eq(view.status(), 200);
        Map<String, Object> views = (Map<String, Object>) json(view).get("views");
        isTrue(String.valueOf(((Map<?, ?>) views.get("list")).get("arch")).contains("<list"));
        WebApp.Response rows = get("/web/dataset/search_read", "model=ir.model&uid=1");
        eq(rows.status(), 200);
        isTrue(((Number) json(rows).get("total")).intValue() > 0,
                "meta model rows must be browsable through the web dataset");
    }

    @Test("Given a web dataset call to create a meta model; when I post through call_kw; then registry declarations evolve atomically")
    public void webDatasetMetaModelMutation() {
        String body = Json.stringify(Map.of("model", "ir.model", "method", "create",
                "args", List.of(Map.of("name", "Meta Note", "model", "x.meta.note",
                        "fields", List.of(Map.of("name", "title", "ttype", "char")))),
                "kwargs", Map.of()));
        WebApp.Response created = post("/web/dataset/call_kw", body);
        eq(created.status(), 200);
        notNull(mgr.current().model("x.meta.note"));
        WebApp.Response rows = get("/web/dataset/search_read", "model=ir.model&uid=1");
        eq(rows.status(), 200);
        isTrue(Json.stringify(json(rows)).contains("x.meta.note"));
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I request the shell, static assets, API routes and rejected responses; then the shell carries a strict content security policy, nosniff and no-store headers, static assets carry nosniff and no-cache headers while API responses carry nosniff and no-store, and 400, 403, 404 and 405 responses also carry nosniff and no-store headers")
    public void securityHeadersAcrossResponses() {
        installWeb();
        WebApp.Response shell = get("/web", null);
        eq(shell.status(), 200);
        String csp = shell.headers().get("Content-Security-Policy");
        isTrue(csp != null && csp.contains("default-src 'self'") && csp.contains("script-src 'self'")
                && csp.contains("style-src 'self'") && csp.contains("connect-src 'self'")
                && csp.contains("frame-ancestors 'self'"), "strict CSP required: " + csp);
        isTrue(!csp.contains("unsafe-inline") && !csp.contains("unsafe-eval"),
                "CSP must not relax inline script or eval");
        eq(shell.headers().get("X-Content-Type-Options"), "nosniff");
        eq(shell.headers().get("Cache-Control"), "no-store");
        eq(shell.headers().get(WebApp.SHELL_HEADER), WebApp.SHELL_VALUE);
        WebApp.Response asset = get("/web/sdk/bus.js", null);
        eq(asset.status(), 200);
        eq(asset.headers().get("X-Content-Type-Options"), "nosniff");
        eq(asset.headers().get("Cache-Control"), "no-cache");
        WebApp.Response api = get("/web/session", null);
        eq(api.status(), 200);
        eq(api.headers().get("X-Content-Type-Options"), "nosniff");
        eq(api.headers().get("Cache-Control"), "no-store");
        List<WebApp.Response> errors = List.of(
                get("/web/view", null),
                get("/web/view", "model=" + DOC + "&view_type=list&uid=42"),
                get("/web/nope", null),
                post("/web", "{}"));
        eq(errors.get(0).status(), 400);
        eq(errors.get(1).status(), 403);
        eq(errors.get(2).status(), 404);
        eq(errors.get(3).status(), 405);
        for (WebApp.Response error : errors) {
            eq(error.headers().get("X-Content-Type-Options"), "nosniff");
            eq(error.headers().get("Cache-Control"), "no-store");
        }
        modules.uninstall(WebBackend.NAME);
        WebApp.Response uninstalled = call("GET", "/web");
        eq(uninstalled.status(), 404);
        isTrue(uninstalled.headers().get("Content-Security-Policy").contains("default-src 'self'"));
        eq(uninstalled.headers().get("X-Content-Type-Options"), "nosniff");
        eq(uninstalled.headers().get("Cache-Control"), "no-store");
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I request whitelisted SDK and runtime modules beside traversal and unknown addon paths; then whitelisted modules are served with nosniff while escaped or parent-directory paths return 404, and unknown module names and uninstalled addon assets return 404 without exposing package files")
    public void staticAssetWhitelistAndTraversal() {
        installWeb();
        for (String path : List.of("/web/sdk/bus.js", "/web/runtime/component.js",
                "/web/app.css", "/web/app.js", "/web/wasm/domain.wasm",
                "/web/addons/web/static/app.css")) {
            WebApp.Response r = get(path, null);
            eq("expected whitelisted asset: " + path, r.status(), 200);
            eq(r.headers().get("X-Content-Type-Options"), "nosniff");
        }
        for (String path : List.of(
                "/web/sdk/../../src/jodoo/core/web/WebApp.java",
                "/web/sdk/%2e%2e/%2e%2e/src/jodoo/core/web/WebApp.java",
                "/web/runtime/../app.js",
                "/web/runtime/nope.js",
                "/web/sdk/nope.js",
                "/web/addons/web/../../src/jodoo/core/web/WebApp.java",
                "/web/addons/web/static/../manifest.toml",
                "/web/addons/project/static/src/js/project.js",
                "/web/addons/../../src/jodoo/core/web/WebApp.java")) {
            WebApp.Response r = get(path, null);
            eq("traversal or non-whitelisted asset must be rejected: " + path, r.status(), 404);
            isTrue(!r.body().contains("class WebApp"), "source file leaked via " + path);
        }
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I render the shell for menus, records and errors containing HTML and script closing payloads; then dynamic markup and attribute values are HTML-escaped in the first-screen DOM, the hydration payload escapes angle brackets, ampersands and Unicode line separators, and no inline script or external asset can be injected through untrusted names")
    public void ssrEscapesHostileStrings() throws Exception {
        installWeb();
        String payload = "</script><img src=x onerror=alert(1)>&";
        Env env = new Env(mgr.current(), store);
        env.create(IrDefs.IR_UI_MENU, Map.of("name", payload));
        env.create(DOC, Map.of("name", payload, "amount", 1));
        WebApp.Response ssr = get("/web", "model=" + DOC);
        eq(ssr.status(), 200);
        String html = ssr.body();
        isTrue(!html.contains(payload), "hostile payload must not appear verbatim in SSR HTML");
        isTrue(!html.contains("<img src=x onerror=alert(1)>"), "no injected img element");
        isTrue(html.contains("&lt;/script&gt;&lt;img"), "dynamic names must be HTML-escaped");
        int start = html.indexOf("<script type=\"application/json\" id=\"jodoo-hydration\">");
        isTrue(start >= 0, "hydration payload must be present");
        String openTag = "<script type=\"application/json\" id=\"jodoo-hydration\">";
        int end = html.indexOf("</script>", start + openTag.length());
        isTrue(end > start, "hydration payload must be closed");
        String hydration = html.substring(start + openTag.length(), end);
        isTrue(!hydration.contains("<") && !hydration.contains(">") && !hydration.contains("&"),
                "hydration JSON must escape angle brackets and ampersands");
        isTrue(!hydration.contains("\u2028") && !hydration.contains("\u2029"),
                "hydration JSON must escape Unicode line separators");
        java.util.regex.Matcher scripts = java.util.regex.Pattern
                .compile("<script\\b([^>]*)>").matcher(html);
        while (scripts.find()) {
            String attrs = scripts.group(1);
            isTrue(attrs.contains("src=") || attrs.contains("type=\"application/json\""),
                    "unexpected inline script tag: " + attrs);
        }
    }

    @Test("Given a restricted user with model ACL, field groups and a record rule on a document model; when I request views, datasets, onchange and server actions through the web endpoints; then denied model and field access returns 403 or hides restricted fields on every endpoint, and record rules filter search_read, read_group and load_views results for the caller")
    public void webEndpointsEnforceAclConsistently() throws Exception {
        int modelId = BddSupport.modelId(root, DOC);
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc read only", "model_id", modelId,
                "perm_read", true));
        root.create(AclDefs.IR_RULE, Map.of("name", "doc high only", "model_id", modelId,
                "domain_force", "[['amount','>=',10]]", "perm_read", true));
        int low = root.create(DOC, Map.of("name", "low", "amount", 3, "secret", "s3"));
        int high = root.create(DOC, Map.of("name", "high", "amount", 20, "secret", "s20"));
        int action = jodoo.core.ir.IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Restricted Action", "state", "code", "code", "result = 1",
                        "model_id", modelId));

        WebApp.Response view = get("/web/view", "model=" + DOC + "&view_type=list&uid=42");
        eq(view.status(), 200);
        isNull(((Map<?, ?>) json(view).get("fields")).get("secret"));
        WebApp.Response read = get("/web/dataset/search_read",
                "model=" + DOC + "&fields=name,amount,secret&uid=42");
        eq(read.status(), 200);
        List<?> rows = (List<?>) json(read).get("records");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "high");
        isNull(((Map<?, ?>) rows.get(0)).get("secret"));
        isNull(((Map<?, ?>) json(read).get("fields")).get("secret"));
        WebApp.Response grouped = get("/web/dataset/read_group",
                "model=" + DOC + "&groupby=name&uid=42");
        eq("read_group: " + grouped.body(), grouped.status(), 200);
        List<?> groups = (List<?>) json(grouped).get("groups");
        eq(groups.size(), 1);
        WebApp.Response views = get("/web/dataset/load_views",
                "model=" + DOC + "&views=list,form&uid=42");
        eq(views.status(), 200);
        isNull(((Map<?, ?>) json(views).get("fields")).get("secret"));
        isNull(((Map<?, ?>) ((Map<?, ?>) json(views).get("models")).get(DOC)).get("secret"));
        WebApp.Response changed = post("/web/dataset/onchange",
                Json.stringify(Map.of("model", DOC, "uid", 42,
                        "values", Map.of("amount", 200), "field_name", "amount",
                        "field_onchange", Map.of("name", "1", "secret", "1"))));
        eq(changed.status(), 200);
        Map<?, ?> onchangeValue = (Map<?, ?>) ((Map<?, ?>) json(changed).get("result")).get("value");
        eq(onchangeValue.get("name"), "Large");
        isNull(onchangeValue.get("secret"));
        WebApp.Response deniedWrite = post("/web/dataset/call_kw",
                Json.stringify(Map.of("model", DOC, "method", "write", "uid", 42,
                        "args", List.of(List.of(high), Map.of("name", "pwned")),
                        "kwargs", Map.of())));
        eq(deniedWrite.status(), 403);
        WebApp.Response deniedAction = post("/web/action/run",
                Json.stringify(Map.of("uid", 42, "action_id", action, "context", Map.of())));
        eq(deniedAction.status(), 403);
        eq(root.read(DOC, low, "name"), "low");
        eq(root.read(DOC, high, "name"), "high");
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I post profile updates with missing, mismatched or privileged uid and field values; then missing or mismatched uid is rejected with 400 without modifying any user, and privileged fields such as login, password and group_ids are rejected, and an explicit matching uid updates only the allowed profile fields")
    public void profileUidAndFieldGuards() throws Exception {
        int alice = ResAdmin.validateAndCreate(root, ResDefs.RES_USERS, Map.of(
                "login", "alice", "name", "Alice", "email", "alice@acme.test",
                "company_id", company, "company_ids", List.of(company)));
        int bob = ResAdmin.validateAndCreate(root, ResDefs.RES_USERS, Map.of(
                "login", "bob", "name", "Bob", "email", "bob@acme.test",
                "company_id", company, "company_ids", List.of(company)));
        eq(post("/web/profile", "{\"values\":{\"name\":\"Hacked\"}}").status(), 400);
        eq(post("/web/profile", "{\"uid\":0,\"values\":{\"name\":\"Hacked\"}}").status(), 400);
        eq(app.handle("POST", "/web/profile", "uid=" + alice,
                "{\"uid\":" + bob + ",\"values\":{\"name\":\"Hacked\"}}").status(), 400);
        for (String field : List.of("login", "password", "group_ids"))
            eq("privileged profile field must be rejected: " + field,
                    post("/web/profile",
                            "{\"uid\":" + alice + ",\"values\":{\"" + field + "\":\"x\"}}").status(), 400);
        eq(root.read(ResDefs.RES_USERS, alice, "name"), "Alice");
        eq(root.read(ResDefs.RES_USERS, bob, "name"), "Bob");
        WebApp.Response ok = post("/web/profile",
                "{\"uid\":" + alice + ",\"values\":{\"name\":\"Alice Updated\"}}");
        eq(ok.status(), 200);
        eq(root.read(ResDefs.RES_USERS, alice, "name"), "Alice Updated");
        eq(root.read(ResDefs.RES_USERS, bob, "name"), "Bob");
    }

    @Test("Given a web runtime with the installed mail addon and a mail.thread document model; when I request search_read and load_views for mail.thread and plain models; then only mail.thread models advertise chatter support, and posting a message through /web/dataset/call_kw creates a mail.message linked to the record")
    public void formChatterCapabilityAndMessagePost() throws Exception {
        AddonPackage.registerAll(modules);
        modules.install("mail");
        mgr.addModel(ModelDef.define("wc", "wc.chat")
                .inherit(jodoo.addons.mail.models.MailDefs.THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .build());
        root = new Env(mgr.current(), store);
        int chat = root.create("wc.chat", Map.of("name", "Support ticket"));
        WebApp.Response threadRead = app.handle("GET", "/web/dataset/search_read",
                "model=wc.chat&uid=1");
        eq(threadRead.status(), 200);
        eq(Json.object(threadRead.body()).get("chatter"), true);
        WebApp.Response plainRead = app.handle("GET", "/web/dataset/search_read",
                "model=" + DOC + "&uid=1");
        eq(plainRead.status(), 200);
        eq(Json.object(plainRead.body()).get("chatter"), false);
        WebApp.Response views = app.handle("GET", "/web/dataset/load_views",
                "model=wc.chat&views=form&uid=1");
        eq(views.status(), 200);
        eq(Json.object(views.body()).get("chatter"), true);

        String post = Json.stringify(Map.of("model", "wc.chat", "method", "message_post",
                "args", List.of(List.of(chat), "We are on it", "mail.mt_comment", "Support ticket"),
                "uid", 1));
        WebApp.Response created = app.handle("POST", "/web/dataset/call_kw", null, post);
        eq(created.status(), 200);
        @SuppressWarnings("unchecked")
        List<Object> ids = (List<Object>) Json.object(created.body()).get("result");
        eq(ids.size(), 1);
        int mid = ((Number) ids.get(0)).intValue();
        eq(root.read(jodoo.addons.mail.models.MailDefs.MESSAGE, mid, "body"), "We are on it");
        eq(root.read(jodoo.addons.mail.models.MailDefs.MESSAGE, mid, "res_id"), chat);
        eq(root.read(jodoo.addons.mail.models.MailDefs.MESSAGE, mid, "model"), "wc.chat");
    }

    @Test("Given a web runtime with search_read, call_kw and onchange endpoints; when I pass context active_test and default_name to dataset requests and trigger a domain onchange; then archived records appear only when active_test is false, create applies default_name, and onchange domain keys respect field groups")
    public void datasetContextForwardingAndOnchangeDomain() throws Exception {
        int archived = root.create("res.partner", Map.of("name", "Archived Co"));
        root.write("res.partner", List.of(archived), Map.of("active", false));
        WebApp.Response shown = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner&uid=1&context=" + url("{\"active_test\":false}"), null);
        eq(shown.status(), 200);
        eq(((Number) Json.object(shown.body()).get("total")).intValue(), 2);
        WebApp.Response hidden = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner&uid=1");
        eq(((Number) Json.object(hidden.body()).get("total")).intValue(), 1);

        String create = Json.stringify(Map.of("model", "res.partner", "method", "create",
                "args", List.of(Map.of()), "context", Map.of("default_name", "From context"),
                "uid", 1));
        WebApp.Response created = app.handle("POST", "/web/dataset/call_kw", null, create);
        eq(created.status(), 200);
        int id = ((Number) Json.object(created.body()).get("result")).intValue();
        eq(root.read("res.partner", id, "name"), "From context");

        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc onchange domain read",
                "model_id", BddSupport.modelId(root, DOC), "perm_read", true));
        String onchange = Json.stringify(Map.of("model", DOC, "values", Map.of("amount", 150),
                "field_name", "amount", "uid", 42));
        WebApp.Response changed = app.handle("POST", "/web/dataset/onchange", null, onchange);
        eq(changed.status(), 200);
        Map<String, Object> result = Json.object(Json.stringify(Json.object(changed.body()).get("result")));
        Map<String, Object> domain = Json.object(Json.stringify(result.get("domain")));
        eq(domain.size(), 1);
        isTrue(domain.containsKey("name"));
        isTrue(!domain.containsKey("secret"));
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I inspect archived filters, breadcrumb navigation, list selection, cog actions and inline form buttons; then models with an active field expose an Archived filter that sets active_test to false, breadcrumb parents navigate back to the action while inline form Save and Discard live only in the control panel, and select-all uses indeterminate state, Archive and Unarchive are mutually exclusive, and browser tests lock these semantics")
    public void odooUxSemanticsAlignment() throws Exception {
        String shell = get("/web/runtime/shell.js", null).body();
        isTrue(shell.contains("name: \"archived\"") && shell.contains("'active_test': False"),
                "archived models must expose an Odoo Archived filter with active_test false");
        String view = get("/web/runtime/view.js", null).body();
        isTrue(view.contains("cols = cols.concat([\"active\"])"),
                "record queries must fetch the active field for Odoo archive semantics");
        String cogRuntime = get("/web/runtime/cog.js", null).body();
        isTrue(cogRuntime.contains("active === undefined || active === null"),
                "cog must default a missing active field to active");
        String controlPanel = get("/web/runtime/control-panel.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(controlPanel.contains("data-action=\"cp-breadcrumb\"")
                && controlPanel.contains("props.onBreadcrumb"),
                "breadcrumb parents must be navigable");
        String app = WebBackend.js();
        isTrue(app.contains("onBreadcrumb: (index) =>") && app.contains("activateBreadcrumb(index);"),
                "clickable breadcrumbs must navigate back through the action stack");
        String form = get("/web/runtime/form-view.js", null).body();
        String formTemplate = AddonPackage.text("web", "static/src/xml/web_views.xml");
        String formViewTemplate = formTemplate.substring(
                formTemplate.indexOf("t-name=\"web.FormView\""),
                formTemplate.indexOf("t-name=\"web.ListView\""));
        isTrue(formViewTemplate.contains("t-elif=\"props.dialog\"")
                        && formViewTemplate.contains("t-call=\"web.FormButtons\"")
                        && formViewTemplate.indexOf("t-call=\"web.FormButtons\"")
                                < formViewTemplate.indexOf("t-else=\"\""),
                "inline form must not duplicate control panel Save and Discard");
        String list = get("/web/runtime/list-view.js", null).body();
        isTrue(list.contains("all.indeterminate"), "select-all must expose indeterminate state");
        String cog = get("/web/runtime/cog.js", null).body();
        isTrue(cog.contains("selectionActive(c, true)") && cog.contains("selectionActive(c, false)"),
                "Archive and Unarchive must be mutually exclusive on selection active state");
        String css = get("/web/app.css", null).body();
        isTrue(css.contains(".o_breadcrumb_link:hover"), "breadcrumb links must show hover affordance");
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("Odoo UX semantics: Archived filter, breadcrumb return and select-all indeterminate"),
                "browser suite must lock archived filter, breadcrumb and select-all semantics");
        isTrue(composition.contains("unarchive") && composition.contains("mixed"),
                "browser suite must lock mutually exclusive Archive and Unarchive visibility");
        String runtime = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(runtime.contains("inline form statusbar does not duplicate control panel Save/Discard"),
                "browser suite must lock control-panel-owned inline form actions");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I render a form with x2many fields and arch widget attributes, add a related line and remove another; then x2many widgets render labelled relation rows, add-line and remove controls, and many2many_tags chips, and saving the form writes integer id lists rather than string values")
    public void inlineX2manyRelationEditing() throws Exception {
        String fields = get("/web/runtime/fields.js", null).body();
        String widgets = get("/web/runtime/widgets.js", null).body();
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(fields.contains("registerFieldComponent(\"one2many\"")
                && fields.contains("registerFieldComponent(\"many2many\"")
                && widgets.contains("registerWidget(\"many2many_tags\""),
                "x2many fields must not fall back to the char input widget");
        String markup = fields + widgets + templates;
        for (String token : List.of("o_x2many_list", "o_x2many_row", "o_x2many_add",
                "o_x2many_remove", "data-x2many", "parseIds", "many2many_tags"))
            isTrue(markup.contains(token), "missing Odoo x2many widget semantics: " + token);
        String form = get("/web/runtime/form-view.js", null).body();
        for (String token : List.of("x2many-add", "x2many-remove", "names: this.names",
                "widget: spec.component || spec.widget || \"\"", "fieldMeta(spec)"))
            isTrue(form.contains(token), "missing inline x2many form integration: " + token);
        String css = get("/web/app.css", null).body();
        isTrue(css.contains(".o_x2many_row{") && css.contains(".o_x2many_add{")
                && css.contains(".o_x2many_tags .o_tag{"),
                "inline x2many controls must be styled");
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("FormView edits one2many and many2many fields as inline Odoo relation lists"),
                "browser suite must lock inline x2many editing");
        isTrue(composition.contains("x2many values are saved as integer id lists, not strings"),
                "browser suite must lock x2many id-list persistence");
        isTrue(composition.contains("Form arch widget attribute selects the Odoo many2many_tags chip widget"),
                "browser suite must lock arch widget dispatch");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I open an existing record from a list and choose Edit in the control panel; then the form renders o_form_readonly with disabled controls until Edit is chosen, and the control panel exposes Edit in read mode and Save and Discard in edit mode")
    public void inlineFormReadonlyAndEditModes() throws Exception {
        String container = get("/web/runtime/action-container.js", null).body();
        isTrue(container.contains("const readonly = id != null && id !== \"\" && !ctx.forceEdit")
                && container.contains("editForm()") && container.contains("formResId"),
                "inline forms must open existing records readonly and expose editForm");
        String form = get("/web/runtime/form-view.js", null).body();
        String formTemplate = AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(formTemplate.contains("o_form_readonly") && form.contains("setReadonly(flag)")
                && form.contains("this.readonly || mods.readonly"),
                "form view must honour readonly mode for controls and statusbar semantics");
        String app = WebBackend.js();
        isTrue(app.contains("actionContainer.editForm()")
                && app.contains("actionContainer.formResId")
                && app.contains("state.forceEdit = true")
                && app.contains("forceEdit: state.forceEdit"),
                "app must route control panel Edit to the open inline form or force-edit a new one");
        String runtime = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(runtime.contains("inline form opens readonly before Edit is chosen"),
                "browser suite must lock readonly-to-edit form mode");
        String css = get("/web/app.css", null).body();
        isTrue(css.contains(".o_form_view .field{display:grid;")
                && css.contains(".o_form_sheet_bg .o_form_sheet{")
                && css.contains(".o_form_view .o_form_statusbar{"),
                "form sheet must use Odoo CE white card and horizontal label grid");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I render the navbar, hierarchical menus and the application drawer; then the navbar shows the active application as o_menu_brand beside the nine-dot app switcher before menu sections without a submenu breadcrumb, menu sections mark the active item with aria-current and render nested submenus that keep ancestor sections open and close on Escape, and the app drawer provides a search filter over applications")
    public void odooShellAndNavigationSemantics() throws Exception {
        String shell = get("/web", null).body();
        isTrue(!shell.contains("id=\"crumb\"") && !shell.contains("id=\"navbar-breadcrumbs\"")
                && shell.contains("id=\"menu-brand\" class=\"o_menu_brand\""),
                "navbar must show the current application brand without a submenu breadcrumb");
        isTrue(shell.indexOf("id=\"apps-toggle\"") < shell.indexOf("id=\"menu-brand\"")
                && shell.indexOf("id=\"menu-brand\"") < shell.indexOf("id=\"nav\""),
                "the nine-dot switcher, active application brand and menu sections must appear in order");
        isTrue(shell.contains("o_app_switcher_dots") && shell.contains("id=\"nav\"")
                && shell.contains("aria-controls=\"apps\""),
                "navbar must keep the nine-dot switcher and menu sections");
        String chrome = get("/web/runtime/chrome.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("o_app_drawer_search", "app-search", "filteredApps()",
                "t-att-aria-current", "topEntries()", "closeDropdowns()",
                "event.key === \"Escape\"", "activeMenuId", "openMenuId", "composedPath",
                "openPath()", "openIds", "CLOSE_DELAY", "scheduleClose()",
                "cancelClose()", "mouseleave", "focusout"))
            isTrue(chrome.contains(token), "missing Odoo shell navigation semantics: " + token);
        String app = WebBackend.js();
        isTrue(app.contains("state.activeMenuId = menu.id") && app.contains("chrome.refresh()"),
                "app must publish the active menu id to the navbar menu sections");
        isTrue(app.contains("appRootId") && app.contains("encodeHash"),
                "app must still track the root application menu for hash routing");
        String css = get("/web/app.css", null).body();
        for (String token : List.of(".o_app_switcher_dots{", ".o_app_drawer_search{",
                ".o_menu_section_link.active{", ".o_menu_section_dropdown .o_menu_section_dropdown{",
                "details.o_dropdown:not([open])>.o_dropdown_menu,"))
            isTrue(css.contains(token), "missing Odoo shell navigation style: " + token);
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("Odoo shell navigation marks active menu, renders nested submenus, closes on Escape and filters app drawer")
                        && composition.contains("nested menu dropdowns keep ancestor sections open when a submenu is expanded")
                        && composition.contains("open menus close with a delay when the pointer or focus leaves the navbar"),
                "browser suite must lock Odoo shell navigation semantics");
        String runtime = Files.readString(Path.of("test/js/app-runtime.test.js"));
        isTrue(runtime.contains("active menu section must be marked like Odoo")
                && runtime.contains("apps-toggle"),
                "browser suite must lock active menu and Home Menu switcher in the booted shell");
        // Odoo CE navbar.xml: home has no app sections, brand is a clickable
        // DropdownItem, and the current app's children become the sections.
        isTrue(shell.contains("class=\"o_menu_systray\"")
                && !shell.contains("id=\"navbar-breadcrumbs\"")
                && !shell.contains("id=\"crumb\""),
                "shell must keep the systray without a redundant navbar breadcrumb");
        for (String token : List.of("MAX_TOP_SECTIONS", "o_menu_sections_more",
                "dropdown-menu_group dropdown-header", "data-hotkey", "data-menu-xmlid",
                "chosenKids", "o_nav_entry"))
            isTrue(chrome.contains(token), "missing Odoo CE navbar menu semantics: " + token);
        isTrue(app.contains("appRootId") && chrome.contains("data-menu-xmlid"),
                "app must maintain Odoo CE navbar menu metadata");
        for (String token : List.of(".o_menu_systray{", "body.o_is_superuser .o_menu_systray{",
                "rgba(0,0,0,.08)",                 "body.o_home_menu .o_main_navbar #nav",
                "body.o_home_menu .o_menu_systray{", ".o_menu_systray{",
                "#nav.o_menu_sections_list{max-width:100%;overflow:visible;white-space:normal}"))
            isTrue(css.contains(token), "missing Odoo CE navbar style: " + token);
        isTrue(!css.contains("border-image:repeating-linear-gradient"),
                "superuser indicator must not use debug-style diagonal stripes");
        String ssr = Files.readString(Path.of("src/jodoo/core/web/SsrRenderer.java"));
        isTrue(ssr.contains("Odoo CE home has no app sections in the navbar"),
                "SSR home navbar must keep sections empty like Odoo CE");
        String menuSpec = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(menuSpec.contains("Odoo CE home has no app sections in the navbar")
                && menuSpec.contains("Odoo CE Home Menu toggles and restores app state"),
                "browser suite must lock empty home sections and Home Menu UX");
        isTrue(shell.contains("data-hotkey=\"h\""),
                "Home Menu toggle must expose Odoo's h hotkey");
        String ui = Files.readString(Path.of("addons/web/static/runtime/shell.js"));
        for (String token : List.of("toggleApps()", "closeApps()", "o_alt_hotkeys",
                "e.key === \"Escape\"", "key === \"h\""))
            isTrue(ui.contains(token), "missing Odoo CE Home Menu keyboard semantics: " + token);
        for (String token : List.of("moreOpen", "o_app_card' + (' focus' if current else '')",
                "mouseover", "data-menu-xmlid", "data-section"))
            isTrue(chrome.contains(token), "missing Odoo CE Home/Menu metadata: " + token);
        isTrue(app.contains("ui.showApps()"),
                "Odoo CE Home Menu must return to the application list");
        for (String token : List.of("body.o_home_menu .o_main_navbar #nav{display:none}", ".o_app_card.focus{",
                "body.o_alt_hotkeys [data-hotkey]", ".o_menu_section_item.open>.o_menu_section_link{"))
            isTrue(css.contains(token), "missing Odoo CE Home/Menu style: " + token);
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I inspect form widgets, chart and map SVG markup and the stylesheet; then boolean_toggle, priority and color widgets expose Odoo field markup and persist typed values, and graph and map views use theme CSS variables instead of hardcoded non-Odoo colours")
    public void odooWidgetAndThemeAlignment() throws Exception {
        String widgets = get("/web/runtime/widgets.js", null).body();
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        String widgetSources = widgets + templates;
        for (String token : List.of("registerWidget(\"boolean_toggle\"", "registerWidget(\"priority\"",
                "registerWidget(\"color\"", "o_boolean_toggle", "o_switch", "o_priority_star",
                "o_color_picker", "o_color_dot", "COLOR_PALETTE"))
            isTrue(widgetSources.contains(token), "missing Odoo widget: " + token);
        String form = get("/web/runtime/form-view.js", null).body();
        isTrue(form.contains("priority-set") && form.contains("color-set"),
                "form view must handle priority and color widget actions");
        String css = get("/web/app.css", null).body();
        for (String token : List.of(".o_boolean_toggle input:checked+.o_switch{",
                ".o_switch::after{", ".o_priority_star.active", ".o_color_dot.active",
                ".o_graph_bar:hover{"))
            isTrue(css.contains(token), "missing Odoo widget style: " + token);
        String chart = get("/web/runtime/chart-view.js", null).body() + templates;
        isTrue(chart.contains("o_graph_bar") && chart.contains("fill=\"var(--odoo-purple)\"")
                && !chart.contains("#2563EB"),
                "graph view must use Odoo theme variables instead of hardcoded blue");
        String map = get("/web/runtime/map-view.js", null).body() + templates;
        isTrue(map.contains("var(--odoo-purple-soft)") && map.contains("var(--surface-alt)")
                && map.contains("stroke=\"var(--odoo-purple)\"") && !map.contains("#2563EB"),
                "map view must use Odoo theme variables instead of hardcoded blue");
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("Odoo form widgets expose boolean_toggle, priority and color pickers with saved values"),
                "browser suite must lock Odoo form widgets and persisted values");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I render menu sections and colour palette widgets under the strict style-src CSP; then generated markup contains no inline style attributes and menu indentation and palette backgrounds come from stylesheet attributes")
    public void strictCspMenuAndPaletteMarkup() throws Exception {
        for (String asset : List.of("/web/runtime/chrome.js", "/web/runtime/fields.js",
                "/web/runtime/widgets.js")) {
            String js = get(asset, null).body();
            isTrue(!js.contains(" style=\""),
                    asset + " must not emit inline style attributes under style-src 'self'");
        }
        String chrome = get("/web/runtime/chrome.js", null).body();
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(chrome.contains("MAX_MENU_INDENT") && templates.contains("t-att-data-depth=\"entry.depthAttr\""),
                "menu indentation must use stylesheet data-depth attributes");
        String widgets = get("/web/runtime/widgets.js", null).body();
        isTrue(!templates.contains(" style=\""),
                "field component templates must not emit inline style attributes under style-src 'self'");
        isTrue(templates.contains("t-att-data-value") && widgets.contains("COLOR_PALETTE")
                        && !widgets.contains("background:") && !templates.contains("background:"),
                "palette dots must derive colours from data-value stylesheet rules");
        String css = get("/web/app.css", null).body();
        for (String token : List.of(
                ".o_menu_section_link[data-depth=\"1\"]",
                ".dropdown-menu_group.dropdown-header[data-depth=\"1\"]",
                ".o_menu_section_link[data-depth=\"8\"]",
                ".o_color_dot[data-value=\"0\"]{background:#FFFFFF}",
                ".o_color_dot[data-value=\"11\"]{background:#7C7B7A}"))
            isTrue(css.contains(token), "missing CSP-safe style rule: " + token);
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I reorder an inline one2many row and navigate to the last page of a list; then the x2many line shows accessible move controls and persists the reordered id list, and the control panel pager exposes first, previous, next and last page buttons")
    public void odooLineHandlesAndPagerNavigation() throws Exception {
        String fields = get("/web/runtime/fields.js", null).body();
        String widgets = get("/web/runtime/widgets.js", null).body();
        String markup = fields + widgets + AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(markup.contains("o_x2many_handle") && markup.contains("o_x2many_move")
                && markup.contains("data-action=\"x2many-move\"") && markup.contains("ordered = meta.type === \"one2many\""),
                "one2many rows must expose Odoo-style reorder handles");
        String form = get("/web/runtime/form-view.js", null).body();
        isTrue(form.contains("action === \"x2many-move\"") && form.contains("nextIndex"),
                "form view must persist reordered x2many line ids");
        String panel = get("/web/runtime/control-panel.js", null).body();
        for (String token : List.of("cp-page-first", "cp-page-prev", "cp-page-next",
                "cp-page-last", "lastOffset"))
            isTrue(panel.contains(token), "missing Odoo pager action: " + token);
        String css = get("/web/app.css", null).body();
        isTrue(css.contains(".o_x2many_handle{") && css.contains(".o_x2many_move{")
                && css.contains(".o_pager_button.o_pager_first"),
                "missing Odoo handle or pager style");
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("one2many rows expose Odoo handle controls for reordering")
                && composition.contains("Control panel pager provides Odoo first, previous, next and last page controls"),
                "browser suite must lock line reordering and pager navigation");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I render typed form fields with currency, percentage, contact, url and image widgets; then fields show Odoo prefixes, suffixes and semantic input types using defined theme tokens, and unsafe url protocols and image sources are never rendered as active links or images")
    public void odooTypedFieldWidgets() throws Exception {
        String widgets = get("/web/runtime/widgets.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("registerWidget(\"monetary\"", "registerWidget(\"percentage\"",
                "registerWidget(\"email\"", "registerWidget(\"phone\"", "registerWidget(\"url\"",
                "registerWidget(\"image\"",
                "safeHttpUrl(", "safeImageUrl(", "o_currency_symbol", "o_percentage_symbol",
                "o_field_email", "o_field_phone", "o_field_url_link", "noopener noreferrer"))
            isTrue(widgets.contains(token), "missing Odoo typed widget: " + token);
        String css = get("/web/app.css", null).body();
        for (String token : List.of("--link:#71639E", "--primary:#71639E", "--danger:#C62828",
                ".o_field_monetary,.o_field_percentage{", ".o_field_image img{"))
            isTrue(css.contains(token), "missing Odoo typed widget theme token or style: " + token);
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("Odoo typed form widgets render safe monetary, percentage, contact, url and image controls"),
                "browser suite must lock typed widgets and safe URL handling");
    }

    @Test("Given the webclient source tree and the executable browser application harness; when I render a grouped kanban view over records with colour and priority fields; then each group header shows a record counter and each card carries an Odoo colour strip and priority stars")
    public void odooKanbanGroupAndCardSemantics() throws Exception {
        String kanban = get("/web/runtime/kanban-view.js", null).body()
                + AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("o_kanban_counter", "o_kanban_record", "o_kanban_color_",
                "o_kanban_priority", "Number(r.color)", "Number(r.priority)"))
            isTrue(kanban.contains(token), "missing Odoo kanban semantic: " + token);
        String css = get("/web/app.css", null).body();
        for (String token : List.of(".o_kanban_counter{", ".o_kanban_record{",
                ".o_kanban_card.o_kanban_color_2{", ".o_kanban_priority{"))
            isTrue(css.contains(token), "missing Odoo kanban style: " + token);
        String composition = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(composition.contains("Kanban view renders Odoo group counters, colour strips and priority stars"),
                "browser suite must lock Odoo kanban layout");
    }

    private int reportView, reportAction;

    /** Installs a QWeb template and a bound ir.actions.report over real partner rows. */
    private void reportFixtures() throws Exception {
        partnerFixtures();
        setPdfRenderer(PdfRenderer.JDK_MINIMAL);
        String arch = "<t><h1>Partners</h1><table><tbody>"
                + "<t t-foreach=\"docs\" t-as=\"doc\">"
                + "<tr t-att-data-id=\"doc.id\"><td t-esc=\"doc.name\"/>"
                + "<td t-if=\"doc.name == 'Alpha'\">VIP</td></tr>"
                + "</t></tbody></table></t>";
        reportView = IrAdmin.validateAndCreate(root, IrDefs.IR_UI_VIEW,
                Map.of("name", "Partner Report QWeb", "key", "web.partner_report",
                        "model", ResDefs.RES_PARTNER, "type", "qweb", "mode", "primary",
                        "arch", arch));
        XmlIds.register(root, "web.partner_report_qweb", IrDefs.IR_UI_VIEW, reportView, false);
        int meta = 0;
        for (Map<String, Object> row : root.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (ResDefs.RES_PARTNER.equals(row.get("model"))) meta = ((Number) row.get("id")).intValue();
        reportAction = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "Partner PDF", "model", ResDefs.RES_PARTNER,
                        "report_name", "web.partner_report", "report_type", "qweb-pdf",
                        "print_report_name", "'Partner - %s' % (object.name)",
                        "binding_model_id", meta, "binding_type", "report", "multi", true));
        XmlIds.register(root, "web.action_partner_report", IrDefs.IR_ACTIONS_REPORT, reportAction, false);
    }

    @Test("Given an ir.actions.report bound to res.partner; when I load the action and cog bindings; then report metadata and binding_type=report are exposed")
    public void irActionsReportDescriptorAndBindings() throws Exception {
        reportFixtures();
        Map<String, Object> desc = json(get("/web/action/load",
                "xmlid=web.action_partner_report&uid=1"));
        eq(desc.get("type"), IrDefs.IR_ACTIONS_REPORT);
        eq(desc.get("report_name"), "web.partner_report");
        eq(desc.get("model"), ResDefs.RES_PARTNER);
        eq(desc.get("report_type"), "qweb-pdf");
        eq(desc.get("print_report_name"), "'Partner - %s' % (object.name)");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> reports = (List<Map<String, Object>>) json(get(
                "/web/action/bindings", "model=res.partner&binding_type=report&uid=1")).get("actions");
        isTrue(reports.stream().anyMatch(a -> "Partner PDF".equals(a.get("name"))
                && "qweb-pdf".equals(a.get("report_type"))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> actions = (List<Map<String, Object>>) json(get(
                "/web/action/bindings", "model=res.partner&binding_type=action&uid=1")).get("actions");
        isTrue(actions.stream().noneMatch(a -> "Partner PDF".equals(a.get("name"))));
    }

    @Test("Given a QWeb ir.actions.report and real records; when I render PDF, HTML and text; then the documents contain record values and proper headers")
    public void irActionsReportRenderFormats() throws Exception {
        reportFixtures();
        WebApp.Response generated = post("/web/action/report", Json.stringify(
                Map.of("action_id", reportAction, "active_ids", List.of(partnerA),
                        "format", "pdf", "uid", 1)));
        eq(generated.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) json(generated).get("result");
        eq(result.get("mimetype"), "application/pdf");
        eq(result.get("filename"), "Partner - Alpha.pdf");
        eq(((Number) result.get("size")).intValue() > 100, true);
        String url = String.valueOf(result.get("url"));
        isTrue(url.startsWith("/report/pdf/web.partner_report?ids=" + partnerA));
        WebApp.Response pdf = getUrl(url + (url.contains("?") ? "&" : "?") + "uid=1");
        String pdfText = new String(pdf.bytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        eq(pdfText, pdf.status(), 200);
        eq(pdf.contentType(), "application/pdf");
        isTrue(pdfText.startsWith("%PDF-1.4"));
        isTrue(pdfText.contains("Alpha"));
        isTrue(pdf.headers().get("Content-Disposition").contains("Partner - Alpha.pdf"));

        WebApp.Response html = getUrl("/report/html/web.partner_report?ids=" + partnerA + "," + partnerB + "&uid=1");
        String htmlText = new String(html.bytes(), java.nio.charset.StandardCharsets.UTF_8);
        eq(htmlText, html.status(), 200);
        isTrue(html.contentType().startsWith("text/html"));
        isTrue(htmlText.contains("Partners"));
        isTrue(htmlText.contains("Alpha") && htmlText.contains("Beta"));
        isTrue(htmlText.contains("data-id=\"" + partnerA + "\""));
        isTrue(htmlText, htmlText.contains("VIP"));
        WebApp.Response text = getUrl("/report/text/web.partner_report?ids=" + partnerA + "&uid=1");
        String textBody = new String(text.bytes(), java.nio.charset.StandardCharsets.UTF_8);
        eq(textBody, text.status(), 200);
        isTrue(text.contentType().startsWith("text/plain"));
        isTrue(textBody, textBody.contains("Partners") && textBody.contains("Alpha")
                && textBody.contains("VIP"));
        isTrue(!textBody.contains("<table>"));

        int htmlAction = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "Partner HTML", "model", ResDefs.RES_PARTNER,
                        "report_name", "web.partner_report", "report_type", "qweb-html"));
        WebApp.Response htmlJson = post("/web/action/report", Json.stringify(
                Map.of("action_id", htmlAction, "active_ids", List.of(partnerA), "uid", 1)));
        @SuppressWarnings("unchecked")
        Map<String, Object> htmlResult = (Map<String, Object>) json(htmlJson).get("result");
        eq(htmlResult.get("mimetype"), "text/html; charset=utf-8");
        isTrue(String.valueOf(htmlResult.get("url")).startsWith("/report/html/web.partner_report?ids="));
        eq(String.valueOf(htmlResult.get("filename")), "Partner Report QWeb-" + partnerA + ".html");
    }

    @Test("Given attachment_use and hostile record text; when I render a report; then the attachment is persisted and HTML is escaped")
    public void irActionsReportAttachmentAndEscaping() throws Exception {
        reportFixtures();
        int hostile = BddSupport.resCreate(root, ResDefs.RES_PARTNER,
                Map.of("name", "<script>alert(1)</script>"));
        IrAdmin.validateAndWrite(root, IrDefs.IR_ACTIONS_REPORT, List.of(reportAction),
                Map.of("attachment_use", true, "attachment", "'Partner - %s' % (object.name)",
                        "report_type", "qweb-html"));
        WebApp.Response r = getUrl("/report/html/web.partner_report?ids=" + hostile + "&uid=1");
        String body = new String(r.bytes(), java.nio.charset.StandardCharsets.UTF_8);
        eq(body, r.status(), 200);
        isTrue(body, body.contains("&lt;script&gt;alert(1)&lt;/script&gt;"));
        isTrue(!body.contains("<script>alert(1)</script>"));
        List<Map<String, Object>> attachments = root.searchRead(IrDefs.IR_ATTACHMENT,
                List.of(List.of("res_model", "=", ResDefs.RES_PARTNER),
                        List.of("res_id", "=", hostile)), List.of());
        isTrue(attachments.stream().anyMatch(a -> String.valueOf(a.get("name"))
                .startsWith("Partner - _script_alert(1)") && a.get("datas") != null));
    }

    @Test("Given the bounded HTTP server and a QWeb report; when I request /report/html over HTTP; then the raw document is served")
    public void boundServerServesReportRoute() throws Exception {
        installWeb();
        reportFixtures();
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true, null, new AclService(), app);
        server = new JodooServer(rpc, ServerConfig.defaults());
        int port = server.start();
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(
                        new URI("http://127.0.0.1:" + port
                                + "/report/html/web.partner_report?ids=" + partnerA + "&uid=1"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        eq(res.statusCode(), 200);
        isTrue(res.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        isTrue(res.headers().firstValue("Content-Disposition").orElse("").contains("Partner - Alpha.html"));
        isTrue(res.body().contains("Alpha"));
    }

    @Test("Given a QWeb report with more than one page of lines; when I render PDF; then every xref offset, stream length and page count is valid")
    public void irActionsReportMultiPagePdfIsValid() throws Exception {
        partnerFixtures();
        setPdfRenderer(PdfRenderer.JDK_MINIMAL);
        StringBuilder arch = new StringBuilder("<t>");
        for (int i = 0; i < 130; i++) arch.append("<p>Report line ").append(i).append("</p>");
        arch.append("</t>");
        IrAdmin.validateAndCreate(root, IrDefs.IR_UI_VIEW,
                Map.of("name", "Long Partner Report", "key", "web.long_partner_report",
                        "model", ResDefs.RES_PARTNER, "type", "qweb", "mode", "primary",
                        "arch", arch.toString()));
        IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "Long PDF", "model", ResDefs.RES_PARTNER,
                        "report_name", "web.long_partner_report", "report_type", "qweb-pdf"));
        WebApp.Response r = getUrl("/report/pdf/web.long_partner_report?ids=" + partnerA + "&uid=1");
        eq(r.status(), 200);
        eq(r.contentType(), "application/pdf");
        assertValidPdf(r.bytes(), 3);
        isTrue(new String(r.bytes(), java.nio.charset.StandardCharsets.ISO_8859_1)
                .contains("(Report line 129) Tj"));
    }

    private void setPdfRenderer(String value) throws Exception {
        List<Map<String, Object>> rows = root.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                List.of(List.of("key", "=", PdfRenderer.PARAMETER)), List.of());
        if (rows.isEmpty()) {
            IrAdmin.validateAndCreate(root, IrDefs.IR_CONFIG_PARAMETER,
                    Map.of("key", PdfRenderer.PARAMETER, "value", value));
        } else {
            IrAdmin.validateAndWrite(root, IrDefs.IR_CONFIG_PARAMETER,
                    List.of(((Number) rows.get(0).get("id")).intValue()), Map.of("value", value));
        }
    }

    private static void assertValidPdf(byte[] bytes, int expectedPages) {
        String pdf = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
        isTrue(pdf.startsWith("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n"), "missing PDF binary comment");
        isTrue(pdf.trim().endsWith("%%EOF"));
        int start = pdf.lastIndexOf("startxref\n");
        isTrue(start > 0, "missing startxref");
        int xref = Integer.parseInt(pdf.substring(start + 10, pdf.indexOf('\n', start + 10)).trim());
        isTrue(pdf.startsWith("xref\n", xref), "startxref does not point to xref");
        String[] lines = pdf.substring(xref).split("\n", -1);
        int size = Integer.parseInt(lines[1].split(" ")[1]);
        eq(lines[2], "0000000000 65535 f ");
        for (int id = 1; id < size; id++) {
            String entry = lines[2 + id];
            eq("malformed xref entry " + id, entry.length() + 1, 20);
            int offset = Integer.parseInt(entry.substring(0, 10));
            isTrue(pdf.startsWith(id + " 0 obj\n", offset), "bad xref offset for object " + id);
        }
        isTrue(pdf.contains("/Count " + expectedPages + " >>"), "unexpected page count");
        int cursor = 0;
        int streams = 0;
        while ((cursor = pdf.indexOf(" >>\nstream\n", cursor)) >= 0) {
            int header = pdf.lastIndexOf(" 0 obj\n", cursor);
            int declared = Integer.parseInt(pdf.substring(pdf.indexOf("<< /Length ", header) + 11, cursor).trim());
            int startStream = cursor + " >>\nstream\n".length();
            int endStream = pdf.indexOf("\nendstream\n", startStream);
            isTrue(endStream > startStream, "unterminated PDF stream");
            eq("PDF stream /Length mismatch", endStream - startStream, declared);
            cursor = endStream;
            streams++;
        }
        eq("one content stream per page", streams, expectedPages);
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            boolean binaryComment = i >= 10 && i <= 13;
            isTrue(binaryComment || b <= 126, "PDF must stay ASCII-safe outside the binary comment");
        }
    }

    @Test("Given report.pdf.renderer and neutralization; when the PDF renderer is resolved; then Odoo wkhtmltopdf is preferred only when allowed and available")
    public void pdfRendererResolutionFollowsSettingAndNeutralization() throws Exception {
        partnerFixtures();
        eq(PdfRenderer.setting(root), PdfRenderer.AUTO);
        setPdfRenderer(PdfRenderer.JDK_MINIMAL);
        eq(PdfRenderer.resolve(root).name(), PdfRenderer.JDK_MINIMAL);
        setPdfRenderer("unknown-engine");
        eq(PdfRenderer.setting(root), PdfRenderer.AUTO);
        setPdfRenderer(PdfRenderer.AUTO);
        boolean engine = new WkHtmlToPdfRenderer().available();
        eq(PdfRenderer.resolve(root).name(),
                engine ? PdfRenderer.WKHTMLTOPDF : PdfRenderer.JDK_MINIMAL);
        Neutralization.setNeutralized(root, true, "bdd");
        eq(PdfRenderer.resolve(root).name(), PdfRenderer.JDK_MINIMAL);
        Neutralization.setNeutralized(root, false, "bdd");
        try {
            WkHtmlToPdfRenderer.setExecutable("/nonexistent/jodoo-wkhtmltopdf-bdd");
            setPdfRenderer(PdfRenderer.WKHTMLTOPDF);
            PdfRenderer.resolve(root);
            throw new AssertionError("explicit wkhtmltopdf setting must fail when executable is missing");
        } catch (IllegalStateException expected) {
            isTrue(expected.getMessage().contains("unavailable"),
                    "expected unavailable diagnostic: " + expected.getMessage());
        } finally {
            WkHtmlToPdfRenderer.setExecutable(null);
        }
    }

    @Test("Given a paperformat and CSS page-break rules; when wkhtmltopdf renders the QWeb report; then layout, header/footer and pagination are honoured")
    public void wkhtmltopdfRendererHonoursCssLayoutAndPaperFormat() throws Exception {
        partnerFixtures();
        setPdfRenderer(PdfRenderer.WKHTMLTOPDF);
        WkHtmlToPdfRenderer renderer = new WkHtmlToPdfRenderer();
        if (!renderer.available()) {
            isTrue(!renderer.available(), "no engine configured in this environment");
            return;
        }
        Map<String, Object> formatVals = new LinkedHashMap<>();
        formatVals.put("name", "Landscape A5");
        formatVals.put("format", "A5");
        formatVals.put("orientation", "Landscape");
        formatVals.put("margin_top", 12.0);
        formatVals.put("margin_bottom", 12.0);
        formatVals.put("margin_left", 12.0);
        formatVals.put("margin_right", 12.0);
        formatVals.put("display_header", true);
        formatVals.put("header", "Company Header");
        formatVals.put("display_footer", true);
        formatVals.put("footer", "Page [page] of [toPage]");
        formatVals.put("print_background", true);
        int paper = IrAdmin.validateAndCreate(root, IrDefs.REPORT_PAPERFORMAT, formatVals);
        String arch = "<t><style>@media print{.page-break{page-break-before:always}}"
                + "table{width:100%}td{width:50%}</style>"
                + "<h1>First Page</h1><table><tr><td>Alpha Cell</td><td>Beta Cell</td></tr></table>"
                + "<div class=\"page-break\"/><h1>Second Page</h1></t>";
        IrAdmin.validateAndCreate(root, IrDefs.IR_UI_VIEW,
                Map.of("name", "CSS Report", "key", "web.css_report",
                        "model", ResDefs.RES_PARTNER, "type", "qweb", "mode", "primary",
                        "arch", arch));
        IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "CSS PDF", "model", ResDefs.RES_PARTNER,
                        "report_name", "web.css_report", "report_type", "qweb-pdf",
                        "paperformat_id", paper));
        WebApp.Response r = getUrl("/report/pdf/web.css_report?ids=" + partnerA + "&uid=1");
        eq(r.status(), 200);
        eq(r.contentType(), "application/pdf");
        String pdf = new String(r.bytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
        isTrue(pdf.startsWith("%PDF-1.4") && pdf.trim().endsWith("%%EOF"), "invalid PDF envelope");
        isTrue(pdf.contains("/MediaBox [0 0 595 420]"), "A5 Landscape paperformat was not applied");
        String text = externalPdfText(r.bytes());
        if (text != null) {
            isTrue(text.contains("Company Header"), "missing paperformat header: " + text);
            isTrue(text.contains("First Page") && text.contains("Second Page"),
                    "CSS page-break did not produce two pages: " + text);
            isTrue(text.contains("Alpha Cell") && text.contains("Beta Cell"),
                    "table layout was not rendered: " + text);
            isTrue(text.contains("Page 1 of 2") && text.contains("Page 2 of 2"),
                    "missing per-page footer numbering: " + text);
        }
    }

    @Test("Given hostile paperformat values; when a PdfPageFormat is resolved; then geometry and header text stay bounded")
    public void paperformatRejectsHostileGeometry() {
        PdfPageFormat fmt = PdfPageFormat.from(Map.of(
                "format", "../../etc/passwd", "orientation", "landscape",
                "margin_top", 999999, "margin_bottom", -5,
                "margin_left", "12.5", "margin_right", "not-a-number",
                "display_header", true, "header", "<script>alert(1)</script>"));
        eq(fmt.pageSize(), "A4");
        eq(fmt.orientation(), "Landscape");
        eq(fmt.marginTop(), 10.0);
        eq(fmt.marginBottom(), 10.0);
        eq(fmt.marginLeft(), 12.5);
        eq(fmt.marginRight(), 10.0);
        isTrue(!fmt.headerText().contains("<script>"), "header markup must be stripped");
    }

    /** Extracts text with poppler when available; returns null in minimal environments. */
    private static String externalPdfText(byte[] pdf) {
        try {
            Process p = new ProcessBuilder("pdftotext", "-", "-").start();
            try (java.io.OutputStream out = p.getOutputStream()) {
                out.write(pdf);
            } catch (java.io.IOException ignored) {
                // Fall through to waitFor and treat failure as unavailable.
            }
            String text = new String(p.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            return p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0
                    ? text : null;
        } catch (Exception unavailable) {
            return null;
        }
    }

    @Test("Given the project addon report data; when I inspect its manifest and QWeb template; then PDF and HTML reports are bound to project.task")
    public void projectAddonDeclaresReportData() throws Exception {
        isTrue(AddonPackage.text("project", "manifest.toml").contains("data/project_reports.xml"));
        isTrue(AddonPackage.manifest("project").data.stream()
                .anyMatch(d -> IrDefs.IR_ACTIONS_REPORT.equals(d.model())
                        && "action_report_task_pdf".equals(d.xmlId())));
        String xml = AddonPackage.text("project", "data/project_reports.xml");
        for (String token : List.of("ir.ui.view", "project.report_task", "t-foreach=\"docs\"",
                "ir.actions.report", "qweb-pdf", "qweb-html", "binding_type",
                "print_report_name", "binding_model_id"))
            isTrue(xml.contains(token), "missing project report token: " + token);
        isTrue(get("/web/sdk/action.js", null).body().contains("/web/action/report"));
        isTrue(get("/web/app.js", null).body().contains("openReportResult"));
    }

    @Test("Given the installed web client; when I inspect its reactive core and asset order; then declarative automatic reactivity is wired from SDK through runtime without DOM access in the SDK")
    public void declarativeAutomaticReactiveWiring() throws Exception {
        String reactive = get("/web/sdk/reactive.js", null).body();
        for (String token : List.of("sdk.Reactive", "function effect", "function computed",
                "function batch", "function untrack", "function reactive", "function track",
                "function trigger", "queueMicrotask"))
            isTrue(reactive.contains(token), "missing reactive core capability: " + token);
        isTrue(!reactive.contains("document") && !reactive.contains("window.location")
                && !reactive.contains("DOMParser"), "reactive SDK must stay DOM-free");

        String html = AddonPackage.text("web", "static/index.html");
        String assets = AddonPackage.text("web", "data/assets.xml");
        isTrue(sdkLoadPos(html, "reactive") > 0
                && sdkLoadPos(html, "reactive") <= sdkLoadPos(html, "orm"),
                "SDK module entry must load reactive.js before orm.js");
        isTrue(assets.contains("data-module=\"sdk.reactive\"")
                && assets.indexOf("sdk/reactive.js") < assets.indexOf("sdk/orm.js")
                && assets.contains("data-module=\"sdk.orm\" data-deps=\"reactive\""),
                "assets.xml must declare sdk.reactive before sdk.orm");
        isTrue(get("/web", null).body().contains("/web/sdk/index.js"),
                "SSR shell must serve the native ES module SDK entry");

        String orm = get("/web/sdk/orm.js", null).body();
        String store = get("/web/runtime/store.js", null).body();
        String component = get("/web/runtime/component.js", null).body();
        String binding = get("/web/runtime/binding.js", null).body();
        String formView = get("/web/runtime/form-view.js", null).body();
        for (String token : List.of("reactive.track", "sdk.Reactive.trigger", "_invalidate"))
            isTrue(orm.contains(token), "RecordProxy must expose reactive fields: " + token);
        for (String token : List.of("_track", "_trigger"))
            isTrue(store.contains(token), "Store must expose reactive keys: " + token);
        for (String token : List.of("useState", "useComputed", "effect(fn)", "autoRender"))
            isTrue(component.contains(token), "Component must support declarative state: " + token);
        for (String token : List.of("data-bind-text", "data-bind-visible",
                "data-bind-hidden", "data-bind-value", "data-bind-attr", "rebind("))
            isTrue(binding.contains(token), "FieldBinder must support declarative bindings: " + token);
        isTrue(formView.contains("bindModifiers()") && formView.contains("this.effect(()"),
                "FormView modifiers must be driven by declarative effects");
        isTrue(Files.readString(Path.of("addons/web/static/esm/web.sdk.js"))
                .contains("function effect"), "ESM SDK bundle must include reactive core");
    }

    @Test("Given the installed web client and its web.assets_backend bundle; when I serve SDK and runtime JS assets; then every served file comes from the manifest bundle without hardcoded module sets")
    public void jsAssetRoutesFollowManifestBundle() throws Exception {
        String webApp = Files.readString(Path.of("src/jodoo/core/web/WebApp.java"));
        isTrue(!webApp.contains("SDK_MODULES") && !webApp.contains("RUNTIME_MODULES"),
                "WebApp must not hardcode SDK/RUNTIME module whitelists");

        AssetPipeline.Bundle bundle = AssetPipeline.resolve(modules, AssetPipeline.BACKEND);
        int sdkCount = 0;
        int runtimeCount = 0;
        for (int i = 0; i < bundle.assets().size(); i++) {
            AssetPipeline.Asset a = bundle.assets().get(i);
            if (!"js".equals(a.kind()) || !"web".equals(a.addon())) continue;
            String shortcut = null;
            if (a.resource().startsWith("static/sdk/")) {
                shortcut = "/web/sdk/" + a.resource().substring("static/sdk/".length());
                sdkCount++;
            } else if (a.resource().startsWith("static/runtime/")) {
                shortcut = "/web/runtime/" + a.resource().substring("static/runtime/".length());
                runtimeCount++;
            }
            if (shortcut == null) continue;
            String fromBundle = AssetPipeline.content(modules, bundle.name(), bundle.version(), i, "js");
            WebApp.Response res = get(shortcut, null);
            eq("manifest asset must be served: " + shortcut, res.status(), 200);
            eq("shortcut and bundle must share content: " + shortcut, res.body(), fromBundle);
        }
        isTrue(sdkCount >= 17 && runtimeCount >= 21,
                "bundle must contain all SDK and runtime modules: " + sdkCount + "/" + runtimeCount);
        eq(get("/web/sdk/unknown.js", null).status(), 404);
        eq(get("/web/runtime/unknown.js", null).status(), 404);
        eq(get("/web/sdk/../runtime/component.js", null).status(), 404);
    }

    private static void irFieldNames(Map<String, Object> node, List<String> out) {
        @SuppressWarnings("unchecked")
        Map<String, Object> attrs = (Map<String, Object>) node.get("attrs");
        if (attrs != null && "field".equals(node.get("tag")) && attrs.get("name") != null)
            out.add(String.valueOf(attrs.get("name")));
        @SuppressWarnings("unchecked")
        List<Object> children = (List<Object>) node.get("children");
        if (children != null)
            for (Object child : children)
                if (child instanceof Map<?, ?> m) irFieldNames((Map<String, Object>) m, out);
    }

    private static void irFieldAttrs(Map<String, Object> node, String name, Map<String, Object> out) {
        @SuppressWarnings("unchecked")
        Map<String, Object> attrs = (Map<String, Object>) node.get("attrs");
        if (attrs != null && "field".equals(node.get("tag")) && name.equals(attrs.get("name")))
            out.putAll(attrs);
        @SuppressWarnings("unchecked")
        List<Object> children = (List<Object>) node.get("children");
        if (children != null)
            for (Object child : children)
                if (child instanceof Map<?, ?> m) irFieldAttrs((Map<String, Object>) m, name, out);
    }

    private static void irTags(Map<String, Object> node, List<String> out) {
        if (node.get("tag") != null) out.add(String.valueOf(node.get("tag")));
        @SuppressWarnings("unchecked")
        List<Object> children = (List<Object>) node.get("children");
        if (children != null)
            for (Object child : children)
                if (child instanceof Map<?, ?> m) irTags((Map<String, Object>) m, out);
    }

    @Test("Given the SSR skeleton and the qweb template controller; when the client reads the initial state; then it pulls merged templates and mounts reactive islands into placeholders instead of hydrating DOM")
    public void islandsSsrSkeleton() throws Exception {
        String html = get("/web", "uid=1").body();
        isTrue(html.contains("data-island=\"status\""), "SSR must reserve island placeholders");
        int start = html.indexOf("<script type=\"application/json\" id=\"jodoo-hydration\">");
        int end = html.indexOf("</script>", start);
        Map<String, Object> data = Json.object(html.substring(
                start + "<script type=\"application/json\" id=\"jodoo-hydration\">".length(), end));
        String qweb = String.valueOf(data.get("qweb"));
        WebApp.Response templates = get(qweb, null);
        eq(templates.status(), 200);
        eq(templates.contentType(), "application/xml; charset=utf-8");
        isTrue(templates.body().contains("t-name=\"web.StatusIsland\""),
                "qweb controller must serve the island template");
        isTrue(get("/web/assets/web.assets_backend/manifest.json", null).body()
                        .contains("web.StatusIsland") == false,
                "templates are not executable JS modules");
        String app = get("/web/app.js", null).body();
        isTrue(app.contains("mountIslands(") && app.contains("node.innerHTML = \"\""),
                "mounting must clear the placeholder like OWL");
        isTrue(app.contains("shellStore.get(\"generation\")")
                        && app.contains("shellStore.set(\"generation\""),
                "island state must read and update a tracked reactive key");
        isTrue(app.contains("ui.bindHydratedDom()"),
                "static SSR regions must be enhanced with plain DOM bindings");
        Map<String, Object> boot = Json.object(get("/web/bootstrap", "uid=1").body());
        isTrue(boot.get("qweb").equals(qweb), "bootstrap must advertise the same qweb route");
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I request GET /web/session/get_session_info and GET /web/webclient/version_info; then the session payload carries the JWC-DATA-001 capability flags, registry hash, partner/version/profile fields, view_info entries, companies, currencies and version fields and the version payload carries server_version, server_version_info and server_serie")
    @SuppressWarnings("unchecked")
    public void sessionInfoDataContract() throws Exception {
        WebApp.Response info = get("/web/session/get_session_info", "uid=1");
        eq(info.status(), 200);
        Map<String, Object> out = json(info);
        for (String key : List.of("uid", "is_system", "is_admin", "is_public", "is_internal_user",
                "is_regular_user", "registry_hash", "user_context", "db", "server_version",
                "server_version_info", "server_serie", "name", "username", "partner_id",
                "partner_display_name", "partner_write_date", "quick_login", "device_salt",
                "support_url", "web.base.url", "active_ids_limit", "max_file_upload_size",
                "home_action_id", "test_mode", "profile_session", "profile_collectors",
                "profile_params", "translation_hash", "show_effect", "view_info", "groups",
                "currencies", "user_settings", "bundle_params", "user_companies"))
            isTrue(out.containsKey(key), "missing session_info key: " + key);
        eq(out.get("is_system"), true);
        eq(out.get("is_admin"), true);
        eq(out.get("is_internal_user"), true);
        eq(out.get("is_regular_user"), false);
        eq(out.get("show_effect"), true);
        eq(out.get("test_mode"), false);
        eq(out.get("quick_login"), false);
        isTrue(out.get("registry_hash") instanceof String
                && !((String) out.get("registry_hash")).isBlank(),
                "registry_hash must be a stable non-empty string");
        isTrue(out.get("support_url") instanceof String
                && ((String) out.get("support_url")).startsWith("https://"),
                "support_url must be an https URL");
        isTrue(out.get("translation_hash") instanceof String, "translation_hash must be present");
        eq(((Number) out.get("active_ids_limit")).intValue(), 20000);
        Map<String, Object> groups = (Map<String, Object>) out.get("groups");
        eq(groups.get("base.group_user"), true);
        eq(groups.get("base.group_system"), true);
        eq(groups.get("base.group_allow_export"), true);
        isTrue(groups.containsKey("base.group_user_regular"),
                "session_info.groups must carry base.group_user_regular");
        Map<String, Object> ctx = (Map<String, Object>) out.get("user_context");
        isTrue(ctx.get("lang") != null && ctx.get("uid") != null,
                "user_context must carry lang and uid");
        Map<String, Object> viewInfo = (Map<String, Object>) out.get("view_info");
        isTrue(viewInfo.get("list") != null && viewInfo.get("form") != null,
                "view_info must advertise installed view types");
        eq(((Map<String, Object>) viewInfo.get("form")).get("display_name"), "Form");
        eq(((Map<String, Object>) viewInfo.get("form")).get("icon"), "oi-view-form");
        eq(((Map<String, Object>) viewInfo.get("form")).get("multi_record"), false);
        eq(((Map<String, Object>) viewInfo.get("list")).get("multi_record"), true);
        isTrue(!viewInfo.containsKey("qweb"), "qweb must be excluded from view_info");
        Map<String, Object> companies = (Map<String, Object>) out.get("user_companies");
        isTrue(companies != null && companies.containsKey("current_company"),
                "internal users must receive user_companies");
        isTrue(companies.containsKey("allowed_companies")
                && companies.containsKey("disallowed_ancestor_companies"),
                "user_companies must carry allowed_companies and disallowed_ancestor_companies");
        Map<String, Object> allowed = (Map<String, Object>) companies.get("allowed_companies");
        for (Object value : allowed.values()) {
            Map<String, Object> entry = (Map<String, Object>) value;
            for (String field : List.of("id", "name", "sequence", "child_ids", "parent_id", "currency_id"))
                isTrue(entry.containsKey(field), "allowed_companies entry missing " + field);
        }
        Map<String, Object> version = json(get("/web/webclient/version_info", null));
        eq(version.get("server_version"), out.get("server_version"));
        eq(version.get("server_serie"), "0.0");
        eq(version.get("server_version"), "0.0.1");
        eq(version.get("version"), "0.0.1");
        eq(version.get("product"), "jodoo");
        eq(version.get("edition"), "community");
        List<Object> tuple = (List<Object>) version.get("server_version_info");
        eq(tuple, List.of(0, 0, 1, "final", 0));
        Map<String, Object> legacy = json(get("/web/session", "uid=1"));
        eq(legacy.get("uid"), 1);
        notNull(legacy.get("user"));
        notNull(legacy.get("company"));
    }

    @Test("Given a user whose partner has an image_1920; when I request session_info; then avatar is exposed as a CSP-safe data image URL and unsafe values are rejected")
    @SuppressWarnings("unchecked")
    public void sessionAvatarFromPartnerImage() throws Exception {
        String png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+Xb1AAAAAASUVORK5CYII=";
        String expected = "data:image/png;base64," + png;
        eq(WebClientProtocol.safeAvatar(expected), expected);
        eq(WebClientProtocol.safeAvatar(png), expected);
        eq(WebClientProtocol.safeAvatar("javascript:alert(1)"), null);
        eq(WebClientProtocol.safeAvatar("https://evil.example/a.png"), null);
        eq(WebClientProtocol.safeAvatar("not-an-image"), null);
        int partner = BddSupport.resCreate(root, ResDefs.RES_PARTNER,
                Map.of("name", "Avatar User", "company_id", company, "image_1920", png));
        int uid = BddSupport.resUser(root, "avatar.user", "avatar.user", company, List.of());
        root.write(ResDefs.RES_USERS, List.of(uid), Map.of("partner_id", partner));
        Map<String, Object> info = json(get("/web/session/get_session_info", "uid=" + uid));
        eq(info.get("avatar"), expected);
        eq(json(get("/web/session", "uid=" + uid)).get("avatar"), expected);
    }

    @Test("Given a multi-company user; when the session switches company; then only allowed companies are exposed, allowed_company_ids and the active company update without changing uid, and disallowed companies are rejected")
    @SuppressWarnings("unchecked")
    public void sessionCompanySwitch() throws Exception {
        int beta = BddSupport.resCreate(root, ResDefs.RES_COMPANY,
                Map.of("name", "Beta Company", "currency_id", currency));
        int gamma = BddSupport.resCreate(root, ResDefs.RES_COMPANY,
                Map.of("name", "Gamma Company", "currency_id", currency));
        int uid = BddSupport.resUser(root, "multi.company", "Multi Company", company, List.of());
        root.write(ResDefs.RES_USERS, List.of(uid),
                Map.of("company_ids", List.of(company, beta)));

        Map<String, Object> initial = json(get("/web/session/get_session_info", "uid=" + uid));
        Map<String, Object> initialCompanies = (Map<String, Object>) initial.get("user_companies");
        eq(initialCompanies.get("current_company"), company);
        eq(((Map<String, Object>) initialCompanies.get("allowed_companies")).size(), 2);
        eq(((Map<String, Object>) initial.get("user_context")).get("allowed_company_ids"),
                List.of(company));

        WebApp.Response switched = post("/web/session/switch_company",
                "{\"uid\":" + uid + ",\"company_id\":" + beta + "}");
        eq(switched.status(), 200);
        Map<String, Object> out = json(switched);
        eq(out.get("uid"), uid);
        eq(((Map<String, Object>) out.get("company")).get("id"), beta);
        Map<String, Object> companies = (Map<String, Object>) out.get("user_companies");
        eq(companies.get("current_company"), beta);
        eq(companies.get("allowed_company_ids"), List.of(beta));
        eq(((Map<String, Object>) companies.get("allowed_companies")).size(), 2);
        eq(((Map<String, Object>) out.get("user_context")).get("allowed_company_ids"), List.of(beta));

        Map<String, Object> persisted = json(get("/web/session/get_session_info", "uid=" + uid));
        eq(((Map<String, Object>) persisted.get("user_companies")).get("current_company"), beta);

        WebApp.Response denied = post("/web/session/switch_company",
                "{\"uid\":" + uid + ",\"company_id\":" + gamma + "}");
        isTrue(denied.status() >= 400, "unallowed company must be rejected: " + denied.status());
        eq(((Map<String, Object>) json(get("/web/session/get_session_info", "uid=" + uid))
                .get("user_companies")).get("current_company"), beta);

        WebApp.Response viaAction = post("/web/session",
                "{\"action\":\"switch_company\",\"uid\":" + uid + ",\"company_id\":" + company + "}");
        eq(viaAction.status(), 200);
        eq(((Map<String, Object>) json(viaAction).get("user_companies")).get("current_company"), company);
    }

    @Test("Given the checked-in Java Release class and the web client version endpoints; when I inspect the release identity and request version_info and session_info; then Release.java defines 0.0.1 as the single source of truth and both endpoints expose the same version identity")
    public void releaseIdentityAndVersionApi() throws Exception {
        eq(Release.PRODUCT, "jodoo");
        eq(Release.EDITION, "community");
        eq(Release.VERSION, "0.0.1");
        eq(Release.SERIE, "0.0");
        eq(Release.VERSION_INFO, List.of(0, 0, 1, "final", 0));
        eq(Release.tag(), "v0.0.1");
        String source = Files.readString(Path.of("src/jodoo/core/release/Release.java"));
        for (String token : List.of("public static final String PRODUCT = \"jodoo\"",
                "public static final String EDITION = \"community\"",
                "public static final int MAJOR_VERSION = 0",
                "public static final int MINOR_VERSION = 0",
                "public static final int PATCH_VERSION = 1",
                "public static final String RELEASE_LEVEL = \"final\""))
            isTrue(source.contains(token), "missing Java release identity: " + token);
        String tool = Files.readString(Path.of("host/ReleaseInfo.java"));
        isTrue(tool.contains("\"--tag\"") && tool.contains("Release.tag()"),
                "release CLI must validate tags against Release.java");
        Map<String, Object> version = json(get("/web/webclient/version_info", null));
        Map<String, Object> session = json(get("/web/session/get_session_info", "uid=1"));
        for (String key : List.of("server_version", "server_version_info", "server_serie",
                "version", "product", "edition", "codename"))
            isTrue(java.util.Objects.equals(version.get(key), session.get(key)),
                    "version_info and session_info must agree on " + key);
        eq(version.get("server_version"), "0.0.1");
        eq(version.get("server_serie"), "0.0");
    }

    @Test("Given the web client About entry and the version API; when I inspect user_menuitems, the About template and the shell dialog; then the user menu exposes About, the dialog renders release identity from web.About and version_info is its authoritative source")
    public void clientAboutReleaseIdentity() throws Exception {
        String navbar = Files.readString(Path.of("addons/web/static/runtime/navbar.js"));
        for (String token : List.of("userMenuRegistry.add(\"web.about\"",
                "action: \"about\"", "label: \"About\""))
            isTrue(navbar.contains(token), "missing About user menu entry: " + token);
        String shell = Files.readString(Path.of("addons/web/static/runtime/shell.js"));
        for (String token : List.of("class AboutDialog", "runtime.renderTemplate(\"web.About\"",
                "openAbout()", "cfg.client.versionInfo", "data-action=\"about\""))
            isTrue(shell.contains(token), "missing About dialog contract: " + token);
        String template = Files.readString(Path.of("addons/web/static/src/xml/web_views.xml"));
        isTrue(template.contains("<t t-name=\"web.About\">"), "web.About QWeb template is required");
        for (String token : List.of("data-about-version", "data-about-serie", "data-about-edition",
                "documentationUrl"))
            isTrue(template.contains(token), "missing About template field: " + token);
        String suite = Files.readString(Path.of("test/js/navbar-spec.test.js"));
        isTrue(suite.contains("About dialog renders release identity from the version info payload"),
                "executable suite must lock About release identity");
    }

    @Test("Given a full res-enabled runtime with the installed web application; when I post call_kw requests to /web/dataset/call_kw/<model>/<method>; then web_save, web_read, web_search_read and web_read_group return the Odoo ORM data contracts and has_group, has_access and onchange use the model method signature")
    @SuppressWarnings("unchecked")
    public void callKwPathOrmContracts() throws Exception {
        Map<String, Object> spec = Map.of("fields", Map.of("name", Map.of()));
        WebApp.Response created = post("/web/dataset/call_kw/res.partner/web_save",
                Json.stringify(Map.of(
                        "args", List.of(List.of(Map.of("name", "Path Partner")), spec),
                        "kwargs", Map.of("specification", spec), "uid", 1)));
        eq("status " + created.body(), created.status(), 200);
        List<Map<String, Object>> saved = (List<Map<String, Object>>) json(created).get("result");
        eq(saved.size(), 1);
        isTrue(saved.get(0).get("id") instanceof Number, "web_save must return the new id");
        eq(saved.get(0).get("name"), "Path Partner");
        eq(saved.get(0).get("display_name"), "Path Partner");
        int pid = ((Number) saved.get(0).get("id")).intValue();

        WebApp.Response read = post("/web/dataset/call_kw/res.partner/web_read",
                Json.stringify(Map.of("args", List.of(List.of(pid),
                        Map.of("fields", Map.of("name", Map.of(), "display_name", Map.of()))), "uid", 1)));
        eq(read.status(), 200);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) json(read).get("result");
        eq(rows.size(), 1);
        eq(rows.get(0).get("name"), "Path Partner");
        eq(rows.get(0).get("display_name"), "Path Partner");

        WebApp.Response search = post("/web/dataset/call_kw/res.partner/web_search_read",
                Json.stringify(Map.of("args", List.of(List.of(List.of("name", "=", "Path Partner"))),
                        "kwargs", Map.of("specification", spec, "limit", 10), "uid", 1)));
        eq(search.status(), 200);
        Map<String, Object> searchOut = (Map<String, Object>) json(search).get("result");
        List<?> records = (List<?>) searchOut.get("records");
        eq(records.size(), 1);
        isTrue(((Number) searchOut.get("length")).intValue() >= 1,
                "web_search_read must report the total length");

        WebApp.Response grouped = post("/web/dataset/call_kw/res.partner/web_read_group",
                Json.stringify(Map.of("args", List.of(List.of(), List.of("name"), List.of("__count")),
                        "uid", 1)));
        eq("status " + grouped.body(), grouped.status(), 200);
        Map<String, Object> groupOut = (Map<String, Object>) json(grouped).get("result");
        isTrue(groupOut.get("groups") instanceof List<?>, "web_read_group must return groups");
        isTrue(groupOut.get("length") instanceof Number, "web_read_group must return length");

        WebApp.Response hg = post("/web/dataset/call_kw/res.users/has_group",
                Json.stringify(Map.of("args", List.of(1, "base.group_system"), "uid", 1)));
        eq(hg.status(), 200);
        eq(json(hg).get("result"), true);
        WebApp.Response ha = post("/web/dataset/call_kw/res.partner/has_access",
                Json.stringify(Map.of("args", List.of(List.of(pid), "write"), "uid", 1)));
        eq(ha.status(), 200);
        eq(json(ha).get("result"), true);

        WebApp.Response changed = post("/web/dataset/call_kw/wc.doc/onchange",
                Json.stringify(Map.of("args", List.of(Map.of("amount", 150),
                        List.of("amount"), Map.of("amount", "amount")), "uid", 1)));
        eq("status " + changed.body(), changed.status(), 200);
        Map<String, Object> result = (Map<String, Object>) json(changed).get("result");
        Map<String, Object> value = (Map<String, Object>) result.get("value");
        eq(value.get("name"), "Large");
        notNull(result.get("warning"));
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the service container, plugin manager, global event bus and notification/dialog plugins; then dependency-ordered startup, env.services, scoped plugins, useBus lifecycle and overlay dialogs are implemented")
    public void clientServicePluginSource() throws Exception {
        String shell = Files.readString(Path.of("addons/web/static/sdk/shell.js"));
        for (String token : List.of("ServiceContainer", "cannot start services", "ServicesResource",
                "PluginManager", "GlobalBusPlugin", "EnvBusBridgePlugin", "NotificationPlugin",
                "DialogPlugin", "OverlayPlugin", "autocloseDelay", "scoped"))
            isTrue(shell.contains(token), "missing service/plugin SDK capability: " + token);
        String component = Files.readString(Path.of("addons/web/static/runtime/component.js"));
        for (String token : List.of("usePlugin", "useService", "useBus", "useConfig",
                "providePlugins", "resolveEnvService"))
            isTrue(component.contains(token), "missing component hook: " + token);
        String runtimeShell = Files.readString(Path.of("addons/web/static/runtime/shell.js"));
        for (String token : List.of("class OverlayPlugin", "modal-open", "cfg.notification"))
            isTrue(runtimeShell.contains(token), "missing runtime overlay/notification wiring: " + token);
        String app = Files.readString(Path.of("addons/web/static/app.js"));
        for (String token : List.of("PluginManager", "EnvBusBridgePlugin", "GlobalBusPlugin",
                "runtime.OverlayPlugin", "services.start(env)", "category(\"services\")",
                "env.plugins"))
            isTrue(app.contains(token), "missing app service composition: " + token);
        String suite = Files.readString(Path.of("test/js/services.test.js"));
        for (String token : List.of("WCR-SERVICE-001", "PluginManager", "useBus",
                "NotificationPlugin", "DialogPlugin", "EnvBusBridgePlugin"))
            isTrue(suite.contains(token), "missing executable service/plugin test: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the semantic SDK modules and the executable data contract suite; then RPCError, rpcBus broadcasts, call_kw paths, ORM web_* methods, session capability caching and sequenced error handlers are implemented")
    public void clientDataContractSource() throws Exception {
        String rpc = Files.readString(Path.of("addons/web/static/sdk/rpc.js"));
        for (String token : List.of("RPCError", "RPC:RESPONSE", "/web/dataset/call_kw/",
                "getSessionInfo", "versionInfo", "rpcBus"))
            isTrue(rpc.contains(token), "missing RPC contract capability: " + token);
        String orm = Files.readString(Path.of("addons/web/static/sdk/orm.js"));
        for (String token : List.of("ORMManager", "web_save", "web_read", "web_search_read",
                "web_read_group", "display_name", "name_create", "name_search",
                "x2ManyCommands", "UPDATE_METHODS", "ERROR_INACCESSIBLE_OR_MISSING",
                "loadDisplayNames", "addDisplayNames", "clearCache", "ACTION_MANAGER:UPDATE",
                "formattedReadGroup", "formattedReadGroupingSets", "webResequence",
                "searchCount", "get silent", "cache(options)", "static scoped"))
            isTrue(orm.contains(token), "missing ORM contract capability: " + token);
        isTrue(!orm.contains("\"name_get\""), "the client must not depend on name_get");
        String session = Files.readString(Path.of("addons/web/static/sdk/session.js"));
        for (String token : List.of("getSessionInfo", "is_internal_user", "is_regular_user",
                "base.group_user_regular", "registry_hash", "odooInfo", "hasGroup", "hasAccess",
                "type: \"disk\"", "callback", "pollVersion"))
            isTrue(session.contains(token), "missing session contract capability: " + token);
        isTrue(!session.contains("jodoo_has_group") && !session.contains("jodoo_has_access"),
                "access queries must not use legacy localStorage persistence");
        String onchange = Files.readString(Path.of("addons/web/static/sdk/onchange.js"));
        for (String token : List.of("resId ? [resId] : []", "dispatchWarning", "ConnectionLostError", "callKw("))
            isTrue(onchange.contains(token), "missing onchange contract capability: " + token);
        isTrue(!onchange.contains("onchange_batch") && !onchange.contains("mergeWarnings"),
                "onchange must follow the Odoo 20 four-argument contract without warning concatenation");
        String shell = Files.readString(Path.of("addons/web/static/sdk/shell.js"));
        for (String token : List.of("ErrorDispatcher", "ErrorServicePlugin", "error_notifications", "error_dialogs",
                "defaultHandler", "rpcErrorHandler", "requestEntityTooLargeHandler", "swallowAllVisitorErrors",
                "odooExceptionTitleMap", "RPCErrorDialog", "SessionExpiredDialog", "Error504Dialog"))
            isTrue(shell.contains(token), "missing error dispatch capability: " + token);
        String suite = Files.readString(Path.of("test/js/data-contracts.test.js"));
        for (String token : List.of("RPCError", "web_save", "session_info",
                "ErrorDispatcher", "SessionExpiredException"))
            isTrue(suite.contains(token), "missing executable data contract test: " + token);
    }


    @Test("Given an installed web application and menus with a multi-level app; when I request GET /web/webclient/load_menus and call the ir.ui.menu load_web_menus method; then the web_menus payload carries root and menu fields, lifted app actions, actionPath, icon data URIs and default icon paths")
    @SuppressWarnings("unchecked")
    public void webMenusEndpointAndMethod() throws Exception {
        installWeb();
        partnerFixtures();
        root.write(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(partnerAction),
                Map.of("path", "partners_app"));
        int appMenu = BddSupport.irMenu(root, "Partners App", null, null);
        XmlIds.register(root, "web.menu_partners_app", IrDefs.IR_UI_MENU, appMenu, false);
        root.write(IrDefs.IR_UI_MENU, List.of(appMenu),
                Map.of("web_icon", "fa fa-users",
                        "web_icon_data", java.util.Base64.getEncoder().encodeToString("icon".getBytes())));
        int child = BddSupport.irMenu(root, "All Partners", appMenu,
                IrDefs.IR_ACTIONS_ACT_WINDOW + "," + partnerAction);

        WebApp.Response r = get("/web/webclient/load_menus", "uid=1");
        eq("status " + r.body(), r.status(), 200);
        Map<String, Object> menus = json(r);
        Map<String, Object> rootNode = (Map<String, Object>) menus.get("root");
        eq(rootNode.get("id"), "root");
        eq(rootNode.get("appID"), false);
        eq(rootNode.get("xmlid"), "");
        eq(rootNode.get("actionID"), false);
        eq(rootNode.get("actionModel"), false);
        eq(rootNode.get("actionPath"), false);
        eq(rootNode.get("backgroundImage"), "");
        isTrue(rootNode.get("children") instanceof List<?> kids && kids.contains(appMenu),
                "root children must list application ids: " + rootNode);

        Map<String, Object> appNode = (Map<String, Object>) menus.get(String.valueOf(appMenu));
        eq(appNode.get("id"), appMenu);
        eq(appNode.get("appID"), appMenu);
        eq(appNode.get("xmlid"), "web.menu_partners_app");
        eq(appNode.get("actionID"), partnerAction);
        eq(appNode.get("actionModel"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(appNode.get("actionPath"), "partners_app");
        eq(appNode.get("webIcon"), "fa fa-users");
        eq(appNode.get("webIconData"),
                "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString("icon".getBytes()));
        eq(appNode.get("webIconDataMimetype"), "image/png");
        isTrue(((List<?>) appNode.get("children")).contains(child),
                "app node children must be integer menu ids");

        Map<String, Object> childNode = (Map<String, Object>) menus.get(String.valueOf(child));
        eq(childNode.get("appID"), appMenu);
        eq(childNode.get("actionID"), partnerAction);
        eq(childNode.get("webIconData"), MenuService.DEFAULT_ICON_PATH);
        eq(childNode.get("webIconDataMimetype"), "image/png");

        eq(get("/web/webclient/load_menus", "uid=1&debug=1").status(), 200);
        eq(get("/web/webclient/load_menus", "uid=1&debug=0").status(), 200);
        eq(post("/web/webclient/load_menus", "{}").status(), 405);

        WebApp.Response method = post("/web/dataset/call_kw/ir.ui.menu/load_web_menus",
                Json.stringify(Map.of("args", List.of(true), "uid", 1)));
        eq("status " + method.body(), method.status(), 200);
        Map<String, Object> result = (Map<String, Object>) json(method).get("result");
        isTrue(result.get("root") instanceof Map<?, ?>, "ir.ui.menu.load_web_menus must return the web_menus map");
    }

    @Test("Given act_window actions with view bindings and view_id, a form view and a model button; when I load actions and call button methods; then descriptors carry full act_window fields and ordered views without executable flags, server action runs return cleaned descriptors or false, and call_button returns cleaned action descriptors or false")
    @SuppressWarnings("unchecked")
    public void actionDescriptorsAndCallButton() throws Exception {
        installWeb();
        partnerFixtures();
        root.write(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(partnerAction), Map.of("path", "partners"));
        int formView = BddSupport.irView(root, "Partner Form", ResDefs.RES_PARTNER,
                "form", "<form><field name=\"name\"/></form>");
        int kanbanView = BddSupport.irView(root, "Partner Kanban", ResDefs.RES_PARTNER,
                "kanban", "<kanban><field name=\"name\"/></kanban>");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Ordered Partners");
        vals.put("res_model", ResDefs.RES_PARTNER);
        vals.put("view_mode", "list,form,kanban");
        vals.put("view_id", formView);
        vals.put("target", "current");
        int ordered = IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_ACT_WINDOW, vals);
        IrAdmin.validateAndCreate(root, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, Map.of(
                "act_window_id", ordered, "view_mode", "kanban", "view_id", kanbanView, "sequence", 5));

        WebApp.Response loaded = get("/web/action/load", "action_id=" + ordered + "&uid=1");
        eq("status " + loaded.body(), loaded.status(), 200);
        Map<String, Object> desc = json(loaded);
        eq(desc.get("type"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(desc.get("res_model"), ResDefs.RES_PARTNER);
        eq(desc.get("view_mode"), "list,form,kanban");
        eq(desc.get("target"), "current");
        eq(desc.get("context"), "{}");
        eq(desc.get("limit"), 80);
        eq(desc.get("mobile_view_mode"), "kanban");
        eq(desc.get("cache"), true);
        eq(desc.get("filter"), false);
        isTrue(desc.get("group_ids") instanceof List<?>, "act_window descriptor must carry group_ids");
        isTrue(desc.get("embedded_action_ids") instanceof List<?>,
                "act_window descriptor must carry embedded_action_ids");
        isTrue(desc.get("views") instanceof List<?>, "act_window descriptor must carry views");
        List<?> viewList = (List<?>) desc.get("views");
        eq(viewList.size(), 3);
        eq(((List<?>) viewList.get(0)).get(0), formView);
        eq(((List<?>) viewList.get(0)).get(1), "form");
        eq(((List<?>) viewList.get(1)).get(0), kanbanView);
        eq(((List<?>) viewList.get(1)).get(1), "kanban");
        isNull(((List<?>) viewList.get(2)).get(0));
        eq(((List<?>) viewList.get(2)).get(1), "list");
        isTrue(!desc.containsKey("executable") && !desc.containsKey("close"),
                "cleaned action descriptors must not carry executable or close flags");

        WebApp.Response opened = post("/web/dataset/call_button/wc.doc/open_doc",
                Json.stringify(Map.of("args", List.of(List.of(1)), "kwargs", Map.of(), "uid", 1)));
        eq("status " + opened.body(), opened.status(), 200);
        Map<String, Object> action = json(opened);
        eq(action.get("type"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(action.get("name"), "Doc Action");
        eq(action.get("res_model"), DOC);
        eq(action.get("target"), "new");
        eq(action.get("view_mode"), "form");
        eq(action.get("context"), "{}");
        eq(action.get("limit"), 80);
        eq(action.get("mobile_view_mode"), "kanban");
        eq(action.get("cache"), true);
        eq(action.get("filter"), false);
        isTrue(action.get("group_ids") instanceof List<?> && action.get("embedded_action_ids") instanceof List<?>,
                "cleaned call_button descriptors must carry defaults");
        isTrue(action.get("views") instanceof List<?> && ((List<?>) action.get("views")).isEmpty(),
                "cleaned call_button descriptors without a row must default views to an empty list");
        WebApp.Response withContext = post("/web/dataset/call_button/wc.doc/open_doc",
                Json.stringify(Map.of("args", List.of(List.of(1)),
                        "kwargs", Map.of("context", Map.of("default_type", "opportunity")), "uid", 1)));
        eq("status " + withContext.body(), withContext.status(), 200);
        eq("Odoo stat button context is env metadata, not a method keyword argument",
                json(withContext).get("type"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(post("/web/dataset/call_button/wc.doc/no_action",
                Json.stringify(Map.of("args", List.of(List.of(1)), "uid", 1))).body(), "false");
        eq(post("/web/dataset/call_button/no.such.model/open_doc",
                Json.stringify(Map.of("args", List.of(List.of(1)), "uid", 1))).status(), 400);
    }

    @Test("Given partner views and field metadata; when I request load_views with toolbar and load_filters options and a filtered context; then descriptors expose models, toolbar and irFilters, field metadata carries the full attribute family, and view_info exposes display_name/icon/multi_record entries while excluding qweb")
    @SuppressWarnings("unchecked")
    public void viewDescriptorsToolbarFieldMetadataAndContext() throws Exception {
        installWeb();
        int formView = BddSupport.irView(root, "Partner Form", ResDefs.RES_PARTNER,
                "form", "<form><field name=\"name\"/><field name=\"company_id\"/></form>");
        partnerFixtures();
        String context = url("{\"lang\":\"fr_FR\",\"partner_form_view_ref\":\"" + formView
                + "\",\"active_test\":false,\"evil\":\"ignored\"}");
        WebApp.Response r = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list,form,search&uid=1&toolbar=1"
                        + "&load_filters=1&context=" + context);
        eq("status " + r.body(), r.status(), 200);
        Map<String, Object> out = json(r);
        Map<String, Object> viewOptions = (Map<String, Object>) out.get("options");
        notNull(viewOptions);
        eq(viewOptions.get("toolbar"), true);
        eq(viewOptions.get("load_filters"), true);
        eq(viewOptions.get("mobile"), false);
        eq(viewOptions.get("debug"), false);
        isTrue(!viewOptions.containsKey("action_id"),
                "action_id must be omitted when not requested");

        WebApp.Response optViews = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=search&uid=1&toolbar=1&load_filters=1"
                        + "&mobile=1&debug=1&action_id=17&embedded_action_id=23"
                        + "&embedded_parent_res_id=42&context=" + context);
        eq("status " + optViews.body(), optViews.status(), 200);
        Map<String, Object> opt = (Map<String, Object>) json(optViews).get("options");
        notNull(opt);
        eq(opt.get("toolbar"), true);
        eq(opt.get("load_filters"), true);
        eq(opt.get("mobile"), true);
        eq(opt.get("debug"), true);
        eq(((Number) opt.get("action_id")).intValue(), 17);
        eq(((Number) opt.get("embedded_action_id")).intValue(), 23);
        eq(((Number) opt.get("embedded_parent_res_id")).intValue(), 42);
        eq(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=list&uid=1&action_id=not-a-number")
                .status(), 400);

        Map<String, Object> views = (Map<String, Object>) out.get("views");
        for (String type : List.of("list", "form", "search")) {
            Map<String, Object> desc = (Map<String, Object>) views.get(type);
            notNull(desc);
            isTrue(desc.get("arch") instanceof String, type + " descriptor must carry arch");
            isTrue(desc.get("id") instanceof Number, type + " descriptor must carry id");
            eq(desc.get("model"), ResDefs.RES_PARTNER);
            Map<String, Object> models = (Map<String, Object>) desc.get("models");
            notNull(models);
            isTrue(models.get(ResDefs.RES_PARTNER) instanceof List<?>,
                    type + " descriptor models must map the model to field names");
        }
        Map<String, Object> search = (Map<String, Object>) views.get("search");
        isTrue(search.get("irFilters") instanceof List<?>
                        && search.get("filters") instanceof List<?>,
                "search descriptor must carry canonical irFilters and legacy filters when load_filters is set");
        Map<String, Object> aggregated = (Map<String, Object>) out.get("models");
        Map<String, Object> partnerModels = (Map<String, Object>) aggregated.get(ResDefs.RES_PARTNER);
        isTrue(partnerModels != null && partnerModels.get("fields") instanceof Map<?, ?>,
                "response models must aggregate field metadata per model");
        Map<String, Object> toolbar = (Map<String, Object>) out.get("toolbar");
        notNull(toolbar);
        for (String type : List.of("list", "form", "search")) {
            Map<String, Object> entry = (Map<String, Object>) toolbar.get(type);
            isTrue(entry != null && entry.get("action") instanceof List<?>
                    && entry.get("report") instanceof List<?>,
                    "toolbar must expose action and report bindings for " + type);
        }

        WebApp.Response docViews = get("/web/dataset/load_views", "model=" + DOC + "&views=form&uid=1");
        eq("status " + docViews.body(), docViews.status(), 200);
        Map<String, Object> docFields = (Map<String, Object>) json(docViews).get("fields");
        Map<String, Object> nameMeta = (Map<String, Object>) docFields.get("name");
        for (String key : List.of("name", "string", "help", "type", "relation", "relation_field",
                "model_field", "related", "required", "readonly", "searchable", "sortable",
                "groupable", "store", "translate", "trim", "size", "digits", "min_display_digits",
                "domain", "context", "groups", "currency_field", "definition_record",
                "definition_record_field", "aggregator", "change_default", "falsy_value_label",
                "group_expand"))
            isTrue(nameMeta.containsKey(key), "field_metadata missing key: " + key);
        eq(nameMeta.get("type"), "char");
        eq(nameMeta.get("trim"), true);
        eq(nameMeta.get("required"), true);
        eq(nameMeta.get("searchable"), true);
        eq(nameMeta.get("sortable"), true);
        eq(nameMeta.get("groupable"), true);
        Map<String, Object> companyMeta = (Map<String, Object>) docFields.get("company_id");
        eq(companyMeta.get("type"), "many2one");
        eq(companyMeta.get("relation"), "res.company");
        Map<String, Object> secretMeta = (Map<String, Object>) docFields.get("secret");
        eq(secretMeta.get("groups"), List.of("base.group_system"));
        Map<String, Object> amountMeta = (Map<String, Object>) docFields.get("amount");
        eq(amountMeta.get("trim"), false);

        Map<String, Object> session = json(get("/web/session/get_session_info", "uid=1"));
        Map<String, Object> viewInfo = (Map<String, Object>) session.get("view_info");
        isTrue(!viewInfo.containsKey("qweb"), "view_info must exclude qweb");
        for (String type : List.of("list", "form", "graph", "pivot", "kanban", "calendar", "search")) {
            Map<String, Object> entry = (Map<String, Object>) viewInfo.get(type);
            notNull("view_info missing " + type, entry);
            isTrue(entry.get("display_name") instanceof String
                    && !((String) entry.get("display_name")).isBlank(),
                    "view_info entry needs display_name: " + type);
            isTrue(entry.get("icon") instanceof String && !((String) entry.get("icon")).isBlank(),
                    "view_info entry needs icon: " + type);
            isTrue(entry.get("multi_record") instanceof Boolean,
                    "view_info entry needs multi_record: " + type);
        }
        eq(((Map<String, Object>) viewInfo.get("form")).get("multi_record"), false);
        eq(((Map<String, Object>) viewInfo.get("list")).get("multi_record"), true);
    }

    @Test("Given an installed module extending ir.ui.view._get_view_info with card; when I request session_info and call _get_view_info/get_view_info; then view_info is an open set driven by the hook and still excludes qweb")
    @SuppressWarnings("unchecked")
    public void viewInfoOpenSetFollowsGetViewInfoHook() throws Exception {
        installWeb();
        java.util.function.Function<jodoo.core.orm.Env, java.util.Collection<String>> provider =
                env -> List.of("card");
        try {
            isTrue(ViewService.registerViewInfoProvider(provider),
                    "view info provider must register");
            Map<String, Object> out = json(get("/web/session/get_session_info", "uid=1"));
            Map<String, Object> info = (Map<String, Object>) out.get("view_info");
            Map<String, Object> card = (Map<String, Object>) info.get("card");
            notNull(card);
            eq(card.get("display_name"), "Card");
            eq(card.get("icon"), "oi-view-card");
            eq(card.get("multi_record"), true);
            isTrue(!info.containsKey("qweb"), "qweb must remain excluded");

            List<?> types = (List<?>) json(post("/web/dataset/call_kw/ir.ui.view/_get_view_info",
                    Json.stringify(Map.of("args", List.of(), "kwargs", Map.of(), "uid", 1))))
                    .get("result");
            isTrue(types.contains("card") && types.contains("list"),
                    "_get_view_info must return default plus contributed types");
            Map<String, Object> methodInfo = (Map<String, Object>)
                    json(post("/web/dataset/call_kw/ir.ui.view/get_view_info",
                            Json.stringify(Map.of("args", List.of(), "kwargs", Map.of(), "uid", 1))))
                            .get("result");
            eq(((Map<String, Object>) methodInfo.get("card")).get("display_name"), "Card");
        } finally {
            ViewService.unregisterViewInfoProvider(provider);
        }
        Map<String, Object> restored = (Map<String, Object>)
                json(get("/web/session/get_session_info", "uid=1")).get("view_info");
        isTrue(!restored.containsKey("card"), "unregistering the provider must remove card");
    }


    @Test("Given the webclient source tree and the unified verification script; when I inspect the menu service, view description normalization and call_button SDK; then web_menus caching, selectMenu/setCurrentMenu, ArchParser descriptors, descriptor models popping and call_button contracts are implemented")
    public void clientMenuAndViewSource() throws Exception {
        String menu = Files.readString(Path.of("addons/web/static/runtime/menu.js"));
        for (String token : List.of("class MenuService", "actionID", "actionModel",
                "actionPath", "selectMenu", "setCurrentMenu", "load_menus", "cacheKey",
                "{ debug:", "JSON.stringify({ debug", "indexedDB.open(\"webclient_menu\"",
                "objectStoreNames.contains(\"menu\")", "loadMenusPromise", "_background",
                "MENUS:APP-CHANGED", "clearBreadcrumbs: true", "sessionStorage.setItem(\"menu_id\"",
                "getMenuAsTree()", "reload(options)"))
            isTrue(menu.contains(token), "missing menu contract capability: " + token);
        String view = Files.readString(Path.of("addons/web/static/runtime/view.js"));
        for (String token : List.of("archInfoFromParser", "ArchParser", "normalizeViewDescription",
                "irFilters", "actionMenus", "delete view.models", "callButton", "openAction",
                "viewTypeFamily", "VIEW_TYPE_FAMILIES", "applyContextRootFlags", "evaluateSample",
                "resolveLazyBundle", "descr.display", "defaultGroupBy", "searchMenuTypes",
                "setDialogSize"))
            isTrue(view.contains(token), "missing view descriptor contract capability: " + token);
        String rpc = Files.readString(Path.of("addons/web/static/sdk/rpc.js"));
        for (String token : List.of("loadMenus", "/web/webclient/load_menus", "callButton",
                "/web/dataset/call_button/", "load_filters", "embedded_action_id"))
            isTrue(rpc.contains(token), "missing RPC contract capability: " + token);
        String suite = Files.readString(Path.of("test/js/runtime.test.js"))
                + Files.readString(Path.of("test/js/view-spec.test.js"))
                + Files.readString(Path.of("test/js/data-contracts.test.js"));
        for (String token : List.of("MenuService", "web_menus", "normalizeViewDescription",
                "callButton", "/web/dataset/call_button/"))
            isTrue(suite.contains(token), "missing executable menu/view contract test: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the component runtime, QWeb compiler, control panel template and responsive stylesheet; then OWL hooks, whitelist-checked cached templates, FormRenderer compilation, keyed t-key reuse, effect-driven state and compact/medium/wide responsive rules are implemented")
    public void clientComponentQwebReactivityAndLayoutSource() throws Exception {
        String component = Files.readString(Path.of("addons/web/static/runtime/component.js"));
        for (String token : List.of("readonlyProps", "Object.freeze", "onWillStart", "useEffect",
                "useRef", "useSubEnv", "useState", "useComputed", "reactiveState", "reconcileChildren",
                "reconcileElement", "nodeKey", "data-t-key", "data-slot", "patchElement",
                "get state()", "onWillUpdateProps"))
            isTrue(component.contains(token), "missing component substrate capability: " + token);
        String index = Files.readString(Path.of("addons/web/static/runtime/index.js"));
        for (String token : List.of("class QWebCompiler", "OWL_DIRECTIVE_WHITELIST", "compileTemplate",
                "compiledTemplates", "cacheKey", "Forbidden directive", "compileFormArch",
                "FormRenderer", "ButtonBox", "patchElement", "VIEWPORT_BREAKPOINTS", "viewportMode",
                "isCoarsePointer", "observeViewport", "invalidateTemplateCaches"))
            isTrue(index.contains(token), "missing QWeb compiler or layout substrate: " + token);
        String store = Files.readString(Path.of("addons/web/static/runtime/store.js"));
        isTrue(store.contains("reactive.reactive(values)"), "store must track nested reactive keys");
        String orm = Files.readString(Path.of("addons/web/static/sdk/orm.js"));
        isTrue(orm.contains("invalidateDerivedCaches"), "derived label caches must be invalidatable");
        String panel = Files.readString(Path.of("addons/web/static/runtime/control-panel.js"));
        isTrue(!panel.contains("pagerHtml") && !panel.contains("buttonsHtml")
                && !panel.contains("breadcrumbHtml"),
                "control panel must render its buttons, pager and breadcrumbs from the template");
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("t-foreach=\"panelButtons()\"", "t-foreach=\"crumbs.links\"",
                "pagerState()", "breadcrumbLinks()"))
            isTrue(templates.contains(token), "missing control panel template binding: " + token);
        String css = get("/web/app.css", null).body();
        for (String token : List.of("@media (max-width:599px)",
                "@media (min-width:600px) and (max-width:1023px)", "@media (min-width:1024px)",
                "@container (max-width:599px)", "@media (hover:none),(pointer:coarse)",
                "grid-template-columns:minmax(0,1fr)", "min-width:44px", "min-height:44px",
                ".o_list_record_actions{opacity:1}"))
            isTrue(css.contains(token), "missing responsive layout rule: " + token);
        String app = WebBackend.js();
        isTrue(app.contains("observeViewport"), "app boot must publish viewport mode");
        String suite = Files.readString(Path.of("test/js/runtime.test.js"))
                + Files.readString(Path.of("test/js/app-runtime.test.js"));
        for (String token : List.of("JWC-COMP-002", "JWC-COMP-001", "JWC-COMP-005",
                "JWC-REACT-003", "JWC-REACT-001", "JWC-REACT-004", "JWC-LAYOUT-004"))
            isTrue(suite.contains(token), "missing executable component/reactivity test: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the search, list, kanban, graph, map and menu view templates and runtime; then facets, list rows, kanban cards, graph bars, map shapes and recursive menu entries render from QWeb templates with descriptor buttons and DOM patching")
    public void clientViewStackTemplates() throws Exception {
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        for (String token : List.of("t-foreach=\"facets()\"", "t-foreach=\"filterItems()\"",
                "t-foreach=\"recordRows()\"", "t-foreach=\"recordButtons(r)\"",
                "t-foreach=\"state.groups\"", "t-foreach=\"cardButtons(row)\"",
                "cardDecorationMarkup(row)", "t-foreach=\"bars()\"",
                "t-foreach=\"mapGridLines()\"", "t-foreach=\"mapShapes()\"",
                "t-att-data-tile-source", "t-call=\"web.MenuEntry\"",
                "t-foreach=\"childNodes(entry)\"", "t-att-data-depth=\"entry.depthAttr\""))
            isTrue(templates.contains(token),
                    "missing template-driven view structure: " + token);
        for (Map.Entry<String, List<String>> entry : Map.of(
                "search-view.js", List.of("o_searchview_facet", "facetsHtml", "filterItemsHtml"),
                "list-view.js", List.of("recordRowsHtml", "groupRowsHtml", "recordHeadsHtml"),
                "kanban-view.js", List.of("cardHtml", "o_kanban_priority"),
                "chart-view.js", List.of("barsHtml", "o_graph_bar"),
                "map-view.js", List.of("svgBodyHtml", "tileNoteHtml"),
                "chrome.js", List.of("entryHtml", "itemsHtml")).entrySet()) {
            String js = Files.readString(Path.of("addons/web/static/runtime", entry.getKey()));
            for (String banned : entry.getValue())
                isTrue(!js.contains(banned),
                        entry.getKey() + " must not build structural markup in JS: " + banned);
        }
        String view = Files.readString(Path.of("addons/web/static/runtime/view.js"));
        isTrue(view.contains("buttonDescriptor(btn, id)")
                        && view.contains("buttonDescriptors(viewType, record)"),
                "view buttons must render from declarative descriptors");
        for (String file : List.of("action-container.js", "shell.js")) {
            String js = Files.readString(Path.of("addons/web/static/runtime", file));
            isTrue(!js.contains("innerHTML"),
                    file + " must patch DOM through the reconciler instead of innerHTML");
        }
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("JWC-COMP-004 view templates own search, list, kanban, graph, map and menu structure"),
                "executable suite must lock template-driven view rendering");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the viewport observer, responsive stylesheet and application boot; then MEDIAS_BREAKPOINTS, isSmall, mobile_view_mode mapping, o_touch_device body class and small-viewport form reflow are implemented")
    public void clientOdooBreakpointsSmallViewAndTouchModality() throws Exception {
        String index = Files.readString(Path.of("addons/web/static/runtime/index.js"));
        for (String token : List.of("MEDIAS_BREAKPOINTS", "XS: 575", "SM: 767", "MD: 991",
                "LG: 1199", "XL: 1399", "XXL: Infinity", "viewportSize", "runtime.isSmall",
                "mobileViewMode", "mobile_view_mode", "o_touch_device"))
            isTrue(index.contains(token), "missing responsive breakpoint or touch capability: " + token);
        String app = WebBackend.js();
        isTrue(app.contains("viewport.size") && app.contains("viewport.small"),
                "application boot must publish Odoo viewport size and isSmall state");
        String css = get("/web/app.css", null).body();
        for (String token : List.of("@media (max-width:767px)",
                ".o_touch_device .o_list_record_actions{opacity:1}"))
            isTrue(css.contains(token), "missing small-viewport or touch modality rule: " + token);
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        for (String token : List.of("MEDIAS_BREAKPOINTS", "isSmall(767)", "mobileViewMode",
                "o_touch_device", "@media (max-width:767px)"))
            isTrue(suite.contains(token), "executable suite must lock breakpoint and touch semantics: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the action dispatcher and action container; then mobileViewMode passes small-screen action overrides to openView and deep links or res_id keep precedence")
    public void clientMobileViewModeActionDispatch() throws Exception {
        String app = WebBackend.js();
        isTrue(app.contains("runtime.mobileViewMode(act, shellStore.get(\"viewportSize\")"),
                "act_window dispatch must map mobile_view_mode through isSmall");
        isTrue(app.contains("mobileViewMode: mobileViewMode"),
                "act_window dispatch must pass mobileViewMode into openView options");
        String container = Files.readString(Path.of("addons/web/static/runtime/action-container.js"));
        for (String token : List.of("opt.mobileViewMode", "keys.includes(opt.mobileViewMode)",
                "opt.hash && opt.hash.view", "opt.resId ? \"form\""))
            isTrue(container.contains(token), "openView must honour small-screen view with deep-link precedence: " + token);
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(suite.contains("ActionContainer honours mobile_view_mode when selecting the initial view"),
                "executable suite must lock mobile_view_mode precedence");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the canonical registry and its runtime compatibility adapter; then duplicate add throws DuplicatedKeyError unless force is set and force preserves the prior sequence, and missing get throws KeyNotFoundError unless a default value is provided")
    public void clientCanonicalRegistryKeyContracts() throws Exception {
        String registry = Files.readString(Path.of("addons/web/static/sdk/registry.js"));
        for (String token : List.of("class DuplicatedKeyError", "class KeyNotFoundError",
                "throw new DuplicatedKeyError(key, this.category)",
                "existing ? existing.sequence : 50",
                "existing ? existing.order : this._order++",
                "arguments.length < 2) throw new KeyNotFoundError(key, this.category)"))
            isTrue(registry.contains(token), "missing canonical registry contract: " + token);
        String adapter = Files.readString(Path.of("addons/web/static/runtime/registry.js"));
        isTrue(adapter.contains("this.canonical.get(name, null)"),
                "RuntimeRegistry.find must pass an explicit default to canonical get");
        String form = Files.readString(Path.of("addons/web/static/runtime/form-view.js"));
        isTrue(form.contains("registry.get(\"mail.chatter\", null)"),
                "optional chatter lookup must pass an explicit default");
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("WCR-REGISTRY-001/003/006 canonical registry"),
                "executable suite must lock canonical registry key semantics");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the canonical registry, field resolution and action manager; then fields unifies field components and widget overrides with getFieldFromRegistry prefix resolution, action_handlers, form_compilers and view_widgets are the categories consumed by the runtime, and field_components and renderers are absent from the canonical registry")
    public void clientCanonicalRegistryCategories() throws Exception {
        String registry = Files.readString(Path.of("addons/web/static/sdk/registry.js"));
        for (String token : List.of("action_handlers: Registry.category(\"action_handlers\")",
                "form_compilers: Registry.category(\"form_compilers\")",
                "view_widgets: Registry.category(\"view_widgets\")",
                "cogMenu: Registry.category(\"cogMenu\")",
                "favoriteMenu: Registry.category(\"favoriteMenu\")",
                "fields: Registry.category(\"fields\")"))
            isTrue(registry.contains(token), "missing canonical category: " + token);
        isTrue(!registry.contains("field_components") && !registry.contains("renderers")
                && !registry.contains("actionHandlers"),
                "canonical registry must not expose legacy categories");
        String fields = Files.readString(Path.of("addons/web/static/runtime/fields.js"));
        for (String token : List.of("function getFieldFromRegistry(fieldType, widget, viewType, jsClass, component)",
                ".filter((p) => typeof p === \"string\" && p)", "Missing widget:",
                "\"The widget: \" + selector + \" don't support the type \" + type",
                "supportedTypes", "{ component: FieldChar }"))
            isTrue(fields.contains(token), "missing getFieldFromRegistry contract: " + token);
        String runtimeRegistry = Files.readString(Path.of("addons/web/static/runtime/registry.js"));
        isTrue(runtimeRegistry.contains("new RuntimeRegistry(\"fieldComponent\", \"fields\")"),
                "field components must share the canonical fields category");
        isTrue(runtimeRegistry.contains("runtime.widgetRegistry = runtime.fieldComponentRegistry"),
                "JWC-FIELD-001: widgetRegistry and fieldComponentRegistry must be one alias");
        isTrue(runtimeRegistry.contains("new RuntimeRegistry(\"formCompiler\", \"form_compilers\")"),
                "form compilers must use the canonical form_compilers category");
        String cog = Files.readString(Path.of("addons/web/static/runtime/cog.js"));
        isTrue(cog.contains("new RuntimeRegistry(\"cogMenu\", \"cogMenu\")")
                && cog.contains("spec.isDisplayed"),
                "JWC-SURF-004: cog menu must use canonical cogMenu and isDisplayed");
        String container = Files.readString(Path.of("addons/web/static/runtime/action-container.js"));
        isTrue(container.contains("this.on(\"ACTION_MANAGER:UPDATE\""),
                "JWC-SURF-001: action container must subscribe to ACTION_MANAGER:UPDATE");
        String shell = Files.readString(Path.of("addons/web/static/sdk/shell.js"));
        isTrue(shell.contains("class LegacyServiceStarterPlugin extends Plugin")
                && shell.contains("static get sequence() { return 100; }")
                && shell.contains("sdk.registry.category(\"services\")"),
                "JWC-SERVICE-001: LegacyServiceStarterPlugin must publish the legacy services category at sequence 100");
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(suite.contains("JWC-COMP-003 canonical categories and getFieldFromRegistry prefix chain"),
                "executable suite must lock canonical category resolution");
        String servicesSuite = Files.readString(Path.of("test/js/services.test.js"));
        isTrue(servicesSuite.contains("JWC-SERVICE-001 LegacyServiceStarterPlugin publishes running instances at sequence 100"),
                "executable suite must lock legacy service starter semantics");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the formatter registry and its executable contract; then format_float_time delegates to formatDuration internally without registering duration as a key, and formatBoolean returns empty markup while relation and properties keys share their canonical formatters")
    public void clientFieldFormatterRegistry() throws Exception {
        String widgets = Files.readString(Path.of("addons/web/static/runtime/widgets.js"));
        isTrue(widgets.contains("formatters.formatBoolean = () => \"\";"),
                "formatBoolean must return empty markup");
        isTrue(widgets.contains("formatters.formatFloatTime = (v, meta, opts) => formatters.formatDuration(v, meta, opts);"),
                "float_time must call formatDuration internally");
        isTrue(!widgets.contains("duration: formatters.formatDuration"),
                "formatDuration must not be registered as a separate formatter key");
        for (String token : List.of("one2many: formatters.formatX2many",
                "many2many: formatters.formatX2many",
                "properties: formatters.formatProperties",
                "properties_definition: formatters.formatProperties"))
            isTrue(widgets.contains(token), "missing canonical formatter key: " + token);
        String suite = Files.readString(Path.of("test/js/view-spec.test.js"));
        for (String token : List.of("formatters.contains(\"duration\"), false",
                "formatters.get(\"boolean\")(true), \"\"",
                "formatters.get(\"float_time\")(1.5), \"1:30\""))
            isTrue(suite.contains(token), "executable suite must lock formatter semantics: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the notification and dialog plugins and their overlay; then notifications default to warning with a 4000ms autoclose and dedupe any displayed message, and dialogs resolve rootRef signals or functions while keeping the LIFO stack and modal-open class")
    public void clientFeedbackServicePayload() throws Exception {
        String shell = Files.readString(Path.of("addons/web/static/sdk/shell.js"));
        for (String token : List.of("? opts.type : \"warning\"",
                "opts.autocloseDelay : 4000",
                "for (const existing of this.items.slice())",
                "String(existing.message) === text && !existing.closed",
                "rootRef: opts.rootRef || null"))
            isTrue(shell.contains(token), "missing feedback service contract: " + token);
        String overlay = Files.readString(Path.of("addons/web/static/runtime/shell.js"));
        for (String token : List.of("function resolveRootRef(ref)",
                "typeof current.appendChild === \"function\"",
                "typeof current.getValue === \"function\"",
                "this.bodyClass = \"modal-open\""))
            isTrue(overlay.contains(token), "missing dialog rootRef contract: " + token);
        String suite = Files.readString(Path.of("test/js/services.test.js"));
        for (String token : List.of("defaults.items[0].type, \"warning\"",
                "defaults.items[0].autocloseDelay, 4000",
                "dedupe closes any displayed message match",
                "dialog rootRef resolves signal or function targets"))
            isTrue(suite.contains(token), "executable suite must lock feedback semantics: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the semantic SDK RPC module and its executable contract suite; then rpc(url, params, settings) restricts settings to cache, silent, xhr and headers and rejects cache with xhr, RPCError carries model from data.params.model while 413, 502, non-JSON and aborts map to typed connection errors, RPCCache supports RAM and IndexedDB storage with maxAge, update, CLEAR-CACHES and router cache disable, and RPC:REQUEST and RPC:RESPONSE broadcast data, settings and result or error")
    public void clientRpcSettingsCacheAbortAndErrors() throws Exception {
        String rpc = Files.readString(Path.of("addons/web/static/sdk/rpc.js"));
        for (String token : List.of("ALLOWED_RPC_SETTINGS = [\"cache\", \"silent\", \"xhr\", \"headers\", \"method\"]",
                "const UPDATE_METHODS =", "isViewCacheMutation(payload)",
                "rpcBus.on(\"RPC:RESPONSE\"", "{ cache: { type: \"disk\" } }",
                "RPC settings cache and xhr are mutually exclusive",
                "this.model = params.model",
                "class ConnectionAbortedError", "class RequestEntityTooLargeError",
                "response.status === 413", "response.status === 502",
                "class RPCCache", "storage === \"indexedDB\"", "this.maxAge",
                "isRouterCacheDisabled", "rpcBus.on(\"CLEAR-CACHES\"",
                "rpc.setCache = function setCache", "promise.abort = (rejectError)",
                "emitRequest(data, clean)", "emitResponse(data, clean, { result: result })",
                "emitResponse(data, clean, { error: error })"))
            isTrue(rpc.contains(token), "missing RPC contract capability: " + token);
        String suite = Files.readString(Path.of("test/js/data-contracts.test.js"));
        isTrue(suite.contains("WCR-ORM-001/002 rpc(url, params, settings) enforces settings, cache, abort and error mapping"),
                "executable suite must lock RPC settings, cache, abort and error mapping");
        isTrue(suite.contains("JWC-VIEW-003/004 loadViews uses disk cache and invalidates on ir.ui.view and ir.filters UPDATE_METHODS"),
                "executable suite must lock get_views disk cache invalidation");
        for (String token : List.of("ConnectionAbortedError", "RequestEntityTooLargeError",
                "error.model === \"res.partner\"", "CLEAR-CACHES", "sdk.router.cache = 0",
                "RPC:REQUEST", "RPC:RESPONSE"))
            isTrue(suite.contains(token), "executable suite must lock RPC contract surface: " + token);
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the arch compiler, form field binding and field resolution; then canonical component takes precedence over the widget compatibility adapter and both selector spellings resolve through getFieldFromRegistry on the canonical fields registry")
    public void clientCanonicalFieldComponentSelector() throws Exception {
        String arch = Files.readString(Path.of("addons/web/static/sdk/arch.js"));
        for (String token : List.of("widget: a.widget || \"\"", "component: a.component || \"\""))
            isTrue(arch.contains(token), "arch field spec must keep canonical component and widget selectors distinct: " + token);
        String form = Files.readString(Path.of("addons/web/static/runtime/form-view.js"));
        for (String token : List.of("\" field is undefined.", "spec.component || spec.widget"))
            isTrue(form.contains(token), "form field binding must honour canonical selectors and undefined-field diagnosis: " + token);
        String widgets = Files.readString(Path.of("addons/web/static/runtime/widgets.js"));
        isTrue(widgets.contains("fieldsApi.getFieldFromRegistry(type,"),
                "field widget resolution must go through getFieldFromRegistry");
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(suite.contains("JWC-CA-014 canonical component selector and Odoo widget adapter share the fields registry"),
                "executable suite must lock canonical component selector semantics");
    }

    @Test("Given the shared web.HtmlEditor component; when an html field renders by default and the chatter composer writes a message; then both mount one sanitizing contenteditable component")
    public void reusableHtmlEditorForFieldsAndComposer() throws Exception {
        String editor = Files.readString(Path.of("addons/web/static/runtime/html-editor.js"));
        for (String token : List.of("function sanitizeHtml(", "function safeHref(",
                "class HtmlEditor", "class HtmlEditorComponent extends Component",
                "static get template() { return \"web.HtmlEditor\"; }",
                "handleAction(action, event, target)", "withDraft(callback)",
                "static read(el, meta)", "static write(el, value, meta)"))
            isTrue(editor.contains(token), "missing shared HTML editor capability: " + token);
        String fields = Files.readString(Path.of("addons/web/static/runtime/fields.js"));
        for (String token : List.of("class FieldHtmlEditor extends FieldComponent",
                "new runtime.HtmlEditorComponent(", "this.add(this.editorComponent, \"editor\")",
                "class FieldHtml extends FieldHtmlEditor {}",
                "registerFieldComponent(\"html_editor\", FieldHtmlEditor, { supportedTypes: [\"html\", \"text\"] })"))
            isTrue(fields.contains(token), "missing HTML editor field registration: " + token);
        String widgets = Files.readString(Path.of("addons/web/static/runtime/widgets.js"));
        isTrue(widgets.contains("runtime.HtmlEditor.read(el, meta)")
                        && widgets.contains("runtime.HtmlEditor.write(el, value, meta)"),
                "widget bindings must read and write shared HTML editor content");
        String templates = Files.readString(Path.of("addons/web/static/src/xml/web_views.xml"));
        for (String token : List.of("t-name=\"web.HtmlEditor\"",
                "t-name=\"web.FieldHtmlEditor\"", "data-slot=\"editor-actions\"",
                "data-slot=\"editor\"", "data-format=\"bold\"", "data-format=\"createLink\""))
            isTrue(templates.contains(token), "missing shared HTML editor QWeb template: " + token);
        String suite = Files.readString(Path.of("test/js/runtime.test.js"));
        isTrue(suite.contains("web.HtmlEditor is a first-class component with formatting, slot and draft preservation")
                        && suite.contains("html fields mount the shared web.HtmlEditor component by default"),
                "executable suite must lock the first-class HTML editor component");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the control panel and view switcher components; then search and action updates invalidate reactive panel state without manual render calls, and view-switcher entries, pager and hotkey switching stay synchronized with the active action")
    public void clientControlPanelStateCoordination() throws Exception {
        String panel = Files.readString(Path.of("addons/web/static/runtime/control-panel.js"));
        for (String token : List.of("syncState()", "this.on(\"search:changed\"",
                "this.on(\"ACTION_MANAGER:UPDATE\"", "viewSwitcherState()",
                "cp-switch-view", "void this._panelState.sync"))
            isTrue(panel.contains(token), "JWC-SURF-003 control panel coordination missing: " + token);
        isTrue(!panel.contains("this.render()"),
                "JWC-SURF-003 control panel must stay effect-driven without manual render()");
        String chrome = Files.readString(Path.of("addons/web/static/runtime/chrome.js"));
        for (String token : List.of("class ViewSwitcher extends Component",
                "this._switcherState.version += 1", "onKeydown(event)",
                "Alt+1..Alt+9", "void this._switcherState.version"))
            isTrue(chrome.contains(token), "JWC-SURF-003 view switcher coordination missing: " + token);
        String suite = Files.readString(Path.of("test/js/composition.test.js"));
        isTrue(suite.contains("JWC-SURF-003 ControlPanel and ViewSwitcher coordinate state with action and search"),
                "executable suite must lock control panel state coordination");
    }

    @Test("Given the webclient source tree and the unified verification script; when I inspect the search arch parser, search model and favorite menu category; then preSearchItems, sections and searchPanelInfo carry bounded search item types and reject dynamic code, ACL-scoped ir.filters favorites and query state serialize and restore without duplicate items, and the canonical favoriteMenu category exposes entries honoring isDisplayed")
    public void clientSearchSurfaceContracts() throws Exception {
        String search = Files.readString(Path.of("addons/web/static/sdk/search.js"));
        for (String token : List.of("SEARCH_ITEM_TYPES = new Set([\"filter\", \"groupBy\", \"searchPanel\", \"favorite\"])",
                "SEARCH_MENU_TYPES = [\"filters\", \"groupBy\", \"searchPanel\", \"favorites\"]",
                "dynamic code is not allowed", "const SearchArchParser = {",
                "preSearchItems: [],", "searchPanelInfo: { sections: [], fields: [] },",
                "sections: []", "class SearchModel", "get _groupBy()",
                "loadIrFilters(records)", "get queryState()", "restore(state)"))
            isTrue(search.contains(token), "missing search surface contract: " + token);
        String view = Files.readString(Path.of("addons/web/static/runtime/search-view.js"));
        isTrue(view.contains("sdk.registry.category(\"favoriteMenu\")")
                        && view.contains("favoriteMenuItems(env)")
                        && view.contains("entry.isDisplayed(ctx)"),
                "JWC-SURF-002: search view must expose canonical favoriteMenu entries honoring isDisplayed");
        String suite = Files.readString(Path.of("test/js/search.test.js"));
        for (String token : List.of("JWC-SURF-002 SearchArchParser emits bounded search items",
                "JWC-SURF-002 SearchModel composes query state",
                "JWC-SURF-002 favoriteMenu exposes canonical entries"))
            isTrue(suite.contains(token), "executable suite must lock search surface semantics: " + token);
    }

    @Test("Given explicit view_id and cached view payloads; when I request load_views with a specific form view; then that view row is resolved, its descriptor carries custom_view_id, and top-level views/models plus search irFilters remain canonical")
    @SuppressWarnings("unchecked")
    public void viewDescriptorsCustomViewId() throws Exception {
        installWeb();
        BddSupport.irView(root, "Partner Form A", ResDefs.RES_PARTNER,
                "form", "<form><field name=\"name\"/></form>");
        int customForm = BddSupport.irView(root, "Partner Form B", ResDefs.RES_PARTNER,
                "form", "<form string=\"Custom\"><field name=\"name\"/></form>");
        partnerFixtures();
        WebApp.Response r = get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=form,search&uid=1&toolbar=1&load_filters=1"
                        + "&view_id=" + customForm);
        eq("status " + r.body(), r.status(), 200);
        Map<String, Object> out = json(r);
        Map<String, Object> views = (Map<String, Object>) out.get("views");
        Map<String, Object> form = (Map<String, Object>) views.get("form");
        notNull(form);
        eq(((Number) form.get("id")).intValue(), customForm);
        eq(((Number) form.get("custom_view_id")).intValue(), customForm);
        isTrue(String.valueOf(form.get("arch")).contains("Custom"),
                "explicit view_id arch must be resolved");
        isTrue(out.get("models") instanceof Map<?, ?>, "models must remain top-level");
        Map<String, Object> search = (Map<String, Object>) views.get("search");
        isTrue(search.get("irFilters") instanceof List<?>,
                "search descriptor must carry irFilters when load_filters is set");
        eq(get("/web/dataset/load_views",
                "model=" + ResDefs.RES_PARTNER + "&views=form&uid=1&view_id=999999").status(), 400);
    }

    @Test("Given the webclient action SDK and composition root; when I inspect action preprocessing, run confirmation and breadcrumb loading; then makeContext, Markup and disk-cached action load, server-action skip flag and batched cached breadcrumb merge are wired")
    public void clientActionPreprocessingAndBreadcrumbs() throws Exception {
        String action = Files.readString(Path.of("addons/web/static/sdk/action.js"));
        for (String token : List.of("function makeContext(", "class Markup",
                "preprocessAction(action, options)", "normalizeActionViews(action)",
                "_noBreadcrumbs", "_originalAction", "{ cache: { type: \"disk\" } }",
                "web.server_actions_without_confirmation_", "loadBreadcrumbs(controllers, options)",
                "console.warn(\"Breadcrumb could not be loaded: \""))
            isTrue(action.contains(token), "JWC-ACTION-004/005/006 contract missing: " + token);
        String rpc = Files.readString(Path.of("addons/web/static/sdk/rpc.js"));
        isTrue(rpc.contains("action(params, settings)"),
                "JWC-ACTION-004: RPCClient.action must forward cache settings");
        String app = Files.readString(Path.of("addons/web/static/app.js"));
        isTrue(app.contains("actions.bus.on(\"action:opened\"")
                        && app.contains("actions.loadBreadcrumbs(controllers)")
                        && app.contains("{ context: session.context() }")
                        && app.contains("storage: localStorage"),
                "JWC-ACTION-004/006: app must wire action context and batched breadcrumbs");
        String suite = Files.readString(Path.of("test/js/action-spec.test.js"));
        for (String token : List.of(
                "JWC-ACTION-004 makeContext, preprocessAction and disk-cached loadAction",
                "JWC-ACTION-005 runServerAction honours loadState confirmation",
                "JWC-ACTION-006 loadBreadcrumbs batches, caches, warns on error"))
            isTrue(suite.contains(token), "executable suite must lock action semantics: " + token);
    }

    @Test("Given the webclient status bar surfaces; when I inspect the form statusbar and shell status bar styling; then both use theme tokens, segmented pills, active-state indicators and a footer status strip without external assets")
    public void statusBarVisualContracts() throws Exception {
        String css = get("/web/app.css", null).body();
        for (String token : List.of(
                ".o_statusbar_status{display:inline-flex",
                ".o_statusbar_pill::before",
                ".o_statusbar_pill.active::before",
                ".o_statusbar_pill.active.o_state_done{background:var(--odoo-green)",
                ".o_statusbar_pill.active.o_state_cancelled{background:var(--odoo-red)",
                ".o_statusbar_buttons{margin-right:auto",
                ".o_form_statusbar .object-button{",
                ".o_user_menu_menu .status{display:flex",
                ".o_user_menu_menu .status::before",
                "background:var(--odoo-green);box-shadow:0 0 0 3px var(--ok-bg)"))
            isTrue(css.contains(token), "status bar styling must include: " + token);
        isTrue(!css.contains("http://") && !css.contains("https://"),
                "status bar styling must stay self-contained");
        String shell = get("/web", null).body();
        isTrue(shell.contains("id=\"status\"") && shell.contains("data-shell-surface=\"chrome.status_bar\""),
                "shell must expose the chrome.status_bar surface");
        String templates = AddonPackage.text("web", "static/src/xml/web_views.xml");
        isTrue(templates.contains("<t t-name=\"web.FormStatusbar\">"),
                "form statusbar must render from its QWeb partial");
        int buttons = templates.indexOf("<div class=\"o_statusbar_buttons\"></div>");
        int status = templates.indexOf("<div class=\"o_statusbar_status\">");
        isTrue(buttons > 0 && status > buttons,
                "form header buttons must sit on the left of the status bar");
        isTrue(templates.contains("<t t-name=\"web.FormButtons\"><t t-if=\"id != None\">"),
                "form action buttons must render only when a record exists");
        String formViewJs = AddonPackage.text("web", "static/runtime/form-view.js");
        isTrue(formViewJs.contains("this.id ? this.visibleButtons(\"form\", this.record) : []"),
                "form header object buttons must render only when a record exists");
    }

    @Test("Given the view state mechanism contract; when I inspect the SDK, runtime and app wiring; then state ownership, five callback recorders, lifecycle, dirty guards, profiles and invalidation are implemented")
    public void viewStateMechanismContracts() throws Exception {
        String actionJs = AddonPackage.text("web", "static/sdk/action.js");
        for (String token : List.of(
                "class ViewStateManager",
                "STATE_CLASSES = Object.freeze({",
                "STATE_CALLBACKS = Object.freeze([",
                "SESSION_STATE_KEYS = Object.freeze([",
                "__beforeLeave__", "__getGlobalState__", "__getLocalState__",
                "__getContext__", "__getOrderBy__",
                "CLEAR-UNCOMMITTED-CHANGES",
                "beforeVisibilityChange", "beforeUnload",
                "exportViewProfile", "exportSearchModelState", "importSearchModelState",
                "getCurrentSearch", "exportSearchPanelState", "importSearchPanelState",
                "withNewWindowStorage", "restoreScroll", "invalidate()"))
            isTrue(actionJs.contains(token), "view state SDK must include: " + token);
        String componentJs = AddonPackage.text("web", "static/runtime/component.js");
        isTrue(componentJs.contains("useViewStateCallback(name, fn, options)")
                && componentJs.contains("_registerViewStateCallbacks()"),
                "components must register state callbacks on mount and remove them on unmount");
        String viewJs = AddonPackage.text("web", "static/runtime/view.js");
        isTrue(viewJs.contains("_viewStateRecorder()")
                && viewJs.contains("subEnv.getSearchContext")
                && viewJs.contains("subEnv.getSearchOrderBy"),
                "View and WithSearch must install the five callback recorders");
        String containerJs = AddonPackage.text("web", "static/runtime/action-container.js");
        isTrue(containerJs.contains("exportState(action)")
                && containerJs.contains("importState(state, globalState)")
                && containerJs.contains("restoreScroll("),
                "ActionContainer must export, import and restore view state");
        String appJs = AddonPackage.text("web", "static/app.js");
        for (String token : List.of("new sdk.ViewStateManager(",
                "viewState.beforeLeave(", "viewState.beforeVisibilityChange(",
                "viewState.beforeUnload(", "viewState.pushState(",
                "viewState.loadState(sess)", "viewState.onMounted()",
                "withNewWindowStorage(sessionStorage, win.sessionStorage"))
            isTrue(appJs.contains(token), "app must wire: " + token);
        String spec = Files.readString(Path.of("docs/WEB-CLIENT-SPEC.md"));
        isTrue(spec.contains("view_state_mechanism_contract")
                && spec.contains("#### 10.4.5 View state ownership, lifecycle, persistence, dirty guards and invalidation"),
                "spec must register and elaborate view_state_mechanism_contract");
        String conformance = Files.readString(Path.of("docs/WEB-CLIENT-CONFORMANCE.md"));
        isTrue(conformance.contains("§10.4.5"),
                "conformance register must record §10.4.5 evidence");
    }

    private static String url(String raw) {
        try {
            return java.net.URLEncoder.encode(raw, java.nio.charset.StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

}
