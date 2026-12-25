package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_model_fields_groups.feature. */
public class IrModelFieldsGroupsBddTest {
    private static final String DOC = "doc.guarded";

    @Test("Given a custom model with a secret field and ir.model.fields.groups_id M2M; when I assign a sales group to groups_id on the secret field; then a user without the group cannot read, write or see that field in fields_get, a user with the group or an implied parent group can read and write it, and superuser bypasses the restriction")
    public void groupsIdRestrictsFieldAccess() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.add(ModelDef.define("doc", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR).build())
                .build());
        RegistryManager mgr = RegistryPresets.withResModels(defs);
        MemoryStore store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        AclService acl = new AclService();

        int company = resCompany(root, "Acme", resCurrency(root, "USD", "$"));
        int sales = resGroup(root, "Sales", null);
        int manager = resGroup(root, "Manager", List.of(sales));
        GroupService.sync(root);
        int allowed = BddSupport.resUser(root, "alice", "Alice", company, List.of(sales));
        int implied = BddSupport.resUser(root, "carol", "Carol", company, List.of(manager));
        int denied = BddSupport.resUser(root, "bob", "Bob", company, List.of());
        root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", "doc.guarded access",
                "model_id", BddSupport.modelId(root, DOC),
                "perm_read", true, "perm_write", true, "perm_create", true, "active", true));

        int docModelId = BddSupport.modelId(root, DOC);
        int fieldRow = -1;
        for (Map<String, Object> row : root.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of()))
            if (row.get("model_id") instanceof Number mid && mid.intValue() == docModelId
                    && "secret".equals(row.get("name")))
                fieldRow = ((Number) row.get("id")).intValue();
        isTrue(fieldRow > 0, "missing ir.model.fields row for secret");
        isTrue(root.reg.model(MetaModelDefs.IR_MODEL_FIELD).fields.containsKey("groups_id"));

        root.write(MetaModelDefs.IR_MODEL_FIELD, List.of(fieldRow),
                Map.of("groups_id", List.of(sales)));
        int id = root.create(DOC, Map.of("name", "Contract", "secret", "classified"));

        Env deniedEnv = new Env(mgr.current(), store, denied, acl);
        isFalse(acl.visibleFields(deniedEnv, DOC).contains("secret"));
        notNull(throwsOf(AccessError.class, () -> deniedEnv.read(DOC, id, "secret")));
        notNull(throwsOf(AccessError.class, () -> deniedEnv.write(DOC, List.of(id),
                Map.of("secret", "leak"))));
        eq(deniedEnv.read(DOC, id, "name"), "Contract");

        for (int uid : List.of(allowed, implied)) {
            Env user = new Env(mgr.current(), store, uid, acl);
            isTrue(acl.visibleFields(user, DOC).contains("secret"));
            eq(user.read(DOC, id, "secret"), uid == allowed ? "classified" : "updated-" + allowed);
            user.write(DOC, List.of(id), Map.of("secret", "updated-" + uid));
        }
        eq(root.read(DOC, id, "secret"), "updated-" + implied);
        isTrue(acl.visibleFields(root, DOC).contains("secret"));

        // Removing the restriction restores field access for the denied user.
        root.write(MetaModelDefs.IR_MODEL_FIELD, List.of(fieldRow), Map.of("groups_id", List.of()));
        eq(deniedEnv.read(DOC, id, "secret"), "updated-" + implied);
    }
}
