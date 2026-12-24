package jodoo.core.bdd;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.ir.AttachmentService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_attachment.feature. */
public class IrAttachmentBddTest {
    private static final String ATTACHMENT = "ir.attachment";

    private RegistryManager mgr;
    private Store store;
    private Env env;

    @Before
    public void setUp() {
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha1(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-1")
                .digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private Object rpc(String model, String method, List<?> args) throws Exception {
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true, true);
        RpcServer.Reply reply = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"" + model + "\",\"method\":\"" + method
                + "\",\"args\":" + jodoo.core.store.Json.stringify(args) + "}}");
        isTrue(reply.status() == 200, reply.json());
        Map<String, Object> body = jodoo.core.store.Json.object(reply.json());
        return body.get("result");
    }

    @Test("Given an IR-enabled runtime with a store; then ir.attachment is registered with required name and binary default type and has an ir.model row")
    public void modelDeclaredAndProjected() {
        notNull(mgr.current().model(ATTACHMENT));
        isTrue(mgr.current().model(ATTACHMENT).fields.get("name").required);
        eq(mgr.current().model(ATTACHMENT).fields.get("type").defaultValue, "binary");
        boolean projected = false;
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (ATTACHMENT.equals(row.get("model"))) projected = true;
        isTrue(projected, "missing ir.model row for ir.attachment");
    }

