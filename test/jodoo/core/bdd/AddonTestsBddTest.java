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
        modules.install("todo");
        app = new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given an addon manifest with a [tests] section declaring Java and JavaScript test files; when test declarations are read through AddonPackage; then both ordered path lists are returned in deterministic addon order")
    public void manifestDeclaresAddonTests() {
        AddonPackage.TestPaths paths = AddonPackage.tests("todo");
        eq(paths.java(), List.of("tests/java/jodoo/addons/todo/TodoAddonTest.java"));
        eq(paths.js(), List.of("tests/js/todo.test.js"));
        isTrue(AddonPackage.testAddons().contains("todo"), "todo must contribute tests");
        isTrue(AddonPackage.testAddons().equals(
                AddonPackage.testAddons().stream().sorted().toList()),
                "discovery order must be deterministic");
    }

    @Test("Given a manifest declaring path traversal, absolute paths, symlink escapes or unknown extensions; when the test declarations are validated; then an IllegalArgumentException is raised and the registry generation is unchanged")
    public void hostileTestDeclarationsFailClosed() throws Exception {
        long before = mgr.generation();
        List<Map.Entry<String, String>> hostile = List.of(
                Map.entry("java", "tests/java/../TodoAddonTest.java"),
                Map.entry("java", "/tests/java/TodoAddonTest.java"),
                Map.entry("java", "tests/java/TodoAddonTest.txt"),
                Map.entry("js", "tests/js/todo.test.png"),
                Map.entry("java", "static/src/js/todo_board.js"),
                Map.entry("java", "tests/java\\TodoAddonTest.java"),
                Map.entry("js", "tests/js/../../etc/passwd"));
        for (Map.Entry<String, String> entry : hostile) {
            String manifest = "[tests]\n" + entry.getKey() + " = [\"" + entry.getValue() + "\"]\n";
            try {
                AddonPackage.parseTestDeclarations("todo", manifest);
                isTrue(false, "hostile test path accepted: " + entry.getValue());
            } catch (IllegalArgumentException expected) {
                // fail closed
            }
        }
        eq("registry generation unchanged", mgr.generation(), before);
    }

    @Test("Given the todo addon is installed with declared Java and JavaScript tests; when the web app is asked for /web/addons/todo/tests/...; then every test path returns 404 and no test source is copied into out/addons")
    public void addonTestsAreNotServedAsBrowserAssets() throws Exception {
        for (String path : AddonPackage.tests("todo").java()) {
            eq(app.handle("GET", "/web/addons/todo/" + path, null).status(), 404);
            isTrue(!Files.exists(Path.of("out/addons/todo/" + path)),
                    "test source must not be copied into out/addons: " + path);
        }
        for (String path : AddonPackage.tests("todo").js()) {
            eq(app.handle("GET", "/web/addons/todo/" + path, null).status(), 404);
            isTrue(!Files.exists(Path.of("out/addons/todo/" + path)),
                    "test source must not be copied into out/addons: " + path);
        }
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
