package jodoo.core.module;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.eq;
import static jodoo.core.test.Assert.isNull;
import static jodoo.core.test.Assert.isTrue;
import static jodoo.core.test.Assert.throwsOf;

/** Odoo-style business module declaration, dependency resolution and lifecycle. */
public final class ModuleManagerTest {
    private Store store;
    private RegistryManager mgr;
    private ModuleManager modules;

    @Before
    public void setup() {
        store = new MemoryStore();
        mgr = new RegistryManager(List.of());
        modules = new ModuleManager(mgr, store);
    }

    private static ModuleManifest baseModule() {
        return ModuleManifest.builder("base").version("1.0")
                .model(ModelDef.define("base", "x.item")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .build())
                .build();
    }

    private static ModuleManifest saleModule() {
        return ModuleManifest.builder("demo_sale").version("1.0").depends("base")
                .model(ModelDef.define("demo_sale", "x.order")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("item_id", FieldType.MANY2ONE).comodel("x.item").build())
                        .build())
                .model(ModelDef.define("sale", "").inherit("x.item")
                        .field(FieldDef.of("sku", FieldType.CHAR).build())
                        .build())
                .data("x.item", Map.of("name", "Default Item"))
                .build();
    }

    @Test("registered module is inactive until installed")
    public void registerThenInstall() throws Exception {
        modules.register(baseModule());
        eq(modules.info("base").state(), ModuleState.UNINSTALLED);
        isNull(mgr.current().model("x.item"));
        eq(mgr.generation(), 1L);
        eq(modules.install("base"), List.of("base"));
        eq(modules.info("base").state(), ModuleState.INSTALLED);
        eq(mgr.generation(), 2L);
        isTrue(mgr.current().model("x.item") != null);
        isTrue(mgr.current().model("x.item").mods.contains("base"));
        int id = new Env(mgr.current(), store).create("x.item", Map.of("name", "A"));
        eq(new Env(mgr.current(), store).read("x.item", id, "qty"), 1);
    }

    @Test("install resolves dependencies topologically in one generation")
    public void dependencyTopology() throws Exception {
        modules.register(baseModule()).register(saleModule());
        eq(modules.install("demo_sale"), List.of("base", "demo_sale"));
        eq(mgr.generation(), 2L);
        Env env = new Env(mgr.current(), store);
        isTrue(env.reg.model("x.order") != null);
        isTrue(env.reg.model("x.item").fields.containsKey("sku"));
        eq(env.searchRead("x.item", List.of(), List.of("name")).size(), 1);
    }

    @Test("missing and cyclic dependencies are rejected without changing generation")
    public void dependencyErrors() {
        modules.register(ModuleManifest.builder("a").depends("b").build())
                .register(ModuleManifest.builder("b").depends("a").build());
        throwsOf(IllegalStateException.class, () -> modules.install("a"));
        throwsOf(IllegalArgumentException.class, () -> modules.install("ghost"));
        eq(mgr.generation(), 1L);
        eq(modules.installed(), List.of());
    }

    @Test("installation data is written once and install is idempotent")
    public void initDataAndIdempotency() throws Exception {
        modules.register(baseModule()).register(saleModule());
        modules.install("demo_sale");
        Env env = new Env(mgr.current(), store);
        eq(env.searchRead("x.item", List.of(), List.of("name")).get(0).get("name"), "Default Item");
        long gen = mgr.generation();
        eq(modules.install("base", "demo_sale"), List.of());
        eq(mgr.generation(), gen);
        eq(env.searchRead("x.item", List.of(), List.of("name")).size(), 1);
    }

    @Test("uninstall rejects reverse dependencies and removes data in order")
    public void uninstallOrder() throws Exception {
        modules.register(baseModule()).register(saleModule());
        modules.install("demo_sale");
        long gen = mgr.generation();
        throwsOf(IllegalStateException.class, () -> modules.uninstall("base"));
        eq(mgr.generation(), gen);
        modules.uninstall("demo_sale");
        isNull(mgr.current().model("x.order"));
        isTrue(mgr.current().model("x.item") != null);
        eq(new Env(mgr.current(), store).searchRead("x.item", List.of(), List.of("name")).size(), 0);
        modules.uninstall("base");
        isNull(mgr.current().model("x.item"));
        eq(modules.installed(), List.of());
    }

    @Test("upgrade publishes new version and backfills default values")
    public void upgradeAndBackfill() throws Exception {
        modules.register(baseModule());
        modules.install("base");
        int id = new Env(mgr.current(), store).create("x.item", Map.of("name", "Old"));
        ModuleManifest v2 = ModuleManifest.builder("base").version("2.0")
                .model(ModelDef.define("base", "x.item")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                        .build())
                .build();
        long gen = mgr.generation();
        modules.update(v2);
        eq(mgr.generation(), gen + 1);
        eq(modules.info("base").version(), "2.0");
        Env env = new Env(mgr.current(), store);
        eq(env.read("x.item", id, "active"), true);
        eq(env.read("x.item", id, "name"), "Old");
    }

    @Test("auto_install installs flagged modules with their dependencies")
    public void autoInstall() {
        modules.register(baseModule())
                .register(ModuleManifest.builder("audit").autoInstall(true).depends("base").build())
                .register(ModuleManifest.builder("manual").build());
        eq(modules.installAuto(), List.of("base", "audit"));
        eq(modules.installed(), List.of("base", "audit"));
        eq(modules.info("manual").state(), ModuleState.UNINSTALLED);
    }

    @Test("failed installation rolls back metadata generation and init data")
    public void failedInstallRollback() {
        ModuleManifest broken = ModuleManifest.builder("broken")
                .model(ModelDef.define("broken", "x.broken")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .build())
                .data("x.broken", Map.of("qty", 1))
                .build();
        modules.register(broken);
        long gen = mgr.generation();
        throwsOf(IllegalStateException.class, () -> modules.install("broken"));
        eq(mgr.generation(), gen);
        eq(modules.info("broken").state(), ModuleState.UNINSTALLED);
        isNull(mgr.current().model("x.broken"));
        eq(store.ids("x.broken"), List.of());
    }

    @Test("modules coexist with dynamic model evolution")
    public void coexistsWithDynamicModels() {
        modules.register(baseModule()).register(saleModule());
        modules.install("base");
        mgr.addModel(ModelDef.define("dyn", "x.custom")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build());
        isTrue(mgr.current().model("x.custom") != null);
        modules.uninstall("base");
        isTrue(mgr.current().model("x.custom") != null);
        isNull(mgr.current().model("x.item"));
    }

    @Test("in-flight Env stays pinned to the pre-install generation")
    public void envGenerationPinning() throws Exception {
        modules.register(baseModule());
        Env pinned = new Env(mgr.current(), store);
        modules.install("base");
        isNull(pinned.reg.model("x.item"));
        isTrue(new Env(mgr.current(), store).reg.model("x.item") != null);
    }

    @Test("enable and disable alias install and uninstall")
    public void enableDisableAliases() {
        modules.register(baseModule());
        eq(modules.enable("base"), List.of("base"));
        eq(modules.info("base").state(), ModuleState.INSTALLED);
        modules.disable("base");
        eq(modules.info("base").state(), ModuleState.UNINSTALLED);
    }

    @Test("HTTP /admin registers, installs, upgrades and uninstalls modules")
    public void httpModuleLifecycle() throws Exception {
        RpcServer srv = new RpcServer(mgr, store, modules);
        int port = srv.start(0);
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            String root = "http://127.0.0.1:" + port;
            HttpResponse<String> reg = post(http, root, Map.of("action", "register_module",
                    "module", Map.of("name", "note", "version", "1.0",
                            "models", List.of(Map.of("name", "x.note",
                                    "fields", List.of(
                                            Map.of("name", "title", "type", "char", "required", true),
                                            Map.of("name", "done", "type", "boolean", "default", false)))),
                            "data", List.of(Map.of("model", "x.note",
                                    "values", Map.of("title", "Welcome"))))));
            eq(reg.statusCode(), 200);
            eq(Json.object(reg.body()).get("registered"), "note");
            eq(Json.object(post(http, root, Map.of("action", "get_modules")).body()).get("installed"), List.of());

            HttpResponse<String> ins = post(http, root, Map.of("action", "install_module", "module", "note"));
            eq(ins.statusCode(), 200);
            eq(Json.object(ins.body()).get("installed"), List.of("note"));
            Env env = new Env(mgr.current(), store);
            eq(env.searchRead("x.note", List.of(), List.of("title")).get(0).get("title"), "Welcome");

            HttpResponse<String> bad = post(http, root, Map.of("action", "install_module", "module", "missing"));
            eq(bad.statusCode(), 400);
            isTrue(Json.object(bad.body()).containsKey("error"));

            HttpResponse<String> upd = post(http, root, Map.of("action", "update_module",
                    "module", Map.of("name", "note", "version", "2.0",
                            "models", List.of(Map.of("name", "x.note",
                                    "fields", List.of(
                                            Map.of("name", "title", "type", "char", "required", true),
                                            Map.of("name", "tag", "type", "char", "default", "v2")))))));
            eq(upd.statusCode(), 200);
            eq(new Env(mgr.current(), store).read("x.note",
                    env.search("x.note", List.of()).get(0), "tag"), "v2");

            HttpResponse<String> unins = post(http, root, Map.of("action", "uninstall_module", "module", "note"));
            eq(unins.statusCode(), 200);
            isNull(mgr.current().model("x.note"));
            eq(Json.object(post(http, root, Map.of("action", "get_modules")).body()).get("installed"), List.of());
        } finally {
            srv.stop();
        }
    }

    private static HttpResponse<String> post(HttpClient http, String root, Map<String, Object> body)
            throws Exception {
        return http.send(HttpRequest.newBuilder(new URI(root + "/admin"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
