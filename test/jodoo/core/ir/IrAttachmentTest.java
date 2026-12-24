package jodoo.core.ir;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.test.Assert;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unit coverage for ir.attachment declarations, derived metadata and service invariants. */
public class IrAttachmentTest {
    private final RegistryManager mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
    private final Store store = new MemoryStore();
    private final Env env;

    public IrAttachmentTest() {
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    private static String b64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test("ir.attachment declares all Odoo core fields with required name and binary default")
    public void declarations() {
        jodoo.core.meta.Model m = mgr.current().model(IrDefs.IR_ATTACHMENT);
        Assert.notNull(m);
        Assert.eq(m.recName, "name");
        Assert.isTrue(IrDefs.isIrModel(IrDefs.IR_ATTACHMENT));
        Assert.has(IrDefs.names(), IrDefs.IR_ATTACHMENT);
        Assert.eq(AttachmentService.TYPES, List.of("url", "binary"));
        Assert.eq(m.fields.get("type").defaultValue, "binary");
        Assert.isTrue(m.fields.get("name").required);
        for (String field : List.of("datas", "db_datas", "file_size", "checksum",
                "mimetype", "index_content", "res_name", "res_model", "res_field", "res_id",
                "url", "public", "access_token", "description", "store_fname"))
            Assert.notNull(m.fields.get(field), "missing field " + field);
        for (String field : AttachmentService.DERIVED_FIELDS)
            Assert.isTrue(m.fields.get(field).readonly, field + " must be readonly");
        Assert.isFalse(mgr.current().model(IrDefs.IR_ATTACHMENT).fields.containsKey("company_id"));
    }

    @Test("SHA-1 checksum, mimetype inference and index_content extraction are deterministic")
    public void pureHelpers() throws Exception {
        Assert.eq(AttachmentService.EMPTY_CHECKSUM, AttachmentService.checksum(new byte[0]));
        Assert.eq(AttachmentService.checksum("hello".getBytes(StandardCharsets.UTF_8)),
                "aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d");
        Assert.eq(AttachmentService.mimetype(null, "a.json", null), "application/json");
        Assert.eq(AttachmentService.mimetype(null, null, "https://x.test/a.pdf?dl=1"),
                "application/pdf");
        Assert.eq(AttachmentService.mimetype(null, "a.bin", null), "application/octet-stream");
        Assert.eq(AttachmentService.mimetype("TEXT/HTML", "a.html", null), "text/plain");
        Assert.eq(AttachmentService.mimetype("image/svg+xml", "a.svg", null), "text/plain");
        Assert.eq(AttachmentService.mimetype("IMAGE/PNG", "a.bin", null), "image/png");
        byte[] text = "ab\n\0hello world!".getBytes(StandardCharsets.ISO_8859_1);
        Assert.eq(AttachmentService.indexContent(text, "text/plain"), "hello world!");
        Assert.isNull(AttachmentService.indexContent(text, "application/pdf"));
        Assert.isNull(AttachmentService.indexContent("abc".getBytes(StandardCharsets.UTF_8),
                "text/plain"));
    }

    @Test("URL attachment stores url and public flag while binary attachment defaults to binary")
    public void urlAndBinaryTypes() throws Exception {
        int urlId = AttachmentService.validateAndCreate(env, Map.of("name", "Docs",
                "type", "url", "url", "https://example.com/a", "public", true));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, urlId, "type"), "url");
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, urlId, "url"), "https://example.com/a");
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, urlId, "public"), true);
        Assert.isNull(env.read(IrDefs.IR_ATTACHMENT, urlId, "checksum"));
        int binId = AttachmentService.validateAndCreate(env, Map.of("name", "note.txt",
                "datas", b64("hi")));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, binId, "type"), "binary");
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, binId, "public"), false);
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, binId, "file_size"), 2);
    }

    @Test("Writing datas recomputes derived metadata and normalized base64")
    public void writeRecomputesDerivedFields() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt",
                "datas", b64("old")));
        AttachmentService.validateAndWrite(env, List.of(id),
                Map.of("datas", Base64.getEncoder().encodeToString("new content".getBytes(StandardCharsets.UTF_8))));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "file_size"), 11);
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "checksum"),
                AttachmentService.checksum("new content".getBytes(StandardCharsets.UTF_8)));
        Assert.isTrue(String.valueOf(env.read(IrDefs.IR_ATTACHMENT, id, "index_content"))
                .contains("new content"));
    }

    @Test("Explicit mimetype is honored unless restricted and can be downgraded on write")
    public void explicitMimetype() throws Exception {
        int id = AttachmentService.validateAndCreate(env, Map.of("name", "report",
                "datas", b64("12345"), "mimetype", "APPLICATION/PDF"));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "mimetype"), "application/pdf");
        Assert.isNull(env.read(IrDefs.IR_ATTACHMENT, id, "index_content"));
        AttachmentService.validateAndWrite(env, List.of(id), Map.of("mimetype", "text/xml"));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "mimetype"), "text/plain");
    }

    @Test("create_unique distinguishes content and reuses exact metadata matches")
    public void createUniqueDistinguishesContent() throws Exception {
        int first = AttachmentService.createUnique(env, Map.of("name", "a.txt", "datas", b64("one")));
        int second = AttachmentService.createUnique(env, Map.of("name", "b.txt", "datas", b64("one")));
        int third = AttachmentService.createUnique(env, Map.of("name", "a.txt", "datas", b64("two")));
        Assert.eq(second, first);
        Assert.isTrue(third != first);
        Assert.eq(env.searchCount(IrDefs.IR_ATTACHMENT, Query.of()), 2);
    }

    @Test("generate_access_token reuses existing token and covers multiple ids")
    public void generateAccessTokensMultiple() throws Exception {
        int a = AttachmentService.validateAndCreate(env, Map.of("name", "a.txt"));
        int b = AttachmentService.validateAndCreate(env, Map.of("name", "b.txt"));
        Map<Integer, String> tokens = AttachmentService.generateAccessTokens(env, List.of(a, b));
        Assert.eq(tokens.size(), 2);
        Assert.isTrue(!tokens.get(a).equals(tokens.get(b)));
        Map<Integer, String> again = AttachmentService.generateAccessTokens(env, List.of(a, b));
        Assert.eq(again, tokens);
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, a, "access_token"), tokens.get(a));
    }

    @Test("IrAdmin routes create, write, generate_access_token and create_unique")
    public void irAdminRouting() throws Exception {
        int id = IrAdmin.validateAndCreate(env, IrDefs.IR_ATTACHMENT,
                Map.of("name", "rpc.txt", "datas", b64("payload")));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "file_size"), 7);
        IrAdmin.validateAndWrite(env, IrDefs.IR_ATTACHMENT, List.of(id),
                Map.of("description", "via admin"));
        Assert.eq(env.read(IrDefs.IR_ATTACHMENT, id, "description"), "via admin");
        IrAdmin admin = new IrAdmin(mgr, store);
        IrAdmin.RpcOutcome token = admin.handleRpc(env, IrDefs.IR_ATTACHMENT,
                "generate_access_token", List.of(List.of(id)));
        Assert.isTrue(token.handled());
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "rpc.txt");
        vals.put("datas", b64("payload"));
        IrAdmin.RpcOutcome unique = admin.handleRpc(env, IrDefs.IR_ATTACHMENT,
                "create_unique", List.of(vals));
        Assert.isTrue(unique.handled());
        Assert.eq(((Number) unique.result()).intValue(), id);
    }

    @Test("ir.attachment is projected into ir.model and survives meta reload")
    public void metaProjectionAndReload() throws Exception {
        MetaAdmin admin = new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        admin.metaModel().sync();
        boolean found = false;
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (IrDefs.IR_ATTACHMENT.equals(row.get("model"))) found = true;
        Assert.isTrue(found);
        admin.metaModel().reload();
        Assert.notNull(mgr.current().model(IrDefs.IR_ATTACHMENT));
        Assert.notNull(mgr.current().model(IrDefs.IR_ATTACHMENT).fields.get("datas"));
    }
}
