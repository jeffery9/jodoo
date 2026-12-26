package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/access_control.feature. */
public class AccessControlBddTest {
    private static final String DOC = "acl.doc";

    private RegistryManager mgr;
    private Store store;
    private Env root;
    private AclService acl;
    private int currency, companyA, companyB;
    private int groupUser, groupSystem, groupReader, groupReviewer, groupAuditor;
    private int userPlain, userSystem, userReader, userReviewer, userBoth;

    @Before
    public void setUp() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.add(docModel());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        root = Env.bootstrap(mgr.current(), store);
        acl = new AclService();

        currency = BddSupport.resCurrency(root, "USD", "$");
        companyA = BddSupport.resCompany(root, "Alpha", currency);
        companyB = BddSupport.resCompany(root, "Beta", currency);
        groupUser = BddSupport.resGroup(root, "Internal User", null);
        groupSystem = BddSupport.resGroup(root, "System", null);
        groupReader = BddSupport.resGroup(root, "Reader", List.of(groupUser));
        groupReviewer = BddSupport.resGroup(root, "Reviewer", List.of(groupUser));
        groupAuditor = BddSupport.resGroup(root, "Auditor", List.of(groupUser));
        XmlIds.register(root, "base", "group_user", ResDefs.RES_GROUPS, groupUser, true);
        XmlIds.register(root, "base", "group_system", ResDefs.RES_GROUPS, groupSystem, true);
        XmlIds.register(root, "base", "group_reader", ResDefs.RES_GROUPS, groupReader, true);

        root.write(ResDefs.RES_GROUPS, List.of(groupReader), Map.of("implied_ids", List.of(groupUser)));
        root.write(ResDefs.RES_GROUPS, List.of(groupReviewer), Map.of("implied_ids", List.of(groupUser)));
        root.write(ResDefs.RES_GROUPS, List.of(groupAuditor), Map.of("implied_ids", List.of(groupUser)));
        jodoo.core.res.GroupService.sync(root);

