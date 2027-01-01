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
import java.util.ArrayList;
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

    private static String text(WebApp.Response res) {
        return new String(res.bytes(), java.nio.charset.StandardCharsets.UTF_8);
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
        isTrue(before.assets().stream().noneMatch(a -> "project".equals(a.addon())),
                "a disabled addon must not contribute assets");

        web.modules().register(AddonPackage.manifest("project"));
        web.modules().install("project");
        AssetPipeline.Bundle installed = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        isTrue(!installed.version().equals(before.version()), "bundle version follows install state");
        List<AssetPipeline.Asset> declared = AssetPipeline.addonManifestAssets(web.modules());
        isTrue(declared.stream().anyMatch(a -> "project".equals(a.addon())
                        && "js".equals(a.kind()) && "static/src/js/project_board.js".equals(a.resource())),
                "addon manifest JS must be discovered");
        isTrue(declared.stream().anyMatch(a -> "project".equals(a.addon())
                        && "css".equals(a.kind()) && "static/src/css/project_board.css".equals(a.resource())),
                "addon manifest CSS must be discovered");
        isTrue(declared.stream().anyMatch(a -> "project".equals(a.addon())
                        && "xml".equals(a.kind()) && "static/src/xml/project_board.xml".equals(a.resource())),
                "addon component template XML must be discovered");
        isTrue(installed.xml().contains("/web/addons/project/static/src/xml/project_board.xml"),
                "bundle descriptor must expose component templates");
        isTrue(installed.xml().contains("/web/addons/project/static/src/xml/project_gantt.xml"),
                "bundle descriptor must expose gantt templates");
        isTrue(!installed.tags().contains("project_board.xml"),
                "QWeb templates are not executable script tags");
        for (AssetPipeline.Asset asset : declared)
            isTrue(installed.assets().contains(asset), "bundle must contain " + asset.url());

        int index = installed.indexOf("project", "static/src/js/project_board.js", "js");
        isTrue(index > 0, "declared JS must have a bundle index");
        WebApp.Response served = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                + "/" + installed.version() + "/" + index + ".js", null);
        eq(served.status(), 200);
        eq(served.body(), AddonPackage.text("project", "static/src/js/project_board.js"));
        int templateIndex = installed.indexOf("project", "static/src/xml/project_board.xml", "xml");
        isTrue(templateIndex > 0, "declared template must have a bundle index");
        WebApp.Response template = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                + "/" + installed.version() + "/" + templateIndex + ".xml", null);
        eq(template.status(), 200);
        eq(template.contentType(), "application/xml; charset=utf-8");
        isTrue(template.body().contains("t-name=\"project.Board\""));

        AssetPipeline.ModuleManifest manifest = AssetPipeline.moduleManifest(
                web.modules(), AssetPipeline.BACKEND);
        isTrue(manifest.modules().stream().anyMatch(e -> e.name().startsWith("project.app.")
                        && "static/src/js/project_board.js".equals(e.resource())),
                "addon client component must be a declared module");
        isTrue(manifest.modules().stream().noneMatch(e -> e.resource().endsWith(".xml")),
                "template XML must not become an executable JS module");
        EsModuleBundler.Bundle app = EsModuleBundler.build(web.modules(), "web.app");
        isTrue(app.modules().stream().anyMatch(n -> n.startsWith("project.app.")),
                "ESM web.app bundle must include addon client components");
        isTrue(app.source().contains("window.jodooComponents"), "bundle must embed the component source");

        Map<String, Object> boot = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/bootstrap", "uid=1").body());
        List<Map<String, Object>> assets = (List<Map<String, Object>>) boot.get("assets");
        isTrue(assets.stream().anyMatch(a -> "/web/addons/project/static/src/js/project_board.js"
                        .equals(a.get("path"))),
                "bootstrap descriptors must come from the installed bundle");
        isTrue(assets.stream().noneMatch(a -> "xml".equals(a.get("kind"))
                        || "scss".equals(a.get("kind"))),
                "templates use the qweb controller and scss is compiled into css");
        eq(boot.get("qweb"), AssetPipeline.QWEB_ROUTE + installed.version());
        Map<String, Object> compiled = (Map<String, Object>) boot.get("compiled");
        isTrue(String.valueOf(compiled.get("css")).contains("?checksum="),
                "compiled CSS URL must carry the attachment checksum");

        web.modules().disable("project");
        AssetPipeline.Bundle disabled = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        eq("disabling an addon restores the exact bundle", disabled.version(), before.version());
        isTrue(disabled.assets().stream().noneMatch(a -> "project".equals(a.addon())));
        Map<String, Object> bootAfter = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/bootstrap", "uid=1").body());
        isTrue(((List<?>) bootAfter.get("assets")).isEmpty());
    }

    @Test("Given ir.asset records and XML asset directives for web.assets_backend; when the bundle request collects all associated records; then declaration level, manifest order, sequence and positional directives determine the file list")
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
        isTrue(files.indexOf(sdk + "attachment.js") < files.indexOf(sdk + "expr.js"),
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
        throwsOf(IllegalArgumentException.class, () -> AssetPipeline.resolve(web.modules(),
                AssetPipeline.BACKEND, List.of(new AssetPipeline.Directive(AssetPipeline.BACKEND,
                        "remove", "", sdk + "missing.js", 1, true))));
        isTrue(jodoo.core.ir.IrDefs.ASSET_DIRECTIVES.size() == 7
                        && jodoo.core.ir.IrDefs.ASSET_DIRECTIVES.contains("include"),
                "Odoo 19 supports seven asset directives including include");
    }

    @Test("Given a bundle that includes a child bundle; when the server assembles the file list; then include reuses the child declarations and the module manifest sees both bundles")
    public void includeDirectiveReusesChildBundle() throws Exception {
        WebApp web = app();
        eq(AssetPipeline.includedBundles(web.modules(), AssetPipeline.BACKEND),
                List.of(AssetPipeline.BACKEND, "web.assets_common"));
        AssetPipeline.Bundle child = AssetPipeline.resolve(web.modules(), "web.assets_common");
        eq(child.js(), List.of("/web/addons/web/static/app.js"));
        AssetPipeline.Bundle backend = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        eq(backend.js().get(backend.js().size() - 1), "/web/addons/web/static/app.js");
        isTrue(AssetPipeline.moduleManifest(web.modules(), AssetPipeline.BACKEND)
                        .modules().stream().anyMatch(e -> "web.app".equals(e.name())),
                "included bundle modules must remain in the module manifest");
        throwsOf(IllegalArgumentException.class, () -> AssetPipeline.resolve(web.modules(),
                AssetPipeline.BACKEND, List.of(new AssetPipeline.Directive(AssetPipeline.BACKEND,
                        "include", AssetPipeline.BACKEND, "", 1, true))));
    }

    @Test("Given the resolved web.assets_backend bundle; when I request compiled js/css and the qweb controller; then products live in ir.attachment with checksum URLs, debug=assets skips minification, SCSS compiles to CSS and XML templates are concatenated unminified")
    @SuppressWarnings("unchecked")
    public void compiledBundlesUseAttachmentChecksums() throws Exception {
        WebApp web = app();
        web.modules().register(AddonPackage.manifest("project"));
        web.modules().install("project");
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        String base = "/web/assets/" + AssetPipeline.BACKEND + "/" + bundle.version() + "/compiled.";
        WebApp.Response js = web.handle("GET", base + "js", null);
        eq(js.status(), 200);
        eq(js.contentType(), "application/javascript; charset=utf-8");
        isTrue(text(js).contains("sdk.Reactive"), "merged JS must include SDK sources");
        isTrue(text(js).contains("/* /web/addons/web/static/sdk/bus.js */"),
                "merged JS must record source provenance");
        eq("compiled bytes must be the ir.attachment product",
                text(js),
                AssetBundleCompiler.content(bundle, "js", false));
        WebApp.Response debug = web.handle("GET", base + "js", "debug=assets");
        eq(debug.status(), 200);
        isTrue(text(debug).contains("/**"), "debug=assets must serve unminified sources");
        eq("debug=assets skips minification", text(debug),
                AssetBundleCompiler.content(bundle, "js", true));

        String minified = AssetBundleCompiler.minify(
                "var x = \"/* keep */\"; // drop\n/* block */\nvar y = 1;", "js");
        isTrue(minified.contains("/* keep */"), "string literals must survive minification");
        isTrue(!minified.contains("// drop") && !minified.contains("block"),
                "comments outside strings must be stripped");
        isTrue(AssetBundleCompiler.minify("a { color : red ; } /* c */", "css")
                .equals("a{color:red;}"), "CSS whitespace must be collapsed");
        eq("XML templates are never minified",
                AssetBundleCompiler.minify("<t>\n  <x/>\n</t>", "xml"), "<t>\n  <x/>\n</t>");

        Map<String, Object> descriptor = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null).body());
        Map<String, Object> compiled = (Map<String, Object>) descriptor.get("compiled");
        Map<String, Object> attachments = (Map<String, Object>) descriptor.get("attachments");
        isTrue(String.valueOf(compiled.get("js")).startsWith(base + "js?checksum="),
                "compiled URL must carry the attachment checksum");
        Map<String, Object> jsRef = (Map<String, Object>) attachments.get("js");
        isTrue(((Number) jsRef.get("attachment_id")).intValue() > 0,
                "compiled bundle must be an ir.attachment row");
        String checksumQuery = String.valueOf(compiled.get("js"))
                .substring(String.valueOf(compiled.get("js")).indexOf('?') + 1);
        eq("checksum URL returns the same product",
                text(web.handle("GET", base + "js", checksumQuery)), text(js));
        eq(web.handle("GET", base + "js", "checksum=00000000000000000000000000000000").status(), 404);
        eq(web.handle("GET", base + "html", null).status(), 404);
        eq(web.handle("GET", base + "xml", null).status(), 404);
        isTrue(!Files.exists(Path.of("out/assets-cache")),
                "compiled bundles are not cached on the local filesystem");
        List<Map<String, Object>> rows = web.env(jodoo.core.orm.Env.SUPERUSER_ID).searchRead(
                jodoo.core.ir.AttachmentService.MODEL,
                List.of(List.of("name", "=", jsRef.get("name"))), List.of("id", "checksum"));
        isTrue(rows.size() == 1, "attachment row must exist for the compiled js bundle");
        eq(rows.get(0).get("checksum"), jsRef.get("checksum"));

        WebApp.Response css = web.handle("GET", base + "css", null);
        eq(css.status(), 200);
        isTrue(text(css).contains(".o_project_board{color:#017e84;}"),
                "SCSS variables must compile into CSS");
        isTrue(text(css).contains(".o_project_board.o_done{opacity:0.6;}"),
                "SCSS nesting and the & selector must compile into CSS");
        int scssIndex = bundle.indexOf("project", "static/src/scss/project_board.scss", "scss");
        WebApp.Response scss = web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND
                + "/" + bundle.version() + "/" + scssIndex + ".css", null);
        eq(scss.status(), 200);
        isTrue(scss.body().contains("#017e84") && !scss.body().contains("$brand"),
                "versioned scss route returns compiled CSS");

        WebApp.Response qweb = web.handle("GET", bundle.qwebUrl(), null);
        eq(qweb.status(), 200);
        eq(qweb.contentType(), "application/xml; charset=utf-8");
        isTrue(qweb.body().contains("t-name=\"project.Board\""), "qweb controller merges templates");
        isTrue(qweb.body().contains("\n  <t t-name=\"project.Board\""),
                "XML templates must keep their original whitespace");
        eq("qweb output is a plain concatenation", qweb.body(), AssetBundleCompiler.qweb(bundle));
        org.w3c.dom.Document qwebDoc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(qweb.body())));
        eq("qweb output must be one well-formed XML document",
                qwebDoc.getDocumentElement().getTagName(), "templates");
        int named = 0;
        org.w3c.dom.NodeList nodes = qwebDoc.getElementsByTagName("t");
        for (int i = 0; i < nodes.getLength(); i++)
            if (((org.w3c.dom.Element) nodes.item(i)).hasAttribute("t-name")) named++;
        eq("all named addon templates must be merged", named, 59);
        isTrue(qweb.body().contains("t-name=\"web.FormView\"")
                        && qweb.body().contains("t-name=\"web.ListView\"")
                        && qweb.body().contains("t-name=\"web.KanbanView\"")
                        && qweb.body().contains("t-name=\"web.FieldChar\"")
                        && qweb.body().contains("t-name=\"web.FieldX2many\""),
                "web addon registers its view and field component templates");
        eq(web.handle("GET", AssetPipeline.QWEB_ROUTE + "0000000000000000", null).status(), 404);
    }

    @Test("Given QWeb templates declared by all addons; when the XML assets are parsed; then every template file is well-formed XML so self-closing t elements never nest following siblings")
    public void allAddonQwebTemplatesAreWellFormedXml() throws Exception {
        List<Path> xmls = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(Path.of("addons"))) {
            paths.filter(p -> p.toString().endsWith(".xml")
                    && p.toString().contains("/static/src/xml/")).forEach(xmls::add);
        }
        isTrue(xmls.size() >= 8, "declared addon QWeb template files must be discovered");
        javax.xml.parsers.DocumentBuilderFactory factory =
                javax.xml.parsers.DocumentBuilderFactory.newInstance();
        for (Path xml : xmls) {
            try {
                org.w3c.dom.Document doc = factory.newDocumentBuilder().parse(xml.toFile());
                eq("QWeb template file must be well-formed XML: " + xml,
                        doc.getDocumentElement().getTagName(), "templates");
            } catch (Exception e) {
                isTrue(false, "QWeb template file must be well-formed XML: " + xml + " -> " + e);
            }
        }
    }

    @Test("Given all QWeb-declaring addons installed; when the merged qweb bundle is served; then XML declarations and nested templates wrappers are stripped so self-closing t elements survive browser XML parsing")
    public void mergedQwebBundleStaysWellFormedWithEveryAddon() throws Exception {
        WebApp web = app();
        web.modules().register(AddonPackage.manifest("base"));
        web.modules().register(AddonPackage.manifest("hr"));
        for (String name : List.of("project", "contacts", "mail", "ai", "document", "message_center")) {
            web.modules().register(AddonPackage.manifest(name));
            web.modules().install(name);
        }
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        String merged = AssetBundleCompiler.qweb(bundle);
        isTrue(!merged.contains("<?xml"), "merged qweb must not contain an XML declaration");
        isTrue(!merged.substring(merged.indexOf("<templates>") + 11).contains("<templates"),
                "merged qweb must have a single templates root");
        org.w3c.dom.Document doc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .newDocumentBuilder().parse(new org.xml.sax.InputSource(new java.io.StringReader(merged)));
        eq("merged qweb must be well-formed XML", doc.getDocumentElement().getTagName(), "templates");
        int named = 0;
        org.w3c.dom.NodeList nodes = doc.getElementsByTagName("t");
        for (int i = 0; i < nodes.getLength(); i++)
            if (((org.w3c.dom.Element) nodes.item(i)).hasAttribute("t-name")) named++;
        isTrue(named >= 90, "merged qweb must include every addon template: " + named);
        isTrue(merged.contains("required=\"required\""),
                "document composer input must use XML attribute syntax");
    }

    @Test("Given JS files declaring module dependencies; when the bundler assembles the file list; then the order comes only from declarations and the browser loader resolves dependencies")
    public void jsAssetsKeepDeclarativeOrder() throws Exception {
        WebApp web = app();
        String source = Files.readString(Path.of("src/jodoo/core/web/AssetPipeline.java"));
        for (String token : List.of("orderByDependencies", "topological(", "odoo.define"))
            isTrue(!source.contains(token), "bundler must not build a JS dependency graph: " + token);
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        List<String> declared = new ArrayList<>();
        java.util.regex.Matcher scripts = java.util.regex.Pattern
                .compile("<script src=\"(/web/addons/[^\"]+)\"").matcher(
                        AddonPackage.text("web", "data/assets.xml"));
        while (scripts.find()) declared.add(scripts.group(1));
        eq("JS order must follow manifest declaration order",
                bundle.js().stream().filter(u -> !u.endsWith("/sdk/index.js")).toList(), declared);
        AssetPipeline.Bundle reordered = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND,
                List.of(new AssetPipeline.Directive(AssetPipeline.BACKEND, "prepend",
                        "/web/addons/web/static/app.js", "", 1, true)));
        eq("declarative prepend wins over module dependencies",
                reordered.js().get(0), "/web/addons/web/static/app.js");
    }

    @Test("Given the web addon manifest and static index.html; when both declare browser scripts; then every declared SDK and runtime script appears in the same order so no module becomes dead code")
    public void indexHtmlLoadsEveryDeclaredWebScript() throws Exception {
        String manifestText = AddonPackage.text("web", "manifest.toml");
        List<String> declared = new ArrayList<>();
        java.util.regex.Matcher entries = java.util.regex.Pattern
                .compile("\"static/((?:sdk|runtime)/[^\"]+\\.js)\"").matcher(manifestText);
        while (entries.find()) {
            String path = "/web/" + entries.group(1);
            if (path.startsWith("/web/runtime/")) declared.add(path);
        }
        List<String> loaded = new ArrayList<>();
        java.util.regex.Matcher scripts = java.util.regex.Pattern
                .compile("^import \"\\./([^\"]+)\\.js\";$", java.util.regex.Pattern.MULTILINE)
                .matcher(AddonPackage.text("web", "static/runtime/index.js"));
        while (scripts.find()) loaded.add("/web/runtime/" + scripts.group(1) + ".js");
        eq("runtime module entry must import every declared runtime script in order",
                declared.subList(0, declared.size() - 1), loaded);
        isTrue(AddonPackage.text("web", "static/index.html")
                        .contains("<script type=\"module\" src=\"/web/sdk/index.js\"></script>")
                && AddonPackage.text("web", "static/index.html")
                        .contains("<script type=\"module\" src=\"/web/runtime/index.js\"></script>"),
                "index.html must load the native ES module SDK and runtime entries");
        isTrue(AddonPackage.text("web", "static/index.html").contains("/web/app.js"),
                "index.html must load app.js last");
    }

    @Test("Given the web addon declaring an [assets] table in manifest.toml; when the backend bundle resolves; then ordered path lists, inferred kinds and inline-table directives replace XML asset declarations")
    public void webAddonDeclaresBundlesInItsManifest() throws Exception {
        WebApp web = app();
        String manifestText = AddonPackage.text("web", "manifest.toml");
        isTrue(manifestText.contains("[assets]") && manifestText.contains("\"web.assets_backend\" = ["),
                "bundles must be keys of the assets table");
        isTrue(manifestText.contains("\n    \"static/sdk/bus.js\","),
                "paths must be an ordered, readable list");
        isTrue(!manifestText.contains("assets.\"web.assets_backend\"."),
                "kinds must not be encoded in manifest keys");
        List<AddonPackage.Asset> declared = AddonPackage.assets("web");
        isTrue(declared.stream().anyMatch(a -> "web.assets_backend".equals(a.bundle())
                        && "append".equals(a.directive()) && "css".equals(a.kind())
                        && "static/app.css".equals(a.path())),
                "web shell assets must come from the assets table with inferred kinds");
        isTrue(declared.stream().anyMatch(a -> "web.assets_backend".equals(a.bundle())
                        && "include".equals(a.directive()) && a.kind().isEmpty()
                        && "web.assets_common".equals(a.path()) && a.target().isEmpty()),
                "include must be an inline-table directive, not a kind");
        isTrue(declared.stream().anyMatch(a -> "web.assets_common".equals(a.bundle())
                        && "js".equals(a.kind()) && "static/app.js".equals(a.path())),
                "child bundle must declare app.js");
        isTrue(declared.stream().filter(a -> "web.assets_backend".equals(a.bundle())
                        && "js".equals(a.kind())).count() >= 37,
                "every shell script must be declared in the manifest");
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        eq("the first asset still comes from the assets table",
                bundle.assets().get(0).resource(), "static/app.css");
        eq("the included bundle still supplies app.js last",
                bundle.js().get(bundle.js().size() - 1), "/web/addons/web/static/app.js");
        List<Map<String, Object>> descriptors = AssetPipeline.addonAssetDescriptors(web.modules());
        isTrue(descriptors.isEmpty(), "shell resources must not be reloaded through bootstrap");
        Map<String, Object> manifest = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null).body());
        List<Map<String, Object>> files = (List<Map<String, Object>>) manifest.get("files");
        eq("descriptor files must expose every bundle asset", files.size(), bundle.assets().size());
        eq(files.get(0).get("route"), "/web/assets/" + AssetPipeline.BACKEND + "/"
                + bundle.version() + "/0.css");
    }

    @Test("Given an active ir.asset record; when manifest, versioned, shortcut, qweb and bootstrap routes are requested; then every route resolves the same record-aware bundle")
    public void irAssetRecordsApplyToEveryBundleRoute() throws Exception {
        WebApp web = app();
        jodoo.core.orm.Env env = web.env(jodoo.core.orm.Env.SUPERUSER_ID);
        env.create(jodoo.core.ir.IrDefs.IR_ASSET, Map.of(
                "name", "Remove wasm kernel", "bundle", AssetPipeline.BACKEND,
                "directive", "remove", "path", "/web/addons/web/static/sdk/wasm.js", "sequence", 1));
        Map<String, Object> descriptor = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null).body());
        String version = String.valueOf(descriptor.get("version"));
        List<Map<String, Object>> files = (List<Map<String, Object>>) descriptor.get("files");
        Map<String, Object> bus = files.stream().filter(f -> "static/sdk/bus.js"
                .equals(String.valueOf(f.get("url")).replace("/web/addons/web/", "")))
                .findFirst().orElseThrow();
        WebApp.Response single = web.handle("GET", String.valueOf(bus.get("route")), null);
        eq("versioned route must use the record-aware bundle", single.status(), 200);
        eq(single.body(), AddonPackage.text("web", "static/sdk/bus.js"));
        eq("shortcut route must stay available", web.handle("GET", "/web/sdk/bus.js", null).status(), 200);
        eq("qweb route must use the same version",
                web.handle("GET", AssetPipeline.QWEB_ROUTE + version, null).status(), 200);
        eq("compiled route must use the same version", web.handle("GET", "/web/assets/"
                + AssetPipeline.BACKEND + "/" + version + "/compiled.css", null).status(), 200);
        Map<String, Object> boot = (Map<String, Object>) jodoo.core.store.Json.object(
                web.handle("GET", "/web/bootstrap", "uid=1").body());
        eq("bootstrap must advertise the same qweb version",
                boot.get("qweb"), AssetPipeline.QWEB_ROUTE + version);
        isTrue(!((List<?>) descriptor.get("js")).contains("/web/addons/web/static/sdk/wasm.js"),
                "the removed asset must be absent from the descriptor");
    }
}
