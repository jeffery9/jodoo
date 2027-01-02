package jodoo.core.bdd;

import jodoo.addons.model_api_code_demo.models.CodeModels;
import jodoo.addons.model_api_demo.models.DemoAppendOnly;
import jodoo.addons.model_api_demo.models.DemoChild;
import jodoo.addons.model_api_demo.models.DemoDepends;
import jodoo.addons.model_api_demo.models.DemoLead;
import jodoo.addons.model_api_demo.models.DemoMixin;
import jodoo.addons.model_api_demo.models.DemoNameThree;
import jodoo.addons.model_api_demo.models.DemoNote;
import jodoo.addons.model_api_demo.models.DemoOrder;
import jodoo.addons.model_api_demo.models.DemoOrderExt;
import jodoo.addons.model_api_demo.models.DemoOrderInnerExt;
import jodoo.addons.model_api_demo.models.DemoOrderLine;
import jodoo.addons.model_api_demo.models.DemoPackageParentOrder;
import jodoo.addons.model_api_demo.models.DemoParentOrder;
import jodoo.addons.model_api_demo.models.DemoPartner;
import jodoo.addons.model_api_demo.models.DemoTag;
import jodoo.addons.model_api_demo.models.DemoWizard;
import jodoo.core.ir.AclService;
import jodoo.core.meta.DeclarativeModelDefCodec;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.model.Field;
import jodoo.core.model.ModelApiSchema;
import jodoo.core.model.fields;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModelClassCompiler;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.ModelSet;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.web.WebApp;
import jodoo.core.worker.WorkerDefs;
import jodoo.addons.model_api_compute_ext.models.ComputeDependsExt;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/developer_model_api.feature. */
public class DeveloperModelApiBddTest {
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

    private static String rpcCall(String model, String method, String args) {
        return "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                + "\"model\":\"" + model + "\",\"method\":\"" + method
                + "\",\"args\":" + args + "}}";
    }

    private static String webCall(String model, String method, String args) {
        return "{\"model\":\"" + model + "\",\"method\":\"" + method + "\","
                + "\"args\":" + args + ",\"kwargs\":{},\"uid\":1}";
    }

    @Test("Given the developer model API package and the recordset base class; when the model declaration types are inspected; then no model annotations exist, the base class is abstract, and model classes declare static _name or _inherit")
    public void developerNamingResolution() {
        eq(Record.class.getSimpleName(), "Record");
        isTrue(Modifier.isAbstract(Record.class.getModifiers()));
        eq(Record.class.getTypeParameters().length, 1);
        isTrue(Record.class.isAssignableFrom(DemoOrder.class));
        isTrue(Record.class.isAssignableFrom(DemoOrderInnerExt.class));
        eq(DemoOrder._name, "demo.order");
        eq(DemoOrderInnerExt._inherit, "demo.order");
        throwsOf(ClassNotFoundException.class, () -> Class.forName("jodoo.core.model.Model"));
        throwsOf(ClassNotFoundException.class, () -> Class.forName("jodoo.core.model.Inherit"));
    }

    @Test("Given a fixture addon declaring static _name classes with fields, rec_name, abstract flag and prototype parents; when the addon is installed through ModuleManager; then composed models expose declared metadata and records live only in Env")
    public void modelAnnotationCompilesToModelSpecAndFieldDef() throws Exception {
        eq(modules.install("model_api_demo"), List.of("model_api_demo"));
        Model order = mgr.current().model("demo.order");
        notNull(order);
        isFalse(order.abstractModel);
        eq(order.recName, "name");
        isTrue(order.mods.contains("model_api_demo"));
        FieldDef name = order.fields.get("name");
        notNull(name);
        eq(name.type, FieldType.CHAR);
        isTrue(name.required);
        eq(name.label, "Order Name");
        eq(order.fields.get("qty").type, FieldType.INTEGER);
        eq(order.fields.get("qty").defaultValue, 1);
        eq(order.fields.get("partner_id").type, FieldType.MANY2ONE);
        eq(order.fields.get("partner_id").comodel, "demo.partner");
        eq(order.fields.get("line_ids").type, FieldType.ONE2MANY);
        eq(order.fields.get("line_ids").comodel, "demo.order.line");
        eq(order.fields.get("line_ids").inverse, "order_id");
        Model mixin = mgr.current().model("demo.mixin");
        isTrue(mixin.abstractModel);
        isTrue(mixin.fields.containsKey("code"));
        Model child = mgr.current().model("demo.child");
        notNull(child);
        isTrue(child.fields.containsKey("name"), "prototype parent fields are copied");
        isTrue(child.fields.containsKey("child_note"));
        isTrue(child.inheritChain().contains("demo.order"));
        for (java.lang.reflect.Field field : DemoOrder.class.getDeclaredFields())
            if (!field.isSynthetic())
                isTrue(Modifier.isStatic(field.getModifiers()),
                        "model class must hold no instance state: " + field.getName());

        Env env = env();
        DemoOrder row = env.of(DemoOrder.class)
                .create(Map.of("name", "SO-1", "qty", 2, "amount", 3.5));
        eq(row.get(DemoOrder.name), "SO-1");
        same(row.env(), env);
        eq(store.get("demo.order", row.id()).get("name"), "SO-1");
    }

    @Test("Given a fixture addon declaring a static _inherit class targeting res.partner; when installed and later uninstalled; then the target gains fields and method layers without being owned, and uninstall withdraws only the extension delta")
    public void inheritAnnotationCompilesToExtensionSpecWithoutOwnership() throws Exception {
        Env initial = env();
        int partnerId = initial.create("res.partner", Map.of("name", "Ada"));
        eq(modules.install("model_api_partner_ext"), List.of("model_api_partner_ext"));
        Model partner = mgr.current().model("res.partner");
        isTrue(partner.fields.containsKey("jdm_code"));
        eq(partner.fields.get("jdm_code").type, FieldType.CHAR);
        eq(partner.fields.get("jdm_code").label, "JDM Code");
        eq(partner.methodKind("jdm_describe"), MethodKind.RECORD);
        eq(partner.methodKind("jdm_model_label"), MethodKind.MODEL);
        isTrue(mgr.current().defs().stream().anyMatch(d -> d.isExtension()
                && "model_api_partner_ext".equals(d.module)
                && "res.partner".equals(d.target())), "extension delta is missing");

        Env env = env();
        env.write("res.partner", List.of(partnerId), Map.of("jdm_code", "P-1"));
        eq(env.invoke("res.partner", List.of(partnerId), "jdm_describe"), "P-1");
        eq(env.invoke("res.partner", List.of(partnerId), "jdm_model_label"), "partner:1");

        Registry after = modules.uninstall("model_api_partner_ext");
        Model partnerAfter = after.model("res.partner");
        notNull(partnerAfter);
        isFalse(partnerAfter.fields.containsKey("jdm_code"));
        isFalse(partnerAfter.methodNames().contains("jdm_describe"));
        isFalse(after.defs().stream().anyMatch(d -> "model_api_partner_ext".equals(d.module)));
        notNull(store.get("res.partner", partnerId), "foreign model records must survive extension uninstall");
        eq(modules.installed(), List.of());
        Env next = env();
        throwsOf(IllegalArgumentException.class,
                () -> next.invoke("res.partner", List.of(partnerId), "jdm_describe"));
    }

    @Test("Given model classes declaring Odoo static _name, _inherit, _inherits and model flag attributes; when the addon is installed and later uninstalled; then new models, extensions, prototype parents, mixins, delegates and flags compose and malformed attributes fail before publication")
    public void modelClassStaticInheritAndInheritsAttributes() throws Exception {
        assertCompileFails(NonStaticInheritAttrModel.class, "model attribute _inherit must be static");
        assertCompileFails(NullInheritAttrModel.class, "model attribute _inherit must not be null");
        assertCompileFails(BadTypeInheritAttrModel.class,
                "model attribute _inherit must be String or String[]");
        assertCompileFails(EmptyInheritAttrModel.class, "_inherit must list at least one model");
        assertCompileFails(InvalidInheritModelAttrModel.class, "invalid inherit model");
        assertCompileFails(DuplicateInheritModelAttrModel.class, "duplicate inherit model");
        assertCompileFails(BadTypeInheritsAttrModel.class, "model attribute _inherits must be a Map");
        assertCompileFails(InvalidInheritsEntryAttrModel.class, "invalid _inherits entry");
        assertCompileFails(NonStaticNameAttrModel.class, "model attribute _name must be static");
        assertCompileFails(NullNameAttrModel.class, "model attribute _name must not be null");
        assertCompileFails(BadTypeNameAttrModel.class, "model attribute _name must be a String");
        assertCompileFails(InvalidNameAttrModel.class, "invalid model name");

        modules.install("model_api_attr");
        Model child = mgr.current().model("attr.child");
        isTrue(child.fields.containsKey("code"));
        isTrue(child.fields.containsKey("tag"));
        isTrue(child.fields.containsKey("extra"));
        isTrue(child.inheritChain().contains("attr.base"));
        Model leadModel = mgr.current().model("attr.lead");
        eq(leadModel.delegates(), Map.of("attr.partner", "partner_id"));
        isTrue(leadModel.isProxyField("name"));
        Env env = env();
        int leadId = env.create("attr.lead", Map.of("title", "L1", "name", "Ada"));
        eq(env.read("attr.lead", leadId, "name"), "Ada");
        int partnerId = ((Number) env.read("attr.lead", leadId, "partner_id")).intValue();
        eq(env.read("attr.partner", partnerId, "name"), "Ada");
        env.write("attr.lead", List.of(leadId), Map.of("name", "Grace"));
        eq(env.read("attr.partner", partnerId, "name"), "Grace");

        modules.install("model_api_attr_ext");
        Model extended = mgr.current().model("attr.child");
        isTrue(extended.fields.containsKey("ext_note"));
        isTrue(extended.methodNames().contains("ext_label"));
        isTrue(extended.methodNames().contains("ext_model_label"));
        Env extEnv = env();
        int childId = extEnv.create("attr.child",
                Map.of("code", "C1", "tag", "T1", "extra", "E1", "ext_note", "N1"));
        eq(extEnv.invoke("attr.child", List.of(childId), "ext_label"), "E1:N1");
        eq(extEnv.invoke("attr.child", List.of(childId), "ext_model_label"), "m:E1");
        Registry afterAttr = modules.uninstall("model_api_attr_ext");
        Model kept = afterAttr.model("attr.child");
        notNull(kept);
        isFalse(kept.fields.containsKey("ext_note"));
        isFalse(kept.methodNames().contains("ext_label"));
        isFalse(kept.methodNames().contains("ext_model_label"));
        notNull(store.get("attr.child", childId));
        eq(afterAttr.defs().stream().filter(d -> "model_api_attr_ext".equals(d.module)).count(), 0L);
    }

    @Test("Given model classes declaring static Field descriptors as their ORM field identifiers; when descriptors are modified and classes compiled; then descriptors are immutable and identifier-named while invalid field identifiers fail activation")
    public void staticFieldDescriptorsAreImmutableAndIdentifierNamed() throws Exception {
        Field<String> base = fields.Char();
        Field<String> required = base.required().label("Required");
        Field<String> grouped = required.groups("base.group_system");
        FieldDef baseDef = base.toDef("base_field");
        FieldDef requiredDef = required.toDef("required_field");
        isFalse(baseDef.required);
        isTrue(requiredDef.required);
        eq(requiredDef.label, "Required");
        eq(baseDef.label, "Base Field");
        isTrue(grouped.toDef("grouped").groups.contains("base.group_system"));

        Field<String> shared = fields.Char();
        shared.bindName("first_name");
        eq(shared.name(), "first_name");
        throwsOf(IllegalArgumentException.class, () -> shared.bindName("second_name"));
        Field<String> unbound = fields.Char();
        throwsOf(IllegalStateException.class, unbound::name);

        modules.install("model_api_demo");
        eq(DemoOrder.partner_id.name(), "partner_id");
        eq(DemoOrder.line_ids.name(), "line_ids");
        eq(DemoOrder.name.name(), "name");
        isTrue(mgr.current().model("demo.order").fields.containsKey("partner_id"));
        isTrue(mgr.current().model("demo.order").fields.containsKey("line_ids"));

        assertCompileFails(InvalidFieldIdentifier.class, "invalid field name");
        assertCompileFails(NullFieldDescriptor.class, "field descriptor is null");
    }

