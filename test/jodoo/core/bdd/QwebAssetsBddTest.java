package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.AssetPipeline;
import jodoo.core.web.EsModuleBundler;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.meta.RegistryManager;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/qweb_assets.feature. */
public class QwebAssetsBddTest {
    private static WebApp app() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given the web addon installed with a data/assets.xml bundle; when I resolve the web.assets_backend bundle and its HTTP manifest; then the bundle lists declared static assets in order with a SHA-256 version, versioned asset routes return exact content with immutable cache headers, and the bundle tags link each asset with its version")
    public void backendBundleAndVersionedRoutes() throws Exception {
        WebApp web = app();
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        isTrue(bundle.version().matches("[a-f0-9]{16}"));
        isTrue(bundle.assets().size() > 30, String.valueOf(bundle.assets().size()));
        eq(bundle.assets().get(0).kind(), "css");
        eq(bundle.assets().get(0).addon(), "web");
        eq(bundle.assets().get(0).resource(), "static/app.css");
        isTrue(bundle.js().contains("/web/addons/web/static/sdk/arch.js"));

        WebApp.Response manifest = web.handle("GET",
                "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null);
        eq(manifest.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) jodoo.core.store.Json.parse(manifest.body());
        eq(body.get("version"), bundle.version());

        for (int i = 0; i < bundle.assets().size(); i++) {
            AssetPipeline.Asset asset = bundle.assets().get(i);
            WebApp.Response res = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                    + "/" + bundle.version() + "/" + i + "." + asset.kind(), null);
            eq("asset " + asset.url(), res.status(), 200);
            eq(res.body(), AddonPackage.text(asset.addon(), asset.resource()));
            eq(res.headers().get("Cache-Control"), "public, max-age=31536000, immutable");
        }
        String tags = bundle.tags();
        isTrue(tags.contains("<link rel=\"stylesheet\" href=\"/web/assets/"
                + AssetPipeline.BACKEND + "/" + bundle.version() + "/0.css\">"));
        isTrue(tags.contains("<script type=\"module\" src=\"/web/assets/"
                + AssetPipeline.BACKEND + "/" + bundle.version() + "/1.js\">"));
    }

    @Test("Given the web addon installed with a data/assets.xml bundle; when I request invalid bundle names, stale versions or out-of-range indices; then the routes return 404 or 400 and never read outside the addon static directory")
    public void hostileBundleReferencesRejected() throws Exception {
        WebApp web = app();
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        isTrue(web.handle("GET", "/web/assets/../manifest.json", null).status() >= 400);
        isTrue(web.handle("GET", "/web/assets/web.assets_backend/nope.json", null).status() >= 400);
        isTrue(web.handle("GET", "/web/assets/web.assets_backend/0000000000000000/0.css", null)
                .status() == 404);
        isTrue(web.handle("GET", "/web/assets/web.assets_backend/" + bundle.version()
                + "/9999.js", null).status() == 404);
        isTrue(web.handle("GET", "/web/assets/web.assets_backend/" + bundle.version()
                + "/0.js", null).status() == 404);
        isNull(AssetPipeline.content(web.modules(), AssetPipeline.BACKEND,
                bundle.version(), 0, "html"));
    }

    @Test("Given addons declaring client component JS, CSS and template XML in their manifests; when addons are installed and disabled; then all web assets follow install state in the bundle, ESM bundles and bootstrap descriptors")
    @SuppressWarnings("unchecked")
    public void addonManifestAssetsFollowInstallState() throws Exception {
        WebApp web = app();
        AssetPipeline.Bundle before = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        isTrue(before.assets().stream().noneMatch(a -> "todo".equals(a.addon())),
                "a disabled addon must not contribute assets");

        web.modules().register(AddonPackage.manifest("todo"));
        web.modules().install("todo");
        AssetPipeline.Bundle installed = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        isTrue(!installed.version().equals(before.version()), "bundle version follows install state");
        List<AssetPipeline.Asset> declared = AssetPipeline.addonManifestAssets(web.modules());
        isTrue(declared.stream().anyMatch(a -> "todo".equals(a.addon())
                        && "js".equals(a.kind()) && "static/src/js/todo_board.js".equals(a.resource())),
                "addon manifest JS must be discovered");
        isTrue(declared.stream().anyMatch(a -> "todo".equals(a.addon())
                        && "css".equals(a.kind()) && "static/src/css/todo_board.css".equals(a.resource())),
                "addon manifest CSS must be discovered");
        isTrue(declared.stream().anyMatch(a -> "todo".equals(a.addon())
                        && "xml".equals(a.kind()) && "static/src/xml/todo_board.xml".equals(a.resource())),
                "addon component template XML must be discovered");
        isTrue(installed.xml().contains("/web/addons/todo/static/src/xml/todo_board.xml"),
                "bundle descriptor must expose component templates");
        isTrue(!installed.tags().contains("todo_board.xml"),
                "QWeb templates are not executable script tags");
        for (AssetPipeline.Asset asset : declared)
            isTrue(installed.assets().contains(asset), "bundle must contain " + asset.url());

        int index = installed.indexOf("todo", "static/src/js/todo_board.js", "js");
        isTrue(index > 0, "declared JS must have a bundle index");
        WebApp.Response served = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                + "/" + installed.version() + "/" + index + ".js", null);
        eq(served.status(), 200);
        eq(served.body(), AddonPackage.text("todo", "static/src/js/todo_board.js"));
        int templateIndex = installed.indexOf("todo", "static/src/xml/todo_board.xml", "xml");
        isTrue(templateIndex > 0, "declared template must have a bundle index");
        WebApp.Response template = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                + "/" + installed.version() + "/" + templateIndex + ".xml", null);
        eq(template.status(), 200);
        eq(template.contentType(), "application/xml; charset=utf-8");
        isTrue(template.body().contains("t-name=\"todo.Board\""));

        AssetPipeline.ModuleManifest manifest = AssetPipeline.moduleManifest(
                web.modules(), AssetPipeline.BACKEND);
        isTrue(manifest.modules().stream().anyMatch(e -> e.name().startsWith("todo.app.")
                        && "static/src/js/todo_board.js".equals(e.resource())),
                "addon client component must be a declared module");
        isTrue(manifest.modules().stream().noneMatch(e -> e.resource().endsWith(".xml")),
                "template XML must not become an executable JS module");
        EsModuleBundler.Bundle app = EsModuleBundler.build(web.modules(), "web.app");
        isTrue(app.modules().stream().anyMatch(n -> n.startsWith("todo.app.")),
                "ESM web.app bundle must include addon client components");
        isTrue(app.source().contains("window.jodooComponents"), "bundle must embed the component source");

        Map<String, Object> boot = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/bootstrap", "uid=1").body());
        List<Map<String, Object>> assets = (List<Map<String, Object>>) boot.get("assets");
        isTrue(assets.stream().anyMatch(a -> "/web/addons/todo/static/src/js/todo_board.js"
                        .equals(a.get("path")))
                        && assets.stream().anyMatch(a -> "/web/addons/todo/static/src/xml/todo_board.xml"
                        .equals(a.get("path")) && "xml".equals(a.get("kind"))),
                "bootstrap descriptors must come from the installed bundle");

        web.modules().disable("todo");
        AssetPipeline.Bundle disabled = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        eq("disabling an addon restores the exact bundle", disabled.version(), before.version());
        isTrue(disabled.assets().stream().noneMatch(a -> "todo".equals(a.addon())));
        Map<String, Object> bootAfter = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/bootstrap", "uid=1").body());
        isTrue(((List<?>) bootAfter.get("assets")).isEmpty());
    }
}
