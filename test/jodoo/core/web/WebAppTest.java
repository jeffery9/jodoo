package jodoo.core.web;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.AclService;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import static jodoo.core.test.Assert.*;

/** Unit-level verification of the web module declaration and request routing. */
public class WebAppTest {
    private static WebApp app() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService());
    }

    @Test("The web module manifest validates and declares application launcher data")
    public void manifestValidates() {
        var m = WebBackend.manifest();
        m.validate();
        eq(m.name, "web");
        isTrue(m.application);
        isTrue(m.depends.isEmpty());
        isTrue(m.data.stream().anyMatch(r -> "ir.ui.menu".equals(r.model())));
        isTrue(m.data.stream().anyMatch(r -> "ir.actions.act_window".equals(r.model())));
    }

    @Test("The web app serves the shell and both static assets")
    public void shellAndAssets() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web", null).status(), 200);
        WebApp.Response rootSlash = a.handle("GET", "/web/", null);
        eq(rootSlash.status(), 200);
        isTrue(rootSlash.body().startsWith("<!DOCTYPE html>"));
        isTrue(!WebBackend.html().contains("http://") && !WebBackend.html().contains("https://"));
        eq(a.handle("GET", "/web/app.css", null).contentType(), "text/css; charset=utf-8");
        eq(a.handle("GET", "/web/app.js", null).contentType(), "application/javascript; charset=utf-8");
    }

    @Test("The web app rejects unknown paths and non-GET methods")
    public void routingGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web/nope", null).status(), 404);
        eq(a.handle("POST", "/web/apps", null).status(), 405);
        eq(a.handle("DELETE", "/web/bootstrap", null).status(), 405);
        eq(a.handle("HEAD", "/web", null).status(), 200);
    }

    @Test("The view endpoint rejects missing or unknown query parameters")
    public void viewParameterGuards() throws Exception {
        WebApp a = app();
        eq(a.handle("GET", "/web/view", null).status(), 400);
        eq(a.handle("GET", "/web/view", "model=ir.module.module").status(), 400);
        eq(a.handle("GET", "/web/view", "model=ir.module.module&view_type=unknown").status(), 400);
        eq(a.handle("GET", "/web/view", "model=does.not.exist&view_type=list").status(), 400);
    }

    @Test("The bootstrap endpoint falls back to superuser for invalid uid")
    public void uidFallback() throws Exception {
        WebApp a = app();
        WebApp.Response r = a.handle("GET", "/web/bootstrap", "uid=not-a-number");
        eq(r.status(), 200);
        isTrue(r.body().contains("\"uid\":1"));
    }

    @Test("Hydration JSON escapes script closers, ampersands and Unicode line separators")
    public void safeJsonEscapesInertHydrationPayload() {
        String raw = "{\"name\":\"</script><img onerror=1>&\u2028\u2029\"}";
        String safe = SsrRenderer.safeJson(raw);
        isTrue(!safe.contains("<") && !safe.contains(">") && !safe.contains("&"));
        isTrue(!safe.contains("\u2028") && !safe.contains("\u2029"));
        isTrue(safe.contains("\\u003c") && safe.contains("\\u0026"));
    }
}
