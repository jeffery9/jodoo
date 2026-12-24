package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.test.TestSuite;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Odoo ir.ui.view / ir.ui.menu / ir.actions* infrastructure models and services. */
public class IrModelTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    @Before
    public void setup() {
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)); // projects base declarations into ir.model*
        env = new Env(mgr.current(), store);
    }

    @After
    public void teardown() { env = null; }

    private int partner(String name) throws Exception {
        return env.create("res.partner", Map.of("name", name));
    }

    private int view(String name, String model, String type, String arch) throws Exception {
        return view(name, model, type, arch, 16, null, "primary", true);
    }

    private int view(String name, String model, String type, String arch, int priority,
                     Integer inheritId, String mode, boolean active) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("model", model);
        vals.put("type", type);
        vals.put("arch", arch);
        vals.put("priority", priority);
        vals.put("mode", mode);
        vals.put("active", active);
        if (inheritId != null) vals.put("inherit_id", inheritId);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW, vals);
    }

    private int menu(String name, Integer parentId, String action) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (parentId != null) vals.put("parent_id", parentId);
        if (action != null) vals.put("action", action);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_MENU, vals);
    }

    private int actWindow(String name, String resModel, String viewMode) throws Exception {
        return actWindow(name, resModel, viewMode, null);
    }

    private int actWindow(String name, String resModel, String viewMode, Integer viewId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("res_model", resModel);
        vals.put("view_mode", viewMode);
        if (viewId != null) vals.put("view_id", viewId);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW, vals);
    }

    private int binding(int actId, int viewId, String mode, int sequence) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW,
                Map.of("act_window_id", actId, "view_id", viewId,
                        "view_mode", mode, "sequence", sequence));
    }

    private static String rpc(HttpClient http, String base, String path, String body) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(new URI(base + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        eq(res.statusCode(), 200);
        return res.body();
    }

    // --- model declarations ---

    @Test("ir.ui.view, ir.ui.menu and ir.actions* are registered with Odoo field shapes")
    public void irModelFamilyShape() {
        for (String name : IrDefs.names()) notNull(mgr.current().model(name), name);
        isTrue(IrDefs.isIrModel(IrDefs.IR_UI_VIEW));
        isFalse(IrDefs.isIrModel("res.partner"));
        eq(env.reg.model(IrDefs.IR_UI_VIEW).fields.get("priority").defaultValue, 16);
        eq(env.reg.model(IrDefs.IR_UI_VIEW).fields.get("mode").defaultValue, "extension");
        eq(env.reg.model(IrDefs.IR_UI_MENU).fields.get("action").type, FieldType.REFERENCE);
        eq(env.reg.model(IrDefs.IR_ACTIONS_ACT_WINDOW).fields.get("type").defaultValue,
                "ir.actions.act_window");
        eq(env.reg.model(IrDefs.IR_ACTIONS_ACT_WINDOW).fields.get("limit").defaultValue, 80);
        eq(env.reg.model(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW).fields.get("act_window_id").ondelete.name(),
                "CASCADE");
    }

    @Test("ir.ui.view, ir.ui.menu and ir.actions* are projected into ir.model meta rows")
    public void metaProjectionContainsIrModels() {
        for (String name : IrDefs.names()) {
            boolean found = false;
            for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
                if (name.equals(row.get("model"))) found = true;
            isTrue(found, "missing ir.model row for " + name);
        }
    }

    // --- ir.ui.view ---

    @Test("defaultView picks the lowest priority active primary view")
    public void defaultViewPriority() throws Exception {
        view("V1", "res.partner", "form", "<form><sheet><field name='name'/></sheet></form>", 16,
                null, "primary", true);
        int v2 = view("V2", "res.partner", "form", "<form><sheet><field name='email'/></sheet></form>",
                8, null, "primary", true);
        view("V3", "res.partner", "form", "<form><sheet/></form>", 4, null, "primary", false);
        eq(ViewService.defaultView(env, "res.partner", "form"), v2);
        eq(ViewService.getView(env, "res.partner", "form", null).get("id"), v2);
        eq(ViewService.defaultView(env, "res.partner", "list"), 0);
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.getView(env, "res.partner", "list", null))
                .getMessage().contains("no default view"));
    }

    @Test("xpath inside and after specs compose the combined arch in priority order")
    public void viewInheritanceInsideAndAfter() throws Exception {
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = view("V2", "res.partner", "form", null, 8, v1, "extension", true);
        // write extension arch via validated write
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        int v3 = view("V3", "res.partner", "form", null, 4, v1, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v3), Map.of("arch",
                "<xpath expr='//field[@name=\"name\"]' position='after'><field name='vip'/></xpath>"));
        String arch = ViewService.combinedArch(env, v1);
        isTrue(arch.indexOf("name") < arch.indexOf("vip"), arch);
        isTrue(arch.indexOf("vip") < arch.indexOf("email"), arch);
        isTrue(ViewService.getView(env, "res.partner", "form", v1).get("arch").toString().contains("email"));
    }

    @Test("xpath attributes and replace specs modify the inherited arch")
    public void viewInheritanceAttributesAndReplace() throws Exception {
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = view("V2", "res.partner", "form", null, 8, v1, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//form' position='attributes'>"
                        + "<attribute name='class' value='o_view'/></xpath>"));
        int v3 = view("V3", "res.partner", "form", null, 16, v1, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v3), Map.of("arch",
                "<xpath expr='//sheet' position='replace'><group><field name='email'/></group></xpath>"));
        String arch = ViewService.combinedArch(env, v1);
        isTrue(arch.contains("class=\"o_view\""), arch);
        isFalse(arch.contains("<sheet"), arch);
        isTrue(arch.contains("<group"), arch);
    }

    @Test("nested extension views apply from root level down to deeper children")
    public void nestedViewInheritanceOrder() throws Exception {
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = view("V2", "res.partner", "form", null, 8, v1, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        int v3 = view("V3", "res.partner", "form", null, 8, v2, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v3), Map.of("arch",
                "<xpath expr='//field[@name=\"email\"]' position='after'>"
                        + "<field name='vip'/></xpath>"));
        String arch = ViewService.combinedArch(env, v1);
        isTrue(arch.indexOf("name") < arch.indexOf("email"), arch);
        isTrue(arch.indexOf("email") < arch.indexOf("vip"), arch);
    }

    @Test("inactive extension views are excluded from the combined arch")
    public void inactiveExtensionExcluded() throws Exception {
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = view("V2", "res.partner", "form", null, 8, v1, "extension", false);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        String arch = ViewService.combinedArch(env, v1);
        isTrue(arch.contains("name"), arch);
        isFalse(arch.contains("email"), arch);
    }

    @Test("primary mode extension produces its own combined arch")
    public void primaryModeExtension() throws Exception {
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>", 16, null, "primary", true);
        int v2 = view("V2", "res.partner", "form", null, 16, v1, "primary", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        String arch = ViewService.combinedArch(env, v2);
        isTrue(arch.contains("name") && arch.contains("email"), arch);
        isFalse(ViewService.combinedArch(env, v1).contains("email"));
    }

    @Test("malformed arch, wrong root tag, duplicate id and unknown xpath are rejected")
    public void archValidation() throws Exception {
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.validateArch("<form><sheet>", "form", false))
                .getMessage().contains("arch"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.validateArch("<kanban><field name='name'/></kanban>", "form", false))
                .getMessage().contains("root"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.validateArch(
                        "<form><field name='name' id='x'/><field name='email' id='x'/></form>",
                        "form", false)).getMessage().contains("duplicate"));
        int v1 = view("V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = view("V2", "res.partner", "form", null, 16, v1, "extension", true);
        IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(v2), Map.of("arch",
                "<xpath expr='//missing' position='inside'><field name='email'/></xpath>"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.combinedArch(env, v1)).getMessage().contains("locator"));
    }

    @Test("inheritance cycles and non-spec extension archs are rejected")
    public void inheritanceValidation() throws Exception {
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ViewService.validateArch("<form><sheet/></form>", "form", true))
                .getMessage().contains("spec"));
        Map<String, Object> self = new LinkedHashMap<>();
        self.put("name", "Self");
        self.put("type", "form");
        self.put("arch", "<xpath expr='//sheet' position='inside'><field name='name'/></xpath>");
        Throwable err = throwsOf(IllegalArgumentException.class, () -> {
            int id = IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW, self);
            self.put("inherit_id", id);
            IrAdmin.validateAndWrite(env, IrDefs.IR_UI_VIEW, List.of(id), self);
        });
        isTrue(err.getMessage().contains("cyclic"), err.getMessage());
    }

    @Test("get_view includes the xmlid of a registered view")
    public void viewXmlId() throws Exception {
        int v1 = view("V1", "res.partner", "form", "<form><sheet><field name='name'/></sheet></form>");
        XmlIds.register(env, "base.view_partner_form", IrDefs.IR_UI_VIEW, v1, false);
        eq(ViewService.getView(env, "res.partner", "form", v1).get("xmlid"), "base.view_partner_form");
    }

    // --- ir.ui.menu ---

    @Test("complete_name computes the recursive ancestor path")
    public void menuCompleteName() throws Exception {
        int sales = menu("Sales", null, null);
        int orders = menu("Orders", sales, null);
        int draft = menu("Quotations", orders, null);
        eq(MenuService.completeName(env, sales), "Sales");
        eq(MenuService.completeName(env, orders), "Sales / Orders");
        eq(MenuService.completeName(env, draft), "Sales / Orders / Quotations");
    }

    @Test("load_menus builds the tree with app_id, action and xmlid, filtering inactive menus")
    public void loadMenusTree() throws Exception {
        int partnerId = partner("P1");
        int actId = actWindow("Partners", "res.partner", "list,form");
        XmlIds.register(env, "base.action_partner", IrDefs.IR_ACTIONS_ACT_WINDOW, actId, false);
        int sales = menu("Sales", null, null);
        XmlIds.register(env, "base.menu_sales", IrDefs.IR_UI_MENU, sales, false);
        int orders = menu("Orders", sales, "ir.actions.act_window," + actId);
        int archived = menu("Archived", sales, null);
        env.write(IrDefs.IR_UI_MENU, List.of(archived), Map.of("active", false));

        Map<String, Object> tree = MenuService.loadMenus(env);
        eq(tree.get("root"), "root");
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) tree.get("menus");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) menus.get("root");
        eq(root.get("children"), List.of(String.valueOf(sales)));
        @SuppressWarnings("unchecked")
        Map<String, Object> salesNode = (Map<String, Object>) menus.get(String.valueOf(sales));
        eq(salesNode.get("app_id"), String.valueOf(sales));
        eq(salesNode.get("xmlid"), "base.menu_sales");
        eq(salesNode.get("children"), List.of(String.valueOf(orders)));
        @SuppressWarnings("unchecked")
        Map<String, Object> ordersNode = (Map<String, Object>) menus.get(String.valueOf(orders));
        eq(ordersNode.get("app_id"), String.valueOf(sales));
        eq(ordersNode.get("action_model"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(ordersNode.get("action_id"), actId);
        isFalse(menus.containsKey(String.valueOf(archived)));
        eq(partnerId > 0, true);
    }

    @Test("menu parent cycles, missing action references and parent deletion are rejected")
    public void menuIntegrity() throws Exception {
        int sales = menu("Sales", null, null);
        int orders = menu("Orders", sales, null);
        Throwable cycle = throwsOf(IllegalArgumentException.class,
                () -> IrAdmin.validateAndWrite(env, IrDefs.IR_UI_MENU, List.of(sales),
                        Map.of("parent_id", orders)));
        isTrue(cycle.getMessage().contains("cyclic"), cycle.getMessage());
        Throwable ref = throwsOf(IllegalArgumentException.class,
                () -> env.create(IrDefs.IR_UI_MENU,
                        Map.of("name", "Broken", "action", "ir.actions.act_window,9999")));
        isTrue(ref.getMessage().contains("reference") || ref.getMessage().contains("missing"),
                ref.getMessage());
        Throwable unlink = throwsOf(IllegalArgumentException.class,
                () -> env.unlink(IrDefs.IR_UI_MENU, List.of(sales)));
        isTrue(unlink.getMessage().contains("restricted") || unlink.getMessage().contains("children"),
                unlink.getMessage());
    }

    @Test("menus under an inactive ancestor are excluded from load_menus")
    public void orphanedMenuExcluded() throws Exception {
        int root = menu("Root", null, null);
        int hidden = menu("Hidden", root, null);
        int child = menu("Child", hidden, null);
        env.write(IrDefs.IR_UI_MENU, List.of(hidden), Map.of("active", false));
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(env).get("menus");
        isTrue(menus.containsKey(String.valueOf(root)));
        isFalse(menus.containsKey(String.valueOf(hidden)));
        isFalse(menus.containsKey(String.valueOf(child)));
    }

    @Test("menu action reference accepts RPC pair notation")
    public void menuActionRpcNotation() throws Exception {
        int actId = actWindow("Partners", "res.partner", "list,form");
        int m = IrAdmin.validateAndCreate(env, IrDefs.IR_UI_MENU,
                Map.of("name", "Partners", "action", List.of(IrDefs.IR_ACTIONS_ACT_WINDOW, actId)));
        eq(env.read(IrDefs.IR_UI_MENU, m, "action"),
                IrDefs.IR_ACTIONS_ACT_WINDOW + "," + actId);
        eq(List.of(MenuService.action(env, m)),
                List.of(IrDefs.IR_ACTIONS_ACT_WINDOW, String.valueOf(actId)));
        isNull(MenuService.action(env, menu("NoAction", null, null)));
    }

    // --- ir.actions* ---

    @Test("act_window views honor view_ids precedence and view_mode order")
    public void actWindowViewsPrecedence() throws Exception {
        int f1 = view("F1", "res.partner", "form", "<form><sheet/></form>");
        int s1 = view("S1", "res.partner", "search", "<search><field name='name'/></search>");
        int act = actWindow("A1", "res.partner", "list,form");
        binding(act, f1, "form", 10);
        binding(act, s1, "search", 5);
        eq(ActionService.views(env, act), List.of(
                List.of(s1, "search"), List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("act_window view_id is placed first among missing modes")
    public void actWindowViewIdPlacement() throws Exception {
        int f1 = view("F1", "res.partner", "form", "<form><sheet/></form>");
        int act = actWindow("A1", "res.partner", "list,form", f1);
        eq(ActionService.views(env, act), List.of(List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("act_window descriptor resolves via xmlid and exposes action payload")
    public void actionDescriptorAndXmlId() throws Exception {
        int act = actWindow("A1", "res.partner", "list,form");
        XmlIds.register(env, "base.action_partner", IrDefs.IR_ACTIONS_ACT_WINDOW, act, false);
        Map<String, Object> desc = ActionService.resolve(env, "base.action_partner");
        eq(desc.get("id"), act);
        eq(desc.get("type"), "ir.actions.act_window");
        eq(desc.get("res_model"), "res.partner");
        eq(desc.get("target"), "current");
        eq(desc.get("xmlid"), "base.action_partner");
        eq(desc.get("views"), List.of(Arrays.asList(null, "list"), Arrays.asList(null, "form")));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> ActionService.resolve(env, "base.missing")).getMessage().contains("not found"));
    }

    @Test("act_window validates view_mode syntax, duplicates and unknown res_model")
    public void actWindowValidation() throws Exception {
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> actWindow("Bad", "res.partner", "form, form"))
                .getMessage().contains("view_mode"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> actWindow("Bad", "res.partner", "form, list"))
                .getMessage().contains("view_mode"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> actWindow("Bad", "res.partner", "bogus"))
                .getMessage().contains("view_mode"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> actWindow("Bad", "x.no_such_model", "form"))
                .getMessage().contains("res_model"));
    }

    @Test("act_window.view enforces unique mode per action and cascades on unlink")
    public void actWindowViewBindingIntegrity() throws Exception {
        int f1 = view("F1", "res.partner", "form", "<form><sheet/></form>");
        int f2 = view("F2", "res.partner", "form", "<form><sheet/></form>", 20, null, "primary", true);
        int act = actWindow("A1", "res.partner", "list,form");
        binding(act, f1, "form", 10);
        isTrue(throwsOf(IllegalArgumentException.class, () -> binding(act, f2, "form", 20))
                .getMessage().contains("duplicate"));
        env.unlink(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(act));
        size(env.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, List.of(), List.of()), 0);
    }

    @Test("act_url, client, server, report and close actions are queryable and validate fields")
    public void otherActionTypes() throws Exception {
        int metaPartnerId = 0;
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if ("res.partner".equals(row.get("model")))
                metaPartnerId = ((Number) row.get("id")).intValue();
        int url = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_URL,
                Map.of("name", "Login", "url", "/web/login"));
        int client = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Home", "tag", "web.home", "params", "{\"a\":1}"));
        int server = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Archive", "model_id", metaPartnerId, "state", "code",
                        "code", "records.write({'active': False})"));
        int report = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "Partner PDF", "model", "res.partner", "report_name", "base.partner"));
        int close = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW_CLOSE,
                Map.of("name", "Close"));

        eq(ActionService.descriptor(env, IrDefs.IR_ACTIONS_ACT_URL, url).get("url"), "/web/login");
        eq(ActionService.descriptor(env, IrDefs.IR_ACTIONS_CLIENT, client).get("tag"), "web.home");
        eq(ActionService.descriptor(env, IrDefs.IR_ACTIONS_SERVER, server).get("model_name"), "res.partner");
        eq(ActionService.descriptor(env, IrDefs.IR_ACTIONS_REPORT, report).get("report_name"), "base.partner");
        eq(ActionService.descriptor(env, IrDefs.IR_ACTIONS_ACT_WINDOW_CLOSE, close).get("type"),
                "ir.actions.act_window_close");
        eq(env.read(IrDefs.IR_ACTIONS_REPORT, report, "binding_type"), "report");
        eq(env.read(IrDefs.IR_ACTIONS_SERVER, server, "state"), "code");
    }

    @Test("bound actions are discovered by res_model and reference field target validation")
    public void actionBindings() throws Exception {
        int metaPartnerId = 0;
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if ("res.partner".equals(row.get("model")))
                metaPartnerId = ((Number) row.get("id")).intValue();
        int act = IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW,
                Map.of("name", "Bound", "res_model", "res.partner", "view_mode", "form",
                        "binding_model_id", metaPartnerId));
        XmlIds.register(env, "base.action_bound", IrDefs.IR_ACTIONS_ACT_WINDOW, act, false);
        List<Map<String, Object>> bound = ActionService.bindings(env, "res.partner", "action");
        size(bound, 1);
        eq(bound.get(0).get("name"), "Bound");
        size(ActionService.bindings(env, "sale.order", "action"), 0);
    }

    @Test("ir.actions.todo tracks pending actions")
    public void actionsTodo() throws Exception {
        int act = actWindow("A1", "res.partner", "form");
        int id = env.create(IrDefs.IR_ACTIONS_TODO,
                Map.of("name", "Initial", "action", IrDefs.IR_ACTIONS_ACT_WINDOW + "," + act,
                        "state", "open"));
        eq(env.read(IrDefs.IR_ACTIONS_TODO, id, "state"), "open");
        env.write(IrDefs.IR_ACTIONS_TODO, List.of(id), Map.of("state", "done"));
        eq(env.read(IrDefs.IR_ACTIONS_TODO, id, "state"), "done");
    }

    // --- module + rpc integration ---

    @Test("module data installs view, menu and action records with xmlids")
    public void moduleDataIntegration() throws Exception {
        ModuleManager modules = new ModuleManager(mgr, store);
        modules.register(ModuleManifest.builder("partner_ui")
                .data("view_partner_form", IrDefs.IR_UI_VIEW, Map.of(
                        "name", "Partner Form", "model", "res.partner", "type", "form",
                        "arch", "<form><sheet><field name='name'/></sheet></form>",
                        "mode", "primary"))
                .data("action_partner", IrDefs.IR_ACTIONS_ACT_WINDOW, Map.of(
                        "name", "Partners", "res_model", "res.partner", "view_mode", "form"))
                .data("menu_partner", IrDefs.IR_UI_MENU, Map.of("name", "Partners"))
                .build());
        modules.install("partner_ui");
        Env fresh = new Env(mgr.current(), store);
        int viewId = fresh.refId("partner_ui.view_partner_form");
        int actionId = fresh.refId("partner_ui.action_partner");
        int menuId = fresh.refId("partner_ui.menu_partner");
        isTrue(ViewService.getView(fresh, "res.partner", "form", viewId)
                .get("arch").toString().contains("<field name=\"name\""));
        eq(ActionService.resolve(fresh, "partner_ui.action_partner").get("res_model"), "res.partner");
        notNull(MenuService.loadMenus(fresh).get("menus"));
        eq(env.read(IrDefs.IR_UI_MENU, menuId, "name"), "Partners");
        eq(env.read(IrDefs.IR_ACTIONS_ACT_WINDOW, actionId, "type"), "ir.actions.act_window");
    }

    @Test("jsonrpc and admin endpoints expose IR services and validate writes")
    public void rpcIntegration() throws Exception {
        int v1 = view("V1", "res.partner", "form", "<form><sheet><field name='name'/></sheet></form>");
        XmlIds.register(env, "base.view_v1", IrDefs.IR_UI_VIEW, v1, false);
        int act = actWindow("A1", "res.partner", "list,form");
        XmlIds.register(env, "base.action_a1", IrDefs.IR_ACTIONS_ACT_WINDOW, act, false);
        int menu = menu("Sales", null, IrDefs.IR_ACTIONS_ACT_WINDOW + "," + act);
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true, true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            String viewRes = rpc(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.ui.view\",\"method\":\"get_view\","
                            + "\"args\":[\"res.partner\",\"form\",null]}}");
            isTrue(viewRes.contains("field name=\\\"name\\\""), viewRes);
            String menuRes = rpc(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.ui.menu\",\"method\":\"load_menus\",\"args\":[]}}");
            isTrue(menuRes.contains("Sales"), menuRes);
            String actionRes = rpc(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.actions.actions\",\"method\":\"get_action\","
                            + "\"args\":[\"base.action_a1\"]}}");
            isTrue(actionRes.contains("ir.actions.act_window"), actionRes);
            String adminRes = rpc(http, base, "/admin", "{\"action\":\"get_ir_models\"}");
            isTrue(adminRes.contains("ir.ui.view"), adminRes);
            isTrue(menu > 0);

            HttpResponse<String> bad = http.send(HttpRequest.newBuilder(new URI(base + "/jsonrpc"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                                            + "\"model\":\"ir.ui.view\",\"method\":\"create\","
                                            + "\"args\":[{\"name\":\"Bad\",\"type\":\"form\","
                                            + "\"arch\":\"<form><unclosed>\"}]}}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            eq(bad.statusCode(), 400);
            isTrue(bad.body().contains("arch"), bad.body());
        } finally {
            srv.stop();
        }
    }

    @Test("meta-model reload preserves base IR declarations and Java method layers")
    public void metaReloadPreservesIrDefs() throws Exception {
        jodoo.core.meta.MetaModel meta = new jodoo.core.meta.MetaModel(mgr, store,
                jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        long before = mgr.generation();
        meta.reload();
        isTrue(mgr.generation() > before);
        for (String name : IrDefs.names()) notNull(env.reg.model(name), name);
        int act = actWindow("A1", "res.partner", "list,form");
        eq(ActionService.views(new Env(mgr.current(), store), act),
                List.of(Arrays.asList(null, "list"), Arrays.asList(null, "form")));
    }
}
