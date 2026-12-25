package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.ir.AclService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.I18nService;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R28 internationalization. */
public class I18nBddTest {
    private static final String DOC = "doc.localized";

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;

        Runtime() throws Exception {
            List<ModelDef> defs = new java.util.ArrayList<>(Fixtures.resCompatibleModels());
            defs.add(docModel());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            I18nService.reload(mgr.current());
            root = new Env(mgr.current(), store);
        }
    }

    private static ModelDef docModel() {
        return ModelDef.define("doc", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).translate(true).build())
                .field(FieldDef.of("notes", FieldType.TEXT).translate(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").translate(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR).groups("base.group_system").build())
                .build();
    }

    @Test("Given a model with translated char and selection fields; when a record is created in English; then untranslated languages fall back and JSON and PO catalogs resolve")
    public void languageFallbackAndCatalogs() throws Exception {
        Runtime r = new Runtime();
        int id = r.root.create(DOC, Map.of("name", "Invoice", "state", "open"));
        Env fr = r.root.withContext(Map.of("lang", "fr_FR"));
        Env de = r.root.withContext(Map.of("lang", "de_DE"));
        eq(fr.read(DOC, id, "name"), "Invoice");
        eq(I18nService.gettext(fr, "Hello"), "Hello");

        String json = "{\"Hello\":\"Bonjour\","
                + "\"model|doc.localized,name#" + id + "|Invoice\":\"Facture\","
                + "\"selection|doc.localized,state|open\":\"Ouvert\"}";
        eq(I18nService.loadLang(r.root, "fr_FR", json), 3);
        eq(fr.read(DOC, id, "name"), "Facture");
        eq(r.root.read(DOC, id, "name"), "Invoice");
        eq(I18nService.gettext(fr, "Hello"), "Bonjour");
        eq(I18nService.selectionLabel(fr, DOC, "state", "open"), "Ouvert");
        eq(I18nService.selectionLabel(fr, DOC, "state", "done"), "done");

        String po = "#. model|doc.localized,name#" + id + "|Invoice\n"
                + "msgid \"Invoice\"\nmsgstr \"Rechnung\"\n\n"
                + "msgid \"Hello\"\nmsgstr \"Hallo\"\n";
        eq(I18nService.loadLang(r.root, "de_DE", po), 2);
        eq(de.read(DOC, id, "name"), "Rechnung");
        eq(I18nService.gettext(de, "Hello"), "Hallo");

        Map<String, String> exported = I18nService.exportTerms(r.root, "fr_FR");
        eq(exported.get("code|_|Hello"), "Bonjour");
        eq(exported.get("model|doc.localized,name#" + id + "|Invoice"), "Facture");
    }

    @Test("Given translated fields; when a French write is rolled back; then source and translation are unchanged")
    public void translatedWritesAndRollback() throws Exception {
        Runtime r = new Runtime();
        int id = r.root.create(DOC, Map.of("name", "Order"));
        Env fr = r.root.withContext(Map.of("lang", "fr_FR"));
        fr.write(DOC, List.of(id), Map.of("name", "Commande"));
        eq(fr.read(DOC, id, "name"), "Commande");
        eq(r.root.read(DOC, id, "name"), "Order");
        isTrue(r.mgr.current().model("ir.translation") == null, "translations must be inline, not a separate table");
        Object inline = r.store.get(DOC, id).get("name__trans");
        isTrue(inline instanceof Map<?, ?>, "inline translation map must live on the record row");
        eq(((Map<?, ?>) inline).get("fr_FR"), "Commande");
        eq(I18nService.exportTerms(r.root, "fr_FR").get("model|doc.localized,name#" + id + "|Order"), "Commande");

        throwsOf(IllegalArgumentException.class, () -> fr.write(DOC, List.of(id),
                Map.of("name", "Annulee", "state", "invalid-state")));
        eq(fr.read(DOC, id, "name"), "Commande");
        eq(r.root.read(DOC, id, "name"), "Order");
        eq(I18nService.exportTerms(r.root, "fr_FR").size(), 1);
    }

    @Test("Given a restricted field; when fields_get is called in French; then labels and selection options are translated while ACL visibility is unchanged")
    public void fieldsGetTranslationAndAcl() throws Exception {
        Runtime r = new Runtime();
        int id = r.root.create(DOC, Map.of("name", "Invoice", "state", "open"));
        I18nService.loadLang(r.root, "fr_FR",
                "{\"code|_|Name\":\"Nom\","
                + "\"selection|doc.localized,state|open\":\"Ouvert\","
                + "\"selection|doc.localized,state|done\":\"Termine\"}");
        int group = BddSupport.resGroup(r.root, "User", null);
        int sysGroup = BddSupport.resGroup(r.root, "System", null);
        XmlIds.register(r.root, "base", "group_system", jodoo.core.res.ResDefs.RES_GROUPS, sysGroup, true);
        BddSupport.resUser(r.root, "admin", "Admin",
                BddSupport.resCompany(r.root, "Alpha", BddSupport.resCurrency(r.root, "USD", "$")),
                List.of(sysGroup));
        int plain = BddSupport.resUser(r.root, "plain", "Plain",
                BddSupport.resCompany(r.root, "Alpha", BddSupport.resCurrency(r.root, "USD", "$")),
                List.of(group));
        AclService acl = new AclService();
        r.root.create(jodoo.core.ir.AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "doc read", "model_id", BddSupport.modelId(r.root, DOC),
                "perm_read", true, "active", true));
        Env user = new Env(r.mgr.current(), r.store, plain, acl)
                .withContext(Map.of("lang", "fr_FR"));
        RpcServer rpc = new RpcServer(r.mgr, r.store,
                new jodoo.core.module.ModuleManager(r.mgr, r.store), true, true, true);
        RpcServer.Reply reply = rpc.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call_kw\","
                + "\"params\":{\"model\":\"" + DOC + "\",\"method\":\"fields_get\",\"args\":[],"
                + "\"context\":{\"uid\":" + plain + ",\"lang\":\"fr_FR\"}}}");
        eq(reply.status(), 200);
        Map<String, Object> fields = (Map<String, Object>) Json.object(reply.json()).get("result");
        notNull(fields);
        isTrue(!fields.containsKey("secret"), String.valueOf(fields.keySet()));
        Map<?, ?> name = (Map<?, ?>) fields.get("name");
        eq(name.get("translate"), true);
        Map<?, ?> state = (Map<?, ?>) fields.get("state");
        eq(state.get("selection"), List.of(List.of("open", "Ouvert"), List.of("done", "Termine")));
        eq(user.read(DOC, id, "name"), "Invoice");
        eq(I18nService.selectionLabel(user, DOC, "state", "done"), "Termine");
    }

    @Test("Given a file-based addon catalog; when the catalog file changes and the registry generation advances; then the new generation reads the updated translation")
    public void catalogReloadOnGenerationChange() throws Exception {
        Runtime r = new Runtime();
        Path addons = Files.createTempDirectory("jodoo-i18n");
        Path i18n = Files.createDirectories(addons.resolve("demo").resolve("i18n"));
        Path file = i18n.resolve("fr_FR.json");
        Files.writeString(file, "{\"Hello\":\"Bonjour\"}");
        String previous = System.getProperty("jodoo.addons");
        System.setProperty("jodoo.addons", addons.toString());
        try {
            Env fr = r.root.withContext(Map.of("lang", "fr_FR"));
            eq(I18nService.gettext(fr, "Hello"), "Bonjour");
            long gen = r.mgr.generation();
            Files.writeString(file, "{\"Hello\":\"Salut\"}");
            r.mgr.addModel(ModelDef.define("doc", "doc.reloaded")
                    .field(FieldDef.of("name", FieldType.CHAR).build()).build());
            isTrue(r.mgr.generation() > gen, "generation must advance");
            eq(I18nService.gettext(new Env(r.mgr.current(), r.store).withContext(Map.of("lang", "fr_FR")),
                    "Hello"), "Salut");
        } finally {
            if (previous == null) System.clearProperty("jodoo.addons");
            else System.setProperty("jodoo.addons", previous);
            Files.deleteIfExists(file);
            Files.deleteIfExists(i18n);
            Files.deleteIfExists(addons.resolve("demo"));
            Files.deleteIfExists(addons);
        }
    }
}
