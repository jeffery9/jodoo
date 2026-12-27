package jodoo.addons.document;

import jodoo.addons.document.models.DocumentDefs;
import jodoo.addons.document.models.DocumentService;
import jodoo.addons.hr.models.HrDefs;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AttachmentService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/document/tests/features/document_management.feature. */
public class DocumentBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env env;

    @Before
    public void setup() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(DocumentDefs.defs());
        defs.addAll(HrDefs.defs());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static int intOf(Object v) { return ((Number) v).intValue(); }

    private List<Integer> versionsOf(int documentId) {
        return env.search(DocumentDefs.VERSION, Query.of().domain(
                List.of(List.of("document_id", "=", documentId))));
    }

    @Test("Given the document addon package is registered; when ModuleManager installs it and then uninstalls it; then the package depends on hr and document, version, share and official workflow models and their methods are live while installed, document management uses hr.org.unit instead of defining its own organization units or members, and the package declares eight access rows and owned rows are removed on uninstall")
    public void addonInstallsAndWithdrawsModels() throws Exception {
        isTrue(AddonPackage.discover().contains("document"));
        eq(AddonPackage.codeModels("document").size(), 8);
        eq(AddonPackage.accessCsv("document").size(), 8);
        for (AddonPackage.AccessRow row : AddonPackage.accessCsv("document"))
            isFalse(row.modelRef().contains("document_org"), "document must not own org unit ACL rows");
        for (jodoo.core.module.AddonCode.ModelSpec spec : AddonPackage.codeModels("document"))
            isFalse(spec.name().startsWith("document.org."),
                    "document must not declare its own org unit models");

        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        isTrue(manager.current().model(DocumentDefs.DOCUMENT) == null);
        long before = manager.generation();
        modules.install("document");
        isTrue(manager.generation() > before, "install must publish a new generation");
        notNull(manager.current().model(HrDefs.ORG_UNIT), "document dependency hr must be installed");
        isTrue(manager.current().model("document.org.unit") == null,
                "document must use hr.org.unit instead of its own unit model");
        isTrue(manager.current().model("document.org.member") == null,
                "document must use hr assignments instead of its own membership model");
        for (String model : List.of(DocumentDefs.DOCUMENT, DocumentDefs.VERSION, DocumentDefs.SHARE))
            notNull(manager.current().model(model));
        for (String method : List.of("add_version", "action_activate", "action_archive", "create_share"))
            isTrue(manager.current().defs().stream()
                    .filter(d -> DocumentDefs.DOCUMENT.equals(d.target()))
                    .anyMatch(d -> d.methods.containsKey(method)), "missing method " + method);
        isTrue(manager.current().defs().stream()
                .filter(d -> DocumentDefs.SHARE.equals(d.target()))
                .anyMatch(d -> d.methods.containsKey("action_revoke")), "missing share revoke method");

        Env installed = new Env(manager.current(), memory);
        int id = installed.create(DocumentDefs.DOCUMENT, Map.of("name", "Installed"));
        eq(installed.read(DocumentDefs.DOCUMENT, id, "state"), "draft");
        int version = intOf(installed.invoke(DocumentDefs.DOCUMENT, List.of(id), "add_version",
                base64("hello"), "hello.txt", "note"));
        eq(intOf(installed.read(DocumentDefs.VERSION, version, "document_id")), id);

        modules.uninstall("document");
        isTrue(manager.current().model(DocumentDefs.DOCUMENT) == null);
        notNull(manager.current().model(HrDefs.ORG_UNIT), "uninstalling document keeps its hr dependency");
        isTrue(memory.get(DocumentDefs.DOCUMENT, id) == null, "owned rows must be removed on uninstall");
    }

    @Test("Given a document record in a runtime with the document models; when I add a text version and then an HTML version; then the document advances its version number and current checksum, size and mimetype, each version row stores canonical content and derived metadata, and the earlier version row keeps its original content and metadata")
    public void addVersionsDerivesMetadataAndPreservesHistory() throws Exception {
        int doc = env.create(DocumentDefs.DOCUMENT, Map.of("name", "Report", "description", "Spec"));
        byte[] text = "hello world".getBytes(StandardCharsets.UTF_8);
        String textB64 = Base64.getEncoder().encodeToString(text);
        int v1 = intOf(env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "add_version",
                textB64, "report.txt", "first"));
        String textChecksum = AttachmentService.checksum(text);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 1);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "file_size"), 11);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "checksum"), textChecksum);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "mimetype"), "text/plain");
        eq(intOf(env.read(DocumentDefs.VERSION, v1, "document_id")), doc);
        eq(env.read(DocumentDefs.VERSION, v1, "version_no"), 1);
        eq(env.read(DocumentDefs.VERSION, v1, "file_size"), 11);
        eq(env.read(DocumentDefs.VERSION, v1, "checksum"), textChecksum);
        eq(env.read(DocumentDefs.VERSION, v1, "mimetype"), "text/plain");
        eq(env.read(DocumentDefs.VERSION, v1, "datas"), textB64);

        byte[] html = "<h1>hi</h1>".getBytes(StandardCharsets.UTF_8);
        String htmlB64 = Base64.getEncoder().encodeToString(html);
        int v2 = intOf(env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "add_version",
                htmlB64, "page.html", "html"));
        String htmlChecksum = AttachmentService.checksum(html);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 2);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "file_size"), html.length);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "checksum"), htmlChecksum);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "mimetype"), "text/plain");
        eq(env.read(DocumentDefs.VERSION, v2, "version_no"), 2);
        eq(env.read(DocumentDefs.VERSION, v2, "mimetype"), "text/plain");
        eq(env.read(DocumentDefs.VERSION, v2, "datas"), htmlB64);
        eq(env.read(DocumentDefs.VERSION, v1, "version_no"), 1);
        eq(env.read(DocumentDefs.VERSION, v1, "checksum"), textChecksum);
        eq(env.read(DocumentDefs.VERSION, v1, "datas"), textB64);
        eq(versionsOf(doc).size(), 2);
    }

    @Test("Given a document with one version; when I add a version with invalid base64 or add a version to an archived document; then both writes are rejected and the stored version count and document metadata stay unchanged")
    public void rejectedVersionWritesLeaveDataUnchanged() throws Exception {
        int doc = env.create(DocumentDefs.DOCUMENT, Map.of("name", "Guarded"));
        byte[] bytes = "v1".getBytes(StandardCharsets.UTF_8);
        env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "add_version",
                Base64.getEncoder().encodeToString(bytes), "one.txt", "v1");
        String checksum = String.valueOf(env.read(DocumentDefs.DOCUMENT, doc, "checksum"));
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 1);
        eq(versionsOf(doc).size(), 1);

        throwsOf(IllegalArgumentException.class, () -> env.invoke(DocumentDefs.DOCUMENT, List.of(doc),
                "add_version", "%%%not-base64%%%", "bad.txt", "bad"));
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 1);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "checksum"), checksum);
        eq(versionsOf(doc).size(), 1);

        env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "action_archive");
        throwsOf(IllegalStateException.class, () -> env.invoke(DocumentDefs.DOCUMENT, List.of(doc),
                "add_version", base64("v2"), "two.txt", "v2"));
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 1);
        eq(env.read(DocumentDefs.DOCUMENT, doc, "checksum"), checksum);
        eq(versionsOf(doc).size(), 1);
        eq(env.read(DocumentDefs.VERSION, versionsOf(doc).get(0), "checksum"), checksum);
    }

    @Test("Given an active document with a share link; when I resolve the token, revoke it and then create and expire another link; then only the live link resolves to the document and unknown tokens, revoked links, expired links and past expiry declarations are rejected")
    public void shareLinksResolveAndExpire() throws Exception {
        int doc = env.create(DocumentDefs.DOCUMENT, Map.of("name", "Shared"));
        env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "action_activate");
        int share1 = intOf(env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "create_share",
                LocalDate.now().plusDays(7).toString()));
        String token1 = String.valueOf(env.read(DocumentDefs.SHARE, share1, "token"));
        isFalse(token1.isBlank(), "share token must be generated");
        eq(intOf(env.read(DocumentDefs.SHARE, share1, "document_id")), doc);
        eq(DocumentService.resolveShare(env, token1), doc);
        eq(DocumentService.resolveShare(env, "unknown-token"), 0);

        env.invoke(DocumentDefs.SHARE, List.of(share1), "action_revoke");
        isTrue(jodoo.core.expr.Values.bool(env.read(DocumentDefs.SHARE, share1, "revoked")),
                "revoked flag must be set");
        eq(DocumentService.resolveShare(env, token1), 0);

        int share2 = intOf(env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "create_share", null));
        String token2 = String.valueOf(env.read(DocumentDefs.SHARE, share2, "token"));
        isFalse(token2.equals(token1), "tokens must be unique");
        eq(DocumentService.resolveShare(env, token2), doc);
        env.write(DocumentDefs.SHARE, List.of(share2),
                Map.of("expires_on", LocalDate.now().minusDays(1).toString()));
        eq(DocumentService.resolveShare(env, token2), 0);

        throwsOf(IllegalArgumentException.class, () -> env.invoke(DocumentDefs.DOCUMENT, List.of(doc),
                "create_share", LocalDate.now().minusDays(1).toString()));
        throwsOf(IllegalArgumentException.class, () -> env.invoke(DocumentDefs.DOCUMENT, List.of(doc),
                "create_share", "not-a-date"));
    }

    @Test("Given a draft document; when I activate and archive it, then attempt activation, versioning and sharing again; then draft becomes active and active becomes archived and reactivation, new versions and new shares on the archived document are rejected with unchanged data")
    public void lifecycleGuardsArchivedDocuments() throws Exception {
        int doc = env.create(DocumentDefs.DOCUMENT, Map.of("name", "Lifecycle"));
        eq(env.read(DocumentDefs.DOCUMENT, doc, "state"), "draft");
        env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "action_activate");
        eq(env.read(DocumentDefs.DOCUMENT, doc, "state"), "active");
        env.invoke(DocumentDefs.DOCUMENT, List.of(doc), "action_archive");
        eq(env.read(DocumentDefs.DOCUMENT, doc, "state"), "archived");

        throwsOf(IllegalStateException.class, () -> env.invoke(DocumentDefs.DOCUMENT,
                List.of(doc), "action_activate"));
        throwsOf(IllegalStateException.class, () -> env.invoke(DocumentDefs.DOCUMENT,
                List.of(doc), "add_version", base64("late"), "late.txt", "late"));
        throwsOf(IllegalStateException.class, () -> env.invoke(DocumentDefs.DOCUMENT,
                List.of(doc), "create_share", null));
        eq(env.read(DocumentDefs.DOCUMENT, doc, "state"), "archived");
        eq(env.read(DocumentDefs.DOCUMENT, doc, "version_no"), 0);
        eq(versionsOf(doc).size(), 0);
        eq(env.search(DocumentDefs.SHARE, Query.of().domain(
                List.of(List.of("document_id", "=", doc)))).size(), 0);
    }
}
