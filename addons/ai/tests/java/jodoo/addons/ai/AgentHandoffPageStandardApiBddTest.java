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
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_standard_api.feature. */
public class AgentHandoffPageStandardApiBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final List<String> STANDARD_ACTIONS = List.of(
            "search", "search_count", "search_read", "read", "create", "write", "unlink",
            "fields_get", "call", "read_group", "name_search", "name_create", "default_get",
            "onchange");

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
        for (String model : List.of("res.partner", "res.partner.category", AiHandoffDefs.PAGE,
                AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION,
                AiHandoffDefs.EXCHANGE, AiHandoffDefs.DELIVERY)) {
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

    private static int publishedPage(Fixture f, String name, String grant, Instant t0)
            throws Exception {
        PageInput input = new PageInput(name, f.operatorUid(), 0, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("STD-MARKER"), null, grant,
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

    private static Set<String> auditedOperations(Env env, int pageId, String outcome) {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (Map<String, Object> row : audits(env, pageId)) {
            if (!"operation".equals(row.get("event_type"))
                    || !outcome.equals(row.get("outcome"))) continue;
            Map<String, Object> data = Json.object(String.valueOf(row.get("data_json")));
            if (data.get("operation") != null) out.add(String.valueOf(data.get("operation")));
        }
        return out;
    }

    private static void assertNoPageContentInAudits(Env env, int pageId) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            isFalse(data.contains("STD-MARKER"), data);
            isFalse(String.valueOf(row.get("reason")).contains("STD-MARKER"),
                    String.valueOf(row.get("reason")));
        }
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    @Test("Given a published handoff page bound to an operator with a grant over partner fields and standard API actions; when the bound operator calls read_group, name_search, name_create, default_get and onchange; then every call runs under the bound operator within the grant, responses contain only granted fields, onchange does not persist changes, and each operation is audited")
    public void operatorStandardApiOperationsStayWithinGrant() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-08-01T00:00:00Z");
        Env op = operatorEnv(f);
        int alpha1 = f.env().create("res.partner", Map.of("name", "Alpha One",
                "email", "a1@example.com", "ref", "R1", "active", true));
        int alpha2 = f.env().create("res.partner", Map.of("name", "Alpha Two",
                "email", "a2@example.com", "ref", "R2", "active", true));
        int beta = f.env().create("res.partner", Map.of("name", "Beta Partner",
                "email", "b@example.com", "ref", "R3", "active", true));
        String grant = grant(
                entry("res.partner", STANDARD_ACTIONS, null,
                        List.of("name", "email", "active", "complete_name"), null),
                entry("res.partner.category", List.of("name_create", "search", "read"), null,
                        List.of("name", "color", "active"), null));
        int pageId = publishedPage(f, "Standard API", grant, t0);
        Instant now = t0.plusSeconds(2);
        List<Object> scoped = List.of(List.of("id", "in", List.of(alpha1, alpha2, beta)));

        List<Map<String, Object>> groups = HandoffPageOperations.readGroup(op, pageId,
                "res.partner", scoped, List.of("name"), List.of("__count"), null, null, null,
                now);
        eq(3, groups.size());
        for (Map<String, Object> row : groups) {
            eq(1, intOf(row.get("__count")));
            isTrue(row.containsKey("name"), "group key must be present: " + row.keySet());
        }

        List<Map<String, Object>> found = HandoffPageOperations.nameSearch(op, pageId,
                "res.partner", "Alpha", scoped, 10, null, now);
        eq(2, found.size());
        List<Integer> foundIds = new ArrayList<>();
        for (Map<String, Object> row : found) {
            foundIds.add(intOf(row.get("id")));
            isTrue(String.valueOf(row.get("name")).startsWith("Alpha"), String.valueOf(row));
        }
        isTrue(foundIds.contains(alpha1) && foundIds.contains(alpha2), foundIds.toString());

        List<Object> created = HandoffPageOperations.nameCreate(op, pageId,
                "res.partner.category", "Gamma Category", now);
        int gamma = intOf(created.get(0));
        isTrue(gamma > 0, "created category id");
        eq("Gamma Category", created.get(1));
        eq("Gamma Category", f.env().read("res.partner.category", gamma, "name"));

        Map<String, Object> defaults = HandoffPageOperations.defaultGet(op, pageId,
                "res.partner", List.of("active", "is_company", "ref", "name", "email"), now);
        eq(true, defaults.get("active"));
        isFalse(defaults.containsKey("is_company"), "ungranted default must be omitted");
        isFalse(defaults.containsKey("ref"), "ungranted default must be omitted");
        isFalse(defaults.containsKey("name"), "field without default must be omitted");

        Map<String, Object> changed = HandoffPageOperations.onchange(op, pageId, "res.partner",
                List.of(), Map.of("name", "Onchange Name"), List.of("name"), Map.of(), now);
        Map<String, Object> value = Json.object(Json.stringify(changed.get("value")));
        eq("Onchange Name", value.get("complete_name"));
        for (String key : value.keySet())
            isTrue(Set.of("name", "email", "active", "complete_name").contains(key),
                    "onchange result leaked ungranted field: " + key);

        Map<String, Object> existing = HandoffPageOperations.onchange(op, pageId, "res.partner",
                List.of(alpha1), Map.of("email", "changed@example.com"), List.of("email"),
                Map.of(), now);
        Map<String, Object> existingValue = Json.object(Json.stringify(existing.get("value")));
        eq("Alpha One", existingValue.get("complete_name"));
        eq("a1@example.com", f.env().read("res.partner", alpha1, "email"));
        for (String key : existingValue.keySet())
            isTrue(Set.of("name", "email", "active", "complete_name").contains(key),
                    "onchange result leaked ungranted field: " + key);

        Set<String> operations = auditedOperations(f.env(), pageId, "success");
        for (String expected : List.of("read_group", "name_search", "name_create",
                "default_get", "onchange"))
            isTrue(operations.contains(expected), "missing operation audit: " + expected
                    + " in " + operations);
        eq(6L, auditCount(f.env(), pageId, "operation", "success"));
        assertNoPageContentInAudits(f.env(), pageId);
    }

    @Test("Given a published page grant restricted by domain, fields and standard API actions; when the operator requests read_group, name_search, name_create, default_get and onchange outside the granted fields, domain, operators or models; then every out-of-grant call fails with an operator-safe denial, rolls back partial writes and is audited without page content")
    public void standardApiDeniesOutsideGrantAndAudits() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-08-02T00:00:00Z");
        Env op = operatorEnv(f);
        int allowed = f.env().create("res.partner", Map.of("name", "Allowed Partner",
                "email", "allowed@example.com", "ref", "R1", "active", true));
        int other = f.env().create("res.partner", Map.of("name", "Other Partner",
                "email", "other@example.com", "ref", "R2", "active", true));
        String grant = grant(
                entry("res.partner", STANDARD_ACTIONS,
                        List.of(List.of("name", "=", "Allowed Partner")),
                        List.of("name", "email", "complete_name"), null),
                entry("res.partner.category", List.of("name_create"),
                        List.of(List.of("name", "=", "Allowed Category")),
                        List.of("name"), null));
        int pageId = publishedPage(f, "Restricted API", grant, t0);
        Instant now = t0.plusSeconds(2);

        List<Map<String, Object>> groups = HandoffPageOperations.readGroup(op, pageId,
                "res.partner", List.of(), List.of("email"), List.of("__count"), null, null, null,
                now);
        eq(1, groups.size());
        eq("allowed@example.com", groups.get(0).get("email"));
        eq(1, intOf(groups.get(0).get("__count")));

        List<Map<String, Object>> found = HandoffPageOperations.nameSearch(op, pageId,
                "res.partner", "Partner", List.of(), 10, null, now);
        eq(1, found.size());
        eq(allowed, intOf(found.get(0).get("id")));

        Throwable refGroup = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.readGroup(op, pageId, "res.partner", List.of(),
                        List.of("ref"), List.of("__count"), null, null, null, now));
        isTrue(String.valueOf(refGroup.getMessage()).contains("not permitted"),
                refGroup.getMessage());
        Throwable refAggregate = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.readGroup(op, pageId, "res.partner", List.of(),
                        List.of("email"), List.of("ref:count"), null, null, null, now));
        isTrue(String.valueOf(refAggregate.getMessage()).contains("not permitted"),
                refAggregate.getMessage());
        Throwable badOp = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.readGroup(op, pageId, "res.partner", List.of(),
                        List.of("email"), List.of("email:median"), null, null, null, now));
        isTrue(String.valueOf(badOp.getMessage()).contains("not permitted"),
                badOp.getMessage());
        Throwable badOrder = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.readGroup(op, pageId, "res.partner", List.of(),
                        List.of("email"), List.of("__count"), "ref desc", null, null, now));
        isTrue(String.valueOf(badOrder.getMessage()).contains("not permitted"),
                badOrder.getMessage());
        Throwable forbiddenModel = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.readGroup(op, pageId, "ai.agent.session", List.of(),
                        List.of(), List.of("__count"), null, null, null, now));
        isTrue(String.valueOf(forbiddenModel.getMessage()).contains("not permitted"),
                forbiddenModel.getMessage());

        Throwable badOperator = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.nameSearch(op, pageId, "res.partner", "Allowed",
                        List.of(), 10, "regex", now));
        isTrue(String.valueOf(badOperator.getMessage()).contains("unsupported"),
                badOperator.getMessage());

        int countBefore = f.env().search("res.partner.category", List.of()).size();
        Throwable outsideCreate = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.nameCreate(op, pageId, "res.partner.category",
                        "Outside Category", now));
        isTrue(String.valueOf(outsideCreate.getMessage()).contains("not permitted"),
                outsideCreate.getMessage());
        eq(countBefore, f.env().search("res.partner.category", List.of()).size());
        eq(0, f.env().search("res.partner.category",
                List.of(List.of("name", "=", "Outside Category"))).size());

        int narrowPage = publishedPage(f, "Narrow fields", grant(entry("res.partner",
                STANDARD_ACTIONS, null, List.of("email"), null)), t0);
        Throwable noRecNameSearch = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.nameSearch(op, narrowPage, "res.partner", "x",
                        List.of(), 10, null, now));
        isTrue(String.valueOf(noRecNameSearch.getMessage()).contains("not permitted"),
                noRecNameSearch.getMessage());
        Throwable noRecNameCreate = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.nameCreate(op, narrowPage, "res.partner",
                        "Narrow Create", now));
        isTrue(String.valueOf(noRecNameCreate.getMessage()).contains("not permitted"),
                noRecNameCreate.getMessage());
        Map<String, Object> narrowDefaults = HandoffPageOperations.defaultGet(op, narrowPage,
                "res.partner", List.of("active", "is_company", "ref", "name", "email"), now);
        for (String key : narrowDefaults.keySet())
            isTrue(key.equals("email"), "default_get leaked ungranted field: " + key);

        Throwable hiddenChange = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.onchange(op, pageId, "res.partner", List.of(),
                        Map.of("ref", "R9"), List.of("ref"), Map.of(), now));
        isTrue(String.valueOf(hiddenChange.getMessage()).contains("not permitted"),
                hiddenChange.getMessage());
        Throwable outsideOnchange = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.onchange(op, pageId, "res.partner", List.of(other),
                        Map.of("name", "X"), List.of("name"), Map.of(), now));
        isTrue(String.valueOf(outsideOnchange.getMessage()).contains("not permitted"),
                outsideOnchange.getMessage());
        Throwable forbiddenOnchange = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageOperations.onchange(op, pageId, "ai.agent.session", List.of(),
                        Map.of("state", "x"), List.of("state"), Map.of(), now));
        isTrue(String.valueOf(forbiddenOnchange.getMessage()).contains("not permitted"),
                forbiddenOnchange.getMessage());
        Map<String, Object> onchange = HandoffPageOperations.onchange(op, pageId, "res.partner",
                List.of(allowed), Map.of("name", "Renamed"), List.of("name"), Map.of(), now);
        Map<String, Object> value = Json.object(Json.stringify(onchange.get("value")));
        eq("Renamed", value.get("complete_name"));
        for (String key : value.keySet())
            isTrue(Set.of("name", "email", "complete_name").contains(key),
                    "onchange leaked ungranted field: " + key);

        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 9,
                "out-of-grant standard API calls must be audited");
        isTrue(auditCount(f.env(), narrowPage, "access.denied", "denied") >= 2,
                "narrow-grant standard API calls must be audited");
        assertNoPageContentInAudits(f.env(), pageId);
        assertNoPageContentInAudits(f.env(), narrowPage);
    }
}