        // uid 1 is Odoo's SUPERUSER_ID; reserve it before creating test users.
        BddSupport.resUser(root, "admin", "Admin", companyA, List.of(groupUser));
        userPlain = BddSupport.resUser(root, "plain", "Plain", companyA, List.of(groupUser));
        userSystem = BddSupport.resUser(root, "sys", "Sys", companyA, List.of(groupSystem));
        userReader = BddSupport.resUser(root, "reader", "Reader", companyA, List.of(groupReader));
        userReviewer = BddSupport.resUser(root, "reviewer", "Reviewer", companyA, List.of(groupReviewer));
        userBoth = BddSupport.resUser(root, "both", "Both", companyA,
                List.of(groupReviewer, groupAuditor));
    }

    private static ModelDef docModel() {
        return ModelDef.define("base", DOC)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR).groups("base.group_system").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel(ResDefs.RES_COMPANY).ondelete("set_null").build())
                .field(FieldDef.of("amount", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private Env user(int uid) { return new Env(mgr.current(), store, uid).withAcl(acl); }

    private int aclRule(String name, Integer groupId, boolean active,
                        boolean read, boolean write, boolean create, boolean unlink) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("model_id", BddSupport.modelId(root, DOC));
        if (groupId != null) vals.put("group_id", groupId);
        vals.put("active", active);
        vals.put("perm_read", read);
        vals.put("perm_write", write);
        vals.put("perm_create", create);
        vals.put("perm_unlink", unlink);
        return root.create(AclDefs.IR_MODEL_ACCESS, vals);
    }

    private int rule(String name, String domain, List<Integer> groups,
                     boolean read, boolean write, boolean create, boolean unlink) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("model_id", BddSupport.modelId(root, DOC));
        vals.put("domain_force", domain);
        if (groups != null) vals.put("groups", groups);
        vals.put("perm_read", read);
        vals.put("perm_write", write);
        vals.put("perm_create", create);
        vals.put("perm_unlink", unlink);
        return root.create(AclDefs.IR_RULE, vals);
    }

    private int doc(String name, String secret, int company, int amount) throws Exception {
        return root.create(DOC, Map.of("name", name, "secret", secret,
                "company_id", company, "amount", amount));
    }

    private List<Integer> amounts(Env env) {
        List<Integer> out = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(DOC, List.of(), List.of("amount")))
            out.add(((Number) row.get("amount")).intValue());
        out.sort(Integer::compareTo);
        return out;
    }

    private Object rpc(int uid, String model, String method, List<?> args) throws Exception {
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true, true, true);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("model", model);
        params.put("method", method);
        params.put("args", args);
        params.put("context", Map.of("uid", uid));
        String body = Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw", "params", params));
        RpcServer.Reply reply = srv.handleJsonRpc(body);
        Map<String, Object> parsed = Json.object(reply.json());
        if (reply.status() != 200)
            throw new IllegalStateException(String.valueOf(parsed.get("error")));
        return parsed.get("result");
    }

    @Test("Given a res-enabled runtime with an ACL-protected document model; then ir.model.access and ir.rule are registered with permission flags and projected")
    public void aclModelsDeclared() {
        notNull(mgr.current().model(AclDefs.IR_MODEL_ACCESS));
        notNull(mgr.current().model(AclDefs.IR_RULE));
        isTrue(mgr.current().model(AclDefs.IR_MODEL_ACCESS).fields.containsKey("perm_unlink"));
        isTrue(mgr.current().model(AclDefs.IR_RULE).fields.containsKey("domain_force"));
        boolean access = false, rules = false;
        for (Map<String, Object> row : root.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (AclDefs.IR_MODEL_ACCESS.equals(row.get("model"))) access = true;
            else if (AclDefs.IR_RULE.equals(row.get("model"))) rules = true;
        isTrue(access && rules, "ACL models must be projected onto ir.model");
    }

    @Test("Given a res-enabled runtime; when superuser creates a document with a secret field; then superuser can read, write and unlink including secret")
    public void superuserBypassesAllLayers() throws Exception {
        Env su = root.withUser(1).withAcl(acl);
        int id = doc("A", "top-secret", companyA, 10);
        eq(su.read(DOC, id, "secret"), "top-secret");
        su.write(DOC, List.of(id), Map.of("secret", "updated", "amount", 20));
        eq(su.read(DOC, id, "secret"), "updated");
        su.unlink(DOC, List.of(id));
        isNull(root.store.get(DOC, id));
    }

    @Test("Given no ACL rules; when an unprivileged user reads documents; then access is denied on every operation")
    public void defaultDeny() throws Exception {
        int id = doc("A", "s", companyA, 10);
        Env u = user(userPlain);
        Throwable err = throwsOf(AccessError.class, () -> u.searchRead(DOC, List.of(), List.of()));
        isTrue(String.valueOf(err.getMessage()).contains("read")
                && String.valueOf(err.getMessage()).contains(DOC), String.valueOf(err.getMessage()));
        throwsOf(AccessError.class, () -> u.create(DOC, Map.of("name", "X")));
        throwsOf(AccessError.class, () -> u.write(DOC, List.of(id), Map.of("name", "X")));
        throwsOf(AccessError.class, () -> u.unlink(DOC, List.of(id)));
        throwsOf(AccessError.class, () -> u.search(DOC, List.of()));
    }

    @Test("Given a global model ACL granting read and create; when the user creates and reads; then write and unlink are denied")
    public void modelPermissionBits() throws Exception {
        aclRule("rw", null, true, true, false, true, false);
        Env u = user(userPlain);
        int id = u.create(DOC, Map.of("name", "X", "company_id", companyA));
        eq(u.read(DOC, id, "name"), "X");
        throwsOf(AccessError.class, () -> u.write(DOC, List.of(id), Map.of("name", "Y")));
        throwsOf(AccessError.class, () -> u.unlink(DOC, List.of(id)));
        eq(root.read(DOC, id, "name"), "X");
    }

    @Test("Given a model ACL granted to a parent group; when a user belongs to an implied child group; then read is granted")
    public void impliedGroupGrant() throws Exception {
        aclRule("reader", groupReader, true, true, false, false, false);
        doc("A", "s", companyA, 10);
        eq(user(userReader).search(DOC, List.of()).size(), 1);
        throwsOf(AccessError.class, () -> user(userPlain).search(DOC, List.of()));
    }

    @Test("Given an inactive global read ACL; when the unprivileged user reads; then access is denied")
    public void inactiveAclIgnored() throws Exception {
        aclRule("off", null, false, true, true, true, true);
        throwsOf(AccessError.class, () -> user(userPlain).search(DOC, List.of()));
    }

    @Test("Given a global read ACL; when an unprivileged user calls fields_get and reads; then secret is hidden and search_read omits it")
    public void fieldGroupsRead() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        int id = doc("A", "top-secret", companyA, 10);
        Env u = user(userPlain);
        Object fields = rpc(userPlain, "ir.model", "fields_get", List.of(DOC));
        notNull(fields);
        isTrue(!String.valueOf(fields).contains("secret"), String.valueOf(fields));
        isTrue(String.valueOf(fields).contains("name"), String.valueOf(fields));
        eq(u.read(DOC, id, "name"), "A");
        throwsOf(AccessError.class, () -> u.read(DOC, id, "secret"));
        List<Map<String, Object>> rows = u.searchRead(DOC, List.of(), List.of("name", "secret"));
        size(rows, 1);
        isTrue(!rows.get(0).containsKey("secret"), String.valueOf(rows));
        eq(rows.get(0).get("name"), "A");
    }

    @Test("Given a global read and create ACL; when the user creates with the secret field; then creation is denied and rolled back")
    public void fieldGroupsWrite() throws Exception {
        aclRule("rc", null, true, true, false, true, false);
        Env u = user(userPlain);
        throwsOf(AccessError.class, () -> u.create(DOC, Map.of("name", "X", "secret", "leak")));
        eq(root.searchCount(DOC, jodoo.core.orm.Query.of()), 0);
        int id = doc("A", "s", companyA, 10);
        throwsOf(AccessError.class, () -> u.write(DOC, List.of(id), Map.of("secret", "leak")));
        eq(root.read(DOC, id, "secret"), "s");
    }

    @Test("Given a secret field restricted to a parent group; when a user in an implied child group reads; then the secret is readable")
    public void fieldGroupsImplied() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        int id = doc("A", "top-secret", companyA, 10);
        eq(user(userSystem).read(DOC, id, "secret"), "top-secret");
        throwsOf(AccessError.class, () -> user(userReader).read(DOC, id, "secret"));
    }

    @Test("Given a global record rule on company_id; when documents exist in two companies; then only the user's company documents are visible")
    public void globalRecordRuleAnd() throws Exception {
        aclRule("rw", null, true, true, true, false, false);
        rule("own company", "[('company_id', '=', user.company_id.id)]", null, true, true, false, false);
        int a = doc("A", "s", companyA, 10);
        int b = doc("B", "s", companyB, 20);
        Env u = user(userPlain);
        eq(u.search(DOC, List.of()), List.of(a));
        eq(u.searchCount(DOC, jodoo.core.orm.Query.of()), 1);
        eq(u.read(DOC, a, "name"), "A");
        throwsOf(AccessError.class, () -> u.read(DOC, b, "name"));
        throwsOf(AccessError.class, () -> u.write(DOC, List.of(b), Map.of("name", "X")));
    }

    @Test("Given global and group record rules; then group rules are OR-ed and AND-ed with global rules")
    public void groupRecordRulesOr() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        rule("not 7", "[['amount', '!=', 7]]", null, true, false, false, false);
        rule("reviewer", "[('amount', '<=', 5)]", List.of(groupReviewer), true, false, false, false);
        rule("auditor", "[('amount', '>=', 10)]", List.of(groupAuditor), true, false, false, false);
        int d3 = doc("3", "s", companyA, 3);
        doc("7", "s", companyA, 7);
        int d20 = doc("20", "s", companyA, 20);
        eq(user(userReviewer).search(DOC, List.of()), List.of(d3));
        eq(user(userBoth).search(DOC, List.of()), List.of(d3, d20));
        eq(user(userPlain).search(DOC, List.of()), List.of(d3, d20));
    }

    @Test("Given a global record rule requiring amount at least 10; when creating amount 3; then create is denied and rolled back")
    public void recordRuleOnCreate() throws Exception {
        aclRule("rc", null, true, true, false, true, false);
        rule("min 10", "[('amount', '>=', 10)]", null, true, false, true, false);
        Env u = user(userPlain);
        throwsOf(AccessError.class, () -> u.create(DOC, Map.of("name", "low", "amount", 3)));
        eq(root.searchCount(DOC, jodoo.core.orm.Query.of()), 0);
        int id = u.create(DOC, Map.of("name", "ok", "amount", 12));
        eq(root.read(DOC, id, "amount"), 12);
    }

    @Test("Given a global record rule requiring amount at least 10; then unlink respects the rule")
    public void recordRuleOnUnlink() throws Exception {
        aclRule("ru", null, true, true, false, false, true);
        rule("min 10", "[('amount', '>=', 10)]", null, true, false, false, true);
        int low = doc("low", "s", companyA, 3);
        int high = doc("high", "s", companyA, 20);
        Env u = user(userPlain);
        throwsOf(AccessError.class, () -> u.unlink(DOC, List.of(low)));
        notNull(root.store.get(DOC, low));
        u.unlink(DOC, List.of(high));
        isNull(root.store.get(DOC, high));
    }

    @Test("Given a global read ACL; when searching on the secret field; then access is denied for unreadable domain fields")
    public void domainFieldAccess() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        Env u = user(userPlain);
        throwsOf(AccessError.class, () -> u.search(DOC, List.of(List.of("secret", "=", "x"))));
        throwsOf(AccessError.class, () -> u.searchCount(DOC,
                jodoo.core.orm.Query.of().domain(List.of(List.of("secret", "=", "x")))));
    }

    @Test("Given a global read ACL and a record rule; when using sudo; then all three layers are bypassed")
    public void sudoBypasses() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        rule("min 10", "[('amount', '>=', 10)]", null, true, false, false, false);
        int id = doc("low", "top-secret", companyA, 3);
        Env u = user(userPlain);
        throwsOf(AccessError.class, () -> u.read(DOC, id, "secret"));
        Env su = u.sudo();
        eq(su.read(DOC, id, "secret"), "top-secret");
        su.unlink(DOC, List.of(id));
        isNull(root.store.get(DOC, id));
    }

    @Test("Given a global read ACL and a superuser-created document; when JSON-RPC calls with the unprivileged uid; then fields_get and search_read omit secret and read fails")
    public void rpcAppliesCallerUid() throws Exception {
        aclRule("read", null, true, true, false, false, false);
        int id = doc("A", "top-secret", companyA, 10);
        Object fields = rpc(userPlain, "ir.model", "fields_get", List.of(DOC));
        isTrue(!String.valueOf(fields).contains("secret"), String.valueOf(fields));
        Object rows = rpc(userPlain, DOC, "search_read", List.of(List.of(), List.of("name", "secret")));
        isTrue(!String.valueOf(rows).contains("secret"), String.valueOf(rows));
        Map<String, Object> body = Json.object(new RpcServer(mgr, store,
                new ModuleManager(mgr, store), true, true, true).handleJsonRpc(Json.stringify(
                Map.of("jsonrpc", "2.0", "method", "call_kw", "params",
                        Map.of("model", DOC, "method", "read",
                                "args", List.of(List.of(id), List.of("secret")),
                                "context", Map.of("uid", userPlain))))).json());
        isTrue(body.containsKey("error"), String.valueOf(body));
    }

    @Test("Given a global read ACL and a superuser-created document; when the unprivileged user switches to sudo and back to its own uid; then the secret field and model remain protected and both views share one transaction state")
    public void aclSudoWithUserReattachesAcl() throws Exception {
        aclRule("read all", null, true, true, false, false, false);
        int id = doc("Doc", "top-secret", companyA, 3);
        Env user = user(userPlain);
        throwsOf(AccessError.class, () -> user.read(DOC, List.of(id), List.of("secret")));
        Env roundTrip = user.sudo().withUser(userPlain);
        eq(roundTrip.uid(), userPlain);
        notNull(roundTrip.acl);
        throwsOf(AccessError.class, () -> roundTrip.read(DOC, List.of(id), List.of("secret")));
        user.beginTransaction();
        int shared = roundTrip.sudo().create(DOC, Map.of("name", "Shared", "amount", 1));
        roundTrip.commitTransaction();
        eq(root.read(DOC, shared, "name"), "Shared");
        user.rollbackTransaction();
        eq(root.read(DOC, shared, "name"), "Shared");
        eq(root.read(DOC, id, "secret"), "top-secret");
    }

    @Test("Given a global read, create and write ACL and a create-time record rule; when the user creates an allowed document in an outer transaction and a denied one in a nested transaction; then only the denied operation is rolled back and the outer commit keeps the allowed document")
    public void aclDenialInsideNestedTransactionRollsBackOnlyItself() throws Exception {
        aclRule("doc rw", null, true, true, true, true, false);
        rule("amount at least 10", "[[\"amount\",\">=\",10]]", null, false, false, true, false);
        Env user = user(userPlain);
        user.beginTransaction();
        int allowed = user.create(DOC, Map.of("name", "Allowed", "amount", 20));
        throwsOf(AccessError.class, () -> user.inTransaction(() -> {
            user.create(DOC, Map.of("name", "Denied", "amount", 3));
            return null;
        }));
        eq(user.search(DOC, List.of()).size(), 1);
        user.commitTransaction();
        eq(root.search(DOC, List.of()).size(), 1);
        eq(root.read(DOC, allowed, "name"), "Allowed");
    }

    @Test("Given a global read ACL and a read-side record rule; when the unprivileged user calls read_group, search_read and a compute-triggering write; then aggregates and reads include only allowed rows and never the secret field, and the compute flush leaves no denied row behind")
    public void aclRecordRulesHoldAcrossAggregatesAndFlush() throws Exception {
        aclRule("read all", null, true, true, false, false, false);
        rule("read amount at least 10", "[[\"amount\",\">=\",10]]", null, true, false, false, false);
        int low = doc("Low", "secret-low", companyA, 3);
        int high = doc("High", "secret-high", companyA, 20);
        Env user = user(userPlain);
        eq(user.search(DOC, List.of()), List.of(high));
        List<Map<String, Object>> grouped = user.readGroup(DOC, List.of(),
                List.of("company_id"), List.of("amount:sum"));
        size(grouped, 1);
        isTrue(String.valueOf(grouped).contains("20"), String.valueOf(grouped));
        isFalse(String.valueOf(grouped).contains("23"), String.valueOf(grouped));
        List<Map<String, Object>> rows = user.searchRead(DOC, List.of(), List.of("name", "amount"));
        size(rows, 1);
        isFalse(String.valueOf(rows).contains("secret-low"), String.valueOf(rows));
        List<Map<String, Object>> restricted = user.searchRead(DOC, List.of(), List.of("secret"));
        size(restricted, 1);
        isFalse(restricted.get(0).containsKey("secret"), String.valueOf(restricted));
        isFalse(String.valueOf(restricted).contains("secret-high"), String.valueOf(restricted));

        mgr.setCompute(DOC, "amount", "if(name == 'High', 20, 3)", "name");
        Env computed = new Env(mgr.current(), store);
        computed.write(DOC, List.of(low), Map.of("name", "Low2"));
        computed.flush();
        Env afterFlush = user(userPlain);
        eq(afterFlush.search(DOC, List.of()), List.of(high));
        throwsOf(AccessError.class,
                () -> afterFlush.write(DOC, List.of(high), Map.of("name", "Changed")));
        eq(root.read(DOC, high, "name"), "High");
        eq(root.search(DOC, List.of()).size(), 2);
    }

    @Test("Given a model ACL granting read to a named group; when an unprivileged user attempts to read; then the AccessError lists that group")
    public void accessErrorListsGroups() throws Exception {
        aclRule("reader", groupReader, true, true, false, false, false);
        Throwable err = throwsOf(AccessError.class, () -> user(userPlain).search(DOC, List.of()));
        isTrue(String.valueOf(err.getMessage()).contains("Reader"), String.valueOf(err.getMessage()));
    }
}
