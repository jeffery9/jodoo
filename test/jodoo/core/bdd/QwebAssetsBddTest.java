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
import jodoo.core.web.AssetBundleCompiler;
import jodoo.core.web.AssetPipeline;
import jodoo.core.web.EsModuleBundler;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.meta.RegistryManager;

import java.nio.file.Files;
import java.nio.file.Path;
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

    @Test("Given ir.asset records and XML asset directives for web.assets_backend; when the bundle request collects all associated records; then remove and replace apply first, sequence sorts the remainder and positional directives place files")
    @SuppressWarnings("unchecked")
    public void assetDirectivesAndIrAssetRecordsOrderBundle() throws Exception {
        WebApp web = app();
        String sdk = "/web/addons/web/static/sdk/";
        String runtime = "/web/addons/web/static/runtime/";
        List<AssetPipeline.Directive> records = List.of(
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "remove", sdk + "wasm.js", "", 1, true),
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "replace", sdk + "attachment.js",
                        sdk + "domain.js", 2, true),
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "prepend", sdk + "loader.js", "", 3, true),
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "before", sdk + "session.js",
                        sdk + "orm.js", 4, true),
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "after", sdk + "action.js",
                        sdk + "orm.js", 5, true),
                new AssetPipeline.Directive(AssetPipeline.BACKEND, "append", runtime + "bridge.js", "", 99, true));
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND, records);
        List<String> files = bundle.assets().stream().map(AssetPipeline.Asset::url).toList();
        eq("prepend inserts at the queue head", files.get(0), sdk + "loader.js");
        isTrue(!files.contains(sdk + "wasm.js"), "remove eliminates the target file");
        isTrue(!files.contains(sdk + "domain.js"), "replace removes the old target");
        isTrue(files.contains(sdk + "attachment.js"), "replace inserts the new file");
        isTrue(files.indexOf(sdk + "session.js") < files.indexOf(sdk + "orm.js"),
                "before inserts at the target's absolute position");
        isTrue(files.indexOf(sdk + "action.js") > files.indexOf(sdk + "orm.js"),
                "after inserts after the target's absolute position");
        isTrue(files.indexOf(sdk + "attachment.js") < files.indexOf(sdk + "reactive.js"),
                "replace keeps the target index under sequence ordering");

        jodoo.core.orm.Env env = web.env(jodoo.core.orm.Env.SUPERUSER_ID);
        env.create(jodoo.core.ir.IrDefs.IR_ASSET, Map.of(
                "name", "Remove reactive core", "bundle", AssetPipeline.BACKEND,
                "directive", "remove", "path", sdk + "reactive.js", "sequence", 1));
        Map<String, Object> descriptor = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null).body());
        List<Map<String, Object>> directives = (List<Map<String, Object>>) descriptor.get("directives");
        isTrue(directives.stream().anyMatch(d -> "remove".equals(d.get("directive"))
                        && (sdk + "reactive.js").equals(d.get("path"))),
                "manifest must expose collected ir.asset records");
        isTrue(!((List<?>) descriptor.get("js")).contains(sdk + "reactive.js"),
                "ir.asset records must affect the served bundle");
        throwsOf(IllegalArgumentException.class, () -> AssetPipeline.resolve(web.modules(),
                AssetPipeline.BACKEND, List.of(new AssetPipeline.Directive(AssetPipeline.BACKEND,
                        "after", sdk + "loader.js", sdk + "missing.js", 5, true))));
    }

    @Test("Given the resolved web.assets_backend bundle; when I request a compiled bundle; then physical files are minified, merged and returned from the local filesystem cache")
    public void compiledBundlesMinifyMergeAndCache() throws Exception {
        WebApp web = app();
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        String base = "/web/assets/" + AssetPipeline.BACKEND + "/" + bundle.version() + "/compiled.";
        WebApp.Response js = web.handle("GET", base + "js", null);
        eq(js.status(), 200);
        eq(js.contentType(), "application/javascript; charset=utf-8");
        isTrue(js.body().contains("sdk.Reactive"), "merged JS must include SDK sources");
        isTrue(js.body().contains("/* /web/addons/web/static/sdk/bus.js */"),
                "merged JS must record source provenance");
        eq("repeated requests must return cached content", js.body(),
                AssetBundleCompiler.content(bundle, "js"));
        Path cached = Path.of(System.getProperty(AssetBundleCompiler.CACHE_PROPERTY,
                AssetBundleCompiler.CACHE_DIR_DEFAULT),
                AssetPipeline.BACKEND + "." + bundle.version() + ".js");
        isTrue(Files.exists(cached), "compiled bundle must be cached on the local filesystem");
        eq(Files.readString(cached), js.body());
        eq(web.handle("GET", base + "css", null).status(), 200);
        eq(web.handle("GET", base + "xml", null).status(), 200);
        eq(web.handle("GET", base + "html", null).status(), 404);

        String minified = AssetBundleCompiler.minify(
                "var x = \"/* keep */\"; // drop\n/* block */\nvar y = 1;", "js");
        isTrue(minified.contains("/* keep */"), "string literals must survive minification");
        isTrue(!minified.contains("// drop") && !minified.contains("block"),
                "comments outside strings must be stripped");
        isTrue(AssetBundleCompiler.minify("a { color : red ; } /* c */", "css")
                .equals("a{color:red;}"), "CSS whitespace must be collapsed");
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null).body());
        @SuppressWarnings("unchecked")
        Map<String, Object> compiled = (Map<String, Object>) descriptor.get("compiled");
        eq(compiled.get("js"), base + "js");
    }

    @Test("Given JS assets declaring odoo.define modules and dependencies; when the bundler orders the final file list; then every dependency precedes its dependent file")
    public void jsAssetsOrderedByDefineDependencies() throws Exception {
        WebApp web = app();
        Map<String, List<String>> deps = new java.util.LinkedHashMap<>();
        deps.put("a", List.of("c"));
        deps.put("b", List.of("a"));
        deps.put("c", List.of());
        eq(AssetPipeline.topological(List.of("a", "b", "c"), deps), List.of("c", "a", "b"));
        deps.put("c", List.of("b"));
        throwsOf(IllegalArgumentException.class,
                () -> AssetPipeline.topological(List.of("a", "b", "c"), deps));

        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        List<AssetPipeline.Asset> js = bundle.assets().stream()
                .filter(a -> "js".equals(a.kind())).toList();
        int declarations = 0;
        Map<String, List<String>> graph = new java.util.LinkedHashMap<>();
        Map<String, AssetPipeline.Asset> byModule = new java.util.LinkedHashMap<>();
        for (AssetPipeline.Asset asset : js) {
            graph.put(asset.url(), new java.util.ArrayList<>());
            for (AssetPipeline.ModuleDecl decl : AssetPipeline.moduleDecls(asset)) {
                declarations++;
                byModule.putIfAbsent(decl.name(), asset);
            }
        }
        isTrue(declarations >= 6, "bundler must parse odoo.define declarations from JS files");
        isTrue(byModule.containsKey("web.runtime"), "sdk.define modules must be discovered");
        for (AssetPipeline.Asset asset : js)
            for (AssetPipeline.ModuleDecl decl : AssetPipeline.moduleDecls(asset))
                for (String dep : decl.deps()) {
                    AssetPipeline.Asset parent = byModule.get(dep);
                    if (parent != null) graph.get(asset.url()).add(parent.url());
                }
        eq("final JS order must satisfy the dependency graph",
                AssetPipeline.topological(js.stream().map(AssetPipeline.Asset::url).toList(), graph),
                js.stream().map(AssetPipeline.Asset::url).toList());
    }
}
