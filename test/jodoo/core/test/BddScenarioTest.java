package jodoo.core.test;

import jodoo.core.FieldDef;
import jodoo.core.FieldType;
import jodoo.core.Json;
import jodoo.core.MemoryStore;
import jodoo.core.ModelDef;
import jodoo.core.RegistryManager;
import jodoo.core.RpcServer;
import jodoo.core.Store;
import jodoo.core.ir.ActionService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.PartnerService;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.res.UserService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/*.feature, implemented test-first in Java. */
public class BddScenarioTest {
    private static Fixtures.Runtime base() throws Exception { return Fixtures.base(); }

    private static Fixtures.Runtime meta() throws Exception {
        RegistryManager mgr = RegistryManager.withMetaModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store); // projects declarations into ir.model* records
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static Fixtures.Runtime ir() {
        RegistryManager mgr = RegistryManager.withIrModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store);
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static Env irEnv(Fixtures.Runtime r) { return new Env(r.reg(), r.store()); }

    private static int irView(Env env, String name, String model, String type, String arch) throws Exception {
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_VIEW,
                Map.of("name", name, "model", model, "type", type, "arch", arch, "mode", "primary"));
    }

    private static int irMenu(Env env, String name, Integer parentId, String action) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (parentId != null) vals.put("parent_id", parentId);
        if (action != null) vals.put("action", action);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_UI_MENU, vals);
    }

    private static int irActWindow(Env env, String name, String resModel, String viewMode,
                                   Integer viewId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("res_model", resModel);
        vals.put("view_mode", viewMode);
        if (viewId != null) vals.put("view_id", viewId);
        return IrAdmin.validateAndCreate(env, IrDefs.IR_ACTIONS_ACT_WINDOW, vals);
    }

    private static Map<String, Object> modelSpec(String model, String... nameTtypePairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("model", model);
        row.put("name", model);
        List<Map<String, Object>> fields = new java.util.ArrayList<>();
        for (int i = 0; i < nameTtypePairs.length; i += 2)
            fields.add(Map.of("name", nameTtypePairs[i], "ttype", nameTtypePairs[i + 1]));
        row.put("fields", fields);
        return row;
    }

    private static void createMetaRecord(Fixtures.Runtime r, String model, Map<String, Object> vals)
            throws Exception {
        new MetaAdmin(r.mgr(), r.store()).handleRpc(
                new Env(r.reg(), r.store()), model, "create", List.of(vals), Map.of());
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (model.equals(row.get("model"))) return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    // --- features/dynamic_schema.feature ---

    @Test("Given a base runtime; when I add model x.ticket with field title; then generation is 2 and field is char")
    public void dynamicSchemaAddModelAndField() throws Exception {
        Fixtures.Runtime r = base();
        r.mgr().addModel("x.ticket", List.of(FieldDef.of("title", FieldType.CHAR).build()));
        eq(r.mgr().generation(), 2L);
        eq(r.reg().model("x.ticket").fields.get("title").type, FieldType.CHAR);
    }

    @Test("Given a partner P1; when I add integer field vip_level with default 3; then existing row is backfilled")
    public void dynamicSchemaBackfillDefaults() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        r.mgr().addFields("res.partner", List.of(
                FieldDef.of("vip_level", FieldType.INTEGER).defaultValue(3).build()));
        eq(r.mgr().generation(), 2L);
        Env.bootstrap(r.reg(), r.store());
        Env fresh = new Env(r.reg(), r.store());
        eq(fresh.read("res.partner", pid, "vip_level"), 3);
    }

    @Test("Given a base runtime; when I add model Bad Name; then invalid model name is rejected without publishing")
    public void dynamicSchemaRejectInvalidModelNameSpaces() throws Exception {
        Fixtures.Runtime r = base();
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.mgr().addModel("Bad Name", List.of(FieldDef.of("title", FieldType.CHAR).build())));
        isTrue(err.getMessage().contains("invalid model name"));
        eq(r.mgr().generation(), 1L);
    }

    @Test("Given a base runtime; when I add model 9start; then invalid model name is rejected without publishing")
    public void dynamicSchemaRejectInvalidModelNameDigit() throws Exception {
        Fixtures.Runtime r = base();
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.mgr().addModel("9start", List.of(FieldDef.of("title", FieldType.CHAR).build())));
        isTrue(err.getMessage().contains("invalid model name"));
        eq(r.mgr().generation(), 1L);
    }

    // --- features/inheritance.feature ---

    @Test("Given a base runtime; when I create res.users with delegated fields; then parent fields read through")
    public void inheritanceDelegatedFields() throws Exception {
        Fixtures.Runtime r = base();
        int uid = r.env().create("res.users", Map.of(
                "login", "admin", "name", "Administrator", "email", "a@example.com"));
        eq(r.env().read("res.users", uid, "name"), "Administrator");
        eq(r.env().read("res.users", uid, "login"), "admin");
    }

    @Test("Given a sale order; when I invoke action_confirm; then super extension is applied")
    public void inheritanceMethodChain() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        eq(r.env().invoke("sale.order", List.of(oid), "action_confirm"), "confirmed+");
        eq(r.env().read("sale.order", oid, "state"), "confirmed");
    }

    // --- features/orm.feature ---

    @Test("Given a sale order line with qty 2 and price 10; then line subtotal and order total are 20.0")
    public void ormComputedSubtotalAndOrderTotal() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        numEq(r.env().read("sale.order.line", lid, "subtotal"), 20.0);
        numEq(r.env().read("sale.order", oid, "amount_total"), 20.0);
    }

    @Test("Given a sale order line; when I attempt to write qty 0; then constraint fails and write rolls back")
    public void ormConstraintRollback() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.env().write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        isTrue(err.getMessage().contains("qty must be positive"));
        eq(r.env().read("sale.order.line", lid, "qty"), 2);
    }

    @Test("Given partners P1 and P2; when I search by name = P2; then one record is returned")
    public void ormDomainSearchByField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("name", "=", "P2"))), List.of(p2));
    }

    @Test("Given partners P1 and P2; when I search by id = 2; then one record is returned")
    public void ormDomainSearchByIdPseudoField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("id", "=", p2))), List.of(p2));
    }

    // --- features/meta_model.feature ---

    @Test("Given a meta-enabled runtime; when I define x.ticket through ir.model; then generation is 2")
    public void metaModelDefineThroughIrModel() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char", "qty", "integer"));
        eq(r.mgr().generation(), 2L);
        eq(r.reg().model("x.ticket").fields.get("title").type, FieldType.CHAR);
        eq(r.reg().model("x.ticket").fields.get("qty").type, FieldType.INTEGER);
    }

    @Test("Given x.ticket; when I add x_flag through ir.model.fields; then generation is 3")
    public void metaModelAddFieldThroughIrModelFields() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char"));
        createMetaRecord(r, MetaModelDefs.IR_MODEL_FIELD, Map.of(
                "model_id", modelId(r.env(), "x.ticket"), "name", "x_flag", "ttype", "char"));
        eq(r.mgr().generation(), 3L);
        eq(r.reg().model("x.ticket").fields.get("x_flag").type, FieldType.CHAR);
    }

    @Test("Given x.ticket; when I attempt to define it again; then already exists and generation stays 2")
    public void metaModelRejectDuplicateDeclaration() throws Exception {
        Fixtures.Runtime r = meta();
        createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "title", "char"));
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> createMetaRecord(r, MetaModelDefs.IR_MODEL, modelSpec("x.ticket", "note", "text")));
        isTrue(err.getMessage().contains("already exists"));
        eq(r.mgr().generation(), 2L);
    }

    @Test("Given a meta-enabled runtime; then base declarations cannot be unlinked or rewritten")
    public void metaModelBaseImmutable() throws Exception {
        Fixtures.Runtime r = meta();
        int mid = modelId(r.env(), "res.partner");
        MetaAdmin admin = new MetaAdmin(r.mgr(), r.store());
        Env e = new Env(r.reg(), r.store());
        Throwable unlink = throwsOf(IllegalArgumentException.class,
                () -> admin.handleRpc(e, MetaModelDefs.IR_MODEL, "unlink",
                        List.of(List.of(mid)), Map.of()));
        isTrue(unlink.getMessage().contains("cannot unlink base model"));
        Throwable write = throwsOf(IllegalArgumentException.class,
                () -> admin.handleRpc(e, MetaModelDefs.IR_MODEL, "write",
                        List.of(List.of(mid), Map.of("model", "x.hack")), Map.of()));
        isTrue(write.getMessage().contains("cannot alter base model"));
        eq(r.mgr().generation(), 1L);
    }

    // --- features/xmlid.feature ---

    @Test("Given a partner P1; when I register base.partner_p1; then env.ref and externalId resolve it")
    public void xmlidRegisterAndResolve() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        eq(r.env().ref("base.partner_p1").resId(), pid);
        eq(XmlIds.externalId(r.env(), "res.partner", pid), "base.partner_p1");
    }

    @Test("Given a registered xmlid; when I register it again for the same record; then upsert keeps generation")
    public void xmlidIdempotent() throws Exception {
        Fixtures.Runtime r = meta();
        int pid = Fixtures.partner(r.env(), "P1");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", pid, false);
        eq(r.mgr().generation(), 1L);
        eq(r.env().ref("base.partner_p1").resId(), pid);
    }

    @Test("Given P1 and P2; when I register a non-noupdate xmlid for P2; then the xmlid retargets")
    public void xmlidRegisterRetargetsNonNoupdate() throws Exception {
        Fixtures.Runtime r = meta();
        int p1 = Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p1, false);
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p2, false);
        eq(r.env().ref("base.partner_p1").resId(), p2);
    }

    @Test("Given a noupdate xmlid; when I attempt to retarget it; then noupdate protection rejects")
    public void xmlidNoupdateProtection() throws Exception {
        Fixtures.Runtime r = meta();
        int p1 = Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        XmlIds.register(r.env(), "base.partner_p1", "res.partner", p1, true);
        Throwable err = throwsOf(IllegalStateException.class,
                () -> XmlIds.register(r.env(), "base.partner_p1", "res.partner", p2, false));
        isTrue(err.getMessage().contains("noupdate"));
        eq(r.env().ref("base.partner_p1").resId(), p1);
    }

    // --- features/modules.feature ---

    @Test("Given module mrp with x.workorder; when I install then uninstall; then model appears and disappears")
    public void modulesInstallAndUninstall() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("mrp")
                .model(ModelDef.define("mrp", "x.workorder")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("x_code", FieldType.CHAR).build())
                        .build())
                .build());
        modules.install("mrp");
        isTrue(modules.installed().contains("mrp"));
        eq(r.reg().model("x.workorder").fields.get("x_code").type, FieldType.CHAR);
        modules.uninstall("mrp");
        isFalse(modules.installed().contains("mrp"));
        isNull(r.reg().model("x.workorder"));
    }

    @Test("Given mrp_ext depends on mrp_base; when I install mrp_ext; then dependency publishes one generation")
    public void modulesDependencyTopology() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("mrp_base")
                .model(ModelDef.define("mrp_base", "x.workorder")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("x_code", FieldType.CHAR).build())
                        .build())
                .build());
        modules.register(ModuleManifest.builder("mrp_ext")
                .depends("mrp_base")
                .model(ModelDef.extend("x.workorder")
                        .field(FieldDef.of("x_note", FieldType.CHAR).build())
                        .build())
                .build());
        modules.install("mrp_ext");
        eq(r.mgr().generation(), 2L);
        eq(r.reg().model("x.workorder").fields.get("x_code").type, FieldType.CHAR);
        eq(r.reg().model("x.workorder").fields.get("x_note").type, FieldType.CHAR);
    }

    @Test("Given mrp_ext with missing mrp_base; when I install; then missing dependency is rejected")
    public void modulesMissingDependency() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("mrp_ext")
                .depends("mrp_base")
                .model(ModelDef.extend("x.workorder")
                        .field(FieldDef.of("x_note", FieldType.CHAR).build())
                        .build())
                .build());
        Throwable err = throwsOf(IllegalArgumentException.class, () -> modules.install("mrp_ext"));
        isTrue(err.getMessage().contains("missing dependency"));
        eq(r.mgr().generation(), 1L);
    }

    // --- features/rpc.feature ---

    private static HttpResponse<String> post(HttpClient http, String base, String path, String body)
            throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(base + path))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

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

    // --- features/ir_ui_view.feature ---

    @Test("Given two form views with priorities 16 and 8; when I ask for the default form view; then V2 wins")
    public void irUiViewDefaultPriority() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        irView(e, "V1", "res.partner", "form", "<form><field name='name'/></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "model", "res.partner", "type", "form",
                        "arch", "<form><field name='email'/></form>", "priority", 8, "mode", "primary"));
        eq(ViewService.defaultView(e, "res.partner", "form"), v2);
        eq(ViewService.getView(e, "res.partner", "form", null).get("id"), v2);
    }

    @Test("Given a base form view and an xpath inside extension; when I combine; then the arch contains both fields in order")
    public void irUiViewXpathInside() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "arch",
                        "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        eq(e.read(IrDefs.IR_UI_VIEW, v2, "mode"), "extension");
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.indexOf("name") < arch.indexOf("email"), arch);
    }

    @Test("Given attributes and replace extensions; when I combine; then required is set and sheet is replaced")
    public void irUiViewXpathAttributesAndReplace() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "priority", 8,
                        "arch", "<xpath expr='//sheet' position='replace'>"
                                + "<group><field name='name'/></group></xpath>"));
        IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V3", "inherit_id", v1, "priority", 16,
                        "arch", "<xpath expr='//field[@name=\"name\"]' position='attributes'>"
                                + "<attribute name='required' value='1'/></xpath>"));
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.contains("required=\"1\""), arch);
        isFalse(arch.contains("<sheet"), arch);
    }

    @Test("Given an inactive extension view; when I combine the base arch; then its specs are skipped")
    public void irUiViewInactiveExtension() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int v1 = irView(e, "V1", "res.partner", "form",
                "<form><sheet><field name='name'/></sheet></form>");
        int v2 = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                Map.of("name", "V2", "inherit_id", v1, "active", false,
                        "arch", "<xpath expr='//sheet' position='inside'><field name='email'/></xpath>"));
        eq(e.read(IrDefs.IR_UI_VIEW, v2, "active"), false);
        String arch = ViewService.combinedArch(e, v1);
        isTrue(arch.contains("name") && !arch.contains("email"), arch);
    }

    @Test("Given a base view; when I create malformed arch or a self-inheriting view; then both are rejected")
    public void irUiViewInvalidArchAndCycle() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_VIEW, Map.of("name", "Bad", "type", "form", "arch", "<form><sheet>")))
                .getMessage().contains("arch"));
        int v1 = irView(e, "V1", "res.partner", "form", "<form><sheet/></form>");
        Throwable err = throwsOf(IllegalArgumentException.class, () -> {
            int id = IrAdmin.validateAndCreate(e, IrDefs.IR_UI_VIEW,
                    Map.of("name", "Self", "inherit_id", v1,
                            "arch", "<xpath expr='//sheet' position='inside'><field name='name'/></xpath>"));
            IrAdmin.validateAndWrite(e, IrDefs.IR_UI_VIEW, List.of(id), Map.of("inherit_id", id));
        });
        isTrue(err.getMessage().contains("cyclic"));
    }

    // --- features/ir_ui_menu.feature ---

    @Test("Given a parent menu Sales and child Orders; when I read complete_name; then Sales / Orders")
    public void irUiMenuCompleteName() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        int orders = irMenu(e, "Orders", sales, null);
        eq(MenuService.completeName(e, orders), "Sales / Orders");
    }

    @Test("Given active and inactive menus; when I load menus; then app_id, action and xmlid are present")
    public void irUiMenuLoadMenus() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int act = irActWindow(e, "Partners", "res.partner", "list,form", null);
        int sales = irMenu(e, "Sales", null, null);
        XmlIds.register(e, "base.menu_sales", IrDefs.IR_UI_MENU, sales, false);
        int orders = irMenu(e, "Orders", sales, IrDefs.IR_ACTIONS_ACT_WINDOW + "," + act);
        int archived = irMenu(e, "Archived", sales, null);
        e.write(IrDefs.IR_UI_MENU, List.of(archived), Map.of("active", false));
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(e).get("menus");
        @SuppressWarnings("unchecked")
        Map<String, Object> o = (Map<String, Object>) menus.get(String.valueOf(orders));
        eq(o.get("app_id"), String.valueOf(sales));
        eq(o.get("action_id"), act);
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) menus.get(String.valueOf(sales));
        eq(s.get("xmlid"), "base.menu_sales");
        isFalse(menus.containsKey(String.valueOf(archived)));
    }

    @Test("Given a menu hierarchy; when I set a cyclic parent or missing action; then both fail")
    public void irUiMenuCycleAndReference() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        int orders = irMenu(e, "Orders", sales, null);
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndWrite(e,
                IrDefs.IR_UI_MENU, List.of(sales), Map.of("parent_id", orders)))
                .getMessage().contains("cyclic"));
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_MENU, Map.of("name", "Broken", "action", "ir.actions.act_window,999")))
                .getMessage().contains("reference"));
    }

    @Test("Given a parent menu with a child; when I unlink the parent; then restrict rejects")
    public void irUiMenuParentRestrict() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        irMenu(e, "Orders", sales, null);
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> e.unlink(IrDefs.IR_UI_MENU, List.of(sales)));
        isTrue(err.getMessage().contains("restricted") || err.getMessage().contains("children"));
    }

    // --- features/ir_actions.feature ---

    @Test("Given an act_window with a form view binding; when I compute views; then explicit binding precedes view_mode")
    public void irActionsViewIdsPrecedence() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW,
                Map.of("act_window_id", act, "view_id", f1, "view_mode", "form", "sequence", 10));
        eq(ActionService.views(e, act), List.of(List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("Given an act_window with view_id; when I compute views; then view_id's mode is first")
    public void irActionsViewIdFirst() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", f1);
        eq(ActionService.views(e, act), List.of(List.of(f1, "form"), Arrays.asList(null, "list")));
    }

    @Test("Given an act_window with an xmlid; when I resolve the action; then the descriptor carries res_model")
    public void irActionsResolveXmlid() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        XmlIds.register(e, "base.action_partner", IrDefs.IR_ACTIONS_ACT_WINDOW, act, false);
        Map<String, Object> desc = ActionService.resolve(e, "base.action_partner");
        eq(desc.get("type"), "ir.actions.act_window");
        eq(desc.get("res_model"), "res.partner");
    }

    @Test("Given an IR-enabled runtime; when I create duplicate or unknown view_mode; then validation fails")
    public void irActionsRejectBadViewMode() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> irActWindow(e, "Bad", "res.partner", "form, form", null))
                .getMessage().contains("view_mode"));
        isTrue(throwsOf(IllegalArgumentException.class,
                () -> irActWindow(e, "Bad", "res.partner", "bogus", null))
                .getMessage().contains("view_mode"));
    }

    @Test("Given an act_window with a view binding; when I unlink the action; then bindings cascade")
    public void irActionsCascadeBindings() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int f1 = irView(e, "F1", "res.partner", "form", "<form><sheet/></form>");
        int act = irActWindow(e, "A1", "res.partner", "list,form", null);
        IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW,
                Map.of("act_window_id", act, "view_id", f1, "view_mode", "form"));
        e.unlink(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(act));
        size(e.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, List.of(), List.of()), 0);
    }

    @Test("Given an IR-enabled runtime; when I create act_url, client, server and report actions; then all are queryable")
    public void irActionsFamily() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int meta = 0;
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if ("res.partner".equals(row.get("model"))) meta = ((Number) row.get("id")).intValue();
        int url = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_ACT_URL,
                Map.of("name", "Login", "url", "/web/login"));
        int client = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Home", "tag", "web.home"));
        int server = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Archive", "model_id", meta));
        int report = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_REPORT,
                Map.of("name", "PDF", "model", "res.partner", "report_name", "base.partner"));
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_ACT_URL, url).get("url"), "/web/login");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_CLIENT, client).get("tag"), "web.home");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_SERVER, server).get("model_name"), "res.partner");
        eq(ActionService.descriptor(e, IrDefs.IR_ACTIONS_REPORT, report).get("report_name"), "base.partner");
    }

    // ---------- res.* BDD scenarios ----------

    private static Fixtures.Runtime res() {
        RegistryManager mgr = RegistryManager.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store);
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static Env resEnv(Fixtures.Runtime r) { return new Env(r.reg(), r.store()); }

    private static int resCreate(Env e, String model, Map<String, Object> vals) throws Exception {
        return ResAdmin.validateAndCreate(e, model, vals);
    }

    private static int resCurrency(Env e, String code, String symbol) throws Exception {
        return resCreate(e, ResDefs.RES_CURRENCY, Map.of("name", code, "symbol", symbol));
    }

    private static int resCompany(Env e, String name, int currency) throws Exception {
        return resCreate(e, ResDefs.RES_COMPANY, Map.of("name", name, "currency_id", currency));
    }

    private static int resGroup(Env e, String name, List<Integer> implied) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        if (implied != null) vals.put("implied_ids", implied);
        return resCreate(e, ResDefs.RES_GROUPS, vals);
    }

    private static int resUser(Env e, String login, String name, int company, List<Integer> groups)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("login", login);
        vals.put("name", name);
        vals.put("company_id", company);
        vals.put("company_ids", List.of(company));
        if (groups != null) vals.put("group_ids", groups);
        return resCreate(e, ResDefs.RES_USERS, vals);
    }

    @Test("Given a res-enabled server; when I create a company partner Acme and a child contact Alice; then complete_name is hierarchical")
    public void resPartnerHierarchy() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "parent_id", acme));
        eq(e.read(ResDefs.RES_PARTNER, alice, "complete_name"), "Acme / Alice");
        eq(e.read(ResDefs.RES_PARTNER, acme, "complete_name"), "Acme");
    }

    @Test("Given a res-enabled server; when I create a parent cycle between partners; then the second link is rejected")
    public void resPartnerCycle() throws Exception {
        Env e = resEnv(res());
        int p1 = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "P1"));
        int p2 = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "P2", "parent_id", p1));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_PARTNER, List.of(p1), Map.of("parent_id", p2)));
        isNull(e.read(ResDefs.RES_PARTNER, p1, "parent_id"));
    }

    @Test("Given a res-enabled server; when I create a company with nested contacts; then commercial_partner_id is the top company")
    public void resPartnerCommercial() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "parent_id", acme));
        int bob = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Bob", "parent_id", alice));
        eq(PartnerService.commercialPartner(e, bob), acme);
        eq(e.read(ResDefs.RES_PARTNER, bob, "commercial_partner_id"), acme);
        eq(e.read(ResDefs.RES_PARTNER, acme, "commercial_partner_id"), acme);
    }

    @Test("Given a res-enabled server; when I toggle company_type and is_company; then both stay in sync")
    public void resPartnerCompanyType() throws Exception {
        Env e = resEnv(res());
        int id = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "company_type", "company"));
        eq(e.read(ResDefs.RES_PARTNER, id, "is_company"), true);
        ResAdmin.validateAndWrite(e, ResDefs.RES_PARTNER, List.of(id), Map.of("is_company", false));
        eq(e.read(ResDefs.RES_PARTNER, id, "company_type"), "person");
    }

    @Test("Given a res-enabled server; when I create an address with country and state; then contact_address uses the country format")
    public void resPartnerAddress() throws Exception {
        Env e = resEnv(res());
        int us = resCreate(e, ResDefs.RES_COUNTRY, Map.of("name", "United States", "code", "US"));
        int ca = resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int id = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Alice", "street", "1 Main",
                "city", "SF", "zip", "94105", "state_id", ca, "country_id", us));
        String addr = String.valueOf(e.read(ResDefs.RES_PARTNER, id, "contact_address"));
        isTrue(addr.contains("1 Main") && addr.contains("SF CA 94105") && addr.contains("United States"), addr);
    }

    @Test("Given a res-enabled server; when I create a contact without a name; then validation fails")
    public void resPartnerContactRequiresName() throws Exception {
        Env e = resEnv(res());
        throwsOf(IllegalArgumentException.class,
                () -> resCreate(e, ResDefs.RES_PARTNER, Map.of("type", "contact")));
    }

    @Test("Given a res-enabled server; when I search partners by complete_name or email; then matching contacts are returned")
    public void resPartnerNameSearch() throws Exception {
        Env e = resEnv(res());
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int alice = resCreate(e, ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "parent_id", acme, "email", "alice@acme.test"));
        eq(e.nameSearch(ResDefs.RES_PARTNER, "Acme / Alice", List.of(), 0).get(0).get("id"), alice);
        eq(e.nameSearch(ResDefs.RES_PARTNER, "alice@acme.test", List.of(), 0).get(0).get("id"), alice);
    }

    @Test("Given a res-enabled server; when I create a company; then its partner mirrors the address bidirectionally")
    public void resCompanyMirror() throws Exception {
        Env e = resEnv(res());
        int eur = resCurrency(e, "EUR", "€");
        int id = resCreate(e, ResDefs.RES_COMPANY,
                Map.of("name", "Acme HQ", "street", "2 Market", "city", "Paris", "currency_id", eur));
        int pid = ((Number) e.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        eq(e.read(ResDefs.RES_PARTNER, pid, "name"), "Acme HQ");
        eq(e.read(ResDefs.RES_COMPANY, id, "city"), "Paris");
        ResAdmin.validateAndWrite(e, ResDefs.RES_COMPANY, List.of(id), Map.of("city", "Lyon"));
        eq(e.read(ResDefs.RES_PARTNER, pid, "city"), "Lyon");
    }

    @Test("Given a res-enabled server; when I create a parent and branch company; then parent_path and root_id are set")
    public void resCompanyHierarchy() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int parent = resCompany(e, "Parent", usd);
        int branch = resCreate(e, ResDefs.RES_COMPANY,
                Map.of("name", "Branch", "currency_id", usd, "parent_id", parent));
        isTrue(String.valueOf(e.read(ResDefs.RES_COMPANY, branch, "parent_path"))
                .startsWith(parent + "/"));
        eq(e.read(ResDefs.RES_COMPANY, branch, "root_id"), parent);
    }

    @Test("Given a res-enabled server; when I create a company without currency or partner; then validation fails")
    public void resCompanyRequired() throws Exception {
        Env e = resEnv(res());
        throwsOf(IllegalArgumentException.class,
                () -> resCreate(e, ResDefs.RES_COMPANY, Map.of("name", "No Currency")));
        int usd = resCurrency(e, "USD", "$");
        throwsOf(IllegalArgumentException.class,
                () -> e.create(ResDefs.RES_COMPANY, Map.of("name", "No Partner", "currency_id", usd)));
    }

    @Test("Given a res-enabled server; when I delete a company's partner; then deletion is restricted")
    public void resCompanyPartnerRestrict() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int id = resCompany(e, "Protected", usd);
        int pid = ((Number) e.read(ResDefs.RES_COMPANY, id, "partner_id")).intValue();
        throwsOf(IllegalArgumentException.class, () -> e.unlink(ResDefs.RES_PARTNER, List.of(pid)));
    }

    @Test("Given a res-enabled server; when I create a user with name and email; then _inherits delegates to res.partner")
    public void resUserDelegatesPartner() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int uid = resCreate(e, ResDefs.RES_USERS, Map.of("login", "alice", "name", "Alice",
                "email", "alice@acme.test", "company_id", company, "company_ids", List.of(company)));
        int pid = ((Number) e.read(ResDefs.RES_USERS, uid, "partner_id")).intValue();
        eq(e.read(ResDefs.RES_USERS, uid, "name"), "Alice");
        eq(e.read(ResDefs.RES_PARTNER, pid, "email"), "alice@acme.test");
        eq(e.read(ResDefs.RES_USERS, uid, "active_partner"), true);
        ResAdmin.validateAndWrite(e, ResDefs.RES_USERS, List.of(uid), Map.of("email", "new@acme.test"));
        eq(e.read(ResDefs.RES_PARTNER, pid, "email"), "new@acme.test");
    }

    @Test("Given a res-enabled server; when I create users with duplicate or missing login; then validation fails")
    public void resUserLogin() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        resUser(e, "alice", "Alice", company, null);
        throwsOf(IllegalArgumentException.class,
                () -> resUser(e, "ALICE", "Alice 2", company, null));
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_USERS,
                Map.of("name", "No Login", "company_id", company)));
    }

    @Test("Given a res-enabled server; when I assign a user a company outside company_ids; then validation fails")
    public void resUserCompany() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int eur = resCurrency(e, "EUR", "€");
        int us = resCompany(e, "US Co", usd);
        int eu = resCompany(e, "EU Co", eur);
        int uid = resCreate(e, ResDefs.RES_USERS, Map.of("login", "alice", "name", "Alice",
                "company_id", us, "company_ids", List.of(us)));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_USERS, List.of(uid), Map.of("company_id", eu)));
        eq(e.read(ResDefs.RES_USERS, uid, "company_id"), us);
    }

    @Test("Given a res-enabled server; when I build a chain of implied groups and close it into a cycle; then propagation works and the cycle is rejected")
    public void resGroupsImplied() throws Exception {
        Env e = resEnv(res());
        int employee = resGroup(e, "Employee", null);
        int developer = resGroup(e, "Developer", List.of(employee));
        int admin = resGroup(e, "Admin", List.of(developer));
        eq(GroupService.allImplied(e, admin), List.of(admin, developer, employee));
        eq(GroupService.allImpliedBy(e, employee), List.of(employee, developer, admin));
        throwsOf(IllegalArgumentException.class, () -> ResAdmin.validateAndWrite(
                e, ResDefs.RES_GROUPS, List.of(employee), Map.of("implied_ids", List.of(admin))));
    }

    @Test("Given a res-enabled server; when I assign implied groups to a user; then has_group, all_group_ids and share reflect membership")
    public void resUserHasGroupAndShare() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int employee = resGroup(e, "Employee", null);
        int developer = resGroup(e, "Developer", List.of(employee));
        int uid = resUser(e, "dev", "Dev", company, List.of(developer));
        isTrue(UserService.hasGroup(e, uid, developer));
        isTrue(UserService.hasGroup(e, uid, employee));
        isFalse(UserService.hasGroup(e, uid, 99999));
        eq(e.read(ResDefs.RES_USERS, uid, "share"), true);
        XmlIds.register(e, "base.group_user", ResDefs.RES_GROUPS, employee, false);
        UserService.sync(e);
        isTrue(UserService.hasGroup(e, uid, "base.group_user"));
        eq(e.read(ResDefs.RES_USERS, uid, "share"), false);
    }

    @Test("Given a res-enabled server; when I create a group under a privilege; then full_name includes the privilege")
    public void resGroupFullName() throws Exception {
        Env e = resEnv(res());
        int priv = resCreate(e, ResDefs.RES_GROUPS_PRIVILEGE, Map.of("name", "Technical"));
        int g = resCreate(e, ResDefs.RES_GROUPS, Map.of("name", "Developer", "privilege_id", priv));
        eq(e.read(ResDefs.RES_GROUPS, g, "full_name"), "Technical / Developer");
    }

    @Test("Given a res-enabled server; when I inspect the registry; then every base res.* model is present")
    public void resAllModels() throws Exception {
        Fixtures.Runtime r = res();
        for (String name : ResDefs.names())
            notNull("missing " + name, r.reg().model(name));
    }

    @Test("Given a res-enabled server; when I create country, state, currency and rate; then relations are validated")
    public void resReferenceData() throws Exception {
        Env e = resEnv(res());
        int us = resCreate(e, ResDefs.RES_COUNTRY, Map.of("name", "United States", "code", "US"));
        int ca = resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "California", "code", "CA", "country_id", us));
        int usd = resCurrency(e, "USD", "$");
        int rate = resCreate(e, ResDefs.RES_CURRENCY_RATE,
                Map.of("name", "2026-01-01", "rate", 1.0, "currency_id", usd));
        eq(e.read(ResDefs.RES_COUNTRY_STATE, ca, "country_id"), us);
        eq(e.read(ResDefs.RES_CURRENCY_RATE, rate, "currency_id"), usd);
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_COUNTRY_STATE,
                Map.of("name", "Orphan", "code", "XX")));
    }

    @Test("Given a res-enabled server; when I create a bank account; then sanitized_acc_number and bank_bic are derived")
    public void resBankAccount() throws Exception {
        Env e = resEnv(res());
        int bank = resCreate(e, ResDefs.RES_BANK, Map.of("name", "Citi", "bic", "CITIUS33"));
        int acme = resCreate(e, ResDefs.RES_PARTNER, Map.of("name", "Acme", "is_company", true));
        int acc = resCreate(e, ResDefs.RES_PARTNER_BANK, Map.of(
                "acc_number", "US12 3456 7890", "partner_id", acme, "bank_id", bank));
        eq(e.read(ResDefs.RES_PARTNER_BANK, acc, "sanitized_acc_number"), "US1234567890");
        eq(e.read(ResDefs.RES_PARTNER_BANK, acc, "bank_bic"), "CITIUS33");
        throwsOf(IllegalArgumentException.class, () -> resCreate(e, ResDefs.RES_PARTNER_BANK,
                Map.of("acc_number", "123")));
    }

    @Test("Given a res-enabled server; when I create a res.device; then it inherits res.device.log fields")
    public void resDevice() throws Exception {
        Env e = resEnv(res());
        resCreate(e, ResDefs.RES_DEVICE_LOG, Map.of("session_identifier", "s1", "platform", "web"));
        int dev = resCreate(e, ResDefs.RES_DEVICE,
                Map.of("session_identifier", "s2", "device_type", "mobile"));
        eq(e.read(ResDefs.RES_DEVICE, dev, "session_identifier"), "s2");
        eq(e.read(ResDefs.RES_DEVICE, dev, "device_type"), "mobile");
    }

    @Test("Given a res-enabled server; when I create transient settings and apikey rows; then both are readable")
    public void resTransientAndApiKeys() throws Exception {
        Env e = resEnv(res());
        int usd = resCurrency(e, "USD", "$");
        int company = resCompany(e, "Acme", usd);
        int uid = resUser(e, "alice", "Alice", company, null);
        int settings = resCreate(e, ResDefs.RES_CONFIG_SETTINGS, Map.of("company_id", company));
        int key = resCreate(e, ResDefs.RES_USERS_APIKEYS,
                Map.of("name", "cli", "user_id", uid, "scope", "default"));
        eq(e.read(ResDefs.RES_CONFIG_SETTINGS, settings, "id"), settings);
        eq(e.read(ResDefs.RES_USERS_APIKEYS, key, "name"), "cli");
    }

    @Test("Given a res-enabled server; when I post get_res_models to /admin; then the inventory lists core res models")
    public void rpcResModelsInventory() throws Exception {
        Fixtures.Runtime r = res();
        RpcServer srv = new RpcServer(r.mgr(), r.store(),
                new ModuleManager(r.mgr(), r.store()), true, true, true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            HttpResponse<String> res = post(http, "http://127.0.0.1:" + port, "/admin",
                    "{\"action\":\"get_res_models\"}");
            eq(res.statusCode(), 200);
            isTrue(res.body().contains("res.partner") && res.body().contains("res.company")
                    && res.body().contains("res.users") && res.body().contains("res.groups"));
        } finally {
            srv.stop();
        }
    }
}
