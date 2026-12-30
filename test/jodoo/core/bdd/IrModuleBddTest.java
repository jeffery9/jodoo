package jodoo.core.bdd;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.IrModuleService;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.post;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_module.feature. */
public class IrModuleBddTest {
    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;
    private ModuleMetaAdmin admin;
    private Env env;

    @Before
    public void setUp() {
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        modules = new ModuleManager(mgr, store);
        admin = new ModuleMetaAdmin(mgr, store, modules);
        env = new Env(mgr.current(), store);
    }

    private ModuleManifest manifest(String name, String summary, String... depends) {
        return ModuleManifest.builder(name).summary(summary).depends(depends).build();
    }

    private int moduleRow(String name) throws Exception {
        for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(List.of("name", "=", name)), List.of()))
            return ((Number) row.get("id")).intValue();
        throw new IllegalArgumentException("missing ir.module.module row: " + name);
    }

    private Object rpc(String model, String method, List<?> args) throws Exception {
        ModuleMetaAdmin.RpcOutcome outcome = admin.handleRpc(env, model, method, args);
        isTrue(outcome.handled(), "unhandled " + model + "." + method);
        return outcome.result();
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; then ir.module* models are declared and projected into ir.model")
    public void irModuleModelsDeclaredAndProjected() {
        for (String name : IrModuleDefs.names()) notNull(name, mgr.current().model(name));
        for (String name : IrModuleDefs.names()) {
            boolean found = false;
            for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
                if (name.equals(row.get("model"))) found = true;
            isTrue(found, "missing ir.model row for " + name);
        }
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I create a parent category and a child category; then child_ids contain the child and cycles are rejected")
    public void categoryHierarchyAndCycle() throws Exception {
        int parent = env.create(IrModuleDefs.IR_MODULE_CATEGORY, Map.of("name", "Apps"));
        int child = env.create(IrModuleDefs.IR_MODULE_CATEGORY,
                Map.of("name", "Sales", "parent_id", parent));
        isTrue(((List<?>) env.read(IrModuleDefs.IR_MODULE_CATEGORY, parent, "child_ids"))
                .contains(child));
        throwsOf(IllegalArgumentException.class, () -> env.write(IrModuleDefs.IR_MODULE_CATEGORY,
                List.of(parent), Map.of("parent_id", child)));
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I register base.module_category_sales for a category and refresh xml ids; then the category xml_id is base.module_category_sales")
    public void categoryXmlIdFromData() throws Exception {
        int cat = env.create(IrModuleDefs.IR_MODULE_CATEGORY, Map.of("name", "Sales"));
        jodoo.core.orm.XmlIds.register(env, "base.module_category_sales",
                IrModuleDefs.IR_MODULE_CATEGORY, cat, false);
        IrModuleService.refreshXmlIds(env);
        eq(env.read(IrModuleDefs.IR_MODULE_CATEGORY, cat, "xml_id"), "base.module_category_sales");
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I register a module mrp with depends base_setup and summary Manufacturing; then an uninstalled row and an unknown dependency are projected")
    public void registerProjectsModuleAndDependency() throws Exception {
        modules.register(manifest("mrp", "Manufacturing", "base_setup"));
        admin.sync();
        int mrp = moduleRow("mrp");
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "uninstalled");
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "summary"), "Manufacturing");
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "auto_install"), false);
        List<Map<String, Object>> deps = env.searchRead(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                List.of(List.of("module_id", "=", mrp)), List.of());
        eq(deps.size(), 1);
        eq(deps.get(0).get("name"), "base_setup");
        eq(deps.get(0).get("state"), "unknown");
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I register base_setup and mrp depending on it; then depend_id and state are derived and updated on install")
    public void dependencyStateDerivedFromTarget() throws Exception {
        modules.register(manifest("base_setup", "Base Setup"));
        modules.register(manifest("mrp", "Manufacturing", "base_setup"));
        admin.sync();
        int mrp = moduleRow("mrp");
        Map<String, Object> dep = env.searchRead(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                List.of(List.of("module_id", "=", mrp)), List.of()).get(0);
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                ((Number) dep.get("id")).intValue(), "depend_id"),
                moduleRow("base_setup"));
        eq(dep.get("state"), "uninstalled");
        modules.install("mrp");
        admin.sync();
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                ((Number) dep.get("id")).intValue(), "state"), "installed");
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I register modules a and b where a excludes b; then exclusion_id and state are derived")
    public void exclusionStateDerivedFromTarget() throws Exception {
        modules.register(ModuleManifest.builder("a").summary("A").excludes("b").build());
        modules.register(manifest("b", "B"));
        admin.sync();
        int a = moduleRow("a");
        Map<String, Object> excl = env.searchRead(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                List.of(List.of("module_id", "=", a)), List.of()).get(0);
        eq(excl.get("name"), "b");
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                ((Number) excl.get("id")).intValue(), "exclusion_id"), moduleRow("b"));
        eq(excl.get("state"), "uninstalled");
        modules.install("b");
        admin.sync();
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                ((Number) excl.get("id")).intValue(), "state"), "installed");
    }

    @Test("Given an IR-enabled runtime with a registered module mrp; when I call button_install, button_upgrade and button_uninstall; then pending states are set without installing")
    public void pendingStateButtons() throws Exception {
        modules.register(manifest("mrp", "Manufacturing"));
        admin.sync();
        int mrp = moduleRow("mrp");
        rpc(IrModuleDefs.IR_MODULE_MODULE, "button_install", List.of(List.of(mrp)));
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to install");
        eq(modules.installed().contains("mrp"), false);
        rpc(IrModuleDefs.IR_MODULE_MODULE, "button_upgrade", List.of(List.of(mrp)));
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to upgrade");
        rpc(IrModuleDefs.IR_MODULE_MODULE, "button_uninstall", List.of(List.of(mrp)));
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to remove");
    }

    @Test("Given an IR-enabled runtime with a registered module mrp; when I call button_immediate_install on mrp; then mrp is installed and state is installed")
    public void immediateInstall() throws Exception {
        modules.register(manifest("mrp", "Manufacturing"));
        admin.sync();
        int mrp = moduleRow("mrp");
        rpc(IrModuleDefs.IR_MODULE_MODULE, "button_immediate_install", List.of(List.of(mrp)));
        isTrue(modules.installed().contains("mrp"));
        env = new Env(mgr.current(), store);
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "installed");
    }

    @Test("Given installed base_setup and mrp depending on base_setup; when I call button_immediate_uninstall on base_setup; then uninstall is rejected")
    public void immediateUninstallBlockedByDependents() throws Exception {
        modules.register(manifest("base_setup", "Base Setup"));
        modules.register(manifest("mrp", "Manufacturing", "base_setup"));
        modules.install("mrp");
        admin.sync();
        int base = moduleRow("base_setup");
        throwsOf(IllegalStateException.class, () -> rpc(IrModuleDefs.IR_MODULE_MODULE,
                "button_immediate_uninstall", List.of(List.of(base))));
        isTrue(modules.installed().contains("base_setup"));
    }

    @Test("Given an installed module mrp; when I call button_immediate_upgrade on mrp; then state stays installed and mrp remains installed")
    public void immediateUpgradeKeepsState() throws Exception {
        modules.register(manifest("mrp", "Manufacturing"));
        modules.install("mrp");
        admin.sync();
        int mrp = moduleRow("mrp");
        rpc(IrModuleDefs.IR_MODULE_MODULE, "button_immediate_upgrade", List.of(List.of(mrp)));
        isTrue(modules.installed().contains("mrp"));
        env = new Env(mgr.current(), store);
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "installed");
    }

    @Test("Given a registered chain a depends on b depends on c; when I call all_dependencies for a; then the transitive direct-dependency map is returned")
    public void allDependencies() throws Exception {
        modules.register(manifest("a", "A", "b"));
        modules.register(manifest("b", "B", "c"));
        modules.register(manifest("c", "C"));
        admin.sync();
        @SuppressWarnings("unchecked")
        Map<String, List<String>> result = (Map<String, List<String>>) rpc(
                IrModuleDefs.IR_MODULE_MODULE, "all_dependencies", List.of(List.of("a")));
        eq(result.get("a"), List.of("b"));
        eq(result.get("b"), List.of("c"));
        eq(result.get("c"), List.of());
    }

    @Test("Given an IR-enabled RPC server with a registered module mrp; when I request get_ir_models and search_read on ir.module.module; then both responses contain mrp")
    public void rpcAndAdminExposeModuleRows() throws Exception {
        modules.register(manifest("mrp", "Manufacturing"));
        admin.sync();
        RpcServer srv = new RpcServer(mgr, store, modules, true, true);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String base = "http://127.0.0.1:" + port;
            HttpResponse<String> adminRes = post(http, base, "/admin",
                    "{\"action\":\"get_ir_models\"}");
            eq(adminRes.statusCode(), 200);
            isTrue(adminRes.body().contains("ir.module.module"), adminRes.body());
            HttpResponse<String> rpcRes = post(http, base, "/jsonrpc",
                    "{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\",\"params\":{"
                            + "\"model\":\"ir.module.module\",\"method\":\"search_read\",\"args\":[[]]}}");
            eq(rpcRes.statusCode(), 200);
            isTrue(rpcRes.body().contains("mrp"), rpcRes.body());
        } finally {
            srv.stop();
        }
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I create duplicate names or invalid states; then both are rejected")
    public void rejectDuplicateNameAndInvalidState() throws Exception {
        env.create(IrModuleDefs.IR_MODULE_MODULE, Map.of("name", "mrp"));
        throwsOf(IllegalArgumentException.class, () -> env.create(IrModuleDefs.IR_MODULE_MODULE,
                Map.of("name", "mrp")));
        throwsOf(IllegalArgumentException.class, () -> env.create(IrModuleDefs.IR_MODULE_MODULE,
                Map.of("name", "other", "state", "bogus")));
    }

    @Test("Given a meta-enabled runtime with IR and ModuleManager; when I sync meta models and reload declarations; then ir.module* models are still registered")
    public void surviveMetaReload() throws Exception {
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).metaModel().reload();
        for (String name : IrModuleDefs.names()) notNull(name, mgr.current().model(name));
    }

    @Test("Given an IR-enabled runtime with a ModuleManager; when I register an uninstallable module with a sequence and icon; then ir.module.module carries state uninstallable, sequence and icon")
    public void uninstallableProjectsCatalogFields() throws Exception {
        modules.register(ModuleManifest.builder("locked")
                .installable(false).sequence(25).icon("icons/locked.png").build());
        admin.sync();
        Map<String, Object> row = env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(List.of("name", "=", "locked")), List.of()).get(0);
        eq(row.get("state"), "uninstallable");
        eq(((Number) row.get("sequence")).intValue(), 25);
        eq(row.get("icon"), "icons/locked.png");
        modules.installAuto();
        isFalse(modules.installed().contains("locked"));
    }

    @Test("Given an addon without an icon; when I sync ir.module.module; then the built-in default app icon is used")
    public void defaultAddonIcon() throws Exception {
        modules.register(ModuleManifest.builder("plain_addon").build());
        admin.sync();
        Map<String, Object> row = env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                List.of(List.of("name", "=", "plain_addon")), List.of()).get(0);
        eq(row.get("icon"), MenuService.DEFAULT_ICON_PATH);
        eq(env.read(IrModuleDefs.IR_MODULE_MODULE, ((Number) row.get("id")).intValue(), "icon"),
                MenuService.DEFAULT_ICON_PATH);
    }
}
