package jodoo.core.bdd;

import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModel;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.CsvService;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.security.MaskingService;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/field_masking.feature. */
public class FieldMaskingBddTest {
    private static final String CONTACT = "mask.contact";
    private static final String VAULT = "mask.vault";

    private RegistryManager mgr;
    private Store store;
    private Env root;
    private int revealUid, plainUid;

    @Before
    public void setup() throws Exception {
        MaskingService.removeKey("vault-key");
        mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        mgr.addDeclaration(ModelDef.define("demo", CONTACT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("email", FieldType.CHAR)
                        .mask("email", "base.group_reveal").build())
                .field(FieldDef.of("phone", FieldType.CHAR)
                        .mask("phone", "base.group_reveal").build())
                .field(FieldDef.of("card", FieldType.CHAR)
                        .mask("card", "base.group_reveal").build())
                .field(FieldDef.of("secret", FieldType.CHAR)
                        .mask("partial", "base.group_reveal").build())
                .field(FieldDef.of("note", FieldType.CHAR)
                        .mask("full", "base.group_reveal").build())
                .field(FieldDef.of("email_copy", FieldType.CHAR)
                        .compute("email", "email").build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(CONTACT).build())
                .build());
        mgr.addDeclaration(ModelDef.define("demo", VAULT)
                .recName("label")
                .field(FieldDef.of("label", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("token", FieldType.CHAR)
                        .protect("encrypt", "vault-key").mask("partial").build())
                .field(FieldDef.of("lookup", FieldType.CHAR)
                        .protect("tokenize", "vault-key").build())
                .build());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        root = new Env(mgr.current(), store);
        GroupService.sync(root);
        int revealGroup = BddSupport.resGroup(root, "Reveal", null);
        XmlIds.register(root, "base", "group_reveal", ResDefs.RES_GROUPS, revealGroup, true);
        int company = BddSupport.resCompany(root, "Acme", BddSupport.resCurrency(root, "USD", "$"));
        revealUid = BddSupport.resUser(root, "alice", "Alice", company, List.of(revealGroup));
        plainUid = BddSupport.resUser(root, "bob", "Bob", company, List.of());
        for (String model : List.of(CONTACT, VAULT)) {
            root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "access " + model, "model_id", BddSupport.modelId(root, model),
                    "perm_read", true, "perm_create", true, "perm_write", true, "active", true));
        }
    }

    @After
    public void teardown() { MaskingService.removeKey("vault-key"); }

    private int createContact() throws Exception {
        return root.create(CONTACT, Map.of(
                "name", "Jane Doe",
                "email", "jane.doe@example.com",
                "phone", "+1 (555) 123-4567",
                "card", "4111-1111-1111-4242",
                "secret", "TopSecretValue",
                "note", "Confidential"));
    }

    @Test("Given a model with email, phone, card and secret fields masked for restricted readers; when a restricted user reads records through ORM, group, name_get, read_group and CSV export; then each field is redacted according to its policy and a reveal-group user and superuser see the original values")
    public void dynamicMaskPoliciesCoverAllReadPaths() throws Exception {
        int id = createContact();
        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
        Env privileged = new Env(mgr.current(), store, revealUid, new jodoo.core.ir.AclService());

        Map<String, Object> row = restricted.read(CONTACT, List.of(id), List.of()).get(0);
        eq(row.get("email"), "j***@example.com");
        eq(row.get("phone"), "***-4567");
        eq(row.get("card"), "****-****-****-4242");
        eq(row.get("secret"), "To***ue");
        eq(row.get("note"), "******");
        eq(restricted.read(CONTACT, id, "email"), "j***@example.com");
        eq(restricted.searchRead(CONTACT, List.of(), List.of("email", "phone")).get(0).get("email"),
                "j***@example.com");
        eq(restricted.nameGet(CONTACT, List.of(id)).get(0).get("name"), "Jane Doe");
        eq(restricted.readGroup(CONTACT, Query.of(), List.of("email"), List.of()).get(0).get("email"),
                "j***@example.com");
        String csv = CsvService.exportCsv(restricted, CONTACT, List.of(id),
                List.of("name", "email", "card"), ',');
        isTrue(csv.contains("j***@example.com") && csv.contains("****-****-****-4242"), csv);
        isFalse(csv.contains("jane.doe@example.com") || csv.contains("4111-1111-1111-4242"), csv);

        eq(privileged.read(CONTACT, id, "email"), "jane.doe@example.com");
        eq(privileged.read(CONTACT, id, "card"), "4111-1111-1111-4242");
        eq(root.read(CONTACT, id, "email"), "jane.doe@example.com");
        eq(root.read(CONTACT, id, "note"), "Confidential");
    }

    @Test("Given a masked email field and a computed field derived from it; when a restricted user reads the computed field or traverses a dot path to the email; then neither returns the unmasked value")
    public void computedAndDotPathCannotInferMaskedValues() throws Exception {
        int parent = createContact();
        int child = root.create(CONTACT, Map.of("name", "Child", "parent_id", parent));
        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());

        eq(restricted.read(CONTACT, parent, "email_copy"), "j***@example.com");
        eq(jodoo.core.expr.Values.scalar(restricted, CONTACT, child, "parent_id.email"),
                "j***@example.com");
        isFalse(String.valueOf(jodoo.core.expr.Values.scalar(restricted, CONTACT, child, "parent_id.email"))
                .contains("jane.doe@example.com"));
        eq(root.read(CONTACT, parent, "email_copy"), "jane.doe@example.com");
    }

    @Test("Given a field protected with AES-GCM envelope encryption and another with deterministic tokenization; when records are written and read back with the configured keys; then stored rows contain no plaintext and round-trip to the original values and removing the key fails closed")
    public void atRestEncryptionAndTokenizationFailClosed() throws Exception {
        MaskingService.setKey("vault-key", "resolve-me-from-r31-secrets");
        int id = root.create(VAULT, Map.of(
                "label", "Card Record", "token", "4111-1111-1111-4242", "lookup", "customer-42"));
        Map<String, Object> stored = store.get(VAULT, id);
        isFalse(String.valueOf(stored).contains("4111-1111-1111-4242"));
        isFalse(String.valueOf(stored).contains("customer-42"));
        isTrue(String.valueOf(stored.get("token")).startsWith("v1:vault-key:"));
        isTrue(String.valueOf(stored.get("lookup")).startsWith("t1:vault-key:"));

        eq(root.read(VAULT, id, "token"), "4111-1111-1111-4242");
        eq(root.read(VAULT, List.of(id), List.of("token")).get(0).get("token"),
                "4111-1111-1111-4242");
        eq(root.searchRead(VAULT, List.of(List.of("id", "=", id)),
                List.of("token", "lookup")).get(0).get("token"), "4111-1111-1111-4242");
        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
        eq(restricted.read(VAULT, id, "token"), "41***42");
        eq(restricted.searchRead(VAULT, List.of(List.of("id", "=", id)),
                List.of("token")).get(0).get("token"), "41***42");
        eq(root.read(VAULT, id, "lookup"), String.valueOf(stored.get("lookup")));
        String token = String.valueOf(stored.get("lookup"));
        eq(MaskingService.tokenize("vault-key", "customer-42"), token);
        throwsOf(MaskingService.MaskingException.class,
                () -> MaskingService.decrypt("vault-key", String.valueOf(stored.get("token")) + "x"));

        MaskingService.removeKey("vault-key");
        throwsOf(MaskingService.MaskingException.class, () -> root.read(VAULT, id, "token"));
        throwsOf(MaskingService.MaskingException.class, () -> root.read(VAULT, id, "lookup"));
        throwsOf(MaskingService.MaskingException.class,
                () -> root.create(VAULT, Map.of("label", "Blocked", "token", "abc", "lookup", "def")));
    }

    @Test("Given a dynamically declared model with masking policies; when the meta model reloads declarations; then the mask policies and reveal groups remain active")
    public void maskMetadataSurvivesMetaReload() throws Exception {
        createContact();
        new MetaModel(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store)).reload();
        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
        Map<String, Object> row = restricted.searchRead(CONTACT, List.of(), List.of("email")).get(0);
        eq(row.get("email"), "j***@example.com");
        eq(root.read(CONTACT, 1, "email"), "jane.doe@example.com");
    }

    @Test("Given a field encrypted with an initial masking key; when the key is rotated and the stored field is migrated through Env; then new writes use the active key version and old ciphertext still decrypts, a bounded Env migration rewrites only old-version rows with full undo rollback, and non-superusers cannot rotate keys or migrate fields")
    public void keyRotationMigratesEncryptedFieldThroughEnv() throws Exception {
        String key = "vault-key";
        MaskingService.setKey(key, "first-secret");
        try {
            int a = root.create(VAULT, Map.of("label", "A",
                    "token", "4111-1111-1111-1111", "lookup", "c-1"));
            int b = root.create(VAULT, Map.of("label", "B",
                    "token", "4111-1111-1111-2222", "lookup", "c-2"));
            String oldEnvelope = String.valueOf(store.get(VAULT, a).get("token"));
            eq(MaskingService.envelopeKeyId(oldEnvelope), key);
            isTrue(MaskingService.isKeyVersionOf(key, key));

            String v2 = MaskingService.rotateKey(key, "second-secret");
            eq(v2, key + "-v2");
            eq(MaskingService.currentKeyId(key), v2);
            eq("old ciphertext must remain readable during rotation",
                    root.read(VAULT, a, "token"), "4111-1111-1111-1111");
            int c = root.create(VAULT, Map.of("label", "C",
                    "token", "4111-1111-1111-3333", "lookup", "c-3"));
            isTrue(String.valueOf(store.get(VAULT, c).get("token")).startsWith("v1:" + v2 + ":"));

            Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
            throwsOf(MaskingService.MaskingException.class,
                    () -> MaskingService.rotateField(restricted, VAULT, "token", key));
            throwsOf(MaskingService.MaskingException.class,
                    () -> MaskingService.rotateField(root, VAULT, "lookup", key));
            isTrue(String.valueOf(throwsOf(MaskingService.MaskingException.class,
                    () -> MaskingService.rotateField(root, VAULT, "lookup", key))
                    .getMessage()).contains("only AES-GCM"));

            throwsOf(IllegalStateException.class, () -> root.inTransaction(() -> {
                MaskingService.rotateField(root, VAULT, "token", key);
                throw new IllegalStateException("rollback rotation");
            }));
            eq("undo must restore old ciphertext", store.get(VAULT, a).get("token"), oldEnvelope);

            eq(MaskingService.rotateField(root, VAULT, "token", key), 2);
            eq("rotation is idempotent", MaskingService.rotateField(root, VAULT, "token", key), 0);
            eq(MaskingService.envelopeKeyId(String.valueOf(store.get(VAULT, a).get("token"))), v2);
            eq(MaskingService.envelopeKeyId(String.valueOf(store.get(VAULT, b).get("token"))), v2);
            eq(root.read(VAULT, a, "token"), "4111-1111-1111-1111");
            eq(root.read(VAULT, b, "token"), "4111-1111-1111-2222");
            eq(root.read(VAULT, c, "token"), "4111-1111-1111-3333");
            eq(restricted.read(VAULT, a, "token"), "41***11");
        } finally {
            MaskingService.removeKey(key);
        }
    }

    @Test("Given a restricted user, a masked contact field and a scripted agent provider; when the provider calls search_read on the masked field; then tool results and transcript messages contain only masked values")
    public void maskedValuesStayOutOfAgentTranscript() throws Exception {
        int id = createContact();
        Env restricted = new Env(mgr.current(), store, plainUid, new jodoo.core.ir.AclService());
        ModelProvider provider = (system, messages, tools) -> {
            boolean toolSeen = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (toolSeen) return ModelProvider.text("done");
            return new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("call-1",
                    "search_read",
                    "{\"model\":\"mask.contact\",\"fields\":[\"email\",\"card\"]}")));
        };
        AgentLoop.Result result = AgentService.run(restricted, "Find contact", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 1);
        String toolResult = String.valueOf(result.steps().get(0).get("result"));
        isFalse(toolResult.contains("jane.doe@example.com"), toolResult);
        isFalse(toolResult.contains("4111-1111-1111-4242"), toolResult);
        isTrue(toolResult.contains("j***@example.com"), toolResult);
        isTrue(toolResult.contains("****-****-****-4242"), toolResult);
        Map<String, Object> inspect = AgentService.inspect(root, result.runId());
        isFalse(String.valueOf(inspect).contains("jane.doe@example.com"), String.valueOf(inspect));
        isFalse(String.valueOf(inspect).contains("4111-1111-1111-4242"));
        eq(root.read(jodoo.core.ir.AgentDefs.RUN, result.runId(), "state"), "done");
        eq(restricted.read(CONTACT, id, "email"), "j***@example.com");
    }
}
