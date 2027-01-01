package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleHook;
import jodoo.core.module.ModuleInfo;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;
import jodoo.core.http.RegistryPresets;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/modules.feature. */
public class ModulesBddTest {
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

    @Test("Given uninstallable and mutually exclusive modules; when I install them; then installable and exclusions gate installation")
    public void installableAndExclusionsGateInstall() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("blocked").installable(false).build());
        modules.register(ModuleManifest.builder("alpha").build());
        modules.register(ModuleManifest.builder("beta").excludes("alpha").build());
        Throwable err = throwsOf(IllegalArgumentException.class, () -> modules.install("blocked"));
        isTrue(err.getMessage().contains("not installable"), err.getMessage());
        eq(modules.info("blocked").state(), jodoo.core.module.ModuleState.UNINSTALLED);
        modules.install("alpha");
        Throwable conflict = throwsOf(IllegalStateException.class, () -> modules.install("beta"));
        isTrue(conflict.getMessage().contains("excludes"), conflict.getMessage());
        isFalse(modules.installed().contains("beta"));
        eq(r.mgr().generation(), 2L);
    }

    @Test("Given modules with different sequences; when I auto-install; then sequence orders peers before dependents")
    public void sequenceOrdersInstallation() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("late").sequence(20).autoInstall(true).build());
        modules.register(ModuleManifest.builder("early").sequence(5).autoInstall(true).build());
        modules.register(ModuleManifest.builder("child").depends("late").sequence(1)
                .autoInstall(true).build());
        eq(modules.installAuto(), List.of("early", "late", "child"));
    }

    @Test("Given the project addon installed; when I load demo data; then demo rows are created on demand")
    public void demoDataLoadsOnDemand() throws Exception {
        ProjectRuntime rt = projectRuntime();
        eq(rt.env().searchCount("project.task", Query.of()), 0);
        eq(rt.env().searchCount("project.project", Query.of()), 0);
        isTrue(rt.modules.installDemo("project") > 0);
        isTrue(rt.env().searchCount("project.task", Query.of()) > 0);
        isTrue(rt.env().searchCount("project.project", Query.of()) > 0);
        isTrue(rt.env().searchCount("project.service", Query.of()) > 0);
        isTrue(rt.env().searchCount("project.resource", Query.of()) > 0);
        isTrue(rt.env().searchCount("project.assignment", Query.of()) > 0);
    }

    @Test("Given XML data with noupdate; when I upgrade a module; then protected rows are preserved")
    public void noupdateProtectsUpgradedRows() throws Exception {
        Fixtures.Runtime r = meta();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("cfg")
                .data("protected", "res.partner", Map.of("name", "From data"), true)
                .build());
        modules.install("cfg");
        Env env = r.env();
        int row = jodoo.core.orm.XmlIds.find(env, "cfg.protected").resId();
        env.write("res.partner", List.of(row), Map.of("name", "Custom"));
        modules.upgrade("cfg");
        eq(env.read("res.partner", row, "name"), "Custom");
        isTrue(AddonPackage.parseXmlData(AddonPackage.ROOT + "project/",
                "security/project_security.xml", "project").stream().allMatch(d -> d.noupdate()));
    }

    @Test("Given a non-noupdate xmlid; when the module upgrade declares noupdate; then the target is preserved and the xmlid becomes noupdate")
    public void upgradePromotesNoupdateAndProtectsRow() throws Exception {
        Fixtures.Runtime r = meta();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("cfg2")
                .data("row", "res.partner", Map.of("name", "Original"))
                .build());
        modules.install("cfg2");
        Env env = r.env();
        int row = jodoo.core.orm.XmlIds.find(env, "cfg2.row").resId();
        env.write("res.partner", List.of(row), Map.of("name", "Custom"));
        modules.update(ModuleManifest.builder("cfg2")
                .data("row", "res.partner", Map.of("name", "From upgrade"), true)
                .build());
        eq(env.read("res.partner", row, "name"), "Custom");
        isTrue(jodoo.core.orm.XmlIds.find(env, "cfg2.row").noupdate());
    }

    @Test("Given a module with lifecycle hooks; when I install and uninstall; then hooks run in order")
    public void lifecycleHooksRunInOrder() throws Exception {
        Fixtures.Runtime r = meta();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        List<String> log = new ArrayList<>();
        ModuleHook hook = new ModuleHook() {
            @Override public void preInit(Env env) { log.add("pre"); }
            @Override public void postInit(Env env) {
                log.add("post:" + env.searchCount("res.partner", Query.of()));
            }
            @Override public void uninstall(Env env) { log.add("uninstall"); }
        };
        modules.register(ModuleManifest.builder("hooked")
                .hooks(List.of(hook))
                .data("hooked.row", "res.partner", Map.of("name", "Hook data"))
                .build());
        modules.install("hooked");
        eq(log, List.of("pre", "post:1"));
        modules.uninstall("hooked");
        eq(log, List.of("pre", "post:1", "uninstall"));
    }

    @Test("Given the project addon; when I inspect manifest, module info and /web/apps; then catalog fields and the root-menu app are exposed")
    public void odooCatalogMetadataExposed() throws Exception {
        ProjectRuntime rt = projectRuntime();
        ModuleManifest manifest = AddonPackage.manifest("project");
        isTrue(manifest.installable);
        eq(manifest.sequence, 100);
        eq(manifest.icon, "icons/icon.png");
        isTrue(!manifest.demo.isEmpty());
        ModuleInfo info = rt.modules.info("project");
        eq(info.sequence(), 100);
        eq(info.icon(), "icons/icon.png");
        isTrue(info.installable());
        Map<String, Object> out = Json.object(rt.app.handle("GET", "/web/apps", null).body());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> apps = (List<Map<String, Object>>) out.get("apps");
        Map<String, Object> project = apps.stream()
                .filter(a -> "Project Management".equals(a.get("name")))
                .findFirst().orElse(null);
        notNull(project, "the root menu is the application entry");
        eq(project.get("xmlid"), "project.menu_project");
        eq(project.get("webIcon"), "lucide:briefcase");
        eq(String.valueOf(project.get("id")), String.valueOf(project.get("menuId")));
        isTrue(apps.stream().noneMatch(a -> "project".equals(a.get("name"))),
                "module names are not app names");
    }

    @Test("Given a base runtime; when I install a module with a model, create a record and uninstall it; then the record is gone after reinstall")
    public void uninstallClearsOwnedModelRows() throws Exception {
        Fixtures.Runtime r = base();
        ModuleManager modules = new ModuleManager(r.mgr(), r.store());
        modules.register(ModuleManifest.builder("data_mod")
                .model(ModelDef.define("data_mod", "x.note")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .build())
                .build());
        modules.install("data_mod");
        int id = new Env(r.mgr().current(), r.store())
                .create("x.note", Map.of("name", "Transient"));
        notNull(r.store().get("x.note", id));
        modules.uninstall("data_mod");
        isNull(r.store().get("x.note", id));
        modules.install("data_mod");
        isTrue(new Env(r.mgr().current(), r.store())
                .searchRead("x.note", List.of(), List.of()).isEmpty());
    }

    @Test("Given a runtime with the project addon installed; when I uninstall or install the project addon and restore the module catalog from the store; then the persisted state survives a restart without forcing auto_install")
    public void restoreModuleStateFromStore() throws Exception {
        ProjectRuntime r = projectRuntime();
        isTrue(r.modules().installed().contains("project"));
        r.modules().uninstall("project");

        RegistryManager secondMgr = RegistryPresets.withResModels(WorkerDefs.defs());
        new MetaAdmin(secondMgr, r.store(), jodoo.core.orm.EnvRecordOps.factory(secondMgr, r.store()));
        ModuleManager second = new ModuleManager(secondMgr, r.store());
        WebBackend.installAuto(second);
        AddonPackage.registerAll(second);
        second.restore(r.store());
        isTrue(!second.installed().contains("project"), "explicitly uninstalled auto_install module stays disabled");
        isTrue(secondMgr.current().model("project.task") == null);

        new ModuleMetaAdmin(secondMgr, r.store(), second);
        second.install("project");
        RegistryManager thirdMgr = RegistryPresets.withResModels(WorkerDefs.defs());
        new MetaAdmin(thirdMgr, r.store(), jodoo.core.orm.EnvRecordOps.factory(thirdMgr, r.store()));
        ModuleManager third = new ModuleManager(thirdMgr, r.store());
        WebBackend.installAuto(third);
        AddonPackage.registerAll(third);
        third.restore(r.store());
        isTrue(third.installed().contains("project"));
        notNull(thirdMgr.current().model("project.task"));
    }

    @Test("Given a persisted store with installed module data; when a fresh ModuleManager restores the catalog; then seeded menu and action rows are not duplicated")
    public void restoreDoesNotDuplicateModuleData() throws Exception {
        ProjectRuntime r = projectRuntime();
        int menusBefore = r.store().ids("ir.ui.menu").size();
        int actionsBefore = r.store().ids("ir.actions.act_window").size();
        isTrue(menusBefore > 0 && actionsBefore > 0, "seeded module data must exist");

        RegistryManager secondMgr = RegistryPresets.withResModels(WorkerDefs.defs());
        new MetaAdmin(secondMgr, r.store(), jodoo.core.orm.EnvRecordOps.factory(secondMgr, r.store()));
        ModuleManager second = new ModuleManager(secondMgr, r.store());
        WebBackend.installAuto(second);
        AddonPackage.registerAll(second);
        second.restore(r.store());
        eq(r.store().ids("ir.ui.menu").size(), menusBefore);
        eq(r.store().ids("ir.actions.act_window").size(), actionsBefore);
    }

    @Test("Given a module owning x.a and another model referencing it with set_null, cascade and restrict; "
            + "when I uninstall the module with set_null and cascade references; "
            + "then external references are cleared or cascaded while owned rows are deleted; "
            + "and a restrict reference blocks the uninstall and leaves the module installed")
    public void uninstallPropagatesOndeleteToExternalReferences() throws Exception {
        Store store = new MemoryStore();
        RegistryManager mgr = RegistryPresets.withResModels(List.of(
                ModelDef.define("ext", "x.a")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .build(),
                ModelDef.define("ext", "x.ref")
                        .field(FieldDef.of("a_null_id", FieldType.MANY2ONE)
                                .comodel("x.a").ondelete("set_null").build())
                        .field(FieldDef.of("a_cascade_id", FieldType.MANY2ONE)
                                .comodel("x.a").ondelete("cascade").build())
                        .field(FieldDef.of("a_restrict_id", FieldType.MANY2ONE)
                                .comodel("x.a").ondelete("restrict").build())
                        .build()));
        ModuleManager modules = new ModuleManager(mgr, store);
        modules.register(ModuleManifest.builder("owner_mod")
                .data("row_null", "x.a", Map.of("name", "A-null"))
                .data("row_cascade", "x.a", Map.of("name", "A-cascade"))
                .data("row_restrict", "x.a", Map.of("name", "A-restrict"))
                .build());
        modules.install("owner_mod");
        Env env = new Env(mgr.current(), store);
        int aNull = env.search("x.a", List.of(List.of("name", "=", "A-null"))).get(0);
        int aCascade = env.search("x.a", List.of(List.of("name", "=", "A-cascade"))).get(0);
        int aRestrict = env.search("x.a", List.of(List.of("name", "=", "A-restrict"))).get(0);
        int ref1 = env.create("x.ref", Map.of("a_null_id", aNull));
        int ref2 = env.create("x.ref", Map.of("a_cascade_id", aCascade));

        // RESTRICT from an external reference must abort the entire uninstall.
        int ref3 = env.create("x.ref", Map.of("a_restrict_id", aRestrict));
        long generation = mgr.generation();
        Throwable err = throwsOf(IllegalStateException.class, () -> modules.uninstall("owner_mod"));
        isTrue(err.getMessage().contains("cannot delete"), err.getMessage());
        isTrue(modules.installed().contains("owner_mod"));
        eq(mgr.generation(), generation);
        notNull(store.get("x.a", aNull));
        eq(store.get("x.ref", ref3).get("a_restrict_id"), aRestrict);

        env.unlink("x.ref", List.of(ref3));
        modules.uninstall("owner_mod");
        isNull(store.get("x.a", aNull));
        isNull(store.get("x.a", aCascade));
        isNull(store.get("x.a", aRestrict));
        isNull(store.get("x.ref", ref1).get("a_null_id"));
        isNull(store.get("x.ref", ref2));
    }

    private static ProjectRuntime projectRuntime() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(WorkerDefs.defs());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        WebBackend.installAuto(modules);
        WebApp app = new WebApp(mgr, store, modules, new AclService());
        AddonPackage.installAuto(modules);
        return new ProjectRuntime(mgr, store, modules, app, new Env(mgr.current(), store));
    }

    private record ProjectRuntime(RegistryManager mgr, Store store, ModuleManager modules,
                               WebApp app, Env env) {}
}