    @Test("Given an IR-enabled runtime with a store; when I create a binary attachment named report.txt with base64 content of hello world; then file_size, checksum, mimetype and index_content are derived")
    public void binaryContentDerivesMetadata() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "report.txt",
                "datas", b64("hello world")));
        eq(env.read(ATTACHMENT, id, "file_size"), 11);
        eq(env.read(ATTACHMENT, id, "checksum"), sha1("hello world"));
        eq(env.read(ATTACHMENT, id, "mimetype"), "text/plain");
        isTrue(String.valueOf(env.read(ATTACHMENT, id, "index_content")).contains("hello world"));
    }

    @Test("Given an IR-enabled runtime with a store; when I create a binary attachment with an unknown extension; then mimetype falls back to octet-stream and index_content is empty")
    public void unknownExtensionFallsBack() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "blob.unknownext",
                "datas", b64("hello world")));
        eq(env.read(ATTACHMENT, id, "mimetype"), "application/octet-stream");
        isNull(env.read(ATTACHMENT, id, "index_content"));
    }

    @Test("Given an IR-enabled runtime with a store; when I create HTML content; then mimetype is downgraded to text/plain")
    public void htmlDowngradedToPlainText() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "page.html",
                "datas", b64("<h1>hi</h1>")));
        eq(env.read(ATTACHMENT, id, "mimetype"), "text/plain");
        isTrue(String.valueOf(env.read(ATTACHMENT, id, "index_content")).contains("h1"));
    }

    @Test("Given an IR-enabled runtime with a store; when I create with client-supplied checksum and size; then they are recomputed and direct writes are ignored")
    public void derivedFieldsRecomputed() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt", "datas", b64("abc"),
                "checksum", "fake", "file_size", 999, "mimetype", "image/png"));
        eq(env.read(ATTACHMENT, id, "checksum"), sha1("abc"));
        eq(env.read(ATTACHMENT, id, "file_size"), 3);
        eq(env.read(ATTACHMENT, id, "mimetype"), "image/png");
        AttachmentService.validateAndWrite(env, List.of(id), Map.of("checksum", "fake2", "file_size", 42));
        eq(env.read(ATTACHMENT, id, "checksum"), sha1("abc"));
        eq(env.read(ATTACHMENT, id, "file_size"), 3);
    }

    @Test("Given an IR-enabled runtime with a store; when I create url attachments without url or with a too long url; then both are rejected; and a binary attachment without datas has empty-content checksum")
    public void urlValidationAndEmptyBinary() throws Exception {
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "link", "type", "url")));
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "link", "type", "url", "url", "x".repeat(1025))));
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "empty.txt"));
        eq(env.read(ATTACHMENT, id, "file_size"), 0);
        eq(env.read(ATTACHMENT, id, "checksum"), sha1(""));
    }

    @Test("Given an IR-enabled runtime with a store; when I create with conflicting datas or invalid base64; then both are rejected; and db_datas alone syncs datas")
    public void contentEntryValidation() throws Exception {
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "a.txt", "datas", b64("abc"), "db_datas", b64("xyz"))));
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "a.txt", "datas", "not-base64!!!")));
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt", "db_datas", b64("abc")));
        eq(env.read(ATTACHMENT, id, "datas"), b64("abc"));
        eq(env.read(ATTACHMENT, id, "db_datas"), b64("abc"));
    }

    @Test("Given an IR-enabled runtime with a store; when I create an attachment and point its res_id to itself; then the write is rejected and generation is unchanged")
    public void rejectSelfReference() throws Exception {
        long before = mgr.generation();
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "self",
                "datas", b64("body")));
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndWrite(
                env, List.of(id), Map.of("res_model", ATTACHMENT, "res_id", id)));
        eq(mgr.generation(), before);
        isNull(env.read(ATTACHMENT, id, "res_model"));
        eq(env.read(ATTACHMENT, id, "datas"), b64("body"));
    }

    @Test("Given an IR-enabled runtime with a store and a res.partner named Acme; when I create a linked attachment; then res_name is Acme and dangling targets are rejected")
    public void resourceLinkageComputesName() throws Exception {
        int partner = env.create("res.partner", Map.of("name", "Acme"));
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "logo.png", "datas", b64("png"),
                "res_model", "res.partner", "res_id", partner));
        eq(env.read(ATTACHMENT, id, "res_name"), "Acme");
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "bad", "res_model", "res.partner", "res_id", 99999)));
        throwsOf(IllegalArgumentException.class, () -> AttachmentService.validateAndCreate(env,
                Map.of("name", "bad", "res_id", partner)));
    }

    @Test("Given an IR-enabled runtime with a store; when I call generate_access_token twice; then both calls return the same non-empty token")
    public void generateAccessTokenIsIdempotent() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt", "datas", b64("a")));
        String first = AttachmentService.generateAccessTokens(env, List.of(id)).get(id);
        String second = AttachmentService.generateAccessTokens(env, List.of(id)).get(id);
        notNull(first);
        isTrue(!first.isEmpty());
        eq(second, first);
    }

    @Test("Given an IR-enabled runtime with a store; when I call create_unique twice with identical content; then the same attachment id is returned")
    public void createUniqueDeduplicates() throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "dup.txt");
        vals.put("datas", b64("identical"));
        int first = AttachmentService.createUnique(env, vals);
        int second = AttachmentService.createUnique(env, vals);
        eq(second, first);
        eq(env.searchCount(ATTACHMENT, jodoo.core.orm.Query.of()), 1);
    }

    @Test("Given an IR-enabled RPC server with attached store; when I request get_ir_models and search_read plus generate_access_token; then both responses contain ir.attachment and a token")
    public void rpcAndAdminExposeAttachments() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt", "datas", b64("a")));
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true, true);
        RpcServer.Reply adminReply = srv.handleAdmin("{\"action\":\"get_ir_models\"}");
        eq(adminReply.status(), 200);
        isTrue(adminReply.json().contains(ATTACHMENT), adminReply.json());
        @SuppressWarnings("unchecked")
        Map<String, Object> tokens = (Map<String, Object>) rpc(ATTACHMENT,
                "generate_access_token", List.of(List.of(id)));
        eq(tokens.size(), 1);
        eq(String.valueOf(tokens.values().iterator().next()).length(), 36);
    }

    @Test("Given a runtime with res models and a res.company; when I create an attachment with company_id; then deleting the company sets company_id to null")
    public void companyExtensionWithResModels() throws Exception {
        RegistryManager resMgr = RegistryPresets.withResModels(Fixtures.baseModels());
        Store resStore = new MemoryStore();
        new MetaAdmin(resMgr, resStore, jodoo.core.orm.EnvRecordOps.factory(resMgr, resStore));
        Env resEnv = new Env(resMgr.current(), resStore);
        notNull(resMgr.current().model(ATTACHMENT).fields.get("company_id"));
        int eur = jodoo.core.res.ResAdmin.validateAndCreate(resEnv,
                "res.currency", Map.of("name", "EUR", "symbol", "E"));
        int company = jodoo.core.res.ResAdmin.validateAndCreate(resEnv,
                "res.company", Map.of("name", "Acme Co", "currency_id", eur));
        int id = AttachmentService.validateAndCreate(resEnv, Map.of("name", "invoice.pdf",
                "company_id", company, "datas", b64("pdf")));
        eq(resEnv.read(ATTACHMENT, id, "company_id"), company);
        resEnv.unlink("res.company", List.of(company));
        isNull(resEnv.read(ATTACHMENT, id, "company_id"));
    }

    @Test("Given a meta-enabled runtime with IR; when I sync meta models and reload declarations; then ir.attachment is still registered with its derived fields")
    public void surviveMetaReload() throws Exception {
        MetaAdmin admin = new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        admin.metaModel().sync();
        admin.metaModel().reload();
        notNull(mgr.current().model(ATTACHMENT));
        notNull(mgr.current().model(ATTACHMENT).fields.get("checksum"));
        notNull(mgr.current().model(ATTACHMENT).fields.get("file_size"));
    }
}
