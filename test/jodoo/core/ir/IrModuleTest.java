package jodoo.core.ir;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Assert;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.util.List;
import java.util.Map;

/** Unit coverage for ir.module* declarations, catalog projection and lifecycle bridge. */
public class IrModuleTest {
    private final RegistryManager mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
    private final Store store = new MemoryStore();
    private final ModuleManager modules = new ModuleManager(mgr, store);
    private final ModuleMetaAdmin admin;
    private final Env env;

    public IrModuleTest() {
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        admin = new ModuleMetaAdmin(mgr, store, modules);
        env = new Env(mgr.current(), store);
    }

    private int row(String model, String name) throws Exception {
        for (Map<String, Object> r : env.searchRead(model,
                List.of(List.of("name", "=", name)), List.of()))
            return ((Number) r.get("id")).intValue();
        throw new IllegalArgumentException("missing " + model + " row: " + name);
    }

    private ModuleManifest manifest(String name, String... depends) {
        return ModuleManifest.builder(name).summary(name + " module").depends(depends).build();
    }

    @Test("ir.module* declares four models with Odoo states, rec_name and ondelete rules")
    public void declarations() {
        Assert.eq(IrModuleDefs.names().size(), 4);
        Assert.eq(IrModuleDefs.STATES.size(), 6);
        Assert.eq(IrModuleDefs.DEP_STATES.size(), 7);
        Assert.has(IrModuleDefs.STATES, "to install");
        Assert.has(IrModuleDefs.DEP_STATES, "unknown");
        for (String name : IrModuleDefs.names()) {
            Assert.isTrue(IrModuleDefs.isIrModuleModel(name), name);
            Assert.notNull(mgr.current().model(name), name);
        }
        Assert.isFalse(IrModuleDefs.isIrModuleModel("ir.ui.view"));
        Assert.eq(mgr.current().model(IrModuleDefs.IR_MODULE_MODULE).recName, "shortdesc");
        Assert.eq(mgr.current().model(IrModuleDefs.IR_MODULE_MODULE).recNamesSearch,
                List.of("name", "shortdesc", "summary"));
        Assert.eq(mgr.current().model(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY)
                .fields.get("module_id").ondelete, jodoo.core.meta.OnDelete.CASCADE);
        Assert.eq(mgr.current().model(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION)
                .fields.get("module_id").ondelete, jodoo.core.meta.OnDelete.CASCADE);
        for (String name : IrModuleDefs.names()) {
            boolean found = false;
            for (Map<String, Object> r : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
                if (name.equals(r.get("model"))) found = true;
            Assert.isTrue(found, "missing meta row: " + name);
        }
    }

    @Test("ModuleManager lifecycle automatically projects ir.module* rows")
    public void lifecycleCallbackProjects() throws Exception {
        modules.register(manifest("base_setup"));
        modules.register(manifest("mrp", "base_setup"));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, row(IrModuleDefs.IR_MODULE_MODULE, "mrp"),
                "state"), "uninstalled");
        modules.install("mrp");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, row(IrModuleDefs.IR_MODULE_MODULE, "mrp"),
                "state"), "installed");
        modules.upgrade("mrp");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, row(IrModuleDefs.IR_MODULE_MODULE, "mrp"),
                "state"), "installed");
        modules.uninstall("mrp");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, row(IrModuleDefs.IR_MODULE_MODULE, "mrp"),
                "state"), "uninstalled");
    }

    @Test("repeated sync calls are idempotent and keep generation")
    public void syncIdempotent() throws Exception {
        modules.register(manifest("mrp"));
        long gen = mgr.generation();
        Map<String, Integer> first = admin.sync();
        Map<String, Integer> second = admin.sync();
        Assert.eq(first, second);
        Assert.eq(mgr.generation(), gen);
        Assert.eq(env.searchCount(IrModuleDefs.IR_MODULE_MODULE,
                jodoo.core.orm.Query.of().domain(List.of(List.of("name", "=", "mrp")))), 1);
    }

    @Test("category hierarchy computes xml_id from ir.model.data and rejects cycles")
    public void categoryHierarchyAndXmlId() throws Exception {
        int root = env.create(IrModuleDefs.IR_MODULE_CATEGORY, Map.of("name", "Apps"));
        int sales = env.create(IrModuleDefs.IR_MODULE_CATEGORY,
                Map.of("name", "Sales", "parent_id", root));
        int crm = env.create(IrModuleDefs.IR_MODULE_CATEGORY,
                Map.of("name", "CRM", "parent_id", sales));
        XmlIds.register(env, "base.module_category_crm",
                IrModuleDefs.IR_MODULE_CATEGORY, crm, false);
        Assert.eq(IrModuleService.refreshXmlIds(env), 1);
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_CATEGORY, crm, "xml_id"),
                "base.module_category_crm");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_CATEGORY, root, "xml_id"), null);
        Assert.isTrue(((List<?>) env.read(IrModuleDefs.IR_MODULE_CATEGORY, sales, "child_ids"))
                .contains(crm));
        Assert.throwsOf(IllegalArgumentException.class, () -> env.write(
                IrModuleDefs.IR_MODULE_CATEGORY, List.of(root), Map.of("parent_id", crm)));
    }

    @Test("module category path creates nested categories and links each module")
    public void categoryPathAndModuleLink() throws Exception {
        modules.register(ModuleManifest.builder("sale")
                .summary("Sales").category("Apps / Sales").build());
        int sales = row(IrModuleDefs.IR_MODULE_CATEGORY, "Sales");
        int apps = row(IrModuleDefs.IR_MODULE_CATEGORY, "Apps");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_CATEGORY, sales, "parent_id"), apps);
        int sale = row(IrModuleDefs.IR_MODULE_MODULE, "sale");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, sale, "category_id"), sales);
        Assert.isTrue(((List<?>) env.read(IrModuleDefs.IR_MODULE_CATEGORY, sales, "module_ids"))
                .contains(sale));
    }

    @Test("dependency and exclusion rows reject duplicate (module_id, name) pairs")
    public void dependencyExclusionUniqueness() throws Exception {
        int mrp = env.create(IrModuleDefs.IR_MODULE_MODULE, Map.of("name", "mrp"));
        env.create(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                Map.of("name", "base", "module_id", mrp));
        Assert.throwsOf(IllegalArgumentException.class, () -> env.create(
                IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                Map.of("name", "base", "module_id", mrp)));
        env.create(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                Map.of("name", "account", "module_id", mrp));
        Assert.throwsOf(IllegalArgumentException.class, () -> env.create(
                IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                Map.of("name", "account", "module_id", mrp)));
    }

    @Test("dependency state and exclusion state derive from the named module")
    public void derivedDependencyAndExclusionState() throws Exception {
        modules.register(ModuleManifest.builder("a").summary("A")
                .depends("b").excludes("c").build());
        modules.register(manifest("b"));
        modules.register(manifest("c"));
        int a = row(IrModuleDefs.IR_MODULE_MODULE, "a");
        Map<String, Object> dep = env.searchRead(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                List.of(List.of("module_id", "=", a)), List.of()).get(0);
        Map<String, Object> excl = env.searchRead(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                List.of(List.of("module_id", "=", a)), List.of()).get(0);
        Assert.eq(dep.get("state"), "uninstalled");
        Assert.eq(dep.get("depend_id"), row(IrModuleDefs.IR_MODULE_MODULE, "b"));
        Assert.eq(excl.get("state"), "uninstalled");
        Assert.eq(excl.get("exclusion_id"), row(IrModuleDefs.IR_MODULE_MODULE, "c"));
        modules.install("b", "c");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE_DEPENDENCY,
                ((Number) dep.get("id")).intValue(), "state"), "installed");
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE_EXCLUSION,
                ((Number) excl.get("id")).intValue(), "state"), "installed");
    }

    @Test("pending state buttons validate transitions and reject unknown states")
    public void pendingStateTransitions() throws Exception {
        modules.register(manifest("mrp"));
        int mrp = row(IrModuleDefs.IR_MODULE_MODULE, "mrp");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE, "button_install", List.of(List.of(mrp)));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to install");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE, "button_upgrade", List.of(List.of(mrp)));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to upgrade");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE, "button_uninstall", List.of(List.of(mrp)));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "to remove");
        Assert.throwsOf(IllegalArgumentException.class, () -> env.write(
                IrModuleDefs.IR_MODULE_MODULE, List.of(mrp), Map.of("state", "bogus")));
    }

    @Test("immediate buttons drive install, uninstall and upgrade")
    public void immediateButtons() throws Exception {
        modules.register(manifest("base_setup"));
        modules.register(manifest("mrp", "base_setup"));
        int mrp = row(IrModuleDefs.IR_MODULE_MODULE, "mrp");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE,
                "button_immediate_install", List.of(List.of(mrp)));
        Assert.isTrue(modules.installed().equals(List.of("base_setup", "mrp")));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "installed");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE,
                "button_immediate_upgrade", List.of(List.of(mrp)));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "installed");
        admin.handleRpc(env, IrModuleDefs.IR_MODULE_MODULE,
                "button_immediate_uninstall", List.of(List.of(mrp)));
        Assert.eq(modules.installed(), List.of("base_setup"));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, mrp, "state"), "uninstalled");
    }

    @Test("button_immediate_uninstall rejects installed dependents")
    public void immediateUninstallProtected() throws Exception {
        modules.register(manifest("base_setup"));
        modules.register(manifest("mrp", "base_setup"));
        modules.install("mrp");
        int base = row(IrModuleDefs.IR_MODULE_MODULE, "base_setup");
        Assert.throwsOf(IllegalStateException.class, () -> admin.handleRpc(env,
                IrModuleDefs.IR_MODULE_MODULE, "button_immediate_uninstall", List.of(List.of(base))));
        Assert.eq(env.read(IrModuleDefs.IR_MODULE_MODULE, base, "state"), "installed");
    }

    @Test("all_dependencies returns transitive direct-dependency map")
    public void allDependencies() throws Exception {
        modules.register(manifest("a", "b"));
        modules.register(manifest("b", "c"));
        modules.register(manifest("c"));
        @SuppressWarnings("unchecked")
        Map<String, List<String>> result = (Map<String, List<String>>) admin.handleRpc(env,
                IrModuleDefs.IR_MODULE_MODULE, "all_dependencies", List.of(List.of("a"))).result();
        Assert.eq(result.get("a"), List.of("b"));
        Assert.eq(result.get("b"), List.of("c"));
        Assert.eq(result.get("c"), List.of());
    }

    @Test("admin sync_ir_modules reports the projected row counts")
    public void adminSyncAction() throws Exception {
        modules.register(manifest("mrp"));
        Map<String, Object> out = admin.handle("sync_ir_modules", Map.of());
        Assert.notNull(out);
        Assert.eq(((Number) out.get("module")).intValue(), 1);
        Assert.eq(out.get("generation"), mgr.generation());
    }

    @Test("manifest excludes reject self-exclusion and duplicates")
    public void manifestExcludesValidation() {
        Assert.throwsOf(IllegalArgumentException.class, () -> ModuleManifest.builder("a")
                .excludes("a").build());
        Assert.throwsOf(IllegalArgumentException.class, () -> ModuleManifest.builder("a")
                .excludes("b", "b").build());
        ModuleManifest m = ModuleManifest.builder("a").summary("A")
                .shortDesc("Module A").author("Acme").license("AGPL-3")
                .application(true).excludes("b", "c").build();
        Assert.eq(m.excludes, List.of("b", "c"));
        Assert.eq(m.shortDesc, "Module A");
        Assert.eq(m.author, "Acme");
        Assert.eq(m.license, "AGPL-3");
        Assert.eq(m.application, true);
        Assert.eq(m.attributed().excludes, List.of("b", "c"));
    }

    @Test("default module license is AGPL-3 across manifests, addon packages and ir.module.module")
    public void defaultLicenseIsAgpl() throws Exception {
        Assert.eq("AGPL-3", ModuleManifest.builder("agpl_probe").build().license);
        Assert.eq("AGPL-3", ModuleManifest.builder("agpl_probe").license(null).build().license);
        Assert.eq("AGPL-3", env.reg.model(IrModuleDefs.IR_MODULE_MODULE)
                .fields.get("license").defaultValue);
        modules.register(manifest("agpl_probe"));
        Assert.eq("AGPL-3", env.read(IrModuleDefs.IR_MODULE_MODULE,
                row(IrModuleDefs.IR_MODULE_MODULE, "agpl_probe"), "license"));
        for (String addon : List.of("base", "project", "web"))
            Assert.eq("AGPL-3", jodoo.core.module.AddonPackage.manifest(addon).license);
    }
}
