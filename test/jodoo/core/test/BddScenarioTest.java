package jodoo.core.test;

import jodoo.core.FieldDef;
import jodoo.core.FieldType;
import jodoo.core.Json;
import jodoo.core.MemoryStore;
import jodoo.core.ModelDef;
import jodoo.core.RegistryManager;
import jodoo.core.RpcServer;
import jodoo.core.Store;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
}
