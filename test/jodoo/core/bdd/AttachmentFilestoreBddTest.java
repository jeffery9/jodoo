package jodoo.core.bdd;

import jodoo.core.http.RpcServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AttachmentFilestore;
import jodoo.core.ir.AttachmentServing;
import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/attachment_filestore.feature. */
public class AttachmentFilestoreBddTest {

    private static WebApp app(RegistryManager mgr, Store store, AttachmentFilestore filestore) {
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        modules.register(WebBackend.manifest());
        modules.install(WebBackend.NAME);
        return new WebApp(mgr, store, modules, new AclService(), filestore);
    }

    private static Fixtures.Runtime irWithFilestore(AttachmentFilestore filestore) throws Exception {
        Fixtures.Runtime r = ir();
        app(r.mgr(), r.store(), filestore);
        return r;
    }

    @Test("Given a temporary attachment filestore root; when I store the same content twice; then one SHA-1 sharded file exists, hostile checksums are rejected and gc removes unreferenced files")
    public void filestoreShardingDedupAndGc() throws Exception {
        Path root = Files.createTempDirectory("jodoo-filestore-test-");
        root.toFile().deleteOnExit();
        AttachmentFilestore fs = new AttachmentFilestore(root);
        byte[] content = "hello filestore".getBytes(StandardCharsets.UTF_8);
        String digest = fs.put(content);
        eq(digest, AttachmentService.checksum(content));
        eq(fs.put(content), digest);
        Path expected = root.resolve(digest.substring(0, 2))
                .resolve(digest.substring(2, 4)).resolve(digest);
        isTrue(Files.isRegularFile(expected), "missing sharded file");
        eq(new String(fs.get(digest), StandardCharsets.UTF_8), "hello filestore");
        throwsOf(IllegalArgumentException.class, () -> fs.path("../../etc/passwd"));
        throwsOf(IllegalArgumentException.class, () -> fs.path("NOT-A-CHECKSUM"));
        throwsOf(IllegalArgumentException.class, () -> fs.forDatabase("../escape"));
        eq(fs.gc(List.of(digest)), 0);
        eq(fs.gc(List.of()), 1);
        isFalse(Files.exists(expected));
    }

    @Test("Given an IR-enabled web runtime with an attachment filestore; when I upload a text attachment through AttachmentServing; then store_fname and checksum are set and /web/content serves the exact bytes")
    public void uploadAndServeContent() throws Exception {
        Path root = Files.createTempDirectory("jodoo-filestore-test-");
        AttachmentFilestore fs = new AttachmentFilestore(root);
        Fixtures.Runtime r = irWithFilestore(fs);
        Env e = r.env();
        byte[] content = "invoice contents\n".getBytes(StandardCharsets.UTF_8);
        int id = AttachmentServing.upload(e, "invoice.txt", null, null, content, "text/plain", fs);
        String digest = AttachmentService.checksum(content);
        eq(e.read(IrDefs.IR_ATTACHMENT, id, "checksum"), digest);
        eq(e.read(IrDefs.IR_ATTACHMENT, id, "store_fname"), digest);
        isTrue(Files.isRegularFile(fs.path(digest)));
        WebApp.Response res = app(r.mgr(), r.store(), fs)
                .handle("GET", "/web/content/" + id, "download=1", null);
        eq(res.status(), 200);
        eq(res.contentType(), "text/plain");
        eq(new String(res.bytes(), StandardCharsets.UTF_8), "invoice contents\n");
        eq(res.headers().get("Content-Disposition"), "attachment; filename=\"invoice.txt\"");
        eq(res.headers().get("X-Content-Type-Options"), "nosniff");
        eq(res.headers().get("Cache-Control"), "no-store");
        eq(AttachmentServing.gc(e, fs), 0);
        e.unlink(IrDefs.IR_ATTACHMENT, List.of(id));
        eq(AttachmentServing.gc(e, fs), 1);
        isFalse(Files.exists(fs.path(digest)));
    }

    @Test("Given an IR-enabled web runtime with a private attachment and a token attachment; when I request them anonymously; then only the token link serves content")
    public void publicAndTokenLinks() throws Exception {
        Path root = Files.createTempDirectory("jodoo-filestore-test-");
        AttachmentFilestore fs = new AttachmentFilestore(root);
        Fixtures.Runtime r = irWithFilestore(fs);
        Env e = r.env();
        int priv = AttachmentServing.upload(e, "private.txt", null, null,
                "private".getBytes(StandardCharsets.UTF_8), "text/plain", null);
        int shared = AttachmentServing.upload(e, "shared.txt", null, null,
                "shared".getBytes(StandardCharsets.UTF_8), "text/plain", null);
        e.write(IrDefs.IR_ATTACHMENT, List.of(shared), Map.of("access_token", "secret-token"));
        WebApp web = app(r.mgr(), r.store(), fs);
        eq(web.handle("GET", "/web/content/" + priv, "uid=0", null).status(), 403);
        WebApp.Response ok = web.handle("GET", "/web/content/" + shared,
                "uid=0&token=secret-token", null);
        eq(ok.status(), 200);
        eq(new String(ok.bytes(), StandardCharsets.UTF_8), "shared");
        RpcServer srv = new RpcServer(r.mgr(), r.store(), new ModuleManager(r.mgr(), r.store()),
                true, false, false, null, null, web)
                .withAuth(new jodoo.core.http.SessionStore(60_000L, false), "user");
        eq(srv.handleWeb("GET", "/web/content/" + shared, "token=secret-token", null, null)
                .status(), 200);
        eq(srv.handleWeb("GET", "/web/content/" + priv, null, null, null).status(), 401);
    }

