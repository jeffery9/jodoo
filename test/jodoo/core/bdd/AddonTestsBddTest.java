package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/addon_tests.feature. */
public class AddonTestsBddTest {
    private RegistryManager mgr;
    private Store store;
    private ModuleManager modules;
    private WebApp app;

    @Before
    public void setup() throws Exception {
        mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        AddonPackage.registerAll(modules);
        modules.install(WebBackend.NAME);
        modules.install("project");
        app = new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given an addon manifest with a [tests] section declaring Java and JavaScript test files; when test declarations are read through AddonPackage; then both ordered path lists are returned in deterministic addon order")
    public void manifestDeclaresAddonTests() {
        AddonPackage.TestPaths paths = AddonPackage.tests("project");
        eq(paths.java(), List.of("tests/java/jodoo/addons/project/ProjectAddonTest.java",
                "tests/java/jodoo/addons/project/ProjectManagementBddTest.java",
                "tests/java/jodoo/addons/project/ProjectSchedulingBddTest.java"));
        eq(paths.js(), List.of("tests/js/project.test.js"));
        eq(paths.features(), List.of("tests/features/project_management.feature",
                "tests/features/project_scheduling.feature"));
        isTrue(AddonPackage.testAddons().contains("project"), "project must contribute tests");
        isTrue(AddonPackage.testAddons().equals(
                AddonPackage.testAddons().stream().sorted().toList()),
                "discovery order must be deterministic");
    }

    @Test("Given a manifest declaring path traversal, absolute paths, symlink escapes or unknown extensions for Java, JavaScript and feature test declarations; when the test declarations are validated; then an IllegalArgumentException is raised and the registry generation is unchanged")
    public void hostileTestDeclarationsFailClosed() throws Exception {
        long before = mgr.generation();
        List<Map.Entry<String, String>> hostile = List.of(
                Map.entry("java", "tests/java/../ProjectAddonTest.java"),
                Map.entry("java", "/tests/java/ProjectAddonTest.java"),
                Map.entry("java", "tests/java/ProjectAddonTest.txt"),
                Map.entry("js", "tests/js/project.test.png"),
                Map.entry("java", "static/src/js/project_board.js"),
                Map.entry("java", "tests/java\\ProjectAddonTest.java"),
                Map.entry("js", "tests/js/../../etc/passwd"),
                Map.entry("features", "tests/features/../evil.feature"),
                Map.entry("features", "tests/features/evil.txt"),
                Map.entry("features", "static/evil.feature"),
                Map.entry("features", "tests/features\\evil.feature"));
        for (Map.Entry<String, String> entry : hostile) {
            String manifest = "[tests]\n" + entry.getKey() + " = [\"" + entry.getValue() + "\"]\n";
            try {
                AddonPackage.parseTestDeclarations("project", manifest);
                isTrue(false, "hostile test path accepted: " + entry.getValue());
            } catch (IllegalArgumentException expected) {
                // fail closed
            }
        }
        eq("registry generation unchanged", mgr.generation(), before);
    }

    @Test("Given the project addon is installed with declared Java and JavaScript tests; when the web app is asked for /web/addons/project/tests/...; then every test path returns 404 and no test source is copied into out/addons")
    public void addonTestsAreNotServedAsBrowserAssets() throws Exception {
        for (String path : AddonPackage.tests("project").java()) {
            eq(app.handle("GET", "/web/addons/project/" + path, null).status(), 404);
            isTrue(!Files.exists(Path.of("out/addons/project/" + path)),
                    "test source must not be copied into out/addons: " + path);
        }
        for (String path : AddonPackage.tests("project").js()) {
            eq(app.handle("GET", "/web/addons/project/" + path, null).status(), 404);
            isTrue(!Files.exists(Path.of("out/addons/project/" + path)),
                    "test source must not be copied into out/addons: " + path);
        }
    }

    @Test("Given addon packages declaring Java tests and BDD feature specifications; when test declarations are read through AddonPackage; then each declared Java test and feature file exists inside its addon package and the addon packages own their BDD features and tests outside the core test tree")
    public void addonPackagesOwnDeclaredFeaturesAndTests() {
        Map<String, List<String>> expectedFeatures = new LinkedHashMap<>();
        expectedFeatures.put("document", List.of(
                "tests/features/document_management.feature",
                "tests/features/document_workflow.feature"));
        expectedFeatures.put("hr", List.of("tests/features/hr_org_units.feature"));
        expectedFeatures.put("mail", List.of("tests/features/inbound_messages.feature",
                "tests/features/mail_components.feature"));
        expectedFeatures.put("message_center", List.of("tests/features/inbound_message_center.feature"));
        expectedFeatures.put("project", List.of("tests/features/project_management.feature",
                "tests/features/project_scheduling.feature"));
        for (Map.Entry<String, List<String>> entry : expectedFeatures.entrySet()) {
            String addon = entry.getKey();
            AddonPackage.TestPaths paths = AddonPackage.tests(addon);
            eq(addon + " features", paths.features(), entry.getValue());
            isFalse(paths.java().isEmpty(), addon + " must declare its Java tests");
            for (String path : paths.features())
                isTrue(Files.isRegularFile(Path.of("addons", addon, path)),
                        "declared feature file must exist inside " + addon + ": " + path);
            for (String path : paths.java())
                isTrue(Files.isRegularFile(Path.of("addons", addon, path)),
                        "declared Java test must exist inside " + addon + ": " + path);
        }
        for (String old : List.of("features/document_management.feature",
                "features/document_workflow.feature", "features/hr_org_units.feature",
                "features/inbound_messages.feature", "features/inbound_message_center.feature"))
            isFalse(Files.exists(Path.of(old)), "addon feature must not remain in the core tree: " + old);
        for (String moved : List.of("DocumentBddTest.java", "DocumentWorkflowBddTest.java",
                "HrOrgUnitBddTest.java", "InboundMessagesBddTest.java", "MailThreadBddTest.java",
                "InboundMessageCenterBddTest.java"))
            isFalse(Files.exists(Path.of("test/jodoo/core/bdd", moved)),
                    "addon test must not remain in the core tree: " + moved);
    }

    @Test("Given discovered addons with one installable=false manifest and one depending on a missing addon; when test addon names are resolved; then only installable addons with resolvable dependencies contribute tests")
    public void disabledOrUnresolvableAddonsAreExcluded() {
        Map<String, ModuleManifest> manifests = new LinkedHashMap<>();
        manifests.put("web", ModuleManifest.builder("web").build());
        manifests.put("alpha", ModuleManifest.builder("alpha").depends("web").build());
        manifests.put("beta", ModuleManifest.builder("beta").installable(false).build());
        manifests.put("gamma", ModuleManifest.builder("gamma").depends("missing_addon").build());
        eq("alphabetical order with only resolvable installable addons",
                AddonPackage.testAddonNames(List.of("alpha", "beta", "gamma", "web"), manifests::get),
                List.of("alpha", "web"));
    }
}
