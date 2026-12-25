package jodoo.host;

import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.web.EsModuleBundler;
import jodoo.core.web.WebBackend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Build-time utility that emits the deterministic checked-in ES-module bundles. */
public final class EsmBuild {
    private EsmBuild() {}

    public static void main(String[] args) throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(List.of());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        Path dir = Path.of("addons/web/static/esm");
        Files.createDirectories(dir);
        for (String bundle : EsModuleBundler.BUNDLES.keySet()) {
            EsModuleBundler.Bundle built = EsModuleBundler.build(modules, bundle);
            Path target = dir.resolve(bundle + ".js");
            if (!Files.exists(target) || !Files.readString(target).equals(built.source()))
                Files.writeString(target, built.source());
            System.out.println("Generated " + target + " (" + built.source().length() + " bytes)");
        }
    }
}