    @Test("Given descriptors from every fields factory with documented modifiers; when compiled into FieldDef metadata and read through typed recordsets; then FieldTypes, attributes and Java value types match the mapping table")
    public void descriptorFactoriesMapToFieldTypesAndValues() throws Exception {
        List<ModelDef> defs = ModelClassCompiler.compile("model_api_check",
                List.of(TypedModel.class));
        eq(defs.size(), 1);
        ModelDef def = defs.get(0);
        eq(def.name, "demo.typed");
        Map<String, FieldDef> f = new java.util.LinkedHashMap<>();
        for (FieldDef field : def.fields) f.put(field.name, field);
        eq(f.get("s").type, FieldType.CHAR);
        eq(f.get("t").type, FieldType.TEXT);
        eq(f.get("h").type, FieldType.HTML);
        eq(f.get("i").type, FieldType.INTEGER);
        eq(f.get("f").type, FieldType.FLOAT);
        eq(f.get("m").type, FieldType.MONETARY);
        eq(f.get("b").type, FieldType.BOOLEAN);
        eq(f.get("d").type, FieldType.DATE);
        eq(f.get("dt").type, FieldType.DATETIME);
        eq(f.get("sel").type, FieldType.SELECTION);
        eq(f.get("sel").selection, List.of("a", "b"));
        eq(f.get("sel").labelFor("a"), "A");
        eq(f.get("m2o").type, FieldType.MANY2ONE);
        eq(f.get("m2o").comodel, "demo.partner");
        eq(f.get("o2m").type, FieldType.ONE2MANY);
        eq(f.get("o2m").comodel, "demo.order.line");
        eq(f.get("o2m").inverse, "order_id");
        eq(f.get("m2m").type, FieldType.MANY2MANY);
        eq(f.get("m2m").comodel, "demo.tag");
        eq(f.get("bin").type, FieldType.BINARY);
        eq(f.get("img").type, FieldType.IMAGE);
        eq(f.get("js").type, FieldType.JSON);
        eq(f.get("geo").type, FieldType.GEOMETRY);
        eq(f.get("geo").srid, 3857);
        eq(f.get("geo").geometryType, "POINT");
        eq(f.get("ref").type, FieldType.REFERENCE);
        eq(f.get("calc").type, FieldType.FLOAT);
        eq(f.get("calc").compute, "i * f");
        eq(f.get("calc").depends, List.of("i", "f"));
        isTrue(f.get("calc").readonly);
        isTrue(f.get("tagged").required);
        eq(f.get("tagged").label, "Tag");
        eq(f.get("tagged").groups, List.of("base.group_system"));
        isTrue(f.get("tagged").translate);
        isFalse(f.get("tagged").store);
        isTrue(f.get("tagged").track);
        eq(f.get("masked").maskPolicy, "email");
        eq(f.get("masked").protectMode, "tokenize");
        eq(f.get("masked").keyId, "k1");
        eq(f.get("money").type, FieldType.MONETARY);
        eq(f.get("money").precision, "Product Price");
        eq(f.get("money").currencyField, "cur");
        eq(f.get("ren").ondelete, jodoo.core.meta.OnDelete.RESTRICT);
        isTrue(f.get("comp").companyDependent);
        eq(f.get("def").defaultValue, "x");

        modules.install("model_api_demo");
        Env env = env();
        ModelSet<DemoPartner> partners = env.of(DemoPartner.class);
        DemoPartner partner = partners.create(Map.of("name", "P"));
        DemoOrder order = env.of(DemoOrder.class).create(Map.of(
                "name", "SO-1", "qty", 5, "amount", 2.5, "state", "done",
                "active", true, "payload", Map.of("k", "v"), "blob", "b64",
                "avatar", "img"));
        eq(order.get(DemoOrder.qty), 5);
        eq(order.get(DemoOrder.amount), 2.5);
        eq(order.get(DemoOrder.state), "done");
        eq(order.get(DemoOrder.active), true);
        eq(order.get(DemoOrder.payload), Map.of("k", "v"));
        eq(order.get(DemoOrder.blob), "b64");
        eq(order.get(DemoOrder.avatar), "img");
        numEq(order.get(DemoOrder.computed), 12.5);
        eq(order.get(DemoOrder.line_ids), List.of());
        eq(order.get(DemoOrder.tag_ids), List.of());
        order.set(DemoOrder.partner_id, partner.id());
        eq(order.get(DemoOrder.partner_id), partner.id());
        order.set(DemoOrder.tag_ids, List.of());
        eq(order.get(DemoOrder.tag_ids), List.of());
        isNull(env.of(DemoOrder.class).browse().get(DemoOrder.name));
    }

    @Test("Given model classes with public instance methods, static Env methods, helpers, Object overrides and invalid public methods; when compiled; then method kinds are detected, helpers excluded, and overloaded or CRUD base methods rejected")
    public void publicMethodsMapToMethodKindsAndInvalidMethodsRejected() throws Exception {
        modules.install("model_api_demo");
        Model order = mgr.current().model("demo.order");
        eq(order.methodKind("action_double_qty"), MethodKind.RECORD);
        eq(order.methodKind("action_confirm"), MethodKind.RECORD);
        eq(order.methodKind("count_orders"), MethodKind.MODEL);
        eq(order.methodKind("echo_args"), MethodKind.MODEL);
        eq(order.methodKind("read_qty_plus_one"), MethodKind.RECORD);
        eq(order.methodChain("action_double_qty").size(), 1);
        isFalse(order.methodNames().contains("helper_private"));
        isFalse(order.methodNames().contains("helper_protected"));
        isFalse(order.methodNames().contains("helper_package"));
        isFalse(order.methodNames().contains("toString"));

        assertCompileFails(OverloadedModel.class, "overloaded");
        assertCompileFails(CrudBaseModel.class, "CRUD base method must be a public instance method");
        assertCompileFails(StaticWithoutEnv.class, "Env");
        assertCompileFails(UnsupportedParamModel.class, "unsupported parameter");
        assertCompileFails(InvalidMethodNameModel.class, "invalid model method");
    }

