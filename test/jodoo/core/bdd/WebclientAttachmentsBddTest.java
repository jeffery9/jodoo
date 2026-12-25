package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.meta.RegistryManager;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/webclient_attachments.feature. */
public class WebclientAttachmentsBddTest {
    private static WebApp app() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService());
    }

    @Test("Given a running web app with installed web and IR models; when I POST base64 content to /web/content for a res.partner record; then the attachment is created with a safe download URL and GET /web/content/<id> returns the original bytes with a sanitized filename")
    public void uploadAndDownloadLinkedAttachment() throws Exception {
        WebApp web = app();
        int partner = web.env(1).create("res.partner", Map.of("name", "Acme"));
        String payload = "hello \"attachment\"\n";
        String body = jodoo.core.store.Json.stringify(Map.of(
                "name", "quote.txt", "res_model", "res.partner", "res_id", partner,
                "datas", Base64.getEncoder().encodeToString(payload.getBytes(StandardCharsets.UTF_8)),
                "mimetype", "text/plain"));
        WebApp.Response created = web.handle("POST", "/web/content", "uid=1", body);
        eq(created.status(), 200);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) jodoo.core.store.Json.parse(created.body());
        int id = ((Number) result.get("id")).intValue();
        eq(result.get("url"), "/web/content/" + id);
        eq(result.get("file_size"), payload.length());

        WebApp.Response downloaded = web.handle("GET", "/web/content/" + id, null);
        eq(downloaded.status(), 200);
        eq(new String(downloaded.raw(), StandardCharsets.UTF_8), payload);
        isTrue(downloaded.headers().get("Content-Disposition").contains("filename=\"quote.txt\""));
        eq(downloaded.headers().get("X-Content-Type-Options"), "nosniff");
        isTrue(web.handle("POST", "/web/content/" + id, "uid=1", body).status() == 405);
    }

    @Test("Given a running web app with installed web and IR models; when I POST invalid base64 or a missing name to /web/content; then the upload is rejected and /web/sdk/attachment.js is served by the web app")
    public void invalidUploadsAndSdkModule() throws Exception {
        WebApp web = app();
        isTrue(web.handle("POST", "/web/content", "uid=1",
                jodoo.core.store.Json.stringify(Map.of("datas", "@@@"))).status() == 400);
        isTrue(web.handle("POST", "/web/content", "uid=1",
                jodoo.core.store.Json.stringify(Map.of("name", "No data"))).status() == 400);
        WebApp.Response sdk = web.handle("GET", "/web/sdk/attachment.js", null);
        eq(sdk.status(), 200);
        isTrue(sdk.body().contains("AttachmentManager"));
    }
}
