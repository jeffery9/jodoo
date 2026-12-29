package jodoo.core.bdd;

import java.util.Map;
import jodoo.addons.model_api_parity.models.ParityBatch;
import jodoo.addons.model_api_parity.models.ParityDisplay;
import jodoo.addons.model_api_parity.models.ParityNoName;
import jodoo.addons.model_api_parity.models.ParitySearchable;
import jodoo.addons.model_api_parity.models.ParitySchema;
import jodoo.addons.model_api_parity.models.ParityCalc;
import jodoo.addons.model_api_parity.models.ParityContext;
import jodoo.addons.model_api_parity.models.ParityMethod;
import jodoo.addons.model_api_meth_demo.models.ParityMeth;
import jodoo.addons.model_api_parity.models.ParityFacade;
import jodoo.addons.model_api_parity.models.ParityGrouped;
import jodoo.addons.model_api_parity.models.ParityHolder;
import jodoo.addons.model_api_parity.models.ParityItem;
import jodoo.addons.model_api_parity.models.ParityLead;
import jodoo.addons.model_api_parity.models.ParityInverse;
import jodoo.addons.model_api_parity.models.ParityOnchange;
import jodoo.addons.model_api_parity.models.ParityOnchangeCanonical;
import jodoo.addons.model_api_parity.models.ParityOnchangeLayer;
import jodoo.addons.model_api_parity.models.ParityOnchangeTyped;
import jodoo.addons.model_api_parity.models.ParityPartner;
import jodoo.addons.model_api_parity.models.ParityPerItem;
import jodoo.addons.model_api_parity.models.ParityRawGroup;
import jodoo.addons.model_api_parity.models.ParityTag;
import jodoo.addons.model_api_parity_ext.models.ParityFacadeExt;
import jodoo.addons.model_api_parity_ext.models.ParityOnchangeCanonicalExt;
import jodoo.addons.model_api_parity_ext.models.ParityOnchangeLayerExt;
import jodoo.addons.model_api_parity_ext.models.ParityOnchangeTypedExt;
import jodoo.addons.model_api_parity_ext.models.ParityRawGroupExt;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.expr.Domain;
import jodoo.core.meta.DeclarativeModelDefCodec;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.meta.OnDelete;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Command;
import jodoo.core.model.Field;
import jodoo.core.model.Kwargs;
import jodoo.core.model.Onchange;
import jodoo.core.model.Private;
import jodoo.core.model.Readonly;
import jodoo.core.model.depends_context;
import jodoo.core.model.ondelete;
import jodoo.core.model.ModelApiSchema;
import jodoo.core.model.ReferenceValue;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModelClassCompiler;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.ModelSet;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResDefs;
import jodoo.core.runtime.FakeJdbc;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.worker.WorkerDefs;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/developer_model_api_parity.feature. */
public class DeveloperModelApiParityBddTest {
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

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    /** Domain leaf allowing null expected values, unlike List.of. */
    private static List<Object> leaf(Object... parts) {
        return Arrays.asList(parts);
    }

    private static List<Integer> ints(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof Collection<?> col)
            for (Object item : col)
                if (item instanceof Number n) out.add(n.intValue());
        return out;
    }

    private static int indexOfField(List<FieldDef> fields, String name) {
        for (int i = 0; i < fields.size(); i++)
            if (name.equals(fields.get(i).name)) return i;
        return -1;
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

    private static void assertActivationFails(ModelDef def, String messagePart) {
        Throwable error = throwsOf(IllegalArgumentException.class,
                () -> new RegistryManager(List.of(def)));
        if (messagePart != null)
            isTrue(String.valueOf(error.getMessage()).contains(messagePart),
                    "expected <" + messagePart + "> in: " + error.getMessage());
    }

    private static AccessControl aclDeny(String denyModel, String denyMode, Set<String> visible) {
        return new AccessControl() {
            @Override public void checkModel(Env env, String model, String mode) {
                if (denyModel != null && denyModel.equals(model) && denyMode.equals(mode))
                    throw new AccessError(model, mode, env.uid, List.of());
            }
            @Override public void checkFields(Env env, String model, Collection<String> fields,
                                              String mode) { }
            @Override public Set<String> visibleFields(Env env, String model) {
                if (visible != null) return visible;
                return env.reg.model(model).fields.keySet();
            }
            @Override public void checkRecords(Env env, String model, Collection<Integer> ids,
                                               String mode) { }
            @Override public void checkCreate(Env env, String model, int newId) { }
            @Override public List<Object> ruleDomain(Env env, String model, String mode) {
                return List.of();
            }
        };
    }

    private RpcServer rpcServer(AccessControl acl) {
        return new RpcServer(mgr, store, modules, true, true, true, null, acl, null);
    }

    private Object rpcWith(RpcServer srv, int uid, String model, String method,
                           List<?> args, Map<String, Object> kwargs) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("model", model);
        params.put("method", method);
        params.put("args", args);
        params.put("kwargs", kwargs == null ? Map.of() : kwargs);
        params.put("context", Map.of("uid", uid));
        String body = Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", params));
        RpcServer.Reply reply = srv.handleJsonRpc(body);
        Map<String, Object> parsed = Json.object(reply.json());
        if (reply.status() != 200)
            throw new IllegalArgumentException(String.valueOf(parsed.get("error")));
        return parsed.get("result");
    }

    private Object rpc(int uid, String model, String method, List<?> args,
                       Map<String, Object> kwargs) {
        return rpcWith(rpcServer(null), uid, model, method, args, kwargs);
    }

    private int partner(Env env, String name, String email, String code) throws Exception {
        return env.create("parity.partner", map("name", name, "email", email, "code", code));
    }

    private void withJdbc(String name, JdbcWork work) throws Exception {
        String url = FakeJdbc.url(name);
        FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            work.run(Env.bootstrap(mgr.current(), new JdbcStore(pool)));
        }
    }

    @FunctionalInterface
    private interface JdbcWork {
        void run(Env env) throws Exception;
    }

    @Test("Given model classes extending a non-model Java superclass declaring static Field descriptors; when compiled and an invalid duplicate field is declared; then base fields precede subclass fields in composed metadata and duplicates fail activation")
    public void decl001FieldsInheritThroughNonModelSuperclasses() throws Exception {
        ModelDef def = ModelClassCompiler.compile("model_api_check", List.of(ParityItem.class)).get(0);
        eq(def.fields.get(0).name, "base_note");
        isTrue(indexOfField(def.fields, "base_note") < indexOfField(def.fields, "name"));
        eq(def.fields.get(0).help, "Inherited field help");
        isTrue(def.methods.containsKey("inherited_action"));

        eq(modules.install("model_api_parity"), List.of("model_api_parity"));
        jodoo.core.meta.Model item = mgr.current().model("parity.item");
        List<String> order = item.fieldOrder();
        eq(order.get(0), "base_note");
        isTrue(order.indexOf("base_note") < order.indexOf("name"));

        Env env = env();
        int id = env.create("parity.item", map("name", "Item", "base_note", "B"));
        eq(env.invoke("parity.item", List.of(id), "inherited_action"), "base:B");

        assertCompileFails(DuplicateFieldModel.class, "duplicate model field name");
        assertCompileFails(DuplicateInheritedFieldModel.class, "duplicate model field base_note");
    }

    @Test("Given a static _inherit extension declaring non-structural model attributes and a conflicting extension; when the addon is installed and the conflicting extension is composed; then the target gains the attributes while a conflicting singleton attribute fails before publication")
    public void decl002InheritAdditiveAttributesAndConflicts() throws Exception {
        modules.install("model_api_parity");
        eq(modules.install("model_api_parity_ext"), List.of("model_api_parity_ext"));
        jodoo.core.meta.Model ext = mgr.current().model("parity.extendable");
        eq(ext.recName, "code");
        eq(ext.description, "Extended parity model");
        eq(ext.order, "code asc");
        isTrue(ext.logAccess);
        isTrue(ext.immutable);
        eq(ext.recNamesSearch, List.of("name"));
        eq(ext.sqlConstraints.size(), 1);
        eq(ext.sqlConstraints.get(0).name(), "parity_extendable_code_uniq");
        eq(ext.sqlConstraints.get(0).fields(), List.of("code"));
        eq(ext.sqlConstraints.get(0).message(), "Code must be unique");
        eq(ext.fields.get("note").help, "Extension note");

        Env env = env();
        int id = env.create("parity.extendable", map("name", "N", "code", "C"));
        eq(env.invoke("parity.extendable", List.of(id), "ext_label"), "C:null");
        Throwable immutable = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.extendable", List.of(id), map("note", "x")));
        isTrue(String.valueOf(immutable.getMessage()).contains("records are immutable"),
                immutable.getMessage());

        long generation = mgr.generation();
        Throwable conflict = throwsOf(IllegalArgumentException.class,
                () -> modules.install("model_api_parity_conflict"));
        isTrue(String.valueOf(conflict.getMessage())
                .contains("conflicting recName on parity.extendable"), conflict.getMessage());
        eq(mgr.generation(), generation);
        isFalse(modules.installed().contains("model_api_parity_conflict"));
        eq(mgr.current().model("parity.extendable").description, "Extended parity model");

        assertCompileFails(AbstractExtensionModel.class, "abstract model cannot extend an existing model");
        assertCompileFails(ImmutableTransientInheritModel.class, "immutable model cannot be transient");
        assertCompileFails(NegativeTransientInheritModel.class, "_transient_max_hours must be >= 0");
        assertCompileFails(BadSqlConstraintNameModel.class, "invalid sql constraint name");
        assertCompileFails(EmptySqlConstraintFieldsModel.class, "sql constraint must list fields");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(UnknownSqlFieldModel.class)).get(0),
                "unknown sql constraint field missing on parity.sql_bad");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(NonScalarSqlFieldModel.class)).get(0),
                "sql constraint field must be a stored scalar");

        modules.uninstall("model_api_parity_ext");
        jodoo.core.meta.Model reverted = mgr.current().model("parity.extendable");
        isNull(reverted.description);
        isNull(reverted.order);
        isFalse(reverted.logAccess);
        isFalse(reverted.immutable);
        isNull(reverted.fields.get("note"));
        eq(reverted.recName, "name");
    }

    private static void seedOrderItems(Env env) throws Exception {
        env.create("parity.item", map("name", "A", "rank", 20));
        env.create("parity.item", map("name", "B", "rank", 10));
        env.create("parity.item", map("name", "A", "rank", 10));
        env.create("parity.item", map("name", "A", "rank", 10));
    }

    @Test("Given a model declaring a default order over stored fields and an invalid order declaration; when records are searched with and without an explicit order; then default order applies with deterministic id tie-breaks, explicit order overrides it, and invalid order fails activation")
    public void decl003DefaultOrderAndValidation() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        seedOrderItems(env);
        eq(env.search("parity.item", List.of()), List.of(3, 4, 2, 1));
        eq(env.search("parity.item", Query.of().order("name desc")), List.of(2, 1, 3, 4));
        eq(env.search("parity.item", Query.of().order("rank asc, name desc")), List.of(2, 3, 4, 1));
        eq(env.search("parity.item", Query.of().limit(2)), List.of(3, 4));
        eq(env.search("parity.item", Query.of().offset(1).limit(2)), List.of(4, 2));

        long generation = mgr.generation();
        Throwable bad = throwsOf(IllegalArgumentException.class,
                () -> modules.install("model_api_parity_bad"));
        isTrue(String.valueOf(bad.getMessage()).contains("unknown order field missing_field"),
                bad.getMessage());
        eq(mgr.generation(), generation);

        assertActivationFails(ModelDef.define("check", "parity.bad_order_syntax")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .order("name sideways").build(), "invalid order clause");
        assertActivationFails(ModelDef.define("check", "parity.bad_order_nostore")
                .field(FieldDef.of("name", FieldType.CHAR).store(false).build())
                .order("name asc").build(), "order field is not stored");
        assertActivationFails(ModelDef.define("check", "parity.bad_order_path")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .order("name.foo asc").build(), "order path is not relational");

        ModelDef partnerDef = ModelDef.define("check", "w.order_partner")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build();
        ModelDef itemDef = ModelDef.define("check", "w.order_item")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                        .comodel("w.order_partner").build())
                .order("partner_id.name asc").build();
        RegistryManager pathMgr = RegistryPresets.withResModels(List.of(partnerDef, itemDef));
        Env pathEnv = Env.bootstrap(pathMgr.current(), new MemoryStore());
        int pB = pathEnv.create("w.order_partner", Map.of("name", "B"));
        int pA = pathEnv.create("w.order_partner", Map.of("name", "A"));
        int iB = pathEnv.create("w.order_item", map("name", "ib", "partner_id", pB));
        int iA1 = pathEnv.create("w.order_item", map("name", "ia1", "partner_id", pA));
        int iA2 = pathEnv.create("w.order_item", map("name", "ia2", "partner_id", pA));
        eq(pathEnv.search("w.order_item", List.of()), List.of(iA1, iA2, iB));

        Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
        seedOrderItems(mem);
        withJdbc("parity-order", jdbc -> {
            seedOrderItems(jdbc);
            eq(jdbc.search("parity.item", List.of()), mem.search("parity.item", List.of()));
            eq(jdbc.search("parity.item", Query.of().order("name desc")),
                    mem.search("parity.item", Query.of().order("name desc")));
            eq(jdbc.search("parity.item", Query.of().limit(2)),
                    mem.search("parity.item", Query.of().limit(2)));
        });
    }

    @Test("Given a model declaring parentStore with a self-referential parent_id, a model declaring parentStore with an explicit _parent_name field, and invalid or extension-changing parentStore and _parent_name declarations; when records are created, moved and unlinked on Memory and JDBC stores; then parent_name defaults to parent_id or uses the declared field, parent_path is added and maintained for that hierarchy, hierarchy domains agree across stores, and invalid or extension-changing declarations fail before publication")
    public void decl006ParentStoreMaintainsParentPath() throws Exception {
        modules.install("model_api_parity");
        jodoo.core.meta.Model node = mgr.current().model("parity.node");
        isTrue(node.parentStore);
        eq(node.parentName, "parent_id");
        FieldDef path = node.fields.get("parent_path");
        notNull(path);
        eq(path.type, FieldType.CHAR);
        isTrue(path.readonly);
        isFalse(path.copy);

        jodoo.core.meta.Model tree = mgr.current().model("parity.tree");
        isTrue(tree.parentStore);
        eq(tree.parentName, "parent_node_id");
        FieldDef treePath = tree.fields.get("parent_path");
        notNull(treePath);
        eq(treePath.type, FieldType.CHAR);
        isTrue(treePath.readonly);
        isFalse(treePath.copy);

        @SuppressWarnings("unchecked")
        Map<String, Object> models = (Map<String, Object>) ModelIntrospector.models(mgr).get("models");
        @SuppressWarnings("unchecked")
        Map<String, Object> treeEntry = (Map<String, Object>) models.get("parity.tree");
        eq(treeEntry.get("parent_store"), true);
        eq(treeEntry.get("parent_name"), "parent_node_id");
        @SuppressWarnings("unchecked")
        Map<String, Object> nodeEntry = (Map<String, Object>) models.get("parity.node");
        eq(nodeEntry.get("parent_store"), true);
        eq(nodeEntry.get("parent_name"), "parent_id");
        eq(ModelApiSchema.schema(mgr.current(), "parity.tree").get("parent_name"), "parent_node_id");
        eq(ModelApiSchema.schema(mgr.current(), "parity.node").get("parent_name"), "parent_id");

        Env env = env();
        int root = env.create("parity.node", map("name", "root"));
        int child = env.create("parity.node", map("name", "child", "parent_id", root));
        int grand = env.create("parity.node", map("name", "grand", "parent_id", child));
        eq(env.read("parity.node", root, "parent_path"), root + "/");
        eq(env.read("parity.node", child, "parent_path"), root + "/" + child + "/");
        eq(env.read("parity.node", grand, "parent_path"), root + "/" + child + "/" + grand + "/");
        eq(env.search("parity.node", List.of(List.of("parent_id", "child_of", root))),
                List.of(root, child, grand));
        eq(env.search("parity.node", List.of(List.of("parent_id", "parent_of", grand))),
                List.of(root, child, grand));

        env.write("parity.node", List.of(child), map("parent_id", null));
        eq(env.read("parity.node", child, "parent_path"), child + "/");
        eq(env.read("parity.node", grand, "parent_path"), child + "/" + grand + "/");

        env.write("parity.node", List.of(grand), map("parent_id", root));
        eq(env.read("parity.node", grand, "parent_path"), root + "/" + grand + "/");
        Throwable cycle = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.node", List.of(root), map("parent_id", grand)));
        isTrue(String.valueOf(cycle.getMessage()).contains("cyclic parent hierarchy"),
                cycle.getMessage());
        isNull(env.read("parity.node", root, "parent_id"));
        eq(env.read("parity.node", grand, "parent_path"), root + "/" + grand + "/");

        env.unlink("parity.node", List.of(root));
        isNull(env.read("parity.node", grand, "parent_id"));
        eq(env.read("parity.node", grand, "parent_path"), grand + "/");

        int r2 = env.create("parity.node", map("name", "r2"));
        int c2 = env.create("parity.node", map("name", "c2", "parent_id", r2));
        int g2 = env.create("parity.node", map("name", "g2", "parent_id", c2));
        env.unlink("parity.node", List.of(c2));
        isNull(env.read("parity.node", g2, "parent_id"));
        eq(env.read("parity.node", g2, "parent_path"), g2 + "/");
        eq(env.read("parity.node", r2, "parent_path"), r2 + "/");

        int tRoot = env.create("parity.tree", map("name", "tRoot"));
        int tChild = env.create("parity.tree", map("name", "tChild", "parent_node_id", tRoot));
        int tGrand = env.create("parity.tree", map("name", "tGrand", "parent_node_id", tChild));
        eq(env.read("parity.tree", tRoot, "parent_path"), tRoot + "/");
        eq(env.read("parity.tree", tChild, "parent_path"), tRoot + "/" + tChild + "/");
        eq(env.read("parity.tree", tGrand, "parent_path"),
                tRoot + "/" + tChild + "/" + tGrand + "/");
        eq(env.search("parity.tree", List.of(List.of("parent_node_id", "child_of", tRoot))),
                List.of(tRoot, tChild, tGrand));
        eq(env.search("parity.tree", List.of(List.of("parent_node_id", "parent_of", tGrand))),
                List.of(tRoot, tChild, tGrand));
        env.write("parity.tree", List.of(tChild), map("parent_node_id", null));
        eq(env.read("parity.tree", tChild, "parent_path"), tChild + "/");
        eq(env.read("parity.tree", tGrand, "parent_path"), tChild + "/" + tGrand + "/");
        Throwable treeCycle = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.tree", List.of(tChild), map("parent_node_id", tGrand)));
        isTrue(String.valueOf(treeCycle.getMessage()).contains("cyclic parent hierarchy"),
                treeCycle.getMessage());
        eq(env.read("parity.tree", tGrand, "parent_path"), tChild + "/" + tGrand + "/");
        env.unlink("parity.tree", List.of(tChild));
        isNull(env.read("parity.tree", tGrand, "parent_node_id"));
        eq(env.read("parity.tree", tGrand, "parent_path"), tGrand + "/");

        withJdbc("parity-decl006", jdbc -> {
            int jr = jdbc.create("parity.tree", map("name", "jr"));
            int jc = jdbc.create("parity.tree", map("name", "jc", "parent_node_id", jr));
            int jg = jdbc.create("parity.tree", map("name", "jg", "parent_node_id", jc));
            eq(jdbc.read("parity.tree", jr, "parent_path"), jr + "/");
            eq(jdbc.read("parity.tree", jg, "parent_path"), jr + "/" + jc + "/" + jg + "/");
            eq(jdbc.search("parity.tree", List.of(List.of("parent_node_id", "child_of", jr))),
                    List.of(jr, jc, jg));
            eq(jdbc.search("parity.tree", List.of(List.of("parent_node_id", "parent_of", jg))),
                    List.of(jr, jc, jg));
            jdbc.write("parity.tree", List.of(jc), map("parent_node_id", null));
            eq(jdbc.read("parity.tree", jc, "parent_path"), jc + "/");
            eq(jdbc.read("parity.tree", jg, "parent_path"), jc + "/" + jg + "/");
            jdbc.unlink("parity.tree", List.of(jc));
            isNull(jdbc.read("parity.tree", jg, "parent_node_id"));
            eq(jdbc.read("parity.tree", jg, "parent_path"), jg + "/");
        });

        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(MissingParentIdModel.class)).get(0),
                "parentStore requires a stored self-referential parent_id many2one");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(BadParentPathModel.class)).get(0),
                "parentStore requires a stored char parent_path");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check",
                        List.of(MissingCustomParentFieldModel.class)).get(0),
                "parentStore requires a stored self-referential parent_missing many2one");
        assertCompileFails(InvalidParentNameModel.class, "invalid _parent_name");
        assertCompileFails(ExtensionParentNameModel.class,
                "extension must not declare or change _parent_name");

        ModelDef baseCustom = ModelDef.define("decl", "parity.decl_parent")
                .parentStore(true).parentName("parent_node_id")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("parent_node_id", FieldType.MANY2ONE)
                        .comodel("parity.decl_parent").build())
                .build();
        ModelDef extChanged = ModelDef.extendFor("decl2", "parity.decl_parent")
                .parentName("parent_id").build();
        Throwable conflict = throwsOf(IllegalArgumentException.class,
                () -> new RegistryManager(List.of(baseCustom, extChanged)));
        isTrue(String.valueOf(conflict.getMessage()).contains("conflicting parent_name"),
                conflict.getMessage());

        ModelDef customDef = ModelDef.define("check", "parity.codec_parent")
                .parentStore(true).parentName("parent_node_id")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        ModelDef decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(customDef))).get(0);
        eq(decoded.parentName, "parent_node_id");
        isTrue(decoded.parentNameDeclared);
        isTrue(decoded.parentStore);
        ModelDef defaultDef = ModelDef.define("check", "parity.codec_default")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        ModelDef decodedDefault = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(defaultDef))).get(0);
        eq(decodedDefault.parentName, "parent_id");
        isFalse(decodedDefault.parentNameDeclared);

        ModelDef legacyDef = ModelClassCompiler.compile("model_api_check",
                List.of(LegacyParentModel.class)).get(0);
        RegistryManager legacyMgr = RegistryPresets.withResModels(List.of(legacyDef));
        isFalse(legacyMgr.current().model("parity.legacy_parent").parentStore);
        eq(legacyMgr.current().model("parity.legacy_parent").parentName, "parent_id");
        Env legacyEnv = Env.bootstrap(legacyMgr.current(), new MemoryStore());
        int lr = legacyEnv.create("parity.legacy_parent", map("name", "lr"));
        int lc = legacyEnv.create("parity.legacy_parent", map("name", "lc", "parent_id", lr));
        eq(legacyEnv.read("parity.legacy_parent", lc, "parent_path"), lr + "/" + lc + "/");
    }

    @Test("Given a model declaring a description; when the model is introspected and its API schema is generated; then the description appears in both projections without changing runtime behavior")
    public void decl007DescriptionIsMetadataOnly() throws Exception {
        modules.install("model_api_parity");
        Map<String, Object> models = ModelIntrospector.models(mgr);
        Map<String, Object> entries = (Map<String, Object>) models.get("models");
        Map<String, Object> itemEntry = (Map<String, Object>) entries.get("parity.item");
        eq(itemEntry.get("description"), "Parity item catalog");
        eq(ModelApiSchema.schema(mgr.current(), "parity.item").get("description"),
                "Parity item catalog");
        Map<String, Object> holderEntry = (Map<String, Object>) entries.get("parity.holder");
        isNull(holderEntry.get("description"));
        isNull(ModelApiSchema.schema(mgr.current(), "parity.holder").get("description"));

        Env env = env();
        int id = env.create("parity.item", map("name", "N"));
        eq(env.read("parity.item", id, "name"), "N");
        eq(env.search("parity.item", List.of()), List.of(id));
        Throwable unknown = throwsOf(IllegalArgumentException.class,
                () -> ModelApiSchema.schema(mgr.current(), "nope.model"));
        isTrue(unknown.getMessage().contains("unknown model"), unknown.getMessage());

        ModelDef def = ModelDef.define("check", "parity.codec")
                .description("Desc").order("name asc")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build();
        ModelDef back = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(def))).get(0);
        eq(back.description, "Desc");
        eq(back.order, "name asc");
    }

    @Test("Given fields declaring help, index, copy, domain and context attributes plus malformed attribute values; when metadata is compiled, introspected and projected to schema; then all five attributes round-trip through fields_get and schema while malformed values fail before publication")
    public void field002AttributesProjectAndValidate() throws Exception {
        modules.install("model_api_parity");
        jodoo.core.meta.Model item = mgr.current().model("parity.item");
        FieldDef name = item.fields.get("name");
        eq(name.help, "Display name for the parity item");
        isTrue(name.index);
        isTrue(name.copy);
        eq(name.label, "Item Name");
        isFalse(item.fields.get("secret").copy);
        eq(item.fields.get("partner_id").domain, "[('active', '=', True)]");
        eq(item.fields.get("partner_id").context, "{'default_active': True}");

        Env env = env();
        Map<String, Object> fields = env.fieldsGet("parity.item",
                List.of("name", "secret", "partner_id"));
        Map<String, Object> nameMeta = (Map<String, Object>) fields.get("name");
        eq(nameMeta.get("help"), "Display name for the parity item");
        eq(nameMeta.get("index"), true);
        eq(nameMeta.get("copy"), true);
        isNull(nameMeta.get("domain"));
        isNull(nameMeta.get("context"));
        Map<String, Object> secretMeta = (Map<String, Object>) fields.get("secret");
        eq(secretMeta.get("copy"), false);
        Map<String, Object> partnerMeta = (Map<String, Object>) fields.get("partner_id");
        eq(partnerMeta.get("domain"), "[('active', '=', True)]");
        eq(partnerMeta.get("context"), "{'default_active': True}");

        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "parity.item");
        Map<String, Object> schemaFields = (Map<String, Object>) schema.get("fields");
        Map<String, Object> schemaName = (Map<String, Object>) schemaFields.get("name");
        eq(schemaName.get("help"), "Display name for the parity item");
        eq(schemaName.get("index"), true);
        eq(schemaName.get("copy"), true);
        Map<String, Object> schemaSecret = (Map<String, Object>) schemaFields.get("secret");
        eq(schemaSecret.get("copy"), false);
        Map<String, Object> schemaPartner = (Map<String, Object>) schemaFields.get("partner_id");
        eq(schemaPartner.get("domain"), "[('active', '=', True)]");
        eq(schemaPartner.get("context"), "{'default_active': True}");

        Object rpcFields = rpc(1, "parity.item", "fields_get", List.of(List.of("name")), Map.of());
        Map<String, Object> rpcName = (Map<String, Object>)
                ((Map<String, Object>) rpcFields).get("name");
        eq(rpcName.get("help"), "Display name for the parity item");
        eq(rpcName.get("index"), true);
        eq(rpcName.get("copy"), true);

        FieldDef fromList = FieldDef.of("name", FieldType.CHAR).label("string")
                .domain(List.of(List.of("active", "=", true))).build();
        eq(fromList.domain, "[[\"active\",\"=\",true]]");

        ModelDef def = ModelDef.define("check", "parity.attrs")
                .field(FieldDef.of("name", FieldType.CHAR).help("H").index(true).copy(false)
                        .domain("[('a','=',1)]").context("{'b': 2}").build()).build();
        ModelDef back = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(def))).get(0);
        FieldDef bf = back.fields.get(0);
        eq(bf.help, "H");
        isTrue(bf.index);
        isFalse(bf.copy);
        eq(bf.domain, "[('a','=',1)]");
        eq(bf.context, "{'b': 2}");

        Throwable help = throwsOf(IllegalArgumentException.class, () -> jodoo.core.model.fields.Char().help(" "));
        isTrue(help.getMessage().contains("help must not be blank"), help.getMessage());
        Throwable domain = throwsOf(IllegalArgumentException.class, () -> jodoo.core.model.fields.Char().domain(""));
        isTrue(domain.getMessage().contains("domain must not be blank"), domain.getMessage());
        Throwable context = throwsOf(IllegalArgumentException.class, () -> jodoo.core.model.fields.Char().context(" "));
        isTrue(context.getMessage().contains("context must not be blank"), context.getMessage());
        Throwable buildHelp = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("x", FieldType.CHAR).help(" ").build());
        isTrue(buildHelp.getMessage().contains("help must not be blank"), buildHelp.getMessage());
        Throwable buildDomain = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("x", FieldType.CHAR).domain(" ").build());
        isTrue(buildDomain.getMessage().contains("domain must not be blank"), buildDomain.getMessage());
        Throwable fromMap = throwsOf(IllegalArgumentException.class, () -> FieldDef.fromMap(
                Map.of("name", "f", "type", "CHAR", "help", " ")));
        isTrue(fromMap.getMessage().contains("help must not be blank"), fromMap.getMessage());
    }

    @Test("Given date, datetime, reference, priority and properties fields with valid and malformed values; when typed accessors and factories read, write and parse values; then values convert with explicit IllegalArgumentException on malformed input and storage and wire formats stay unchanged")
    public void field003TypedTemporalReferencePriorityProperties() throws Exception {
        modules.install("model_api_parity");
        jodoo.core.meta.Model calcModel = mgr.current().model("parity.calc");
        FieldDef priority = calcModel.fields.get("priority");
        eq(priority.type, FieldType.SELECTION);
        eq(priority.selection, List.of("0", "1", "2", "3"));
        eq(priority.labelFor("0"), "Normal");
        eq(priority.labelFor("1"), "Low");
        eq(priority.labelFor("2"), "High");
        eq(priority.labelFor("3"), "Very High");
        FieldDef properties = calcModel.fields.get("properties");
        eq(properties.type, FieldType.JSON);
        eq(properties.label, "Properties");
        Field<String> dateDescriptor = fields.Date();
        Field<String> dateTimeDescriptor = fields.DateTime();
        eq(dateDescriptor.type(), FieldType.DATE);
        eq(dateTimeDescriptor.type(), FieldType.DATETIME);

        Env env = env();
        int refPartner = partner(env, "Ref Partner", "r@x", "RP");
        ParityCalc calc = env.of(ParityCalc.class).create(map("name", "C",
                "priority", "2", "properties", map("k", "v")));
        calc.setDate(ParityCalc.date_value, LocalDate.of(2024, 2, 29));
        calc.setInstant(ParityCalc.datetime_value, Instant.parse("2024-02-29T12:34:56Z"));
        calc.setReference(ParityCalc.ref_value, ReferenceValue.of("parity.partner", refPartner));

        Map<String, Object> row = env.read("parity.calc", List.of(calc.id()),
                List.of("date_value", "datetime_value", "ref_value", "priority", "properties"))
                .get(0);
        eq(row.get("date_value"), "2024-02-29");
        eq(row.get("datetime_value"), "2024-02-29T12:34:56Z");
        eq(row.get("ref_value"), "parity.partner," + refPartner);
        eq(row.get("priority"), "2");
        eq(row.get("properties"), map("k", "v"));
        eq(calc.getDate(ParityCalc.date_value), LocalDate.of(2024, 2, 29));
        eq(calc.getInstant(ParityCalc.datetime_value), Instant.parse("2024-02-29T12:34:56Z"));
        eq(calc.getReference(ParityCalc.ref_value), ReferenceValue.of("parity.partner", refPartner));

        ParityCalc blank = env.of(ParityCalc.class).create(map("name", "Blank"));
        isNull(blank.getDate(ParityCalc.date_value));
        isNull(blank.getInstant(ParityCalc.datetime_value));
        isNull(blank.getReference(ParityCalc.ref_value));

        env.write("parity.calc", List.of(calc.id()), map("date_value", "not-a-date"));
        Throwable badDate = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityCalc.class).browse(calc.id()).getDate(ParityCalc.date_value));
        isTrue(badDate.getMessage().contains("invalid date value for date_value"), badDate.getMessage());
        env.write("parity.calc", List.of(calc.id()), map("datetime_value", "not-a-date"));
        Throwable badTime = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityCalc.class).browse(calc.id())
                        .getInstant(ParityCalc.datetime_value));
        isTrue(badTime.getMessage().contains("invalid datetime value for datetime_value"),
                badTime.getMessage());

        eq(ReferenceValue.parse("parity.partner, 5"), ReferenceValue.of("parity.partner", 5));
        eq(ReferenceValue.parse(List.of("parity.partner", 5)), ReferenceValue.of("parity.partner", 5));
        eq(ReferenceValue.of("parity.partner", 5).format(), "parity.partner,5");
        Throwable badRef = throwsOf(IllegalArgumentException.class, () -> ReferenceValue.parse("bad"));
        isTrue(badRef.getMessage().contains("invalid reference"), badRef.getMessage());
        throwsOf(IllegalArgumentException.class, () -> ReferenceValue.parse(null));
        throwsOf(IllegalArgumentException.class, () -> ReferenceValue.of("Bad Model", 1));
        throwsOf(IllegalArgumentException.class, () -> ReferenceValue.of("parity.partner", 0));

        Map<String, Object> raw = new LinkedHashMap<>(store.get("parity.calc", blank.id()));
        raw.put("ref_value", "garbage");
        store.put("parity.calc", blank.id(), raw);
        Env fresh = new Env(mgr.current(), store);
        Throwable storedRef = throwsOf(IllegalArgumentException.class,
                () -> fresh.of(ParityCalc.class).browse(blank.id()).getReference(ParityCalc.ref_value));
        isTrue(storedRef.getMessage().contains("invalid reference"), storedRef.getMessage());

        Throwable selection = throwsOf(IllegalArgumentException.class,
                () -> env.create("parity.calc", map("name", "Bad", "priority", "9")));
        isTrue(selection.getMessage().contains("invalid selection value"), selection.getMessage());
        Throwable wrongField = throwsOf(IllegalArgumentException.class,
                () -> calc.getDate(ParityCalc.name));
        isTrue(wrongField.getMessage().contains("not a date field"), wrongField.getMessage());
    }

    @Test("Given referencing fields declaring ondelete SET_DEFAULT and scalar fields attempting it; when referenced records are unlinked; then referencing fields receive their declared default, triggers run inside the transaction, and scalar declarations fail")
    public void field005OnDeleteSetDefault() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int keepA = env.create("parity.category", map("name", "KeepA", "kind", "keep"));
        int dropA = env.create("parity.category", map("name", "DropA", "kind", "drop"));
        int holder = env.create("parity.holder", map("name", "H", "category_id", dropA));
        eq(env.read("parity.holder", holder, "category_id"), dropA);
        eq(env.read("parity.holder", holder, "category_name"), "DropA");
        env.unlink("parity.category", List.of(dropA));
        eq(env.read("parity.holder", holder, "category_id"), keepA);
        eq(env.read("parity.holder", holder, "category_name"), "KeepA");

        int keepB = env.create("parity.category", map("name", "KeepB", "kind", "keep"));
        int holder2 = env.create("parity.holder", map("name", "H2", "category_id", keepB));
        env.beginTransaction();
        env.unlink("parity.category", List.of(keepB));
        eq(env.read("parity.holder", holder2, "category_id"), keepA);
        eq(env.read("parity.holder", holder2, "category_name"), "KeepA");
        env.rollbackTransaction();
        eq(env.read("parity.holder", holder2, "category_id"), keepB);
        eq(env.read("parity.holder", holder2, "category_name"), "KeepB");
        notNull(store.get("parity.category", keepB));

        int extra = env.create("parity.category", map("name", "Extra", "kind", "drop"));
        AccessControl denyUnlink = aclDeny("parity.category", "unlink", null);
        Env user = new Env(mgr.current(), store, 2).withAcl(denyUnlink);
        Throwable denied = throwsOf(AccessError.class,
                () -> user.unlink("parity.category", List.of(extra)));
        isTrue(denied.getMessage().contains("not allowed to unlink parity.category"),
                denied.getMessage());
        notNull(store.get("parity.category", extra));

        Throwable scalar = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("x", FieldType.CHAR).ondelete(OnDelete.SET_DEFAULT).build());
        isTrue(scalar.getMessage().contains("ondelete set_default requires a relation field"),
                scalar.getMessage());
        assertCompileFails(ScalarSetDefaultModel.class,
                "ondelete set_default requires a relation field");
    }

    @Test("Given a field with defaultMethod and static methods with invalid signatures; when records are created and defaults are requested with context overrides and ACL; then the method runs inside Env honouring context overrides and field visibility while metadata exposes only the method name")
    public void field008CallableDefaultMethods() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int id = env.create("parity.calc", map("name", "C"));
        eq(env.read("parity.calc", id, "code"), "METHOD");
        eq(env.read("parity.calc", id, "amount"), 7);

        Map<String, Object> defaults = env.of(ParityCalc.class).defaultGet(List.of("code", "amount", "name"));
        eq(defaults.get("code"), "METHOD");
        eq(defaults.get("amount"), 7);
        isFalse(defaults.containsKey("name"));

        Env ctx = env.withContext(map("default_code", "CTX"));
        Map<String, Object> ctxDefaults = ctx.of(ParityCalc.class).defaultGet(List.of("code", "amount"));
        eq(ctxDefaults.get("code"), "CTX");
        eq(ctxDefaults.get("amount"), 7);
        int ctxId = ctx.create("parity.calc", map("name", "CtxCalc"));
        eq(ctx.read("parity.calc", ctxId, "code"), "CTX");
        eq(ctx.read("parity.calc", ctxId, "amount"), 7);

        AccessControl acl = aclDeny(null, null, Set.of("name", "code"));
        Env user = new Env(mgr.current(), store, 2).withAcl(acl);
        Map<String, Object> visibleDefaults = user.of(ParityCalc.class)
                .defaultGet(List.of("code", "amount"));
        eq(visibleDefaults.keySet(), Set.of("code"));
        eq(visibleDefaults.get("code"), "METHOD");

        Map<String, Object> rpcDefaults = (Map<String, Object>) rpc(1, "parity.calc",
                "default_get", List.of(List.of("code", "amount")), Map.of());
        eq(rpcDefaults.get("code"), "METHOD");
        eq(rpcDefaults.get("amount"), 7);

        Map<String, Object> fieldMeta = ModelIntrospector.fieldsGet(mgr.current(), "parity.calc");
        eq(((Map<String, Object>) fieldMeta.get("code")).get("default_method"), "_default_code");
        eq(((Map<String, Object>) fieldMeta.get("amount")).get("default_method"), "_default_amount");
        String introspected = Json.stringify(ModelIntrospector.models(mgr));
        isTrue(introspected.contains("_default_code"));
        isFalse(introspected.contains("METHOD"));
        String schemaJson = ModelApiSchema.json(mgr.current(), "parity.calc");
        isTrue(schemaJson.contains("_default_code"));
        isFalse(schemaJson.contains("METHOD"));

        ModelDef compiled = ModelClassCompiler.compile("model_api_check",
                List.of(ParityCalc.class)).get(0);
        String encoded = DeclarativeModelDefCodec.encode(List.of(compiled));
        isFalse(encoded.contains("METHOD"));

        Throwable both = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().defaultValue("x").defaultMethod("_m"));
        isTrue(both.getMessage().contains("cannot have both default value and default method"),
                both.getMessage());
        Throwable badName = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().defaultMethod("Bad Name"));
        isTrue(badName.getMessage().contains("invalid default method name"), badName.getMessage());
        assertCompileFails(MissingDefaultMethodModel.class, "default method not found");
        assertCompileFails(InstanceDefaultMethodModel.class,
                "default method must be a public static method");
        assertCompileFails(ArgsDefaultMethodModel.class,
                "default method must take Env as its only parameter");
        assertCompileFails(ReturnDefaultMethodModel.class, "incompatible with field");
    }

    @Test("Given typed recordsets with existing deleted and foreign values; when ensureOne, exists, filtered, filteredDomain, mapped, sorted, union, intersect and subtract are called; then results preserve order, Env, model and typed class while mismatched operands raise explicit errors")
    public void rs001TypedRecordsetAlgebra() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int p1 = partner(env, "A", "a@x", "A");
        int p2 = partner(env, "B", "b@x", "B");
        int p3 = partner(env, "C", "c@x", "C");
        env.unlink("parity.partner", List.of(p2));

        ParityPartner records = env.of(ParityPartner.class).browse(List.of(p3, p2, p1));
        eq(records.count(), 3);
        isFalse(records.isEmpty());
        eq(records.env(), env);
        eq(records.exists().ids(), List.of(p3, p1));
        isTrue(records.filtered(p -> "A".equals(p.get(ParityPartner.name))).ids().equals(List.of(p1)));
        ParityPartner existing = records.exists();
        eq(existing.filteredDomain(List.of(List.of("name", "in", List.of("A", "C")))).ids(),
                List.of(p3, p1));
        eq(existing.filteredDomain(List.of(List.of("id", ">=", p1))).ids(), List.of(p3, p1));

        ParityPartner live = env.of(ParityPartner.class).browse(List.of(p3, p1));
        eq(live.mapped(ParityPartner.name), List.of("C", "A"));
        eq(live.sorted("name asc").ids(), List.of(p1, p3));
        eq(live.sorted("name desc").ids(), List.of(p3, p1));

        int t1 = env.create("parity.tag", map("name", "T1"));
        int t2 = env.create("parity.tag", map("name", "T2"));
        int item = env.create("parity.item", map("name", "I", "tag_ids", List.of(t2, t1)));
        ParityItem itemRec = env.of(ParityItem.class).browse(item);
        eq(itemRec.mapped(ParityItem.tag_ids), List.of(t2, t1));

        ParityPartner setA = env.of(ParityPartner.class).browse(List.of(p1, p3));
        ParityPartner setB = env.of(ParityPartner.class).browse(List.of(p3, p2));
        ParityPartner union = setA.union(setB);
        eq(union.ids(), List.of(p1, p3, p2));
        eq(union.env(), env);
        eq(setA.intersect(setB).ids(), List.of(p3));
        eq(setA.subtract(setB).ids(), List.of(p1));
        eq(setA.intersect(setB).ensureOne(), p3);
        isTrue(setA instanceof ParityPartner);

        Throwable multi = throwsOf(IllegalStateException.class, setA::ensureOne);
        isTrue(multi.getMessage().contains("got 2"), multi.getMessage());
        Throwable empty = throwsOf(IllegalStateException.class,
                () -> env.of(ParityPartner.class).browse(List.of()).ensureOne());
        isTrue(empty.getMessage().contains("got 0"), empty.getMessage());
        Throwable idMulti = throwsOf(IllegalStateException.class, setA::id);
        isTrue(idMulti.getMessage().contains("got 2"), idMulti.getMessage());
        Throwable idEmpty = throwsOf(IllegalStateException.class,
                () -> env.of(ParityPartner.class).browse(List.of()).id());
        isTrue(idEmpty.getMessage().contains("got 0"), idEmpty.getMessage());

        Env env2 = new Env(mgr.current(), store);
        ParityPartner foreign = env2.of(ParityPartner.class).browse(p1);
        Throwable eventMismatch = throwsOf(IllegalArgumentException.class, () -> setA.union(foreign));
        isTrue(eventMismatch.getMessage().contains("mismatch for union"), eventMismatch.getMessage());
        Throwable nullOther = throwsOf(IllegalArgumentException.class, () -> setA.union(null));
        isTrue(nullOther.getMessage().contains("requires a recordset"), nullOther.getMessage());

        int pItem = env.create("parity.partner", map("name", "D", "email", "d@x", "code", "D"));
        int itemA = env.create("parity.item", map("name", "IA", "partner_id", p1));
        int itemD = env.create("parity.item", map("name", "ID", "partner_id", pItem));
        ParityItem items = env.of(ParityItem.class).browse(List.of(itemA, itemD));
        eq(items.filteredDomain(List.of(List.of("partner_name", "=", "D"))).ids(), List.of(itemD));

        AccessControl denyRead = aclDeny("parity.partner", "read", null);
        Env user = new Env(mgr.current(), store, 2).withAcl(denyRead);
        ParityPartner hidden = user.of(ParityPartner.class).browse(List.of(p1));
        Throwable denied = throwsOf(AccessError.class,
                () -> hidden.filteredDomain(List.of(List.of("name", "=", "A"))));
        isTrue(denied.getMessage().contains("not allowed to read parity.partner"),
                denied.getMessage());
        Throwable deniedMapped = throwsOf(AccessError.class, () -> hidden.mapped(ParityPartner.name));
        isTrue(deniedMapped.getMessage().contains("not allowed to read parity.partner"),
                deniedMapped.getMessage());
    }

    @Test("Given a model with copy false fields, relations, defaults and an overridable copy method; when a record or recordset is copied with defaults and with a failing default; then copied fields, child records and relations follow copy semantics, the override chain runs, and failures roll back fully")
    public void rs002CopySemanticsAndRollback() throws Exception {
        modules.install("model_api_parity");
        modules.install("model_api_parity_ext");
        Env env = env();
        int p = partner(env, "Partner", "p@x", "P");
        int t1 = env.create("parity.tag", map("name", "T1"));
        int t2 = env.create("parity.tag", map("name", "T2"));
        int item = env.create("parity.item", map("name", "Item", "rank", 5, "secret", "shh",
                "partner_id", p, "tag_ids", List.of(t1, t2), "base_note", "bn"));
        env.create("parity.line", map("name", "L1", "item_id", item));
        env.create("parity.line", map("name", "L2", "item_id", item));

        ParityItem copy = env.of(ParityItem.class).browse(item).copy(map("name", "Item Copy"));
        eq(copy.count(), 1);
        eq(copy.get(ParityItem.name), "Item Copy");
        eq(copy.get(ParityItem.rank), 5);
        isNull(copy.get(ParityItem.secret));
        eq(copy.get(ParityItem.partner_id), p);
        eq(copy.get(ParityItem.base_note), "bn");
        eq(copy.mapped(ParityItem.tag_ids), List.of(t1, t2));
        List<Integer> copiedLines = env.search("parity.line",
                List.of(List.of("item_id", "=", copy.id())));
        eq(copiedLines.size(), 2);
        eq(env.read("parity.line", copiedLines.get(0), "name"), "L1");
        eq(env.read("parity.line", copiedLines.get(1), "name"), "L2");
        eq(env.search("parity.line", List.of(List.of("item_id", "=", item))).size(), 2);
        eq(env.read("parity.tag", t1, "item_ids").toString(),
                env.read("parity.tag", t1, "item_ids").toString());
        isTrue(ints(env.read("parity.tag", t1, "item_ids")).contains(copy.id()));

        ParityItem copiedViaSet = env.of(ParityItem.class).copy(List.of(item), map("name", "Set Copy"));
        eq(copiedViaSet.count(), 1);
        eq(copiedViaSet.get(ParityItem.name), "Set Copy");
        eq(env.of(ParityItem.class).browse(List.of()).copy().count(), 0);
        eq(env.copy("parity.item", List.of(), Map.of()), List.of());

        int copySource = partner(env, "Copy Source", "cs@x", "CS");
        int sourceItem = env.create("parity.item", map("name", "Source Item",
                "partner_id", copySource));
        env.create("parity.line", map("name", "SL1", "item_id", sourceItem));
        env.create("parity.line", map("name", "SL2", "item_id", sourceItem));
        int partnerCopyId = env.of(ParityPartner.class).browse(copySource)
                .copy(map("name", "Partner Copy")).id();
        List<Integer> childItems = env.search("parity.item",
                List.of(List.of("partner_id", "=", partnerCopyId)));
        eq(childItems.size(), 1);
        eq(env.search("parity.line",
                List.of(List.of("item_id", "=", childItems.get(0)))).size(), 2);
        eq(env.read("parity.item", childItems.get(0), "line_ids").toString(),
                env.read("parity.item", childItems.get(0), "line_ids").toString());

        int lead = env.create("parity.lead", map("partner_id", p, "title", "Lead"));
        ParityLead leadCopy = env.of(ParityLead.class).browse(lead).copy(map("title", "Lead Copy"));
        int copiedDelegate = leadCopy.get(ParityLead.partner_id);
        isTrue(copiedDelegate != p);
        eq(env.read("parity.partner", copiedDelegate, "name"), "Partner");
        eq(leadCopy.get(ParityLead.title), "Lead Copy");

        ParityFacade.copyCalls = 0;
        ParityFacadeExt.copyCalls = 0;
        int facade = env.create("parity.facade", map("name", "F", "tag", "orig", "qty", 3));
        ParityFacade fac = env.of(ParityFacade.class).browse(facade);
        ParityFacade facCopy = fac.copy(Map.of());
        eq(facCopy.get(ParityFacade.name), "F");
        eq(facCopy.get(ParityFacade.tag), "ext");
        eq(facCopy.get(ParityFacade.qty), 9);
        eq(ParityFacade.copyCalls, 1);
        eq(ParityFacadeExt.copyCalls, 1);
        ParityFacade facCustom = fac.copy(map("qty", 5, "tag", "custom"));
        eq(facCustom.get(ParityFacade.qty), 5);
        eq(facCustom.get(ParityFacade.tag), "custom");
        eq(ParityFacade.copyCalls, 2);
        eq(ParityFacadeExt.copyCalls, 2);

        int itemsBefore = env.searchCount("parity.item", Query.of());
        int linesBefore = env.searchCount("parity.line", Query.of());
        Throwable unknown = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityItem.class).browse(item).copy(map("bad_field", 1)));
        isTrue(unknown.getMessage().contains("unknown field parity.item.bad_field"),
                unknown.getMessage());
        eq(env.searchCount("parity.item", Query.of()), itemsBefore);
        eq(env.searchCount("parity.line", Query.of()), linesBefore);
        Throwable required = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityItem.class).browse(item).copy(map("name", null)));
        isTrue(required.getMessage().contains("missing required field parity.item.name"),
                required.getMessage());
        eq(env.searchCount("parity.item", Query.of()), itemsBefore);
        eq(env.searchCount("parity.line", Query.of()), linesBefore);
        Throwable missing = throwsOf(IllegalArgumentException.class,
                () -> env.copy("parity.item", List.of(item, 999999), Map.of()));
        isTrue(missing.getMessage().contains("missing parity.item record #999999"),
                missing.getMessage());
        eq(env.searchCount("parity.item", Query.of()), itemsBefore);
        eq(env.searchCount("parity.line", Query.of()), linesBefore);

        AccessControl denyRead = aclDeny("parity.item", "read", null);
        Env deniedEnv = new Env(mgr.current(), store, 2).withAcl(denyRead);
        Throwable deniedRead = throwsOf(AccessError.class,
                () -> deniedEnv.of(ParityItem.class).browse(item).copy());
        isTrue(deniedRead.getMessage().contains("not allowed to read parity.item"),
                deniedRead.getMessage());
        AccessControl denyCreate = aclDeny("parity.item", "create", null);
        Env noCreate = new Env(mgr.current(), store, 2).withAcl(denyCreate);
        Throwable deniedCreate = throwsOf(AccessError.class,
                () -> noCreate.of(ParityItem.class).browse(item).copy());
        isTrue(deniedCreate.getMessage().contains("not allowed to create parity.item"),
                deniedCreate.getMessage());
        eq(env.searchCount("parity.item", Query.of()), itemsBefore);

        withJdbc("parity-copy", jdbc -> {
            int jp = jdbc.create("parity.partner", map("name", "JPartner", "code", "JP"));
            int jt = jdbc.create("parity.tag", map("name", "JTag"));
            int ji = jdbc.create("parity.item", map("name", "JItem", "secret", "s",
                    "partner_id", jp, "tag_ids", List.of(jt)));
            jdbc.create("parity.line", map("name", "JL", "item_id", ji));
            ParityItem jc = jdbc.of(ParityItem.class).browse(ji).copy(map("name", "JCopy"));
            eq(jc.get(ParityItem.name), "JCopy");
            eq(jc.get(ParityItem.partner_id), jp);
            isNull(jc.get(ParityItem.secret));
            eq(jc.mapped(ParityItem.tag_ids), List.of(jt));
            eq(jdbc.search("parity.line", List.of(List.of("item_id", "=", jc.id()))).size(), 1);
        });
    }

    @Test("Given a model exposing defaultGet, nameCreate and fieldsGet overrides and base semantics; when the typed facades and RPC dispatch are called with context defaults and ACL; then base results match existing shapes and overrides delegate through invokeSuper")
    public void rs003TypedMetadataFacadesRouteThroughLayers() throws Exception {
        modules.install("model_api_parity");
        ParityFacade.defaultGetCalls = 0;
        ParityFacade.nameCreateCalls = 0;
        ParityFacade.fieldsGetCalls = 0;
        Env env = env();

        Map<String, Object> defaults = env.of(ParityFacade.class)
                .defaultGet(List.of("tag", "qty", "name"));
        eq(defaults.get("tag"), "layer-default");
        eq(defaults.get("qty"), 2);
        isFalse(defaults.containsKey("name"));
        eq(ParityFacade.defaultGetCalls, 1);

        Env ctx = env.withContext(map("default_qty", 5, "default_tag", "ctx"));
        Map<String, Object> ctxDefaults = ctx.of(ParityFacade.class)
                .defaultGet(List.of("qty", "tag"));
        eq(ctxDefaults.get("qty"), 5);
        eq(ctxDefaults.get("tag"), "layer-default");

        AccessControl acl = aclDeny(null, null, Set.of("name", "tag"));
        Env user = new Env(mgr.current(), store, 2).withAcl(acl);
        Map<String, Object> limited = user.of(ParityFacade.class)
                .defaultGet(List.of("tag", "qty", "secret"));
        eq(limited.keySet(), Set.of("tag"));
        eq(limited.get("tag"), "layer-default");

        List<Object> created = env.of(ParityFacade.class).nameCreate("  New Facade  ");
        eq(created.size(), 2);
        int createdId = ((Number) created.get(0)).intValue();
        eq(created.get(1), "New Facade");
        eq(env.read("parity.facade", createdId, "name"), "New Facade");
        eq(ParityFacade.nameCreateCalls, 1);
        List<Object> baseCreated = env.of(ParityTag.class).nameCreate("Tag A");
        eq(baseCreated.size(), 2);
        eq(baseCreated.get(1), "Tag A");
        eq(env.read("parity.tag", ((Number) baseCreated.get(0)).intValue(), "name"), "Tag A");

        Map<String, Object> fields = env.of(ParityFacade.class).fieldsGet();
        eq(ParityFacade.fieldsGetCalls, 1);
        Map<String, Object> nameMeta = (Map<String, Object>) fields.get("name");
        eq(nameMeta.get("string"), "Layer Name");
        eq(((Map<String, Object>) fields.get("qty")).get("default"), 2);
        eq(((Map<String, Object>) fields.get("label")).get("compute"), true);
        Map<String, Object> itemFields = env.of(ParityItem.class).fieldsGet();
        eq(((Map<String, Object>) itemFields.get("name")).get("help"),
                "Display name for the parity item");
        Map<String, Object> visibleOnly = user.of(ParityFacade.class).fieldsGet();
        isTrue(visibleOnly.containsKey("name") && visibleOnly.containsKey("tag"));
        isFalse(visibleOnly.containsKey("qty"));
        isFalse(visibleOnly.containsKey("secret"));

        ParityFacade.defaultGetCalls = 0;
        ParityFacade.nameCreateCalls = 0;
        ParityFacade.fieldsGetCalls = 0;
        Object rpcDefaults = rpc(1, "parity.facade", "default_get",
                List.of(List.of("tag", "qty")), Map.of());
        eq(((Map<String, Object>) rpcDefaults).get("tag"), "layer-default");
        eq(ParityFacade.defaultGetCalls, 1);
        Object rpcName = rpc(1, "parity.facade", "name_create",
                List.of("  RPC Name  "), Map.of());
        eq(((List<Object>) rpcName).get(1), "RPC Name");
        eq(ParityFacade.nameCreateCalls, 1);
        Object rpcFields = rpc(1, "parity.facade", "fields_get",
                List.of(List.of("name")), Map.of());
        eq(((Map<String, Object>) rpcFields).keySet(), Set.of("name"));
        eq(((Map<String, Object>) ((Map<String, Object>) rpcFields).get("name")).get("string"),
                "Layer Name");
        eq(ParityFacade.fieldsGetCalls, 1);
        Object rpcItemFields = rpc(1, "parity.item", "fields_get",
                List.of(List.of("name", "rank")), Map.of());
        eq(((Map<String, Object>) rpcItemFields).keySet(), Set.of("name", "rank"));

        ParityFacade.defaultGetCalls = 0;
        ParityFacade.fieldsGetCalls = 0;
        RpcServer limitedSrv = rpcServer(acl);
        Object rpcLimited = rpcWith(limitedSrv, 2, "parity.facade", "default_get",
                List.of(List.of("tag", "qty", "secret")), Map.of());
        eq(((Map<String, Object>) rpcLimited).keySet(), Set.of("tag"));
        eq(((Map<String, Object>) rpcLimited).get("tag"), "layer-default");
        Object rpcLimitedFields = rpcWith(limitedSrv, 2, "parity.facade", "fields_get",
                List.of(List.of("name", "qty")), Map.of());
        eq(((Map<String, Object>) rpcLimitedFields).keySet(), Set.of("name"));
    }

    @Test("Given models with create and createMulti overrides and invalid batch payloads; when Env.createMulti, ModelSet.create(List) and RPC create with map and list shapes are called; then batches are atomic and ordered, overrides run per item or through the batch layer, and non-map items fail cleanly")
    public void rs004AtomicBatchCreate() throws Exception {
        modules.install("model_api_parity");
        Env env = env();

        List<Integer> ids = env.createMulti("parity.item", List.of(
                map("name", "A"), map("name", "B", "rank", 3)));
        eq(ids.size(), 2);
        eq(env.read("parity.item", ids.get(0), "name"), "A");
        eq(env.read("parity.item", ids.get(1), "name"), "B");
        eq(env.read("parity.item", ids.get(1), "rank"), 3);
        isTrue(ids.get(0) < ids.get(1));

        int tag = env.create("parity.tag", map("name", "BatchTag"));
        List<Integer> tagged = env.createMulti("parity.item", List.of(
                map("name", "Cmd", "tag_ids", List.of(Command.link(tag)))));
        eq(env.read("parity.item", tagged.get(0), "tag_ids"), List.of(tag));
        int cat = env.create("parity.category", map("name", "Cat", "kind", "keep"));
        List<Integer> holders = env.createMulti("parity.holder", List.of(
                map("name", "H1", "category_id", cat), map("name", "H2")));
        eq(env.read("parity.holder", holders.get(0), "category_name"), "Cat");

        List<Integer> lines = env.createMulti("parity.line", List.of(
                map("name", "One"), map("name", "Two")));
        eq(lines.size(), 2);

        int itemsBefore = env.searchCount("parity.item", Query.of());
        Throwable missing = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.item", List.of(
                        map("name", "Rollback"), map("rank", 1))));
        isTrue(missing.getMessage().contains("missing required field parity.item.name"),
                missing.getMessage());
        eq(env.searchCount("parity.item", Query.of()), itemsBefore);
        eq(env.search("parity.item", List.of(List.of("name", "=", "Rollback"))), List.of());
        int linesBefore = env.searchCount("parity.line", Query.of());
        Throwable constraint = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.line", List.of(
                        map("name", "OkLine"), map("name", "forbidden-line"))));
        isTrue(constraint.getMessage().contains("line name is forbidden"),
                constraint.getMessage());
        eq(env.searchCount("parity.line", Query.of()), linesBefore);

        Throwable nullList = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.item", null));
        isTrue(nullList.getMessage().contains("create_multi requires a list of value maps"),
                nullList.getMessage());
        @SuppressWarnings({"unchecked", "rawtypes"})
        List rawItems = List.of("not-a-map");
        Throwable nonMap = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.item", rawItems));
        isTrue(nonMap.getMessage().contains("create_multi expects a list of value maps"),
                nonMap.getMessage());
        Map<String, Object> nullKey = new HashMap<>();
        nullKey.put(null, "x");
        nullKey.put("name", "x");
        Throwable nullKeyErr = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.item", List.of(nullKey)));
        isTrue(nullKeyErr.getMessage().contains("create_multi value map key is required"),
                nullKeyErr.getMessage());
        eq(env.createMulti("parity.item", List.of()), List.of());

        ParityBatch.createMultiCalls = 0;
        ParityBatch batch = env.of(ParityBatch.class).create(List.of(
                map("name", "B1"), map("name", "B2", "marker", "custom")));
        eq(batch.count(), 2);
        eq(ParityBatch.createMultiCalls, 1);
        List<Integer> batchIds = batch.ids();
        eq(env.read("parity.batch", batchIds.get(0), "name"), "B1");
        eq(env.read("parity.batch", batchIds.get(0), "marker"), "batch");
        eq(env.read("parity.batch", batchIds.get(1), "name"), "B2");
        eq(env.read("parity.batch", batchIds.get(1), "marker"), "custom");

        ParityPerItem.createCalls = 0;
        List<Integer> perIds = env.createMulti("parity.per_item", List.of(
                map("name", "P1"), map("name", "P2")));
        eq(perIds.size(), 2);
        eq(ParityPerItem.createCalls, 2);
        eq(env.read("parity.per_item", perIds.get(0), "marker"), "per-item");
        eq(env.read("parity.per_item", perIds.get(1), "marker"), "per-item");
        ParityPerItem.createCalls = 0;
        ParityPerItem perSet = env.of(ParityPerItem.class).create(List.of(
                map("name", "P3"), map("name", "P4")));
        eq(perSet.count(), 2);
        eq(ParityPerItem.createCalls, 2);
        ParityItem itemSet = env.of(ParityItem.class).create(List.of(
                map("name", "MS1"), map("name", "MS2")));
        eq(itemSet.count(), 2);
        eq(itemSet.get(ParityItem.name), "MS1");

        Object rpcSingle = rpc(1, "parity.batch", "create",
                List.of(map("name", "RS")), Map.of());
        isTrue(rpcSingle instanceof Number);
        ParityBatch.createMultiCalls = 0;
        Object rpcBatch = rpc(1, "parity.batch", "create",
                List.of(List.of(map("name", "RB1"), map("name", "RB2"))), Map.of());
        isTrue(rpcBatch instanceof List<?>);
        eq(ParityBatch.createMultiCalls, 1);
        eq(((List<?>) rpcBatch).size(), 2);
        ParityPerItem.createCalls = 0;
        Object rpcPer = rpc(1, "parity.per_item", "create",
                List.of(List.of(map("name", "RP1"), map("name", "RP2"))), Map.of());
        eq(((List<?>) rpcPer).size(), 2);
        eq(ParityPerItem.createCalls, 2);
        Object rpcEmpty = rpc(1, "parity.batch", "create",
                List.of(List.of()), Map.of());
        eq(((List<?>) rpcEmpty).size(), 0);
        ParityBatch.createMultiCalls = 0;
        Object rpcDirect = rpc(1, "parity.batch", "create_multi",
                List.of(List.of(map("name", "DM1"))), Map.of());
        isTrue(rpcDirect instanceof List<?>);
        eq(ParityBatch.createMultiCalls, 1);

        Throwable rpcBadMap = throwsOf(IllegalArgumentException.class, () -> rpc(1, "parity.batch",
                "create", List.of(List.of("bad")), Map.of()));
        isTrue(rpcBadMap.getMessage().contains("create expects a value map or a list of value maps"),
                rpcBadMap.getMessage());
        Throwable rpcBadArg = throwsOf(IllegalArgumentException.class, () -> rpc(1, "parity.batch",
                "create", List.of("not-a-map"), Map.of()));
        isTrue(rpcBadArg.getMessage().contains("create expects a value map or a list of value maps"),
                rpcBadArg.getMessage());
    }

    @Test("Given empty, single and multi-record typed recordsets; when new value-singleton accessors and ensureOne/id are called; then multi-record access fails naming the count while legacy get, getRaw and set keep their documented behaviour")
    public void rs005ValueAccessorsGuardSingleton() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int p = partner(env, "P", "p@x", "P");
        ParityCalc c1 = env.of(ParityCalc.class).create(map("name", "C1"));
        ParityCalc c2 = env.of(ParityCalc.class).create(map("name", "C2"));
        c1.setDate(ParityCalc.date_value, LocalDate.of(2024, 1, 2));
        c1.setInstant(ParityCalc.datetime_value, Instant.parse("2024-01-02T03:04:05Z"));
        c1.setReference(ParityCalc.ref_value, ReferenceValue.of("parity.partner", p));
        c2.setDate(ParityCalc.date_value, LocalDate.of(2024, 5, 6));

        ModelSet<ParityCalc> all = env.of(ParityCalc.class);
        ParityCalc empty = all.browse(List.of());
        ParityCalc multi = all.browse(List.of(c1.id(), c2.id()));

        isTrue(empty.isEmpty());
        eq(empty.count(), 0);
        isNull(empty.get(ParityCalc.name));
        isNull(empty.getRaw(ParityCalc.name));
        empty.set(ParityCalc.name, "Noop");
        eq(multi.get(ParityCalc.name), "C1");
        eq(multi.getRaw(ParityCalc.name), "C1");

        Throwable dateMulti = throwsOf(IllegalStateException.class,
                () -> multi.getDate(ParityCalc.date_value));
        isTrue(dateMulti.getMessage().contains("requires a single record, got 2"),
                dateMulti.getMessage());
        Throwable dateEmpty = throwsOf(IllegalStateException.class,
                () -> empty.getDate(ParityCalc.date_value));
        isTrue(dateEmpty.getMessage().contains("requires a single record, got 0"),
                dateEmpty.getMessage());
        Throwable timeMulti = throwsOf(IllegalStateException.class,
                () -> multi.getInstant(ParityCalc.datetime_value));
        isTrue(timeMulti.getMessage().contains("requires a single record, got 2"),
                timeMulti.getMessage());
        Throwable timeEmpty = throwsOf(IllegalStateException.class,
                () -> empty.getInstant(ParityCalc.datetime_value));
        isTrue(timeEmpty.getMessage().contains("requires a single record, got 0"),
                timeEmpty.getMessage());
        Throwable refMulti = throwsOf(IllegalStateException.class,
                () -> multi.getReference(ParityCalc.ref_value));
        isTrue(refMulti.getMessage().contains("requires a single record, got 2"),
                refMulti.getMessage());
        Throwable refEmpty = throwsOf(IllegalStateException.class,
                () -> empty.getReference(ParityCalc.ref_value));
        isTrue(refEmpty.getMessage().contains("requires a single record, got 0"),
                refEmpty.getMessage());
        Throwable ensureEmpty = throwsOf(IllegalStateException.class, empty::ensureOne);
        isTrue(ensureEmpty.getMessage().contains("recordset must contain exactly one record, got 0"),
                ensureEmpty.getMessage());

        multi.set(ParityCalc.name, "Renamed");
        eq(env.read("parity.calc", c1.id(), "name"), "Renamed");
        eq(env.read("parity.calc", c2.id(), "name"), "Renamed");
        c1 = env.of(ParityCalc.class).browse(c1.id());
        c1.setDate(ParityCalc.date_value, LocalDate.of(2025, 3, 4));
        eq(env.read("parity.calc", c1.id(), "date_value"), "2025-03-04");

        Throwable wrongDate = throwsOf(IllegalArgumentException.class,
                () -> multi.getInstant(ParityCalc.date_value));
        isTrue(wrongDate.getMessage().contains("not a datetime field"), wrongDate.getMessage());
        Throwable wrongRef = throwsOf(IllegalArgumentException.class,
                () -> multi.getReference(ParityCalc.date_value));
        isTrue(wrongRef.getMessage().contains("not a reference field"), wrongRef.getMessage());
    }

    @Test("Given a model with a counting read override and typed search; when fetch and searchFetch are called; then fields are warmed through the existing read path without persisting or adding a second cache")
    public void rs006FetchAndSearchFetchWarmReadPath() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int f1 = env.create("parity.facade", map("name", "B", "tag", "x"));
        int f2 = env.create("parity.facade", map("name", "A", "tag", "x"));
        int f3 = env.create("parity.facade", map("name", "C", "tag", "y"));
        int totalBefore = env.searchCount("parity.facade", Query.of());
        ParityFacade.readCalls = 0;

        ParityFacade fac = env.of(ParityFacade.class).browse(f1);
        ParityFacade fetched = fac.fetch("name", "tag");
        eq(ParityFacade.readCalls, 1);
        eq(fetched.ids(), List.of(f1));
        eq(fetched.env(), env);
        eq(fetched.getRaw(ParityFacade.name), "B");
        eq(env.searchCount("parity.facade", Query.of()), totalBefore);

        int callsAfterFetch = ParityFacade.readCalls;
        ParityFacade emptyFetch = env.of(ParityFacade.class).browse(List.of())
                .fetch("name", "tag");
        eq(emptyFetch.count(), 0);
        eq(ParityFacade.readCalls, callsAfterFetch);
        fac.fetch();
        isTrue(ParityFacade.readCalls > callsAfterFetch);

        int callsBeforeSearch = ParityFacade.readCalls;
        ParityFacade found = env.of(ParityFacade.class)
                .searchFetch(List.of(List.of("tag", "=", "x")), "name", "tag");
        eq(found.ids(), List.of(f1, f2));
        isTrue(ParityFacade.readCalls > callsBeforeSearch);
        eq(found.get(ParityFacade.name), "B");
        eq(env.searchCount("parity.facade", Query.of()), totalBefore);

        int callsBeforeQuery = ParityFacade.readCalls;
        ParityFacade ordered = env.of(ParityFacade.class)
                .searchFetch(Query.of().domain(List.of(List.of("tag", "=", "x")))
                        .order("name desc"), "name");
        eq(ordered.ids(), List.of(f1, f2));
        isTrue(ParityFacade.readCalls > callsBeforeQuery);
        eq(env.searchCount("parity.facade", Query.of()), totalBefore);

        ParityFacade none = env.of(ParityFacade.class)
                .searchFetch(List.of(List.of("tag", "=", "missing")), "name");
        eq(none.count(), 0);
        eq(env.searchCount("parity.facade", Query.of()), totalBefore);

        AccessControl denyRead = aclDeny("parity.facade", "read", null);
        Env user = new Env(mgr.current(), store, 2).withAcl(denyRead);
        Throwable deniedFetch = throwsOf(AccessError.class,
                () -> user.of(ParityFacade.class).browse(f1).fetch("name"));
        isTrue(deniedFetch.getMessage().contains("not allowed to read parity.facade"),
                deniedFetch.getMessage());
        Throwable deniedSearch = throwsOf(AccessError.class,
                () -> user.of(ParityFacade.class).searchFetch(List.of(), "name"));
        isTrue(deniedSearch.getMessage().contains("not allowed to read parity.facade"),
                deniedSearch.getMessage());
    }

    @Test("Given non-stored and stored related fields, proxy relations and invalid related declarations; when source records change through direct and reverse relation writes; then related values evaluate through existing paths, stored related recomputes on dependency changes, and invalid paths fail before publication")
    public void field001RelatedFieldsAndInvalidDeclarations() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int p1 = partner(env, "Acme", "a@x", "ACME");
        int p2 = partner(env, "Beta", "b@x", "BETA");
        int item = env.create("parity.item", map("name", "I", "partner_id", p1));
        ParityItem rec = env.of(ParityItem.class).browse(item);
        eq(rec.get(ParityItem.partner_name), "Acme");
        eq(rec.get(ParityItem.partner_email), "a@x");
        eq(rec.get(ParityItem.partner_code), "ACME");
        isTrue(mgr.current().model("parity.item").fields.get("partner_name").readonly);
        isTrue(mgr.current().model("parity.item").fields.get("partner_email").readonly);
        isFalse(mgr.current().model("parity.item").fields.get("partner_code").readonly);

        rec.set(ParityItem.partner_code, "MANUAL");
        eq(env.read("parity.item", item, "partner_code"), "MANUAL");
        env.write("parity.partner", List.of(p1), map("code", "ACME2", "email", "a2@x"));
        eq(env.read("parity.item", item, "partner_code"), "ACME2");
        eq(env.read("parity.item", item, "partner_email"), "a2@x");
        eq(rec.get(ParityItem.partner_name), "Acme");

        rec.set(ParityItem.partner_id, p2);
        eq(env.read("parity.item", item, "partner_email"), "b@x");
        eq(env.read("parity.item", item, "partner_code"), "BETA");
        eq(rec.get(ParityItem.partner_name), "Beta");
        env.write("parity.partner", List.of(p2), map("name", "Beta2", "email", "b2@x"));
        eq(rec.get(ParityItem.partner_name), "Beta2");
        eq(env.read("parity.item", item, "partner_email"), "b2@x");

        int lead = env.create("parity.lead", map("partner_id", p1, "title", "L"));
        ParityLead leadRec = env.of(ParityLead.class).browse(lead);
        eq(env.read("parity.lead", lead, "name"), "Acme");
        eq(env.read("parity.lead", lead, "email"), "a2@x");
        eq(leadRec.get(ParityLead.partner_display), "Acme");
        eq(leadRec.get(ParityLead.partner_email_copy), "a2@x");
        env.write("parity.partner", List.of(p1), map("name", "Acme3", "email", "a3@x"));
        eq(leadRec.get(ParityLead.partner_display), "Acme3");
        eq(env.read("parity.lead", lead, "partner_email_copy"), "a3@x");

        int p3 = partner(env, "Gamma", "g@x", "GAMMA");
        ParityLead updatedLead = env.of(ParityLead.class).browse(lead);
        updatedLead.set(ParityLead.partner_id, p3);
        eq(env.read("parity.lead", lead, "partner_email_copy"), "g@x");
        eq(updatedLead.get(ParityLead.partner_display), "Gamma");
        env.write("parity.partner", List.of(p3), map("email", "g2@x"));
        eq(env.read("parity.lead", lead, "partner_email_copy"), "g2@x");

        ModelDef def = ModelDef.define("check", "w.related")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("parity.partner").build())
                .field(FieldDef.of("pname", FieldType.CHAR).related("partner_id.name").build())
                .build();
        eq(def.fields.get(2).readonly, true);
        eq(def.fields.get(2).depends, List.of("partner_id.name"));
        ModelDef decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(def))).get(0);
        eq(decoded.fields.get(2).related, "partner_id.name");
        isTrue(decoded.fields.get(2).readonly);
        ModelDef writable = ModelDef.define("check", "w.related_w")
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("parity.partner").build())
                .field(FieldDef.of("pcode", FieldType.CHAR).related("partner_id.code")
                        .readonly(false).build()).build();
        ModelDef writableBack = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(writable))).get(0);
        eq(writableBack.fields.get(1).related, "partner_id.code");
        isFalse(writableBack.fields.get(1).readonly);

        Throwable blank = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().related(" "));
        isTrue(blank.getMessage().contains("related path is required"), blank.getMessage());
        Throwable malformed = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().related("Bad-Name"));
        isTrue(malformed.getMessage().contains("invalid related path"), malformed.getMessage());
        Throwable both = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().compute("name").related("name"));
        isTrue(both.getMessage().contains("cannot have both compute and related"),
                both.getMessage());
        Throwable both2 = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().related("name").compute("name"));
        isTrue(both2.getMessage().contains("cannot have both compute and related"),
                both2.getMessage());
        assertCompileFails(NonRelationalRelatedModel.class,
                "related path segment is not relational");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(MissingRelatedHopModel.class)).get(0),
                "unknown related field missing");
        assertActivationFails(
                ModelClassCompiler.compile("model_api_check", List.of(MissingRelatedComodelModel.class)).get(0),
                "unknown comodel");
        Throwable cyclic = throwsOf(RuntimeException.class, () -> new RegistryManager(
                ModelClassCompiler.compile("model_api_check", List.of(CyclicRelatedModel.class))));
        isTrue(String.valueOf(cyclic.getMessage()).toLowerCase().contains("cyclic"),
                cyclic.getMessage());
    }

    private static List<Object> runM2mCommands(Env env) throws Exception {
        int t1 = env.create("parity.tag", map("name", "T1"));
        int t2 = env.create("parity.tag", map("name", "T2"));
        int t3 = env.create("parity.tag", map("name", "T3"));
        int item = env.create("parity.item", map("name", "Item", "tag_ids", List.of(t1, t2)));
        int otherItem = env.create("parity.item", map("name", "OtherItem",
                "tag_ids", List.of(t3)));
        env.write("parity.item", List.of(item), map("tag_ids", List.of(
                Command.clear(),
                Command.link(t1, t3),
                Command.link(t2),
                Command.unlink(t3),
                Command.update(t1, map("name", "T1x")),
                Command.set(t2, t3),
                Command.create(map("name", "Made")),
                Command.delete(t3))));
        List<Integer> finalTags = ints(env.read("parity.item", item, "tag_ids"));
        int made = finalTags.get(finalTags.size() - 1);
        return List.of(
                finalTags,
                env.read("parity.tag", t1, "name"),
                env.read("parity.item", otherItem, "tag_ids"),
                ints(env.read("parity.tag", t2, "item_ids")),
                env.read("parity.tag", made, "name"),
                ints(env.read("parity.tag", made, "item_ids")),
                env.recordExists("parity.tag", t3));
    }

    @Test("Given typed Command values, command tuples and invalid command inputs on one2many and many2many fields; when commands are executed through create, write and set; then all codes mutate relations and targets in order with rollback, inverse sync and ondelete semantics, and invalid or foreign commands fail explicitly")
    public void field004CommandFactoriesAndExecution() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        List<Object> memState = runM2mCommands(env);
        List<Object> finalTags = (List<Object>) memState.get(0);
        eq(finalTags.size(), 2);
        eq(memState.get(1), "T1x");
        eq(memState.get(2), List.of());
        scaleState(memState, 6, 6);
        List<Object> jdbcState = new ArrayList<>();
        withJdbc("parity-commands", jdbc -> jdbcState.addAll(runM2mCommands(jdbc)));
        eq(jdbcState, memState);

        int tagA = env.create("parity.tag", map("name", "RawA"));
        int tagB = env.create("parity.tag", map("name", "RawB"));
        int item = env.create("parity.item", map("name", "RawItem"));
        ParityItem rec = env.of(ParityItem.class).browse(item);
        eq(env.read("parity.item", item, "tag_ids"), List.of());
        rec.set(ParityItem.tag_ids, Command.link(tagA));
        eq(env.read("parity.item", item, "tag_ids"), List.of(tagA));
        env.write("parity.item", List.of(item), map("tag_ids",
                List.of(List.of(Command.SET, 0, List.of(tagB, tagA)))));
        eq(env.read("parity.item", item, "tag_ids"), List.of(tagB, tagA));
        eq(ints(env.read("parity.tag", tagA, "item_ids")), List.of(item));
        eq(ints(env.read("parity.tag", tagB, "item_ids")), List.of(item));

        Throwable updateRollback = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item), map("tag_ids", List.of(
                        Command.update(tagA, map("name", "Changed")),
                        Command.link(999999)))));
        isTrue(updateRollback.getMessage().contains("missing parity.tag record #999999"),
                updateRollback.getMessage());
        eq(env.read("parity.tag", tagA, "name"), "RawA");
        eq(env.read("parity.item", item, "tag_ids"), List.of(tagB, tagA));
        Throwable missing = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item),
                        map("tag_ids", List.of(Command.link(999999)))));
        isTrue(missing.getMessage().contains("missing parity.tag record #999999"),
                missing.getMessage());
        eq(env.read("parity.item", item, "tag_ids"), List.of(tagB, tagA));
        eq(ints(env.read("parity.tag", tagA, "item_ids")), List.of(item));

        Env env2 = new Env(mgr.current(), store);
        ParityTag foreignTag = env2.of(ParityTag.class).browse(tagA);
        Throwable foreignEnv = throwsOf(IllegalArgumentException.class,
                () -> rec.set(ParityItem.tag_ids, Command.link(foreignTag)));
        isTrue(foreignEnv.getMessage().contains("belongs to a different Env"),
                foreignEnv.getMessage());
        ParityItem wrongModelRecord = env.of(ParityItem.class).browse(item);
        Throwable foreignModel = throwsOf(IllegalArgumentException.class,
                () -> rec.set(ParityItem.tag_ids, Command.link(wrongModelRecord)));
        isTrue(foreignModel.getMessage().contains("does not match comodel parity.tag"),
                foreignModel.getMessage());
        Throwable mixed = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item),
                        map("tag_ids", List.of(tagA, Command.link(tagB)))));
        isTrue(mixed.getMessage().contains("cannot mix record ids and commands"),
                mixed.getMessage());
        Throwable notX2many = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item), map("name", Command.clear())));
        isTrue(notX2many.getMessage().contains("commands are only valid for x2many fields"),
                notX2many.getMessage());
        Throwable setOnScalar = throwsOf(IllegalArgumentException.class,
                () -> rec.set(ParityItem.name, Command.clear()));
        isTrue(setOnScalar.getMessage().contains("name is not an x2many field"),
                setOnScalar.getMessage());

        Throwable unknown = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item),
                        map("tag_ids", List.of(List.of(99, 0, 0)))));
        isTrue(unknown.getMessage().contains("unknown x2many command code: 99"),
                unknown.getMessage());
        Throwable arity = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.item", List.of(item),
                        map("tag_ids", List.of(List.of(4)))));
        isTrue(arity.getMessage().contains("x2many command 4 expects 1 argument(s), got 0"),
                arity.getMessage());
        Throwable badRaw = throwsOf(IllegalArgumentException.class, () -> Command.from("x"));
        isTrue(badRaw.getMessage().contains("invalid x2many command"), badRaw.getMessage());
        throwsOf(IllegalArgumentException.class, () -> Command.from(null));
        Throwable noTargets = throwsOf(IllegalArgumentException.class, Command::link);
        isTrue(noTargets.getMessage().contains("command requires target ids"),
                noTargets.getMessage());
        Throwable badId = throwsOf(IllegalArgumentException.class, () -> Command.link(0));
        isTrue(badId.getMessage().contains("link id must be positive"), badId.getMessage());
        Throwable badUpdate = throwsOf(IllegalArgumentException.class,
                () -> Command.update(0, Map.of()));
        isTrue(badUpdate.getMessage().contains("update command id must be positive"),
                badUpdate.getMessage());

        int o2mItem = env.create("parity.item", map("name", "O2M", "line_ids", List.of(
                Command.create(map("name", "L1")), Command.create(map("name", "L2")))));
        List<Integer> lineIds = ints(env.read("parity.item", o2mItem, "line_ids"));
        eq(lineIds.size(), 2);
        eq(env.read("parity.line", lineIds.get(0), "name"), "L1");
        eq(env.read("parity.line", lineIds.get(0), "item_id"), o2mItem);
        env.write("parity.item", List.of(o2mItem), map("line_ids",
                List.of(Command.update(lineIds.get(0), map("name", "L1x")))));
        eq(env.read("parity.line", lineIds.get(0), "name"), "L1x");
        int otherItem = env.create("parity.item", map("name", "OtherItem"));
        int extraLine = env.create("parity.line", map("name", "L3", "item_id", otherItem));
        env.of(ParityItem.class).browse(o2mItem).set(ParityItem.line_ids,
                Command.link(extraLine));
        eq(env.read("parity.line", extraLine, "item_id"), o2mItem);
        isFalse(ints(env.read("parity.item", otherItem, "line_ids")).contains(extraLine));
        env.write("parity.item", List.of(o2mItem), map("line_ids",
                List.of(Command.unlink(lineIds.get(1)))));
        isNull(env.read("parity.line", lineIds.get(1), "item_id"));
        eq(ints(env.read("parity.item", o2mItem, "line_ids")).size(), 2);
        env.write("parity.item", List.of(o2mItem), map("line_ids",
                List.of(Command.set(lineIds.get(0)))));
        isNull(env.read("parity.line", extraLine, "item_id"));
        eq(env.read("parity.item", o2mItem, "line_ids"), List.of(lineIds.get(0)));
        env.write("parity.item", List.of(o2mItem), map("line_ids",
                List.of(Command.delete(lineIds.get(0)))));
        isFalse(env.recordExists("parity.line", lineIds.get(0)));
        eq(env.read("parity.item", o2mItem, "line_ids"), List.of());
        env.write("parity.item", List.of(o2mItem), map("line_ids", List.of(
                Command.create(map("name", "L4")), Command.create(map("name", "L5")))));
        List<Integer> more = ints(env.read("parity.item", o2mItem, "line_ids"));
        eq(more.size(), 2);
        eq(env.read("parity.line", more.get(0), "name"), "L4");
        eq(env.read("parity.line", more.get(1), "name"), "L5");
        eq(env.read("parity.line", more.get(0), "item_id"), o2mItem);
        env.write("parity.item", List.of(o2mItem), map("line_ids",
                List.of(Command.clear())));
        isNull(env.read("parity.line", more.get(0), "item_id"));
        isNull(env.read("parity.line", more.get(1), "item_id"));
        eq(env.read("parity.item", o2mItem, "line_ids"), List.of());
    }

    private static void scaleState(List<Object> state, int index, int count) {
        // helper reserved for shape documentation; equality between stores is asserted by list eq
    }

    @Test("Given methods accepting JSON values, typed Record and ModelSet parameters and a trailing @Kwargs map; when invoked through Java calls, RPC positional args and callKw kwargs; then numeric narrowing is checked, records bind to the caller Env or fail, kwargs forward to @Kwargs and non-empty kwargs without it fail explicitly")
    public void meth001RichArgumentsTypedRecordsAndKwargs() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        ParityCalc calc = env.of(ParityCalc.class).create(map("name", "Calc"));
        int calcId = calc.id();
        int p1 = partner(env, "Alice", "a@x", "A");
        int p2 = partner(env, "Bob", "b@x", "B");
        ParityPartner partners = env.of(ParityPartner.class).browse(List.of(p1, p2));

        eq(env.invoke("parity.calc", List.of(), "echo_values", new Object[]{
                "s", List.of(1, 2), map("k", "v"), "any"}), "s|2|v|any");
        eq(env.invoke("parity.calc", List.of(), "echo_values", new Object[]{
                null, null, null, null}), "null|null|null|null");
        eq(env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                1, 2, 3L, 4L, 1.5, 2.5, true, false}), "1|2|3|4|1.5|2.5|true|false");
        eq(env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                1, null, 2L, null, 1.5, null, true, null}), "1|null|2|null|1.5|null|true|null");
        Throwable intFraction = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                        1.5, 2, 3L, 4L, 1.5, 2.5, true, false}));
        isTrue(intFraction.getMessage().contains("argument 0 expects int but got Double"),
                intFraction.getMessage());
        Throwable intOverflow = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                        5_000_000_000L, 2, 3L, 4L, 1.5, 2.5, true, false}));
        isTrue(intOverflow.getMessage().contains("argument 0 expects int but got Long"),
                intOverflow.getMessage());
        Throwable longFraction = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                        1, 2, 3.5, 4L, 1.5, 2.5, true, false}));
        isTrue(longFraction.getMessage().contains("argument 2 expects long but got Double"),
                longFraction.getMessage());
        Throwable booleanTwo = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                        1, 2, 3L, 4L, 1.5, 2.5, 2, false}));
        isTrue(booleanTwo.getMessage().contains("argument 6 expects boolean but got Integer"),
                booleanTwo.getMessage());
        Throwable nullPrimitive = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_numeric", new Object[]{
                        null, 2, 3L, 4L, 1.5, 2.5, true, false}));
        isTrue(nullPrimitive.getMessage().contains("argument 0 expects int but got null"),
                nullPrimitive.getMessage());
        Throwable nonJson = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_values", new Object[]{
                        "s", null, null, new Object()}));
        isTrue(nonJson.getMessage().contains("argument 3 expects Object"), nonJson.getMessage());
        Map<Object, Object> badKeyMap = new HashMap<>();
        badKeyMap.put(1, "x");
        Throwable badJsonMap = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(), "echo_values", new Object[]{
                        "s", null, null, badKeyMap}));
        isTrue(badJsonMap.getMessage().contains("argument 3 expects Object"),
                badJsonMap.getMessage());

        eq(rpc(1, "parity.calc", "echo_numeric",
                List.of(7, 8, 9, 10, 2.5, 3.5, true, false), Map.of()),
                "7|8|9|10|2.5|3.5|true|false");
        Throwable rpcFraction = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "echo_numeric",
                List.of(1.5, 8, 9, 10, 2.5, 3.5, true, false), Map.of()));
        isTrue(rpcFraction.getMessage().contains("argument 0 expects int but got Double"),
                rpcFraction.getMessage());
        Throwable rpcBool = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "echo_numeric",
                List.of(7, 8, 9, 10, 2.5, 3.5, 2, false), Map.of()));
        isTrue(rpcBool.getMessage().contains("argument 6 expects boolean but got Integer"),
                rpcBool.getMessage());
        eq(rpc(1, "parity.calc", "echo_values",
                List.of("s", List.of(1, 2), map("k", "v"), "any"), Map.of()), "s|2|v|any");
        eq(rpc(1, "parity.calc", "echo_values",
                Arrays.asList(null, null, null, null), Map.of()), "null|null|null|null");

        eq(env.invoke("parity.calc", List.of(calcId), "partner_count",
                new Object[]{partners}), "2");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_count",
                new Object[]{p1}), "1");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_count",
                new Object[]{List.of(p1, p2)}), "2");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_count",
                new Object[]{null}), "null");
        int tag = env.create("parity.tag", map("name", "T"));
        ParityTag tagRec = env.of(ParityTag.class).browse(tag);
        Throwable wrongModel = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(calcId), "partner_count",
                        new Object[]{tagRec}));
        isTrue(wrongModel.getMessage().contains("expects parity.partner record but got parity.tag"),
                wrongModel.getMessage());
        Env env2 = new Env(mgr.current(), store);
        ParityPartner foreign = env2.of(ParityPartner.class).browse(p1);
        Throwable crossEnv = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(calcId), "partner_count",
                        new Object[]{foreign}));
        isTrue(crossEnv.getMessage().contains("record belongs to a different Env"),
                crossEnv.getMessage());
        eq(rpc(1, "parity.calc", "partner_count",
                List.of(List.of(calcId), p1), Map.of()), "1");
        eq(rpc(1, "parity.calc", "partner_count",
                List.of(List.of(calcId), List.of(p1, p2)), Map.of()), "2");
        Throwable badRecordId = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "partner_count", List.of(List.of(calcId), -1), Map.of()));
        isTrue(badRecordId.getMessage().contains("argument 0 expects ParityPartner"),
                badRecordId.getMessage());
        Throwable badRecordString = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "partner_count", List.of(List.of(calcId), "x"), Map.of()));
        isTrue(badRecordString.getMessage().contains("argument 0 expects ParityPartner"),
                badRecordString.getMessage());

        eq(env.invoke("parity.calc", List.of(calcId), "partner_names",
                new Object[]{List.of(1, 2, 3), partners}), "3:Alice,Bob");
        eq(rpc(1, "parity.calc", "partner_names",
                List.of(List.of(calcId), List.of("u", "v"), List.of(p1, p2)), Map.of()),
                "2:Alice,Bob");

        eq(env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                new Object[]{env.of(ParityPartner.class)}), "parity.partner:ParityPartner");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                new Object[]{partners}), "parity.partner:ParityPartner");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                new Object[]{env.of(ParityPartner.class).browse(p1)}),
                "parity.partner:ParityPartner");
        eq(env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                new Object[]{null}), "null");
        Throwable setEnv = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                        new Object[]{env2.of(ParityPartner.class)}));
        isTrue(setEnv.getMessage().contains("ModelSet belongs to a different Env"),
                setEnv.getMessage());
        @SuppressWarnings({"unchecked", "rawtypes"})
        ModelSet<ParityPartner> wrongSet = (ModelSet) env.of(ParityTag.class);
        Throwable setModel = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                        new Object[]{wrongSet}));
        isTrue(setModel.getMessage().contains("expects parity.partner ModelSet but got parity.tag"),
                setModel.getMessage());
        Throwable setBareId = throwsOf(IllegalArgumentException.class,
                () -> env.invoke("parity.calc", List.of(calcId), "partner_set_label",
                        new Object[]{p1}));
        isTrue(setBareId.getMessage().contains("expects ModelSet but got Integer"),
                setBareId.getMessage());
        Throwable rpcSet = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "partner_set_label",
                List.of(List.of(calcId), List.of(p1)), Map.of()));
        isTrue(rpcSet.getMessage().contains("expects ModelSet"), rpcSet.getMessage());

        eq(calc.callKw("tagged_args", List.of("pre"), map("suffix", "S", "n", 2)),
                "pre:S/2");
        eq(calc.callKw("tagged_args", List.of("pre"), Map.of()), "pre:null/null");
        eq(env.of(ParityCalc.class).callKw("model_kwargs", List.of("pre"),
                map("suffix", "S")), "M:pre:S");
        eq(env.of(ParityCalc.class).callKw("model_kwargs", List.of("pre"), Map.of()),
                "M:pre:null");
        eq(calc.call("tagged_args", "pre", map("suffix", "J", "n", 1)), "pre:J/1");
        Throwable noKw = throwsOf(IllegalArgumentException.class,
                () -> calc.callKw("plain_args", List.of("x"), map("k", 1)));
        isTrue(noKw.getMessage().contains(
                "parity.calc.plain_args does not accept keyword arguments: [k]"),
                noKw.getMessage());
        eq(calc.callKw("plain_args", List.of("x"), Map.of()), "plain:x");
        eq(rpc(1, "parity.calc", "tagged_args",
                List.of(List.of(calcId), "pre"), map("suffix", "RPC", "n", 3)),
                "pre:RPC/3");
        eq(rpc(1, "parity.calc", "model_kwargs", List.of("pre"),
                map("suffix", "RPC")), "M:pre:RPC");
        eq(rpc(1, "parity.calc", "tagged_args",
                List.of(List.of(calcId), "pre"), Map.of()), "pre:null/null");
        Throwable rpcNoKw = throwsOf(IllegalArgumentException.class, () -> rpc(1,
                "parity.calc", "plain_args", List.of(List.of(calcId), "x"), map("k", 1)));
        isTrue(rpcNoKw.getMessage().contains(
                "parity.calc.plain_args does not accept keyword arguments: [k]"),
                rpcNoKw.getMessage());

        jodoo.core.meta.Model calcModel = mgr.current().model("parity.calc");
        isTrue(calcModel.kwargsMethods.contains("tagged_args"));
        isTrue(calcModel.kwargsMethods.contains("model_kwargs"));
        isFalse(calcModel.kwargsMethods.contains("plain_args"));
        eq((ModelIntrospector.models(mgr).get("models") instanceof Map<?, ?> mm
                ? ((Map<?, ?>) mm.get("parity.calc")).get("kwargs_methods") : null),
                List.of("tagged_args", "model_kwargs"));
        eq(ModelApiSchema.schema(mgr.current(), "parity.calc").get("kwargs_methods"),
                List.of("tagged_args", "model_kwargs"));
        assertCompileFails(KwargsNotTrailingModel.class, "@Kwargs must be the trailing parameter");
        assertCompileFails(KwargsNotMapModel.class, "@Kwargs parameter must be a Map");
    }

    @Test("Given model classes overriding copy, default_get, name_create, fields_get, create_multi, _read_group and four-argument onchange layers; when typed facades and RPC dispatch call them and invalid declarations are compiled; then layers run with invokeSuper base fallback, read_group reaches _read_group, camelCase aliases canonicalize, legacy three-argument onchange layers compose, and invalid signatures fail compilation")
    public void meth002CanonicalHelperMethodLayers() throws Exception {
        modules.install("model_api_parity");
        Env pinned = env();
        long pinnedGeneration = mgr.generation();
        eq(pinned.reg.model("parity.facade").methodChain("copy").size(), 1);
        eq(pinned.reg.model("parity.facade").methodKind("copy"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.facade").methodKind("default_get"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.facade").methodKind("name_create"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.facade").methodKind("fields_get"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.batch").methodKind("create_multi"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.onchange").methodKind("onchange"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.onchange_canonical").methodKind("onchange"), MethodKind.UNDECLARED);
        eq(pinned.reg.model("parity.raw_group").methodKind("_read_group"), MethodKind.UNDECLARED);
        jodoo.core.meta.Model facade = pinned.reg.model("parity.facade");
        isTrue(facade.methodNames().contains("copy"));
        isTrue(facade.methodNames().contains("default_get"));
        isTrue(facade.methodNames().contains("name_create"));
        isTrue(facade.methodNames().contains("fields_get"));
        isTrue(pinned.reg.model("parity.batch").methodNames().contains("create_multi"));
        isTrue(pinned.reg.model("parity.onchange").methodNames().contains("onchange"));
        isTrue(pinned.reg.model("parity.onchange_canonical").methodNames().contains("onchange"));
        isTrue(pinned.reg.model("parity.raw_group").methodNames().contains("_read_group"));
        Map<String, Object> introspected = (Map<String, Object>) ((Map<String, Object>)
                ModelIntrospector.models(mgr).get("models")).get("parity.facade");
        isTrue(((List<?>) introspected.get("methods")).contains("copy"));

        modules.install("model_api_parity_ext");
        eq(mgr.generation(), pinnedGeneration + 1);
        eq(pinned.reg.model("parity.facade").methodChain("copy").size(), 1);
        Env current = env();
        eq(current.reg.model("parity.facade").methodChain("copy").size(), 2);
        eq(current.reg.model("parity.raw_group").methodChain("_read_group").size(), 1);
        eq(current.reg.model("parity.raw_group").methodChain("read_group").size(), 1);

        ParityRawGroup.rawCalls = 0;
        ParityRawGroupExt.readGroupCalls = 0;
        pinned.create("parity.raw_group", map("name", "R1", "group_name", "A", "amount", 5));
        pinned.create("parity.raw_group", map("name", "R2", "group_name", "A", "amount", 7));
        pinned.create("parity.raw_group", map("name", "R3", "group_name", "B", "amount", 3));
        List<Map<String, Object>> pinnedRaw = pinned.of(ParityRawGroup.class)
                .readGroup(List.of("group_name"), List.of("amount:sum"), List.of());
        eq(ParityRawGroup.rawCalls, 1);
        eq(ParityRawGroupExt.readGroupCalls, 0);
        eq(pinnedRaw.size(), 2);
        isTrue(pinnedRaw.stream().allMatch(row -> Boolean.TRUE.equals(row.get("__raw_layer"))),
                "pinned _read_group layer must decorate rows");
        isTrue(pinnedRaw.stream().noneMatch(row -> row.containsKey("__read_group_layer")),
                "pinned generation must not observe extension layers");
        Map<String, Object> rawGroupA = groupRow(pinnedRaw, "group_name", "A");
        eq(rawGroupA.get("__count"), 2);
        numEq(rawGroupA.get("amount:sum"), 12.0);
        eq(groupRow(pinnedRaw, "group_name", "B").get("amount:sum"), 3.0);

        ParityRawGroup.rawCalls = 0;
        ParityRawGroupExt.readGroupCalls = 0;
        List<Map<String, Object>> currentRaw = current.of(ParityRawGroup.class)
                .readGroup(List.of("group_name"), List.of("amount:sum"), List.of());
        eq(ParityRawGroup.rawCalls, 1);
        eq(ParityRawGroupExt.readGroupCalls, 1);
        isTrue(currentRaw.stream().allMatch(row -> Boolean.TRUE.equals(row.get("__raw_layer"))
                        && Boolean.TRUE.equals(row.get("__read_group_layer"))),
                "read_group base must reach the _read_group layer");
        eq(groupRow(currentRaw, "group_name", "A").get("__count"), 2);
        Object rpcRaw = rpc(1, "parity.raw_group", "read_group",
                List.of(List.of(), List.of("group_name"), List.of("amount:sum")), Map.of());
        isTrue(rpcRaw instanceof List<?>);
        isTrue(((List<?>) rpcRaw).stream().allMatch(o -> o instanceof Map<?, ?> m
                        && Boolean.TRUE.equals(m.get("__raw_layer"))
                        && Boolean.TRUE.equals(m.get("__read_group_layer"))),
                "RPC read_group must route through read_group and _read_group layers");
        Object rpcRawDirect = rpc(1, "parity.raw_group", "_read_group",
                List.of(List.of(), List.of("group_name"), List.of("amount:sum")), Map.of());
        isTrue(rpcRawDirect instanceof List<?>);
        isTrue(((List<?>) rpcRawDirect).stream().allMatch(o -> o instanceof Map<?, ?> m
                        && Boolean.TRUE.equals(m.get("__raw_layer"))),
                "RPC _read_group must enter the _read_group layer");

        ParityFacade.copyCalls = 0;
        ParityFacadeExt.copyCalls = 0;
        int pinnedFacade = pinned.create("parity.facade", map("name", "Pinned", "tag", "t"));
        pinned.of(ParityFacade.class).browse(pinnedFacade).copy(Map.of());
        eq(ParityFacade.copyCalls, 1);
        eq(ParityFacadeExt.copyCalls, 0);

        ParityFacade.copyCalls = 0;
        ParityFacadeExt.copyCalls = 0;
        ParityFacade.defaultGetCalls = 0;
        ParityFacade.nameCreateCalls = 0;
        ParityFacade.fieldsGetCalls = 0;
        ParityBatch.createMultiCalls = 0;
        ParityOnchange.onchangeCalls = 0;
        int facId = current.create("parity.facade", map("name", "F", "tag", "t"));
        ParityFacade fac = current.of(ParityFacade.class).browse(facId);
        ParityFacade facCopy = fac.copy(map("name", "F2"));
        eq(facCopy.get(ParityFacade.name), "F2");
        eq(facCopy.get(ParityFacade.tag), "ext");
        eq(facCopy.get(ParityFacade.qty), 9);
        eq(ParityFacade.copyCalls, 1);
        eq(ParityFacadeExt.copyCalls, 1);

        ParityFacade.copyCalls = 0;
        ParityFacadeExt.copyCalls = 0;
        Object rpcCopy = rpc(1, "parity.facade", "copy",
                List.of(List.of(facId), map("qty", 4)), Map.of());
        isTrue(rpcCopy instanceof List<?>);
        eq(((List<?>) rpcCopy).size(), 1);
        int rpcCopyId = ((Number) ((List<?>) rpcCopy).get(0)).intValue();
        eq(current.read("parity.facade", rpcCopyId, "tag"), "ext");
        eq(current.read("parity.facade", rpcCopyId, "qty"), 4);
        eq(ParityFacade.copyCalls, 1);
        eq(ParityFacadeExt.copyCalls, 1);

        ParityFacade.defaultGetCalls = 0;
        Map<String, Object> defaults = current.of(ParityFacade.class)
                .defaultGet(List.of("qty", "tag"));
        eq(defaults.get("qty"), 2);
        eq(defaults.get("tag"), "layer-default");
        eq(ParityFacade.defaultGetCalls, 1);
        ParityFacade.defaultGetCalls = 0;
        Object rpcDefaults = rpc(1, "parity.facade", "default_get",
                List.of(List.of("qty", "tag")), Map.of());
        eq(((Map<String, Object>) rpcDefaults).get("tag"), "layer-default");
        eq(ParityFacade.defaultGetCalls, 1);

        ParityFacade.nameCreateCalls = 0;
        List<Object> created = current.of(ParityFacade.class).nameCreate("  Layer Name  ");
        eq(ParityFacade.nameCreateCalls, 1);
        eq(created.get(1), "Layer Name");
        ParityFacade.nameCreateCalls = 0;
        Object rpcName = rpc(1, "parity.facade", "name_create",
                List.of("  RPC Layer  "), Map.of());
        eq(ParityFacade.nameCreateCalls, 1);
        eq(((List<Object>) rpcName).get(1), "RPC Layer");

        ParityFacade.fieldsGetCalls = 0;
        Map<String, Object> fields = current.of(ParityFacade.class).fieldsGet();
        eq(ParityFacade.fieldsGetCalls, 1);
        eq(((Map<String, Object>) fields.get("name")).get("string"), "Layer Name");
        ParityFacade.fieldsGetCalls = 0;
        Object rpcFields = rpc(1, "parity.facade", "fields_get",
                List.of(List.of("name")), Map.of());
        eq(ParityFacade.fieldsGetCalls, 1);
        eq(((Map<String, Object>) ((Map<String, Object>) rpcFields).get("name")).get("string"),
                "Layer Name");
        ParityFacade.fieldsGetCalls = 0;
        rpc(1, "parity.facade", "fieldsGet", List.of(List.of("name")), Map.of());
        eq(ParityFacade.fieldsGetCalls, 1);
        ParityFacade.defaultGetCalls = 0;
        rpc(1, "parity.facade", "defaultGet", List.of(List.of("qty")), Map.of());
        eq(ParityFacade.defaultGetCalls, 1);
        ParityFacade.nameCreateCalls = 0;
        rpc(1, "parity.facade", "nameCreate", List.of("Alias"), Map.of());
        eq(ParityFacade.nameCreateCalls, 1);

        ParityBatch.createMultiCalls = 0;
        Object rpcBatch = rpc(1, "parity.batch", "createMulti",
                List.of(List.of(map("name", "CB"))), Map.of());
        isTrue(rpcBatch instanceof List<?>);
        eq(ParityBatch.createMultiCalls, 1);
        Object rpcBatchCreate = rpc(1, "parity.batch", "create",
                List.of(List.of(map("name", "CB2"))), Map.of());
        isTrue(rpcBatchCreate instanceof List<?>);
        eq(ParityBatch.createMultiCalls, 2);

        ParityOnchange.onchangeCalls = 0;
        Object onchange = rpc(1, "parity.onchange", "onchange",
                List.of(map("name", "Draft"), "name", Map.of()), Map.of());
        Map<String, Object> value = (Map<String, Object>)
                ((Map<String, Object>) onchange).get("value");
        eq(value.get("note"), "onchange:name");
        eq(ParityOnchange.onchangeCalls, 1);
        eq(store.ids("parity.onchange").size(), 0);

        AccessControl denyRead = aclDeny("parity.facade", "read", null);
        Env user = new Env(mgr.current(), store, 2).withAcl(denyRead);
        Throwable deniedDefault = throwsOf(AccessError.class,
                () -> user.of(ParityFacade.class).defaultGet(List.of("qty")));
        isTrue(deniedDefault.getMessage().contains("not allowed to read parity.facade"),
                deniedDefault.getMessage());
        Throwable deniedRpc = throwsOf(IllegalArgumentException.class,
                () -> rpcWith(rpcServer(denyRead), 2, "parity.facade", "default_get",
                        List.of(List.of("qty")), Map.of()));
        isTrue(deniedRpc.getMessage().contains("Access denied"), deniedRpc.getMessage());
        AccessControl denyCreate = aclDeny("parity.facade", "create", null);
        Env noCreate = new Env(mgr.current(), store, 2).withAcl(denyCreate);
        int before = current.searchCount("parity.facade", Query.of());
        Throwable deniedCopy = throwsOf(AccessError.class,
                () -> noCreate.of(ParityFacade.class).browse(facId).copy());
        isTrue(deniedCopy.getMessage().contains("not allowed to create parity.facade"),
                deniedCopy.getMessage());
        eq(current.searchCount("parity.facade", Query.of()), before);
        AccessControl denyRawRead = aclDeny("parity.raw_group", "read", null);
        Env rawUser = new Env(mgr.current(), store, 2).withAcl(denyRawRead);
        Throwable deniedRaw = throwsOf(AccessError.class,
                () -> rawUser.of(ParityRawGroup.class)
                        .readGroup(List.of("group_name"), List.of("amount:sum"), List.of()));
        isTrue(deniedRaw.getMessage().contains("not allowed to read parity.raw_group"),
                deniedRaw.getMessage());
        Throwable deniedRawRpc = throwsOf(IllegalArgumentException.class,
                () -> rpcWith(rpcServer(denyRawRead), 2, "parity.raw_group", "read_group",
                        List.of(List.of(), List.of("group_name"), List.of("amount:sum")),
                        Map.of()));
        isTrue(deniedRawRpc.getMessage().contains("Access denied"), deniedRawRpc.getMessage());

        assertCompileFails(BadCopyArityModel.class, "invalid parameter count");
        assertCompileFails(BadDefaultGetParamModel.class, "invalid parameter type");
        assertCompileFails(BadNameCreateReturnModel.class, "invalid return type");
        assertCompileFails(BadFieldsGetParamModel.class, "invalid parameter type");
        assertCompileFails(BadOnchangeArityModel.class, "invalid parameter count");
        assertCompileFails(BadOnchange4ParamModel.class, "invalid parameter type");
        assertCompileFails(BadOnchange5ArityModel.class, "invalid parameter count");
        assertCompileFails(BadCreateMultiParamModel.class, "invalid parameter type");
        assertCompileFails(StaticCopyModel.class,
                "CRUD base method must be a public instance method");
        assertCompileFails(BadRawGroupArityModel.class, "invalid parameter count");
        assertCompileFails(BadRawGroupParamModel.class, "invalid parameter type");
        assertCompileFails(BadRawGroupReturnModel.class, "invalid return type");
        assertCompileFails(StaticRawGroupModel.class,
                "CRUD base method must be a public instance method");
    }

    @Test("Given computed fields declaring inverseMethod and invalid inverse declarations; when the computed field is written through the ORM; then the inverse method receives the assigned value inside the Env transaction, re-entry fails explicitly, failures roll back all writes, and metadata exposes the inverse method name")
    public void field006InverseMethodWriteBack() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int id = env.create("parity.inverse", map("name", "Draft"));
        ParityInverse rec = env.of(ParityInverse.class).browse(id);
        eq(rec.get(ParityInverse.note), "note:Draft");

        rec.set(ParityInverse.note, "Hello");
        eq(env.read("parity.inverse", id, "name"), "Hello");
        eq(env.read("parity.inverse", id, "alias"), "alias:Hello");
        eq(rec.get(ParityInverse.note), "note:Hello");

        env.write("parity.inverse", List.of(id), map("note", "Raw"));
        eq(env.read("parity.inverse", id, "name"), "Raw");
        eq(env.read("parity.inverse", id, "alias"), "alias:Raw");

        Map<String, Object> introspected = (Map<String, Object>) ((Map<String, Object>)
                ModelIntrospector.models(mgr).get("models")).get("parity.inverse");
        Map<String, Object> noteMeta = (Map<String, Object>)
                ((Map<String, Object>) introspected.get("fields")).get("note");
        eq(noteMeta.get("inverse_method"), "_inverse_note");
        Map<String, Object> fieldsGet = ModelIntrospector.fieldsGet(mgr.current(), "parity.inverse");
        eq(((Map<String, Object>) fieldsGet.get("note")).get("inverse_method"), "_inverse_note");
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "parity.inverse");
        eq(((Map<String, Object>) ((Map<String, Object>) schema.get("fields")).get("note"))
                .get("inverse_method"), "_inverse_note");

        ModelDef def = ModelDef.define("model_api_check", "parity.decl_inverse")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("calc", FieldType.CHAR).compute("name", "name")
                        .inverseMethod("_inv").build())
                .method("_inv", (c, a) -> null, MethodKind.RECORD).build();
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(DeclarativeModelDefCodec.encode(List.of(def)));
        eq(decoded.get(0).fields.get(1).inverseMethod, "_inv");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_inverse")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("calc", FieldType.CHAR).compute("name", "name")
                        .inverseMethod("_missing").build()).build(),
                "inverse method not found");
        Throwable nonComputed = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("plain", FieldType.CHAR).inverseMethod("_inv").build());
        isTrue(nonComputed.getMessage().contains("inverse_method requires a computed field"),
                nonComputed.getMessage());
        Throwable badName = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().inverseMethod("Bad Name"));
        isTrue(badName.getMessage().contains("invalid inverse method name"), badName.getMessage());

        assertCompileFails(MissingInverseModel.class, "inverse method not found");
        assertCompileFails(StaticInverseModel.class, "inverse method must be a public instance method");
        assertCompileFails(ArityInverseModel.class, "inverse method must take exactly one parameter");
        assertCompileFails(TypeInverseModel.class, "incompatible with field");
        assertCompileFails(ReturnInverseModel.class, "inverse method must return void");
        assertCompileFails(NonComputedInverseModel.class, "inverse_method requires a computed field");

        String nameBefore = (String) env.read("parity.inverse", id, "name");
        String aliasBefore = (String) env.read("parity.inverse", id, "alias");
        Throwable recursive = throwsOf(IllegalStateException.class,
                () -> env.write("parity.inverse", List.of(id), map("note", "reenter")));
        isTrue(recursive.getMessage().contains("recursive inverse write"), recursive.getMessage());
        eq(env.read("parity.inverse", id, "name"), nameBefore);
        eq(env.read("parity.inverse", id, "alias"), aliasBefore);

        Throwable failed = throwsOf(IllegalStateException.class,
                () -> env.write("parity.inverse", List.of(id), map("note", "fail")));
        eq(failed.getMessage(), "inverse failed");
        eq(env.read("parity.inverse", id, "name"), nameBefore);
        eq(env.read("parity.inverse", id, "alias"), aliasBefore);

        throwsOf(IllegalStateException.class, () -> {
            env.inTransaction(() -> {
                env.write("parity.inverse", List.of(id), map("alias", "temporary"));
                env.write("parity.inverse", List.of(id), map("note", "fail"));
                return null;
            });
        });
        eq(env.read("parity.inverse", id, "name"), nameBefore);
        eq(env.read("parity.inverse", id, "alias"), aliasBefore);

        AccessControl denyWrite = aclDeny("parity.inverse", "write", null);
        Env restricted = new Env(mgr.current(), store, 2).withAcl(denyWrite);
        Throwable denied = throwsOf(AccessError.class,
                () -> restricted.write("parity.inverse", List.of(id), map("note", "Denied")));
        isTrue(denied.getMessage().contains("not allowed to write parity.inverse"),
                denied.getMessage());
        eq(env.read("parity.inverse", id, "name"), nameBefore);
    }

    @Test("Given models declaring @Onchange methods, four-argument and legacy three-argument onchange layers and invalid onchange declarations; when typed ModelSet.onchange with ids, changes, field names and fields spec and the web onchange service evaluate unsaved values; then staged values compose deterministically without persistence or automation, ACL filters input and output, and declarations fail before publication")
    public void onchange001OrmCoreTypedFacadeAndAnnotation() throws Exception {
        modules.install("model_api_parity");
        Env pinned = env();
        ParityOnchangeTyped.calls = 0;
        ParityOnchangeTypedExt.extCalls = 0;

        assertCompileFails(PrivateOnchangeModel.class, "onchange method must be public");
        assertCompileFails(StaticOnchangeModel.class, "onchange method must be a public instance method");
        assertCompileFails(ArgsOnchangeModel.class, "onchange method must take no parameters");
        assertCompileFails(EmptyOnchangeFieldsModel.class, "onchange must watch at least one field");
        assertCompileFails(InvalidOnchangeFieldModel.class, "invalid onchange field");
        assertCompileFails(DuplicateOnchangeFieldModel.class, "duplicate onchange field");
        assertCompileFails(CanonicalOnchangeModel.class, "must not override a CRUD method");
        Throwable missingField = throwsOf(IllegalArgumentException.class,
                () -> Registry.compose(1, ModelClassCompiler.compile("model_api_check",
                        List.of(MissingOnchangeFieldModel.class))));
        isTrue(missingField.getMessage().contains("unknown onchange field"), missingField.getMessage());
        Throwable missingMethod = throwsOf(IllegalArgumentException.class,
                () -> Registry.compose(1, List.of(ModelDef.define("model_api_check", "parity.bad_onchange")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .onchangeMethod("_missing", "name").build())));
        isTrue(missingMethod.getMessage().contains("onchange method not found"), missingMethod.getMessage());

        ModelSet<ParityOnchangeTyped> typed = pinned.of(ParityOnchangeTyped.class);
        Map<String, Object> first = typed.onchange(map("name", "Draft"), "name");
        Map<String, Object> firstValue = Json.object(Json.stringify(first.get("value")));
        eq(firstValue.get("title"), "A:Draft");
        eq(firstValue.get("note"), "B:A:Draft");
        eq(firstValue.get("stamp"), "S:Draft");
        eq(ParityOnchangeTyped.calls, 2);
        eq(store.ids("parity.onchange_typed").size(), 0);

        Map<String, Object> titleOnly = typed.onchange(map("title", "Head"), "title");
        Map<String, Object> titleValue = Json.object(Json.stringify(titleOnly.get("value")));
        eq(titleValue.get("note"), "T:Head");
        isTrue(!titleValue.containsKey("stamp"), "unrelated computes must not be staged");
        eq(ParityOnchangeTyped.calls, 3);

        Map<String, Object> untouched = typed.onchange(map("note", "Manual"), "note");
        isTrue(Json.object(Json.stringify(untouched.get("value"))).isEmpty(),
                "non-trigger fields must not stage");
        eq(ParityOnchangeTyped.calls, 3);

        int recId = pinned.create("parity.onchange_typed",
                map("name", "Stored", "title", "Old", "note", "Keep"));
        Map<String, Object> edited = typed.onchange(map("id", recId, "name", "Edited"), "name");
        Map<String, Object> editedValue = Json.object(Json.stringify(edited.get("value")));
        eq(editedValue.get("title"), "A:Edited");
        eq(editedValue.get("note"), "B:A:Edited");
        eq(editedValue.get("stamp"), "S:Edited");
        eq(pinned.read("parity.onchange_typed", recId, "name"), "Stored");
        eq(pinned.read("parity.onchange_typed", recId, "title"), "Old");

        Throwable overlayFail = throwsOf(IllegalStateException.class,
                () -> typed.onchange(map("flag", "fail"), "flag"));
        eq(overlayFail.getMessage(), "onchange failed");
        eq(pinned.read("parity.onchange_typed", recId, "title"), "Old");
        Map<String, Object> afterFail = typed.onchange(map("name", "Again"), "name");
        eq(Json.object(Json.stringify(afterFail.get("value"))).get("title"), "A:Again");

        ParityOnchangeTyped.calls = 0;
        Map<String, Object> canonicalFacade = typed.onchange(List.of(), map("name", "Canon"),
                List.of("name"), map("name", Map.of()));
        Map<String, Object> canonicalFacadeValue =
                Json.object(Json.stringify(canonicalFacade.get("value")));
        eq(canonicalFacadeValue.get("title"), "A:Canon");
        eq(canonicalFacadeValue.get("note"), "B:A:Canon");
        eq(canonicalFacadeValue.get("stamp"), "S:Canon");
        eq(ParityOnchangeTyped.calls, 2);
        Map<String, Object> optionalShape = typed.onchange(List.of(), map("name", "Opts"),
                null, null);
        eq(Json.object(Json.stringify(optionalShape.get("value"))).get("title"), "A:Opts");
        Map<String, Object> emptyInitial = typed.onchange(List.of(), map(), List.of(), Map.of());
        isTrue(Json.object(Json.stringify(emptyInitial.get("value"))).isEmpty(),
                "empty initial onchange must not stage values");
        int beforeStoredCalls = ParityOnchangeTyped.calls;
        Map<String, Object> storedFieldNames = typed.onchange(List.of(recId), map(),
                List.of("name"), Map.of());
        Map<String, Object> storedValue = Json.object(Json.stringify(storedFieldNames.get("value")));
        eq(storedValue.get("title"), "A:Stored");
        eq(storedValue.get("note"), "B:A:Stored");
        eq(storedValue.get("stamp"), "S:Stored");
        eq(ParityOnchangeTyped.calls, beforeStoredCalls + 2);
        eq(pinned.read("parity.onchange_typed", recId, "name"), "Stored");
        eq(pinned.read("parity.onchange_typed", recId, "title"), "Old");
        Object canonicalRpc = rpc(1, "parity.onchange_typed", "onchange",
                List.of(List.of(), map("name", "RpcCanon"), List.of("name"), Map.of()), Map.of());
        Map<String, Object> canonicalRpcValue = Json.object(Json.stringify(
                ((Map<String, Object>) canonicalRpc).get("value")));
        eq(canonicalRpcValue.get("title"), "A:RpcCanon");
        eq(canonicalRpcValue.get("note"), "B:A:RpcCanon");

        ParityOnchangeCanonical.calls = 0;
        ModelSet<ParityOnchangeCanonical> canonicalLayer =
                pinned.of(ParityOnchangeCanonical.class);
        Map<String, Object> layerNew = canonicalLayer.onchange(List.of(), map("name", "Draft"),
                List.of("name"), map("marker", true));
        Map<String, Object> layerNewValue = Json.object(Json.stringify(layerNew.get("value")));
        eq(layerNewValue.get("note"), "canonical:name");
        eq(layerNewValue.get("computed"), "A:Draft");
        eq(ParityOnchangeCanonical.calls, 1);
        eq(ParityOnchangeCanonical.lastIds, List.of());
        eq(ParityOnchangeCanonical.lastFieldNames, List.of("name"));
        eq(ParityOnchangeCanonical.lastSpec, map("marker", true));
        eq(store.ids("parity.onchange_canonical").size(), 0);

        int canonId = pinned.create("parity.onchange_canonical",
                map("name", "Stored", "note", "Old"));
        ParityOnchangeCanonical.calls = 0;
        Map<String, Object> layerStored = canonicalLayer.onchange(List.of(canonId), map(),
                List.of("name"), Map.of());
        Map<String, Object> layerStoredValue = Json.object(Json.stringify(layerStored.get("value")));
        eq(layerStoredValue.get("computed"), "A:Stored");
        eq(layerStoredValue.get("note"), "canonical:name");
        eq(ParityOnchangeCanonical.calls, 1);
        eq(ParityOnchangeCanonical.lastIds, List.of(canonId));
        eq(ParityOnchangeCanonical.lastFieldNames, List.of("name"));
        eq(pinned.read("parity.onchange_canonical", canonId, "name"), "Stored");
        eq(pinned.read("parity.onchange_canonical", canonId, "note"), "Old");

        ParityOnchangeCanonical.calls = 0;
        Object canonicalLayerRpc = rpc(1, "parity.onchange_canonical", "onchange",
                List.of(List.of(canonId), map("name", "Edited"), List.of("name"),
                        map("marker", 1)), Map.of());
        Map<String, Object> canonicalLayerRpcValue = Json.object(Json.stringify(
                ((Map<String, Object>) canonicalLayerRpc).get("value")));
        eq(canonicalLayerRpcValue.get("note"), "canonical:name");
        eq(canonicalLayerRpcValue.get("computed"), "A:Edited");
        eq(ParityOnchangeCanonical.calls, 1);
        eq(ParityOnchangeCanonical.lastIds, List.of(canonId));
        eq(ParityOnchangeCanonical.lastSpec, map("marker", 1));
        eq(pinned.read("parity.onchange_canonical", canonId, "name"), "Stored");

        long generation = mgr.generation();
        modules.install("model_api_parity_ext");
        Env current = env();
        eq(mgr.generation(), generation + 1);
        eq(current.reg.model("parity.onchange_typed").methodChain("_onchange_b").size(), 2);
        ParityOnchangeTyped.calls = 0;
        ParityOnchangeTypedExt.extCalls = 0;
        Map<String, Object> extended = current.of(ParityOnchangeTyped.class)
                .onchange(map("name", "Layered"), "name");
        Map<String, Object> extendedValue = Json.object(Json.stringify(extended.get("value")));
        eq(extendedValue.get("title"), "A:Layered");
        eq(extendedValue.get("note"), "B:A:Layered:ext");
        eq(ParityOnchangeTypedExt.extCalls, 1);
        eq(ParityOnchangeTyped.calls, 2);
        Map<String, Object> pinnedAgain = pinned.of(ParityOnchangeTyped.class)
                .onchange(map("name", "Layered"), "name");
        eq(Json.object(Json.stringify(pinnedAgain.get("value"))).get("note"), "B:A:Layered");

        ParityOnchangeCanonical.calls = 0;
        ParityOnchangeCanonicalExt.legacyCalls = 0;
        Map<String, Object> mixed = current.of(ParityOnchangeCanonical.class)
                .onchange(List.of(canonId), map("name", "Mixed"), List.of("name"), Map.of());
        Map<String, Object> mixedValue = Json.object(Json.stringify(mixed.get("value")));
        eq(mixedValue.get("note"), "canonical:name:legacy-ext");
        eq(mixedValue.get("computed"), "A:Mixed");
        eq(ParityOnchangeCanonicalExt.legacyCalls, 1);
        eq(ParityOnchangeCanonical.calls, 1);
        eq(ParityOnchangeCanonical.lastIds, List.of());
        eq(ParityOnchangeCanonical.lastFieldNames, List.of("name"));
        ParityOnchangeCanonicalExt.legacyCalls = 0;
        Map<String, Object> pinnedCanonical = pinned.of(ParityOnchangeCanonical.class)
                .onchange(List.of(canonId), map("name", "Pinned"), List.of("name"), Map.of());
        eq(Json.object(Json.stringify(pinnedCanonical.get("value"))).get("note"), "canonical:name");
        eq(ParityOnchangeCanonicalExt.legacyCalls, 0);
        eq(ParityOnchangeCanonical.lastIds, List.of(canonId));

        ParityOnchangeLayer.layerCalls = 0;
        ParityOnchangeLayerExt.canonicalCalls = 0;
        Map<String, Object> layered = current.of(ParityOnchangeLayer.class)
                .onchange(map("name", "Form"), "name");
        Map<String, Object> layeredValue = Json.object(Json.stringify(layered.get("value")));
        eq(layeredValue.get("computed"), "base:Form");
        eq(layeredValue.get("layered"), "layer:name");
        eq(layeredValue.get("layer_ext"), "4:0:name");
        eq(((Map<?, ?>) layered.get("warning")).get("title"), "Layer");
        isTrue(layered.get("domain") instanceof Map<?, ?>, "domain map must be preserved");
        eq(ParityOnchangeLayer.layerCalls, 1);
        eq(ParityOnchangeLayerExt.canonicalCalls, 1);
        ParityOnchangeLayer.layerCalls = 0;
        ParityOnchangeLayerExt.canonicalCalls = 0;
        int layeredId = current.create("parity.onchange_layer", map("name", "Base"));
        Map<String, Object> layeredCanonical = current.of(ParityOnchangeLayer.class)
                .onchange(List.of(layeredId), map("name", "Form2"), List.of("name"), Map.of());
        Map<String, Object> layeredCanonicalValue =
                Json.object(Json.stringify(layeredCanonical.get("value")));
        eq(layeredCanonicalValue.get("computed"), "base:Form2");
        eq(layeredCanonicalValue.get("layered"), "layer:name");
        eq(layeredCanonicalValue.get("layer_ext"), "4:1:name");
        eq(ParityOnchangeLayer.layerCalls, 1);
        eq(ParityOnchangeLayerExt.canonicalCalls, 1);

        AccessControl restrictedAcl = aclDeny(null, "read", Set.of("name", "title", "note"));
        Env restricted = new Env(mgr.current(), store, 2).withAcl(restrictedAcl);
        Map<String, Object> filtered = restricted.of(ParityOnchangeTyped.class)
                .onchange(map("name", "Acl", "secret", "Hidden"), "name");
        Map<String, Object> filteredValue = Json.object(Json.stringify(filtered.get("value")));
        eq(filteredValue.get("title"), "A:Acl");
        eq(filteredValue.get("note"), "B:A:Acl:ext");
        isTrue(!filteredValue.containsKey("secret"), "hidden input value must not be staged");
        isTrue(!filteredValue.containsKey("stamp"), "hidden computed field must be filtered");
        Map<String, Object> canonicalFiltered = restricted.of(ParityOnchangeTyped.class)
                .onchange(List.of(), map("name", "AclCanon", "secret", "Hidden"),
                        List.of("name"), Map.of());
        Map<String, Object> canonicalFilteredValue =
                Json.object(Json.stringify(canonicalFiltered.get("value")));
        eq(canonicalFilteredValue.get("title"), "A:AclCanon");
        eq(canonicalFilteredValue.get("note"), "B:A:AclCanon:ext");
        isTrue(!canonicalFilteredValue.containsKey("secret"),
                "hidden input must not be staged by canonical onchange");
        isTrue(!canonicalFilteredValue.containsKey("stamp"),
                "hidden computed field must be filtered by canonical onchange");
        AccessControl denyCanonicalRead = aclDeny("parity.onchange_canonical", "read", null);
        Env deniedCanonical = new Env(mgr.current(), store, 2).withAcl(denyCanonicalRead);
        Throwable deniedCanonicalReadErr = throwsOf(AccessError.class,
                () -> deniedCanonical.of(ParityOnchangeCanonical.class)
                        .onchange(List.of(), map("name", "X"), List.of("name"), Map.of()));
        isTrue(deniedCanonicalReadErr.getMessage()
                        .contains("not allowed to read parity.onchange_canonical"),
                deniedCanonicalReadErr.getMessage());
        AccessControl denyRead = aclDeny("parity.onchange_typed", "read", null);
        Env denied = new Env(mgr.current(), store, 2).withAcl(denyRead);
        Throwable deniedRead = throwsOf(AccessError.class,
                () -> denied.of(ParityOnchangeTyped.class).onchange(map("name", "X"), "name"));
        isTrue(deniedRead.getMessage().contains("not allowed to read parity.onchange_typed"),
                deniedRead.getMessage());

        int[] automated = {0};
        mgr.current().automationHook = (ctx, trigger, model, ids, fields) -> automated[0]++;
        current.of(ParityOnchangeTyped.class).onchange(map("name", "Auto"), "name");
        eq(automated[0], 0);
        current.write("parity.onchange_typed", List.of(recId), map("note", "Real"));
        eq(automated[0], 1);
        mgr.current().automationHook = null;

        Map<String, Object> core = new jodoo.core.orm.OnchangeService(store, null)
                .evaluate(current, "parity.onchange_typed", map("name", "Core"), "name", Map.of());
        eq(Json.object(Json.stringify(core.get("value"))).get("note"), "B:A:Core:ext");
        Map<String, Object> web = new jodoo.core.web.OnchangeService(mgr, store, null)
                .evaluate(current, "parity.onchange_typed", map("name", "Core"), "name", Map.of());
        eq(Json.stringify(web), Json.stringify(core));
        Map<String, Object> coreCanonical = new jodoo.core.orm.OnchangeService(store, null)
                .evaluate(current, "parity.onchange_canonical", List.of(),
                        map("name", "CoreCanon"), List.of("name"), Map.of());
        Map<String, Object> webCanonical = new jodoo.core.web.OnchangeService(mgr, store, null)
                .evaluate(current, "parity.onchange_canonical", List.of(),
                        map("name", "CoreCanon"), List.of("name"), Map.of());
        eq(Json.stringify(webCanonical), Json.stringify(coreCanonical));
        eq(Json.object(Json.stringify(coreCanonical.get("value"))).get("note"),
                "canonical:name:legacy-ext");

        ParityOnchange.onchangeCalls = 0;
        Map<String, Object> legacy = current.of(ParityOnchange.class)
                .onchange(map("name", "Draft"), "name");
        Map<String, Object> legacyValue = Json.object(Json.stringify(legacy.get("value")));
        eq(legacyValue.get("note"), "onchange:name");
        eq(ParityOnchange.onchangeCalls, 1);
        eq(store.ids("parity.onchange").size(), 0);
    }

    private static List<Integer> seedDomainMatrix(Env env) throws Exception {
        int acme = env.create("parity.partner", map("name", "Acme", "email", "a@x", "code", "A"));
        int acmeTools = env.create("parity.partner", map("name", "ACME Tools", "email", "b@x"));
        int beta = env.create("parity.partner", map("name", "Beta"));
        int red = env.create("parity.tag", map("name", "Red"));
        int blue = env.create("parity.tag", map("name", "Blue"));
        int item1 = env.create("parity.item", map("name", "Alpha", "rank", 1,
                "partner_id", acme, "tag_ids", List.of(red, blue),
                "line_ids", List.of(Command.create(map("name", "Line A")))));
        int item2 = env.create("parity.item", map("name", "alpha two", "rank", 2,
                "partner_id", acmeTools, "tag_ids", List.of(blue),
                "line_ids", List.of(Command.create(map("name", "Line B")))));
        int item3 = env.create("parity.item", map("name", "Gamma", "rank", 3, "secret", "Hidden"));
        int item4 = env.create("parity.item", map("name", "A_B", "rank", 4));
        int item5 = env.create("parity.item", map("name", "A%B", "rank", 5));
        int root = env.create("parity.node", map("name", "Root"));
        int child = env.create("parity.node", map("name", "Child", "parent_id", root));
        int grand = env.create("parity.node", map("name", "Grand", "parent_id", child));
        return List.of(acme, acmeTools, beta, red, blue, item1, item2, item3, item4, item5,
                root, child, grand);
    }

    @Test("Given models with scalar, relational and x2many fields and comodel record rules; when domains using every Odoo 20 operator including =like, not =like, =ilike, not =ilike, =?, any, not any, any!, not any! and access are evaluated on Memory and JDBC stores; then results agree on both stores with null and case-folding semantics, any! bypasses comodel record rules, and invalid operators or operand arity fail explicitly")
    public void qry001DomainOperatorMatrixAgreesOnMemoryAndJdbc() throws Exception {
        modules.install("model_api_parity");
        Env mem = env();
        List<Integer> ids = seedDomainMatrix(mem);
        int acme = ids.get(0), red = ids.get(3), blue = ids.get(4);
        int item1 = ids.get(5), item2 = ids.get(6), item3 = ids.get(7), item4 = ids.get(8), item5 = ids.get(9);
        int root = ids.get(10), child = ids.get(11), grand = ids.get(12);
        List<Integer> allItems = List.of(item1, item2, item3, item4, item5);
        List<Integer> allNodes = List.of(root, child, grand);

        record Case(String label, String model, List<Object> domain, List<Integer> expected) {}
        List<Case> cases = List.of(
                new Case("eq", "parity.item", List.of(leaf("name", "=", "Alpha")), List.of(item1)),
                new Case("ne", "parity.item", List.of(leaf("name", "!=", "Alpha")),
                        List.of(item2, item3, item4, item5)),
                new Case("gt", "parity.item", List.of(leaf("rank", ">", 3)), List.of(item4, item5)),
                new Case("ge", "parity.item", List.of(leaf("rank", ">=", 3)), List.of(item3, item4, item5)),
                new Case("lt", "parity.item", List.of(leaf("rank", "<", 3)), List.of(item1, item2)),
                new Case("le", "parity.item", List.of(leaf("rank", "<=", 3)), List.of(item1, item2, item3)),
                new Case("in", "parity.item", List.of(leaf("rank", "in", List.of(1, 3))), List.of(item1, item3)),
                new Case("not in", "parity.item", List.of(leaf("rank", "not in", List.of(1, 3))),
                        List.of(item2, item4, item5)),
                new Case("like", "parity.item", List.of(leaf("name", "like", "alpha")), List.of(item2)),
                new Case("ilike", "parity.item", List.of(leaf("name", "ilike", "alpha")), List.of(item1, item2)),
                new Case("not like", "parity.item", List.of(leaf("name", "not like", "alpha")),
                        List.of(item1, item3, item4, item5)),
                new Case("not ilike", "parity.item", List.of(leaf("name", "not ilike", "alpha")),
                        List.of(item3, item4, item5)),
                new Case("like wildcard", "parity.item", List.of(leaf("name", "like", "A_B")),
                        List.of(item4, item5)),
                new Case("=like exact", "parity.item", List.of(leaf("name", "=like", "Alpha")), List.of(item1)),
                new Case("=like pattern", "parity.item", List.of(leaf("name", "=like", "A%")),
                        List.of(item1, item4, item5)),
                new Case("not =like", "parity.item", List.of(leaf("name", "not =like", "A%")),
                        List.of(item2, item3)),
                new Case("=ilike exact", "parity.item", List.of(leaf("name", "=ilike", "alpha")), List.of(item1)),
                new Case("=ilike pattern", "parity.item", List.of(leaf("name", "=ilike", "a%")),
                        List.of(item1, item2, item4, item5)),
                new Case("not =ilike", "parity.item", List.of(leaf("name", "not =ilike", "a%")), List.of(item3)),
                new Case("null eq", "parity.item", List.of(leaf("secret", "=", null)),
                        List.of(item1, item2, item4, item5)),
                new Case("null ne", "parity.item", List.of(leaf("secret", "!=", null)), List.of(item3)),
                new Case("null like", "parity.item", List.of(leaf("secret", "like", "Hid")), List.of(item3)),
                new Case("null not like", "parity.item", List.of(leaf("secret", "not like", "Hid")),
                        List.of(item1, item2, item4, item5)),
                new Case("null =like", "parity.item", List.of(leaf("secret", "=like", "Hidden")), List.of(item3)),
                new Case("null not =like", "parity.item", List.of(leaf("secret", "not =like", "Hidden")),
                        List.of(item1, item2, item4, item5)),
                new Case("null =like any", "parity.item", List.of(leaf("secret", "=like", "%")), List.of(item3)),
                new Case("? false", "parity.item", List.of(leaf("name", "=?", false)), allItems),
                new Case("? null", "parity.item", List.of(leaf("name", "=?", null)), allItems),
                new Case("? value", "parity.item", List.of(leaf("name", "=?", "Gamma")), List.of(item3)),
                new Case("? number", "parity.item", List.of(leaf("rank", "=?", 2)), List.of(item2)),
                new Case("? true", "parity.item", List.of(leaf("name", "=?", true)), List.of()),
                new Case("m2o eq", "parity.item", List.of(leaf("partner_id", "=", acme)), List.of(item1)),
                new Case("m2o ne", "parity.item", List.of(leaf("partner_id", "!=", acme)),
                        List.of(item2, item3, item4, item5)),
                new Case("any m2m", "parity.item",
                        List.of(leaf("tag_ids", "any", List.of(leaf("name", "=", "Red")))), List.of(item1)),
                new Case("not any m2m", "parity.item",
                        List.of(leaf("tag_ids", "not any", List.of(leaf("name", "=", "Red")))),
                        List.of(item2, item3, item4, item5)),
                new Case("any o2m", "parity.item",
                        List.of(leaf("line_ids", "any", List.of(leaf("name", "ilike", "line b")))),
                        List.of(item2)),
                new Case("not any o2m", "parity.item",
                        List.of(leaf("line_ids", "not any", List.of(leaf("name", "ilike", "line b")))),
                        List.of(item1, item3, item4, item5)),
                new Case("any m2o", "parity.item",
                        List.of(leaf("partner_id", "any", List.of(leaf("name", "=like", "Acme")))),
                        List.of(item1)),
                new Case("not any m2o", "parity.item",
                        List.of(leaf("partner_id", "not any", List.of(leaf("name", "=like", "Acme")))),
                        List.of(item2, item3, item4, item5)),
                new Case("nested any", "parity.item",
                        List.of(leaf("line_ids", "any",
                                List.of(leaf("item_id", "any", List.of(leaf("name", "=like", "Alpha")))))),
                        List.of(item1)),
                new Case("dotted any", "parity.item",
                        List.of(leaf("line_ids.item_id", "any", List.of(leaf("name", "=like", "Alpha")))),
                        List.of(item1)),
                new Case("child_of", "parity.node", List.of(leaf("parent_id", "child_of", root)), allNodes),
                new Case("parent_of", "parity.node", List.of(leaf("parent_id", "parent_of", grand)), allNodes),
                new Case("parent_of mid", "parity.node", List.of(leaf("parent_id", "parent_of", child)),
                        List.of(root, child)),
                new Case("access m2o", "parity.item", List.of(leaf("partner_id", "access", "read")),
                        List.of(item1, item2)),
                new Case("access id", "parity.item", List.of(leaf("id", "access", "read")), allItems));

        List<Object> memoryOut = new ArrayList<>();
        for (Case c : cases) {
            eq("memory " + c.label(), c.expected(), mem.search(c.model(), c.domain()));
            eq("memory count " + c.label(), c.expected().size(),
                    mem.searchCount(c.model(), Query.of().domain(c.domain())));
            memoryOut.add(mem.search(c.model(), c.domain()));
            memoryOut.add(mem.searchCount(c.model(), Query.of().domain(c.domain())));
        }
        List<Object> jdbcOut = new ArrayList<>();
        withJdbc("parity-qry001", jdbc -> {
            List<Integer> jdbcIds = seedDomainMatrix(jdbc);
            eq("deterministic seeded ids", jdbcIds, ids);
            for (Case c : cases) {
                eq("jdbc " + c.label(), c.expected(), jdbc.search(c.model(), c.domain()));
                jdbcOut.add(jdbc.search(c.model(), c.domain()));
                jdbcOut.add(jdbc.searchCount(c.model(), Query.of().domain(c.domain())));
            }
        });
        eq("memory and jdbc agree on every operator", jdbcOut, memoryOut);

        AccessControl rules = new AccessControl() {
            @Override public void checkModel(Env e, String model, String mode) {
                if (("parity.partner".equals(model) || "parity.item".equals(model))
                        && "write".equals(mode))
                    throw new AccessError(model, mode, e.uid, List.of());
            }
            @Override public void checkFields(Env e, String model, Collection<String> fields,
                                              String mode) { }
            @Override public Set<String> visibleFields(Env e, String model) {
                return e.reg.model(model).fields.keySet();
            }
            @Override public void checkRecords(Env e, String model, Collection<Integer> recIds,
                                               String mode) {
                List<Object> rule = ruleDomain(e, model, mode);
                if (rule.isEmpty()) return;
                Env internal = new Env(e.reg, e.store);
                for (int rid : recIds)
                    if (!Domain.match(internal, model, rid, rule))
                        throw new AccessError(model, mode, e.uid, List.of());
            }
            @Override public void checkCreate(Env e, String model, int newId) { }
            @Override public List<Object> ruleDomain(Env e, String model, String mode) {
                if ("parity.tag".equals(model)) return List.of(leaf("name", "=", "Red"));
                if ("parity.partner".equals(model)) return List.of(leaf("name", "=", "Acme"));
                return List.of();
            }
        };
        Env user = new Env(mgr.current(), store, 2).withAcl(rules);
        List<Object> anyBlue = List.of(leaf("tag_ids", "any", List.of(leaf("name", "=", "Blue"))));
        List<Object> anyBlueBang = List.of(leaf("tag_ids", "any!", List.of(leaf("name", "=", "Blue"))));
        List<Object> notAnyBlue = List.of(leaf("tag_ids", "not any", List.of(leaf("name", "=", "Blue"))));
        List<Object> notAnyBlueBang = List.of(leaf("tag_ids", "not any!", List.of(leaf("name", "=", "Blue"))));
        eq("comodel rule filters any", user.search("parity.item", anyBlue), List.of());
        eq("any! bypasses comodel rule", user.search("parity.item", anyBlueBang), List.of(item1, item2));
        eq("comodel rule filters not any", user.search("parity.item", notAnyBlue), allItems);
        eq("not any! bypasses comodel rule", user.search("parity.item", notAnyBlueBang),
                List.of(item3, item4, item5));
        eq("comodel rule filters count", user.searchCount("parity.item", Query.of().domain(anyBlue)), 0);
        eq("any! bypasses comodel rule in count",
                user.searchCount("parity.item", Query.of().domain(anyBlueBang)), 2);
        eq("access many2one read with record rule",
                user.search("parity.item", List.of(leaf("partner_id", "access", "read"))), List.of(item1));
        eq("access many2one write denied",
                user.search("parity.item", List.of(leaf("partner_id", "access", "write"))), List.of());
        eq("access id read", user.search("parity.item", List.of(leaf("id", "access", "read"))), allItems);
        eq("access id create", user.search("parity.item", List.of(leaf("id", "access", "create"))), allItems);
        eq("access id unlink", user.search("parity.item", List.of(leaf("id", "access", "unlink"))), allItems);
        eq("access id write denied",
                user.search("parity.item", List.of(leaf("id", "access", "write"))), List.of());

        List<List<Object>> badDomains = List.of(
                List.of(leaf("name", "startswith", "A")),
                List.of(leaf("name", "=")),
                List.of(leaf("name", "=", "A", "extra")),
                List.of(leaf("name", "any", List.of(leaf("name", "=", "A")))),
                List.of(leaf("tag_ids", "any", "not-a-domain")),
                List.of(leaf("tag_ids", "any", List.of(leaf("name", "bogus", "x")))),
                List.of(leaf("partner_id", "access", "sudo")),
                List.of(leaf("name", "access", "read")),
                List.of(leaf("partner_id.name", "access", "read")),
                List.of(leaf("id", "any", List.of(leaf("id", "=", 1)))));
        for (List<Object> bad : badDomains) {
            throwsOf(IllegalArgumentException.class, () -> mem.search("parity.item", bad));
        }
    }

    private static List<Integer> seedQry003(Env env) throws Exception {
        int acme = env.create("parity.partner", map("name", "Acme", "email", "a@x", "code", "A"));
        int beta = env.create("parity.partner", map("name", "Beta", "email", "b@x", "code", "B"));
        int item1 = env.create("parity.item", map("name", "I1", "partner_id", acme,
                "line_ids", List.of(Command.create(map("name", "Line A")))));
        int lead = env.create("parity.lead", map("partner_id", acme, "title", "L1"));
        int prevA = 0, prevB = 0, a4 = 0, b4 = 0;
        for (int depth = 0; depth < 5; depth++) {
            prevA = env.create("parity.node", prevA == 0
                    ? map("name", "A" + depth)
                    : map("name", "A" + depth, "parent_id", prevA));
            prevB = env.create("parity.node", prevB == 0
                    ? map("name", "B" + depth)
                    : map("name", "B" + depth, "parent_id", prevB));
        }
        a4 = prevA;
        b4 = prevB;
        int holder1 = env.create("x.qry_holder", map("name", "H1", "node_id", a4, "partner_id", acme));
        int holder2 = env.create("x.qry_holder", map("name", "H2", "node_id", b4, "partner_id", beta));
        return List.of(acme, beta, item1, lead, a4, b4, holder1, holder2);
    }

    @Test("Given models with stored many2one chains, related fields, proxy fields, one2many relations and self-referential hierarchies; when domains and orders traverse metadata-valid dotted relation paths beyond three hops and nested any domains at arbitrary depth; then metadata-valid paths evaluate identically on Memory and JDBC stores with depth-bounded explicit failures for invalid segments, cycles and excessive depth, while domains valid within the former three-hop limit keep their behavior")
    public void qry003ArbitraryDottedPathsAndNestedDomainsAgree() throws Exception {
        modules.install("model_api_parity");
        mgr.addModel("x.qry_holder", List.of(
                FieldDef.of("name", FieldType.CHAR).required(true).build(),
                FieldDef.of("node_id", FieldType.MANY2ONE).comodel("parity.node").build(),
                FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("parity.partner").build(),
                FieldDef.of("owner_id", FieldType.MANY2ONE).comodel("parity.partner")
                        .related("partner_id").store(false).build()));
        Env mem = env();
        List<Integer> ids = seedQry003(mem);
        int acme = ids.get(0), item1 = ids.get(2), lead = ids.get(3);
        int a4 = ids.get(4), b4 = ids.get(5), holder1 = ids.get(6);

        final String deepFour = "parent_id.parent_id.parent_id.parent_id";
        final String deepFive = "node_id.parent_id.parent_id.parent_id.parent_id";
        record Case(String label, String model, List<Object> domain, List<Integer> expected) {}
        List<Case> cases = List.of(
                new Case("legacy two-hop", "parity.item",
                        List.of(leaf("partner_id.name", "=", "Acme")), List.of(item1)),
                new Case("four-hop hierarchy", "parity.node",
                        List.of(leaf(deepFour + ".name", "=", "A0")), List.of(a4)),
                new Case("five-hop from holder", "x.qry_holder",
                        List.of(leaf(deepFive + ".name", "=", "A0")), List.of(holder1)),
                new Case("four-hop any", "parity.node",
                        List.of(leaf(deepFour, "any", List.of(leaf("name", "=", "B0")))), List.of(b4)),
                new Case("five-hop any", "x.qry_holder",
                        List.of(leaf(deepFive, "any", List.of(leaf("name", "=", "A0")))),
                        List.of(holder1)),
                new Case("proxy relation path", "parity.lead",
                        List.of(leaf("item_ids.name", "=", "I1")), List.of(lead)),
                new Case("proxy leaf", "parity.lead", List.of(leaf("name", "=", "Acme")), List.of(lead)),
                new Case("stored related leaf", "parity.item",
                        List.of(leaf("partner_email", "=", "a@x")), List.of(item1)),
                new Case("non-stored related leaf", "parity.item",
                        List.of(leaf("partner_name", "=", "Acme")), List.of(item1)),
                new Case("related hop traversal", "x.qry_holder",
                        List.of(leaf("owner_id.name", "=", "Acme")), List.of(holder1)),
                new Case("id leaf", "parity.item", List.of(leaf("partner_id.id", "=", acme)),
                        List.of(item1)),
                new Case("nested any dotted leaf", "parity.item",
                        List.of(leaf("line_ids", "any",
                                List.of(leaf("item_id.partner_id.name", "=", "Acme")))),
                        List.of(item1)));

        List<Object> memoryOut = new ArrayList<>();
        for (Case c : cases) {
            eq("memory " + c.label(), c.expected(), mem.search(c.model(), c.domain()));
            eq("memory count " + c.label(), c.expected().size(),
                    mem.searchCount(c.model(), Query.of().domain(c.domain())));
            memoryOut.add(mem.search(c.model(), c.domain()));
            memoryOut.add(mem.searchCount(c.model(), Query.of().domain(c.domain())));
        }
        List<Query> orderQueries = List.of(
                Query.of().domain(List.of(leaf(deepFour + ".name", "in", List.of("A0", "B0"))))
                        .order(deepFour + ".name asc"),
                Query.of().domain(List.of(leaf(deepFour + ".name", "in", List.of("A0", "B0"))))
                        .order(deepFour + ".name desc"),
                Query.of().order(deepFour + ".name asc"));
        List<Object> memoryOrders = new ArrayList<>();
        for (Query q : orderQueries) memoryOrders.add(mem.search("parity.node", q));
        eq("deep order asc", mem.search("parity.node", orderQueries.get(0)), List.of(a4, b4));
        eq("deep order desc", mem.search("parity.node", orderQueries.get(1)), List.of(b4, a4));

        List<Object> jdbcOut = new ArrayList<>();
        List<Object> jdbcOrders = new ArrayList<>();
        withJdbc("parity-qry003", jdbc -> {
            List<Integer> jdbcIds = seedQry003(jdbc);
            eq("deterministic seeded ids", jdbcIds, ids);
            for (Case c : cases) {
                eq("jdbc " + c.label(), c.expected(), jdbc.search(c.model(), c.domain()));
                jdbcOut.add(jdbc.search(c.model(), c.domain()));
                jdbcOut.add(jdbc.searchCount(c.model(), Query.of().domain(c.domain())));
            }
            for (Query q : orderQueries) jdbcOrders.add(jdbc.search("parity.node", q));
        });
        eq("memory and jdbc agree on every dotted path", jdbcOut, memoryOut);
        eq("memory and jdbc agree on deep dotted ordering", jdbcOrders, memoryOrders);

        String sqlUrl = FakeJdbc.url("parity-qry003-sql");
        FakeJdbc.Database db = FakeJdbc.db(sqlUrl);
        try (ConnectionPool pool = new ConnectionPool(sqlUrl, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            List<Integer> jdbcIds = seedQry003(jdbc);
            db.calls().clear();
            eq("four-hop domain result", List.of(jdbcIds.get(4)), jdbc.search("parity.node",
                    List.of(leaf(deepFour + ".name", "=", "A0"))));
            List<FakeJdbc.SqlCall> domainCalls = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT id FROM jodoo_record WHERE model=?"))
                    .toList();
            eq("one candidate query for the four-hop domain", 1, domainCalls.size());
            isTrue("four-hop domain pushes nested EXISTS down to r4",
                    domainCalls.get(0).sql().contains("jodoo_record r4")
                            && domainCalls.get(0).params().contains("parity.node"));
            db.calls().clear();
            eq("deep dotted order result", List.of(jdbcIds.get(5), jdbcIds.get(4)),
                    jdbc.search("parity.node", orderQueries.get(1)));
            List<FakeJdbc.SqlCall> orderCalls = db.calls().stream()
                    .filter(c -> c.sql().startsWith("SELECT id FROM jodoo_record WHERE model=?"))
                    .toList();
            eq("one candidate query for the four-hop order", 1, orderCalls.size());
            isTrue("four-hop order pushes correlated scalar subquery down to r4",
                    orderCalls.get(0).sql().contains(
                            "FROM jodoo_record r1, jodoo_record r2, jodoo_record r3, jodoo_record r4"));
        }

        record Bad(String model, List<Object> domain, String messagePart) {}
        List<Bad> bads = List.of(
                new Bad("parity.item", List.of(leaf("ghost.name", "=", "x")), "unknown field"),
                new Bad("parity.item", List.of(leaf("partner_id.ghost.name", "=", "x")), "unknown field"),
                new Bad("parity.item", List.of(leaf("partner_id.name.value", "=", "x")), "not relational"),
                new Bad("parity.item", List.of(leaf("partner_id.ghost", "=", "x")), "unknown field"),
                new Bad("parity.item", List.of(leaf("partner_id.", "=", "x")), "invalid dotted path"),
                new Bad("parity.item", List.of(leaf(".name", "=", "x")), "invalid dotted path"),
                new Bad("parity.node", List.of(leaf("parent_id.".repeat(17) + "name", "=", "A0")),
                        "exceeds"),
                new Bad("parity.node", List.of(leaf("parent_id.".repeat(17) + "parent_id", "any",
                        List.of(leaf("name", "=", "A0")))), "exceeds"),
                new Bad("parity.item", List.of(leaf("name", "any", List.of(leaf("name", "=", "x")))),
                        "relational field path"));
        for (Bad bad : bads) {
            Throwable error = throwsOf(IllegalArgumentException.class,
                    () -> mem.search(bad.model(), bad.domain()));
            isTrue(String.valueOf(error.getMessage()).contains(bad.messagePart()),
                    "error mentions " + bad.messagePart() + " for " + bad.domain().get(0)
                            + ": " + error.getMessage());
            throwsOf(IllegalArgumentException.class,
                    () -> mem.searchCount(bad.model(), Query.of().domain(bad.domain())));
        }
        withJdbc("parity-qry003-bad", jdbc -> {
            for (Bad bad : bads)
                throwsOf(IllegalArgumentException.class,
                        () -> jdbc.search(bad.model(), bad.domain()));
        });

        List<Object> nested = List.of(leaf("name", "=", "A0"));
        for (int i = 0; i < 130; i++) nested = List.of(leaf("parent_id", "any", nested));
        List<Object> tooDeep = nested;
        Throwable nesting = throwsOf(IllegalArgumentException.class,
                () -> mem.search("parity.node", tooDeep));
        isTrue(nesting.getMessage().contains("domain nesting too deep"), nesting.getMessage());

        Throwable cyclic = throwsOf(RuntimeException.class, () -> new RegistryManager(
                ModelClassCompiler.compile("model_api_check", List.of(CyclicRelatedModel.class))));
        isTrue(String.valueOf(cyclic.getMessage()).toLowerCase().contains("cyclic"),
                cyclic.getMessage());
    }

    private static List<Integer> seedQry002(Env env) throws Exception {
        env.create("res.lang", map("name", "English (US)", "code", "en_US",
                "url_code", "en_US", "week_start", "7"));
        env.create("res.lang", map("name", "French (FR)", "code", "fr_FR",
                "url_code", "fr_FR", "week_start", "1"));
        List<Integer> ids = new ArrayList<>();
        ids.add(env.create("parity.calc", map("name", "A", "amount", 10,
                "date_value", "2023-12-31", "datetime_value", "2023-12-31T23:30:00Z")));
        ids.add(env.create("parity.calc", map("name", "B", "amount", 20,
                "date_value", "2024-01-01", "datetime_value", "2024-01-01T00:30:00Z")));
        ids.add(env.create("parity.calc", map("name", "C", "amount", 30,
                "date_value", "2024-01-15", "datetime_value", "2024-02-29T12:34:56Z")));
        ids.add(env.create("parity.calc", map("name", "D", "amount", 40,
                "date_value", "2024-02-29", "datetime_value", "2024-03-01T00:10:00Z")));
        ids.add(env.create("parity.calc", map("name", "E", "amount", 50,
                "date_value", "2024-03-01", "datetime_value", "2024-03-31T23:59:59Z")));
        ids.add(env.create("parity.calc", map("name", "F", "amount", 60,
                "date_value", "2024-04-01", "datetime_value", "2024-12-31T23:30:00Z")));
        ids.add(env.create("parity.calc", map("name", "G", "amount", 70,
                "date_value", null, "datetime_value", null)));
        ids.add(env.create("parity.calc", map("name", "H", "amount", 80,
                "date_value", "2025-01-01", "datetime_value", "2025-01-01T00:30:00Z")));
        return ids;
    }

    private static Map<String, Object> groupRow(List<Map<String, Object>> rows,
                                                String key, Object value) {
        for (Map<String, Object> row : rows)
            if (java.util.Objects.equals(row.get(key), value)) return row;
        throw new AssertionError("missing read_group row " + key + "=" + value + " in " + rows);
    }

    @SuppressWarnings("unchecked")
    private static void assertGroupDomainsReplay(Env env, String model,
                                                 List<Map<String, Object>> rows) {
        for (Map<String, Object> row : rows)
            eq("group __domain replays count for " + row, ((Number) row.get("__count")).intValue(),
                    env.searchCount(model, Query.of().domain((List<Object>) row.get("__domain"))));
    }

    @Test("Given models with date and datetime fields, language week_start records and records on month, quarter, year and timezone edges; when read_group and property domains use day, week, month, quarter and year granularities, date number properties, __range bounds and context tz and lang; then group labels, ranges, domains, counts and aggregates are deterministic, identical on Memory and JDBC stores, honor valid IANA timezones and language week_start with UTC fallback for invalid tz, and invalid granularities or fields fail explicitly")
    public void qry002ReadGroupGranularityRangesAndTimezonesAgree() throws Exception {
        modules.install("model_api_parity");
        Env base = env();
        List<Integer> ids = seedQry002(base);
        List<Integer> calcIds = ids;
        Map<String, Object> fr = map("lang", "fr_FR");
        Map<String, Object> en = map("lang", "en_US");
        Map<String, Object> brussels = map("lang", "fr_FR", "tz", "Europe/Brussels");
        Map<String, Object> utc = map("lang", "fr_FR", "tz", "UTC");
        Map<String, Object> invalidTz = map("lang", "fr_FR", "tz", "Mars/Olympus");
        Map<String, Object> brusselsDate = map("lang", "fr_FR", "tz", "Europe/Brussels");

        record GroupCase(String label, Map<String, Object> ctx, List<String> groupBy,
                         List<String> aggregates, String order) {}
        List<GroupCase> cases = List.of(
                new GroupCase("date day", fr, List.of("date_value:day"), List.of("amount:sum"), null),
                new GroupCase("date month", fr, List.of("date_value:month"), List.of("amount:sum"), null),
                new GroupCase("date quarter", fr, List.of("date_value:quarter"), List.of("amount:sum"), null),
                new GroupCase("date year", fr, List.of("date_value:year"), List.of("amount:sum"), null),
                new GroupCase("date week en_US", en, List.of("date_value:week"),
                        List.of("amount:sum"), null),
                new GroupCase("date week fr_FR", fr, List.of("date_value:week"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime day Brussels", brussels, List.of("datetime_value:day"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime day UTC", utc, List.of("datetime_value:day"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime day invalid tz", invalidTz, List.of("datetime_value:day"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime month Brussels", brussels, List.of("datetime_value:month"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime hour Brussels", brussels,
                        List.of("datetime_value.hour_number"), List.of("amount:sum"), null),
                new GroupCase("datetime minute Brussels", brussels,
                        List.of("datetime_value.minute_number"), List.of("amount:sum"), null),
                new GroupCase("datetime second Brussels", brussels,
                        List.of("datetime_value.second_number"), List.of("amount:sum"), null),
                new GroupCase("date month_number", fr, List.of("date_value.month_number"),
                        List.of("amount:sum"), null),
                new GroupCase("date colon month_number", fr, List.of("date_value:month_number"),
                        List.of("amount:sum"), null),
                new GroupCase("date year_number", fr, List.of("date_value.year_number"),
                        List.of("amount:sum"), null),
                new GroupCase("date quarter_number", fr, List.of("date_value.quarter_number"),
                        List.of("amount:sum"), null),
                new GroupCase("date iso_week_number", fr, List.of("date_value.iso_week_number"),
                        List.of("amount:sum"), null),
                new GroupCase("date day_of_week", fr, List.of("date_value.day_of_week"),
                        List.of("amount:sum"), null),
                new GroupCase("date day_of_month", fr, List.of("date_value.day_of_month"),
                        List.of("amount:sum"), null),
                new GroupCase("date day_of_year", fr, List.of("date_value.day_of_year"),
                        List.of("amount:sum"), null),
                new GroupCase("datetime month_number Brussels", brussels,
                        List.of("datetime_value.month_number"), List.of("amount:sum"), null),
                new GroupCase("date month ordered", fr, List.of("date_value:month"),
                        List.of("amount:sum"), "date_value:month asc"),
                new GroupCase("datetime week Brussels", brussels, List.of("datetime_value:week"),
                        List.of("amount:sum"), null),
                new GroupCase("date day Brussels", brusselsDate, List.of("date_value:day"),
                        List.of("amount:sum"), null));

        List<Object> memOut = new ArrayList<>();
        for (GroupCase c : cases) {
            Env e = base.withContext(c.ctx());
            Query q = c.order() == null ? Query.of() : Query.of().order(c.order());
            List<Map<String, Object>> rows = e.readGroup("parity.calc", q, c.groupBy(), c.aggregates());
            assertGroupDomainsReplay(e, "parity.calc", rows);
            memOut.add(rows);
        }
        List<Object> memSearches = new ArrayList<>();
        memSearches.add(base.withContext(fr).search("parity.calc",
                List.of(leaf("date_value.month_number", "=", 1))));
        memSearches.add(base.withContext(brussels).search("parity.calc",
                List.of(leaf("datetime_value.hour_number", "=", 13))));
        memSearches.add(base.withContext(fr).search("parity.calc",
                List.of(leaf("date_value.day_of_week", "=", 7))));

        List<Object> jdbcOut = new ArrayList<>();
        List<Object> jdbcSearches = new ArrayList<>();
        withJdbc("parity-qry002", jdbc -> {
            eq("deterministic seeded ids", seedQry002(jdbc), ids);
            for (GroupCase c : cases) {
                Env e = jdbc.withContext(c.ctx());
                Query q = c.order() == null ? Query.of() : Query.of().order(c.order());
                List<Map<String, Object>> rows = e.readGroup("parity.calc", q,
                        c.groupBy(), c.aggregates());
                assertGroupDomainsReplay(e, "parity.calc", rows);
                jdbcOut.add(rows);
            }
            jdbcSearches.add(jdbc.withContext(fr).search("parity.calc",
                    List.of(leaf("date_value.month_number", "=", 1))));
            jdbcSearches.add(jdbc.withContext(brussels).search("parity.calc",
                    List.of(leaf("datetime_value.hour_number", "=", 13))));
            jdbcSearches.add(jdbc.withContext(fr).search("parity.calc",
                    List.of(leaf("date_value.day_of_week", "=", 7))));
        });
        eq("memory and jdbc agree on every read_group case", jdbcOut, memOut);
        eq("memory and jdbc agree on date property domains", jdbcSearches, memSearches);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) memOut.get(0);
        Map<String, Object> day = groupRow(rows, "date_value:day", "2024-01-01");
        eq(day.get("__count"), 1);
        numEq(day.get("amount:sum"), 20.0);
        eq(day.get("__range"), List.of("2024-01-01", "2024-01-02"));
        Map<String, Object> nullDay = groupRow(rows, "date_value:day", null);
        eq(nullDay.get("__count"), 1);
        eq(nullDay.get("amount:sum"), 70.0);
        isNull(nullDay.get("__range"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> months = (List<Map<String, Object>>) memOut.get(1);
        Map<String, Object> jan = groupRow(months, "date_value:month", "2024-01");
        eq(jan.get("__count"), 2);
        numEq(jan.get("amount:sum"), 50.0);
        eq(jan.get("__range"), List.of("2024-01-01", "2024-02-01"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> quarters = (List<Map<String, Object>>) memOut.get(2);
        Map<String, Object> q1 = groupRow(quarters, "date_value:quarter", "2024 Q1");
        eq(q1.get("__count"), 4);
        numEq(q1.get("amount:sum"), 140.0);
        eq(q1.get("__range"), List.of("2024-01-01", "2024-04-01"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> years = (List<Map<String, Object>>) memOut.get(3);
        Map<String, Object> y2024 = groupRow(years, "date_value:year", "2024");
        eq(y2024.get("__count"), 5);
        numEq(y2024.get("amount:sum"), 200.0);
        eq(y2024.get("__range"), List.of("2024-01-01", "2025-01-01"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> weekEn = (List<Map<String, Object>>) memOut.get(4);
        Map<String, Object> weekEnRow = groupRow(weekEn, "date_value:week", "2023-12-31");
        eq(weekEnRow.get("__count"), 2);
        numEq(weekEnRow.get("amount:sum"), 30.0);
        eq(weekEnRow.get("__range"), List.of("2023-12-31", "2024-01-07"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> weekFr = (List<Map<String, Object>>) memOut.get(5);
        Map<String, Object> weekFrRow = groupRow(weekFr, "date_value:week", "2024-01-01");
        eq(weekFrRow.get("__count"), 1);
        numEq(weekFrRow.get("amount:sum"), 20.0);
        eq(weekFrRow.get("__range"), List.of("2024-01-01", "2024-01-08"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dtDay = (List<Map<String, Object>>) memOut.get(6);
        Map<String, Object> dtDayRow = groupRow(dtDay, "datetime_value:day", "2024-01-01");
        eq(dtDayRow.get("__count"), 2);
        numEq(dtDayRow.get("amount:sum"), 30.0);
        eq(dtDayRow.get("__range"),
                List.of("2023-12-31T23:00:00Z", "2024-01-01T23:00:00Z"));
        eq("invalid tz falls back to UTC", memOut.get(8), memOut.get(7));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dtUtc = (List<Map<String, Object>>) memOut.get(7);
        Map<String, Object> utcRow = groupRow(dtUtc, "datetime_value:day", "2023-12-31");
        eq(utcRow.get("__count"), 1);
        eq(utcRow.get("__range"),
                List.of("2023-12-31T00:00:00Z", "2024-01-01T00:00:00Z"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dtMonth = (List<Map<String, Object>>) memOut.get(9);
        Map<String, Object> dtJan = groupRow(dtMonth, "datetime_value:month", "2024-01");
        eq(dtJan.get("__count"), 2);
        numEq(dtJan.get("amount:sum"), 30.0);
        Map<String, Object> dt2025 = groupRow(dtMonth, "datetime_value:month", "2025-01");
        eq(dt2025.get("__count"), 2);
        numEq(dt2025.get("amount:sum"), 140.0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> hours = (List<Map<String, Object>>) memOut.get(10);
        Map<String, Object> hour13 = groupRow(hours, "datetime_value.hour_number", 13);
        eq(hour13.get("__count"), 1);
        numEq(hour13.get("amount:sum"), 30.0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> minutes = (List<Map<String, Object>>) memOut.get(11);
        eq(groupRow(minutes, "datetime_value.minute_number", 34).get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> seconds = (List<Map<String, Object>>) memOut.get(12);
        eq(groupRow(seconds, "datetime_value.second_number", 56).get("__count"), 1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> monthNumbers = (List<Map<String, Object>>) memOut.get(13);
        Map<String, Object> month1 = groupRow(monthNumbers, "date_value.month_number", 1);
        eq(month1.get("__count"), 3);
        numEq(month1.get("amount:sum"), 130.0);
        eq(groupRow(monthNumbers, "date_value.month_number", 12).get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> colonMonths = (List<Map<String, Object>>) memOut.get(14);
        Map<String, Object> colonMonth1 = groupRow(colonMonths, "date_value:month_number", 1);
        eq(colonMonth1.get("__count"), 3);
        numEq(colonMonth1.get("amount:sum"), 130.0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> yearNumbers = (List<Map<String, Object>>) memOut.get(15);
        eq(groupRow(yearNumbers, "date_value.year_number", 2024).get("__count"), 5);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> quarterNumbers = (List<Map<String, Object>>) memOut.get(16);
        eq(groupRow(quarterNumbers, "date_value.quarter_number", 1).get("__count"), 5);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> isoWeeks = (List<Map<String, Object>>) memOut.get(17);
        eq(groupRow(isoWeeks, "date_value.iso_week_number", 3).get("__count"), 1);
        eq(groupRow(isoWeeks, "date_value.iso_week_number", 52).get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dow = (List<Map<String, Object>>) memOut.get(18);
        eq(groupRow(dow, "date_value.day_of_week", 7).get("__count"), 1);
        eq(groupRow(dow, "date_value.day_of_week", 1).get("__count"), 3);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dom = (List<Map<String, Object>>) memOut.get(19);
        eq(groupRow(dom, "date_value.day_of_month", 29).get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> doy = (List<Map<String, Object>>) memOut.get(20);
        eq(groupRow(doy, "date_value.day_of_year", 60).get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dtMonthNumbers = (List<Map<String, Object>>) memOut.get(21);
        Map<String, Object> dtMonth1 = groupRow(dtMonthNumbers, "datetime_value.month_number", 1);
        eq(dtMonth1.get("__count"), 4);
        numEq(dtMonth1.get("amount:sum"), 170.0);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ordered = (List<Map<String, Object>>) memOut.get(22);
        List<Object> labels = new ArrayList<>();
        for (Map<String, Object> row : ordered) labels.add(row.get("date_value:month"));
        eq(labels, Arrays.asList("2023-12", "2024-01", "2024-02", "2024-03", "2024-04",
                "2025-01", null));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dtWeek = (List<Map<String, Object>>) memOut.get(23);
        Map<String, Object> dtWeekRow = groupRow(dtWeek, "datetime_value:week", "2024-01-01");
        eq(dtWeekRow.get("__count"), 2);
        eq(dtWeekRow.get("__range"),
                List.of("2023-12-31T23:00:00Z", "2024-01-07T23:00:00Z"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> dateDayBrussels = (List<Map<String, Object>>) memOut.get(24);
        eq("date grouping ignores timezone", dateDayBrussels,
                (List<Map<String, Object>>) memOut.get(0));

        eq(memSearches.get(0), List.of(calcIds.get(1), calcIds.get(2), calcIds.get(7)));
        eq(memSearches.get(1), List.of(calcIds.get(2)));
        eq(memSearches.get(2), List.of(calcIds.get(0)));

        List<List<String>> badGroups = List.of(
                List.of("date_value:decade"),
                List.of("name:month"),
                List.of("missing:month"),
                List.of("date_value.hour_number"),
                List.of("date_value.bogus"),
                List.of("date_value:"),
                List.of(":month"),
                List.of("ghost"));
        for (List<String> bad : badGroups)
            throwsOf(IllegalArgumentException.class,
                    () -> base.readGroup("parity.calc", Query.of(), bad, List.of()));
        throwsOf(IllegalArgumentException.class, () -> base.readGroup("parity.calc", Query.of(),
                List.of("date_value:month"), List.of("amount:median")));
        throwsOf(IllegalArgumentException.class, () -> base.search("parity.calc",
                List.of(leaf("date_value.hour_number", "=", 1))));
        withJdbc("parity-qry002-bad", jdbc -> {
            for (List<String> bad : badGroups)
                throwsOf(IllegalArgumentException.class,
                        () -> jdbc.readGroup("parity.calc", Query.of(), bad, List.of()));
            throwsOf(IllegalArgumentException.class, () -> jdbc.search("parity.calc",
                    List.of(leaf("date_value.hour_number", "=", 1))));
        });
    }

    @Test("Given models with date and datetime records and a model overriding the formatted read group CRUD layers; when formatted_read_group and formatted_read_grouping_sets run through the typed facade, the CRUD override chain and RPC dispatch; then date and datetime granularity labels are formatted while __range, __domain, __count and aggregates match read_group on Memory and JDBC, grouping sets return one result per set, and malformed declarations or inputs fail explicitly")
    public void qry004FormattedReadGroupAndGroupingSetsAgree() throws Exception {
        modules.install("model_api_parity");
        Env base = env();
        List<Integer> ids = seedQry002(base);
        Map<String, Object> fr = map("lang", "fr_FR");
        Map<String, Object> en = map("lang", "en_US");
        Map<String, Object> brussels = map("lang", "fr_FR", "tz", "Europe/Brussels");

        record FormattedCase(String label, Map<String, Object> ctx, List<String> groupBy,
                             List<String> aggregates, String order) {}
        List<FormattedCase> cases = List.of(
                new FormattedCase("date day", fr, List.of("date_value:day"),
                        List.of("amount:sum"), null),
                new FormattedCase("date month", fr, List.of("date_value:month"),
                        List.of("amount:sum"), null),
                new FormattedCase("date quarter", fr, List.of("date_value:quarter"),
                        List.of("amount:sum"), null),
                new FormattedCase("date year", fr, List.of("date_value:year"),
                        List.of("amount:sum"), null),
                new FormattedCase("date week en_US", en, List.of("date_value:week"),
                        List.of("amount:sum"), null),
                new FormattedCase("date week fr_FR", fr, List.of("date_value:week"),
                        List.of("amount:sum"), null),
                new FormattedCase("datetime day Brussels", brussels,
                        List.of("datetime_value:day"), List.of("amount:sum"), null),
                new FormattedCase("datetime month Brussels", brussels,
                        List.of("datetime_value:month"), List.of("amount:sum"), null),
                new FormattedCase("date month_number", fr, List.of("date_value.month_number"),
                        List.of("amount:sum"), null),
                new FormattedCase("date month ordered", fr, List.of("date_value:month"),
                        List.of("amount:sum"), "date_value:month asc"));

        List<List<Map<String, Object>>> memFormatted = new ArrayList<>();
        for (FormattedCase c : cases) {
            Env e = base.withContext(c.ctx());
            Query q = c.order() == null ? Query.of() : Query.of().order(c.order());
            List<Map<String, Object>> machine = e.readGroup("parity.calc", q,
                    c.groupBy(), c.aggregates());
            List<Map<String, Object>> formatted = e.formattedReadGroup("parity.calc", q,
                    c.groupBy(), c.aggregates());
            eq(c.label() + " row count", formatted.size(), machine.size());
            for (int i = 0; i < machine.size(); i++) {
                Map<String, Object> m = machine.get(i);
                Map<String, Object> f = formatted.get(i);
                eq(c.label() + " __count", f.get("__count"), m.get("__count"));
                eq(c.label() + " __domain", f.get("__domain"), m.get("__domain"));
                eq(c.label() + " __range", f.get("__range"), m.get("__range"));
                eq(c.label() + " aggregate", f.get("amount:sum"), m.get("amount:sum"));
            }
            assertGroupDomainsReplay(e, "parity.calc", formatted);
            memFormatted.add(formatted);
        }

        Map<String, Object> dayRow = groupRow(memFormatted.get(0), "date_value:day", "Jan 1, 2024");
        eq(dayRow.get("__count"), 1);
        numEq(dayRow.get("amount:sum"), 20.0);
        eq(dayRow.get("__range"), List.of("2024-01-01", "2024-01-02"));
        eq(groupRow(memFormatted.get(0), "date_value:day", "Dec 31, 2023").get("__count"), 1);
        isNull(groupRow(memFormatted.get(0), "date_value:day", null).get("__range"));

        Map<String, Object> jan = groupRow(memFormatted.get(1), "date_value:month", "January 2024");
        eq(jan.get("__count"), 2);
        numEq(jan.get("amount:sum"), 50.0);
        eq(jan.get("__range"), List.of("2024-01-01", "2024-02-01"));
        eq(groupRow(memFormatted.get(1), "date_value:month", "February 2024").get("__count"), 1);

        Map<String, Object> q1 = groupRow(memFormatted.get(2), "date_value:quarter", "Q1 2024");
        eq(q1.get("__count"), 4);
        numEq(q1.get("amount:sum"), 140.0);
        eq(q1.get("__range"), List.of("2024-01-01", "2024-04-01"));
        eq(groupRow(memFormatted.get(2), "date_value:quarter", "Q4 2023").get("__count"), 1);

        eq(groupRow(memFormatted.get(3), "date_value:year", "2024").get("__count"), 5);

        Map<String, Object> weekEn = groupRow(memFormatted.get(4), "date_value:week",
                "Week 52, 2023");
        eq(weekEn.get("__count"), 2);
        numEq(weekEn.get("amount:sum"), 30.0);
        eq(weekEn.get("__range"), List.of("2023-12-31", "2024-01-07"));
        eq(groupRow(memFormatted.get(5), "date_value:week", "Week 1, 2024").get("__count"), 1);

        Map<String, Object> dtDay = groupRow(memFormatted.get(6), "datetime_value:day",
                "Jan 1, 2024");
        eq(dtDay.get("__count"), 2);
        numEq(dtDay.get("amount:sum"), 30.0);
        eq(dtDay.get("__range"),
                List.of("2023-12-31T23:00:00Z", "2024-01-01T23:00:00Z"));
        eq(groupRow(memFormatted.get(7), "datetime_value:month", "January 2024").get("__count"), 2);
        eq(groupRow(memFormatted.get(7), "datetime_value:month", "January 2025").get("__count"), 2);

        eq("property groups stay numeric",
                groupRow(memFormatted.get(8), "date_value.month_number", 1).get("__count"), 3);
        eq("ordered month labels", memFormatted.get(9).get(0).get("date_value:month"),
                "December 2023");
        eq("ordered month labels keep machine order", memFormatted.get(9).get(5).get("date_value:month"),
                "January 2025");
        isNull(memFormatted.get(9).get(6).get("date_value:month"));

        List<List<String>> sets = List.of(
                List.of("date_value:month"),
                List.of("date_value:year"),
                List.of("date_value:month", "name"),
                List.of());
        Env frEnv = base.withContext(fr);
        List<List<Map<String, Object>>> setResults = frEnv.formattedReadGroupingSets(
                "parity.calc", Query.of(), sets, List.of("amount:sum"));
        eq(setResults.size(), 4);
        for (int i = 0; i < 3; i++)
            eq("grouping set " + i, setResults.get(i),
                    frEnv.formattedReadGroup("parity.calc", Query.of(), sets.get(i),
                            List.of("amount:sum")));
        eq(setResults.get(3).size(), 1);
        eq(setResults.get(3).get(0).get("__count"), 8);
        numEq(setResults.get(3).get(0).get("amount:sum"), 360.0);
        eq(setResults.get(3).get(0).get("__domain"), List.of());
        for (List<Map<String, Object>> rows : setResults)
            assertGroupDomainsReplay(frEnv, "parity.calc", rows);

        List<Object> memSnapshot = new ArrayList<>();
        memSnapshot.add(memFormatted);
        memSnapshot.add(setResults);
        List<Object> jdbcSnapshot = new ArrayList<>();
        withJdbc("parity-qry004", jdbc -> {
            eq("deterministic seeded ids", seedQry002(jdbc), ids);
            List<List<Map<String, Object>>> jdbcFormatted = new ArrayList<>();
            for (FormattedCase c : cases) {
                Env e = jdbc.withContext(c.ctx());
                Query q = c.order() == null ? Query.of() : Query.of().order(c.order());
                List<Map<String, Object>> formatted = e.formattedReadGroup("parity.calc", q,
                        c.groupBy(), c.aggregates());
                assertGroupDomainsReplay(e, "parity.calc", formatted);
                jdbcFormatted.add(formatted);
            }
            List<List<Map<String, Object>>> jdbcSets = jdbc.withContext(fr)
                    .formattedReadGroupingSets("parity.calc", Query.of(), sets,
                            List.of("amount:sum"));
            jdbcSnapshot.add(jdbcFormatted);
            jdbcSnapshot.add(jdbcSets);
        });
        eq("memory and jdbc agree on formatted_read_group", jdbcSnapshot, memSnapshot);

        ParityGrouped.formattedCalls = 0;
        ParityGrouped.groupingSetCalls = 0;
        base.create("parity.grouped", map("name", "g1", "group_name", "A", "amount", 10,
                "date_value", "2024-01-01"));
        base.create("parity.grouped", map("name", "g2", "group_name", "B", "amount", 20,
                "date_value", "2024-02-01"));
        ModelSet<ParityGrouped> grouped = base.of(ParityGrouped.class);
        List<Map<String, Object>> custom = grouped.formattedReadGroup(List.of(),
                List.of("date_value:month"), List.of("amount:sum"));
        eq("formatted override entered", ParityGrouped.formattedCalls, 1);
        eq("formatted override rows", custom.size(), 2);
        isTrue(custom.get(0).containsKey("__formatted_layer"));
        Map<String, Object> customJan = groupRow(custom, "date_value:month", "January 2024");
        eq(customJan.get("__count"), 1);
        numEq(customJan.get("amount:sum"), 10.0);
        List<List<Map<String, Object>>> customSets = grouped.formattedReadGroupingSets(List.of(),
                List.of(List.of("date_value:month"), List.of("group_name")),
                List.of("amount:sum"));
        eq("grouping sets override entered", ParityGrouped.groupingSetCalls, 1);
        eq("grouping sets override sets", customSets.size(), 2);
        isTrue(customSets.get(0).get(0).containsKey("__sets_layer"));
        eq(groupRow(customSets.get(1), "group_name", "A").get("__count"), 1);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rpcRows = (List<Map<String, Object>>) rpc(1, "parity.grouped",
                "formatted_read_group",
                List.of(List.of(), List.of("date_value:month"), List.of("amount:sum")), Map.of());
        eq("rpc formatted rows", rpcRows.size(), 2);
        isTrue(rpcRows.get(0).containsKey("__formatted_layer"));
        numEq(groupRow(rpcRows, "date_value:month", "January 2024").get("__count"), 1);
        @SuppressWarnings("unchecked")
        List<List<Map<String, Object>>> rpcSetRows = (List<List<Map<String, Object>>>) rpc(1,
                "parity.grouped", "formatted_read_grouping_sets",
                List.of(List.of(), List.of(List.of("date_value:month"), List.of("group_name")),
                        List.of("amount:sum")), Map.of());
        eq("rpc grouping set results", rpcSetRows.size(), 2);
        isTrue(rpcSetRows.get(0).get(0).containsKey("__sets_layer"));

        AccessControl denyRead = aclDeny("parity.grouped", "read", null);
        Env denied = new Env(mgr.current(), store, 2).withAcl(denyRead);
        Throwable deniedFormatted = throwsOf(AccessError.class,
                () -> denied.formattedReadGroup("parity.grouped", Query.of(),
                        List.of("date_value:month"), List.of("amount:sum")));
        isTrue(deniedFormatted.getMessage().contains("not allowed to read parity.grouped"),
                deniedFormatted.getMessage());
        throwsOf(AccessError.class, () -> denied.formattedReadGroupingSets("parity.grouped",
                Query.of(), List.of(List.of("date_value:month")), List.of()));

        throwsOf(IllegalArgumentException.class, () -> base.formattedReadGroup("parity.calc",
                Query.of(), List.of("date_value:decade"), List.of()));
        throwsOf(IllegalArgumentException.class, () -> base.formattedReadGroupingSets("parity.calc",
                Query.of(), List.of(List.of("date_value:decade")), List.of()));
        throwsOf(IllegalArgumentException.class, () -> base.formattedReadGroupingSets("parity.calc",
                Query.of(), List.of(), List.of()));
        throwsOf(IllegalArgumentException.class, () -> base.formattedReadGroupingSets("parity.calc",
                Query.of(), null, List.of()));
        List<List<String>> nullSet = new ArrayList<>();
        nullSet.add(null);
        throwsOf(IllegalArgumentException.class, () -> base.formattedReadGroupingSets("parity.calc",
                Query.of(), nullSet, List.of()));
        assertCompileFails(BadFormattedSignatureModel.class, "invalid parameter count");
        assertCompileFails(BadFormattedReturnModel.class, "invalid return type");
    }

    @Test("Given models with stored, non-stored computed, non-stored related and stored related fields and fields declaring searchMethod, plus invalid search declarations; when search, searchCount, searchRead, readGroup, nameSearch, ordering, grouping and any relation subdomains evaluate those fields on Memory and JDBC; then search methods replace the field predicate, non-stored fields evaluate exactly with matching Memory and JDBC results, fields_get capability flags reflect supported operations, and invalid names, signatures, returns or dotted search-method leaves fail explicitly")
    public void field007SearchMethodsAndNonStoredDomainsAgree() throws Exception {
        modules.install("model_api_parity");
        Env base = env();
        List<Integer> ids = seedField007(base);
        int r1 = ids.get(0), r2 = ids.get(1), r3 = ids.get(2);

        record DomainCase(String label, List<Object> domain, List<Integer> expected) {}
        List<DomainCase> cases = List.of(
                new DomainCase("code = red uses tag", List.of(leaf("code", "=", "red")),
                        List.of(r1, r3)),
                new DomainCase("code ilike lu", List.of(leaf("code", "ilike", "lu")),
                        List.of(r2)),
                new DomainCase("doubled = 40", List.of(leaf("doubled", "=", 40)),
                        List.of(r2)),
                new DomainCase("doubled > 30", List.of(leaf("doubled", ">", 30)),
                        List.of(r2, r3)),
                new DomainCase("doubled in [20, 60]",
                        List.of(leaf("doubled", "in", List.of(20, 60))), List.of(r1, r3)),
                new DomainCase("doubled not in [20]",
                        List.of(leaf("doubled", "not in", List.of(20))), List.of(r2, r3)),
                new DomainCase("non-stored label", List.of(leaf("label", "=", "Beta/blue")),
                        List.of(r2)),
                new DomainCase("non-stored related", List.of(leaf("related_tag", "=", "red")),
                        List.of(r1, r3)),
                new DomainCase("stored related", List.of(leaf("stored_related_tag", "ilike", "blu")),
                        List.of(r2)),
                new DomainCase("combined or",
                        List.of("|", leaf("code", "=", "red"), leaf("doubled", "=", 40)),
                        List.of(r1, r2, r3)),
                new DomainCase("and mixed",
                        List.of(leaf("code", "=", "red"), leaf("doubled", ">", 30)),
                        List.of(r3)));

        List<Object> memOut = new ArrayList<>();
        for (DomainCase c : cases) {
            List<Integer> found = base.search("parity.searchable", c.domain());
            eq(c.label() + " search", found, c.expected());
            eq(c.label() + " count", base.searchCount("parity.searchable", Query.of().domain(c.domain())),
                    c.expected().size());
            List<Map<String, Object>> rows = base.searchRead("parity.searchable",
                    Query.of().domain(c.domain()), List.of("name"));
            List<Integer> rowIds = new ArrayList<>();
            for (Map<String, Object> row : rows) rowIds.add(((Number) row.get("id")).intValue());
            eq(c.label() + " searchRead", rowIds, c.expected());
            memOut.add(found);
        }

        eq("sort by non-stored computed desc",
                base.search("parity.searchable", Query.of().order("label desc")),
                List.of(r3, r2, r1));
        eq("sort by non-stored computed with search method",
                base.search("parity.searchable", Query.of().order("doubled asc")),
                List.of(r1, r2, r3));
        eq("sort by non-stored related",
                base.search("parity.searchable", Query.of().order("related_tag asc")),
                List.of(r2, r1, r3));

        List<Map<String, Object>> byTag = base.readGroup("parity.searchable",
                Query.of().domain(List.of(leaf("code", "=", "red"))),
                List.of("tag"), List.of("amount:sum"));
        eq(byTag.size(), 1);
        eq(byTag.get(0).get("tag"), "red");
        eq(byTag.get(0).get("__count"), 2);
        numEq(byTag.get(0).get("amount:sum"), 40.0);
        assertGroupDomainsReplay(base, "parity.searchable", byTag);

        List<Map<String, Object>> byLabel = base.readGroup("parity.searchable",
                Query.of(), List.of("label"), List.of("amount:sum"));
        eq(byLabel.size(), 3);
        eq(groupRow(byLabel, "label", "Alpha/red").get("__count"), 1);
        eq(groupRow(byLabel, "label", "Beta/blue").get("__count"), 1);
        eq(groupRow(byLabel, "label", "Gamma/red").get("__count"), 1);

        List<Map<String, Object>> named = base.nameSearch("parity.searchable", "red",
                List.of(), 10, "=");
        List<String> names = new ArrayList<>();
        for (Map<String, Object> row : named) names.add(String.valueOf(row.get("name")));
        eq("name_search uses search method on rec_names_search", names,
                List.of("Alpha", "Gamma"));

        int l1 = base.create("parity.search_link",
                map("name", "L1", "searchable_id", r1));
        int l2 = base.create("parity.search_link",
                map("name", "L2", "searchable_id", r2));
        int l3 = base.create("parity.search_link",
                map("name", "L3", "searchable_id", r3));
        eq("any subdomain uses comodel search method",
                base.search("parity.search_link",
                        List.of(leaf("searchable_id", "any", List.of(leaf("code", "=", "red"))))),
                List.of(l1, l3));
        eq("not any subdomain uses comodel search method",
                base.search("parity.search_link",
                        List.of(leaf("searchable_id", "not any",
                                List.of(leaf("doubled", ">", 30))))),
                List.of(l1));

        memOut.add(base.search("parity.searchable", Query.of().order("label desc")));
        memOut.add(base.search("parity.searchable", Query.of().order("doubled asc")));
        memOut.add(base.search("parity.searchable", Query.of().order("related_tag asc")));
        memOut.add(byTag);
        memOut.add(byLabel);
        memOut.add(names);
        memOut.add(base.search("parity.search_link",
                List.of(leaf("searchable_id", "any", List.of(leaf("code", "=", "red"))))));
        memOut.add(base.search("parity.search_link",
                List.of(leaf("searchable_id", "not any", List.of(leaf("doubled", ">", 30))))));

        List<Object> jdbcOut = new ArrayList<>();
        withJdbc("parity-field007", jdbc -> {
            List<Integer> jids = seedField007(jdbc);
            eq("deterministic seeded ids", jids, ids);
            for (DomainCase c : cases) {
                List<Integer> jfound = jdbc.search("parity.searchable", c.domain());
                eq("jdbc " + c.label(), jfound, c.expected());
                eq("jdbc count " + c.label(),
                        jdbc.searchCount("parity.searchable", Query.of().domain(c.domain())), c.expected().size());
                jdbcOut.add(jfound);
            }
            jdbcOut.add(jdbc.search("parity.searchable", Query.of().order("label desc")));
            jdbcOut.add(jdbc.search("parity.searchable", Query.of().order("doubled asc")));
            jdbcOut.add(jdbc.search("parity.searchable", Query.of().order("related_tag asc")));
            jdbcOut.add(jdbc.readGroup("parity.searchable",
                    Query.of().domain(List.of(leaf("code", "=", "red"))),
                    List.of("tag"), List.of("amount:sum")));
            jdbcOut.add(jdbc.readGroup("parity.searchable",
                    Query.of(), List.of("label"), List.of("amount:sum")));
            List<String> jdbcNames = new ArrayList<>();
            for (Map<String, Object> row : jdbc.nameSearch("parity.searchable", "red",
                    List.of(), 10, "=")) jdbcNames.add(String.valueOf(row.get("name")));
            jdbcOut.add(jdbcNames);
            int jl1 = jdbc.create("parity.search_link",
                    map("name", "L1", "searchable_id", jids.get(0)));
            int jl2 = jdbc.create("parity.search_link",
                    map("name", "L2", "searchable_id", jids.get(1)));
            int jl3 = jdbc.create("parity.search_link",
                    map("name", "L3", "searchable_id", jids.get(2)));
            eq("deterministic link ids", List.of(jl1, jl2, jl3), List.of(l1, l2, l3));
            jdbcOut.add(jdbc.search("parity.search_link",
                    List.of(leaf("searchable_id", "any", List.of(leaf("code", "=", "red"))))));
            jdbcOut.add(jdbc.search("parity.search_link",
                    List.of(leaf("searchable_id", "not any",
                            List.of(leaf("doubled", ">", 30))))));
        });
        eq("memory and jdbc agree on search methods and non-stored fields", jdbcOut, memOut);

        Map<String, Object> fg = ModelIntrospector.fieldsGet(mgr.current(), "parity.searchable");
        Map<String, Object> codeMeta = asMeta(fg.get("code"));
        eq(codeMeta.get("search_method"), "_search_code");
        eq(codeMeta.get("store"), true);
        eq(codeMeta.get("searchable"), true);
        Map<String, Object> doubledMeta = asMeta(fg.get("doubled"));
        eq(doubledMeta.get("search_method"), "_search_doubled");
        eq(doubledMeta.get("store"), false);
        eq(doubledMeta.get("searchable"), true);
        eq(doubledMeta.get("sortable"), true);
        eq(doubledMeta.get("groupable"), true);
        Map<String, Object> labelMeta = asMeta(fg.get("label"));
        eq(labelMeta.get("store"), false);
        eq(labelMeta.get("searchable"), true);
        eq(labelMeta.get("sortable"), true);
        eq(labelMeta.get("groupable"), true);
        isFalse(labelMeta.containsKey("search_method"));
        Map<String, Object> envFields = base.fieldsGet("parity.searchable",
                List.of("code", "doubled", "label"));
        eq(asMeta(envFields.get("doubled")).get("search_method"), "_search_doubled");
        eq(asMeta(envFields.get("label")).get("searchable"), true);
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "parity.searchable");
        Map<String, Object> schemaFields = asMeta(schema.get("fields"));
        eq(asMeta(schemaFields.get("code")).get("search_method"), "_search_code");
        eq(asMeta(schemaFields.get("doubled")).get("groupable"), true);
        isTrue(Json.stringify(ModelIntrospector.models(mgr)).contains("_search_doubled"));

        ModelDef def = ModelDef.define("model_api_check", "parity.decl_search")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("code", FieldType.CHAR).searchMethod("_search_code").build())
                .method("_search_code", (c, a) -> List.of(List.of("name", "=", "x")),
                        MethodKind.MODEL).build();
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(def)));
        eq(decoded.get(0).fields.get(1).searchMethod, "_search_code");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_search")
                .field(FieldDef.of("x", FieldType.CHAR).searchMethod("_missing").build()).build(),
                "search method not found");
        Throwable badName = throwsOf(IllegalArgumentException.class,
                () -> FieldDef.of("x", FieldType.CHAR).searchMethod("Bad Name").build());
        isTrue(badName.getMessage().contains("invalid search method name"), badName.getMessage());
        Throwable badFieldName = throwsOf(IllegalArgumentException.class,
                () -> fields.Char().searchMethod("Bad Name"));
        isTrue(badFieldName.getMessage().contains("invalid search method name"),
                badFieldName.getMessage());
        ModelDef missingCompiled = ModelClassCompiler.compile("model_api_check",
                List.of(MissingSearchMethodModel.class)).get(0);
        assertActivationFails(missingCompiled, "search method not found");
        assertCompileFails(InstanceSearchMethodModel.class,
                "search method must be a public static method");
        assertCompileFails(AritySearchMethodModel.class,
                "search method must take (Env, String, Object)");
        assertCompileFails(ReturnSearchMethodModel.class, "search method must return a List");

        ModelDef badReturn = ModelDef.define("model_api_check", "parity.bad_search_ret")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("code", FieldType.CHAR).searchMethod("_search_bad").build())
                .method("_search_bad", (c, a) -> "not-a-list", MethodKind.MODEL).build();
        Env badEnv = Env.bootstrap(new RegistryManager(List.of(badReturn)).current(),
                new MemoryStore());
        badEnv.create("parity.bad_search_ret", map("name", "A"));
        Throwable badReturnErr = throwsOf(IllegalArgumentException.class,
                () -> badEnv.search("parity.bad_search_ret", List.of(leaf("code", "=", "x"))));
        isTrue(badReturnErr.getMessage().contains("must return a domain list"),
                badReturnErr.getMessage());

        Throwable unsupported = throwsOf(IllegalArgumentException.class,
                () -> base.search("parity.searchable", List.of(leaf("doubled", "ilike", "x"))));
        isTrue(unsupported.getMessage().contains("unsupported operator for doubled search"),
                unsupported.getMessage());
        Throwable dotted = throwsOf(IllegalArgumentException.class,
                () -> base.search("parity.search_link",
                        List.of(leaf("searchable_id.code", "=", "red"))));
        isTrue(dotted.getMessage().contains("search method is only supported for direct field leaves"),
                dotted.getMessage());
    }

    @Test("Given models with default display_name, custom _compute_display_name and _search_display_name methods, a model without a rec_name field, and invalid display name declarations; when display_name is read, searched, sorted, grouped, introspected and reached through name_get, name_search and RPC; then display_name defaults to _rec_name or id, custom compute and search layers replace the default behavior, name_search uses _rec_names_search and _search_display_name consistently, metadata exposes display_name, and invalid declarations fail compilation")
    public void display001AutomaticDisplayNameAndOverridableMethodsAgree() throws Exception {
        modules.install("model_api_parity");
        Env base = env();
        int d1 = base.create("parity.display", map("name", "Alpha", "code", "A-1"));
        int d2 = base.create("parity.display", map("name", "Beta", "code", "B-2"));
        int d3 = base.create("parity.display", map("name", "Gamma", "code", "A-9"));

        eq("custom display_name read", base.read("parity.display", d1, "display_name"), "A-1:Alpha");
        eq("custom display_name second", base.read("parity.display", d2, "display_name"), "B-2:Beta");
        eq("custom display_name third", base.read("parity.display", d3, "display_name"), "A-9:Gamma");
        eq("typed Record.displayName", base.of(ParityDisplay.class).browse(d1).displayName(), "A-1:Alpha");
        throwsOf(IllegalStateException.class,
                () -> base.of(ParityDisplay.class).browse(List.of()).displayName());
        throwsOf(IllegalStateException.class,
                () -> base.of(ParityDisplay.class).browse(List.of(d1, d2)).displayName());
        List<Map<String, Object>> nameGetRows = base.of(ParityDisplay.class).browse(d1).nameGet();
        eq("legacy name_get returns display_name", nameGetRows.get(0).get("name"), "A-1:Alpha");
        eq("legacy Env.nameGet returns display_name",
                base.nameGet("parity.display", List.of(d2)).get(0).get("name"), "B-2:Beta");

        List<Integer> sids = seedField007(base);
        int r1 = sids.get(0), r2 = sids.get(1), r3 = sids.get(2);
        eq("default display_name uses _rec_name", base.read("parity.searchable", r1, "display_name"), "Alpha");
        eq("default typed displayName", base.of(ParitySearchable.class).browse(r2).displayName(), "Beta");

        int n1 = base.create("parity.noname", map("code", "N1"));
        String noName = "parity.noname," + n1;
        eq("display_name falls back to model,id", base.read("parity.noname", n1, "display_name"), noName);
        eq("typed fallback displayName", base.of(ParityNoName.class).browse(n1).displayName(), noName);
        eq("name_get fallback", base.nameGet("parity.noname", List.of(n1)).get(0).get("name"), noName);

        eq("custom _search_display_name ilike code",
                base.search("parity.display", List.of(leaf("display_name", "ilike", "A-1"))),
                List.of(d1));
        eq("custom _search_display_name equals name",
                base.search("parity.display", List.of(leaf("display_name", "=", "Alpha"))),
                List.of(d1));
        eq("custom _search_display_name in code",
                base.search("parity.display", List.of(leaf("display_name", "in", List.of("B-2", "A-9")))),
                List.of(d2, d3));
        eq("custom _search_display_name count",
                base.searchCount("parity.display",
                        Query.of().domain(List.of(leaf("display_name", "ilike", "A-")))),
                2);
        List<String> customNames = new ArrayList<>();
        for (Map<String, Object> row : base.nameSearch("parity.display", "A-1", List.of(), 10, "ilike"))
            customNames.add(String.valueOf(row.get("name")));
        eq("name_search uses custom _search_display_name", customNames, List.of("A-1:Alpha"));
        List<String> equalNames = new ArrayList<>();
        for (Map<String, Object> row : base.nameSearch("parity.display", "Alpha", List.of(), 10, "="))
            equalNames.add(String.valueOf(row.get("name")));
        eq("name_search custom operator", equalNames, List.of("A-1:Alpha"));

        eq("default _search_display_name uses _rec_names_search",
                base.search("parity.searchable", List.of(leaf("display_name", "ilike", "red"))),
                List.of(r1, r3));
        eq("default _search_display_name equals name",
                base.search("parity.searchable", List.of(leaf("display_name", "=", "Alpha"))),
                List.of(r1));
        List<String> defaultNames = new ArrayList<>();
        for (Map<String, Object> row : base.nameSearch("parity.searchable", "red", List.of(), 10, "ilike"))
            defaultNames.add(String.valueOf(row.get("name")));
        eq("name_search uses _rec_names_search consistently", defaultNames, List.of("Alpha", "Gamma"));

        int link = base.create("parity.search_link", map("name", "L1", "searchable_id", r1));
        eq("dotted display_name leaf",
                base.search("parity.search_link",
                        List.of(leaf("searchable_id.display_name", "=", "Alpha"))),
                List.of(link));

        eq("sort by custom display_name asc",
                base.search("parity.display", Query.of().order("display_name asc")),
                List.of(d1, d3, d2));
        eq("sort by custom display_name desc",
                base.search("parity.display", Query.of().order("display_name desc")),
                List.of(d2, d3, d1));
        List<Map<String, Object>> displayGroups = base.readGroup("parity.display",
                Query.of(), List.of("display_name"), List.of());
        eq("group by custom display_name", displayGroups.size(), 3);
        eq(groupRow(displayGroups, "display_name", "A-1:Alpha").get("__count"), 1);

        eq("sort by default display_name",
                base.search("parity.searchable", Query.of().order("display_name asc")),
                List.of(r1, r2, r3));
        List<Map<String, Object>> defaultGroups = base.readGroup("parity.searchable",
                Query.of(), List.of("display_name"), List.of("amount:sum"));
        eq("group by default display_name", defaultGroups.size(), 3);
        eq(groupRow(defaultGroups, "display_name", "Beta").get("__count"), 1);
        assertGroupDomainsReplay(base, "parity.searchable", defaultGroups);

        Map<String, Object> fg = ModelIntrospector.fieldsGet(mgr.current(), "parity.display");
        Map<String, Object> displayMeta = asMeta(fg.get("display_name"));
        eq(displayMeta.get("type"), "char");
        eq(displayMeta.get("store"), false);
        eq(displayMeta.get("compute"), true);
        eq(displayMeta.get("compute_method"), "_compute_display_name");
        eq(displayMeta.get("search_method"), "_search_display_name");
        eq(displayMeta.get("searchable"), true);
        eq(displayMeta.get("sortable"), true);
        eq(displayMeta.get("groupable"), true);
        eq(displayMeta.get("readonly"), true);
        eq(displayMeta.get("copy"), false);
        isTrue(ModelIntrospector.fieldsGet(mgr.current(), "parity.noname").containsKey("display_name"));
        Map<String, Object> envFields = base.fieldsGet("parity.display", List.of("display_name"));
        eq(envFields.keySet(), Set.of("display_name"));
        Map<String, Object> schemaFields = asMeta(
                ModelApiSchema.schema(mgr.current(), "parity.display").get("fields"));
        eq(asMeta(schemaFields.get("display_name")).get("compute_method"), "_compute_display_name");
        isTrue(Json.stringify(ModelIntrospector.models(mgr)).contains("\"display_name\""));
        Object rpcFields = rpc(1, "parity.display", "fields_get",
                List.of(List.of("display_name")), Map.of());
        isTrue(((Map<?, ?>) rpcFields).containsKey("display_name"));

        List<Object> memOut = new ArrayList<>();
        memOut.add(base.read("parity.display", d1, "display_name"));
        memOut.add(base.search("parity.display", Query.of().order("display_name asc")));
        memOut.add(base.search("parity.display", List.of(leaf("display_name", "ilike", "A-"))));
        memOut.add(base.readGroup("parity.display", Query.of(), List.of("display_name"), List.of()));
        List<String> memNames = new ArrayList<>();
        for (Map<String, Object> row : base.nameSearch("parity.display", "A-1", List.of(), 10, "ilike"))
            memNames.add(String.valueOf(row.get("name")));
        memOut.add(memNames);
        List<Object> jdbcOut = new ArrayList<>();
        withJdbc("parity-display", jdbc -> {
            int jd1 = jdbc.create("parity.display", map("name", "Alpha", "code", "A-1"));
            int jd2 = jdbc.create("parity.display", map("name", "Beta", "code", "B-2"));
            int jd3 = jdbc.create("parity.display", map("name", "Gamma", "code", "A-9"));
            eq("deterministic display ids", List.of(jd1, jd2, jd3), List.of(d1, d2, d3));
            jdbcOut.add(jdbc.read("parity.display", jd1, "display_name"));
            jdbcOut.add(jdbc.search("parity.display", Query.of().order("display_name asc")));
            jdbcOut.add(jdbc.search("parity.display", List.of(leaf("display_name", "ilike", "A-"))));
            jdbcOut.add(jdbc.readGroup("parity.display", Query.of(), List.of("display_name"), List.of()));
            List<String> jdbcNames = new ArrayList<>();
            for (Map<String, Object> row : jdbc.nameSearch("parity.display", "A-1", List.of(), 10, "ilike"))
                jdbcNames.add(String.valueOf(row.get("name")));
            jdbcOut.add(jdbcNames);
        });
        eq("memory and jdbc agree on display_name", jdbcOut, memOut);

        List<Object> created = base.of(ParityDisplay.class).nameCreate("Delta");
        eq("name_create returns custom display_name", created.get(1), ":Delta");
        eq("name_create stored record", base.read("parity.display",
                ((Number) created.get(0)).intValue(), "display_name"), ":Delta");

        assertCompileFails(StaticDisplayComputeModel.class,
                "display name compute method must be a public instance method");
        assertCompileFails(BadDisplayComputeReturnModel.class,
                "display name compute method must take no parameters and return a String");
        assertCompileFails(InstanceDisplaySearchModel.class,
                "display name search method must be a public static method");
        assertCompileFails(ArityDisplaySearchModel.class,
                "display name search method must take (Env, String, Object)");
        assertCompileFails(ReturnDisplaySearchModel.class,
                "display name search method must return a List");
    }

    @Test("Given stored records, pseudo-records, audit metadata, access controls and environment identities; when grouped, mapped, sorted, newRecord, update, getMetadata, modified, flush and invalidate, access checks, env switches and environment properties including execute_query are called; then helpers preserve ACL, Env identity, pinned generation and existing dispatch behavior while invalid inputs fail explicitly")
    public void rs007RecordsetAndEnvironmentParityHelpers() throws Exception {
        modules.install("model_api_parity");
        Env env = env();
        int p1 = partner(env, "Alpha", "a@x", "A");
        int p2 = partner(env, "Beta", "b@x", "B");
        int p3 = partner(env, "Gamma", "c@x", "C");
        int tag1 = env.create("parity.tag", map("name", "T1"));
        int tag2 = env.create("parity.tag", map("name", "T2"));
        int item = env.create("parity.item", map("name", "I", "tag_ids", List.of(tag2, tag1),
                "partner_id", p1));

        ParityPartner partners = env.of(ParityPartner.class).browse(List.of(p3, p1, p2));
        eq(partners.mapped(p -> p.get(ParityPartner.name)), List.of("Gamma", "Alpha", "Beta"));
        eq(partners.mapped("name"), List.of("Gamma", "Alpha", "Beta"));
        eq(partners.mapped("id"), List.of(p3, p1, p2));
        eq(partners.mapped("email"), List.of("c@x", "a@x", "b@x"));
        eq(partners.mapped(p -> List.of(p.get(ParityPartner.code))), List.of("C", "A", "B"));

        Map<Boolean, ParityPartner> byActive = partners.grouped(ParityPartner.active);
        eq(byActive.keySet(), Set.of(true));
        eq(byActive.get(true).ids(), List.of(p3, p1, p2));
        Map<Object, ParityPartner> byName = partners.grouped("name");
        eq(new ArrayList<>(byName.keySet()), List.of("Gamma", "Alpha", "Beta"));
        eq(byName.get("Alpha").ids(), List.of(p1));
        Map<Object, ParityPartner> byCode = partners.grouped(p -> p.get(ParityPartner.code));
        eq(new ArrayList<>(byCode.keySet()), List.of("C", "A", "B"));
        eq(byCode.get("B").ids(), List.of(p2));

        eq(partners.sorted(ParityPartner.name, false).ids(), List.of(p1, p2, p3));
        eq(partners.sorted(ParityPartner.name, true).ids(), List.of(p3, p2, p1));
        eq(partners.sorted("name", false).ids(), List.of(p1, p2, p3));
        eq(partners.sorted("name", true).ids(), List.of(p3, p2, p1));
        eq(partners.sorted(p -> p.get(ParityPartner.name), true).ids(), List.of(p3, p2, p1));
        eq(partners.sorted(ParityPartner.email, false).ids(), List.of(p1, p2, p3));

        int p4 = partner(env, "Delta", null, "D");
        ParityPartner withNull = env.of(ParityPartner.class).browse(List.of(p4, p1));
        eq(withNull.sorted(ParityPartner.email, false).ids(), List.of(p1, p4));

        ParityItem itemRec = env.of(ParityItem.class).browse(item);
        eq(itemRec.mapped(ParityItem.tag_ids), List.of(tag2, tag1));
        eq(itemRec.mapped("tag_ids"), List.of(tag2, tag1));
        eq(itemRec.mapped("partner_id.name"), List.of("Alpha"));
        eq(env.of(ParityPartner.class).browse(List.of()).mapped("name"), List.of());
        eq(env.of(ParityPartner.class).browse(List.of()).grouped("name").size(), 0);

        ModelSet<ParityFacade> facades = env.of(ParityFacade.class);
        ParityFacade fresh = facades.newRecord(map("name", "New", "tag", "t"));
        isTrue(fresh.isNew());
        eq(fresh.ids(), List.of(-1));
        eq(fresh.id(), -1);
        eq(fresh.count(), 1);
        isFalse(fresh.isEmpty());
        eq(fresh.get(ParityFacade.name), "New");
        isNull(fresh.get(ParityFacade.qty));
        eq(fresh.get(ParityFacade.label), "New/t");
        eq(fresh.mapped(ParityFacade.name), List.of("New"));
        eq(fresh.mapped("name"), List.of("New"));
        eq(fresh.mapped("id"), List.of(-1));
        eq(fresh.grouped(ParityFacade.tag).get("t").ids(), List.of(-1));
        eq(fresh.grouped("tag").get("t").ids(), List.of(-1));
        eq(fresh.grouped(r -> r.get(ParityFacade.tag)).get("t").ids(), List.of(-1));
        eq(fresh.sorted("name asc").ids(), List.of(-1));
        eq(fresh.sorted(ParityFacade.name, true).ids(), List.of(-1));
        eq(fresh.sorted("name", true).ids(), List.of(-1));
        eq(fresh.sorted(r -> r.get(ParityFacade.name), true).ids(), List.of(-1));
        eq(fresh.exists().ids(), List.of(-1));
        eq(fresh.filtered(r -> "New".equals(r.get(ParityFacade.name))).ids(), List.of(-1));
        eq(fresh.filtered(r -> false).ids(), List.of());
        eq(fresh.filteredDomain(List.of(List.of("name", "=", "New"))).ids(), List.of(-1));
        eq(fresh.filteredDomain(List.of(List.of("name", "=", "Other"))).ids(), List.of());

        fresh.set(ParityFacade.name, "Changed");
        eq(fresh.get(ParityFacade.name), "Changed");
        eq(fresh.get(ParityFacade.label), "Changed/t");
        fresh.update(map("tag", "u"));
        eq(fresh.get(ParityFacade.label), "Changed/u");
        Map<String, Object> freshRow = fresh.read("name", "label").get(0);
        eq(freshRow.get("id"), -1);
        eq(freshRow.get("label"), "Changed/u");
        isNull(fresh.read("missing").get(0).get("missing"));
        eq(fresh.read().get(0).get("id"), -1);
        Map<String, Object> freshMeta = fresh.getMetadata().get(0);
        eq(freshMeta.get("id"), -1);
        isNull(freshMeta.get("create_date"));
        isNull(freshMeta.get("xmlid"));
        eq(freshMeta.get("noupdate"), false);
        isTrue(fresh.hasAccess("read"));
        isTrue(fresh.hasAccess("create"));
        fresh.checkAccess("read");

        Throwable unknownField = throwsOf(IllegalArgumentException.class,
                () -> facades.newRecord(map("missing", 1)));
        isTrue(unknownField.getMessage().contains("unknown field parity.facade.missing"),
                unknownField.getMessage());
        Throwable idKey = throwsOf(IllegalArgumentException.class,
                () -> facades.newRecord(map("id", 1)));
        isTrue(idKey.getMessage().contains("must not contain id"), idKey.getMessage());
        Throwable badType = throwsOf(IllegalArgumentException.class,
                () -> facades.newRecord(map("qty", "x")));
        isTrue(badType.getMessage().contains("bad type for qty"), badType.getMessage());
        Throwable missingRelation = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityItem.class).newRecord(map("name", "I", "partner_id", 99999)));
        isTrue(missingRelation.getMessage().contains("missing parity.partner record #99999"),
                missingRelation.getMessage());
        Throwable updateUnknown = throwsOf(IllegalArgumentException.class,
                () -> fresh.update(map("missing", 1)));
        isTrue(updateUnknown.getMessage().contains("unknown field parity.facade.missing"),
                updateUnknown.getMessage());
        Throwable updateNull = throwsOf(IllegalArgumentException.class,
                () -> fresh.update(null));
        isTrue(updateNull.getMessage().contains("values are required"), updateNull.getMessage());

        Throwable pseudoWrite = throwsOf(IllegalStateException.class,
                () -> fresh.write(map("name", "x")));
        isTrue(pseudoWrite.getMessage().contains("use update()"), pseudoWrite.getMessage());
        Throwable storedUpdate = throwsOf(IllegalStateException.class,
                () -> env.of(ParityPartner.class).browse(p1).update(map("name", "x")));
        isTrue(storedUpdate.getMessage().contains("only available on new pseudo-records"),
                storedUpdate.getMessage());
        Throwable pseudoUnlink = throwsOf(IllegalStateException.class, fresh::unlink);
        isTrue(pseudoUnlink.getMessage().contains("new record is not persisted"),
                pseudoUnlink.getMessage());
        Throwable pseudoCall = throwsOf(IllegalStateException.class,
                () -> fresh.call("copy"));
        isTrue(pseudoCall.getMessage().contains("cannot call model methods"),
                pseudoCall.getMessage());
        Throwable pseudoCopy = throwsOf(IllegalStateException.class,
                () -> fresh.copy(map("name", "x")));
        isTrue(pseudoCopy.getMessage().contains("cannot be copied"), pseudoCopy.getMessage());
        Throwable pseudoModified = throwsOf(IllegalStateException.class,
                () -> fresh.modified("name"));
        isTrue(pseudoModified.getMessage().contains("only available on stored records"),
                pseudoModified.getMessage());
        ParityItem freshItem = env.of(ParityItem.class).newRecord(map("name", "I"));
        Throwable pseudoCommand = throwsOf(IllegalStateException.class,
                () -> freshItem.set(ParityItem.tag_ids, Command.link(tag1)));
        isTrue(pseudoCommand.getMessage().contains("does not support x2many commands"),
                pseudoCommand.getMessage());
        fresh.flushRecordset();
        fresh.invalidateRecordset();

        AccessControl fieldDeny = new AccessControl() {
            @Override public void checkModel(Env e, String model, String mode) { }
            @Override public void checkFields(Env e, String model, Collection<String> fields,
                                              String mode) {
                if ("parity.facade".equals(model) && fields.contains("secret"))
                    throw new AccessError(model, mode, e.uid, List.of("base.group_system"));
            }
            @Override public Set<String> visibleFields(Env e, String model) {
                return e.reg.model(model).fields.keySet();
            }
            @Override public void checkRecords(Env e, String model, Collection<Integer> ids,
                                               String mode) { }
            @Override public void checkCreate(Env e, String model, int newId) { }
            @Override public List<Object> ruleDomain(Env e, String model, String mode) {
                return List.of();
            }
        };
        Env fieldUser = new Env(mgr.current(), store, 2).withAcl(fieldDeny);
        Throwable deniedFieldCreate = throwsOf(AccessError.class,
                () -> fieldUser.of(ParityFacade.class).newRecord(map("secret", "x")));
        isTrue(deniedFieldCreate.getMessage().contains("not allowed to create parity.facade"),
                deniedFieldCreate.getMessage());
        ParityFacade hiddenField = fieldUser.of(ParityFacade.class).newRecord(map("name", "N"));
        isFalse(hiddenField.hasFieldAccess("secret", "read"));
        isTrue(hiddenField.hasFieldAccess("name", "read"));
        isTrue(hiddenField.hasFieldAccess("id", "read"));
        isTrue(hiddenField.hasFieldAccess("display_name", "read"));
        Throwable deniedFieldRead = throwsOf(AccessError.class,
                () -> hiddenField.get(ParityFacade.secret));
        isTrue(deniedFieldRead.getMessage().contains("not allowed to read parity.facade"),
                deniedFieldRead.getMessage());
        Throwable deniedFieldUpdate = throwsOf(AccessError.class,
                () -> hiddenField.update(map("secret", "x")));
        isTrue(deniedFieldUpdate.getMessage().contains("not allowed to create parity.facade"),
                deniedFieldUpdate.getMessage());
        Throwable deniedFieldCheck = throwsOf(AccessError.class,
                () -> hiddenField.checkFieldAccess(ParityFacade.secret, "read"));
        isTrue(deniedFieldCheck.getMessage().contains("not allowed to read parity.facade"),
                deniedFieldCheck.getMessage());
        Throwable badFieldOp = throwsOf(IllegalArgumentException.class,
                () -> hiddenField.hasFieldAccess("name", "delete"));
        isTrue(badFieldOp.getMessage().contains("invalid field access operation: delete"),
                badFieldOp.getMessage());
        Throwable missingField = throwsOf(IllegalArgumentException.class,
                () -> hiddenField.hasFieldAccess("missing", "read"));
        isTrue(missingField.getMessage().contains("unknown field parity.facade.missing"),
                missingField.getMessage());

        int f1 = env.create("parity.facade", map("name", "Facade", "tag", "x"));
        ParityFacade storedFacade = env.of(ParityFacade.class).browse(f1);
        isFalse(storedFacade.isNew());
        isTrue(storedFacade.hasFieldAccess(ParityFacade.name, "read"));
        storedFacade.checkFieldAccess(ParityFacade.name, "read");
        Throwable storedFieldDenied = throwsOf(AccessError.class,
                () -> fieldUser.of(ParityFacade.class).browse(f1)
                        .checkFieldAccess(ParityFacade.secret, "read"));
        isTrue(storedFieldDenied.getMessage().contains("not allowed to read parity.facade"),
                storedFieldDenied.getMessage());
        isFalse(fieldUser.of(ParityFacade.class).browse(f1)
                .hasFieldAccess(ParityFacade.secret, "read"));

        Env createDenied = new Env(mgr.current(), store, 2)
                .withAcl(aclDeny("parity.facade", "create", null));
        Throwable deniedNew = throwsOf(AccessError.class,
                () -> createDenied.of(ParityFacade.class).newRecord(map("name", "X")));
        isTrue(deniedNew.getMessage().contains("not allowed to create parity.facade"),
                deniedNew.getMessage());
        Env readDenied = new Env(mgr.current(), store, 2)
                .withAcl(aclDeny("parity.facade", "read", null));
        ParityFacade hiddenFresh = readDenied.of(ParityFacade.class).newRecord();
        isFalse(hiddenFresh.hasAccess("read"));
        Throwable deniedFreshRead = throwsOf(AccessError.class,
                () -> hiddenFresh.get(ParityFacade.name));
        isTrue(deniedFreshRead.getMessage().contains("not allowed to read parity.facade"),
                deniedFreshRead.getMessage());
        Throwable deniedFreshCheck = throwsOf(AccessError.class,
                () -> hiddenFresh.checkAccess("read"));
        isTrue(deniedFreshCheck.getMessage().contains("not allowed to read parity.facade"),
                deniedFreshCheck.getMessage());
        Throwable deniedFreshMeta = throwsOf(AccessError.class, hiddenFresh::getMetadata);
        isTrue(deniedFreshMeta.getMessage().contains("not allowed to read parity.facade"),
                deniedFreshMeta.getMessage());

        ParityPartner live = env.of(ParityPartner.class).browse(p1);
        isTrue(live.hasAccess("read"));
        isTrue(live.hasAccess("write"));
        live.checkAccess("read");
        Throwable badAccessMode = throwsOf(IllegalArgumentException.class,
                () -> live.hasAccess("delete"));
        isTrue(badAccessMode.getMessage().contains("invalid access mode: delete"),
                badAccessMode.getMessage());
        Env denyPartnerRead = new Env(mgr.current(), store, 2)
                .withAcl(aclDeny("parity.partner", "read", null));
        ParityPartner hiddenPartner = denyPartnerRead.of(ParityPartner.class).browse(p1);
        isFalse(hiddenPartner.hasAccess("read"));
        isTrue(hiddenPartner.hasAccess("write"));
        Throwable deniedCheck = throwsOf(AccessError.class,
                () -> hiddenPartner.checkAccess("read"));
        isTrue(deniedCheck.getMessage().contains("not allowed to read parity.partner"),
                deniedCheck.getMessage());
        Throwable deniedGet = throwsOf(AccessError.class,
                () -> hiddenPartner.get(ParityPartner.name));
        isTrue(deniedGet.getMessage().contains("not allowed to read parity.partner"),
                deniedGet.getMessage());
        isTrue(hiddenPartner.sudo().hasAccess("read"));
        eq(hiddenPartner.sudo().env().uid(), Env.SUPERUSER_ID);
        eq(hiddenPartner.sudo().ids(), List.of(p1));
        eq(hiddenPartner.sudo().get(ParityPartner.name), "Alpha");
        eq(hiddenPartner.env().uid(), 2);

        XmlIds.register(env, "model_api_parity.parity_partner_1", "parity.partner", p1, true);
        eq(env.ref("model_api_parity.parity_partner_1").resId(), p1);
        eq(env.refId("model_api_parity.parity_partner_1"), p1);
        Throwable missingRef = throwsOf(IllegalArgumentException.class,
                () -> env.ref("model_api_parity.missing_xmlid"));
        isTrue(missingRef.getMessage().contains("external ID not found"),
                missingRef.getMessage());
        List<Map<String, Object>> metadata = live.getMetadata();
        eq(metadata.size(), 1);
        eq(metadata.get(0).get("id"), p1);
        isTrue(metadata.get(0).containsKey("create_date"));
        isTrue(metadata.get(0).containsKey("create_uid"));
        isTrue(metadata.get(0).containsKey("write_date"));
        isTrue(metadata.get(0).containsKey("write_uid"));
        isNull(metadata.get(0).get("create_date"));
        eq(metadata.get(0).get("xmlid"), "model_api_parity.parity_partner_1");
        eq(metadata.get(0).get("noupdate"), true);
        eq(env.of(ParityPartner.class).browse(List.of()).getMetadata(), List.of());
        List<Map<String, Object>> bothMeta = env.getMetadata("parity.partner", List.of(p2, p1));
        eq(bothMeta.size(), 2);
        eq(bothMeta.get(0).get("id"), p2);
        isNull(bothMeta.get(0).get("xmlid"));
        eq(bothMeta.get(0).get("noupdate"), false);
        eq(bothMeta.get(1).get("xmlid"), "model_api_parity.parity_partner_1");
        Throwable hiddenMeta = throwsOf(AccessError.class,
                () -> denyPartnerRead.of(ParityPartner.class).browse(p1).getMetadata());
        isTrue(hiddenMeta.getMessage().contains("not allowed to read parity.partner"),
                hiddenMeta.getMessage());
        Throwable badMetaIds = throwsOf(IllegalArgumentException.class,
                () -> env.getMetadata("parity.partner", null));
        isTrue(badMetaIds.getMessage().contains("ids are required"), badMetaIds.getMessage());

        ParityInverse inv = env.of(ParityInverse.class).create(map("name", "a"));
        int invId = inv.id();
        eq(inv.get(ParityInverse.note), "note:a");
        Map<String, Object> invRow = new LinkedHashMap<>(env.store.get("parity.inverse", invId));
        invRow.put("name", "b");
        env.store.put("parity.inverse", invId, invRow);
        eq(inv.get(ParityInverse.note), "note:a");
        inv.invalidateRecordset();
        eq(inv.get(ParityInverse.name), "b");
        eq(inv.modified("name"), Set.of("name"));
        inv.flushRecordset();
        eq(inv.get(ParityInverse.note), "note:b");
        env.prefetch("parity.inverse", List.of(invId));

        Map<String, Object> invRow2 = new LinkedHashMap<>(env.store.get("parity.inverse", invId));
        invRow2.put("name", "c");
        env.store.put("parity.inverse", invId, invRow2);
        eq(inv.get(ParityInverse.name), "b");
        env.invalidateRecordset("parity.inverse", List.of(invId));
        eq(inv.get(ParityInverse.name), "c");
        eq(inv.modified("name"), Set.of("name"));
        env.flushModel("parity.inverse");
        eq(env.read("parity.inverse", invId, "note"), "note:c");
        env.prefetch("parity.inverse", List.of(invId));

        Map<String, Object> invRow3 = new LinkedHashMap<>(env.store.get("parity.inverse", invId));
        invRow3.put("name", "d");
        env.store.put("parity.inverse", invId, invRow3);
        eq(inv.get(ParityInverse.name), "c");
        env.invalidateModel("parity.inverse");
        eq(inv.get(ParityInverse.name), "d");
        eq(env.modified("parity.inverse", List.of(), List.of("name")), Set.of("name"));
        env.flushRecordset("parity.inverse", List.of());
        Throwable badModified = throwsOf(IllegalArgumentException.class,
                () -> env.modified("parity.inverse", List.of(invId), List.of("missing")));
        isTrue(badModified.getMessage().contains("unknown field parity.inverse.missing"),
                badModified.getMessage());
        Throwable badModifiedIds = throwsOf(IllegalArgumentException.class,
                () -> env.modified("parity.inverse", null, List.of("name")));
        isTrue(badModifiedIds.getMessage().contains("ids are required"),
                badModifiedIds.getMessage());
        Throwable deniedModified = throwsOf(AccessError.class,
                () -> denyPartnerRead.modified("parity.partner", List.of(p1), List.of("name")));
        isTrue(deniedModified.getMessage().contains("not allowed to read parity.partner"),
                deniedModified.getMessage());
        Throwable badFlush = throwsOf(IllegalArgumentException.class,
                () -> env.flushModel("parity.missing"));
        isTrue(badFlush.getMessage().contains("unknown model parity.missing"),
                badFlush.getMessage());

        int currency = BddSupport.resCurrency(env, "USD", "$");
        int compA = BddSupport.resCompany(env, "Company A", currency);
        int compB = BddSupport.resCompany(env, "Company B", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int uid = BddSupport.resUser(env, "rs007", "RS007 User", compA, List.of(group));
        env.write("res.users", List.of(uid), map("company_ids", List.of(compA, compB),
                "lang", "fr_FR", "tz", "Europe/Paris"));
        Env userEnv = new Env(mgr.current(), store, uid);
        eq(userEnv.lang(), "fr_FR");
        eq(userEnv.tz(), "Europe/Paris");
        eq(userEnv.withContext(map("lang", "de_DE")).lang(), "de_DE");
        eq(userEnv.withContext(map("tz", "UTC")).tz(), "UTC");
        Env anon = new Env(mgr.current(), store, 9999);
        eq(anon.lang(), "en_US");
        eq(anon.tz(), "UTC");
        eq(userEnv.company(), compA);
        eq(userEnv.companies(), List.of(compA, compB));
        eq(userEnv.withContext(map("allowed_company_ids", List.of(compB))).company(), compB);
        eq(userEnv.withContext(map("allowed_company_ids", List.of(compB))).companies(),
                List.of(compB));
        eq(anon.company(), 1);
        eq(anon.companies(), List.of(1));
        eq(env.withContext(map("allowed_company_ids", List.of(compB))).company(), compB);
        eq(env.withContext(map("allowed_company_ids", List.of(compB))).companies(),
                List.of(compB));

        ParityPartner userRec = userEnv.of(ParityPartner.class).browse(p1);
        ParityPartner ctxRec = userRec.withContext(map("lang", "de_DE"));
        eq(ctxRec.env().uid(), uid);
        eq(ctxRec.env().lang(), "de_DE");
        eq(ctxRec.ids(), List.of(p1));
        isTrue(ctxRec.env().reg == mgr.current());
        isTrue(ctxRec.env().store == store);
        eq(userRec.withUser(3).env().uid(), 3);
        eq(userRec.withUser(3).ids(), List.of(p1));
        eq(userRec.withCompany(compB).env().company(), compB);
        eq(userRec.withCompany(compB).env().companies(), List.of(compB));
        eq(userRec.withCompany(List.of(compA, compB)).env().companies(), List.of(compA, compB));
        Throwable badCompanyId = throwsOf(IllegalArgumentException.class,
                () -> userRec.withCompany(0));
        isTrue(badCompanyId.getMessage().contains("company id must be positive"),
                badCompanyId.getMessage());
        Throwable emptyCompanies = throwsOf(IllegalArgumentException.class,
                () -> userRec.withCompany(List.of()));
        isTrue(emptyCompanies.getMessage().contains("company ids are required"),
                emptyCompanies.getMessage());
        Throwable dupCompanies = throwsOf(IllegalArgumentException.class,
                () -> userRec.withCompany(List.of(compA, compA)));
        isTrue(dupCompanies.getMessage().contains("duplicate company id"),
                dupCompanies.getMessage());
        Env sameGen = new Env(mgr.current(), store, 3);
        ParityPartner switchedEnv = userRec.withEnv(sameGen);
        eq(switchedEnv.env(), sameGen);
        eq(switchedEnv.env().uid(), 3);
        eq(switchedEnv.ids(), List.of(p1));
        Throwable foreignStore = throwsOf(IllegalArgumentException.class,
                () -> userRec.withEnv(new Env(mgr.current(), new MemoryStore(), 3)));
        isTrue(foreignStore.getMessage().contains("withEnv requires the same Registry generation and store"),
                foreignStore.getMessage());
        RegistryManager otherMgr = RegistryPresets.withResModels(WorkerDefs.defs());
        Throwable foreignReg = throwsOf(IllegalArgumentException.class,
                () -> userRec.withEnv(new Env(otherMgr.current(), store, 3)));
        isTrue(foreignReg.getMessage().contains("withEnv requires the same Registry generation and store"),
                foreignReg.getMessage());
        Throwable nullEnv = throwsOf(IllegalArgumentException.class,
                () -> userRec.withEnv(null));
        isTrue(nullEnv.getMessage().contains("env is required"), nullEnv.getMessage());
        ParityFacade switchedPseudo = fresh.withContext(map("lang", "de_DE"));
        isTrue(switchedPseudo.isNew());
        eq(switchedPseudo.get(ParityFacade.name), "Changed");
        eq(switchedPseudo.withEnv(sameGen).get(ParityFacade.tag), "u");
        isTrue(switchedPseudo.sudo().isNew());
        eq(switchedPseudo.sudo().get(ParityFacade.name), "Changed");

        int groupSys = BddSupport.resGroup(env, "System", null);
        int groupErp = BddSupport.resGroup(env, "ERP Manager", null);
        XmlIds.register(env, "base.group_system", ResDefs.RES_GROUPS, groupSys, false);
        XmlIds.register(env, "base.group_erp_manager", ResDefs.RES_GROUPS, groupErp, false);
        int sysUser = BddSupport.resUser(env, "rs007sys", "Sys", compA, List.of(groupSys));
        int erpUser = BddSupport.resUser(env, "rs007erp", "Erp", compA, List.of(groupErp));
        Env sysEnv = new Env(mgr.current(), store, sysUser);
        Env erpEnv = new Env(mgr.current(), store, erpUser);
        isTrue(env.isSuperuser());
        isTrue(env.isSystem());
        isTrue(env.isAdmin());
        isTrue(env.hasGroup("base.group_system"));
        isTrue(env.hasGroup("base.group_erp_manager"));
        isFalse(env.hasGroup("base.group_missing"));
        isFalse(env.hasGroup(""));
        isTrue(sysEnv.isSystem());
        isFalse(sysEnv.isAdmin());
        isFalse(sysEnv.isSuperuser());
        isTrue(sysEnv.hasGroup("base.group_system"));
        isFalse(sysEnv.hasGroup("base.group_erp_manager"));
        isTrue(erpEnv.isAdmin());
        isFalse(erpEnv.isSystem());
        isTrue(erpEnv.hasGroup("base.group_erp_manager"));
        isFalse(erpEnv.hasGroup("base.group_system"));
        isTrue(env.hasGroup(sysUser, "base.group_system"));
        isFalse(env.hasGroup(sysUser, "base.group_erp_manager"));

        ResUsersModel users = env.of(ResUsersModel.class).browse(sysUser);
        isTrue(users.hasGroup("base.group_system"));
        isFalse(users.hasGroup("base.group_erp_manager"));
        isFalse(users.hasGroup("base.group_missing"));
        Throwable notUsers = throwsOf(IllegalArgumentException.class,
                () -> env.of(ParityPartner.class).browse(p1).hasGroup("base.group_system"));
        isTrue(notUsers.getMessage().contains("hasGroup is only available on res.users records"),
                notUsers.getMessage());
        Throwable blankGroup = throwsOf(IllegalArgumentException.class,
                () -> users.hasGroup(" "));
        isTrue(blankGroup.getMessage().contains("group xmlid is required"),
                blankGroup.getMessage());
        ResUsersModel freshUser = env.of(ResUsersModel.class).newRecord(map("login", "fresh"));
        Throwable pseudoGroup = throwsOf(IllegalStateException.class,
                () -> freshUser.hasGroup("base.group_system"));
        isTrue(pseudoGroup.getMessage().contains("new record has no stored user id"),
                pseudoGroup.getMessage());

        Throwable noCursor = throwsOf(IllegalStateException.class,
                () -> env.executeQuery("SELECT 1"));
        isTrue(noCursor.getMessage().contains("execute_query requires a SQL store cursor"),
                noCursor.getMessage());
        Throwable blankSql = throwsOf(IllegalArgumentException.class,
                () -> env.executeQuery(""));
        isTrue(blankSql.getMessage().contains("SQL statement is required"),
                blankSql.getMessage());
        withJdbc("parity-rs007", jdbc -> {
            eq(jdbc.executeQuery("SELECT 1"), List.of(List.of("1")));
            eq(jdbc.executeQuery("SELECT 1", List.of()), List.of(List.of("1")));
            Throwable stacked = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.executeQuery("SELECT 1; SELECT 2"));
            isTrue(stacked.getMessage().contains("only a single plain SQL statement"),
                    stacked.getMessage());
            Throwable verb = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.executeQuery("DROP TABLE x"));
            isTrue(verb.getMessage().contains("unsupported SQL statement"),
                    verb.getMessage());
            Throwable params = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.executeQuery("SELECT ?"));
            isTrue(params.getMessage().contains("parameter count mismatch"),
                    params.getMessage());
            Throwable failed = throwsOf(IllegalStateException.class,
                    () -> jdbc.executeQuery("SELECT 2"));
            isTrue(failed.getMessage().contains("execute_query failed"),
                    failed.getMessage());
        });
    }

    @Test("Given models declaring @depends_context computes, @ondelete guards with at_uninstall flags, @Private and @Readonly methods and invalid decorator declarations; when computes are read under changing contexts, unlink guards run on unlink and module uninstall, and private or readonly methods are called through Java and RPC; then context-key changes recompute non-stored values, guards block unlink and honor at_uninstall, private methods reject RPC, readonly RPC writes fail, and invalid declarations fail before publication")
    public void meth003MethodDecorators() throws Exception {
        modules.install("model_api_parity");
        Env base = env();

        int cid = base.create("parity.context", map("name", "Ctx"));
        eq(base.read("parity.context", cid, "greeting"), "greet:default@default");
        eq(base.of(ParityContext.class).browse(cid).get(ParityContext.greeting),
                "greet:default@default");
        eq(base.withContext(map("lang", "fr_FR")).read("parity.context", cid, "greeting"),
                "greet:fr_FR@default");
        Env paris = base.withContext(map("lang", "fr_FR")).withContext(map("tz", "Europe/Paris"));
        eq(paris.read("parity.context", cid, "greeting"), "greet:fr_FR@Europe/Paris");
        eq(paris.of(ParityContext.class).browse(cid).get(ParityContext.greeting),
                "greet:fr_FR@Europe/Paris");
        eq(base.withContext(map("tz", "UTC")).read("parity.context", cid, "greeting"),
                "greet:default@UTC");
        eq(base.read("parity.context", cid, "greeting"), "greet:default@default");

        Map<String, Object> ctxSchema = ModelApiSchema.schema(mgr.current(), "parity.context");
        eq(ctxSchema.get("depends_context_methods"),
                map("_compute_greeting", List.of("lang", "tz")));
        eq(asMeta(asMeta(ctxSchema.get("fields")).get("greeting")).get("depends_context"),
                List.of("lang", "tz"));
        Map<String, Object> ctxIntro = asMeta(asMeta(
                ModelIntrospector.models(mgr).get("models")).get("parity.context"));
        eq(ctxIntro.get("depends_context_methods"),
                map("_compute_greeting", List.of("lang", "tz")));
        eq(asMeta(ModelIntrospector.fieldsGet(mgr.current(), "parity.context")
                .get("greeting")).get("depends_context"), List.of("lang", "tz"));

        int mid = base.create("parity.method", map("name", "Alpha"));
        ParityMethod rec = base.of(ParityMethod.class).browse(mid);
        eq(rec.call("secret_note"), "secret:Alpha");
        eq(rec.call("public_note"), "public:secret:Alpha");
        eq(base.invoke("parity.method", List.of(mid), "secret_note"), "secret:Alpha");
        eq(base.invoke("parity.method", List.of(), "secret_model"),
                "model-secret:" + base.uid());
        eq(base.invoke("parity.method", List.of(mid), "safe_note"), "safe:Alpha");

        Map<String, Object> methodSchema = ModelApiSchema.schema(mgr.current(), "parity.method");
        eq(new java.util.HashSet<>((List<?>) methodSchema.get("private_methods")),
                Set.of("secret_note", "secret_model"));
        eq(new java.util.HashSet<>((List<?>) methodSchema.get("readonly_methods")),
                Set.of("safe_note", "write_note", "readonly_model"));
        Map<String, Object> methodsMeta = asMeta(methodSchema.get("methods"));
        eq(asMeta(methodsMeta.get("secret_note")).get("private"), true);
        eq(asMeta(methodsMeta.get("secret_model")).get("private"), true);
        eq(asMeta(methodsMeta.get("safe_note")).get("readonly"), true);
        eq(asMeta(methodsMeta.get("write_note")).get("readonly"), true);
        eq(asMeta(methodsMeta.get("readonly_model")).get("readonly"), true);
        isNull(asMeta(methodsMeta.get("public_note")).get("private"));
        Map<String, Object> methodIntro = asMeta(asMeta(
                ModelIntrospector.models(mgr).get("models")).get("parity.method"));
        eq(new java.util.HashSet<>((List<?>) methodIntro.get("private_methods")),
                Set.of("secret_note", "secret_model"));
        eq(new java.util.HashSet<>((List<?>) methodIntro.get("readonly_methods")),
                Set.of("safe_note", "write_note", "readonly_model"));

        Throwable privateRpc = throwsOf(IllegalArgumentException.class,
                () -> rpc(1, "parity.method", "secret_note", List.of(List.of(mid)), Map.of()));
        isTrue(privateRpc.getMessage().contains(
                "parity.method.secret_note is private and cannot be called via RPC"),
                privateRpc.getMessage());
        Throwable privateModelRpc = throwsOf(IllegalArgumentException.class,
                () -> rpc(1, "parity.method", "secret_model", List.of(), Map.of()));
        isTrue(privateModelRpc.getMessage().contains(
                "parity.method.secret_model is private and cannot be called via RPC"),
                privateModelRpc.getMessage());
        eq(rpc(1, "parity.method", "public_note", List.of(List.of(mid)), Map.of()),
                "public:secret:Alpha");
        eq(rpc(1, "parity.method", "safe_note", List.of(List.of(mid)), Map.of()), "safe:Alpha");
        Throwable readonlyWrite = throwsOf(IllegalArgumentException.class,
                () -> rpc(1, "parity.method", "write_note",
                        List.of(List.of(mid), "Changed"), Map.of()));
        isTrue(readonlyWrite.getMessage().contains("read-only call cannot write records"),
                readonlyWrite.getMessage());
        eq(base.read("parity.method", mid, "name"), "Alpha");
        Throwable readonlyCreate = throwsOf(IllegalArgumentException.class,
                () -> rpc(1, "parity.method", "readonly_model", List.of(), Map.of()));
        isTrue(readonlyCreate.getMessage().contains("read-only call cannot create records"),
                readonlyCreate.getMessage());

        Env ro = base.readOnly();
        isTrue(ro.isReadOnly());
        isFalse(base.isReadOnly());
        eq(ro.read("parity.method", mid, "name"), "Alpha");
        isTrue(ro.sudo().isReadOnly());
        isTrue(ro.withContext(map("lang", "fr_FR")).isReadOnly());
        isTrue(ro.withUser(2).isReadOnly());
        Throwable roCreate = throwsOf(IllegalStateException.class,
                () -> ro.create("parity.method", map("name", "Ro")));
        isTrue(roCreate.getMessage().contains("read-only call cannot create records"),
                roCreate.getMessage());
        Throwable roWrite = throwsOf(IllegalStateException.class,
                () -> ro.write("parity.method", List.of(mid), map("name", "Ro")));
        isTrue(roWrite.getMessage().contains("read-only call cannot write records"),
                roWrite.getMessage());
        Throwable roUnlink = throwsOf(IllegalStateException.class,
                () -> ro.unlink("parity.method", List.of(mid)));
        isTrue(roUnlink.getMessage().contains("read-only call cannot unlink records"),
                roUnlink.getMessage());
        Throwable roCopy = throwsOf(IllegalStateException.class,
                () -> ro.copy("parity.method", List.of(mid), Map.of()));
        isTrue(roCopy.getMessage().contains("read-only call cannot copy records"),
                roCopy.getMessage());
        Throwable roMulti = throwsOf(IllegalStateException.class,
                () -> ro.createMulti("parity.method", List.of(map("name", "Ro"))));
        isTrue(roMulti.getMessage().contains("read-only call cannot create records"),
                roMulti.getMessage());
        Throwable roSudo = throwsOf(IllegalStateException.class,
                () -> ro.sudo().write("parity.method", List.of(mid), map("name", "Ro")));
        isTrue(roSudo.getMessage().contains("read-only call cannot write records"),
                roSudo.getMessage());

        withJdbc("parity-meth003", jdbc -> {
            eq(jdbc.readOnly().executeQuery("SELECT 1"), List.of(List.of("1")));
            Throwable sql = throwsOf(IllegalStateException.class,
                    () -> jdbc.readOnly().executeQuery("UPDATE parity_meth SET name = 'x'"));
            isTrue(sql.getMessage().contains(
                    "read-only call cannot execute non-read SQL statement"), sql.getMessage());
            eq(jdbc.executeQuery("SELECT 1"), List.of(List.of("1")));
        });

        modules.install("model_api_meth_demo");
        ParityMeth.guardCalls = 0;
        ParityMeth.uninstallGuardCalls = 0;
        Env demo = env();
        int lockedId = demo.create("parity.meth", map("name", "locked"));
        int blockingId = demo.create("parity.meth", map("name", "blocking"));
        int plainId = demo.create("parity.meth", map("name", "plain"));

        Throwable locked = throwsOf(IllegalArgumentException.class,
                () -> demo.unlink("parity.meth", List.of(lockedId)));
        isTrue(locked.getMessage().contains("cannot unlink locked " + lockedId),
                locked.getMessage());
        isTrue(ParityMeth.guardCalls >= 1);
        eq(demo.search("parity.meth", List.of(leaf("name", "=", "locked"))),
                List.of(lockedId));
        Throwable blocking = throwsOf(IllegalArgumentException.class,
                () -> demo.unlink("parity.meth", List.of(blockingId)));
        isTrue(blocking.getMessage().contains("cannot unlink blocking " + blockingId),
                blocking.getMessage());
        eq(demo.search("parity.meth", List.of(leaf("name", "=", "blocking"))),
                List.of(blockingId));
        int callsBefore = ParityMeth.guardCalls;
        int uninstallBefore = ParityMeth.uninstallGuardCalls;
        demo.unlink("parity.meth", List.of(plainId));
        isTrue(ParityMeth.guardCalls > callsBefore);
        isTrue(ParityMeth.uninstallGuardCalls > uninstallBefore);
        eq(demo.search("parity.meth", List.of(leaf("name", "=", "plain"))), List.of());

        Map<String, Object> methSchema = ModelApiSchema.schema(mgr.current(), "parity.meth");
        eq(methSchema.get("ondelete_methods"),
                map("_unlink_except_locked", false, "_unlink_if_blocking", true));
        Map<String, Object> methMethods = asMeta(methSchema.get("methods"));
        eq(asMeta(methMethods.get("_unlink_except_locked")).get("at_uninstall"), false);
        eq(asMeta(methMethods.get("_unlink_if_blocking")).get("at_uninstall"), true);

        int guardBeforeUninstall = ParityMeth.guardCalls;
        int uninstallGuardBefore = ParityMeth.uninstallGuardCalls;
        Throwable uninstallBlocked = throwsOf(IllegalStateException.class,
                () -> modules.uninstall("model_api_meth_demo"));
        isTrue(uninstallBlocked.getMessage().contains("cannot unlink blocking " + blockingId),
                uninstallBlocked.getMessage());
        isTrue(modules.installed().contains("model_api_meth_demo"));
        eq(ParityMeth.guardCalls, guardBeforeUninstall);
        isTrue(ParityMeth.uninstallGuardCalls > uninstallGuardBefore);

        demo.write("parity.meth", List.of(blockingId), map("name", "safe"));
        int callsBeforeSuccess = ParityMeth.guardCalls;
        int uninstallCallsBeforeSuccess = ParityMeth.uninstallGuardCalls;
        modules.uninstall("model_api_meth_demo");
        isFalse(modules.installed().contains("model_api_meth_demo"));
        isNull(mgr.current().model("parity.meth"));
        eq(store.ids("parity.meth"), List.of());
        eq(ParityMeth.guardCalls, callsBeforeSuccess);
        isTrue(ParityMeth.uninstallGuardCalls > uninstallCallsBeforeSuccess);

        assertCompileFails(PrivateDependsContextModel.class,
                "depends_context method must be public");
        assertCompileFails(StaticDependsContextModel.class,
                "depends_context method must be a public instance method");
        assertCompileFails(ArgsDependsContextModel.class,
                "depends_context method must take no parameters");
        assertCompileFails(EmptyDependsContextKeysModel.class,
                "depends_context must list at least one key");
        assertCompileFails(BadDependsContextKeyModel.class, "invalid depends_context key");
        assertCompileFails(DuplicateDependsContextKeyModel.class,
                "duplicate depends_context key");
        assertCompileFails(CrudDependsContextModel.class,
                "depends_context method must not override a CRUD method");
        assertCompileFails(PrivateOndeleteModel.class, "ondelete method must be public");
        assertCompileFails(StaticOndeleteModel.class,
                "ondelete method must be a public instance method");
        assertCompileFails(ArgsOndeleteModel.class, "ondelete method must take no parameters");
        assertCompileFails(BadOndeleteNameModel.class, "invalid ondelete guard method");
        assertCompileFails(NonPublicPrivateModel.class, "private method must be public");
        assertCompileFails(NonPublicReadonlyModel.class, "readonly method must be public");
        assertCompileFails(ReadonlyWriteCrudModel.class,
                "readonly method cannot override a write operation");

        Throwable badCtxName = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_ctx_name")
                        .contextDepends("Bad", "lang"));
        isTrue(badCtxName.getMessage().contains("invalid depends_context method name"),
                badCtxName.getMessage());
        Throwable emptyCtxKeys = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_ctx_empty")
                        .contextDepends("_comp"));
        isTrue(emptyCtxKeys.getMessage().contains(
                "depends_context must list at least one key"), emptyCtxKeys.getMessage());
        Throwable badCtxKey = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_ctx_key")
                        .contextDepends("_comp", "bad-key"));
        isTrue(badCtxKey.getMessage().contains("invalid depends_context key"),
                badCtxKey.getMessage());
        Throwable dupCtxKey = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_ctx_dup")
                        .contextDepends("_comp", "lang", "lang"));
        isTrue(dupCtxKey.getMessage().contains("duplicate depends_context key"),
                dupCtxKey.getMessage());
        Throwable badPrivateName = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_private_name")
                        .privateMethod("Bad"));
        isTrue(badPrivateName.getMessage().contains("invalid private method name"),
                badPrivateName.getMessage());
        Throwable badReadonlyName = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_readonly_name")
                        .readonlyMethod("Bad"));
        isTrue(badReadonlyName.getMessage().contains("invalid readonly method name"),
                badReadonlyName.getMessage());
        Throwable badGuardName = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_guard_name")
                        .ondeleteMethod("not_a_guard", true));
        isTrue(badGuardName.getMessage().contains("invalid ondelete guard method"),
                badGuardName.getMessage());
        Throwable guardConflict = throwsOf(IllegalArgumentException.class,
                () -> ModelDef.define("model_api_check", "parity.bad_guard_conflict")
                        .ondeleteMethod("_unlink_if_x", true)
                        .ondeleteMethod("_unlink_if_x", false));
        isTrue(guardConflict.getMessage().contains("conflicting at_uninstall"),
                guardConflict.getMessage());

        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_ctx_missing")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .contextDepends("_missing", "lang").build(),
                "depends_context method not found");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_ctx_notcompute")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .method("_plain", (c, a) -> null, MethodKind.RECORD)
                .contextDepends("_plain", "lang").build(),
                "depends_context method is not a compute method");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_ctx_stored")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("label", FieldType.CHAR).computeMethod("_comp").build())
                .method("_comp", (c, a) -> "x", MethodKind.RECORD)
                .contextDepends("_comp", "lang").build(),
                "depends_context requires a non-stored compute");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_ctx_model")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("label", FieldType.CHAR)
                        .computeMethod("_comp").store(false).build())
                .method("_comp", (c, a) -> "x", MethodKind.MODEL)
                .contextDepends("_comp", "lang").build(),
                "depends_context method must be a public instance method");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_private_missing")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .privateMethod("_missing").build(), "private method not found");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_readonly_missing")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .readonlyMethod("_missing").build(), "readonly method not found");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_readonly_write")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .method("write", (c, a) -> null, MethodKind.RECORD)
                .readonlyMethod("write").build(),
                "readonly method cannot override a write operation");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_guard_missing")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .ondeleteMethod("_unlink_if_missing", true).build(),
                "ondelete method not found");
        assertActivationFails(ModelDef.define("model_api_check", "parity.bad_guard_model")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .method("_unlink_if_x", (c, a) -> null, MethodKind.MODEL)
                .ondeleteMethod("_unlink_if_x", true).build(),
                "ondelete guard must be a public instance method");

        ModelDef decorDef = ModelDef.define("model_api_check", "parity.codec_decor")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("label", FieldType.CHAR)
                        .computeMethod("_comp").store(false).build())
                .method("_comp", (c, a) -> "x", MethodKind.RECORD)
                .method("_unlink_if_guard", (c, a) -> null, MethodKind.RECORD)
                .method("secret", (c, a) -> null, MethodKind.RECORD)
                .method("safe", (c, a) -> null, MethodKind.RECORD)
                .contextDepends("_comp", "lang", "tz")
                .ondeleteMethod("_unlink_if_guard", true)
                .privateMethod("secret")
                .readonlyMethod("safe")
                .build();
        new RegistryManager(List.of(decorDef));
        ModelDef decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(decorDef))).get(0);
        eq(decoded.contextDepends.get("_comp"), List.of("lang", "tz"));
        eq(decoded.ondeleteMethods, map("_unlink_if_guard", true));
        eq(decoded.privateMethods, List.of("secret"));
        eq(decoded.readonlyMethods, List.of("safe"));
    }

    @Test("Given models declaring _log_access true and false, including an additive extension enabling it, plus required, computed and audit-field declarations; when records are created, written, copied and read through Java and RPC by regular and superuser environments; then enabled models expose readonly create_uid, write_uid, create_date and write_date fields, stamp acting uid and time on create and write, reject caller audit writes unless sudo or system, expose audit metadata, and leave disabled models and existing required, computed and constraint behavior unchanged")
    public void decl004LogAccessAuditFields() throws Exception {
        modules.install("model_api_parity");
        Env base = env();

        jodoo.core.meta.Model audit = mgr.current().model("parity.audit");
        isTrue(audit.logAccess);
        for (String field : List.of("create_uid", "write_uid", "create_date", "write_date")) {
            FieldDef def = audit.fields.get(field);
            notNull(def);
            isTrue(def.readonly);
            isTrue(def.store);
        }
        eq(audit.fields.get("create_uid").type, FieldType.INTEGER);
        eq(audit.fields.get("write_uid").type, FieldType.INTEGER);
        eq(audit.fields.get("create_date").type, FieldType.DATETIME);
        eq(audit.fields.get("write_date").type, FieldType.DATETIME);

        jodoo.core.meta.Model plain = mgr.current().model("parity.partner");
        isFalse(plain.logAccess);
        isNull(plain.fields.get("create_uid"));
        isNull(plain.fields.get("write_date"));
        Map<String, Object> plainFields = base.fieldsGet("parity.partner", List.of());
        isFalse(plainFields.containsKey("create_uid"));
        isFalse(plainFields.containsKey("write_date"));

        int id = base.create("parity.audit", map("name", "Alpha", "code", "C1", "amount", 5));
        eq(base.read("parity.audit", id, "create_uid"), 1);
        eq(base.read("parity.audit", id, "write_uid"), 1);
        String created = String.valueOf(base.read("parity.audit", id, "create_date"));
        String written = String.valueOf(base.read("parity.audit", id, "write_date"));
        Instant.parse(created);
        Instant.parse(written);
        eq(base.read("parity.audit", id, "label"), "Alpha:5");
        List<Map<String, Object>> meta = base.getMetadata("parity.audit", List.of(id));
        eq(meta.get(0).get("create_uid"), 1);
        eq(meta.get(0).get("write_uid"), 1);
        eq(meta.get(0).get("create_date"), created);
        eq(meta.get(0).get("write_date"), written);

        int count = base.searchCount("parity.audit", Query.of());
        Throwable missingRequired = throwsOf(IllegalArgumentException.class,
                () -> base.create("parity.audit", map("name", "NoCode")));
        isTrue(missingRequired.getMessage().contains("missing required field parity.audit.code"),
                missingRequired.getMessage());
        eq(base.searchCount("parity.audit", Query.of()), count);

        Env user = new Env(mgr.current(), store, 2);
        Throwable callerCreate = throwsOf(IllegalArgumentException.class,
                () -> user.create("parity.audit", map("name", "Denied", "code", "C2",
                        "create_uid", 9)));
        isTrue(callerCreate.getMessage().contains("parity.audit.create_uid is readonly"),
                callerCreate.getMessage());
        eq(base.searchCount("parity.audit", Query.of()), count);
        int userId = user.create("parity.audit", map("name", "User", "code", "C3", "amount", 2));
        eq(base.read("parity.audit", userId, "create_uid"), 2);
        eq(base.read("parity.audit", userId, "write_uid"), 2);
        String userCreateDate = String.valueOf(base.read("parity.audit", userId, "create_date"));
        Instant.parse(userCreateDate);

        base.write("parity.audit", List.of(userId), map("write_date", "2020-01-01T00:00:00Z"));
        user.write("parity.audit", List.of(userId), map("name", "User2"));
        eq(base.read("parity.audit", userId, "name"), "User2");
        eq(base.read("parity.audit", userId, "create_uid"), 2);
        eq(base.read("parity.audit", userId, "write_uid"), 2);
        eq(base.read("parity.audit", userId, "create_date"), userCreateDate);
        String userWriteDate = String.valueOf(base.read("parity.audit", userId, "write_date"));
        isFalse("2020-01-01T00:00:00Z".equals(userWriteDate));
        Instant.parse(userWriteDate);

        for (String field : List.of("create_uid", "write_uid", "create_date", "write_date")) {
            Object value = field.endsWith("uid") ? 9 : "2020-01-01T00:00:00Z";
            Throwable denied = throwsOf(IllegalArgumentException.class,
                    () -> user.write("parity.audit", List.of(userId), map(field, value)));
            isTrue(denied.getMessage().contains("parity.audit." + field + " is readonly"),
                    denied.getMessage());
        }
        eq(base.read("parity.audit", userId, "name"), "User2");
        eq(base.read("parity.audit", userId, "write_date"), userWriteDate);

        int sysId = base.create("parity.audit", map("name", "System", "code", "C4",
                "create_uid", 7, "create_date", "2020-01-01T00:00:00Z",
                "write_uid", 8, "write_date", "2020-01-02T00:00:00Z"));
        eq(base.read("parity.audit", sysId, "create_uid"), 7);
        eq(base.read("parity.audit", sysId, "create_date"), "2020-01-01T00:00:00Z");
        eq(base.read("parity.audit", sysId, "write_uid"), 8);
        eq(base.read("parity.audit", sysId, "write_date"), "2020-01-02T00:00:00Z");
        base.write("parity.audit", List.of(sysId), map("write_uid", 9,
                "write_date", "2020-01-03T00:00:00Z"));
        eq(base.read("parity.audit", sysId, "write_uid"), 9);
        eq(base.read("parity.audit", sysId, "write_date"), "2020-01-03T00:00:00Z");
        base.write("parity.audit", List.of(sysId), map("name", "System2"));
        eq(base.read("parity.audit", sysId, "write_uid"), 1);
        isFalse("2020-01-03T00:00:00Z".equals(base.read("parity.audit", sysId, "write_date")));
        eq(base.read("parity.audit", sysId, "create_uid"), 7);
        eq(base.read("parity.audit", sysId, "create_date"), "2020-01-01T00:00:00Z");

        List<Integer> copied = user.copy("parity.audit", List.of(sysId), map("code", "C5"));
        eq(copied.size(), 1);
        int copyId = copied.get(0);
        isTrue(copyId != sysId);
        eq(base.read("parity.audit", copyId, "create_uid"), 2);
        eq(base.read("parity.audit", copyId, "write_uid"), 2);
        isFalse("2020-01-01T00:00:00Z".equals(base.read("parity.audit", copyId, "create_date")));
        eq(base.read("parity.audit", copyId, "code"), "C5");
        eq(base.read("parity.audit", copyId, "name"), "System2");

        RpcServer allowAll = rpcServer(aclDeny(null, null, null));
        Object rpcCreated = rpcWith(allowAll, 2, "parity.audit", "create",
                List.of(map("name", "Rpc", "code", "C6")), Map.of());
        int rpcId = ((Number) rpcCreated).intValue();
        eq(base.read("parity.audit", rpcId, "create_uid"), 2);
        eq(base.read("parity.audit", rpcId, "write_uid"), 2);
        Throwable rpcAuditWrite = throwsOf(IllegalArgumentException.class,
                () -> rpcWith(allowAll, 2, "parity.audit", "write",
                        List.of(List.of(rpcId), map("write_date", "2020-01-01T00:00:00Z")),
                        Map.of()));
        isTrue(rpcAuditWrite.getMessage().contains("parity.audit.write_date is readonly"),
                rpcAuditWrite.getMessage());
        rpcWith(allowAll, 1, "parity.audit", "write",
                List.of(List.of(rpcId), map("write_uid", 5)), Map.of());
        eq(base.read("parity.audit", rpcId, "write_uid"), 5);
        Map<String, Object> rpcFields = asMeta(
                rpc(1, "parity.audit", "fields_get", List.of(), Map.of()));
        for (String field : List.of("create_uid", "write_uid", "create_date", "write_date")) {
            isTrue(rpcFields.containsKey(field));
            eq(asMeta(rpcFields.get(field)).get("readonly"), true);
        }

        Map<String, Object> envFields = base.fieldsGet("parity.audit", List.of());
        for (String field : List.of("create_uid", "write_uid", "create_date", "write_date")) {
            isTrue(envFields.containsKey(field));
            eq(asMeta(envFields.get(field)).get("readonly"), true);
        }
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "parity.audit");
        eq(schema.get("log_access"), true);
        Map<String, Object> schemaFields = asMeta(schema.get("fields"));
        for (String field : List.of("create_uid", "write_uid", "create_date", "write_date")) {
            isTrue(schemaFields.containsKey(field));
            eq(asMeta(schemaFields.get(field)).get("readonly"), true);
        }
        Map<String, Object> introspected = asMeta(asMeta(
                ModelIntrospector.models(mgr).get("models")).get("parity.audit"));
        eq(introspected.get("log_access"), true);
        eq(asMeta(asMeta(introspected.get("fields")).get("create_date")).get("readonly"), true);

        ModelDef auditDef = ModelDef.define("model_api_check", "parity.audit_dyn")
                .logAccess(true)
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        jodoo.core.meta.Model dyn = new RegistryManager(List.of(auditDef))
                .current().model("parity.audit_dyn");
        isTrue(dyn.logAccess);
        isTrue(dyn.fields.containsKey("create_uid"));
        isTrue(dyn.fields.containsKey("write_date"));
        ModelDef decoded = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(auditDef))).get(0);
        isTrue(decoded.logAccess);
        jodoo.core.meta.Model decodedDyn = new RegistryManager(List.of(decoded))
                .current().model("parity.audit_dyn");
        isTrue(decodedDyn.fields.containsKey("create_uid"));
        isTrue(decodedDyn.fields.containsKey("write_date"));
        ModelDef plainDef = ModelDef.define("model_api_check", "parity.noaudit_dyn")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        jodoo.core.meta.Model plainDyn = new RegistryManager(List.of(plainDef))
                .current().model("parity.noaudit_dyn");
        isFalse(plainDyn.logAccess);
        isFalse(plainDyn.fields.containsKey("create_uid"));

        ModelDef baseAudit = ModelDef.define("model_api_check", "parity.audit_base")
                .logAccess(true)
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        ModelDef extAudit = ModelDef.extendFor("model_api_check", "parity.audit_base")
                .field(FieldDef.of("note", FieldType.CHAR).build())
                .build();
        jodoo.core.meta.Model composed = new RegistryManager(List.of(baseAudit, extAudit))
                .current().model("parity.audit_base");
        isTrue(composed.logAccess);
        isTrue(composed.fields.containsKey("create_uid"));
        isTrue(composed.fields.containsKey("note"));

        eq(modules.install("model_api_parity_ext"), List.of("model_api_parity_ext"));
        jodoo.core.meta.Model extended = mgr.current().model("parity.extendable");
        isTrue(extended.logAccess);
        isTrue(extended.fields.containsKey("create_uid"));
        isTrue(extended.fields.containsKey("write_date"));
        modules.uninstall("model_api_parity_ext");
        jodoo.core.meta.Model reverted = mgr.current().model("parity.extendable");
        isFalse(reverted.logAccess);
        isFalse(reverted.fields.containsKey("create_uid"));
        isFalse(reverted.fields.containsKey("write_date"));
    }

    @Test("Given models declaring single-field, composite, computed-field and extension-level _sql_constraints plus nullable fields; when records are created, written, copied and batch-created through Java, RPC and JDBC including concurrent writers; then duplicate keys are rejected with the declared message and full rollback, null components allow duplicates, self-writes succeed, and metadata exposes the constraints")
    public void decl005SqlUniqueConstraints() throws Exception {
        modules.install("model_api_parity");
        Env env = env();

        jodoo.core.meta.Model unique = mgr.current().model("parity.unique");
        eq(unique.sqlConstraints.size(), 3);
        eq(unique.sqlConstraints.get(0).name(), "parity_unique_code_uniq");
        eq(unique.sqlConstraints.get(0).fields(), List.of("code"));
        eq(unique.sqlConstraints.get(0).message(), "Code must be unique");
        Map<String, Object> introspected = asMeta(asMeta(
                ModelIntrospector.models(mgr).get("models")).get("parity.unique"));
        List<?> introConstraints = (List<?>) introspected.get("sql_constraints");
        eq(introConstraints.size(), 3);
        eq(asMeta(introConstraints.get(0)).get("name"), "parity_unique_code_uniq");
        eq(asMeta(introConstraints.get(1)).get("fields"), List.of("scope", "slot"));
        Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), "parity.unique");
        eq(((List<?>) schema.get("sql_constraints")).size(), 3);

        int a = env.create("parity.unique", map("name", "Alpha", "code", "U1",
                "scope", "S", "slot", 1));
        Throwable dup = throwsOf(IllegalArgumentException.class,
                () -> env.create("parity.unique", map("name", "Beta", "code", "U1",
                        "scope", "S2", "slot", 2)));
        eq(dup.getMessage(), "Code must be unique");
        eq(env.searchCount("parity.unique", Query.of()), 1);
        env.write("parity.unique", List.of(a), map("name", "Alpha2"));
        eq(env.read("parity.unique", a, "key"), "alpha2");

        int b = env.create("parity.unique", map("name", "Beta", "code", "U2",
                "scope", "S", "slot", 2));
        Throwable writeDup = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.unique", List.of(b), map("code", "U1", "slot", 99)));
        eq(writeDup.getMessage(), "Code must be unique");
        eq(env.read("parity.unique", b, "code"), "U2");
        eq(env.read("parity.unique", b, "slot"), 2);

        Throwable compDup = throwsOf(IllegalArgumentException.class,
                () -> env.create("parity.unique", map("name", "Gamma", "code", "U3",
                        "scope", "S", "slot", 1)));
        eq(compDup.getMessage(), "Scope and slot must be unique");
        int c = env.create("parity.unique", map("name", "Gamma", "code", "U3",
                "scope", "S", "slot", 3));
        int n1 = env.create("parity.unique", map("name", "N1", "code", "U4"));
        int n2 = env.create("parity.unique", map("name", "N2", "code", "U5"));
        isNull(env.read("parity.unique", n1, "scope"));
        isNull(env.read("parity.unique", n2, "slot"));

        Throwable keyDup = throwsOf(IllegalArgumentException.class,
                () -> env.create("parity.unique", map("name", "Gamma", "code", "U6")));
        eq(keyDup.getMessage(), "Key must be unique");
        Throwable writeKeyDup = throwsOf(IllegalArgumentException.class,
                () -> env.write("parity.unique", List.of(b), map("name", "Gamma")));
        eq(writeKeyDup.getMessage(), "Key must be unique");
        eq(env.read("parity.unique", b, "name"), "Beta");
        env.write("parity.unique", List.of(b), map("name", "Beta2"));
        eq(env.read("parity.unique", b, "key"), "beta2");

        Throwable copyDup = throwsOf(IllegalArgumentException.class,
                () -> env.copy("parity.unique", List.of(a), Map.of()));
        eq(copyDup.getMessage(), "Code must be unique");
        List<Integer> copied = env.copy("parity.unique", List.of(a),
                map("code", "U7", "name", "AlphaCopy", "scope", "S2", "slot", 9));
        eq(copied.size(), 1);

        env.unlink("parity.unique", List.of(c));
        int again = env.create("parity.unique", map("name", "Gamma", "code", "U3",
                "scope", "S", "slot", 3));
        isTrue(again != c);

        int before = env.searchCount("parity.unique", Query.of());
        Throwable batchDup = throwsOf(IllegalArgumentException.class,
                () -> env.createMulti("parity.unique", List.of(
                        map("name", "B1", "code", "U8"),
                        map("name", "B2", "code", "U8"))));
        eq(batchDup.getMessage(), "Code must be unique");
        eq(env.searchCount("parity.unique", Query.of()), before);
        List<Integer> batch = env.createMulti("parity.unique", List.of(
                map("name", "B1", "code", "U8"),
                map("name", "B2", "code", "U9")));
        eq(batch.size(), 2);

        Throwable rpcDup = throwsOf(IllegalArgumentException.class,
                () -> rpc(1, "parity.unique", "create",
                        List.of(map("name", "Rpc", "code", "U1")), Map.of()));
        isTrue(rpcDup.getMessage().contains("Code must be unique"), rpcDup.getMessage());

        ModelDef dynDef = ModelDef.define("model_api_check", "parity.unique_dyn")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("code", FieldType.CHAR).build())
                .sqlConstraint("dyn_code_uniq", List.of("code"), "Dynamic code must be unique")
                .build();
        Env dynEnv = new Env(new RegistryManager(List.of(dynDef)).current(), new MemoryStore());
        dynEnv.create("parity.unique_dyn", map("name", "A", "code", "D1"));
        Throwable dynDup = throwsOf(IllegalArgumentException.class,
                () -> dynEnv.create("parity.unique_dyn", map("name", "B", "code", "D1")));
        eq(dynDup.getMessage(), "Dynamic code must be unique");
        ModelDef decodedDyn = DeclarativeModelDefCodec.decode(
                DeclarativeModelDefCodec.encode(List.of(dynDef))).get(0);
        eq(decodedDyn.sqlConstraints.get(0).name(), "dyn_code_uniq");
        Env decodedEnv = new Env(new RegistryManager(List.of(decodedDyn)).current(),
                new MemoryStore());
        decodedEnv.create("parity.unique_dyn", map("name", "A", "code", "D1"));
        Throwable decodedDup = throwsOf(IllegalArgumentException.class,
                () -> decodedEnv.create("parity.unique_dyn", map("name", "B", "code", "D1")));
        eq(decodedDup.getMessage(), "Dynamic code must be unique");

        ModelDef fallbackDef = ModelDef.define("model_api_check", "parity.unique_fallback")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("code", FieldType.CHAR).build())
                .sqlConstraint("fallback_uniq", List.of("code"), "")
                .build();
        Env fallbackEnv = new Env(new RegistryManager(List.of(fallbackDef)).current(),
                new MemoryStore());
        fallbackEnv.create("parity.unique_fallback", map("name", "A", "code", "F1"));
        Throwable fallbackDup = throwsOf(IllegalArgumentException.class,
                () -> fallbackEnv.create("parity.unique_fallback", map("name", "B", "code", "F1")));
        eq(fallbackDup.getMessage(),
                "unique constraint fallback_uniq violated on parity.unique_fallback");

        ModelDef badDupFields = ModelDef.define("model_api_check", "parity.unique_bad_fields")
                .field(FieldDef.of("code", FieldType.CHAR).build())
                .sqlConstraint("dup_fields", List.of("code", "code"), "m")
                .build();
        assertActivationFails(badDupFields,
                "duplicate sql constraint field code on parity.unique_bad_fields.dup_fields");
        ModelDef badUnknown = ModelDef.define("model_api_check", "parity.unique_bad_unknown")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .sqlConstraint("unknown_uniq", List.of("missing"), "m")
                .build();
        assertActivationFails(badUnknown,
                "unknown sql constraint field missing on parity.unique_bad_unknown");
        ModelDef badNonScalar = ModelDef.define("model_api_check", "parity.unique_bad_scalar")
                .field(FieldDef.of("data", FieldType.BINARY).build())
                .sqlConstraint("scalar_uniq", List.of("data"), "m")
                .build();
        assertActivationFails(badNonScalar,
                "sql constraint field must be a stored scalar: parity.unique_bad_scalar.data");

        eq(modules.install("model_api_parity_ext"), List.of("model_api_parity_ext"));
        Env extEnv = env();
        extEnv.create("parity.extendable", map("name", "E1", "code", "EC1"));
        Throwable extDup = throwsOf(IllegalArgumentException.class,
                () -> extEnv.create("parity.extendable", map("name", "E2", "code", "EC1")));
        eq(extDup.getMessage(), "Code must be unique");
        modules.uninstall("model_api_parity_ext");
        Env reverted = env();
        reverted.create("parity.extendable", map("name", "E3", "code", "EC1"));
        eq(reverted.searchCount("parity.extendable", Query.of()), 2);

        withJdbc("parity-decl005-jdbc", jdbc -> {
            jdbc.create("parity.unique", map("name", "J1", "code", "J1",
                    "scope", "JS", "slot", 1));
            Throwable jdbcDup = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.create("parity.unique", map("name", "J2", "code", "J1")));
            eq(jdbcDup.getMessage(), "Code must be unique");
            eq(jdbc.searchCount("parity.unique", Query.of()), 1);
            int j2 = jdbc.create("parity.unique", map("name", "J2", "code", "J2",
                    "scope", "JS", "slot", 2));
            Throwable jdbcWrite = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.write("parity.unique", List.of(j2),
                            map("code", "J1", "name", "Changed")));
            eq(jdbcWrite.getMessage(), "Code must be unique");
            eq(jdbc.read("parity.unique", j2, "name"), "J2");
            Throwable jdbcKey = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.create("parity.unique", map("name", "J2", "code", "J3")));
            eq(jdbcKey.getMessage(), "Key must be unique");
            Throwable jdbcBatch = throwsOf(IllegalArgumentException.class,
                    () -> jdbc.createMulti("parity.unique", List.of(
                            map("name", "JB1", "code", "J4"),
                            map("name", "JB2", "code", "J4"))));
            eq(jdbcBatch.getMessage(), "Code must be unique");
            eq(jdbc.searchCount("parity.unique", Query.of()), 2);
        });

        String url = FakeJdbc.url("parity-decl005-concurrent");
        FakeJdbc.Database db = FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(2).evictionPeriodMs(0).build())) {
            JdbcStore[] stores = {new JdbcStore(pool), new JdbcStore(pool)};
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService threads = Executors.newFixedThreadPool(2);
            List<Future<String>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                final int idx = i;
                futures.add(threads.submit(() -> {
                    Env threadEnv = new Env(mgr.current(), stores[idx]);
                    start.await();
                    try {
                        threadEnv.create("parity.unique",
                                map("name", "C" + idx, "code", "RACE"));
                        return "ok";
                    } catch (IllegalArgumentException e) {
                        return e.getMessage();
                    }
                }));
            }
            start.countDown();
            int ok = 0;
            int rejected = 0;
            for (Future<String> future : futures) {
                String result = future.get(10, TimeUnit.SECONDS);
                if ("ok".equals(result)) ok++;
                else if ("Code must be unique".equals(result)) rejected++;
            }
            threads.shutdownNow();
            eq(ok, 1);
            eq(rejected, 1);
            Env check = new Env(mgr.current(), stores[0]);
            eq(check.searchCount("parity.unique", Query.of()), 1);
            isTrue(db.calls().stream()
                            .anyMatch(call -> call.sql().equals("SELECT pg_advisory_xact_lock(?)")),
                    "expected transaction advisory lock query");
        }
    }

    @Test("Given models with readable and group-restricted fields, read-only and read-write ACLs, custom AccessControl writability and full parity metadata; when fields_get is called through Env, typed ModelSet, CRUD overrides and RPC with allfields, attributes and caller identities, and ModelIntrospector and ModelApiSchema are inspected; then unreadable fields are omitted, fields the caller cannot write report readonly true, attributes restrict each field's metadata, all model, field, constraint and capability metadata is exposed consistently, and schema shapes stay compatible")
    public void schema001FieldsGetAccessFilteringAttributesAndMetadataClosure() throws Exception {
        modules.install("model_api_parity");
        modules.install("model_api_demo");
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env base = env();
        AclService acl = new AclService();

        Map<String, Object> introModels = asMeta(ModelIntrospector.models(mgr).get("models"));
        List<String> modelKeys = List.of("modules", "abstract", "transient", "immutable",
                "transient_max_hours", "transient_max_count", "rec_name", "rec_names_search",
                "description", "order", "parent_store", "parent_name", "log_access",
                "sql_constraints", "constraints", "kwargs_methods", "onchange_methods",
                "depends_context_methods", "private_methods", "readonly_methods",
                "ondelete_methods", "annotations", "annotation_sources", "inherit", "mixins",
                "inherits");
        List<String> fieldKeys = List.of("name", "type", "required", "readonly", "compute",
                "store", "searchable", "sortable", "groupable");
        List<String> optionalFieldKeys = List.of("compute_method", "comodel", "relation",
                "inverse", "default", "ondelete", "precision", "currency_field", "related",
                "default_method", "inverse_method", "search_method");
        for (jodoo.core.meta.Model model : mgr.current().models.values()) {
            Map<String, Object> intro = asMeta(introModels.get(model.name));
            Map<String, Object> schema = ModelApiSchema.schema(mgr.current(), model.name);
            notNull(intro);
            for (String key : modelKeys) {
                isTrue(intro.containsKey(key), model.name + " introspector missing " + key);
                isTrue(schema.containsKey(key), model.name + " schema missing " + key);
                eq(model.name + "." + key, Json.stringify(schema.get(key)),
                        Json.stringify(intro.get(key)));
            }
            Map<String, Object> introFields = asMeta(intro.get("fields"));
            Map<String, Object> schemaFields = asMeta(schema.get("fields"));
            eq(model.name + " field set", schemaFields.keySet(), introFields.keySet());
            for (String fname : introFields.keySet()) {
                Map<String, Object> im = asMeta(introFields.get(fname));
                Map<String, Object> sm = asMeta(schemaFields.get(fname));
                for (String key : fieldKeys) {
                    isTrue(im.containsKey(key),
                            model.name + "." + fname + " fields_get missing " + key);
                    isTrue(sm.containsKey(key),
                            model.name + "." + fname + " schema missing " + key);
                    eq(model.name + "." + fname + "." + key, sm.get(key), im.get(key));
                }
                for (String key : optionalFieldKeys)
                    eq(model.name + "." + fname + "." + key, sm.get(key), im.get(key));
            }
        }

        Map<String, Object> demoFields = base.fieldsGet("demo.order", List.of());
        Map<String, Object> demoSecret = asMeta(demoFields.get("secret"));
        eq(demoSecret.get("mask"), "full");
        eq(demoSecret.get("reveal_groups"), List.of("base.group_system"));
        eq(demoSecret.get("protect"), "encrypt");
        eq(demoSecret.get("key_id"), "demo-key");
        eq(demoSecret.get("track"), true);
        eq(asMeta(demoFields.get("payload")).get("company_dependent"), true);
        Map<String, Object> demoLocation = asMeta(demoFields.get("location"));
        eq(demoLocation.get("srid"), 3857);
        eq(demoLocation.get("geometry_type"), "POINT");
        Map<String, Object> demoOrderIntro = asMeta(introModels.get("demo.order"));
        isTrue(((List<?>) demoOrderIntro.get("constraints")).stream()
                .anyMatch(c -> asMeta(c).get("method").equals("_check_amounts")
                        && asMeta(c).get("fields").equals(List.of("qty", "amount"))),
                String.valueOf(demoOrderIntro.get("constraints")));

        Map<String, Object> searchableFields = base.fieldsGet("parity.searchable", List.of());
        Map<String, Object> searchableIntro =
                ModelIntrospector.fieldsGet(mgr.current(), "parity.searchable");
        Map<String, Object> searchableSchemaFields =
                asMeta(ModelApiSchema.schema(mgr.current(), "parity.searchable").get("fields"));
        for (String fname : List.of("name", "code", "doubled", "label", "related_tag")) {
            for (Map<String, Object> meta : List.of(asMeta(searchableFields.get(fname)),
                    asMeta(searchableIntro.get(fname)),
                    asMeta(searchableSchemaFields.get(fname)))) {
                eq(fname + " searchable", meta.get("searchable"), true);
                eq(fname + " sortable", meta.get("sortable"), true);
                eq(fname + " groupable", meta.get("groupable"), true);
            }
        }

        int company = BddSupport.resCompany(base, "Schema Co",
                BddSupport.resCurrency(base, "USD", "$"));
        int systemGroup = BddSupport.resGroup(base, "Schema System", null);
        XmlIds.register(base, "base.group_system", ResDefs.RES_GROUPS, systemGroup, false);
        int readerGroup = BddSupport.resGroup(base, "Schema Reader", null);
        int writerGroup = BddSupport.resGroup(base, "Schema Writer", null);
        BddSupport.resUser(base, "schema_admin", "Admin", company, List.of());
        int reader = BddSupport.resUser(base, "schema_reader", "Reader", company,
                List.of(readerGroup));
        int writer = BddSupport.resUser(base, "schema_writer", "Writer", company,
                List.of(writerGroup));
        int sysWriter = BddSupport.resUser(base, "schema_sys", "Sys", company,
                List.of(writerGroup, systemGroup));
        int facadeModelId = BddSupport.modelId(base, "parity.facade");
        base.create(AclDefs.IR_MODEL_ACCESS, map("name", "schema reader read",
                "model_id", facadeModelId, "group_id", readerGroup,
                "perm_read", true, "perm_write", false, "active", true));
        base.create(AclDefs.IR_MODEL_ACCESS, map("name", "schema writer read write",
                "model_id", facadeModelId, "group_id", writerGroup,
                "perm_read", true, "perm_write", true, "active", true));

        Env readerEnv = new Env(mgr.current(), store, reader, acl);
        Map<String, Object> readerFields = readerEnv.fieldsGet("parity.facade", List.of());
        eq(readerFields.keySet(), Set.of("name", "tag", "qty", "label", "display_name"));
        for (String fname : readerFields.keySet())
            eq("reader " + fname + " readonly",
                    asMeta(readerFields.get(fname)).get("readonly"), true);
        Object readerRpc = rpcWith(rpcServer(null), reader, "parity.facade", "fields_get",
                List.of(), Map.of());
        eq(asMeta(readerRpc).keySet(), Set.of("name", "tag", "qty", "label", "display_name"));
        eq(asMeta(asMeta(readerRpc).get("name")).get("readonly"), true);
        Map<String, Object> readerTyped = readerEnv.of(ParityFacade.class).fieldsGet();
        eq(readerTyped.keySet(), Set.of("name", "tag", "qty", "label", "display_name"));
        eq(asMeta(readerTyped.get("qty")).get("readonly"), true);

        Env writerEnv = new Env(mgr.current(), store, writer, acl);
        Map<String, Object> writerFields = writerEnv.fieldsGet("parity.facade", List.of());
        eq(writerFields.keySet(), Set.of("name", "tag", "qty", "label", "display_name"));
        isFalse(writerFields.containsKey("secret"));
        for (String fname : List.of("name", "tag", "qty"))
            eq("writer " + fname + " writable",
                    asMeta(writerFields.get(fname)).get("readonly"), false);
        eq(asMeta(writerFields.get("label")).get("readonly"), true);
        Object writerRpc = rpcWith(rpcServer(null), writer, "parity.facade", "fields_get",
                List.of(List.of("name", "secret", "qty")), Map.of());
        eq(asMeta(writerRpc).keySet(), Set.of("name", "qty"));
        eq(asMeta(asMeta(writerRpc).get("name")).get("readonly"), false);

        Env sysEnv = new Env(mgr.current(), store, sysWriter, acl);
        Map<String, Object> sysFields = sysEnv.fieldsGet("parity.facade", List.of());
        isTrue(sysFields.containsKey("secret"));
        eq(asMeta(sysFields.get("secret")).get("readonly"), false);
        eq(asMeta(sysFields.get("name")).get("readonly"), false);
        eq(asMeta(base.fieldsGet("parity.facade", List.of("name", "secret"))
                .get("secret")).get("readonly"), false);

        AccessControl fieldReadOnly = new AccessControl() {
            @Override public void checkModel(Env e, String model, String mode) { }
            @Override public void checkFields(Env e, String model, Collection<String> fields,
                                              String mode) { }
            @Override public Set<String> visibleFields(Env e, String model) {
                return e.reg.model(model).fields.keySet();
            }
            @Override public Set<String> writableFields(Env e, String model) {
                Set<String> out = new java.util.LinkedHashSet<>(visibleFields(e, model));
                out.remove("name");
                return out;
            }
            @Override public void checkRecords(Env e, String model, Collection<Integer> ids,
                                               String mode) { }
            @Override public void checkCreate(Env e, String model, int id) { }
            @Override public List<Object> ruleDomain(Env e, String model, String mode) {
                return List.of();
            }
        };
        Env customEnv = new Env(mgr.current(), store, 2, fieldReadOnly);
        Map<String, Object> customFields =
                customEnv.fieldsGet("parity.facade", List.of("name", "tag"));
        eq(asMeta(customFields.get("name")).get("readonly"), true);
        eq(asMeta(customFields.get("tag")).get("readonly"), false);

        Map<String, Object> narrowed = base.fieldsGet("parity.schema",
                List.of("name", "code"), List.of("string", "type", "required"));
        eq(narrowed.keySet(), Set.of("name", "code"));
        eq(asMeta(narrowed.get("name")).keySet(), Set.of("string", "type", "required"));
        eq(asMeta(narrowed.get("name")).get("type"), "char");
        Map<String, Object> unfiltered = base.fieldsGet("parity.schema", List.of("name"), List.of());
        isTrue(asMeta(unfiltered.get("name")).keySet().containsAll(
                Set.of("name", "type", "string", "readonly", "searchable", "sortable",
                        "groupable")));
        eq(base.fieldsGet("parity.schema", List.of("missing"), List.of()).keySet(), Set.of());

        ParitySchema.fieldsGetCalls = 0;
        ParitySchema.lastAttributes = null;
        Map<String, Object> typed = base.of(ParitySchema.class).fieldsGet(List.of("type"));
        eq(ParitySchema.fieldsGetCalls, 1);
        eq(ParitySchema.lastRequested, List.of());
        eq(ParitySchema.lastAttributes, List.of("type"));
        eq(asMeta(typed.get("name")).keySet(), Set.of("type"));
        Map<String, Object> typedAll = base.of(ParitySchema.class).fieldsGet();
        eq(ParitySchema.fieldsGetCalls, 2);
        isNull(ParitySchema.lastAttributes);
        isTrue(asMeta(typedAll.get("name")).keySet().contains("readonly"));

        ParityFacade.fieldsGetCalls = 0;
        Map<String, Object> legacy = base.of(ParityFacade.class).fieldsGet(List.of("type"));
        eq(ParityFacade.fieldsGetCalls, 1);
        isTrue(asMeta(legacy.get("name")).keySet().contains("string"));

        RpcServer srv = rpcServer(null);
        ParitySchema.fieldsGetCalls = 0;
        Object rpcFiltered = rpcWith(srv, 1, "parity.schema", "fields_get",
                List.of(List.of("name"), List.of("string", "type")), Map.of());
        eq(asMeta(rpcFiltered).keySet(), Set.of("name"));
        eq(asMeta(asMeta(rpcFiltered).get("name")).keySet(), Set.of("string", "type"));
        eq(ParitySchema.lastRequested, List.of("name"));
        eq(ParitySchema.lastAttributes, List.of("string", "type"));
        Object rpcKw = rpcWith(srv, 1, "parity.schema", "fields_get", List.of(),
                Map.of("allfields", List.of("code"), "attributes", List.of("type")));
        eq(asMeta(rpcKw).keySet(), Set.of("code"));
        eq(asMeta(asMeta(rpcKw).get("code")).keySet(), Set.of("type"));
        eq(ParitySchema.fieldsGetCalls, 2);

        Object schemaRpc = rpcWith(srv, 1, "parity.schema", "jdm_model_schema", List.of(), Map.of());
        Map<String, Object> schemaDoc = asMeta(schemaRpc);
        eq(schemaDoc.get("kind"), "model_api");
        eq(schemaDoc.get("json_schema_dialect"), ModelApiSchema.JSON_SCHEMA_DIALECT);
        isTrue(schemaDoc.get("json_schema") instanceof Map<?, ?>);
        isFalse(schemaDoc.containsKey("$schema"));
        Throwable unknownSchema = throwsOf(IllegalArgumentException.class,
                () -> rpcWith(srv, 1, "missing.schema", "jdm_model_schema", List.of(), Map.of()));
        isTrue(unknownSchema.getMessage().contains("unknown model"),
                unknownSchema.getMessage());

        assertCompileFails(BadFieldsGetArityModel.class, "invalid parameter count");
        assertCompileFails(BadFieldsGetAttrParamModel.class, "invalid parameter type");
    }

    @Test("Given legacy models and existing public APIs that do not opt into new parity defaults; when models, records, methods, RPC payloads, schema and codec are exercised through existing entry points; then existing defaults, payload shapes, declaration APIs and behaviors remain unchanged and new parity semantics stay additive or opt-in")
    public void compat001BackwardCompatibleDefaultsAndContracts() throws Exception {
        modules.install("model_api_parity");
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env base = env();

        jodoo.core.meta.Model partner = mgr.current().model("parity.partner");
        isFalse(partner.logAccess);
        isNull(partner.fields.get("create_uid"));
        isNull(partner.fields.get("write_date"));
        isTrue(partner.order == null || partner.order.isEmpty(), String.valueOf(partner.order));
        Map<String, Object> partnerIntro = asMeta(
                asMeta(ModelIntrospector.models(mgr).get("models")).get("parity.partner"));
        eq(partnerIntro.get("log_access"), false);
        Map<String, Object> partnerSchema = ModelApiSchema.schema(mgr.current(), "parity.partner");
        eq(partnerSchema.get("log_access"), false);

        FieldDef nameDef = partner.fields.get("name");
        isTrue(nameDef.required);
        isFalse(nameDef.readonly);
        isTrue(nameDef.store);
        isTrue(nameDef.copy);
        FieldDef secretDef = mgr.current().model("parity.item").fields.get("secret");
        isFalse(secretDef.copy);
        eq(mgr.current().model("parity.item").fields.get("tag_ids").inverse, "item_ids");
        eq(mgr.current().model("parity.inverse").fields.get("note").inverseMethod,
                "_inverse_note");

        Map<String, Object> itemFields = base.fieldsGet("parity.item",
                List.of("name", "partner_name"));
        eq(itemFields.keySet(), Set.of("name", "partner_name"));
        for (String fname : itemFields.keySet()) {
            Map<String, Object> meta = asMeta(itemFields.get(fname));
            eq(meta.get("searchable"), true);
            eq(meta.get("sortable"), true);
            eq(meta.get("groupable"), true);
        }
        Map<String, Object> nameFieldMeta = asMeta(itemFields.get("name"));
        eq(nameFieldMeta.get("string"), "Item Name");
        eq(nameFieldMeta.get("help"), "Display name for the parity item");
        eq(nameFieldMeta.get("index"), true);

        ModelDef legacy = ModelDef.define("compat", "w.compat_legacy")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(3).build())
                .build();
        isFalse(legacy.logAccess);
        isNull(legacy.order);
        eq(legacy.parentName, "parent_id");
        eq(legacy.transientMaxHours, 0);
        eq(legacy.sqlConstraints.size(), 0);
        RegistryManager legacyMgr = RegistryPresets.withResModels(List.of(legacy));
        MemoryStore legacyStore = new MemoryStore();
        Env legacyEnv = Env.bootstrap(legacyMgr.current(), legacyStore);
        int a = legacyEnv.create("w.compat_legacy", map("name", "A"));
        int b = legacyEnv.create("w.compat_legacy", map("name", "B"));
        eq(legacyEnv.search("w.compat_legacy", List.of()), List.of(a, b));
        eq(legacyEnv.read("w.compat_legacy", a, "qty"), 3);
        eq(legacyEnv.defaultGet("w.compat_legacy", List.of("name", "qty")).get("qty"), 3);
        List<Object> created = legacyEnv.nameCreate("w.compat_legacy", "C");
        eq(created.get(1), "C");
        List<Map<String, Object>> rows = legacyEnv.searchRead("w.compat_legacy",
                List.of(), List.of("name"));
        eq(rows.size(), 3);
        isTrue(rows.get(0).containsKey("id"));
        isTrue(rows.get(0).containsKey("name"));
        List<Map<String, Object>> named = legacyEnv.nameSearch("w.compat_legacy", "A",
                List.of(), 10);
        isFalse(named.isEmpty());
        isTrue(named.get(0).containsKey("id"));
        eq(named.get(0).get("name"), "A");
        List<Integer> copied = legacyEnv.copy("w.compat_legacy", List.of(a), Map.of());
        eq(copied.size(), 1);
        eq(legacyEnv.read("w.compat_legacy", copied.get(0), "name"), "A");

        Map<String, Object> fields = legacyEnv.fieldsGet("w.compat_legacy", List.of("name"));
        eq(fields.keySet(), Set.of("name"));
        Map<String, Object> legacyMeta = asMeta(fields.get("name"));
        eq(legacyMeta.get("name"), "name");
        eq(legacyMeta.get("type"), "char");
        eq(legacyMeta.get("required"), false);
        eq(legacyMeta.get("readonly"), false);
        eq(legacyMeta.get("store"), true);
        isTrue(legacyMeta.containsKey("string"));

        RpcServer srv = new RpcServer(legacyMgr, legacyStore,
                new ModuleManager(legacyMgr, legacyStore), true, true, true, null, null, null);
        Object rpcFields = rpcWith(srv, 1, "w.compat_legacy", "fields_get",
                List.of(List.of("name")), Map.of());
        eq(asMeta(rpcFields).keySet(), Set.of("name"));
        Object rpcRows = rpcWith(srv, 1, "w.compat_legacy", "search_read",
                List.of(List.of()), Map.of("fields", List.of("name")));
        isTrue(rpcRows instanceof List<?>);
        eq(((List<?>) rpcRows).size(), 4);
        Object rpcDefault = rpcWith(srv, 1, "w.compat_legacy", "default_get",
                List.of(List.of("qty")), Map.of());
        eq(asMeta(rpcDefault).get("qty"), 3);
        Object rpcNames = rpcWith(srv, 1, "w.compat_legacy", "name_search",
                List.of("A"), Map.of());
        isTrue(rpcNames instanceof List<?>);
        Object rpcNameGet = rpcWith(srv, 1, "w.compat_legacy", "name_get",
                List.of(List.of(a)), Map.of());
        eq(((List<?>) rpcNameGet).size(), 1);
        Object rpcGroup = rpcWith(srv, 1, "w.compat_legacy", "read_group",
                List.of(List.of(), List.of(), List.of("qty:sum")), Map.of());
        isTrue(rpcGroup instanceof List<?>);
        Object rpcCopy = rpcWith(srv, 1, "w.compat_legacy", "copy",
                List.of(List.of(a)), Map.of());
        isTrue(rpcCopy instanceof List<?>);
        eq(((List<?>) rpcCopy).size(), 1);

        String legacyJson = "[{\"module\":\"compat\",\"name\":\"w.compat_codec\","
                + "\"fields\":[{\"name\":\"title\",\"type\":\"char\","
                + "\"required\":true}]}]";
        List<ModelDef> decoded = DeclarativeModelDefCodec.decode(legacyJson);
        eq(decoded.size(), 1);
        eq(decoded.get(0).name, "w.compat_codec");
        eq(decoded.get(0).fields.get(0).name, "title");
        isTrue(decoded.get(0).fields.get(0).required);
        String roundTrip = DeclarativeModelDefCodec.encode(decoded);
        eq(DeclarativeModelDefCodec.decode(roundTrip).get(0).fields.get(0).name, "title");
    }

    @Test("Given the JDM core and parity implementation sources and runtime; when dependencies, codegen, serialization, ACL paths, rollback boundaries and hostile inputs are audited; then all parity behavior flows through ModelDef, FieldDef, Method, Registry, Env, Store, AccessControl and Call dispatch with no codegen, proxies, third-party dependencies, method-body serialization or side stores, failures roll back without changing Registry generations or data, and hostile inputs fail explicitly")
    public void compat002ArchitecturalInvariantsAudit() throws Exception {
        modules.install("model_api_parity");
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env base = env();

        List<Path> coreSources;
        try (var stream = Files.walk(Path.of("src/jodoo/core"))) {
            coreSources = stream.filter(p -> p.toString().endsWith(".java")).toList();
        }
        isFalse(coreSources.isEmpty());
        for (Path file : coreSources) {
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("import ")) continue;
                String target = trimmed.substring("import ".length()).replace("static ", "");
                isTrue(target.startsWith("java.") || target.startsWith("javax.")
                                || target.startsWith("org.w3c.") || target.startsWith("org.xml.")
                                || target.startsWith("com.sun.") || target.startsWith("jodoo."),
                        file + " has a non-JDK import: " + trimmed);
            }
        }
        List<String> parityFiles = List.of(
                "src/jodoo/core/model/ModelApiSchema.java",
                "src/jodoo/core/model/Field.java", "src/jodoo/core/model/fields.java",
                "src/jodoo/core/meta/ModelDef.java", "src/jodoo/core/meta/FieldDef.java",
                "src/jodoo/core/meta/Model.java", "src/jodoo/core/meta/Registry.java",
                "src/jodoo/core/meta/ModelIntrospector.java",
                "src/jodoo/core/meta/DeclarativeModelDefCodec.java",
                "src/jodoo/core/meta/Method.java", "src/jodoo/core/meta/Call.java",
                "src/jodoo/core/orm/Env.java", "src/jodoo/core/orm/ModelSet.java",
                "src/jodoo/core/orm/Record.java", "src/jodoo/core/orm/RecordAdapters.java",
                "src/jodoo/core/orm/CrudMethods.java", "src/jodoo/core/orm/AccessControl.java",
                "src/jodoo/core/orm/OnchangeService.java",
                "src/jodoo/core/module/ModelClassCompiler.java",
                "src/jodoo/core/ir/AclService.java",
                "src/jodoo/core/web/MethodDispatcher.java",
                "src/jodoo/core/agent/AgentRoleService.java");
        for (String path : parityFiles) {
            Path file = Path.of(path);
            isTrue(Files.exists(file), "missing parity source " + path);
            String source = Files.readString(file);
            for (String forbidden : List.of("javax.tools", "JavaCompiler",
                    "java.lang.reflect.Proxy", "InvocationHandler", "javax.script",
                    "ScriptEngine", "org.objectweb"))
                isFalse(source.contains(forbidden), path + " must not contain " + forbidden);
            for (String line : source.split("\\R")) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("import ")) continue;
                String target = trimmed.substring("import ".length()).replace("static ", "");
                isTrue(target.startsWith("java.") || target.startsWith("jodoo."),
                        path + " has a non-JDK/non-core import: " + trimmed);
            }
        }
        assertPackageImports(Path.of("src/jodoo/core/store"), Set.of());
        assertPackageImports(Path.of("src/jodoo/core/config"), Set.of());
        assertPackageImports(Path.of("src/jodoo/core/meta"), Set.of("store"));
        assertPackageImports(Path.of("src/jodoo/core/model"), Set.of("meta", "store"));
        assertPackageImports(Path.of("src/jodoo/core/expr"), Set.of("meta", "store"));
        isFalse(Files.readString(Path.of("src/jodoo/core/orm/Env.java"))
                .contains("import jodoo.core.ir."), "Env must not import ir");
        isTrue(Files.readString(Path.of("src/jodoo/core/ir/AclService.java"))
                .contains("implements AccessControl"),
                "AclService must implement AccessControl");

        long generation = mgr.current().generation;
        Map<String, Integer> countsBefore = new LinkedHashMap<>();
        for (String model : mgr.current().models.keySet())
            countsBefore.put(model, store.ids(model).size());
        notNull(ModelIntrospector.models(mgr));
        notNull(ModelApiSchema.schema(mgr.current(), "parity.facade"));
        notNull(base.fieldsGet("parity.facade", List.of()));
        eq(mgr.current().generation, generation);
        eq(mgr.current().models.keySet(), countsBefore.keySet());
        for (Map.Entry<String, Integer> e : countsBefore.entrySet())
            eq(e.getKey() + " rows", store.ids(e.getKey()).size(), e.getValue());

        ModelDef withMethod = ModelDef.define("compat", "w.compat_codec_methods")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .method("_compute_name", (c, a) -> "computed-value-marker",
                        MethodKind.RECORD)
                .build();
        Map<String, Object> encoded = DeclarativeModelDefCodec.encode(withMethod);
        isFalse(encoded.containsKey("methods"));
        isFalse(Json.stringify(encoded).contains("computed-value-marker"));
        ModelDef decoded = DeclarativeModelDefCodec.decode(encoded);
        eq(decoded.name, "w.compat_codec_methods");
        eq(decoded.methods.size(), 0);

        int company = BddSupport.resCompany(base, "Compat Co",
                BddSupport.resCurrency(base, "USD", "$"));
        int readerGroup = BddSupport.resGroup(base, "Compat Reader", null);
        int writerGroup = BddSupport.resGroup(base, "Compat Writer", null);
        BddSupport.resUser(base, "compat_admin", "Admin", company, List.of());
        int reader = BddSupport.resUser(base, "compat_reader", "Reader", company,
                List.of(readerGroup));
        int writer = BddSupport.resUser(base, "compat_writer", "Writer", company,
                List.of(writerGroup));
        int modelId = BddSupport.modelId(base, "parity.facade");
        base.create(AclDefs.IR_MODEL_ACCESS, map("name", "compat reader read",
                "model_id", modelId, "group_id", readerGroup, "perm_read", true,
                "perm_write", false, "perm_create", false, "perm_unlink", false,
                "active", true));
        base.create(AclDefs.IR_MODEL_ACCESS, map("name", "compat writer all",
                "model_id", modelId, "group_id", writerGroup, "perm_read", true,
                "perm_write", true, "perm_create", true, "perm_unlink", true,
                "active", true));
        int facadeId = base.create("parity.facade", map("name", "Compat", "tag", "t"));
        AclService acl = new AclService();
        Env readerEnv = new Env(mgr.current(), store, reader, acl);
        Env writerEnv = new Env(mgr.current(), store, writer, acl);
        eq(readerEnv.read("parity.facade", facadeId, "name"), "Compat");
        throwsOf(AccessError.class, () -> readerEnv.write("parity.facade",
                List.of(facadeId), map("name", "No")));
        throwsOf(AccessError.class, () -> readerEnv.create("parity.facade",
                map("name", "No")));
        throwsOf(AccessError.class, () -> readerEnv.unlink("parity.facade",
                List.of(facadeId)));
        throwsOf(AccessError.class, () -> readerEnv.read("parity.facade", facadeId,
                "secret"));
        Map<String, Object> readerDefaults = readerEnv.of(ParityFacade.class).defaultGet();
        isFalse(readerDefaults.containsKey("secret"));
        List<Map<String, Object>> readerRows = readerEnv.searchRead("parity.facade",
                List.of(), List.of("name"));
        eq(readerRows.size(), 1);
        eq(base.read("parity.facade", facadeId, "name"), "Compat");
        writerEnv.write("parity.facade", List.of(facadeId), map("name", "Updated"));
        eq(base.read("parity.facade", facadeId, "name"), "Updated");
        readerEnv.sudo().write("parity.facade", List.of(facadeId), map("name", "Sudo"));
        eq(base.read("parity.facade", facadeId, "name"), "Sudo");

        long genBefore = mgr.current().generation;
        int u1 = base.create("parity.unique", map("name", "One", "code", "C1"));
        int uniqueCount = base.searchCount("parity.unique", Query.of());
        throwsOf(IllegalArgumentException.class, () -> base.create("parity.unique",
                map("name", "Dup", "code", "C1")));
        eq(base.searchCount("parity.unique", Query.of()), uniqueCount);
        throwsOf(IllegalArgumentException.class, () -> base.createMulti("parity.unique",
                List.of(map("name", "Batch1", "code", "C2"),
                        map("name", "Batch2", "code", "C1"))));
        eq(base.searchCount("parity.unique", Query.of()), uniqueCount);
        eq(base.read("parity.unique", u1, "name"), "One");
        int invId = base.create("parity.inverse", map("name", "start"));
        throwsOf(IllegalStateException.class, () -> base.write("parity.inverse",
                List.of(invId), map("note", "fail")));
        eq(base.read("parity.inverse", invId, "name"), "start");
        assertCompileFails(BadFieldsGetArityModel.class, "invalid parameter count");
        eq(mgr.current().generation, genBefore);

        List<Runnable> hostile = List.of(
                () -> base.fieldsGet(null, List.of()),
                () -> base.fieldsGet("missing.model", List.of()),
                () -> ModelApiSchema.schema(mgr.current(), "missing.model"),
                () -> base.search("parity.item",
                        List.of(List.of("partner_id.ghost.name", "=", "x"))),
                () -> base.search("parity.facade",
                        List.of(List.of("name", "bogus_op", "x"))),
                () -> DeclarativeModelDefCodec.decode("not-json"));
        for (int i = 0; i < hostile.size(); i++) {
            Throwable err = null;
            try {
                hostile.get(i).run();
            } catch (Throwable t) {
                err = t;
            }
            isTrue(err != null, "hostile input #" + i + " did not throw");
            isTrue(err instanceof IllegalArgumentException
                            || err instanceof IllegalStateException,
                    "hostile input #" + i + " must fail explicitly, got " + err);
        }
    }

    private static void assertPackageImports(Path dir, Set<String> allowed) throws Exception {
        String pkg = dir.getFileName().toString();
        try (var stream = Files.walk(dir)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    String trimmed = line.trim();
                    if (!trimmed.startsWith("import ")) continue;
                    String target = trimmed.substring("import ".length()).replace("static ", "");
                    if (!target.startsWith("jodoo.core.")) continue;
                    String rest = target.substring("jodoo.core.".length());
                    int dot = rest.indexOf('.');
                    String importedPkg = dot < 0 ? rest : rest.substring(0, dot);
                    if (importedPkg.equals(pkg)) continue;
                    isTrue(allowed.contains(importedPkg),
                            file + " imports forbidden package " + importedPkg);
                }
            }
        }
    }

    private static List<Integer> seedField007(Env env) throws Exception {
        List<Integer> ids = new ArrayList<>();
        ids.add(env.create("parity.searchable", map("name", "Alpha", "amount", 10,
                "tag", "red", "code", "x")));
        ids.add(env.create("parity.searchable", map("name", "Beta", "amount", 20,
                "tag", "blue", "code", "red")));
        ids.add(env.create("parity.searchable", map("name", "Gamma", "amount", 30,
                "tag", "red", "code", "y")));
        return ids;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMeta(Object value) {
        return (Map<String, Object>) value;
    }

    public static class ResUsersModel extends Record<ResUsersModel> {
        public static final String _name = "res.users";
    }

    // ---- invalid declaration fixtures for compile/activation failures ----

    public abstract static class DupBase<T extends DupBase<T>> extends Record<T> {
        public static final Field<String> name = fields.Char();
    }

    public static class DuplicateFieldModel extends DupBase<DuplicateFieldModel> {
    public static final String _name = "parity.dup_field";
        public static final Field<String> name = fields.Char();
    }

    public abstract static class DupBase2<T extends DupBase2<T>> extends Record<T> {
        public static final Field<String> base_note = fields.Char();
    }

    public static class DuplicateInheritedFieldModel extends DupBase2<DuplicateInheritedFieldModel> {
    public static final String _name = "parity.dup_inherited";
        public static final Field<String> base_note = fields.Char();
    }

    public static class ImmutableTransientInheritModel extends Record<ImmutableTransientInheritModel> {
    public static final String _inherit = "parity.extendable";
    public static final boolean _transient = true;
    public static final boolean _immutable = true;}

    public static class NegativeTransientInheritModel extends Record<NegativeTransientInheritModel> {
        public static final String _inherit = "parity.extendable";
        public static final int _transient_max_hours = -1;
    }

    public static class AbstractExtensionModel extends Record<AbstractExtensionModel> {
        public static final String _inherit = "parity.extendable";
        public static final boolean _abstract = true;
    }

    public static class BadSqlConstraintNameModel extends Record<BadSqlConstraintNameModel> {
    public static final String _name = "parity.sql_bad";
    public static final SqlConstraint[] _sql_constraints = {new SqlConstraint("Bad Name", new String[]{"name"}, "")};
        public static final Field<String> name = fields.Char();
    }

    public static class EmptySqlConstraintFieldsModel extends Record<EmptySqlConstraintFieldsModel> {
    public static final String _name = "parity.sql_bad";
    public static final SqlConstraint[] _sql_constraints = {new SqlConstraint("ok_name", new String[]{}, "")};
        public static final Field<String> name = fields.Char();
    }

    public static class UnknownSqlFieldModel extends Record<UnknownSqlFieldModel> {
    public static final String _name = "parity.sql_bad";
    public static final SqlConstraint[] _sql_constraints = {new SqlConstraint("ok_name", new String[]{"missing"}, "")};
        public static final Field<String> name = fields.Char();
    }

    public static class NonScalarSqlFieldModel extends Record<NonScalarSqlFieldModel> {
    public static final String _name = "parity.sql_bad";
    public static final SqlConstraint[] _sql_constraints = {new SqlConstraint("ok_name", new String[]{"data"}, "")};
        public static final Field<Object> data = fields.Json();
    }

    public static class MissingParentIdModel extends Record<MissingParentIdModel> {
    public static final String _name = "parity.bad_parent_missing";
    public static final boolean _parent_store = true;
        public static final Field<String> name = fields.Char();
    }

    public static class BadParentPathModel extends Record<BadParentPathModel> {
    public static final String _name = "parity.bad_parent_path";
    public static final boolean _parent_store = true;
        public static final Field<String> name = fields.Char();
        public static final Field<Integer> parent_id = fields.Many2one(BadParentPathModel.class);
        public static final Field<Integer> parent_path = fields.Integer();
    }

    public static class MissingCustomParentFieldModel extends Record<MissingCustomParentFieldModel> {
    public static final String _name = "parity.bad_parent_custom";
    public static final boolean _parent_store = true;
    public static final String _parent_name = "parent_missing";
        public static final Field<String> name = fields.Char();
    }

    public static class InvalidParentNameModel extends Record<InvalidParentNameModel> {
    public static final String _name = "parity.bad_parent_name";
    public static final String _parent_name = "Bad-Name";
        public static final Field<String> name = fields.Char();
    }

    public static class ExtensionParentNameModel extends Record<ExtensionParentNameModel> {
    public static final String _inherit = "parity.node";
    public static final String _parent_name = "parent_id";
    }

    public static class LegacyParentModel extends Record<LegacyParentModel> {
    public static final String _name = "parity.legacy_parent";
        public static final Field<String> name = fields.Char();
        public static final Field<Integer> parent_id = fields.Many2one(LegacyParentModel.class);
        public static final Field<String> parent_path = fields.Char().readonly();
    }

    public static class ScalarSetDefaultModel extends Record<ScalarSetDefaultModel> {
    public static final String _name = "parity.scalar_default";
        public static final Field<String> name = fields.Char().ondelete(OnDelete.SET_DEFAULT);
    }

    public static class MissingDefaultMethodModel extends Record<MissingDefaultMethodModel> {
    public static final String _name = "parity.bad_default_missing";
        public static final Field<String> x = fields.Char().defaultMethod("_missing");
    }

    public static class InstanceDefaultMethodModel extends Record<InstanceDefaultMethodModel> {
    public static final String _name = "parity.bad_default_instance";
        public static final Field<String> x = fields.Char().defaultMethod("_bad");
        public String _bad() { return "x"; }
    }

    public static class ArgsDefaultMethodModel extends Record<ArgsDefaultMethodModel> {
    public static final String _name = "parity.bad_default_args";
        public static final Field<String> x = fields.Char().defaultMethod("_bad");
        public static String _bad(jodoo.core.orm.Env env, String extra) { return "x"; }
    }

    public static class ReturnDefaultMethodModel extends Record<ReturnDefaultMethodModel> {
    public static final String _name = "parity.bad_default_return";
        public static final Field<Integer> x = fields.Integer().defaultMethod("_bad");
        public static String _bad(jodoo.core.orm.Env env) { return "x"; }
    }

    public static class NonRelationalRelatedModel extends Record<NonRelationalRelatedModel> {
    public static final String _name = "parity.bad_related_nonrel";
        public static final Field<String> name = fields.Char();
        public static final Field<String> bad = fields.Char().related("name.value");
    }

    public static class MissingRelatedHopModel extends Record<MissingRelatedHopModel> {
    public static final String _name = "parity.bad_related_missing";
        public static final Field<String> name = fields.Char();
        public static final Field<String> bad = fields.Char().related("missing.name");
    }

    public static class MissingRelatedComodelModel extends Record<MissingRelatedComodelModel> {
    public static final String _name = "parity.bad_related_comodel";
        public static final Field<Integer> partner_id =
                fields.Many2one(ParityPartner.class);
        public static final Field<String> bad =
                fields.Char().related("partner_id.name");
    }

    public static class CyclicRelatedModel extends Record<CyclicRelatedModel> {
    public static final String _name = "parity.bad_related_cycle";
        public static final Field<String> a = fields.Char().related("b");
        public static final Field<String> b = fields.Char().related("a");
    }

    public static class KwargsNotTrailingModel extends Record<KwargsNotTrailingModel> {
    public static final String _name = "parity.bad_kw_trailing";
        public String m(@Kwargs Map<String, Object> kw, String s) { return s; }
    }

    public static class KwargsNotMapModel extends Record<KwargsNotMapModel> {
    public static final String _name = "parity.bad_kw_not_map";
        public String m(@Kwargs String kw) { return kw; }
    }

    public static class BadCopyArityModel extends Record<BadCopyArityModel> {
    public static final String _name = "parity.bad_copy_arity";
        public List<Integer> copyRecord() throws Exception { return List.of(); }
    }

    public static class BadDefaultGetParamModel extends Record<BadDefaultGetParamModel> {
    public static final String _name = "parity.bad_default_get_param";
        public Map<String, Object> defaultGet(String s) throws Exception { return Map.of(); }
    }

    public static class BadNameCreateReturnModel extends Record<BadNameCreateReturnModel> {
    public static final String _name = "parity.bad_name_create_return";
        public Integer name_create(String name) { return 1; }
    }

    public static class BadFieldsGetParamModel extends Record<BadFieldsGetParamModel> {
    public static final String _name = "parity.bad_fields_get_param";
        public Map<String, Object> fields_get(Map<String, Object> m) { return Map.of(); }
    }

    public static class BadFieldsGetArityModel extends Record<BadFieldsGetArityModel> {
        public static final String _name = "parity.bad_fields_get_arity";
        public Map<String, Object> fields_get(List<String> requested, List<String> attributes,
                                              Object extra) { return Map.of(); }
    }

    public static class BadFieldsGetAttrParamModel extends Record<BadFieldsGetAttrParamModel> {
        public static final String _name = "parity.bad_fields_get_attr";
        public Map<String, Object> fields_get(List<String> requested,
                                              Map<String, Object> attributes) {
            return Map.of();
        }
    }

    public static class BadOnchangeArityModel extends Record<BadOnchangeArityModel> {
        public static final String _name = "parity.bad_onchange_arity";
        public Map<String, Object> onchange(Map<String, Object> values) { return Map.of(); }
    }

    public static class BadOnchange4ParamModel extends Record<BadOnchange4ParamModel> {
        public static final String _name = "parity.bad_onchange_param4";
        public Map<String, Object> onchange(List<Integer> ids, String changes,
                                            List<String> fieldNames,
                                            Map<String, Object> spec) { return Map.of(); }
    }

    public static class BadOnchange5ArityModel extends Record<BadOnchange5ArityModel> {
        public static final String _name = "parity.bad_onchange_arity5";
        public Map<String, Object> onchange(List<Integer> ids, Map<String, Object> changes,
                                            List<String> fieldNames, Map<String, Object> spec,
                                            Object extra) { return Map.of(); }
    }

    public static class BadRawGroupArityModel extends Record<BadRawGroupArityModel> {
        public static final String _name = "parity.bad_raw_group_arity";
        public List<Map<String, Object>> _read_group(List<String> groupby,
                                                     List<String> aggregates,
                                                     Map<String, Object> kw) { return List.of(); }
    }

    public static class BadRawGroupParamModel extends Record<BadRawGroupParamModel> {
        public static final String _name = "parity.bad_raw_group_param";
        public List<Map<String, Object>> _read_group(Map<String, Object> groupby,
                                                     List<String> aggregates,
                                                     List<Object> domain,
                                                     Map<String, Object> kw) { return List.of(); }
    }

    public static class BadRawGroupReturnModel extends Record<BadRawGroupReturnModel> {
        public static final String _name = "parity.bad_raw_group_return";
        public Map<String, Object> _read_group(List<String> groupby, List<String> aggregates,
                                               List<Object> domain,
                                               Map<String, Object> kw) { return Map.of(); }
    }

    public static class StaticRawGroupModel extends Record<StaticRawGroupModel> {
        public static final String _name = "parity.bad_raw_group_static";
        public static List<Map<String, Object>> _read_group(List<String> groupby,
                                                            List<String> aggregates,
                                                            List<Object> domain,
                                                            Map<String, Object> kw) {
            return List.of();
        }
    }

    public static class BadCreateMultiParamModel extends Record<BadCreateMultiParamModel> {
    public static final String _name = "parity.bad_create_multi_param";
        public List<Integer> createMulti(Map<String, Object> m) { return List.of(); }
    }

    public static class StaticCopyModel extends Record<StaticCopyModel> {
    public static final String _name = "parity.bad_static_copy";
        public static List<Integer> copyRecord(Map<String, Object> d) { return List.of(); }
    }

    public static class MissingInverseModel extends Record<MissingInverseModel> {
    public static final String _name = "parity.bad_inverse_missing";
        public static final Field<String> x =
                fields.Char().computeMethod("_compute_x").inverseMethod("_missing");
        public String _compute_x() { return "x"; }
    }

    public static class StaticInverseModel extends Record<StaticInverseModel> {
    public static final String _name = "parity.bad_inverse_static";
        public static final Field<String> x =
                fields.Char().computeMethod("_compute_x").inverseMethod("_bad");
        public String _compute_x() { return "x"; }
        public static void _bad(Env env, String value) { }
    }

    public static class ArityInverseModel extends Record<ArityInverseModel> {
    public static final String _name = "parity.bad_inverse_arity";
        public static final Field<String> x =
                fields.Char().computeMethod("_compute_x").inverseMethod("_bad");
        public String _compute_x() { return "x"; }
        public void _bad() { }
    }

    public static class TypeInverseModel extends Record<TypeInverseModel> {
    public static final String _name = "parity.bad_inverse_type";
        public static final Field<String> x =
                fields.Char().computeMethod("_compute_x").inverseMethod("_bad");
        public String _compute_x() { return "x"; }
        public void _bad(Integer value) { }
    }

    public static class ReturnInverseModel extends Record<ReturnInverseModel> {
    public static final String _name = "parity.bad_inverse_return";
        public static final Field<String> x =
                fields.Char().computeMethod("_compute_x").inverseMethod("_bad");
        public String _compute_x() { return "x"; }
        public String _bad(String value) { return value; }
    }

    public static class NonComputedInverseModel extends Record<NonComputedInverseModel> {
    public static final String _name = "parity.bad_inverse_noncomputed";
        public static final Field<String> x = fields.Char().inverseMethod("_bad");
        public void _bad(String value) { }
    }

    public static class PrivateOnchangeModel extends Record<PrivateOnchangeModel> {
    public static final String _name = "parity.bad_onchange_private";
        public static final Field<String> name = fields.Char();
        @Onchange({"name"}) private void _bad() { }
    }

    public static class StaticOnchangeModel extends Record<StaticOnchangeModel> {
    public static final String _name = "parity.bad_onchange_static";
        public static final Field<String> name = fields.Char();
        @Onchange({"name"}) public static void _bad(Env env) { }
    }

    public static class ArgsOnchangeModel extends Record<ArgsOnchangeModel> {
    public static final String _name = "parity.bad_onchange_args";
        public static final Field<String> name = fields.Char();
        @Onchange({"name"}) public void _bad(String value) { }
    }

    public static class EmptyOnchangeFieldsModel extends Record<EmptyOnchangeFieldsModel> {
    public static final String _name = "parity.bad_onchange_empty";
        public static final Field<String> name = fields.Char();
        @Onchange({}) public void _bad() { }
    }

    public static class InvalidOnchangeFieldModel extends Record<InvalidOnchangeFieldModel> {
    public static final String _name = "parity.bad_onchange_field";
        public static final Field<String> name = fields.Char();
        @Onchange({"name", "Bad Field"}) public void _bad() { }
    }

    public static class DuplicateOnchangeFieldModel extends Record<DuplicateOnchangeFieldModel> {
    public static final String _name = "parity.bad_onchange_duplicate";
        public static final Field<String> name = fields.Char();
        @Onchange({"name", "name"}) public void _bad() { }
    }

    public static class CanonicalOnchangeModel extends Record<CanonicalOnchangeModel> {
    public static final String _name = "parity.bad_onchange_canonical";
        public static final Field<String> name = fields.Char();
        @Onchange({"name"}) public void write() { }
    }

    public static class MissingOnchangeFieldModel extends Record<MissingOnchangeFieldModel> {
    public static final String _name = "parity.bad_onchange_unknown";
        public static final Field<String> name = fields.Char();
        @Onchange({"missing"}) public void _bad() { }
    }

    public static class BadFormattedSignatureModel extends Record<BadFormattedSignatureModel> {
        public static final String _name = "parity.bad_formatted_sig";
        public static final Field<String> name = fields.Char();
        public List<Map<String, Object>> formatted_read_group(List<String> groupby,
                                                              List<String> aggregates,
                                                              List<Object> domain) {
            return List.of();
        }
    }

    public static class BadFormattedReturnModel extends Record<BadFormattedReturnModel> {
        public static final String _name = "parity.bad_formatted_ret";
        public static final Field<String> name = fields.Char();
        public Map<String, Object> formatted_read_group(List<String> groupby,
                                                        List<String> aggregates,
                                                        List<Object> domain,
                                                        Map<String, Object> kw) {
            return Map.of();
        }
    }

    public static class MissingSearchMethodModel extends Record<MissingSearchMethodModel> {
        public static final String _name = "parity.bad_search_missing";
        public static final Field<String> x = fields.Char().searchMethod("_missing");
    }

    public static class InstanceSearchMethodModel extends Record<InstanceSearchMethodModel> {
        public static final String _name = "parity.bad_search_instance";
        public static final Field<String> x = fields.Char().searchMethod("_search_x");
        public List<Object> _search_x(Env env, String operator, Object value) {
            return List.of();
        }
    }

    public static class AritySearchMethodModel extends Record<AritySearchMethodModel> {
        public static final String _name = "parity.bad_search_arity";
        public static final Field<String> x = fields.Char().searchMethod("_search_x");
        public static List<Object> _search_x(Env env, String operator) {
            return List.of();
        }
    }

    public static class ReturnSearchMethodModel extends Record<ReturnSearchMethodModel> {
        public static final String _name = "parity.bad_search_return";
        public static final Field<String> x = fields.Char().searchMethod("_search_x");
        public static String _search_x(Env env, String operator, Object value) {
            return "not-a-list";
        }
    }

    public static class StaticDisplayComputeModel extends Record<StaticDisplayComputeModel> {
        public static final String _name = "parity.bad_display_static";
        public static final Field<String> name = fields.Char();
        public static String _compute_display_name() { return "x"; }
    }

    public static class BadDisplayComputeReturnModel extends Record<BadDisplayComputeReturnModel> {
        public static final String _name = "parity.bad_display_return";
        public static final Field<String> name = fields.Char();
        public Integer _compute_display_name() { return 1; }
    }

    public static class InstanceDisplaySearchModel extends Record<InstanceDisplaySearchModel> {
        public static final String _name = "parity.bad_display_search_instance";
        public static final Field<String> name = fields.Char();
        public List<Object> _search_display_name(Env env, String operator, Object value) {
            return List.of();
        }
    }

    public static class ArityDisplaySearchModel extends Record<ArityDisplaySearchModel> {
        public static final String _name = "parity.bad_display_search_arity";
        public static final Field<String> name = fields.Char();
        public static List<Object> _search_display_name(Env env, String operator) {
            return List.of();
        }
    }

    public static class ReturnDisplaySearchModel extends Record<ReturnDisplaySearchModel> {
        public static final String _name = "parity.bad_display_search_return";
        public static final Field<String> name = fields.Char();
        public static String _search_display_name(Env env, String operator, Object value) {
            return "not-a-list";
        }
    }

    public static class PrivateDependsContextModel extends Record<PrivateDependsContextModel> {
        public static final String _name = "parity.bad_ctx_private";
        public static final Field<String> name = fields.Char();
        @depends_context({"lang"}) private void _compute_x() { }
    }

    public static class StaticDependsContextModel extends Record<StaticDependsContextModel> {
        public static final String _name = "parity.bad_ctx_static";
        public static final Field<String> name = fields.Char();
        @depends_context({"lang"}) public static void _compute_x(Env env) { }
    }

    public static class ArgsDependsContextModel extends Record<ArgsDependsContextModel> {
        public static final String _name = "parity.bad_ctx_args";
        public static final Field<String> name = fields.Char();
        @depends_context({"lang"}) public void _compute_x(String value) { }
    }

    public static class EmptyDependsContextKeysModel extends Record<EmptyDependsContextKeysModel> {
        public static final String _name = "parity.bad_ctx_empty";
        public static final Field<String> name = fields.Char();
        @depends_context({}) public void _compute_x() { }
    }

    public static class BadDependsContextKeyModel extends Record<BadDependsContextKeyModel> {
        public static final String _name = "parity.bad_ctx_key";
        public static final Field<String> name = fields.Char();
        @depends_context({"bad-key"}) public void _compute_x() { }
    }

    public static class DuplicateDependsContextKeyModel extends Record<DuplicateDependsContextKeyModel> {
        public static final String _name = "parity.bad_ctx_dup";
        public static final Field<String> name = fields.Char();
        @depends_context({"lang", "lang"}) public void _compute_x() { }
    }

    public static class CrudDependsContextModel extends Record<CrudDependsContextModel> {
        public static final String _name = "parity.bad_ctx_crud";
        public static final Field<String> name = fields.Char();
        @depends_context({"lang"}) public void write() { }
    }

    public static class PrivateOndeleteModel extends Record<PrivateOndeleteModel> {
        public static final String _name = "parity.bad_ondelete_private";
        public static final Field<String> name = fields.Char();
        @ondelete(at_uninstall = false) private void _unlink_except_x() { }
    }

    public static class StaticOndeleteModel extends Record<StaticOndeleteModel> {
        public static final String _name = "parity.bad_ondelete_static";
        public static final Field<String> name = fields.Char();
        @ondelete(at_uninstall = false) public static void _unlink_except_x(Env env) { }
    }

    public static class ArgsOndeleteModel extends Record<ArgsOndeleteModel> {
        public static final String _name = "parity.bad_ondelete_args";
        public static final Field<String> name = fields.Char();
        @ondelete(at_uninstall = false) public void _unlink_except_x(String value) { }
    }

    public static class BadOndeleteNameModel extends Record<BadOndeleteNameModel> {
        public static final String _name = "parity.bad_ondelete_name";
        public static final Field<String> name = fields.Char();
        @ondelete(at_uninstall = false) public void _bad_guard() { }
    }

    public static class NonPublicPrivateModel extends Record<NonPublicPrivateModel> {
        public static final String _name = "parity.bad_private_visibility";
        public static final Field<String> name = fields.Char();
        @Private private void _hidden() { }
    }

    public static class NonPublicReadonlyModel extends Record<NonPublicReadonlyModel> {
        public static final String _name = "parity.bad_readonly_visibility";
        public static final Field<String> name = fields.Char();
        @Readonly private void _hidden() { }
    }

    public static class ReadonlyWriteCrudModel extends Record<ReadonlyWriteCrudModel> {
        public static final String _name = "parity.bad_readonly_write";
        public static final Field<String> name = fields.Char();
        @Readonly public void write() { }
    }
}
