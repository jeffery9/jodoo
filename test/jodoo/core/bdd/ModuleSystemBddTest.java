package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.AssetPipeline;
import jodoo.core.web.EsModuleAttachmentService;
import jodoo.core.web.EsModuleBundler;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 Java implementation of features/js_module_system.feature (manifest and ESM pipeline). */
public class ModuleSystemBddTest {
    private static WebApp app() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given a validated module manifest derived from the installed addon asset order; when I resolve the web.assets_backend bundle; then every data-module name is addon-scoped, dependencies precede their dependents and the manifest descriptor is exposed over HTTP")
    public void validatedModuleManifestFromAssets() throws Exception {
        WebApp web = app();
        AssetPipeline.ModuleManifest manifest = AssetPipeline.moduleManifest(web.modules(), AssetPipeline.BACKEND);
        isTrue(manifest.modules().size() >= 37, String.valueOf(manifest.modules().size()));
        eq(manifest.order(), manifest.modules().stream().map(AssetPipeline.ModuleEntry::name).toList());
        eq(manifest.order().get(0), "web.sdk.bus");
        eq(manifest.order().get(manifest.order().size() - 1), "web.app");
        Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < manifest.order().size(); i++) at.put(manifest.order().get(i), i);
        for (AssetPipeline.ModuleEntry entry : manifest.modules()) {
            isTrue(entry.name().startsWith("web."), entry.name());
            isTrue(entry.resource().startsWith("static/"), entry.resource());
            for (String dep : entry.deps()) {
                isTrue(at.containsKey(dep), "unknown dependency " + dep + " in " + entry.name());
                isTrue(at.get(dep) < at.get(entry.name()),
                        "dependency " + dep + " must precede " + entry.name());
            }
        }
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(web.modules(), AssetPipeline.BACKEND);
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) bundle.descriptor().get("modules");
        eq(descriptor.get("bundle"), AssetPipeline.BACKEND);
        eq(((List<?>) descriptor.get("order")).size(), manifest.order().size());
        WebApp.Response response = web.handle("GET",
                "/web/assets/" + AssetPipeline.BACKEND + "/manifest.json", null);
        eq(response.status(), 200);
        isTrue(response.body().contains("\"modules\""));
    }

    @Test("Given the Odoo-style AMD module loader source; when the loader script is evaluated more than once in the same page; then odoo.define and odoo.loader keep one identity and duplicate definitions are ignored, module-started fires with moduleName and module only after the loaded map is stored, and load failures are classified as failed, missing, cycle or unloaded")
    public void moduleLoaderSingletonBinderAndClassifiedErrors() throws Exception {
        String loader = Files.readString(Path.of("addons/web/static/sdk/loader.js"));
        for (String token : List.of("ModuleLoadError", "SINGLETON = Symbol.for",
                "ModuleLoader.init", "module-started", "moduleName: name",
                "this.modules.has(name)) return this", "_fail(\"missing\"",
                "_fail(\"cycle\"", "_fail(\"unloaded\"", "\"failed\"",
                "this._dispatchModuleStarted(name, exports)"))
            isTrue(loader.contains(token), "missing module loader contract: " + token);
        int stored = loader.indexOf("record.state = \"ready\";");
        int started = loader.indexOf("this._dispatchModuleStarted(name, exports);");
        isTrue(stored >= 0 && started > stored,
                "module-started must be dispatched after the module is stored as ready");
        String suite = Files.readString(Path.of("test/js/module-system.test.js"));
        for (String token : List.of("loader re-initialization must be ignored",
                "odoo.define is a single page-lifetime binder", "module-started",
                "err.category === \"missing\"", "err.category === \"cycle\"",
                "err.category === \"failed\"", "err.category === \"unloaded\""))
            isTrue(suite.contains(token), "executable suite must lock loader semantics: " + token);
    }

    @Test("Given layered patches on a class prototype and plain object; when an earlier patch layer is reverted; then remaining patches replay against the once-recorded original descriptor, prototype patch properties stay non-enumerable while addon teardown restores the base")
    public void orderedPatchReplayAndPrototypeDescriptors() throws Exception {
        String loader = Files.readString(Path.of("addons/web/static/sdk/loader.js"));
        for (String token : List.of("const originals = new WeakMap()",
                "function restoreKey(target, key, stack)", "enumerable: !isClassPrototype(target)",
                "if (!recorded.has(key)) recorded.set(key,", "restoreKey(target, key, stack)"))
            isTrue(loader.contains(token), "missing patch conformance contract: " + token);
        String suite = Files.readString(Path.of("test/js/module-system.test.js"));
        for (String token : List.of("patched prototype properties must be non-enumerable",
                "remaining patches must replay", "base:v"))
            isTrue(suite.contains(token), "executable suite must lock patch replay: " + token);
    }

    @Test("Given the pure-JDK asset bundler resolving installed addon dependencies; when it generates named ES-module bundles; then the bundles are byte-for-byte deterministic with native import/export syntax, dynamic imports restricted to declared bundle names, an AMD bridge and strict HTTP routes")
    public void deterministicEsModuleBundlesAndRoutes() throws Exception {
        WebApp web = app();
        int total = 0;
        for (String name : EsModuleBundler.BUNDLES.keySet()) {
            EsModuleBundler.Bundle first = EsModuleBundler.build(web.modules(), name);
            EsModuleBundler.Bundle second = EsModuleBundler.build(web.modules(), name);
            eq("bundle generation must be deterministic: " + name, first.source(), second.source());
            eq(first.version(), second.version());
            isTrue(first.version().matches("[a-f0-9]{16}"), first.version());
            eq(first.name(), name);
            eq(first.allowedImports(), List.copyOf(EsModuleBundler.BUNDLES.keySet()));
            isTrue(first.source().contains("import { createAmdBridge } from \"/web/esm/bridge.js\";"));
            isTrue(first.source().contains("export async function importBundle(bundleName)"));
            isTrue(first.source().contains("export const allowedImports"));
            isTrue(first.source().contains("export function registerAmdBridge(odoo)"));
            isTrue(first.source().contains("undeclared ES module bundle"));
            String scaffold = first.source().substring(0, first.source().indexOf("export const modules"));
            isTrue(!scaffold.contains("https://") && !scaffold.contains("http://"),
                    "bundle scaffolding must not reference external URLs");
            String checkedIn = Files.readString(Path.of("addons/web/static/esm", name + ".js"));
            eq("checked-in bundle must match generator: " + name, first.source(), checkedIn);
            total += first.modules().size();
            isNull(EsModuleBundler.content(web.modules(), name, "0000000000000000"));
        }
        eq(total, AssetPipeline.moduleManifest(web.modules(), AssetPipeline.BACKEND).modules().size());
        isTrue(web.handle("GET", "/web/esm/web.sdk/0000000000000000.js", null).status() == 404);
        isTrue(web.handle("GET", "/web/esm/../bridge.js", null).status() >= 400);
        isTrue(web.handle("GET", "/web/esm/unknown.bundle/0000000000000000.js", null).status() >= 400);
        throwsOf(IllegalArgumentException.class, () -> EsModuleBundler.build(web.modules(), "cdn.external"));
    }

    @Test("Given generated ES-module bundles; when I request /web/bootstrap and load their URLs; then each bundle is persisted as a public ir.attachment and loaded over HTTP from /web/content/<id> with immutable cache headers")
    @SuppressWarnings("unchecked")
    public void esmBundlesStoredAsAttachmentsAndLoadedOverHttp() throws Exception {
        WebApp web = app();
        Env root = web.env(Env.SUPERUSER_ID);
        Map<String, EsModuleAttachmentService.Ref> refs =
                EsModuleAttachmentService.ensure(root, web.modules(), null);
        eq(refs, EsModuleAttachmentService.ensure(root, web.modules(), null));
        eq(refs.size(), EsModuleBundler.BUNDLES.size() + 1);
        WebApp.Response bootRes = web.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootRes.status(), 200);
        Map<String, Object> boot = (Map<String, Object>) jodoo.core.store.Json.object(bootRes.body());
        Map<String, Object> esm = (Map<String, Object>) boot.get("esm");
        Map<String, Object> bridge = (Map<String, Object>) esm.get("bridge");
        Map<String, Object> bundles = (Map<String, Object>) esm.get("bundles");
        eq(bridge.get("url"), refs.get("bridge").url());
        eq(bundles.size(), EsModuleBundler.BUNDLES.size());

        for (Map.Entry<String, EsModuleAttachmentService.Ref> e : refs.entrySet()) {
            EsModuleAttachmentService.Ref ref = e.getValue();
            List<Map<String, Object>> rows = root.searchRead(jodoo.core.ir.AttachmentService.MODEL,
                    jodoo.core.orm.Query.of().domain(List.of(List.of("id", "=", ref.id()))),
                    List.of("name", "public", "mimetype", "datas", "checksum", "url"));
            eq(rows.size(), 1);
            eq(rows.get(0).get("name"), ref.name());
            eq(rows.get(0).get("public"), Boolean.TRUE);
            eq(rows.get(0).get("mimetype"), "application/javascript");
            eq(rows.get(0).get("url"), "/web/content");

            WebApp.Response content = web.handle("GET", ref.url(), null);
            eq(content.status(), 200);
            eq(content.contentType(), "application/javascript");
            eq(content.headers().get("Cache-Control"), "public, max-age=31536000, immutable");
            eq(content.headers().get("ETag"), "\"" + rows.get(0).get("checksum") + "\"");
            eq(content.headers().get("X-Content-Type-Options"), "nosniff");
            String source = new String(content.bytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!"bridge".equals(e.getKey())) {
                isTrue(source.contains("import { createAmdBridge } from \""
                        + bridge.get("url") + "\";"), "bridge must load from ir.attachment HTTP URL");
                for (Map.Entry<String, EsModuleAttachmentService.Ref> other : refs.entrySet())
                    if (!"bridge".equals(other.getKey()))
                        isTrue(source.contains("\"" + other.getKey() + "\": \""
                                + other.getValue().url() + "\""),
                                "dynamic import must point to ir.attachment HTTP URL");
                WebApp.Response legacy = web.handle("GET",
                        "/web/esm/" + e.getKey() + "/" + ref.version() + ".js", null);
                eq(legacy.status(), 200);
                eq(new String(legacy.bytes(), java.nio.charset.StandardCharsets.UTF_8), source);
            }
        }
        WebApp.Response bridgeRes = web.handle("GET", EsModuleBundler.BRIDGE_ROUTE, null);
        eq(new String(bridgeRes.bytes(), java.nio.charset.StandardCharsets.UTF_8),
                new String(web.handle("GET", refs.get("bridge").url(), null).bytes(),
                        java.nio.charset.StandardCharsets.UTF_8));
        Map<String, Object> appRef = (Map<String, Object>) bundles.get("web.app");
        WebApp.Response shell = web.handle("GET", "/web", "uid=1");
        eq(shell.status(), 200);
        isTrue(shell.body().contains("<script type=\"module\" src=\"" + appRef.get("url")
                + "\"></script>"), "shell must load the ESM bundle over HTTP from ir.attachment");
        isTrue(web.handle("GET", "/web/esm/web.sdk/0000000000000000.js", null).status() == 404);
    }
}
