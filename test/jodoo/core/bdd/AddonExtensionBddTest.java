package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;
import jodoo.core.worker.WorkerDefs;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/addon_extension.feature. */
public class AddonExtensionBddTest {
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

    @Test("Given a registered extension addon that declares a field on res.partner; when the addon is installed through ModuleManager; then the composed partner model exposes the field and reads and writes it under the caller's ACL")
    public void addonAddsFieldToExistingCoreModel() throws Exception {
        isFalse(mgr.current().model("res.partner").fields.containsKey("loyalty_level"),
                "the core model must start without the addon field");
        long before = mgr.generation();
        eq(modules.install("extension_demo"), List.of("extension_demo"));
        isTrue(mgr.generation() > before, "install must publish a new generation");
        Model partner = mgr.current().model("res.partner");
        isTrue(partner.fields.containsKey("loyalty_level"), "additive field is missing");
        isTrue(partner.mods.contains("extension_demo"), "module attribution is missing");
        isTrue(mgr.current().defs().stream().anyMatch(d -> d.isExtension()
                && "extension_demo".equals(d.module)
                && "res.partner".equals(d.target())), "extension delta is missing");

        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada"));
        eq(env.read("res.partner", id, "loyalty_level"), 0);
        env.write("res.partner", List.of(id), Map.of("loyalty_level", 7));
        eq(env.read("res.partner", id, "loyalty_level"), 7);
        Env restricted = new Env(mgr.current(), store, 9, new AclService());
        throwsOf(AccessError.class, () -> restricted.write("res.partner", List.of(id),
                Map.of("loyalty_level", 9)));
        eq(env.read("res.partner", id, "loyalty_level"), 7);
    }

    @Test("Given the installed extension addon with a method layer on res.partner; when the inherited method is invoked through the composed registry; then the outermost addon layer delegates to the base layer and decorates its result")
    public void addonOverridesInheritedBaseMethodWithInvokeSuper() throws Exception {
        modules.install("extension_demo");
        eq(mgr.current().model("res.partner").methodChain("get_vat_label"),
                List.of("base", "extension_demo"));
        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada"));
        eq(env.invoke("res.partner", List.of(id), "get_vat_label"), "VAT/extension_demo");
    }

    @Test("Given an installed extension addon with a field, a method layer and a partner record; when the addon is uninstalled; then the field, method layer and addon module metadata are withdrawn while the partner record survives, and a fresh generation is published without the addon delta")
    public void uninstallWithdrawsExtensionDelta() throws Exception {
        modules.install("extension_demo");
        Env env = env();
        int id = env.create("res.partner", Map.of("name", "Ada", "loyalty_level", 4));
        long installed = mgr.generation();
        Registry withdrawn = modules.uninstall("extension_demo");
        eq(withdrawn.generation, installed + 1);
        isTrue(mgr.generation() > installed, "uninstall must publish a new generation");
        Model partner = mgr.current().model("res.partner");
        isFalse(partner.fields.containsKey("loyalty_level"), "additive field was not withdrawn");
        eq(partner.methodChain("get_vat_label"), List.of("base"));
        isFalse(partner.mods.contains("extension_demo"), "module metadata was not withdrawn");
        isFalse(mgr.current().defs().stream().anyMatch(d -> d.isExtension()
                && "extension_demo".equals(d.module)), "extension delta survived uninstall");
        notNull(store.get("res.partner", id), "the foreign model's records must survive");
        eq(modules.installed(), List.of());
        Env after = env();
        eq(after.read("res.partner", id, "name"), "Ada");
        eq(after.invoke("res.partner", List.of(id), "get_vat_label"), "VAT");
    }
}
