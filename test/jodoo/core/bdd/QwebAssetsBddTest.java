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
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.meta.RegistryManager;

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
}
