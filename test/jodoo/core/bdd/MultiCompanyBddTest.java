package jodoo.core.bdd;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R18 multi-company context, defaults, check_company and record rules. */
public class MultiCompanyBddTest {
    private static final String DOC = "mc.doc";
    private static final String REF = "mc.ref";

    private RegistryManager mgr;
    private Store store;
    private Env root;
    private AclService acl;
    private int companyA, companyB, companyC, userMulti, userSingle;

    private static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>(Fixtures.resCompatibleModels());
        out.add(ModelDef.define("test", REF)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("set_null").build())
                .build());
        out.add(ModelDef.define("test", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("set_null").build())
                .field(FieldDef.of("ref_id", FieldType.MANY2ONE)
                        .comodel(REF).ondelete("set_null").build())
                .build());
        return out;
    }

    private void setUp() throws Exception {
        mgr = RegistryPresets.withResModels(defs());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        root = Env.bootstrap(mgr.current(), store);
        acl = new AclService();
        int currency = BddSupport.resCurrency(root, "USD", "$");
        companyA = BddSupport.resCompany(root, "Alpha", currency);
        companyB = BddSupport.resCompany(root, "Beta", currency);
        companyC = BddSupport.resCompany(root, "Gamma", currency);
        int group = BddSupport.resGroup(root, "Internal User", null);
        BddSupport.resUser(root, "admin", "Admin", companyA, List.of(group));
        userMulti = BddSupport.resUser(root, "multi", "Multi", companyA, List.of(group));
        userSingle = BddSupport.resUser(root, "single", "Single", companyA, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(userMulti), Map.of("company_ids", List.of(companyA, companyB)));
        root.write(ResDefs.RES_USERS, List.of(userSingle), Map.of("company_ids", List.of(companyA)));

        for (String model : List.of(DOC, REF)) access(model);
        rule("[['company_id', 'in', allowed_company_ids]]");
    }

    private void access(String model) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "full " + model);
        vals.put("model_id", BddSupport.modelId(root, model));
        vals.put("perm_read", true);
        vals.put("perm_write", true);
        vals.put("perm_create", true);
        vals.put("perm_unlink", true);
        root.create(AclDefs.IR_MODEL_ACCESS, vals);
    }

    private int rule(String domain) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "company rule " + domain);
        vals.put("model_id", BddSupport.modelId(root, DOC));
        vals.put("domain_force", domain);
        vals.put("perm_read", true);
        vals.put("perm_write", true);
        vals.put("perm_create", true);
        vals.put("perm_unlink", true);
        return root.create(AclDefs.IR_RULE, vals);
    }

    private Env user(int uid) { return new Env(mgr.current(), store, uid).withAcl(acl); }
    private Env multi(List<Integer> allowed) {
        return user(userMulti).withContext(Map.of("allowed_company_ids", allowed));
    }

    @Test("Given allowed_company_ids; when a user creates a document without company_id; then company_id defaults to the first allowed company")
    public void companyDefaultedCreation() throws Exception {
        setUp();
        Env env = multi(List.of(companyB, companyA));
        int id = env.create(DOC, Map.of("name", "B-doc"));
        eq(root.read(DOC, id, "company_id"), companyB);
        eq(env.defaultGet(DOC, List.of("company_id")).get("company_id"), companyB);
        int explicit = env.create(DOC, Map.of("name", "A-doc", "company_id", companyA));
        eq(root.read(DOC, explicit, "company_id"), companyA);
    }

    @Test("Given a user's company_ids; when allowed_company_ids is not a non-empty subset; then context validation fails without changing generation")
    public void allowedCompanyIdsSubsetValidation() throws Exception {
        setUp();
        long generation = mgr.generation();
        Throwable outside = throwsOf(IllegalArgumentException.class, () ->
                user(userSingle).withContext(Map.of("allowed_company_ids", List.of(companyA, companyB))));
        isTrue(String.valueOf(outside.getMessage()).contains("subset"), String.valueOf(outside.getMessage()));
        throwsOf(IllegalArgumentException.class, () ->
                user(userSingle).withContext(Map.of("allowed_company_ids", List.of())));
        throwsOf(IllegalArgumentException.class, () ->
                user(userSingle).withContext(Map.of("allowed_company_ids", List.of(companyA, companyA))));
        throwsOf(IllegalArgumentException.class, () ->
                user(userSingle).withContext(Map.of("allowed_company_ids", "bad")));
        eq(mgr.generation(), generation);
        eq(user(userSingle).withContext(Map.of("allowed_company_ids", List.of(companyA)))
                .defaultGet(DOC, List.of("company_id")).get("company_id"), companyA);
    }

    @Test("Given a company-scoped record rule; when allowed_company_ids switches; then record-rule results follow the active context")
    public void companySwitchChangesRecordRules() throws Exception {
        setUp();
        root.create(DOC, Map.of("name", "A", "company_id", companyA));
        root.create(DOC, Map.of("name", "B", "company_id", companyB));
        eq(multi(List.of(companyA)).search(DOC, List.of()).size(), 1);
        eq(multi(List.of(companyB)).search(DOC, List.of()).size(), 1);
        eq(multi(List.of(companyA, companyB)).search(DOC, List.of()).size(), 2);

        // Replace the rule with Odoo's legacy user.company_id.id form: env.company is allowed_company_ids[0].
        for (int id : root.store.ids(AclDefs.IR_RULE)) root.unlink(AclDefs.IR_RULE, List.of(id));
        rule("[['company_id', '=', user.company_id.id]]");
        int idA = multi(List.of(companyA)).search(DOC, List.of()).get(0);
        eq(root.read(DOC, idA, "name"), "A");
        int idB = multi(List.of(companyB)).search(DOC, List.of()).get(0);
        eq(root.read(DOC, idB, "name"), "B");
    }

    @Test("Given check_company; when a cross-company reference or company is written; then validation rejects it")
    public void crossCompanyReferenceRejected() throws Exception {
        setUp();
        int refB = root.create(REF, Map.of("name", "ref-B", "company_id", companyB));
        int refA = root.create(REF, Map.of("name", "ref-A", "company_id", companyA));
        Env env = multi(List.of(companyA));
        Throwable err = throwsOf(IllegalArgumentException.class, () ->
                env.create(DOC, Map.of("name", "cross", "company_id", companyA, "ref_id", refB)));
        isTrue(String.valueOf(err.getMessage()).contains("cross-company reference"),
                String.valueOf(err.getMessage()));
        throwsOf(IllegalArgumentException.class, () ->
                env.create(DOC, Map.of("name", "outside", "company_id", companyC)));
        int ok = env.create(DOC, Map.of("name", "same", "company_id", companyA, "ref_id", refA));
        eq(root.read(DOC, ok, "ref_id"), refA);
        Throwable change = throwsOf(IllegalArgumentException.class, () ->
                multi(List.of(companyA, companyB)).write(DOC, List.of(ok), Map.of("company_id", companyB)));
        isTrue(String.valueOf(change.getMessage()).contains("cannot change company_id"),
                String.valueOf(change.getMessage()));
        int forced = env.withContext(Map.of("check_company", false))
                .create(DOC, Map.of("name", "forced", "company_id", companyA, "ref_id", refB));
        eq(root.read(DOC, forced, "ref_id"), refB);
    }

    @Test("Given sudo; when the company-restricted user bypasses check_company; then cross-company writes succeed")
    public void sudoBypassesCompanyChecks() throws Exception {
        setUp();
        int refB = root.create(REF, Map.of("name", "ref-B", "company_id", companyB));
        int id = multi(List.of(companyA)).create(DOC, Map.of("name", "A"));
        Env su = multi(List.of(companyA)).sudo();
        su.write(DOC, List.of(id), Map.of("company_id", companyB, "ref_id", refB));
        eq(root.read(DOC, id, "company_id"), companyB);
        eq(root.read(DOC, id, "ref_id"), refB);
    }
}