    @Test("Given an IR-enabled web runtime with ACL-enabled users and a private attachment; when different users request the content; then only authorized users can read it")
    public void aclFiltersAttachmentsAndLinkedRecords() throws Exception {
        Fixtures.Runtime r = res();
        Env root = r.env();
        int company = resCompany(root, "Acme", resCurrency(root, "USD", "$"));
        int group = resGroup(root, "Readers", null);
        jodoo.core.res.GroupService.sync(root);
        BddSupport.resUser(root, "admin", "Admin", company, List.of(group));
        int allowed = BddSupport.resUser(root, "alice", "Alice", company, List.of(group));
        int denied = BddSupport.resUser(root, "bob", "Bob", company, List.of());
        for (String model : List.of(ResDefs.RES_PARTNER, IrDefs.IR_ATTACHMENT)) {
            Map<String, Object> vals = new java.util.LinkedHashMap<>();
            vals.put("name", "read " + model);
            vals.put("model_id", BddSupport.modelId(root, model));
            vals.put("group_id", group);
            vals.put("perm_read", true);
            root.create(AclDefs.IR_MODEL_ACCESS, vals);
        }
        int partner = resCreate(root, ResDefs.RES_PARTNER, Map.of("name", "Acme Corp"));
        int id = AttachmentServing.upload(root, "linked.txt", ResDefs.RES_PARTNER, partner,
                "linked".getBytes(StandardCharsets.UTF_8), "text/plain", null);
        WebApp web = app(r.mgr(), r.store(), null);
        WebApp.Response ok = web.handle("GET", "/web/content/" + id, "uid=" + allowed, null);
        eq(ok.status(), 200);
        eq(new String(ok.bytes(), StandardCharsets.UTF_8), "linked");
        eq(web.handle("GET", "/web/content/" + id, "uid=" + denied, null).status(), 403);
        eq(web.handle("GET", "/web/content/" + id, "uid=0", null).status(), 403);
    }

    @Test("Given an IR-enabled web runtime with a filestore; when I upload an attachment with a hostile filename and HTML content; then the served mimetype is text/plain and the filename is sanitized")
    public void downloadHeaderSanitization() throws Exception {
        Path root = Files.createTempDirectory("jodoo-filestore-test-");
        AttachmentFilestore fs = new AttachmentFilestore(root);
        Fixtures.Runtime r = irWithFilestore(fs);
        int id = AttachmentServing.upload(r.env(), "bad\"name\r\n.txt", null, null,
                "<script>alert(1)</script>".getBytes(StandardCharsets.UTF_8),
                "text/html", fs);
        WebApp.Response res = app(r.mgr(), r.store(), fs)
                .handle("GET", "/web/content", "id=" + id + "&download=1", null);
        eq(res.status(), 200);
        eq(res.contentType(), "text/plain");
        isFalse(res.headers().get("Content-Disposition").contains("\r")
                || res.headers().get("Content-Disposition").contains("\"bad\""));
        eq(new String(res.bytes(), StandardCharsets.UTF_8), "<script>alert(1)</script>");
    }

    @Test("Given a private attachment with an access token; when I request /web/content with valid, wrong, blank or missing tokens; then only the exact token grants access")
    public void accessTokenRejectsWrongAndBlankValues() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = r.env();
        int id = AttachmentServing.upload(e, "secret.txt", null, null,
                "secret".getBytes(StandardCharsets.UTF_8), "text/plain", null);
        e.write(IrDefs.IR_ATTACHMENT, List.of(id), Map.of("access_token", "s3cr3t-t0ken"));
        WebApp web = app(r.mgr(), r.store(), null);
        WebApp.Response ok = web.handle("GET", "/web/content/" + id,
                "uid=0&token=s3cr3t-t0ken", null);
        eq(ok.status(), 200);
        eq(new String(ok.bytes(), StandardCharsets.UTF_8), "secret");
        eq(web.handle("GET", "/web/content/" + id, "uid=0&token=s3cr3t-t0ke", null).status(), 403);
        eq(web.handle("GET", "/web/content/" + id, "uid=0&token=", null).status(), 403);
        eq(web.handle("GET", "/web/content/" + id, "uid=0", null).status(), 403);
    }
}
