package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageOperations;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_authority.feature. */
public class AgentHandoffPageAuthorityBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules,
                           Env env, int companyUid, int adminUid, int operatorUid, int otherUid,
                           int groupUid) {}

    private static Fixture setup() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        int operator = BddSupport.resUser(env, "operator", "Operator", company, List.of(group));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(group));
        for (String model : List.of("res.partner", AiHandoffDefs.PAGE,
                AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        return new Fixture(manager, memory, modules, env, company, admin, operator, other, group);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Env operatorEnv(Fixture f) {
        return new Env(f.manager().current(), f.memory(), f.operatorUid(), new AclService());
    }

    private static Env otherEnv(Fixture f) {
        return new Env(f.manager().current(), f.memory(), f.otherUid(), new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1>"
                + "<script>document.body.dataset.ready='1';</script></body></html>";
    }

    @SafeVarargs
    private static String grant(Map<String, Object>... entries) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("authorization_details", List.of(entries));
        return Json.stringify(root);
    }

    private static Map<String, Object> entry(String model, List<String> actions, Object domain,
                                             List<String> fields, List<Integer> companies) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "jodoo.model");
        map.put("model", model);
        map.put("actions", actions);
        if (domain != null) map.put("domain", domain);
        if (fields != null) map.put("fields", fields);
        if (companies != null) map.put("companies", companies);
        return map;
    }

    private static int publishedPage(Fixture f, String name, String grant, int operatorUid,
                                     int identityId, Instant t0) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("AUTH-MARKER"), null, grant,
                APPROVAL_CONTRACT, null);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), t0.plusSeconds(1));
        return id;
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "page_version"));
    }

    private static long auditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static void assertNoPageContentInAudits(Env env, int pageId) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            isFalse(data.contains("AUTH-MARKER"), data);
            isFalse(data.contains("<script"), data);
            isFalse(String.valueOf(row.get("reason")).contains("AUTH-MARKER"),
                    String.valueOf(row.get("reason")));
        }
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    @Test("Given a published handoff page bound to an internal operator with an ACL-granted partner model; when the bound operator describes the page and performs search, search_count, search_read, read, create, write, unlink, fields_get and allowed method calls within the grant; then every operation executes in an environment whose uid is the bound operator and responses contain only granted fields and related models, and each operation is audited")
    public void operatorOperationsRunUnderBoundOperatorWithinGrant() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-05-01T00:00:00Z");
        Env op = operatorEnv(f);
        int alpha = f.env().create("res.partner", Map.of("name", "Alpha Partner",
                "email", "alpha@example.com", "company_id", f.companyUid()));
        int beta = f.env().create("res.partner", Map.of("name", "Beta Partner",
                "email", "beta@example.com", "company_id", f.companyUid()));
        String grant = grant(entry("res.partner",
                List.of("search", "search_count", "search_read", "read", "create", "write",
                        "unlink", "fields_get", "call"),
                null, List.of("name", "email", "company_id"), null));
        int pageId = publishedPage(f, "Authority", grant, f.operatorUid(), 0, t0);
        Instant now = t0.plusSeconds(2);

        eq(f.operatorUid(), HandoffPageOperations.operatorEnv(op, pageId, now).uid);
        Map<String, Object> described = HandoffPageOperations.describe(op, pageId, now);
        eq(pageId, intOf(described.get("page_id")));
        eq("Authority", described.get("name"));
        eq("published", described.get("state"));
        eq(1, intOf(described.get("version")));
        notNull(described.get("grant"));
        notNull(described.get("result_contract"));

        eq(List.of(alpha), HandoffPageOperations.search(op, pageId, "res.partner",
                List.of(List.of("name", "=", "Alpha Partner")), null, null, null, now));
        eq(1, HandoffPageOperations.searchCount(op, pageId, "res.partner",
                List.of(List.of("name", "=", "Alpha Partner")), now));
        List<Map<String, Object>> rows = HandoffPageOperations.searchRead(op, pageId,
                "res.partner", List.of(List.of("name", "in",
                        List.of("Alpha Partner", "Beta Partner"))),
                List.of("name", "email", "company_id"), "name asc", null, null, now);
        eq(2, rows.size());
        eq("Alpha Partner", rows.get(0).get("name"));
        eq("alpha@example.com", rows.get(0).get("email"));
        isFalse(rows.get(0).containsKey("company_id"),
                "related model without a grant entry must be filtered");
        notNull(rows.get(0).get("id"));

        List<Map<String, Object>> read = HandoffPageOperations.read(op, pageId, "res.partner",
                List.of(alpha), List.of("name", "email", "company_id", "id"), now);
        eq(1, read.size());
        eq("Alpha Partner", read.get(0).get("name"));
        eq("alpha@example.com", read.get(0).get("email"));
        isFalse(read.get(0).containsKey("company_id"));

        Map<String, Object> fields = HandoffPageOperations.fieldsGet(op, pageId, "res.partner",
                null, null, now);
        isTrue(fields.containsKey("name") && fields.containsKey("email"),
                "granted fields must be listed: " + fields.keySet());
        isFalse(fields.containsKey("company_id"), "ungranted relation field must be omitted");
        isFalse(fields.containsKey("ref"), "ungranted field must be omitted");

        int gamma = HandoffPageOperations.create(op, pageId, "res.partner",
                Map.of("name", "Gamma", "email", "gamma@example.com"), now);
        isTrue(gamma > beta, "created partner id");
        eq("Gamma", op.read("res.partner", gamma, "name"));
        HandoffPageOperations.write(op, pageId, "res.partner", List.of(gamma),
                Map.of("email", "gamma2@example.com"), now);
        eq("gamma2@example.com", op.read("res.partner", gamma, "email"));
        Object commercial = HandoffPageOperations.invoke(op, pageId, "res.partner",
                List.of(alpha), "get_commercial_partner", List.of(), Map.of(), now);
        eq(alpha, intOf(commercial));
        HandoffPageOperations.unlink(op, pageId, "res.partner", List.of(gamma), now);
        isFalse(op.recordExists("res.partner", gamma), "unlinked partner must be gone");

        isTrue(auditCount(f.env(), pageId, "operation", "success") >= 9,
                "each operation must append an audit event");
        for (Map<String, Object> audit : audits(f.env(), pageId)) {
            if (!"operation".equals(audit.get("event_type"))) continue;
            eq("success", audit.get("outcome"));
            eq(f.operatorUid(), intOf(audit.get("operator_uid")));
            Map<String, Object> data = Json.object(String.valueOf(audit.get("data_json")));
            notNull(data.get("operation"));
        }
        assertNoPageContentInAudits(f.env(), pageId);
    }

    @Test("Given a page grant with intersecting entries, domains, field restrictions and company restrictions; when the operator attempts operations outside the grant or on a model the operator ACL denies; then default-deny grant evaluation rejects missing actions, out-of-domain records, ungranted fields and ungranted related models and the operator ACL still denies operations that the grant allows")
    public void grantNarrowingAndAclIntersectionDenyOutsideGrant() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-05-02T00:00:00Z");
        Env op = operatorEnv(f);
        int allowed = f.env().create("res.partner", Map.of("name", "Allowed",
                "email", "allowed@example.com", "ref", "R1", "company_id", f.companyUid()));
        int allowedNoCompany = f.env().create("res.partner", Map.of("name", "Allowed",
                "email", "nocompany@example.com", "ref", "R2"));
        int other = f.env().create("res.partner", Map.of("name", "Other",
                "email", "other@example.com", "ref", "R3", "company_id", f.companyUid()));
        String grant = grant(
                entry("res.partner",
                        List.of("search", "search_count", "read", "search_read",
                                "fields_get", "write"),
                        List.of(List.of("name", "=", "Allowed")),
                        List.of("name", "email"), List.of(f.companyUid())),
                entry("res.partner",
                        List.of("read", "search", "search_count", "search_read",
                                "fields_get"),
                        List.of(List.of("active", "=", true)),
                        List.of("name", "email", "ref"), null),
                entry("res.company", List.of("search", "read"), null, null, null));
        int pageId = publishedPage(f, "Narrow", grant, f.operatorUid(), 0, t0);
        Instant now = t0.plusSeconds(2);

        eq(List.of(allowed), HandoffPageOperations.search(op, pageId, "res.partner",
                List.of(), "id asc", null, null, now));
        eq(1, HandoffPageOperations.searchCount(op, pageId, "res.partner", List.of(), now));
        List<Map<String, Object>> rows = HandoffPageOperations.searchRead(op, pageId,
                "res.partner", List.of(), List.of("name", "email", "ref", "company_id"),
                null, null, null, now);
        eq(1, rows.size());
        eq("Allowed", rows.get(0).get("name"));
        eq("allowed@example.com", rows.get(0).get("email"));
        isFalse(rows.get(0).containsKey("ref"),
                "intersected field restrictions must filter ungranted fields");
        isFalse(rows.get(0).containsKey("company_id"));

        Map<String, Object> fields = HandoffPageOperations.fieldsGet(op, pageId, "res.partner",
                null, null, now);
        isTrue(fields.containsKey("name") && fields.containsKey("email"),
                "intersected granted fields must be listed");
        isFalse(fields.containsKey("ref"), "intersection must drop fields not in every entry");

        Throwable outOfDomain = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(op, pageId, "res.partner",
                        List.of(other), List.of("name"), now));
        isTrue(String.valueOf(outOfDomain.getMessage()).contains("not permitted"),
                outOfDomain.getMessage());
        Throwable noCompany = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(op, pageId, "res.partner",
                        List.of(allowedNoCompany), List.of("name"), now));
        isTrue(String.valueOf(noCompany.getMessage()).contains("not permitted"),
                noCompany.getMessage());
        Throwable missingAction = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.unlink(op, pageId, "res.partner",
                        List.of(allowed), now));
        isTrue(String.valueOf(missingAction.getMessage()).contains("not permitted"),
                missingAction.getMessage());
        Throwable hiddenField = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.write(op, pageId, "res.partner",
                        List.of(allowed), Map.of("ref", "R9"), now));
        isTrue(String.valueOf(hiddenField.getMessage()).contains("not permitted"),
                hiddenField.getMessage());
        Throwable outOfDomainWrite = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.write(op, pageId, "res.partner",
                        List.of(other), Map.of("name", "Still other"), now));
        isTrue(String.valueOf(outOfDomainWrite.getMessage()).contains("not permitted"),
                outOfDomainWrite.getMessage());

        Throwable aclDenied = throwsOf(AccessError.class,
                () -> HandoffPageOperations.search(op, pageId, "res.company",
                        List.of(), null, null, null, now));
        notNull(aclDenied);
        throwsOf(AccessError.class,
                () -> HandoffPageOperations.read(op, pageId, "res.company",
                        List.of(f.companyUid()), List.of("name"), now));

        int wrongCompanyPage = publishedPage(f, "Wrong company",
                grant(entry("res.partner", List.of("search", "read"), null,
                        List.of("name"), List.of(9999))),
                f.operatorUid(), 0, t0);
        Throwable companyDenied = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.search(op, wrongCompanyPage, "res.partner",
                        List.of(), null, null, null, now));
        isTrue(String.valueOf(companyDenied.getMessage()).contains("not permitted"),
                companyDenied.getMessage());

        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 6,
                "denied grant operations must be audited");
        assertNoPageContentInAudits(f.env(), pageId);
    }

    @Test("Given a published page and a grant that tries to reach forbidden control models and mutate the page itself; when callers mismatch the operator or use superuser, private or mutating methods, forbidden models, ungranted fields, out-of-domain creates, unpublished pages or inactive operator bindings; then every hostile attempt fails explicitly with an operator-safe denial, rolls back partial writes and is audited without page content or secrets")
    public void hostileAndForbiddenOperationsDeniedAndAudited() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-05-03T00:00:00Z");
        Env op = operatorEnv(f);
        Env other = otherEnv(f);
        int allowed = f.env().create("res.partner", Map.of("name", "Allowed",
                "email", "allowed@example.com", "company_id", f.companyUid()));
        int identity = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", "openid-auth",
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", t0.toString(), "active", true));
        String grant = grant(
                entry("res.partner",
                        List.of("search", "read", "search_read", "create", "write", "unlink",
                                "fields_get", "call"),
                        List.of(List.of("name", "=", "Allowed")), List.of("name"), null),
                entry("res.partner", List.of("read", "write"), null,
                        List.of("name", "company_id"), null),
                entry("ai.agent.handoff_page",
                        List.of("read", "write", "create", "unlink", "call"), null, null, null),
                entry("ai.agent.external_identity", List.of("read", "search"), null, null, null),
                entry("ir.model", List.of("read", "search"), null, null, null),
                entry("ai.agent.session", List.of("read", "search"), null, null, null));
        int pageId = publishedPage(f, "Hostile", grant, f.operatorUid(), 0, t0);
        Instant now = t0.plusSeconds(2);

        Throwable mismatch = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(other, pageId, "res.partner",
                        List.of(allowed), List.of("name"), now));
        eq("handoff page is not available", mismatch.getMessage());
        Throwable superuser = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.search(f.env(), pageId, "res.partner",
                        List.of(), null, null, null, now));
        eq("handoff page is not available", superuser.getMessage());

        Throwable selfWrite = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.write(op, pageId, "ai.agent.handoff_page",
                        List.of(pageId), Map.of("name", "Tampered"), now));
        isTrue(String.valueOf(selfWrite.getMessage()).contains("not permitted"),
                selfWrite.getMessage());
        Throwable selfUnlink = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.unlink(op, pageId, "ai.agent.handoff_page",
                        List.of(pageId), now));
        isTrue(String.valueOf(selfUnlink.getMessage()).contains("not permitted"),
                selfUnlink.getMessage());
        for (String forbidden : List.of("ai.agent.external_identity", "ir.model",
                "ai.agent.session")) {
            Throwable denied = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageOperations.search(op, pageId, forbidden,
                            List.of(), null, null, null, now));
            isTrue(String.valueOf(denied.getMessage()).contains("not permitted"),
                    forbidden + ": " + denied.getMessage());
        }
        Throwable readIdentity = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(op, pageId, "ai.agent.external_identity",
                        List.of(identity), List.of("subject"), now));
        isTrue(String.valueOf(readIdentity.getMessage()).contains("not permitted"),
                readIdentity.getMessage());

        for (String method : List.of("_check_name", "write", "unlink", "sudo")) {
            Throwable denied = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageOperations.invoke(op, pageId, "res.partner",
                            List.of(allowed), method, List.of(), Map.of(), now));
            isTrue(String.valueOf(denied.getMessage()).contains("not permitted"),
                    method + ": " + denied.getMessage());
        }
        Throwable kwargs = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.invoke(op, pageId, "res.partner",
                        List.of(allowed), "get_commercial_partner", List.of(),
                        Map.of("sudo", true), now));
        isTrue(String.valueOf(kwargs.getMessage()).contains("not permitted"),
                kwargs.getMessage());

        Throwable hiddenField = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.write(op, pageId, "res.partner",
                        List.of(allowed), Map.of("email", "leak@example.com"), now));
        isTrue(String.valueOf(hiddenField.getMessage()).contains("not permitted"),
                hiddenField.getMessage());
        List<Map<String, Object>> read = HandoffPageOperations.read(op, pageId, "res.partner",
                List.of(allowed), List.of("name", "email"), now);
        eq(1, read.size());
        isTrue(read.get(0).containsKey("name"));
        isFalse(read.get(0).containsKey("email"), "ungranted field must be filtered");

        int before = f.env().search("res.partner", List.of()).size();
        Throwable outside = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.create(op, pageId, "res.partner",
                        Map.of("name", "Outside"), now));
        isTrue(String.valueOf(outside.getMessage()).contains("not permitted"),
                outside.getMessage());
        eq(before, f.env().search("res.partner", List.of()).size());
        eq(0, f.env().search("res.partner",
                List.of(List.of("name", "=", "Outside"))).size());

        String relationGrant = grant(entry("res.partner", List.of("read", "write"),
                null, List.of("name", "company_id"), null));
        int relationPage = publishedPage(f, "Relation", relationGrant,
                f.operatorUid(), 0, t0);
        List<Map<String, Object>> relationRead = HandoffPageOperations.read(op, relationPage,
                "res.partner", List.of(allowed), List.of("name", "company_id"), now);
        isFalse(relationRead.get(0).containsKey("company_id"),
                "relation to a model without a grant entry must be filtered");
        Throwable relationWrite = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.write(op, relationPage, "res.partner",
                        List.of(allowed), Map.of("company_id", f.companyUid()), now));
        isTrue(String.valueOf(relationWrite.getMessage()).contains("not permitted"),
                relationWrite.getMessage());

        int draftId = HandoffPageService.createDraft(f.env(), new PageInput("Draft", f.operatorUid(),
                0, "user", f.adminUid(), null, 0, 0, 0, 0, 0, "approval", null, 0,
                doc("DRAFT-MARKER"), null, grant(entry("res.partner", List.of("search"),
                        null, null, null)), APPROVAL_CONTRACT, null),
                HandoffLimits.defaults(), t0);
        Throwable draftDenied = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.search(op, draftId, "res.partner",
                        List.of(), null, null, null, now));
        eq("handoff page is not available", draftDenied.getMessage());
        int revokedId = publishedPage(f, "Revoked", grant(entry("res.partner",
                List.of("search"), null, null, null)), f.operatorUid(), 0, t0);
        HandoffPageService.revoke(f.env(), revokedId, "revoked", t0.plusSeconds(2));
        Throwable revokedDenied = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.search(op, revokedId, "res.partner",
                        List.of(), null, null, null, now));
        eq("handoff page is not available", revokedDenied.getMessage());

        int inactivePage = publishedPage(f, "Inactive", grant(entry("res.partner",
                List.of("read"), null, List.of("name"), null)), f.operatorUid(), 0, t0);
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", false));
        Throwable inactive = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(op, inactivePage, "res.partner",
                        List.of(allowed), List.of("name"), now));
        eq("handoff page is not available", inactive.getMessage());
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", true));

        eq("Hostile", f.env().read(AiHandoffDefs.PAGE, pageId, "name"));
        eq(1, intOf(f.env().read(AiHandoffDefs.PAGE, pageId, "version")));
        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 12,
                "hostile attempts must be audited");
        for (Map<String, Object> audit : audits(f.env(), pageId)) {
            if (!"access.denied".equals(audit.get("event_type"))) continue;
            Map<String, Object> data = Json.object(String.valueOf(audit.get("data_json")));
            notNull(data.get("operation"));
        }
        assertNoPageContentInAudits(f.env(), pageId);
        assertNoPageContentInAudits(f.env(), draftId);
    }

    @Test("Given published pages bound to an internal operator; when non-operators and superusers attempt completion or revocation, and the bound operator completes with invalid and valid payloads or revokes their own page; then only the bound operator completes or revokes the page, invalid payloads roll back, and inactive operator or revoked identity bindings deny completion and receipt")
    public void boundOperatorSelfRevocationAndCompletion() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-05-04T00:00:00Z");
        Env op = operatorEnv(f);
        Env other = otherEnv(f);
        String partnerGrant = grant(entry("res.partner", List.of("read"), null,
                List.of("name"), null));
        int pageId = publishedPage(f, "Complete", partnerGrant, f.operatorUid(), 0, t0);
        Instant now = t0.plusSeconds(2);

        Throwable otherComplete = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.complete(other, pageId,
                        Map.of("decision", "approve"), now));
        eq("handoff page is not available", otherComplete.getMessage());
        Throwable superComplete = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.complete(f.env(), pageId,
                        Map.of("decision", "approve"), now));
        eq("handoff page is not available", superComplete.getMessage());

        Throwable invalid = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.complete(op, pageId, Map.of("note", "no decision"),
                        now));
        notNull(invalid);
        eq("published", f.env().read(AiHandoffDefs.PAGE, pageId, "state"));
        isTrue(f.env().read(AiHandoffDefs.PAGE, pageId, "result_json") == null,
                "invalid completion must not record a result");

        Map<String, Object> completed = HandoffPageOperations.complete(op, pageId,
                Map.of("decision", "approve", "note", "ok"), now);
        eq("completed", completed.get("state"));
        eq("approve", completed.get("decision"));
        eq("completed", f.env().read(AiHandoffDefs.PAGE, pageId, "state"));
        eq("approve", f.env().read(AiHandoffDefs.PAGE, pageId, "result_decision"));
        Map<String, Object> result = Json.object(String.valueOf(
                f.env().read(AiHandoffDefs.PAGE, pageId, "result_json")));
        eq("approve", result.get("decision"));
        eq("ok", result.get("note"));
        isTrue(auditCount(f.env(), pageId, "completed", "success") >= 1,
                "completion must be audited");
        Throwable afterComplete = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.read(op, pageId, "res.partner",
                        List.of(), List.of("name"), now));
        eq("handoff page is not available", afterComplete.getMessage());

        int revokePage = publishedPage(f, "Revoke", partnerGrant, f.operatorUid(), 0, t0);
        Throwable otherRevoke = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.revokeSelf(other, revokePage, "no", now));
        eq("handoff page is not available", otherRevoke.getMessage());
        Throwable superRevoke = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.revokeSelf(f.env(), revokePage, "no", now));
        eq("handoff page is not available", superRevoke.getMessage());
        isTrue(HandoffPageOperations.revokeSelf(op, revokePage, "operator cancelled", now),
                "bound operator must revoke their own page");
        eq("revoked", f.env().read(AiHandoffDefs.PAGE, revokePage, "state"));
        eq("operator cancelled", f.env().read(AiHandoffDefs.PAGE, revokePage, "revoke_reason"));
        boolean revokedAudit = false;
        for (Map<String, Object> row : audits(f.env(), revokePage))
            if ("revoked".equals(row.get("event_type")))
                revokedAudit = f.operatorUid() == intOf(row.get("actor_uid"));
        isTrue(revokedAudit, "operator revocation must be audited with the operator actor");
        Throwable revokeAgain = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.revokeSelf(op, revokePage, "again", now));
        eq("handoff page is not available", revokeAgain.getMessage());

        int inactivePage = publishedPage(f, "Inactive complete", partnerGrant,
                f.operatorUid(), 0, t0);
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", false));
        Throwable inactiveComplete = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.complete(op, inactivePage,
                        Map.of("decision", "approve"), now));
        eq("handoff page is not available", inactiveComplete.getMessage());
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", true));

        int identity = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", "openid-revoked",
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", t0.toString(), "active", true));
        int identityPage = publishedPage(f, "Identity", partnerGrant, f.operatorUid(),
                identity, t0);
        int identityPending = publishedPage(f, "Identity pending", partnerGrant,
                f.operatorUid(), identity, t0);
        HandoffPageOperations.complete(op, identityPage, Map.of("decision", "approve"), now);
        f.env().write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identity),
                Map.of("active", false));
        Throwable revokedIdentityReceipt = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(op, identityPage, now));
        eq("handoff page is not available", revokedIdentityReceipt.getMessage());
        Throwable revokedIdentityComplete = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.complete(op, identityPending,
                        Map.of("decision", "approve"), now));
        eq("handoff page is not available", revokedIdentityComplete.getMessage());

        int receiptPage = publishedPage(f, "Receipt", partnerGrant, f.operatorUid(), 0, t0);
        HandoffPageOperations.complete(op, receiptPage, Map.of("decision", "approve"), now);
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", false));
        Throwable inactiveReceipt = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.receipt(op, receiptPage, now));
        eq("handoff page is not available", inactiveReceipt.getMessage());
        f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", true));
        Map<String, Object> receipt = HandoffPageService.receipt(op, receiptPage, now);
        eq("approve", receipt.get("result_decision"));
        assertNoPageContentInAudits(f.env(), pageId);
    }
}
