package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.meta.RegistryManager;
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

            WebApp.Response res = web.handle("GET", "/web/esm/" + name + "/" + first.version() + ".js", null);
            eq(res.status(), 200);
            eq(res.body(), first.source());
            eq(res.headers().get("Cache-Control"), "public, max-age=31536000, immutable");
            eq(res.headers().get("X-Content-Type-Options"), "nosniff");
            isNull(EsModuleBundler.content(web.modules(), name, "0000000000000000"));
        }
        eq(total, AssetPipeline.moduleManifest(web.modules(), AssetPipeline.BACKEND).modules().size());

        WebApp.Response bridge = web.handle("GET", EsModuleBundler.BRIDGE_ROUTE, null);
        eq(bridge.status(), 200);
        eq(bridge.body(), EsModuleBundler.bridgeSource());
        isTrue(bridge.body().contains("export function createAmdBridge(odoo)"));
        isTrue(web.handle("GET", "/web/esm/web.sdk/0000000000000000.js", null).status() == 404);
        isTrue(web.handle("GET", "/web/esm/../bridge.js", null).status() >= 400);
        isTrue(web.handle("GET", "/web/esm/unknown.bundle/0000000000000000.js", null).status() >= 400);
        throwsOf(IllegalArgumentException.class, () -> EsModuleBundler.build(web.modules(), "cdn.external"));
    }
}