    @Test("Given an installed model class declaring RECORD and MODEL methods with typed parameters; when invoked through Env, Record.call, JSON-RPC and the webclient dataset; then results, argument conversion and error handling match existing dispatch")
    public void javaMethodsDispatchThroughMethodSpecCallAndRpc() throws Exception {
        modules.install("model_api_demo", "web");
        Env env = env();
        DemoOrder order = env.of(DemoOrder.class).create(Map.of("name", "SO-1"));
        eq(order.get(DemoOrder.qty), 1);
        isTrue(order.action_double_qty());
        eq(order.get(DemoOrder.qty), 2);
        eq(order.call("action_double_qty"), true);
        eq(order.get(DemoOrder.qty), 4);
        eq(order.action_read_name(), "SO-1");
        eq(order.call("action_read_name"), "SO-1");
        eq(env.invoke("demo.order", List.of(order.id()), "action_read_name"), "SO-1");
        eq(order.call("count_orders"), 1);
        eq(env.invoke("demo.order", List.of(), "count_orders"), 1);
        eq(env.invoke("demo.order", List.of(), "echo_args",
                "s", 2, 3, 4, 5L, 6.5, 7.5, true, false,
                List.of("a"), Map.of("k", "v"), "any"),
                "s|2|3|4|5|6.5|7.5|true|false|1|v|any");
        eq(env.invoke("demo.order", List.of(), "echo_args",
                "s", "2", "3", "4", "5", "6.5", "7.5", "true", "false",
                List.of(), Map.of("k", 1), null),
                "s|2|3|4|5|6.5|7.5|true|false|0|1|null");
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("demo.order", List.of(), "echo_args", "s"));
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("demo.order", List.of(), "echo_args",
                        "s", "abc", 3, 4, 5L, 6.5, 7.5, true, false,
                        List.of(), Map.of(), null));
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("demo.order", List.of(), "echo_args",
                        "s", 2, 3, 4, 5L, 6.5, 7.5, true, false,
                        "not-a-list", Map.of(), null));
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("demo.order", List.of(), "action_confirm"));
        eq(env.invoke("demo.order", List.of(order.id()), "echo_varargs", "a"), "a|0|[]");
        eq(env.invoke("demo.order", List.of(order.id()), "echo_varargs", "a", "b", 3),
                "a|2|[b, 3]");
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("demo.order", List.of(order.id()), "echo_varargs"));

        AclService acl = new AclService();
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true, null, acl, null);
        eq(Json.object(rpc.handleJsonRpc(rpcCall("demo.order", "action_read_name",
                "[[" + order.id() + "]]")).json()).get("result"), "SO-1");
        eq(Json.object(rpc.handleJsonRpc(rpcCall("demo.order", "count_orders",
                "[]")).json()).get("result"), 1);
        eq(rpc.handleJsonRpc(rpcCall("demo.order", "action_read_name",
                "[[]]")).status(), 400);
        eq(rpc.handleJsonRpc(rpcCall("demo.order", "action_read_name",
                "[[" + order.id() + "], \"extra\"]")).status(), 400);

        WebApp app = new WebApp(mgr, store, modules, acl);
        eq(Json.object(app.handle("POST", "/web/dataset/call_kw", null,
                webCall("demo.order", "action_read_name",
                        "[[" + order.id() + "]]")).body()).get("result"), "SO-1");
        eq(Json.object(app.handle("POST", "/web/dataset/call_kw", null,
                webCall("demo.order", "count_orders", "[]")).body()).get("result"), 1);
    }

    @Test("Given an installed static _name model class, a static _inherit extension class, an undeclared class and a missing model; when env.of is called on each; then valid ModelSets share the Env identity, uid, ACL and pinned generation while invalid classes raise IllegalArgumentException")
    public void envOfBindsModelSetAndRejectsInvalidClasses() throws Exception {
        modules.install("model_api_demo");
        Env env = env();
        ModelSet<DemoOrder> orders = env.of(DemoOrder.class);
        same(orders.modelClass(), DemoOrder.class);
        eq(orders.modelName(), "demo.order");
        DemoOrder order = orders.browse(3, 2);
        same(order.env(), env);
        eq(order.ids(), List.of(3, 2));
        eq(order.count(), 2);
        isFalse(order.isEmpty());
        same(Env.of(env), env);

        Env sudo = env.sudo();
        ModelSet<DemoOrder> sudoOrders = sudo.of(DemoOrder.class);
        same(sudoOrders.browse(1).env(), sudo);
        eq(sudoOrders.browse(1).env().uid, Env.SUPERUSER_ID);
        same(sudo.reg, env.reg);
        eq(sudo.reg.generation, env.reg.generation);

        Env restricted = new Env(mgr.current(), store, 9, new AclService());
        ModelSet<DemoOrder> restrictedOrders = restricted.of(DemoOrder.class);
        same(restrictedOrders.browse(1).env(), restricted);
        eq(restrictedOrders.browse(1).env().uid, 9);
        Env withContext = env.withContext(Map.of("lang", "en_US"));
        same(withContext.of(DemoOrder.class).browse(1).env(), withContext);

        throwsOf(IllegalArgumentException.class, () -> env.of(DemoOrderInnerExt.class));
        throwsOf(IllegalArgumentException.class, () -> env.of(PlainRecordClass.class));
        throwsOf(IllegalArgumentException.class, () -> env.of(AbsentModelClass.class));
        Class<DemoOrder> noClass = null;
        throwsOf(IllegalArgumentException.class, () -> env.of(noClass));
    }

    @Test("Given an installed model with CRUD create and search overrides and accessible records; when a ModelSet browses, creates, searches, gets, sets and iterates; then values convert, overrides run, ACL is enforced, invalid ids and relation writes are rejected and empty results are empty recordsets")
    public void typedRecordsetHonoursOrmAclAndCrudOverrides() throws Exception {
        modules.install("model_api_demo", "model_api_crud_demo");
        Env env = env();
        ModelSet<DemoOrder> orders = env.of(DemoOrder.class);
        DemoOrder first = orders.create(Map.of("name", "SO-1", "qty", 2, "amount", 3.5));
        eq(first.get(DemoOrder.name), "SO-1!");
        numEq(first.get(DemoOrder.computed), 7.0);
        DemoOrder second = orders.create(Map.of("name", "SO-2", "qty", 1, "amount", 2.0));
        DemoOrder hidden = orders.create(Map.of("name", "hidden-order", "qty", 1, "amount", 1.0));
        eq(hidden.get(DemoOrder.name), "hidden-order!");

        throwsOf(IllegalArgumentException.class, () -> orders.browse(0));
        throwsOf(IllegalArgumentException.class, () -> orders.browse(-1));
        throwsOf(IllegalArgumentException.class, () -> orders.browse(List.of(1, 0)));
        DemoOrder unordered = orders.browse(second.id(), first.id());
        eq(unordered.ids(), List.of(second.id(), first.id()));
        eq(unordered.count(), 2);
        throwsOf(IllegalStateException.class, unordered::id);
        throwsOf(IllegalStateException.class, () -> orders.browse().id());

        DemoOrder found = orders.search(List.of());
        eq(found.ids(), List.of(first.id(), second.id()));
        eq(found.count(), 2);
        eq(orders.search(List.of(List.of("name", "=", "SO-2!"))).ids(), List.of(second.id()));
        eq(orders.search(Query.of().limit(1)).ids(), List.of(first.id()));
        DemoOrder empty = orders.search(List.of(List.of("name", "=", "missing")));
        isTrue(empty.isEmpty());
        eq(empty.count(), 0);
        isNull(empty.get(DemoOrder.name));
        empty.set(DemoOrder.name, "noop");

        eq(first.get(DemoOrder.qty), 2);
        first.set(DemoOrder.qty, 9);
        eq(first.get(DemoOrder.qty), 9);
        unordered.set(DemoOrder.qty, 5);
        eq(orders.browse(first.id()).get(DemoOrder.qty), 5);
        eq(orders.browse(second.id()).get(DemoOrder.qty), 5);
        numEq(orders.browse(first.id()).get(DemoOrder.computed), 17.5);
        unordered.set(DemoOrder.qty, 5);

        @SuppressWarnings({"unchecked", "rawtypes"})
        Record raw = first;
        throwsOf(IllegalArgumentException.class,
                () -> raw.set((Field) DemoOrder.line_ids, 1));
        throwsOf(UnsupportedOperationException.class, () -> first.ids().add(99));

        List<Integer> iterated = new ArrayList<>();
        for (DemoOrder one : orders.search(List.of())) {
            eq(one.count(), 1);
            iterated.add(one.id());
        }
        eq(iterated, List.of(first.id(), second.id()));

        Env restricted = new Env(mgr.current(), store, 9, new AclService());
        ModelSet<DemoOrder> restrictedOrders = restricted.of(DemoOrder.class);
        throwsOf(AccessError.class, () -> restrictedOrders.search(List.of()));
        throwsOf(AccessError.class,
                () -> restrictedOrders.browse(first.id()).get(DemoOrder.name));
        throwsOf(AccessError.class,
                () -> restrictedOrders.create(Map.of("name", "x")));
        throwsOf(AccessError.class,
                () -> restrictedOrders.browse(first.id()).set(DemoOrder.qty, 1));
    }

    @Test("Given an installed static _inherit extension whose method delegates with invokeSuper and a direct Java call boundary; when invoked through layers and by direct Java call; then layers reach the base through invokeSuper while direct calls throw IllegalStateException and Java super bypasses layers")
    public void invokeSuperDelegatesOnlyThroughLayers() throws Exception {
        modules.install("model_api_demo");
        Model order = mgr.current().model("demo.order");
        eq(order.methodChain("action_confirm"),
                List.of("model_api_demo", "model_api_demo", "model_api_demo"));
        Env env = env();
        DemoOrder record = env.of(DemoOrder.class).create(Map.of("name", "SO-1"));
        eq(record.action_confirm(), "base");
        eq(record.call("action_confirm"), "inner(ext+base)");
        eq(env.invoke("demo.order", List.of(record.id()), "action_confirm"),
                "inner(ext+base)");
        DemoOrderExt extension = new DemoOrderExt();
        Throwable direct = throwsOf(IllegalStateException.class, extension::action_confirm);
        isTrue(String.valueOf(direct.getMessage()).contains("invokeSuper"));
        eq(extension.direct_base_call(), "base");
        eq(record.call("direct_base_call"), "base");
    }

    @Test("Given two addons installed in dependency order where multiple static _inherit classes extend the same model method; when invoked and the later addon uninstalled; then layers run in order with invokeSuper and uninstall withdraws only that addon's layers and owned models")
    public void multiAddonLayerOrderAndUninstallOwnership() throws Exception {
        modules.install("model_api_demo", "model_api_ext");
        Model order = mgr.current().model("demo.order");
        eq(order.methodChain("action_confirm"), List.of(
                "model_api_demo", "model_api_demo", "model_api_demo", "model_api_ext"));
        Env env = env();
        DemoOrder record = env.of(DemoOrder.class).create(Map.of("name", "SO-1"));
        eq(record.call("action_confirm"), "top[inner(ext+base)]");

        long before = mgr.generation();
        Registry after = modules.uninstall("model_api_ext");
        isTrue(after.generation > before);
        eq(after.model("demo.order").methodChain("action_confirm"),
                List.of("model_api_demo", "model_api_demo", "model_api_demo"));
        eq(modules.installed(), List.of("model_api_demo"));
        notNull(store.get("demo.order", record.id()));
        Env next = env();
        eq(next.invoke("demo.order", List.of(record.id()), "action_confirm"),
                "inner(ext+base)");
        eq(env.invoke("demo.order", List.of(record.id()), "action_confirm"),
                "top[inner(ext+base)]");

        Registry afterOwner = modules.uninstall("model_api_demo");
        isNull(afterOwner.model("demo.order"));
        isNull(store.get("demo.order", record.id()));
        eq(modules.installed(), List.of());
    }

    @Test("Given addons listing model classes through AddonCode.modelClasses and manifest model_classes plus unlisted classes and an invalid addon; when installed; then only explicit classes register in order and invalid classes fail before publication")
    public void explicitDiscoveryAndValidationFailBeforePublication() throws Exception {
        List<Class<? extends Record<?>>> codeClasses =
                AddonPackage.modelClasses("model_api_code_demo");
        eq(codeClasses.size(), 2);
        same(codeClasses.get(0), CodeModels.CodeOrder.class);
        same(codeClasses.get(1), CodeModels.CodeOrderExt.class);
        List<Class<? extends Record<?>>> demoClasses =
                AddonPackage.modelClasses("model_api_demo");
        same(demoClasses.get(0), DemoPartner.class);
        same(demoClasses.get(demoClasses.size() - 1), DemoOrderInnerExt.class);

        modules.install("model_api_demo", "model_api_code_demo");
        notNull(mgr.current().model("demo.code_order"));
        isFalse(mgr.current().models.containsKey("demo.code_hidden"));
        isFalse(mgr.current().models.containsKey("demo.unlisted"));
        notNull(Class.forName("jodoo.addons.model_api_demo.models.UnlistedModel"));
        Env env = env();
        CodeModels.CodeOrder codeOrder = env.of(CodeModels.CodeOrder.class)
                .create(Map.of("name", "C1"));
        eq(codeOrder.call("action_ping"), "ext:pong");

        long generation = mgr.generation();
        List<String> installed = modules.installed();
        throwsOf(IllegalArgumentException.class, () -> modules.install("model_api_bad"));
        eq(mgr.generation(), generation);
        eq(modules.installed(), installed);
        isFalse(mgr.current().models.containsKey("bad.model"));
        notNull(mgr.current().model("demo.order"));

        assertCompileFails(NoAnnotationModel.class, "must declare static _name or _inherit");
        assertCompileFails(AbstractModelClass.class, "concrete");
        assertCompileFails(NoPublicCtorModel.class, "constructor");
        assertCompileFails(InvalidModelNameModel.class, "invalid model name");
        assertCompileFails(PackagePrivateModel.class, "must be public");
        assertCompileFails(NonStaticInnerModel.class, "must be static");
        assertCompileFails(InvalidFieldIdentifier.class, "invalid field name");
        assertCompileFails(NullFieldDescriptor.class, "field descriptor is null");
        assertCompileFails(OverloadedModel.class, "overloaded");
        assertCompileFails(CrudBaseModel.class, "CRUD base method must be a public instance method");
        assertCompileFails(StaticWithoutEnv.class, "Env");
        assertCompileFails(UnsupportedParamModel.class, "unsupported parameter");
        assertCompileFails(InvalidMethodNameModel.class, "invalid model method");
        @SuppressWarnings({"unchecked", "rawtypes"})
        List<Class<? extends Record<?>>> raw = (List) List.of(Object.class);
        throwsOf(IllegalArgumentException.class,
                () -> ModelClassCompiler.compile("model_api_check", raw));
    }

    @Test("Given an installed addon publishing model classes and an Env pinned to that generation; when a new generation is published and the addon uninstalled; then the pinned Env keeps its generation, uninstall withdraws owned models layers and records, and DeclarativeModelDefCodec omits method adapters")
    public void generationsPinningUninstallAndCodecCompatibility() throws Exception {
        modules.install("model_api_demo");
        Env pinnedEnv = env();
        Registry pinnedRegistry = pinnedEnv.reg;
        DemoOrder pinnedOrder = pinnedEnv.of(DemoOrder.class)
                .create(Map.of("name", "SO-1"));
        long before = mgr.generation();
        modules.install("model_api_code_demo");
        isTrue(mgr.generation() > before);
        same(pinnedEnv.reg, pinnedRegistry);
        same(pinnedEnv.of(DemoOrder.class).modelClass(), DemoOrder.class);
        eq(pinnedEnv.of(DemoOrder.class).browse(pinnedOrder.id()).get(DemoOrder.name), "SO-1");
        eq(env().reg.generation, mgr.generation());

        List<ModelDef> javaDefs = mgr.current().defs().stream()
                .filter(d -> "model_api_demo".equals(d.module)
                        && ("demo.order".equals(d.name) || "demo.order".equals(d.target())))
                .toList();
        isFalse(javaDefs.isEmpty());
        String encoded = DeclarativeModelDefCodec.encode(javaDefs);
        isFalse(encoded.contains("action_confirm"));
        isFalse(encoded.contains("RecordAdapters"));
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(encoded);
        eq(decoded.size(), javaDefs.size());
        for (ModelDef d : decoded) isTrue(d.methods.isEmpty());
        ModelDef decodedOrder = decoded.stream()
                .filter(d -> "demo.order".equals(d.name)).findFirst().orElseThrow();
        isTrue(decodedOrder.fields.stream().anyMatch(f -> "name".equals(f.name)));

        long beforeUninstall = mgr.generation();
        Registry after = modules.uninstall("model_api_demo");
        isTrue(after.generation > beforeUninstall);
        isNull(after.model("demo.order"));
        isNull(store.get("demo.order", pinnedOrder.id()));
        same(pinnedEnv.reg, pinnedRegistry);
        notNull(pinnedEnv.reg.model("demo.order"));
        isFalse(pinnedEnv.reg.model("demo.order").methodNames().isEmpty());
        throwsOf(IllegalArgumentException.class, () -> env().of(DemoOrder.class));
    }

    @Test("Given existing AddonCode declarations, dynamic ModelDef builders, meta-model definitions and RPC and webclient transports; when run alongside Java model classes; then existing contributions and transport contracts remain unchanged")
    public void compatibilityWithExistingAddonDynamicMetaAndTransportApis() throws Exception {
        modules.install("extension_demo", "model_api_demo", "model_api_partner_ext");
        Model partner = mgr.current().model("res.partner");
        isTrue(partner.fields.containsKey("loyalty_level"));
        eq(partner.fields.get("loyalty_level").type, FieldType.INTEGER);
        eq(partner.methodKind("get_vat_label"), MethodKind.RECORD);
        eq(partner.methodKind("extension_summary"), MethodKind.MODEL);
        isTrue(partner.fields.containsKey("jdm_code"));
        Env env = env();
        int partnerId = env.create("res.partner", Map.of(
                "name", "Ada", "loyalty_level", 3, "jdm_code", "C1"));
        eq(env.invoke("res.partner", List.of(partnerId), "get_vat_label"), "VAT/extension_demo");
        eq(env.invoke("res.partner", List.of(partnerId), "jdm_describe"), "C1");

        AddonCode plain = new AddonCode() {
            @Override public String addon() { return "plain"; }
        };
        eq(plain.modelClasses(), List.of());
        eq(plain.models(), List.of());

        long before = mgr.generation();
        Registry dynamic = mgr.addModel(ModelDef.define("dynamic", "x.dyn.model")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build());
        isTrue(dynamic.generation > before);
        Env dynEnv = env();
        int dynId = dynEnv.create("x.dyn.model", Map.of("name", "D"));
        eq(dynEnv.read("x.dyn.model", dynId, "name"), "D");
        mgr.addFields("x.dyn.model",
                List.of(FieldDef.of("x_note", FieldType.CHAR).build()));
        isNull(env().read("x.dyn.model", dynId, "x_note"));
        notNull(mgr.current().model("ir.model"));

        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);
        Object fields = Json.object(rpc.handleJsonRpc(
                "{\"jsonrpc\":\"2.0\",\"method\":\"call\",\"params\":{"
                        + "\"model\":\"demo.order\",\"method\":\"fields_get\",\"args\":[]}}").json())
                .get("result");
        isTrue(fields instanceof Map<?, ?> map
                && map.containsKey("name") && map.containsKey("partner_id"));
        eq(Json.object(rpc.handleJsonRpc(rpcCall("res.partner", "jdm_describe",
                "[[" + partnerId + "]]")).json()).get("result"), "C1");
        eq(Json.object(rpc.handleJsonRpc(rpcCall("res.partner", "jdm_model_label",
                "[]")).json()).get("result"), "partner:1");
        eq(Json.object(rpc.handleJsonRpc(rpcCall("res.partner", "extension_summary",
                "[]")).json()).get("result"), "summary:MODEL:0");
    }

    @Test("Given static model declarations with Constraint methods watching fields; when installed and records are created or written; then constraints compile to ModelDef metadata, reject invalid values through the existing constraint method layer with rollback, and invalid declarations fail before publication")
    public void modelClassConstraintsCompileAndEnforce() throws Exception {
        modules.install("model_api_demo");
        Model order = mgr.current().model("demo.order");
        isTrue(order.constraints().stream().anyMatch(c ->
                "_check_amounts".equals(c.method())
                        && c.fields().equals(List.of("qty", "amount"))));
        isTrue(order.constraints().stream().anyMatch(c ->
                "_check_name".equals(c.method())
                        && c.fields().equals(List.of("name"))));
        eq(order.methodKind("_check_amounts"), MethodKind.RECORD);
        Env env = env();
        ModelSet<DemoOrder> orders = env.of(DemoOrder.class);
        DemoOrder valid = orders.create(Map.of("name", "SO-1", "qty", 2, "amount", 3.5));
        eq(valid.get(DemoOrder.qty), 2);
        Throwable qtyErr = fails(() -> orders.create(Map.of("name", "SO-2", "qty", -1, "amount", 1.0)));
        isTrue(qtyErr.getMessage().contains("qty must be non-negative"));
        Throwable amountErr = fails(() -> orders.create(Map.of("name", "SO-3", "qty", 1, "amount", -0.5)));
        isTrue(amountErr.getMessage().contains("amount must be non-negative"));
        Throwable nameErr = fails(() -> orders.create(Map.of("name", "!bad", "qty", 1, "amount", 1.0)));
        isTrue(nameErr.getMessage().contains("name must not start with !"));
        eq(orders.search(List.of()).count(), 1);
        valid.set(DemoOrder.qty, 4);
        eq(valid.get(DemoOrder.qty), 4);
        Throwable writeErr = fails(() -> valid.set(DemoOrder.qty, -2));
        isTrue(writeErr.getMessage().contains("qty must be non-negative"));
        eq(valid.get(DemoOrder.qty), 4);
        assertCompileFails(StaticConstraintModel.class, "public instance");
        assertCompileFails(PrivateConstraintModel.class, "constraint method must be public");
        assertCompileFails(EmptyConstraintModel.class, "at least one field");
        assertCompileFails(BadFieldConstraintModel.class, "invalid constraint field");
        assertCompileFails(DuplicateFieldConstraintModel.class, "duplicate constraint field");
    }

    @Test("Given a model class declaring inherits entries mapping delegate models to local many2one links; when compiled and records are created read and written; then delegate fields are exposed as proxy fields through the link and invalid inherits declarations fail before publication")
    public void modelClassInheritsDelegatesFieldsThroughLinks() throws Exception {
        modules.install("model_api_demo");
        Model leadModel = mgr.current().model("demo.lead");
        eq(leadModel.delegates(), Map.of("demo.partner", "partner_id"));
        isTrue(leadModel.isProxyField("name"));
        eq(List.of(leadModel.proxyOf("name")), List.of("demo.partner", "partner_id", "name"));
        eq(leadModel.methodKind("action_partner_name"), MethodKind.RECORD);
        Env env = env();
        ModelSet<DemoLead> leads = env.of(DemoLead.class);
        DemoLead lead = leads.create(Map.of("title", "L1", "name", "Ada"));
        int partnerId = lead.get(DemoLead.partner_id);
        eq(env.read("demo.partner", partnerId, "name"), "Ada");
        eq(lead.get(DemoPartner.name), "Ada");
        eq(lead.action_partner_name(), "Ada");
        env.write("demo.lead", List.of(lead.id()), Map.of("name", "Grace"));
        eq(env.read("demo.partner", partnerId, "name"), "Grace");
        eq(env.read("demo.lead", lead.id(), "name"), "Grace");
        int partner2 = env.create("demo.partner", Map.of("name", "Lin"));
        env.write("demo.lead", List.of(lead.id()), Map.of("partner_id", partner2));
        eq(env.read("demo.lead", lead.id(), "name"), "Lin");
        eq(lead.get(DemoPartner.name), "Lin");

        @SuppressWarnings({"unchecked", "rawtypes"})
        List<Class<? extends Record<?>>> ext = (List) List.of(ExtensionDelegatesModel.class);
        ModelDef extDef = ModelClassCompiler.compile("model_api_check", ext).get(0);
        eq(extDef.delegates, Map.of("demo.tag", "tag_id"));

        assertCompileFails(BadModelInheritsModel.class, "invalid delegate model");
        assertCompileFails(BadFieldInheritsModel.class, "invalid delegate field");
        assertCompileFails(DuplicateDelegateFieldInherits.class, "duplicate delegate field");
        assertCompileFails(AbstractInheritsModel.class, "abstract model cannot declare inherits");
    }

    @Test("Given model classes declaring fields computed by public instance Java compute methods with dependencies; when records are created written and read; then stored computes run through flush while non-stored computes evaluate on read and invalid declarations fail activation")
    public void javaComputeMethodsEvaluateStoredAndNonStoredFields() throws Exception {
        modules.install("model_api_demo");
        Model orderModel = mgr.current().model("demo.order");
        eq(orderModel.fields.get("java_total").computeMethod, "_compute_total");
        eq(orderModel.fields.get("java_total").depends, List.of("qty", "amount"));
        isTrue(orderModel.fields.get("java_total").isComputed());
        isFalse(orderModel.fields.get("java_live").store);
        isTrue(mgr.current().triggersFor("demo.order", "qty").stream()
                .anyMatch(t -> "java_total".equals(t.field())));
        isTrue(mgr.current().rankOf("demo.order", "java_total")
                > mgr.current().rankOf("demo.order", "qty"));
        Env env = env();
        DemoOrder order = env.of(DemoOrder.class)
                .create(Map.of("name", "SO-C", "qty", 2, "amount", 3.5));
        numEq(order.get(DemoOrder.java_total), 7.0);
        numEq(((Number) store.get("demo.order", order.id()).get("java_total")).doubleValue(), 7.0);
        numEq(order.get(DemoOrder.java_live), 7.0);
        isNull(store.get("demo.order", order.id()).get("java_live"));
        order.set(DemoOrder.qty, 3);
        numEq(order.get(DemoOrder.java_total), 10.5);
        numEq(order.get(DemoOrder.java_live), 10.5);
        numEq(((Number) store.get("demo.order", order.id()).get("java_total")).doubleValue(), 10.5);
        isNull(store.get("demo.order", order.id()).get("java_live"));
        Map<String, Object> fields = ModelIntrospector.fieldsGet(mgr.current(), "demo.order");
        eq(((Map<?, ?>) fields.get("java_total")).get("compute"), true);
        eq(((Map<?, ?>) fields.get("java_total")).get("compute_method"), "_compute_total");
        eq(((Map<?, ?>) fields.get("computed")).get("compute"), true);

        assertCompileFails(MissingComputeMethodModel.class, "compute method");
        assertCompileFails(StaticComputeMethodModel.class, "compute method must be a public instance method");
        assertCompileFails(ArgsComputeMethodModel.class, "compute method must take no parameters");
        ModelDef voidDef = ModelClassCompiler.compile("model_api_check",
                List.of(VoidComputeMethodModel.class)).get(0);
        isTrue(voidDef.fields.get(0).computeVoid);
    }

    @Test("Given model classes annotating compute methods with @depends and invalid depends declarations; when records are created and dependencies change through the ORM; then annotated dependencies trigger and rank stored and non-stored computes, metadata exposes them, and invalid declarations fail activation")
    public void dependsAnnotationDeclaresComputeDependencies() throws Exception {
        assertCompileFails(EmptyDependsModel.class, "depends must list at least one field");
        assertCompileFails(InvalidDependsFieldModel.class, "invalid depends field");
        assertCompileFails(DuplicateDependsFieldModel.class, "duplicate depends field");
        assertCompileFails(PrivateDependsModel.class, "depends method must be public");
        assertCompileFails(StaticDependsModel.class, "depends method must be a public instance method");
        assertCompileFails(ArgsDependsModel.class, "depends method must take no parameters");
        assertCompileFails(CanonicalDependsModel.class, "depends method must not override a CRUD method");
        Throwable unbound = throwsOf(IllegalArgumentException.class,
                () -> Registry.compose(1, ModelClassCompiler.compile("model_api_check",
                        List.of(UnboundDependsModel.class))));
        isTrue(unbound.getMessage().contains("depends method is not a compute method"),
                unbound.getMessage());
        Throwable unknown = throwsOf(IllegalArgumentException.class,
                () -> Registry.compose(1, ModelClassCompiler.compile("model_api_check",
                        List.of(UnknownDependsFieldModel.class))));
        isTrue(unknown.getMessage().contains("unknown depends field"), unknown.getMessage());
        Throwable self = throwsOf(IllegalStateException.class,
                () -> Registry.compose(1, ModelClassCompiler.compile("model_api_check",
                        List.of(SelfDependsModel.class))));
        isTrue(self.getMessage().contains("self-dependent compute"), self.getMessage());
        Throwable cyclic = throwsOf(IllegalStateException.class,
                () -> Registry.compose(1, ModelClassCompiler.compile("model_api_check",
                        List.of(CyclicDependsModel.class))));
        isTrue(cyclic.getMessage().contains("cyclic compute dependency detected"), cyclic.getMessage());
        List<ModelDef> extDefs = ModelClassCompiler.compile("model_api_check",
                List.of(UnboundDependsExtModel.class));
        List<ModelDef> baseAndExt = new ArrayList<>();
        baseAndExt.add(ModelDef.define("model_api_check", "demo.depends")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build());
        baseAndExt.addAll(extDefs);
        Throwable unboundExt = throwsOf(IllegalArgumentException.class,
                () -> Registry.compose(1, baseAndExt));
        isTrue(unboundExt.getMessage().contains("depends method is not a compute method"),
                unboundExt.getMessage());

        modules.install("model_api_demo");
        Model model = mgr.current().model("demo.depends");
        eq(model.fields.get("total").computeMethod, "_compute_total");
        eq(model.fields.get("total").depends, List.of("qty", "amount"));
        eq(model.fields.get("live_total").depends, List.of("qty", "amount"));
        isFalse(model.fields.get("live_total").store);
        eq(model.fields.get("double_total").depends, List.of("total"));
        eq(model.fields.get("label").depends, List.of("name", "partner_id.name"));
        isTrue(model.fields.get("label").computeVoid);
        isTrue(mgr.current().triggersFor("demo.depends", "qty").stream()
                .anyMatch(t -> "total".equals(t.field())));
        isTrue(mgr.current().triggersFor("demo.depends", "qty").stream()
                .anyMatch(t -> "live_total".equals(t.field())));
        isTrue(mgr.current().triggersFor("demo.depends", "total").stream()
                .anyMatch(t -> "double_total".equals(t.field())));
        isTrue(mgr.current().rankOf("demo.depends", "total")
                > mgr.current().rankOf("demo.depends", "qty"));
        isTrue(mgr.current().rankOf("demo.depends", "double_total")
                > mgr.current().rankOf("demo.depends", "total"));
        Map<String, Object> fields = ModelIntrospector.fieldsGet(mgr.current(), "demo.depends");
        eq(((Map<?, ?>) fields.get("total")).get("depends"), List.of("qty", "amount"));
        eq(((Map<?, ?>) fields.get("label")).get("depends"), List.of("name", "partner_id.name"));
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "demo.depends");
        Map<?, ?> schemaFields = (Map<?, ?>) schema.get("fields");
        eq(((Map<?, ?>) schemaFields.get("total")).get("depends"), List.of("qty", "amount"));
        eq(((Map<?, ?>) schemaFields.get("total")).get("compute_method"), "_compute_total");

        Env env = env();
        DemoPartner partner = env.of(DemoPartner.class).create(Map.of("name", "Ada"));
        DemoDepends record = env.of(DemoDepends.class)
                .create(Map.of("name", "D", "qty", 2, "amount", 3.5, "partner_id", partner.id()));
        numEq(record.get(DemoDepends.total), 7.0);
        numEq(record.get(DemoDepends.live_total), 7.0);
        numEq(record.get(DemoDepends.double_total), 14.0);
        eq(record.get(DemoDepends.label), "D:Ada");
        numEq(((Number) store.get("demo.depends", record.id()).get("total")).doubleValue(), 7.0);
        isNull(store.get("demo.depends", record.id()).get("live_total"));
        record.set(DemoDepends.qty, 4);
        numEq(record.get(DemoDepends.total), 14.0);
        numEq(record.get(DemoDepends.live_total), 14.0);
        numEq(record.get(DemoDepends.double_total), 28.0);
        partner.set(DemoPartner.name, "Grace");
        eq(record.get(DemoDepends.label), "D:Grace");
        record.set(DemoDepends.name, "D2");
        eq(record.get(DemoDepends.label), "D2:Grace");
        DemoPartner other = env.of(DemoPartner.class).create(Map.of("name", "Linus"));
        record.set(DemoDepends.partner_id, other.id());
        eq(record.get(DemoDepends.label), "D2:Linus");

        modules.install("model_api_compute_ext");
        Model extended = mgr.current().model("demo.depends");
        eq(extended.fields.get("double_total").depends, List.of("total", "qty"));
        ComputeDependsExt.extCalls = 0;
        Env extEnv = env();
        DemoPartner extPartner = extEnv.of(DemoPartner.class).create(Map.of("name", "Ext"));
        DemoDepends extendedRec = extEnv.of(DemoDepends.class)
                .create(Map.of("name", "E", "qty", 2, "amount", 3.5, "partner_id", extPartner.id()));
        numEq(extendedRec.get(DemoDepends.total), 7.0);
        numEq(extendedRec.get(DemoDepends.double_total), 15.0);
        extendedRec.set(DemoDepends.qty, 4);
        numEq(extendedRec.get(DemoDepends.double_total), 29.0);
        isTrue(ComputeDependsExt.extCalls > 0);
    }

    @Test("Given an installed model with many2one one2many and many2many relation fields bound to comodel classes; when typed relation accessors are called; then comodel recordsets and single many2one records are returned with explicit errors for non-relations")
    public void typedRelationAccessorsReturnComodelRecordsets() throws Exception {
        modules.install("model_api_demo");
        Env env = env();
        DemoPartner partner = env.of(DemoPartner.class).create(Map.of("name", "Ada"));
        DemoTag tag = env.of(DemoTag.class).create(Map.of("label", "VIP"));
        DemoOrder order = env.of(DemoOrder.class).create(Map.of(
                "name", "REL-1", "partner_id", partner.id()));
        DemoPartner relatedPartner = order.getMany2one(DemoOrder.partner_id);
        notNull(relatedPartner);
        eq(relatedPartner.id(), partner.id());
        eq(relatedPartner.get(DemoPartner.name), "Ada");
        DemoPartner manySet = order.related(DemoOrder.partner_id);
        eq(manySet.ids(), List.of(partner.id()));
        eq(manySet.count(), 1);
        DemoOrderLine line = env.of(DemoOrderLine.class).create(Map.of(
                "name", "L1", "order_id", order.id()));
        DemoOrderLine lines = order.related(DemoOrder.line_ids);
        eq(lines.ids(), List.of(line.id()));
        eq(lines.iterator().next().get(DemoOrderLine.name), "L1");
        order.set(DemoOrder.tag_ids, List.of(tag.id()));
        DemoTag tags = order.related(DemoOrder.tag_ids);
        eq(tags.ids(), List.of(tag.id()));
        eq(tags.get(DemoTag.label), "VIP");

        DemoOrder empty = env.of(DemoOrder.class).create(Map.of("name", "REL-2"));
        isNull(empty.getMany2one(DemoOrder.partner_id));
        isTrue(empty.related(DemoOrder.partner_id).isEmpty());
        isTrue(empty.related(DemoOrder.line_ids).isEmpty());
        throwsOf(IllegalArgumentException.class, () -> order.related(DemoOrder.name));
        throwsOf(IllegalArgumentException.class, () -> order.getMany2one(DemoOrder.qty));
        isNull(env.of(DemoOrder.class).browse(List.of()).getMany2one(DemoOrder.partner_id));
    }

    @Test("Given a model class declaring public instance CRUD base method overrides; when records are created written unlinked and searched through CRUD entry points; then the Java layers run through the CRUD chain with invokeSuper while static declarations are rejected")
    public void modelClassCrudOverridesRunThroughCrudChain() throws Exception {
        modules.install("model_api_demo");
        Model noteModel = mgr.current().model("demo.note");
        eq(noteModel.methodKind("create"), MethodKind.UNDECLARED);
        eq(noteModel.methodChain("create").size(), 1);
        eq(noteModel.methodKind("write"), MethodKind.UNDECLARED);
        eq(noteModel.methodChain("search").size(), 1);
        Env env = env();
        ModelSet<DemoNote> notes = env.of(DemoNote.class);
        DemoNote n1 = notes.create(Map.of("name", "n1"));
        eq(n1.get(DemoNote.name), "n1:cls");
        DemoNote hidden = notes.create(Map.of("name", "hide-me"));
        eq(hidden.get(DemoNote.name), "hide-me:cls");
        eq(notes.search(List.of()).ids(), List.of(n1.id()));
        eq(notes.search(List.of(List.of("name", "=", "n1:cls"))).ids(), List.of(n1.id()));

        Throwable denied = fails(() -> env.invoke("demo.note", List.of(n1.id()), "write",
                List.of(n1.id()), Map.of("name", "deny")));
        isTrue(denied.getMessage().contains("write denied"));
        eq(env.invoke("demo.note", List.of(n1.id()), "write",
                List.of(n1.id()), Map.of("body", "ok")), true);
        eq(n1.get(DemoNote.body), "OK");

        DemoNote locked = notes.create(Map.of("name", "locked-1"));
        Throwable unlinkErr = fails(() -> env.invoke("demo.note", List.of(locked.id()),
                "unlink", List.of(locked.id())));
        isTrue(unlinkErr.getMessage().contains("cannot unlink"));
        eq(env.invoke("demo.note", List.of(n1.id()), "unlink", List.of(n1.id())), true);
        isNull(store.get("demo.note", n1.id()));
        assertCompileFails(CrudBaseModel.class, "CRUD base method must be a public instance method");
    }

    @Test("Given model classes annotated with transientModel expiration limits immutable and recNamesSearch; when installed and records are created written unlinked vacuumed and searched; then the flags drive existing ORM behaviors and invalid flags fail activation")
    public void modelFlagsExposeTransientImmutableAndRecNamesSearch() throws Exception {
        modules.install("model_api_demo");
        Model append = mgr.current().model("demo.append_only");
        isTrue(append.immutable);
        isFalse(append.transientModel);
        eq(append.recNamesSearch, List.of("name", "code"));
        Model wizard = mgr.current().model("demo.wizard");
        isTrue(wizard.transientModel);
        eq(wizard.transientMaxHours, 1);
        eq(wizard.transientMaxCount, 2);
        isTrue(wizard.fields.containsKey("create_date"));
        Model orderModel = mgr.current().model("demo.order");
        isFalse(orderModel.immutable);
        isFalse(orderModel.transientModel);
        isTrue(orderModel.recNamesSearch.isEmpty());

        Env env = env();
        DemoAppendOnly row = env.of(DemoAppendOnly.class)
                .create(Map.of("name", "append", "code", "XYZ-1"));
        Throwable writeErr = fails(() -> row.set(DemoAppendOnly.name, "changed"));
        isTrue(writeErr.getMessage().contains("immutable"));
        Throwable unlinkErr = fails(() -> env.unlink("demo.append_only", List.of(row.id())));
        isTrue(unlinkErr.getMessage().contains("immutable"));
        eq(env.nameSearch("demo.append_only", "XYZ", List.of(), 10).size(), 1);
        eq(env.nameSearch("demo.append_only", "append", List.of(), 10).size(), 1);

        DemoWizard w1 = env.of(DemoWizard.class).create(Map.of("name", "W1"));
        notNull(store.get("demo.wizard", w1.id()).get("create_date"));
        env.of(DemoWizard.class).create(Map.of("name", "W2"));
        env.of(DemoWizard.class).create(Map.of("name", "W3"));
        eq(env.transientVacuum("demo.wizard", System.currentTimeMillis() + 2 * 3_600_000L), 3);
        eq(env.search("demo.wizard", List.of()).size(), 0);

        assertCompileFails(InvalidRecNamesSearchModel.class, "invalid _rec_names_search field");
        assertCompileFails(ImmutableTransientModel.class, "immutable model cannot be transient");
        assertCompileFails(NegativeTransientHoursModel.class, "_transient_max_hours must be >= 0");
    }

    @Test("Given an installed developer model class with fields methods constraints relations and annotations; when the model API schema is generated through Java and JSON-RPC; then field method constraint relation and annotation metadata are exposed and invalid models are rejected")
    public void modelApiSchemaExposesMetadataThroughJavaApiAndRpc() throws Exception {
        modules.install("model_api_demo");
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "demo.order");
        eq(schema.get("schema_version"), 1);
        eq(schema.get("model"), "demo.order");
        eq(schema.get("rec_name"), "name");
        eq(((Map<?, ?>) schema.get("annotations")).get("annotation"), "Model");
        isTrue(String.valueOf(((Map<?, ?>) schema.get("annotations")).get("java_class"))
                .endsWith("DemoOrder"));
        Map<?, ?> fields = (Map<?, ?>) schema.get("fields");
        Map<?, ?> nameMeta = (Map<?, ?>) fields.get("name");
        eq(nameMeta.get("type"), "char");
        eq(nameMeta.get("required"), true);
        eq(nameMeta.get("label"), "Order Name");
        Map<?, ?> partnerMeta = (Map<?, ?>) fields.get("partner_id");
        eq(partnerMeta.get("type"), "many2one");
        eq(partnerMeta.get("comodel"), "demo.partner");
        eq(partnerMeta.get("relation"), "demo.partner");
        Map<?, ?> totalMeta = (Map<?, ?>) fields.get("java_total");
        eq(totalMeta.get("compute"), true);
        eq(totalMeta.get("compute_method"), "_compute_total");
        eq(totalMeta.get("depends"), List.of("qty", "amount"));
        eq(totalMeta.get("store"), true);
        eq(((Map<?, ?>) fields.get("java_live")).get("store"), false);
        Map<?, ?> methods = (Map<?, ?>) schema.get("methods");
        eq(((Map<?, ?>) methods.get("action_confirm")).get("kind"), "RECORD");
        eq(((Map<?, ?>) methods.get("count_orders")).get("kind"), "MODEL");
        List<?> constraints = (List<?>) schema.get("constraints");
        isTrue(constraints.stream().anyMatch(c -> c instanceof Map<?, ?> cm
                && "_check_amounts".equals(cm.get("method"))
                && List.of("qty", "amount").equals(cm.get("fields"))));
        Map<?, ?> noteMethods = (Map<?, ?>) ModelApiSchema.schema(mgr.current(), "demo.note")
                .get("methods");
        eq(((Map<?, ?>) noteMethods.get("create")).get("kind"), "UNDECLARED");
        eq(((Map<?, ?>) noteMethods.get("create")).get("layers"), 1);
        Map<String, Object> leadSchema = ModelApiSchema.schema(mgr.current(), "demo.lead");
        eq(leadSchema.get("inherits"), Map.of("demo.partner", "partner_id"));
        eq(leadSchema.get("transient"), false);
        eq(leadSchema.get("immutable"), false);

        String json = ModelApiSchema.json(mgr.current(), "demo.order");
        isTrue(json.startsWith("{"));
        eq(Json.object(json).get("model"), "demo.order");
        throwsOf(IllegalArgumentException.class,
                () -> ModelApiSchema.schema(mgr.current(), "missing.model"));
        Map<String, Object> all = ModelApiSchema.schema(mgr.current());
        isTrue(((Map<?, ?>) all.get("models")).containsKey("demo.order"));

        Map<?, ?> introspected = (Map<?, ?>) ((Map<?, ?>) ModelIntrospector.models(mgr)
                .get("models")).get("demo.order");
        eq(((Map<?, ?>) introspected.get("annotations")).get("annotation"), "Model");
        eq(introspected.get("immutable"), false);

        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);
        Object rpcSchema = Json.object(rpc.handleJsonRpc(
                rpcCall("demo.order", "jdm_model_schema", "[]")).json()).get("result");
        isTrue(rpcSchema instanceof Map<?, ?> m && "demo.order".equals(m.get("model")));
    }

    @Test("Given a model declaring void self-assigning compute methods, a multi-level compute chain and a static _inherit compute override; when records are created, written in batch and read; then void computes batch through flush, dependent computes run in rank order and the extension wraps the base compute through invokeSuper")
    public void voidComputeBatchSelfAssignmentAndInheritComputeExtensions() throws Exception {
        modules.install("model_api_demo");
        Model orderModel = mgr.current().model("demo.order");
        isTrue(orderModel.fields.get("summary").computeVoid);
        isTrue(orderModel.fields.get("summary_live").computeVoid);
        isFalse(orderModel.fields.get("java_total").computeVoid);
        eq(orderModel.fields.get("double_total").depends, List.of("java_total"));
        isTrue(mgr.current().rankOf("demo.order", "double_total")
                > mgr.current().rankOf("demo.order", "java_total"));
        isTrue(mgr.current().rankOf("demo.order", "java_total")
                > mgr.current().rankOf("demo.order", "qty"));

        Env env = env();
        ModelSet<DemoOrder> orders = env.of(DemoOrder.class);
        DemoOrder a = orders.create(Map.of("name", "A", "qty", 2, "amount", 1.5));
        numEq(a.get(DemoOrder.java_total), 3.0);
        numEq(a.get(DemoOrder.double_total), 6.0);
        eq(a.get(DemoOrder.summary), "A:2");
        eq(a.get(DemoOrder.summary_live), "A:2");
        eq(store.get("demo.order", a.id()).get("summary"), "A:2");
        isNull(store.get("demo.order", a.id()).get("summary_live"));

        DemoOrder b = orders.create(Map.of("name", "B", "qty", 1, "amount", 4.0));
        numEq(b.get(DemoOrder.double_total), 8.0);
        eq(b.get(DemoOrder.summary), "B:1");
        env.write("demo.order", List.of(a.id(), b.id()), Map.of("qty", 3));
        eq(store.get("demo.order", a.id()).get("summary"), "A:3");
        eq(store.get("demo.order", b.id()).get("summary"), "B:3");
        numEq(orders.browse(a.id()).get(DemoOrder.java_total), 4.5);
        numEq(orders.browse(a.id()).get(DemoOrder.double_total), 9.0);
        eq(orders.browse(a.id()).get(DemoOrder.summary_live), "A:3");

        modules.install("model_api_compute_ext");
        eq(mgr.current().model("demo.order").methodChain("_compute_total").size(), 2);
        Env extEnv = env();
        DemoOrder extended = extEnv.of(DemoOrder.class)
                .create(Map.of("name", "EXT", "qty", 1, "amount", 2.0));
        numEq(extended.get(DemoOrder.java_total), 12.0);
        numEq(extended.get(DemoOrder.double_total), 24.0);
        eq(extended.get(DemoOrder.summary), "EXT:1");
    }

    @Test("Given a model class overriding every CRUD base method, a model class with no overrides and a model class with a three-parameter name_search override; when typed accessors, ModelSet helpers and CRUD entry points run; then overrides and pass-through paths work, three-parameter name_search overrides receive four-argument calls and invalid CRUD arity fails compilation")
    public void crudOverridesCoverAllBaseMethodsTypedFacadesAndInheritance() throws Exception {
        modules.install("model_api_demo");
        Model noteModel = mgr.current().model("demo.note");
        for (String method : List.of("create", "write", "unlink", "read", "search",
                "search_count", "search_read", "read_group", "name_get", "name_search")) {
            eq(noteModel.methodKind(method), MethodKind.UNDECLARED);
            eq(noteModel.methodChain(method).size(), 1);
        }
        Env env = env();
        ModelSet<DemoNote> notes = env.of(DemoNote.class);
        DemoNote n1 = notes.create(Map.of("name", "n1", "body", "hello"));
        eq(n1.get(DemoNote.name), "n1:cls");
        eq(n1.get(DemoNote.body), "HELLO");
        DemoNote hidden = notes.create(Map.of("name", "hide-me", "body", "secret"));
        eq(hidden.get(DemoNote.body), "SECRET");
        eq(notes.search(List.of()).ids(), List.of(n1.id()));

        Throwable denied = fails(() -> n1.set(DemoNote.name, "deny"));
        isTrue(denied.getMessage().contains("write denied"));
        eq(n1.get(DemoNote.name), "n1:cls");
        n1.set(DemoNote.body, "lower");
        eq(n1.get(DemoNote.body), "LOWER");
        n1.write(Map.of("body", "mixed"));
        eq(n1.get(DemoNote.body), "MIXED");
        notes.write(List.of(n1.id()), Map.of("body", "batch"));
        eq(n1.get(DemoNote.body), "BATCH");

        List<Map<String, Object>> rows = n1.read("name", "body");
        eq(rows.size(), 1);
        eq(rows.get(0).get("body"), "BATCH");
        eq(notes.read(List.of(n1.id()), "body").get(0).get("body"), "BATCH");

        eq(n1.nameGet().get(0).get("name"), "N:n1:cls");
        eq(notes.nameGet(List.of(n1.id())).get(0).get("name"), "N:n1:cls");
        eq(notes.searchCount(List.of()), 12);
        eq(env.invoke("demo.note", List.of(), "search_count", List.of(), Map.of()), 12);

        Object searchRead = env.invoke("demo.note", List.of(), "search_read",
                List.of(), List.of("name", "body"), Map.of());
        isTrue(searchRead instanceof List<?>);
        eq(((List<?>) searchRead).size(), 2);
        for (Object row : (List<?>) searchRead)
            isTrue("BATCH".equals(((Map<?, ?>) row).get("body"))
                    || "SECRET".equals(((Map<?, ?>) row).get("body")));

        Object groups = env.invoke("demo.note", List.of(), "read_group",
                List.of("name"), List.of(), List.of(), Map.of());
        isTrue(groups instanceof List<?>);
        Throwable rgDenied = fails(() -> env.invoke("demo.note", List.of(), "read_group",
                List.of("name"), List.of(), List.of(List.of("name", "=", "boom")), Map.of()));
        isTrue(rgDenied.getMessage().contains("read_group denied"));

        Object found = env.invoke("demo.note", List.of(), "name_search",
                "n1", List.of(), 10, "ilike");
        isTrue(found instanceof List<?>);
        isFalse(((List<?>) found).isEmpty());
        for (Object row : (List<?>) found)
            isTrue(String.valueOf(((Map<?, ?>) row).get("name")).startsWith("S:"));
        Object padded = env.invoke("demo.note", List.of(), "name_search",
                "n1", List.of(), 10);
        isTrue(padded instanceof List<?>);
        isFalse(((List<?>) padded).isEmpty());
        isTrue(String.valueOf(((Map<?, ?>) ((List<?>) padded).get(0)).get("name"))
                .startsWith("S:"));

        DemoNote locked = notes.create(Map.of("name", "locked-1"));
        Throwable unlinkErr = fails(locked::unlink);
        isTrue(unlinkErr.getMessage().contains("cannot unlink"));
        notNull(store.get("demo.note", locked.id()));
        isTrue(n1.unlink());
        isNull(store.get("demo.note", n1.id()));
        isTrue(notes.unlink(List.of(hidden.id())));
        isNull(store.get("demo.note", hidden.id()));

        // Pass-through path: a model without CRUD overrides falls back to Env for every accessor.
        ModelSet<DemoParentOrder> plain = env.of(DemoParentOrder.class);
        DemoParentOrder plainRec = plain.create(Map.of("name", "P1"));
        eq(plainRec.get(DemoParentOrder.name), "P1");
        plainRec.set(DemoParentOrder.name, "P2");
        eq(plainRec.get(DemoParentOrder.name), "P2");
        plainRec.write(Map.of("name", "P3"));
        eq(plainRec.read("name").get(0).get("name"), "P3");
        eq(plain.read(List.of(plainRec.id()), "name").get(0).get("name"), "P3");
        eq(plainRec.nameGet().get(0).get("name"), "P3");
        eq(plain.nameGet(List.of(plainRec.id())).get(0).get("name"), "P3");
        eq(plain.search(List.of()).ids(), List.of(plainRec.id()));
        eq(plain.search(Query.of().domain(List.of(List.of("name", "=", "P3")))).ids(),
                List.of(plainRec.id()));
        eq(plain.searchCount(List.of()), 1);
        eq(plain.searchRead(List.of(), "name").size(), 1);
        eq(plain.searchRead(Query.of().domain(List.of()), "name").get(0).get("name"), "P3");
        isFalse(plain.readGroup(List.of("name"), List.of(), List.of()).isEmpty());
        isFalse(plain.nameSearch("P3", List.of(), 10).isEmpty());
        isFalse(plain.nameSearch("P3", List.of(), 10, "ilike").isEmpty());
        plain.write(List.of(plainRec.id()), Map.of("name", "P4"));
        isTrue(plainRec.unlink());
        isTrue(plain.unlink(List.of()));

        // Three-parameter name_search override receives four-argument CRUD calls by dropping the operator.
        ModelSet<DemoNameThree> three = env.of(DemoNameThree.class);
        DemoNameThree threeRec = three.create(Map.of("name", "alpha"));
        List<Map<String, Object>> threeFound = three.nameSearch("alp", List.of(), 10);
        isFalse(threeFound.isEmpty());
        eq(threeFound.get(0).get("name"), "T:alpha");
        eq(three.nameSearch("alp", List.of(), 10, "ilike").get(0).get("name"), "T:alpha");

        modules.install("model_api_ext");
        Model stacked = mgr.current().model("demo.note");
        eq(stacked.methodChain("create").size(), 2);
        eq(stacked.methodChain("search").size(), 2);
        Env extEnv = env();
        ModelSet<DemoNote> extNotes = extEnv.of(DemoNote.class);
        DemoNote created = extNotes.create(Map.of("name", "stacked"));
        eq(created.get(DemoNote.name), "stacked!:cls");
        isTrue(extNotes.search(List.of()).ids().contains(created.id()));
        assertCompileFails(BadCrudArityModel.class, "invalid parameter count");
    }

    @Test("Given installed models with typed relation fields; when relation accessors and write helpers receive existing, missing, wrong-comodel and foreign-Env values; then missing references and mismatches are rejected while typed helpers set and clear links")
    public void typedRelationAccessorsValidateExistenceAndWriteHelpers() throws Exception {
        modules.install("model_api_demo");
        Env env = env();
        DemoPartner partner = env.of(DemoPartner.class).create(Map.of("name", "Ada"));
        DemoPartner other = env.of(DemoPartner.class).create(Map.of("name", "Grace"));
        DemoTag tag = env.of(DemoTag.class).create(Map.of("label", "VIP"));
        DemoOrder order = env.of(DemoOrder.class)
                .create(Map.of("name", "REL-W", "partner_id", partner.id()));

        order.setMany2one(DemoOrder.partner_id, other);
        eq(order.getMany2one(DemoOrder.partner_id).id(), other.id());
        order.setMany2one(DemoOrder.partner_id, null);
        isNull(order.getMany2one(DemoOrder.partner_id));
        order.setRelated(DemoOrder.tag_ids, env.of(DemoTag.class).browse(tag.id()));
        eq(order.related(DemoOrder.tag_ids).ids(), List.of(tag.id()));
        order.setRelated(DemoOrder.tag_ids, null);
        isTrue(order.related(DemoOrder.tag_ids).isEmpty());

        Throwable wrongModel = fails(() -> order.setMany2one(DemoOrder.partner_id, tag));
        isTrue(wrongModel.getMessage().contains("expects a demo.partner record"));
        DemoPartner foreign = new Env(mgr.current(), store).of(DemoPartner.class)
                .create(Map.of("name", "Foreign"));
        Throwable foreignErr = fails(() -> order.setMany2one(DemoOrder.partner_id, foreign));
        isTrue(foreignErr.getMessage().contains("different Env"));
        Throwable wrongRelated = fails(() -> order.setRelated(DemoOrder.tag_ids,
                env.of(DemoPartner.class).browse(partner.id())));
        isTrue(wrongRelated.getMessage().contains("expects a demo.tag record"));
        Throwable scalar = fails(() -> order.setMany2one(DemoOrder.qty, other));
        isTrue(scalar.getMessage().contains("not a many2one field"));
        @SuppressWarnings({"unchecked", "rawtypes"})
        Record rawOrder = order;
        Throwable nonX2 = fails(() -> rawOrder.setRelated((Field) DemoOrder.partner_id, tag));
        isTrue(nonX2.getMessage().contains("not an x2many field"));

        store.put("demo.order", 9001, Map.of("id", 9001, "name", "ghost",
                "partner_id", 99999, "tag_ids", List.of(88888), "qty", 1));
        DemoOrder ghost = env.of(DemoOrder.class).browse(9001);
        Throwable missingM2o = fails(() -> ghost.getMany2one(DemoOrder.partner_id));
        isTrue(missingM2o.getMessage().contains("missing demo.partner record #99999"));
        Throwable missingRel = fails(() -> ghost.related(DemoOrder.tag_ids));
        isTrue(missingRel.getMessage().contains("missing demo.tag record #88888"));
    }

    @Test("Given installed model classes with static _inherit extensions from multiple addons; when the schema is generated through the Java API; then JSON Schema semantics and every annotation source expose the composed metadata")
    public void schemaExposesJsonSchemaAndAllAnnotationSources() throws Exception {
        modules.install("model_api_demo", "model_api_ext");
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "demo.note");
        eq(schema.get("json_schema_dialect"), ModelApiSchema.JSON_SCHEMA_DIALECT);
        isFalse(schema.containsKey("$schema"));
        List<?> sources = (List<?>) schema.get("annotation_sources");
        eq(sources.size(), 2);
        isTrue(sources.stream().anyMatch(src -> src instanceof Map<?, ?> m
                && "Model".equals(m.get("annotation"))
                && String.valueOf(m.get("java_class")).endsWith("DemoNote")
                && "model_api_demo".equals(m.get("module"))));
        isTrue(sources.stream().anyMatch(src -> src instanceof Map<?, ?> m
                && "Inherit".equals(m.get("annotation"))
                && String.valueOf(m.get("java_class")).endsWith("DemoNoteExt")
                && "model_api_ext".equals(m.get("module"))));
        Map<?, ?> introspected = (Map<?, ?>) ((Map<?, ?>) ModelIntrospector.models(mgr)
                .get("models")).get("demo.note");
        eq(((List<?>) introspected.get("annotation_sources")).size(), 2);
        Map<?, ?> js = (Map<?, ?>) schema.get("json_schema");
        eq(js.get("$schema"), ModelApiSchema.JSON_SCHEMA_DIALECT);
        eq(js.get("type"), "object");
        eq(js.get("additionalProperties"), false);
        List<?> required = (List<?>) js.get("required");
        isTrue(required.contains("name"));
        Map<?, ?> props = (Map<?, ?>) js.get("properties");
        eq(((Map<?, ?>) props.get("body")).get("type"), "string");

        Map<?, ?> orderJs = (Map<?, ?>) ModelApiSchema.schema(mgr.current(), "demo.order")
                .get("json_schema");
        Map<?, ?> orderProps = (Map<?, ?>) orderJs.get("properties");
        eq(((Map<?, ?>) orderProps.get("qty")).get("type"), "integer");
        eq(((Map<?, ?>) orderProps.get("amount")).get("type"), "number");
        eq(((Map<?, ?>) orderProps.get("active")).get("type"), "boolean");
        eq(((Map<?, ?>) orderProps.get("partner_id")).get("type"), "integer");
        eq(((Map<?, ?>) orderProps.get("partner_id")).get("x-comodel"), "demo.partner");
        Map<?, ?> tagsProp = (Map<?, ?>) orderProps.get("tag_ids");
        eq(tagsProp.get("type"), "array");
        eq(((Map<?, ?>) tagsProp.get("items")).get("type"), "integer");
        eq(((Map<?, ?>) orderProps.get("java_total")).get("x-computed"), true);
        List<?> orderRequired = (List<?>) orderJs.get("required");
        isTrue(orderRequired.contains("name"));
        isFalse(orderRequired.contains("java_total"));
        Map<?, ?> totalMeta = (Map<?, ?>) ((Map<?, ?>) ModelApiSchema.schema(mgr.current(), "demo.order")
                .get("fields")).get("summary");
        eq(totalMeta.get("compute_void"), true);

        List<ModelDef> noteDefs = mgr.current().defs().stream()
                .filter(d -> "demo.note".equals(d.target())).toList();
        List<ModelDef> decodedNotes = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(noteDefs));
        isTrue(decodedNotes.stream().anyMatch(d -> "model_api_ext".equals(d.module)
                && d.annotationSources.stream().anyMatch(src -> "Inherit".equals(src.annotation()))));
    }

    @Test("Given a read override whose body calls typed getters, a model class inheriting Java compute methods from public and package-private parent classes and a non-stored void compute; when records are read through typed accessors, getRaw, ModelSet helpers and batch reads; then overrides never recurse, helpers route through CRUD layers, inherited computes run and void non-stored computes batch once per read")
    public void readOverrideReentrancyModelSetHelpersParentComputeAndVoidBatchReads() throws Exception {
        modules.install("model_api_demo");
        Env env = env();
        ModelSet<DemoNote> notes = env.of(DemoNote.class);
        DemoNote n1 = notes.create(Map.of("name", "n1", "body", "hello"));
        eq(n1.get(DemoNote.name), "n1:cls");
        eq(n1.get(DemoNote.body), "HELLO");
        eq(n1.getRaw(DemoNote.body), "hello");
        List<Map<String, Object>> rows = n1.read("name", "body");
        eq(rows.size(), 1);
        eq(rows.get(0).get("name"), "n1:cls");
        eq(rows.get(0).get("body"), "HELLO");

        List<Map<String, Object>> searchRead = notes.searchRead(List.of(), "name", "body");
        eq(searchRead.size(), 1);
        eq(searchRead.get(0).get("body"), "HELLO");
        eq(notes.searchRead(Query.of().domain(List.of()), "name").size(), 1);
        List<Map<String, Object>> groups = notes.readGroup(List.of("name"), List.of(), List.of());
        isFalse(groups.isEmpty());
        eq(notes.readGroup(Query.of(), List.of("name"), List.of()).size(), groups.size());
        Throwable rgDenied = fails(() -> notes.readGroup(List.of("name"), List.of(),
                List.of(List.of("name", "=", "boom"))));
        isTrue(rgDenied.getMessage().contains("read_group denied"));
        List<Map<String, Object>> found = notes.nameSearch("n1", List.of(), 10);
        isFalse(found.isEmpty());
        isTrue(String.valueOf(found.get(0).get("name")).startsWith("S:"));
        isFalse(notes.nameSearch("n1", List.of(), 10, "ilike").isEmpty());

        DemoParentOrder parent = env.of(DemoParentOrder.class).create(Map.of("name", "P1"));
        numEq(parent.get(DemoParentOrder.parent_total), 19.5);
        numEq(((Number) store.get("demo.parent_order", parent.id()).get("parent_total"))
                .doubleValue(), 19.5);

        DemoPackageParentOrder packageParent = env.of(DemoPackageParentOrder.class)
                .create(Map.of("name", "PKG"));
        numEq(packageParent.get(DemoPackageParentOrder.package_parent_total), 7.5);
        numEq(((Number) store.get("demo.package_parent_order", packageParent.id())
                .get("package_parent_total")).doubleValue(), 7.5);

        DemoOrder a = env.of(DemoOrder.class).create(Map.of("name", "A", "qty", 1, "amount", 2.0));
        DemoOrder b = env.of(DemoOrder.class).create(Map.of("name", "B", "qty", 2, "amount", 3.0));
        DemoOrder.summaryLiveComputeCalls = 0;
        List<Map<String, Object>> orderRows = env.read("demo.order",
                List.of(a.id(), b.id()), List.of("name", "summary_live"));
        eq(orderRows.size(), 2);
        eq(DemoOrder.summaryLiveComputeCalls, 1);
        eq(orderRows.get(0).get("summary_live"), "A:1");
        eq(orderRows.get(1).get("summary_live"), "B:2");
        DemoOrder.summaryLiveComputeCalls = 0;
        List<Map<String, Object>> searched = env.searchRead("demo.order",
                Query.of().domain(List.of()), List.of("name", "summary_live"));
        eq(searched.size(), 2);
        eq(DemoOrder.summaryLiveComputeCalls, 1);
    }

    @Test("Given model classes with CRUD overrides using wrong parameter types or return types and compute methods returning incompatible types; when compiled; then compilation fails with IllegalArgumentException naming the method and incompatible type")
    public void compileTimeValidationOfCrudAndComputeSignatures() throws Exception {
        assertCompileFails(BadCrudParamModel.class, "invalid parameter type");
        assertCompileFails(BadCrudReturnModel.class, "invalid return type");
        assertCompileFails(BadComputeReturnModel.class, "incompatible with field");
        assertCompileFails(BadParentComputeModel.class, "incompatible with field");
        @SuppressWarnings({"unchecked", "rawtypes"})
        List<Class<? extends Record<?>>> valid = (List) List.of(ParentComputeDefModel.class);
        ModelDef def = ModelClassCompiler.compile("model_api_check", valid).get(0);
        isTrue(def.fields.stream().anyMatch(f -> "parent_total".equals(f.name)
                && "_compute_parent_total".equals(f.computeMethod)));
        isTrue(def.methods.containsKey("_compute_parent_total"));
    }

    @Test("Given installed model classes and the admin HTTP surface; when schema metadata is generated and the removed admin JDM route and action are requested; then schema metadata declares json_schema_dialect with $schema only in json_schema payloads, jdm_schema is rejected and the /admin/jdm route is unknown")
    public void schemaDialectAndRemovedAdminJdmRoute() throws Exception {
        modules.install("model_api_demo", "model_api_ext");
        RpcServer rpc = new RpcServer(mgr, store, modules, true, true, true);
        eq(rpc.handleAdmin(Json.stringify(Map.of("action", "jdm_schema"))).status(), 400);
        eq(rpc.handleController("GET", "/admin/jdm", null, null).status(), 404);

        Map<String, Object> doc = ModelApiSchema.schema(mgr.current());
        eq(doc.get("kind"), "model_api_index");
        eq(doc.get("json_schema_dialect"), ModelApiSchema.JSON_SCHEMA_DIALECT);
        isFalse(doc.containsKey("$schema"));
        Map<?, ?> note = (Map<?, ?>) ModelApiSchema.schema(mgr.current(), "demo.note");
        isFalse(note.containsKey("$schema"));
        eq(note.get("json_schema_dialect"), ModelApiSchema.JSON_SCHEMA_DIALECT);
        eq(((Map<?, ?>) note.get("json_schema")).get("$schema"),
                ModelApiSchema.JSON_SCHEMA_DIALECT);
    }

    @Test("Given the new developer model API production sources and browser assets; when inspected; then only pure JDK reflection and existing core APIs are used with no third-party dependency or codegen and browser assets remain untouched")
    public void implementationUsesPureJdkReflectionWithoutCodegenOrWebChanges() throws Exception {
        String[] files = {
                "src/jodoo/core/model/ModelAttributes.java",
                "src/jodoo/core/model/SqlConstraint.java",
                "src/jodoo/core/model/Constraint.java",
                "src/jodoo/core/model/Field.java",
                "src/jodoo/core/model/fields.java",
                "src/jodoo/core/orm/Record.java",
                "src/jodoo/core/orm/ModelSet.java",
                "src/jodoo/core/orm/RecordAdapters.java",
                "src/jodoo/core/module/ModelClassCompiler.java"
        };
        for (String path : files) {
            String source = Files.readString(Path.of(path));
            for (String forbidden : List.of("javax.tools", "JavaCompiler", "java.lang.reflect.Proxy",
                    "InvocationHandler", "org.objectweb", "javax.script", "ScriptEngine")) {
                isFalse(source.contains(forbidden), path + " must not contain " + forbidden);
            }
            for (String line : source.split("\\R")) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("import ")) continue;
                isTrue(trimmed.startsWith("import java.") || trimmed.startsWith("import jodoo."),
                        path + " has a non-JDK import: " + trimmed);
            }
        }
        isFalse(Files.exists(Path.of("pom.xml")));
        isFalse(Files.exists(Path.of("build.gradle")));
        List<AddonPackage.Asset> assets = AddonPackage.assets("web");
        isFalse(assets.isEmpty());
        for (AddonPackage.Asset asset : assets) {
            String lower = asset.path().toLowerCase();
            isFalse(lower.contains("jdm"), "browser assets must not include JDM files");
            isFalse(lower.contains("model_api"), "browser assets must not include JDM files");
        }
        try (var stream = Files.walk(Path.of("addons/web/static"))) {
            for (Path file : stream.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (!(name.endsWith(".js") || name.endsWith(".xml"))) continue;
                String content = Files.readString(file);
                isFalse(content.contains("jodoo.core.model"), file + " must not reference JDM");
                isFalse(content.contains("RecordAdapters"), file + " must not reference JDM");
            }
        }
    }

    private static void assertCompileFails(Class<?> cls, String messagePart) {
        @SuppressWarnings({"unchecked", "rawtypes"})
        List<Class<? extends Record<?>>> list = (List) List.of(cls);
        Throwable error = throwsOf(IllegalArgumentException.class,
                () -> ModelClassCompiler.compile("model_api_check", list));
        if (messagePart != null)
            isTrue(String.valueOf(error.getMessage()).contains(messagePart),
                    "expected <" + messagePart + "> in: " + error.getMessage());
    }

    public static class TypedModel extends Record<TypedModel> {
    public static final String _name = "demo.typed";
        public static final Field<String> s = fields.Char();
        public static final Field<String> t = fields.Text();
        public static final Field<String> h = fields.Html();
        public static final Field<Integer> i = fields.Integer();
        public static final Field<Double> f = fields.Float();
        public static final Field<Double> m = fields.Monetary();
        public static final Field<Boolean> b = fields.Boolean();
        public static final Field<String> d = fields.Date();
        public static final Field<String> dt = fields.DateTime();
        public static final Field<String> sel = fields.Selection("a", "b")
                .selectionLabel("a", "A");
        public static final Field<Integer> m2o = fields.Many2one(DemoPartner.class);
        public static final Field<List<Integer>> o2m =
                fields.One2many(DemoOrderLine.class, "order_id");
        public static final Field<List<Integer>> m2m = fields.Many2many(DemoTag.class);
        public static final Field<String> bin = fields.Binary();
        public static final Field<String> img = fields.Image();
        public static final Field<Object> js = fields.Json();
        public static final Field<String> geo = fields.Geometry()
                .srid(3857).geometryType("POINT");
        public static final Field<String> ref = fields.Reference();
        public static final Field<Double> calc = fields.Float().compute("i * f", "i", "f");
        public static final Field<String> tagged = fields.Char().required()
                .label("Tag").groups("base.group_system").translate()
                .store(false).track();
        public static final Field<String> masked = fields.Char()
                .mask("email").protect("tokenize", "k1");
        public static final Field<Double> money = fields.Monetary()
                .precision("Product Price").currencyField("cur");
        public static final Field<Integer> ren = fields.Integer()
                .ondelete(jodoo.core.meta.OnDelete.RESTRICT);
        public static final Field<String> comp = fields.Char().companyDependent();
        public static final Field<String> def = fields.Char().defaultValue("x");
    }

    public static class PlainRecordClass extends Record<PlainRecordClass> {}

    public static class AbsentModelClass extends Record<AbsentModelClass> {
    public static final String _name = "demo.absent";
    }

    public static class NoAnnotationModel extends Record<NoAnnotationModel> {}

    public abstract static class AbstractModelClass extends Record<AbstractModelClass> {
    public static final String _name = "badjdm.abstract";
    }

    public static class NoPublicCtorModel extends Record<NoPublicCtorModel> {
    public static final String _name = "badjdm.ctor";
        public NoPublicCtorModel(int value) {}
    }

    public static class InvalidModelNameModel extends Record<InvalidModelNameModel> {
    public static final String _name = "Bad.Model";
    }

    static class PackagePrivateModel extends Record<PackagePrivateModel> {
    public static final String _name = "badjdm.package";
    }

    public class NonStaticInnerModel extends Record<NonStaticInnerModel> {
    public static final String _name = "badjdm.inner";
    }

    public static class InvalidFieldIdentifier extends Record<InvalidFieldIdentifier> {
    public static final String _name = "badjdm.field";
        public static final Field<String> BadName = fields.Char();
    }

    public static class NullFieldDescriptor extends Record<NullFieldDescriptor> {
    public static final String _name = "badjdm.nullfield";
        public static final Field<String> name = null;
    }

    public static class OverloadedModel extends Record<OverloadedModel> {
    public static final String _name = "badjdm.overload";
        public void action_x() {}
        public void action_x(int value) {}
    }

    public static class CrudBaseModel extends Record<CrudBaseModel> {
    public static final String _name = "badjdm.crud";
        public static int create(Env env, Map<String, Object> vals) { return 0; }
    }

    public static class BadCrudArityModel extends Record<BadCrudArityModel> {
    public static final String _name = "badjdm.crudarity";
        public int create(Map<String, Object> vals, int extra) { return 0; }
    }

    public static class StaticWithoutEnv extends Record<StaticWithoutEnv> {
    public static final String _name = "badjdm.static";
        public static void action_x(String value) {}
    }

    public static class UnsupportedParamModel extends Record<UnsupportedParamModel> {
    public static final String _name = "badjdm.param";
        public void action_x(java.time.Instant value) {}
    }

    public static class InvalidMethodNameModel extends Record<InvalidMethodNameModel> {
    public static final String _name = "badjdm.method";
        public void ActionX() {}
    }

    public static class StaticConstraintModel extends Record<StaticConstraintModel> {
    public static final String _name = "badjdm.staticcons";
        public static final Field<Integer> qty = fields.Integer();
        @jodoo.core.model.Constraint("qty")
        public static void _check_qty() {}
    }

    public static class PrivateConstraintModel extends Record<PrivateConstraintModel> {
    public static final String _name = "badjdm.privatecons";
        public static final Field<Integer> qty = fields.Integer();
        @jodoo.core.model.Constraint("qty")
        private void _check_qty() {}
    }

    public static class EmptyConstraintModel extends Record<EmptyConstraintModel> {
    public static final String _name = "badjdm.emptycons";
        public static final Field<Integer> qty = fields.Integer();
        @jodoo.core.model.Constraint({})
        public void _check_qty() {}
    }

    public static class BadFieldConstraintModel extends Record<BadFieldConstraintModel> {
    public static final String _name = "badjdm.badfieldcons";
        public static final Field<Integer> qty = fields.Integer();
        @jodoo.core.model.Constraint("BadField")
        public void _check_qty() {}
    }

    public static class DuplicateFieldConstraintModel extends Record<DuplicateFieldConstraintModel> {
    public static final String _name = "badjdm.dupfieldcons";
        public static final Field<Integer> qty = fields.Integer();
        @jodoo.core.model.Constraint({"qty", "qty"})
        public void _check_qty() {}
    }

    public static class MissingComputeMethodModel extends Record<MissingComputeMethodModel> {
    public static final String _name = "badjdm.missingcompute";
        public static final Field<Double> total = fields.Float().computeMethod("missing_method");
    }

    public static class StaticComputeMethodModel extends Record<StaticComputeMethodModel> {
    public static final String _name = "badjdm.staticcompute";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        public static Double _compute_x(Env env) { return 0.0; }
    }

    public static class ArgsComputeMethodModel extends Record<ArgsComputeMethodModel> {
    public static final String _name = "badjdm.argcompute";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        public Double _compute_x(int value) { return (double) value; }
    }

    public static class VoidComputeMethodModel extends Record<VoidComputeMethodModel> {
    public static final String _name = "badjdm.voidcompute";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        public void _compute_x() {}
    }

    public static class InvalidRecNamesSearchModel extends Record<InvalidRecNamesSearchModel> {
    public static final String _name = "badjdm.recnames";
    public static final String[] _rec_names_search = {"Bad Field"};
    }

    public static class ImmutableTransientModel extends Record<ImmutableTransientModel> {
    public static final String _name = "badjdm.immtrans";
    public static final boolean _transient = true;
    public static final boolean _immutable = true;
    }

    public static class NegativeTransientHoursModel extends Record<NegativeTransientHoursModel> {
    public static final String _name = "badjdm.negtime";
    public static final int _transient_max_hours = -1;
    }

    public static class ExtensionDelegatesModel extends Record<ExtensionDelegatesModel> {
    public static final String _inherit = "demo.partner";
    public static final Map<String, String> _inherits = Map.of("demo.tag", "tag_id");
        public static final Field<Integer> tag_id = fields.Many2one(DemoTag.class);
    }

    public static class BadModelInheritsModel extends Record<BadModelInheritsModel> {
    public static final String _name = "badjdm.inheritsmodel";
    public static final Map<String, String> _inherits = Map.of("Bad Model", "partner_id");
        public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);
    }

    public static class BadFieldInheritsModel extends Record<BadFieldInheritsModel> {
    public static final String _name = "badjdm.inheritsfield";
    public static final Map<String, String> _inherits = Map.of("demo.partner", "BadField");
        public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);
    }

    public static class DuplicateDelegateFieldInherits extends Record<DuplicateDelegateFieldInherits> {
        public static final String _name = "badjdm.inheritsdupfield";
        public static final Map<String, String> _inherits =
                Map.of("demo.partner", "partner_id", "demo.tag", "partner_id");
        public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);
    }

    public static class AbstractInheritsModel extends Record<AbstractInheritsModel> {
        public static final String _name = "badjdm.abstractinherits";
        public static final boolean _abstract = true;
        public static final Map<String, String> _inherits = Map.of("demo.partner", "partner_id");
        public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);
    }

    public static class BadCrudParamModel extends Record<BadCrudParamModel> {
    public static final String _name = "badjdm.crudparam";
        public int create(String vals) { return 0; }
    }

    public static class BadCrudReturnModel extends Record<BadCrudReturnModel> {
    public static final String _name = "badjdm.crudreturn";
        public String search(List<Object> domain, Map<String, Object> kw) { return ""; }
    }

    public static class BadComputeReturnModel extends Record<BadComputeReturnModel> {
    public static final String _name = "badjdm.computereturn";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        public String _compute_x() { return "x"; }
    }

    public abstract static class BadParentComputeBase<T extends BadParentComputeBase<T>>
            extends Record<T> {
        public String _compute_parent_bad() { return "bad"; }
    }

    public static class BadParentComputeModel extends BadParentComputeBase<BadParentComputeModel> {
    public static final String _name = "badjdm.badparentcompute";
        public static final Field<Double> parent_total =
                fields.Float().computeMethod("_compute_parent_bad");
    }

    public abstract static class ParentComputeDefBase<T extends ParentComputeDefBase<T>>
            extends Record<T> {
        public Double _compute_parent_total() { return 42.0; }
    }

    public static class ParentComputeDefModel extends ParentComputeDefBase<ParentComputeDefModel> {
    public static final String _name = "badjdm.parentcomputeok";
        public static final Field<Double> parent_total =
                fields.Float().computeMethod("_compute_parent_total", "name");
    }

    public static class EmptyDependsModel extends Record<EmptyDependsModel> {
    public static final String _name = "badjdm.emptydepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({})
        public Double _compute_x() { return 0.0; }
    }

    public static class InvalidDependsFieldModel extends Record<InvalidDependsFieldModel> {
    public static final String _name = "badjdm.invaliddepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"Bad Field"})
        public Double _compute_x() { return 0.0; }
    }

    public static class DuplicateDependsFieldModel extends Record<DuplicateDependsFieldModel> {
    public static final String _name = "badjdm.dupdepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"qty", "qty"})
        public Double _compute_x() { return 0.0; }
    }

    public static class PrivateDependsModel extends Record<PrivateDependsModel> {
    public static final String _name = "badjdm.privdepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"total"})
        private Double _compute_x() { return 0.0; }
    }

    public static class StaticDependsModel extends Record<StaticDependsModel> {
    public static final String _name = "badjdm.staticdepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"total"})
        public static Double _compute_x() { return 0.0; }
    }

    public static class ArgsDependsModel extends Record<ArgsDependsModel> {
    public static final String _name = "badjdm.argdepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"total"})
        public Double _compute_x(int value) { return (double) value; }
    }

    public static class CanonicalDependsModel extends Record<CanonicalDependsModel> {
    public static final String _name = "badjdm.canonicaldepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"total"})
        public void write() {}
    }

    public static class UnboundDependsModel extends Record<UnboundDependsModel> {
    public static final String _name = "badjdm.unbounddepends";
        public static final Field<String> name = fields.Char();
        @jodoo.core.model.depends({"name"})
        public Double _compute_unused() { return 0.0; }
    }

    public static class UnknownDependsFieldModel extends Record<UnknownDependsFieldModel> {
    public static final String _name = "badjdm.unknowndepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"missing"})
        public Double _compute_x() { return 0.0; }
    }

    public static class SelfDependsModel extends Record<SelfDependsModel> {
    public static final String _name = "badjdm.selfdepends";
        public static final Field<Double> total = fields.Float().computeMethod("_compute_x");
        @jodoo.core.model.depends({"total"})
        public Double _compute_x() { return 0.0; }
    }

    public static class CyclicDependsModel extends Record<CyclicDependsModel> {
    public static final String _name = "badjdm.cyclicdepends";
        public static final Field<Double> a = fields.Float().computeMethod("_compute_a");
        public static final Field<Double> b = fields.Float().computeMethod("_compute_b");
        @jodoo.core.model.depends({"b"})
        public Double _compute_a() { return 0.0; }
        @jodoo.core.model.depends({"a"})
        public Double _compute_b() { return 0.0; }
    }

    public static class UnboundDependsExtModel extends Record<UnboundDependsExtModel> {
    public static final String _inherit = "demo.depends";
        @jodoo.core.model.depends({"qty"})
        public Double _compute_missing() { return 0.0; }
    }

    public static class NonStaticInheritAttrModel extends Record<NonStaticInheritAttrModel> {
        public final String _inherit = "attr.base";
    }

    public static class NullInheritAttrModel extends Record<NullInheritAttrModel> {
        public static final String _inherit = null;
    }

    public static class BadTypeInheritAttrModel extends Record<BadTypeInheritAttrModel> {
        public static final Object _inherit = 42;
    }

    public static class EmptyInheritAttrModel extends Record<EmptyInheritAttrModel> {
        public static final String[] _inherit = {};
    }

    public static class InvalidInheritModelAttrModel extends Record<InvalidInheritModelAttrModel> {
        public static final String _inherit = "Bad Model";
    }

    public static class DuplicateInheritModelAttrModel extends Record<DuplicateInheritModelAttrModel> {
    public static final String _name = "badjdm.dupattr";
        public static final String[] _inherit = {"attr.base", "attr.base"};
    }

    public static class BadTypeInheritsAttrModel extends Record<BadTypeInheritsAttrModel> {
    public static final String _name = "badjdm.badinheritsattr";
        public static final String _inherits = "attr.partner:partner_id";
    }

    public static class InvalidInheritsEntryAttrModel extends Record<InvalidInheritsEntryAttrModel> {
    public static final String _name = "badjdm.badentryinheritsattr";
        public static final Map<String, Object> _inherits = Map.of("attr.partner", 3);
    }

    public static class NonStaticNameAttrModel extends Record<NonStaticNameAttrModel> {
        public final String _name = "badjdm.nonstaticname";
    }

    public static class NullNameAttrModel extends Record<NullNameAttrModel> {
        public static final String _name = null;
    }

    public static class BadTypeNameAttrModel extends Record<BadTypeNameAttrModel> {
        public static final Object _name = 42;
    }

    public static class InvalidNameAttrModel extends Record<InvalidNameAttrModel> {
        public static final String _name = "Bad Model";
    }
}
