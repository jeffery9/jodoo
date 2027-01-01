package jodoo.core.bdd;

import jodoo.core.orm.CrudMethods;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.module.AddonMethod;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManifest.DataRow;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.module.ModuleState;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;
import jodoo.addons.project.models.ProjectDefs;
import jodoo.core.http.RegistryPresets;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/addons.feature. */
public class AddonsBddTest {
    private static final String BOARD_CSS = "/web/addons/project/static/src/css/project_board.css";
    private static final String BOARD_JS = "/web/addons/project/static/src/js/project_board.js";

    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;
    private AclService acl;
    private WebApp app;
    private RpcServer rpc;
    private AddonRouter router;
    private long installedGeneration;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withResModels(WorkerDefs.defs());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        WebBackend.installAuto(modules);
        acl = new AclService();
        app = new WebApp(mgr, store, modules, acl);
        rpc = new RpcServer(mgr, store, modules, true, true, true, null, acl, app);
        router = new AddonRouter(mgr, store, modules, acl);
    }

    private void installProject() {
        AddonPackage.installAuto(modules);
        installedGeneration = mgr.generation();
    }

    private Env env() {
        return new Env(mgr.current(), store);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(WebApp.Response r) {
        return Json.object(r.body());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(AddonRouter.Result r) {
        return Json.object(r.body());
    }

    private boolean hasMethod(String model, String method) {
        return mgr.current().defs().stream()
                .filter(d -> model.equals(d.target()))
                .anyMatch(d -> d.methods.containsKey(method));
    }

    private WebApp.Response callKw(String model, String method, String args) {
        return app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"" + model + "\",\"method\":\"" + method + "\","
                        + "\"args\":" + args + ",\"kwargs\":{},\"uid\":1}");
    }

    private int createTask(String name) throws Exception {
        return env().create("project.task", Map.of("name", name));
    }

    @Test("When I discover addon packages on the classpath; then the project package is present with a valid application manifest")
    public void discoverProjectPackage() {
        isTrue(AddonPackage.discover().contains("project"));
        var m = AddonPackage.manifest("project");
        eq(m.name, "project");
        m.validate();
        isTrue(m.application);
        isTrue(m.autoInstall);
        eq(m.depends, List.of("web"));
        eq(m.models.size(), 0);
        eq(ProjectDefs.defs().size(), 8);
        isTrue(m.data.size() >= 10);
        isTrue(AddonPackage.assets("project").stream().anyMatch(a -> a.kind().equals("js")
                && a.path().equals("static/src/js/project_board.js")));
        isTrue(AddonPackage.assets("project").stream().anyMatch(a -> a.kind().equals("css")
                && a.path().equals("static/src/css/*.css")), "manifest assets support globs");
        eq(AddonPackage.expandStatic("project", "static/src/css/*.css", "css"),
                List.of("static/src/css/project_board.css", "static/src/css/project_gantt.css"));
        eq(AddonPackage.expandStatic("project", "static/src/**/*.xml", "xml"),
                List.of("static/src/xml/project_board.xml", "static/src/xml/project_gantt.xml"));
    }

    @Test("Given a full res-enabled runtime with web installed; when I install the project addon; then project.task and project.project are present and xmlids are registered")
    public void installPublishesModelsAndData() throws Exception {
        long before = mgr.generation();
        installProject();
        isTrue(mgr.generation() > before);
        eq(modules.info("project").state(), ModuleState.INSTALLED);
        notNull(mgr.current().model("project.task"));
        notNull(mgr.current().model("project.project"));
        Env env = new Env(mgr.current(), store);
        notNull(XmlIds.find(env, "project.menu_project"));
        notNull(XmlIds.find(env, "project.menu_project_board"));
        notNull(XmlIds.find(env, "project.action_project_board"));
        notNull(XmlIds.find(env, "project.view_task_list"));
        notNull(XmlIds.find(env, "project.view_task_form"));
        notNull(XmlIds.find(env, "project.view_task_search"));
        notNull(XmlIds.find(env, "project.view_task_kanban"));
    }

    @Test("Given the project addon is installed; when I inspect the project menus; then xmlid references and typed XML values are resolved")
    public void xmlReferencesAndTypesResolve() throws Exception {
        installProject();
        Env env = new Env(mgr.current(), store);
        List<Map<String, Object>> roots = env.searchRead("ir.ui.menu",
                List.of(List.of("name", "=", "Project Management")),
                List.of("id", "name", "sequence"));
        eq(1, roots.size());
        Map<String, Object> root = roots.get(0);
        List<String> names = List.of("Task Board", "All Tasks",
                "Projects", "Services", "Resources", "Allocations");
        List<Map<String, Object>> menus = env.searchRead("ir.ui.menu",
                List.of(List.of("parent_id", "=", root.get("id")),
                        List.of("name", "in", names)),
                List.of("name", "parent_id", "action", "sequence"));
        eq(menus.size(), 6);
        isTrue(root.get("sequence") instanceof Number);
        for (Map<String, Object> m : menus) {
            if (m == root) continue;
            eq(((Number) m.get("parent_id")).intValue(), ((Number) root.get("id")).intValue());
            isTrue(m.get("action") instanceof String a && a.contains(","), Json.stringify(m));
        }
    }

    @Test("Given the project addon is installed; when I request GET /web/bootstrap; then addon browser assets are advertised")
    public void bootstrapAdvertisesAssets() {
        installProject();
        WebApp.Response r = app.handle("GET", "/web/bootstrap", null);
        eq(r.status(), 200);
        List<?> assets = (List<?>) json(r).get("assets");
        isTrue(assets.size() >= 2, Json.stringify(assets));
        Map<?, ?> css = assets.stream()
                .filter(a -> a instanceof Map<?, ?> m && BOARD_CSS.equals(m.get("path")))
                .map(a -> (Map<?, ?>) a).findFirst().orElse(null);
        Map<?, ?> js = assets.stream()
                .filter(a -> a instanceof Map<?, ?> m && BOARD_JS.equals(m.get("path")))
                .map(a -> (Map<?, ?>) a).findFirst().orElse(null);
        notNull(css, Json.stringify(assets));
        notNull(js, Json.stringify(assets));
        eq(css.get("addon"), "project");
        eq(css.get("kind"), "css");
        eq(css.get("path"), BOARD_CSS);
        eq(js.get("addon"), "project");
        eq(js.get("kind"), "js");
        eq(js.get("path"), BOARD_JS);
    }

    @Test("Given the project addon is installed; when I request the project stylesheet and script; then package assets are served and traversal is rejected")
    public void packageAssetsServed() {
        installProject();
        WebApp.Response css = app.handle("GET", BOARD_CSS, null);
        WebApp.Response js = app.handle("GET", BOARD_JS, null);
        eq(css.status(), 200);
        eq(js.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(js.contentType().startsWith("application/javascript"));
        isTrue(css.body().contains(".o_project_badge"));
        isTrue(js.body().contains("sdk.registry.category(\"views\").add(\"project_board\""));
        isTrue(!css.body().contains("http://") && !css.body().contains("https://"));
        isTrue(!js.body().contains("http://") && !js.body().contains("https://"));
        eq(app.handle("GET", "/web/addons/project/manifest.toml", null).status(), 404);
        eq(app.handle("GET", "/web/addons/project/static/../manifest.toml", null).status(), 404);
        eq(app.handle("POST", BOARD_JS, null).status(), 405);
    }

    @Test("Given a runtime with the project addon installed; when I request the webclient stylesheet and the project stylesheet; then both stylesheets use the Odoo community blue-purple brand token and no enterprise colours")
    public void communityPaletteOnly() {
        installProject();
        String web = app.handle("GET", "/web/app.css", null).body().toLowerCase();
        String board = app.handle("GET", BOARD_CSS, null).body().toLowerCase();
        isTrue(web.contains("--odoo-purple:#71639e") && web.contains("--odoo-green:#00a04a"),
                "webclient must use the Odoo community blue-purple palette ($o-community-color #71639e)");
        isTrue(board.contains("var(--odoo-purple,#71639e)") && !board.contains("var(--accent,#"),
                "project addon must consume the community brand palette");
        for (String banned : List.of("#714b67", "#2563eb", "#2f6fed", "#1d4ed8", "#1f2937",
                "#6b7280", "#e5e7eb", "#dc2626", "#eff6ff", "#bfdbfe", "#d6e4ff"))
            isTrue(!web.contains(banned) && !board.contains(banned),
                    "enterprise or non-community fallback colour must not appear: " + banned);
    }

    @Test("Given the project addon is installed; when I request /web/action/load for the project board action; then the act_window descriptor opens the ir.ui.view kanban view whose arch selects the addon js_class renderer and the server grouping field")
    public void boardActionDescriptor() {
        installProject();
        WebApp.Response r = app.handle("GET", "/web/action/load", "xmlid=project.action_project_board");
        eq(r.status(), 200);
        Map<String, Object> out = json(r);
        eq(out.get("type"), "ir.actions.act_window");
        eq(out.get("res_model"), "project.task");
        eq(out.get("view_mode"), "kanban,list,form");
        notNull(out.get("type"));
        String arch = String.valueOf(env().read("ir.ui.view",
                XmlIds.find(env(), "project.view_task_kanban").resId(), "arch"));
        isTrue(arch.contains("js_class=\"project_board\"") && arch.contains("default_group_by=\"state\""),
                "the kanban arch must select the addon renderer and the grouping field: " + arch);
        for (String button : List.of("action_toggle_star", "action_start", "action_done", "action_reset"))
            isTrue(arch.contains("name=\"" + button + "\""),
                    "the kanban arch must declare the state transition button: " + button);
    }

    @Test("Given the project addon is installed; when I post create, search_read, write and unlink calls for project.task; then all four succeed")
    public void taskDatasetCrud() {
        installProject();
        String cr = "{\"model\":\"project.task\",\"method\":\"create\","
                + "\"args\":[{\"name\":\"Write docs\",\"state\":\"todo\",\"priority\":\"high\"}],\"kwargs\":{}}";
        WebApp.Response created = app.handle("POST", "/web/dataset/call_kw", null, cr);
        eq(created.status(), 200);
        int id = ((Number) json(created).get("result")).intValue();

        WebApp.Response read = app.handle("GET", "/web/dataset/search_read",
                "model=project.task&fields=name,state,priority&sort=id");
        eq(read.status(), 200);
        List<?> rows = (List<?>) json(read).get("records");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "Write docs");
        eq(((Map<?, ?>) rows.get(0)).get("priority"), "high");

        WebApp.Response written = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"project.task\",\"method\":\"write\","
                        + "\"args\":[[" + id + "],{\"state\":\"done\"}],\"kwargs\":{}}");
        eq(written.status(), 200);
        eq(new Env(mgr.current(), store).read("project.task", id, "state"), "done");

        WebApp.Response deleted = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"project.task\",\"method\":\"unlink\",\"args\":[[" + id + "]],\"kwargs\":{}}");
        eq(deleted.status(), 200);
        isNull(new Env(mgr.current(), store).store.get("project.task", id));
    }

    @Test("Given the web client shell and the project kanban renderer; when I inspect the shell and the addon view description; then the shell dispatches client actions and the addon only decorates the arch-driven kanban view without redefining the page or hardcoding selection lists")
    public void clientComponentContract() {
        String shell = WebBackend.html();
        String client = WebBackend.js();
        String board = AddonPackage.text("project", "static/src/js/project_board.js");
        isTrue(shell.contains("Content-Security-Policy") && !shell.contains("https://"));
        isTrue(client.contains("window.jodooComponents") && client.contains("register(tag, component)"));
        isTrue(client.contains("loadAssets(bootData.assets, bootData)"));
        isTrue(client.contains("components[act.tag]") && client.contains("ir.actions.client"));
        isTrue(client.contains("state.tabs[state.activeTab].render()"));
        isTrue(board.contains("class ProjectKanbanView extends runtime.KanbanView")
                && board.contains("sdk.registry.category(\"views\").add(\"project_board\""),
                "project must extend the generic kanban view through a js_class view description");
        for (String token : List.of("cardDecoration", "this.fields[name]", "this.formatValue",
                "escapeHtml", "static get viewType()"))
            isTrue(board.contains(token), "missing project kanban decoration capability: " + token);
        for (String banned : List.of("COLUMNS", "PRIORITIES", "STATES", "label: \"To Do\"",
                "label: \"Normal\"", "project-columns", "project-modal", "project-toolbar",
                "jodooComponents", "container.innerHTML"))
            isTrue(!board.contains(banned),
                    "the project asset must not redefine the page or hardcode selection lists: " + banned);
        String kanban = AddonPackage.text("web", "static/runtime/kanban-view.js");
        for (String token : List.of("default_group_by", "kanbanColumns", "meta.selection",
                "cardDecoration", "cardButtons"))
            isTrue(kanban.contains(token), "missing arch-driven kanban capability: " + token);
    }

    @Test("Given the project addon is installed; when I uninstall the project addon; then its models, data and assets are withdrawn")
    public void uninstallWithdrawsAddon() throws Exception {
        installProject();
        long before = mgr.generation();
        modules.uninstall("project");
        isTrue(mgr.generation() > before);
        eq(modules.info("project").state(), ModuleState.UNINSTALLED);
        isNull(mgr.current().model("project.task"));
        isNull(mgr.current().model("project.project"));
        Env env = new Env(mgr.current(), store);
        isNull(XmlIds.find(env, "project.menu_project"));
        isNull(XmlIds.find(env, "project.action_project_board"));
        eq(app.handle("GET", BOARD_JS, null).status(), 404);
        isTrue(((List<?>) json(app.handle("GET", "/web/bootstrap", null)).get("assets"))
                .stream().noneMatch(a -> a instanceof Map<?, ?> m
                        && "project".equals(m.get("addon"))));
        isTrue(installedGeneration > 0);
    }

    @Test("Given a runtime with the project addon installed; when I inspect the Java model declarations and the project.task and project.project definitions; then both models and their typed fields are contributed by the project addon Java code, every method layer is implemented in Java, and no JSON model or controller declaration file is required by the project addon")
    public void javaDeclaresModelsFieldsAndMethods() {
        installProject();
        List<ModelDef> specs = ProjectDefs.defs();
        eq(specs.size(), 8);
        eq(specs.stream().map(d -> d.name).collect(Collectors.toSet()),
                Set.of("project.project", "project.task", "project.service", "project.resource",
                        "project.assignment", "project.task.dependency",
                        "project.resource.availability", "project.environment.constraint"));
        eq(AddonPackage.manifest("project").models.size(), 0);
        isTrue(!AddonPackage.exists("project", "models/project.json"));
        isTrue(!AddonPackage.exists("project", "controllers/project.json"));

        var task = mgr.current().model("project.task");
        notNull(task);
        eq(task.recName, "name");
        eq(task.fields.get("name").type, FieldType.CHAR);
        isTrue(task.fields.get("name").required);
        eq(task.fields.get("state").type, FieldType.SELECTION);
        eq(task.fields.get("priority").selection, List.of("low", "normal", "high"));
        eq(task.fields.get("due_date").type, FieldType.DATE);
        eq(task.fields.get("project_id").comodel, "project.project");
        eq(task.fields.get("project_id").type, FieldType.MANY2ONE);
        var project = mgr.current().model("project.project");
        notNull(project);
        eq(project.fields.get("active").defaultValue, Boolean.TRUE);

        List<String> javaMethods = ProjectDefs.defs().stream()
                .flatMap(d -> d.methods.keySet().stream()).distinct().toList();
        for (String name : List.of("create", "write", "unlink", "search_read",
                "action_start", "action_done", "action_cancel", "action_reset",
                "action_toggle_star", "action_set_priority", "action_mark_high",
                "action_archive", "action_postpone", "action_escalate_overdue",
                "board_summary"))
            isTrue(javaMethods.contains(name), name);
        isTrue(javaMethods.contains("action_archive_tasks"));
        for (var def : mgr.current().defs()) {
            if (!"project".equals(def.module)) continue;
            for (var e : def.methods.entrySet())
                isTrue(!(e.getValue() instanceof AddonMethod), "non-Java method: " + e.getKey());
        }
    }

    @Test("Given a runtime with the project addon installed; when I request the project board endpoints and task action endpoints; then every route is backed by a Java handler with matching auth and response type, and the handlers invoke the Java model methods through Env")
    public void javaControllerHandlersServeAllEndpoints() throws Exception {
        installProject();
        List<AddonController> routes = AddonPackage.controllers("project");
        eq(routes.size(), 27);
        isTrue(routes.stream().allMatch(c -> c.handler != null));
        Map<String, AddonController> byPath = routes.stream()
                .collect(Collectors.toMap(c -> c.route, c -> c, (a, b) -> a));

        eq(byPath.get("/project/ping").auth, "none");
        eq(byPath.get("/project/ping").type, "json");
        eq(byPath.get("/project/board/banner").auth, "none");
        eq(byPath.get("/project/board/banner").type, "http");
        eq(byPath.get("/project/board/banner").contentType, "text/plain; charset=utf-8");
        eq(byPath.get("/project/board/summary").auth, "public");
        eq(byPath.get("/project/task/<int:id>/priority").match("/project/task/42/priority").get("id"), 42);
        eq(byPath.get("/project/task/<int:id>/assign").auth, "user");
        eq(byPath.get("/project/project/<int:id>/summary").auth, "public");
        eq(byPath.get("/project/assignment/<int:id>/confirm").auth, "user");

        AddonRouter.Result ping = router.dispatch("GET", "/project/ping", null, null);
        eq(ping.status(), 200);
        eq(byPath.get("/project/ping").auth, "none");
        AddonRouter.Result banner = router.dispatch("GET", "/project/board/banner", null, null);
        eq(banner.status(), 200);
        eq(banner.body(), "project board ready");

        Env env = new Env(mgr.current(), store);
        int id = env.create("project.task", Map.of("name", "Java endpoint task", "state", "todo"));
        eq(router.dispatch("POST", "/project/task/" + id + "/start", "uid=1", null).status(), 200);
        eq(env.read("project.task", id, "state"), "in_progress");
        eq(router.dispatch("POST", "/project/task/" + id + "/done", "uid=1", null).status(), 200);
        eq(env.read("project.task", id, "state"), "done");
        eq(router.dispatch("POST", "/project/task/" + id + "/star", "uid=1", null).status(), 200);
        eq(env.read("project.task", id, "is_starred"), Boolean.TRUE);
        eq(router.dispatch("POST", "/project/task/" + id + "/priority",
                "uid=1", "{\"priority\":\"high\"}").status(), 200);
        eq(env.read("project.task", id, "priority"), "high");
        AddonRouter.Result summary = router.dispatch("GET", "/project/board/summary", null, null);
        eq(summary.status(), 200);
        isTrue(jodoo.core.store.Json.object(summary.body()).get("result").toString().contains("by_state"));
    }

    @Test("Given a runtime with the project addon installed and ACL enabled; when I uninstall the project addon and inspect the registry and router; then the Java-defined models, method layers and controller routes are withdrawn atomically")
    public void javaModelsAndRoutesFollowLifecycle() {
        installProject();
        eq(modules.info("project").state(), ModuleState.INSTALLED);
        notNull(mgr.current().model("project.task"));
        eq(router.routes().size(), 27);
        long before = mgr.generation();
        modules.uninstall("project");
        isTrue(mgr.generation() > before);
        eq(modules.info("project").state(), ModuleState.UNINSTALLED);
        isNull(mgr.current().model("project.task"));
        isNull(mgr.current().model("project.project"));
        isTrue(router.routes().isEmpty());
        isTrue(mgr.current().defs().stream().noneMatch(d -> "project".equals(d.module)));
    }

    @Test("Given a runtime with the project addon installed; when I inspect project.task and project.project method declarations; then the state, star, priority and summary methods are present and calling them through Env.invoke updates task records")
    public void methodsPublishedInRegistry() throws Exception {
        installProject();
        Env env = env();
        for (String name : List.of("action_start", "action_done", "action_cancel",
                "action_reset", "action_toggle_star", "action_set_priority", "board_summary"))
            isTrue(hasMethod("project.task", name), name);
        isTrue(hasMethod("project.project", "action_archive_tasks"));
        int id = env.create("project.task", Map.of("name", "Method task", "state", "todo"));
        eq(env.invoke("project.task", List.of(id), "action_start"), Boolean.TRUE);
        eq(env.read("project.task", id, "state"), "in_progress");
        eq(env.invoke("project.task", List.of(id), "action_done"), Boolean.TRUE);
        eq(env.read("project.task", id, "state"), "done");
        eq(env.invoke("project.task", List.of(id), "action_cancel"), Boolean.TRUE);
        eq(env.read("project.task", id, "state"), "cancelled");
        eq(env.invoke("project.task", List.of(id), "action_reset"), Boolean.TRUE);
        eq(env.read("project.task", id, "state"), "todo");
        Map<String, Object> summary = (Map<String, Object>)
                env.invoke("project.task", List.of(), "board_summary");
        isTrue(summary.containsKey("by_state"));
    }

    @Test("Given a runtime with the project addon installed; when I apply action_toggle_star to two tasks and action_set_priority with a parameter; then each task star is evaluated against its own record and the priority parameter is written and project action_archive_tasks archives the project tasks by domain")
    public void expressionsParamsAndCrossModelWrites() throws Exception {
        installProject();
        Env env = env();
        int a = env.create("project.task", Map.of("name", "A", "is_starred", false));
        int b = env.create("project.task", Map.of("name", "B", "is_starred", true));
        eq(env.invoke("project.task", List.of(a, b), "action_toggle_star"), Boolean.TRUE);
        eq(env.read("project.task", a, "is_starred"), Boolean.TRUE);
        eq(env.read("project.task", b, "is_starred"), Boolean.FALSE);
        eq(env.invoke("project.task", List.of(a), "action_set_priority", "high"), Boolean.TRUE);
        eq(env.read("project.task", a, "priority"), "high");
        int project = env.create("project.project", Map.of("name", "Release"));
        env.write("project.task", List.of(a), Map.of("project_id", project));
        eq(env.invoke("project.project", List.of(project), "action_archive_tasks"), Boolean.TRUE);
        eq(env.read("project.task", a, "active"), Boolean.FALSE);
        eq(env.read("project.task", b, "active"), Boolean.TRUE);
    }

    @Test("Given a runtime with the project addon installed; when I inspect the project controller declarations; then the routes cover json and http response types and none, public and user auth and path parameters such as int id are parsed into integer values")
    public void controllerDeclarationsParsed() {
        installProject();
        List<AddonController> routes = AddonPackage.controllers("project");
        isTrue(routes.size() >= 8, "routes=" + routes.size());
        isTrue(routes.stream().allMatch(c -> c.handler != null));
        AddonController ping = routes.stream().filter(c -> c.route.equals("/project/ping")).findFirst().orElse(null);
        notNull(ping);
        eq(ping.auth, "none");
        eq(ping.type, "json");
        eq(ping.methods(), java.util.Set.of("GET"));
        AddonController banner = routes.stream().filter(c -> c.route.equals("/project/board/banner"))
                .findFirst().orElse(null);
        notNull(banner);
        eq(banner.auth, "none");
        eq(banner.type, "http");
        AddonController summary = routes.stream().filter(c -> c.route.equals("/project/board/summary"))
                .findFirst().orElse(null);
        notNull(summary);
        eq(summary.auth, "public");
        AddonController done = routes.stream().filter(c -> c.route.equals("/project/task/<int:id>/done"))
                .findFirst().orElse(null);
        notNull(done);
        eq(done.auth, "user");
        eq(done.match("/project/task/42/done").get("id"), 42);
        isNull(done.match("/project/task/abc/done"));
        eq(router.routes().size(), routes.size());
    }

    @Test("Given a runtime with the project addon installed; when I request /project/ping, /project/board/banner and /project/board/summary; then the none-auth json route returns the project status and the none-auth http route returns plain text and the public route invokes the project.task board_summary model method")
    public void authAndResponseTypes() throws Exception {
        installProject();
        int id = env().create("project.task", Map.of("name", "Summary task", "state", "done"));
        AddonRouter.Result ping = router.dispatch("GET", "/project/ping", null, null);
        eq(ping.status(), 200);
        isTrue(ping.contentType().startsWith("application/json"));
        eq(json(ping).get("result"), Map.of("status", "ok", "addon", "project"));
        eq(json(ping).get("generation"), (int) mgr.generation());
        AddonRouter.Result banner = router.dispatch("GET", "/project/board/banner", null, null);
        eq(banner.status(), 200);
        eq(banner.contentType(), "text/plain; charset=utf-8");
        eq(banner.body(), "project board ready");
        AddonRouter.Result summary = router.dispatch("GET", "/project/board/summary", null, null);
        eq(summary.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) json(summary).get("result");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) result.get("by_state");
        eq(groups.size(), 1);
        eq(groups.get(0).get("state"), "done");
        eq(groups.get(0).get("__count"), 1);
        isTrue(id > 0);
    }

    @Test("Given a runtime with the project addon installed; when I post start, done, star and priority requests for a task; then the task state, star flag and priority are updated by the addon methods and each response carries the current generation and route")
    public void pathAndBodyTemplatesInvokeMethods() throws Exception {
        installProject();
        Env env = env();
        int id = env.create("project.task", Map.of("name", "Controller task", "state", "todo"));
        AddonRouter.Result start = router.dispatch("POST", "/project/task/" + id + "/start",
                "uid=1", null);
        eq(start.status(), 200);
        eq(json(start).get("result"), Boolean.TRUE);
        eq(json(start).get("route"), "/project/task/<int:id>/start");
        eq(json(start).get("generation"), (int) mgr.generation());
        eq(env.read("project.task", id, "state"), "in_progress");
        eq(router.dispatch("POST", "/project/task/" + id + "/done", "uid=1", null).status(), 200);
        eq(env.read("project.task", id, "state"), "done");
        eq(router.dispatch("POST", "/project/task/" + id + "/star", "uid=1", null).status(), 200);
        eq(env.read("project.task", id, "is_starred"), Boolean.TRUE);
        AddonRouter.Result priority = router.dispatch("POST", "/project/task/" + id + "/priority",
                "uid=1", "{\"priority\":\"high\"}");
        eq(priority.status(), 200);
        eq(env.read("project.task", id, "priority"), "high");
    }

    @Test("Given a runtime with the project addon installed; when I call a user-auth route without uid, with a disallowed method or an unknown path; then authentication, method and not-found errors are returned and uninstalling the project addon withdraws every controller route")
    public void guardsAndUninstall() throws Exception {
        installProject();
        int id = env().create("project.task", Map.of("name", "Guarded"));
        String path = "/project/task/" + id + "/done";
        AddonRouter.Result anonymous = router.dispatch("POST", path, null, null);
        eq(anonymous.status(), 400);
        eq(json(anonymous).get("error"), "authentication required");
        AddonRouter.Result wrongMethod = router.dispatch("GET", path, "uid=1", null);
        eq(wrongMethod.status(), 405);
        isNull(router.dispatch("GET", "/project/unknown", null, null));
        isTrue(router.routes().size() >= 8);
        modules.uninstall("project");
        eq(modules.info("project").state(), ModuleState.UNINSTALLED);
        isTrue(router.routes().isEmpty());
        isNull(router.dispatch("POST", path, "uid=1", null));
        eq(router.dispatch("GET", "/project/ping", null, null), null);
    }

    @Test("Given a runtime with the project addon installed and ACL enabled; when a user without write rights on project.task calls a controller route; then the request is refused with access denied and granting write rights allows the same model method to succeed")
    public void controllerRespectsAcl() throws Exception {
        installProject();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).metaModel().sync();
        int id = env().create("project.task", Map.of("name", "ACL task", "state", "todo"));
        String path = "/project/task/" + id + "/done";
        int modelId = BddSupport.modelId(env(), "project.task");
        Map<String, Object> readOnly = new LinkedHashMap<>();
        readOnly.put("name", "task read only");
        readOnly.put("model_id", modelId);
        readOnly.put("active", true);
        readOnly.put("perm_read", true);
        int accessId = env().create(AclDefs.IR_MODEL_ACCESS, readOnly);
        AddonRouter.Result denied = router.dispatch("POST", path, "uid=2", null);
        eq(denied.status(), 403);
        isTrue(String.valueOf(json(denied).get("error")).contains("write"));
        eq(env().read("project.task", id, "state"), "todo");
        env().write(AclDefs.IR_MODEL_ACCESS, List.of(accessId), Map.of("perm_write", true));
        AddonRouter.Result allowed = router.dispatch("POST", path, "uid=2", null);
        eq(allowed.status(), 200);
        eq(env().read("project.task", id, "state"), "done");
    }

    @Test("Given the web client shell and the arch-driven kanban view; when I inspect the shell and the view stack; then the client exposes a controller helper with caller uid and kanban cards dispatch the arch object buttons through the dataset")
    public void clientControllerHelper() {
        String shell = WebBackend.js();
        isTrue(shell.contains("function controller(method, path, body)"));
        isTrue(shell.contains("window.jodoo = {"));
        isTrue(shell.contains("dataset, controller,"));
        isTrue(AddonPackage.text("web", "static/sdk/rpc.js").contains("encodeURIComponent(this.uid)"));
        String kanban = AddonPackage.text("web", "static/runtime/kanban-view.js");
        isTrue(kanban.contains("this.visibleButtons(\"kanban\", this.recordFor(r))")
                && kanban.contains("this.buttonDescriptor(b, r.id)"));
        isTrue(kanban.contains("invokeObjectButton(target, [])"));
        String view = AddonPackage.text("web", "static/runtime/view.js");
        isTrue(view.contains("this.dataset.callKw(this.model, name, [ids]"));
    }

    @Test("Given a runtime with the project addon installed; when I inspect the addon code declaration and the project.task method chain; then the project addon Java implementation is loaded from the classpath and the Java method layers are attributed to the project module")
    public void codeClassesLoadedAndAttributed() {
        installProject();
        List<AddonCode> code = AddonPackage.code("project");
        eq(code.size(), 3);
        isTrue(code.stream().allMatch(c -> "project".equals(c.addon())));
        eq(ProjectDefs.defs().size(), 8);
        eq(ProjectDefs.defs().stream().mapToInt(d -> d.methods.size()).sum(), 63);
        eq(AddonPackage.codeServerActions("project").size(), 1);
        isTrue(mgr.current().serverActions.containsKey("project.archive_done"));
        for (String name : List.of("action_done", "action_postpone", "action_escalate_overdue")) {
            isTrue(mgr.current().defs().stream()
                    .anyMatch(d -> "project".equals(d.module) && "project.task".equals(d.target())
                            && d.methods.containsKey(name)), name);
        }
    }

    @Test("Given a runtime with the project addon installed; when I call action_done on a cancelled task and on an active task; then the Java method rejects the cancelled task and the active task is completed by the Java write")
    public void javaOverrideDelegatesWithSuper() throws Exception {
        installProject();
        Env env = env();
        int cancelled = env.create("project.task", Map.of("name", "Cancelled", "state", "cancelled"));
        try {
            env.invoke("project.task", List.of(cancelled), "action_done");
            throw new AssertionError("expected cancelled task guard");
        } catch (IllegalArgumentException e) {
            eq(e.getMessage(), "cancelled task cannot be completed");
        }
        eq(env.read("project.task", cancelled, "state"), "cancelled");
        int active = env.create("project.task", Map.of("name", "Active", "state", "todo"));
        eq(env.invoke("project.task", List.of(active), "action_done"), Boolean.TRUE);
        eq(env.read("project.task", active, "state"), "done");
    }

    @Test("Given a runtime with the project addon installed; when I call action_postpone with valid and invalid day counts; then the due date is advanced by the requested number of days and out-of-range or missing day counts are rejected")
    public void javaMethodComputesDatesAndValidates() throws Exception {
        installProject();
        Env env = env();
        int id = env.create("project.task", Map.of("name", "Due", "due_date", "2026-01-10"));
        eq(env.invoke("project.task", List.of(id), "action_postpone", 5), "2026-01-15");
        eq(env.read("project.task", id, "due_date"), "2026-01-15");
        for (Object bad : new Object[]{null, 0, -1, 366, "many"}) {
            try {
                env.invoke("project.task", List.of(id), "action_postpone", bad);
                throw new AssertionError("expected invalid days rejection for " + bad);
            } catch (IllegalArgumentException expected) {
                isTrue(expected.getMessage().contains("days"));
            }
        }
        eq(env.read("project.task", id, "due_date"), "2026-01-15");
        int noDue = env.create("project.task", Map.of("name", "No due"));
        String moved = (String) env.invoke("project.task", List.of(noDue), "action_postpone", 3);
        eq(env.read("project.task", noDue, "due_date"), moved);
    }

    @Test("Given a runtime with the project addon installed and overdue tasks of mixed priority; when I call action_escalate_overdue; then only active overdue non-high tasks are raised to high priority and the number of updated tasks is returned")
    public void javaMethodComputesDomainAndWrites() throws Exception {
        installProject();
        Env env = env();
        int overdue = env.create("project.task", Map.of("name", "Overdue",
                "due_date", "2020-01-01", "state", "todo", "priority", "normal"));
        int alreadyHigh = env.create("project.task", Map.of("name", "High",
                "due_date", "2020-01-01", "state", "in_progress", "priority", "high"));
        int cancelled = env.create("project.task", Map.of("name", "Cancelled",
                "due_date", "2020-01-01", "state", "cancelled", "priority", "low"));
        int inactive = env.create("project.task", Map.of("name", "Inactive",
                "due_date", "2020-01-01", "state", "todo", "priority", "low", "active", false));
        int future = env.create("project.task", Map.of("name", "Future",
                "due_date", "2999-01-01", "state", "todo", "priority", "low"));
        eq(env.invoke("project.task", List.of(), "action_escalate_overdue"), 1);
        eq(env.read("project.task", overdue, "priority"), "high");
        eq(env.read("project.task", alreadyHigh, "priority"), "high");
        eq(env.read("project.task", cancelled, "priority"), "low");
        eq(env.read("project.task", inactive, "priority"), "low");
        eq(env.read("project.task", future, "priority"), "low");
        eq(env.invoke("project.task", List.of(), "action_escalate_overdue"), 0);
    }

    @Test("Given a runtime with the project addon installed; when I inspect the code-defined controller routes; then the none-auth info route, user-auth postpone route and escalate route are present and uninstalling the project addon withdraws every code-defined route")
    public void codeControllersFollowLifecycle() {
        installProject();
        List<AddonController> codeRoutes = AddonPackage.codeControllers("project");
        eq(codeRoutes.size(), 27);
        isTrue(codeRoutes.stream().allMatch(c -> c.handler != null));
        isTrue(codeRoutes.stream().anyMatch(c -> "/project/code/info".equals(c.route)
                && "none".equals(c.auth) && c.methods().contains("GET")));
        isTrue(codeRoutes.stream().anyMatch(c -> "/project/task/<int:id>/postpone".equals(c.route)
                && "user".equals(c.auth) && c.methods().contains("POST")));
        isTrue(codeRoutes.stream().anyMatch(c -> "/project/task/escalate_overdue".equals(c.route)));
        eq(router.routes().size(), 27);
        eq(json(router.dispatch("GET", "/project/code/info", null, null)).get("result"),
                Map.of("addon", "project", "engine", "java"));
        modules.uninstall("project");
        eq(modules.info("project").state(), ModuleState.UNINSTALLED);
        isTrue(router.routes().isEmpty());
        isNull(router.dispatch("GET", "/project/code/info", null, null));
    }

    @Test("Given a runtime with the project addon installed; when I post to the code-defined postpone and escalate routes; then the path id, request body days and caller uid reach the Java handler and the query days fallback, authentication and method guards are enforced")
    public void javaControllerBindsRequestAndInvokesMethods() throws Exception {
        installProject();
        int id = env().create("project.task", Map.of("name", "Controller due",
                "due_date", "2026-03-01", "state", "todo", "priority", "normal"));
        String path = "/project/task/" + id + "/postpone";
        AddonRouter.Result body = router.dispatch("POST", path, "uid=1", "{\"days\":4}");
        eq(body.status(), 200);
        eq(json(body).get("result"), "2026-03-05");
        eq(json(body).get("route"), "/project/task/<int:id>/postpone");
        eq(json(body).get("generation"), (int) mgr.generation());
        eq(env().read("project.task", id, "due_date"), "2026-03-05");
        AddonRouter.Result query = router.dispatch("POST", path, "uid=1&days=2", null);
        eq(query.status(), 200);
        eq(json(query).get("result"), "2026-03-07");
        AddonRouter.Result invalid = router.dispatch("POST", path, "uid=1", "{\"days\":999}");
        eq(invalid.status(), 400);
        isTrue(String.valueOf(json(invalid).get("error")).contains("days"));
        eq(router.dispatch("POST", path, null, "{\"days\":2}").status(), 400);
        eq(router.dispatch("GET", path, "uid=1", null).status(), 405);
        AddonRouter.Result escalate = router.dispatch("POST", "/project/task/escalate_overdue",
                "uid=1", null);
        eq(escalate.status(), 200);
        eq(json(escalate).get("result"), 1);
        eq(env().read("project.task", id, "priority"), "high");
    }

    @Test("Given a runtime with the project addon installed and ACL enabled; when a user without write rights on project.task calls a code-defined method and controller; then the Java method and the Java controller are refused with access denied and granting write rights allows both to succeed")
    public void javaLogicRespectsAcl() throws Exception {
        installProject();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).metaModel().sync();
        int id = env().create("project.task", Map.of("name", "ACL", "state", "todo"));
        int modelId = BddSupport.modelId(env(), "project.task");
        Map<String, Object> readOnly = new LinkedHashMap<>();
        readOnly.put("name", "task read only");
        readOnly.put("model_id", modelId);
        readOnly.put("active", true);
        readOnly.put("perm_read", true);
        int accessId = env().create(AclDefs.IR_MODEL_ACCESS, readOnly);
        Env user = new Env(mgr.current(), store, 2, acl);
        try {
            user.invoke("project.task", List.of(id), "action_postpone", 2);
            throw new AssertionError("expected access denial");
        } catch (jodoo.core.orm.AccessError e) {
            isTrue(e.getMessage().contains("write"));
        }
        AddonRouter.Result denied = router.dispatch("POST", "/project/task/" + id + "/postpone",
                "uid=2", "{\"days\":2}");
        eq(denied.status(), 403);
        isTrue(String.valueOf(json(denied).get("error")).contains("write"));
        env().write(AclDefs.IR_MODEL_ACCESS, List.of(accessId), Map.of("perm_write", true));
        AddonRouter.Result allowed = router.dispatch("POST", "/project/task/" + id + "/postpone",
                "uid=2", "{\"days\":2}");
        eq(allowed.status(), 200);
        eq(env().read("project.task", id, "state"), "todo");
    }

    @Test("Given a runtime with the project addon installed; when I inspect the project.task method chain for create, write, unlink and search_read; then each CRUD method has a Java layer attributed to the project module and calling the CRUD methods delegates through the base ORM layer")
    public void crudLayersJoinMethodChain() throws Exception {
        installProject();
        for (String method : List.of("create", "write", "unlink", "search_read")) {
            isTrue(mgr.current().model("project.task").methodChain(method).contains("project"), method);
            isTrue(CrudMethods.overridden(mgr.current().model("project.task"), method), method);
        }
        int id = (int) env().invoke("project.task", List.of(), "create", Map.of("name", "  Chain  "));
        eq(env().read("project.task", id, "name"), "Chain");
        eq(env().invoke("project.task", List.of(id), "write", List.of(id),
                Map.of("name", "  Chained  ")), Boolean.TRUE);
        eq(env().read("project.task", id, "name"), "Chained");
        eq(env().invoke("project.task", List.of(id), "unlink", List.of(id)), Boolean.TRUE);
        isNull(env().store.get("project.task", id));
        List<?> rows = (List<?>) env().invoke("project.task", List.of(), "search_read",
                List.of(), List.of("name"), Map.of());
        eq(rows.size(), 0);
    }

    @Test("Given a runtime with the project addon installed; when I create a project.task through the web dataset call_kw endpoint with padded and blank names; then the stored name is trimmed and the blank name is rejected and the new record id is returned")
    public void createOverrideNormalizesNames() {
        installProject();
        WebApp.Response created = callKw("project.task", "create",
                "[{\"name\":\"  Write docs  \",\"state\":\"todo\",\"priority\":\"high\"}]");
        eq(created.status(), 200);
        int id = ((Number) json(created).get("result")).intValue();
        isTrue(id > 0);
        eq(env().read("project.task", id, "name"), "Write docs");
        eq(env().read("project.task", id, "priority"), "high");
        WebApp.Response blank = callKw("project.task", "create", "[{\"name\":\"   \"}]");
        eq(blank.status(), 400);
        isTrue(String.valueOf(json(blank).get("error")).contains("task name is required"));
    }

    @Test("Given a runtime with the project addon installed and a task record; when I write a padded name and then a blank name through /web/dataset/call_kw; then the padded name is stored trimmed and the blank name is rejected and the original name remains unchanged after the failed write")
    public void writeOverrideNormalizesNames() throws Exception {
        installProject();
        int id = createTask("Original");
        WebApp.Response ok = callKw("project.task", "write",
                "[[" + id + "],{\"name\":\"  Renamed  \"}]");
        eq(ok.status(), 200);
        eq(json(ok).get("result"), true);
        eq(env().read("project.task", id, "name"), "Renamed");
        WebApp.Response blank = callKw("project.task", "write",
                "[[" + id + "],{\"name\":\"  \"}]");
        eq(blank.status(), 400);
        isTrue(String.valueOf(json(blank).get("error")).contains("task name is required"));
        eq(env().read("project.task", id, "name"), "Renamed");
    }

    @Test("Given a runtime with the project addon installed and a plain task and a starred task; when I unlink both tasks through /web/dataset/call_kw; then the request is rejected and both tasks still exist and unlinking only the plain task succeeds")
    public void unlinkOverrideProtectsStarred() throws Exception {
        installProject();
        int plain = createTask("Plain");
        int starred = env().create("project.task", Map.of("name", "Starred", "is_starred", true));
        WebApp.Response denied = callKw("project.task", "unlink",
                "[[" + plain + "," + starred + "]]");
        eq(denied.status(), 400);
        isTrue(String.valueOf(json(denied).get("error")).contains("starred task cannot be deleted"));
        notNull(env().store.get("project.task", plain));
        notNull(env().store.get("project.task", starred));
        WebApp.Response ok = callKw("project.task", "unlink", "[[" + plain + "]]");
        eq(ok.status(), 200);
        isNull(env().store.get("project.task", plain));
        notNull(env().store.get("project.task", starred));
    }

    @Test("Given a runtime with the project addon installed and tasks with different sequence values; when I read tasks through /web/dataset/search_read without and with an explicit sort; then the default order follows sequence and id and an explicit sort overrides the addon default")
    public void searchReadOverrideAppliesDefaultOrder() throws Exception {
        installProject();
        int late = env().create("project.task", Map.of("name", "Late", "sequence", 30));
        int early = env().create("project.task", Map.of("name", "Early", "sequence", 5));
        WebApp.Response def = app.handle("GET", "/web/dataset/search_read",
                "model=project.task&fields=name,sequence");
        eq(def.status(), 200);
        List<?> rows = (List<?>) json(def).get("records");
        eq(rows.size(), 2);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "Early");
        eq(((Map<?, ?>) rows.get(1)).get("name"), "Late");
        WebApp.Response sorted = app.handle("GET", "/web/dataset/search_read",
                "model=project.task&fields=name,sequence&sort=id");
        eq(sorted.status(), 200);
        List<?> byId = (List<?>) json(sorted).get("records");
        eq(((Map<?, ?>) byId.get(0)).get("name"), "Late");
        isTrue(late > 0 && early > 0);
    }

    @Test("Given a runtime with the project addon installed; when I call create, write and search_read through /jsonrpc; then the addon normalization is applied on every path")
    public void jsonRpcUsesCrudOverrides() {
        installProject();
        RpcServer.Reply created = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{\"model\":\"project.task\","
                        + "\"method\":\"create\",\"args\":[{\"name\":\"  RPC task  \"}]}}");
        eq(created.status(), 200);
        int id = ((Number) Json.object(created.json()).get("result")).intValue();
        eq(env().read("project.task", id, "name"), "RPC task");
        RpcServer.Reply written = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{\"model\":\"project.task\","
                        + "\"method\":\"write\",\"args\":[[" + id + "],{\"name\":\"  RPC renamed  \"}]}}");
        eq(written.status(), 200);
        eq(env().read("project.task", id, "name"), "RPC renamed");
        RpcServer.Reply read = rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{\"model\":\"project.task\","
                        + "\"method\":\"search_read\",\"args\":[[]]}}");
        eq(read.status(), 200);
        List<?> rows = (List<?>) Json.object(read.json()).get("result");
        eq(rows.size(), 1);
        eq(((Map<?, ?>) rows.get(0)).get("name"), "RPC renamed");
    }

    @Test("Given a runtime with the project addon installed; when I load the project.task form, list and kanban views and call a button method; then every view arch declares object buttons bound to project.task methods and calling action_mark_high through /web/dataset/call_kw sets the priority to high")
    public void viewObjectButtonsCallDeclaredMethods() throws Exception {
        installProject();
        int id = createTask("Button task");
        WebApp.Response views = app.handle("GET", "/web/dataset/load_views",
                "model=project.task&views=form,list,kanban");
        eq(views.status(), 200);
        Map<?, ?> descriptors = (Map<?, ?>) json(views).get("views");
        for (String type : List.of("form", "list", "kanban")) {
            String arch = String.valueOf(((Map<?, ?>) descriptors.get(type)).get("arch"));
            isTrue(arch.contains("type=\"object\""), type);
            isTrue(arch.contains("name=\"action_"), type);
        }
        String form = String.valueOf(((Map<?, ?>) descriptors.get("form")).get("arch"));
        isTrue(form.contains("name=\"action_mark_high\""));
        isTrue(form.contains("name=\"action_archive\""));
        isTrue(WebBackend.js().contains("callKw")
                && app.handle("GET", "/web/runtime/view.js", null).body().contains("data-object-button"));
        WebApp.Response called = callKw("project.task", "action_mark_high", "[[" + id + "]]");
        eq(called.status(), 200);
        eq(env().read("project.task", id, "priority"), "high");
        WebApp.Response archive = callKw("project.task", "action_archive", "[[" + id + "]]");
        eq(archive.status(), 200);
        eq(env().read("project.task", id, "active"), false);
    }

    @Test("Given a runtime with the project addon installed and ACL enabled; when a restricted user calls an overridden write method and I uninstall the project addon; then the restricted write is refused with access denied and after uninstall the CRUD layers and view buttons are withdrawn and base ORM dispatch is restored")
    public void aclAndUninstallBoundary() throws Exception {
        installProject();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).metaModel().sync();
        int id = createTask("Guarded");
        int modelId = BddSupport.modelId(env(), "project.task");
        Map<String, Object> readOnly = new LinkedHashMap<>();
        readOnly.put("name", "task read only");
        readOnly.put("model_id", modelId);
        readOnly.put("active", true);
        readOnly.put("perm_read", true);
        env().create(AclDefs.IR_MODEL_ACCESS, readOnly);
        String body = "{\"model\":\"project.task\",\"method\":\"write\","
                + "\"args\":[[" + id + "],{\"name\":\"  Denied  \"}],\"kwargs\":{},\"uid\":2}";
        WebApp.Response denied = app.handle("POST", "/web/dataset/call_kw", null, body);
        eq(denied.status(), 403);
        isTrue(String.valueOf(json(denied).get("error")).contains("write"));
        eq(env().read("project.task", id, "name"), "Guarded");

        modules.uninstall("project");
        eq(modules.info("project").state(), ModuleState.UNINSTALLED);
        isNull(mgr.current().model("project.task"));
        WebApp.Response after = app.handle("POST", "/web/dataset/call_kw", null, body);
        eq(after.status(), 400);
        isTrue(String.valueOf(json(after).get("error")).contains("unknown model"));
        WebApp.Response plain = app.handle("POST", "/web/dataset/call_kw", null,
                "{\"model\":\"ir.ui.view\",\"method\":\"create\","
                        + "\"args\":[{\"name\":\"  Untrimmed  \",\"model\":\"res.partner\","
                        + "\"type\":\"form\",\"arch\":\"<form/>\"}],\"kwargs\":{}}");
        eq(plain.status(), 200);
        int viewId = ((Number) json(plain).get("result")).intValue();
        eq(env().read("ir.ui.view", viewId, "name"), "  Untrimmed  ");
    }

    @Test("Given a full res-enabled runtime with web installed; when I register the discovered addon packages; then the project manifest carries code class names but no loaded hooks and project.task and the project controller routes are absent until I enable and disable the project addon")
    public void compiledCodeResolvesOnEnable() {
        for (String name : AddonPackage.discover()) {
            try { modules.manifest(name); }
            catch (IllegalArgumentException notRegistered) {
                modules.register(AddonPackage.manifest(name));
            }
        }
        ModuleManifest manifest = AddonPackage.manifest("project");
        isTrue(manifest.hooks.isEmpty(), "compiled hooks must stay unresolved until activation");
        eq(manifest.codeClasses, List.of("jodoo.addons.project.models.ProjectModels",
                "jodoo.addons.project.controllers.ProjectControllers",
                "jodoo.addons.project.actions.ProjectServerActions"));
        isTrue(modules.installed().stream().noneMatch("project"::equals));
        isTrue(mgr.current().model("project.task") == null);
        isTrue(router.routes().stream().noneMatch(c -> "project".equals(c.addon)));
        modules.install("project");
        notNull(mgr.current().model("project.task"));
        isTrue(router.routes().stream().anyMatch(c -> "/project/ping".equals(c.route)));
        modules.uninstall("project");
        isTrue(mgr.current().model("project.task") == null);
        isTrue(router.routes().stream().noneMatch(c -> "project".equals(c.addon)));
    }

    @Test("Given a runtime with the project addon installed; when I inspect the project addon directory structure; then the manifest, README, description, icon, models, controllers, views, data, security, i18n and static description are present and every Java model and controller implementation is compiled from its standard directory")
    public void odooPhysicalLayout() {
        installProject();
        for (String path : List.of("manifest.toml", "README.rst", "DESCRIPTION.rst",
                "icons/icon.png", "models/ProjectModels.java", "controllers/ProjectControllers.java",
                "actions/ProjectServerActions.java",
                "views/project_views.xml", "data/project_demo.xml", "data/project_server_actions.xml",
                "security/ir.model.access.csv", "security/project_security.xml",
                "i18n/project.pot", "static/description/index.html",
                "static/src/js/project_board.js", "static/src/css/project_board.css",
                "static/src/js/project_gantt.js", "static/src/css/project_gantt.css"))
            isTrue(Files.isRegularFile(Path.of("addons/project", path)), path);
        List<String> classes = AddonPackage.code("project").stream()
                .map(c -> c.getClass().getName()).toList();
        eq(classes, List.of("jodoo.addons.project.models.ProjectModels",
                "jodoo.addons.project.controllers.ProjectControllers",
                "jodoo.addons.project.actions.ProjectServerActions"));
        eq(AddonPackage.manifest("project").models.size(), 0);
        eq(ProjectDefs.defs().size(), 8);
        eq(AddonPackage.codeServerActions("project").size(), 1);
    }

    @Test("Given a runtime with the project addon installed; when I inspect the project XML data sources; then views, actions and menus are loaded from views/project_views.xml and demo records are kept separately in data/project_demo.xml without affecting installed data")
    public void xmlDirectoriesSeparated() throws Exception {
        installProject();
        List<DataRow> views = AddonPackage.parseXmlData(
                AddonPackage.ROOT + "project/", "views/project_views.xml", "project");
        isTrue(views.size() >= 10, "views=" + views.size());
        isTrue(views.stream().anyMatch(r -> "ir.ui.view".equals(r.model())));
        isTrue(views.stream().anyMatch(r -> "ir.actions.act_window".equals(r.model())));
        isTrue(views.stream().anyMatch(r -> "ir.ui.menu".equals(r.model())));
        List<DataRow> demo = AddonPackage.parseXmlData(
                AddonPackage.ROOT + "project/", "data/project_demo.xml", "project");
        isTrue(demo.size() >= 6, "demo=" + demo.size());
        isTrue(demo.stream().allMatch(r -> Set.of("project.task", "project.project",
                "project.service", "project.resource", "project.assignment").contains(r.model())));
        eq(env().searchCount("project.task", Query.of()), 0);
    }

    @Test("Given a runtime with the project addon installed; when I inspect the security CSV, translation template, icon and description page; then the model access rows declare Odoo standard columns and boolean permissions and the i18n template is discovered and the icon and description page are served from the addon package")
    public void securityTranslationsAndDescription() {
        installProject();
        List<AddonPackage.AccessRow> rows = AddonPackage.accessCsv("project");
        eq(rows.size(), 8);
        AddonPackage.AccessRow task = rows.stream()
                .filter(r -> "access_project_task".equals(r.id())).findFirst().orElse(null);
        notNull(task);
        eq(task.modelRef(), "project.model_project_task");
        isTrue(task.permRead());
        isTrue(!task.permWrite() && !task.permCreate() && !task.permUnlink());
        eq(AddonPackage.translations("project"), List.of("i18n/project.pot"));
        WebApp.Response icon = app.handle("GET", "/web/addons/project/icons/icon.png", null);
        eq(icon.status(), 200);
        isTrue(icon.contentType().startsWith("image/png"));
        WebApp.Response desc = app.handle("GET", "/web/addons/project/static/description/index.html", null);
        eq(desc.status(), 200);
        isTrue(desc.contentType().startsWith("text/html"));
        isTrue(desc.body().contains("Project Management")
                && desc.body().contains("项目管理")
                && desc.body().contains("Service Resources"));
        isTrue(desc.body().contains("--accent:#71639E") && !desc.body().contains("#714B67")
                && !desc.body().contains("#2f6fed"),
                "description page must use the Odoo community blue-purple palette");
        eq(app.handle("GET", "/web/addons/project/manifest.toml", null).status(), 404);
        eq(app.handle("GET", "/web/addons/project/security/ir.model.access.csv", null).status(), 404);
    }
}
