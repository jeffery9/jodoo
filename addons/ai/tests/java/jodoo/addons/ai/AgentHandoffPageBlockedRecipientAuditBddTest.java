package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffAgentService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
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

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_blocked_recipient_audit.feature. */
public class AgentHandoffPageBlockedRecipientAuditBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]}},"
            + "\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver";
    private static final String NOT_PERMITTED = "handoff page operation is not permitted";
    private static final Instant T0 = Instant.parse("2026-06-01T00:00:00Z");

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules,
                           Env env, int companyUid, int adminUid, int operatorUid, int otherUid,
                           int groupUid, int agentUid) {}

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
        env.create(AiDefs.AGENT, Map.of(
                "name", "handoff_agent", "description", "Managed handoff_agent",
                "message_kind", "task", "allowed_tools", ALL_TOOLS,
                "provider_name", "scripted", "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.handoff_agent", "Handoff Agent",
                company, List.of(group));
        for (String model : List.of("res.partner", "res.users", AiDefs.AGENT,
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent session read", "model_id", modelId(env, "ai.agent.session"),
                "group_id", group, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        return new Fixture(manager, memory, modules, env, company, admin, operator, other,
                group, agent);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Env userEnv(Fixture f, int uid) {
        return new Env(f.manager().current(), f.memory(), uid, new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1></body></html>";
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, agentUid), "blocked recipient audit", 4, 5_000,
                "test", now, attrs).id();
    }

    private static Map<String, Object> createArgs(int sessionId, String key, String name) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("name", name);
        args.put("document", doc("BLOCKED-" + name));
        args.put("checkpoint_kind", "approval");
        args.put("grant_json", GRANT);
        args.put("result_contract_json", APPROVAL_CONTRACT);
        args.put("publish", false);
        return args;
    }

    private static int publishedPage(Fixture f, Env agentEnv, int sessionId, String name)
            throws Exception {
        Map<String, Object> created = HandoffAgentService.create(agentEnv,
                createArgs(sessionId, "create-" + name, name), T0);
        int pageId = intOf(created.get("page_id"));
        isTrue(pageId > 0, "page created");
        HandoffAgentService.publish(agentEnv, Map.of("session_id", sessionId,
                "idempotency_key", "publish-" + name, "page_id", pageId), T0.plusSeconds(1));
        return pageId;
    }

    private static Map<String, Object> deliverArgs(int sessionId, int pageId, String key) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("page_id", pageId);
        args.put("channel", "chatbox");
        args.put("modes", List.of("url"));
        return args;
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "page_version",
                "specversion", "source", "type", "subject", "event_id", "event_time"));
    }

    private static Map<String, Object> blockedAudit(Env env, int pageId) {
        for (Map<String, Object> row : audits(env, pageId))
            if ("delivery.blocked".equals(row.get("event_type"))) return row;
        return null;
    }

    private static List<String> blockedFields(Map<String, Object> audit) {
        List<String> out = new ArrayList<>();
        Object raw = Json.object(String.valueOf(audit.get("data_json"))).get("blocked_fields");
        if (raw instanceof List<?> list)
            for (Object item : list) out.add(String.valueOf(item));
        return out;
    }

    private static void assertNoLeak(Map<String, Object> audit, List<String> values) {
        String data = String.valueOf(audit.get("data_json"));
        String reason = String.valueOf(audit.get("reason"));
        for (String value : values) {
            isFalse(data.contains(value), "blocked audit data leaked value: " + value);
            isFalse(reason.contains(value), "blocked audit reason leaked value: " + value);
        }
    }

    @Test("Given a published handoff page created by an agent session for its bound operator; when the agent attempts to deliver the page to another operator or recipient; then the delivery is refused without a descriptor and the page audit trail records a blocked delivery event with Creator identity and no secrets")
    public void agentRecipientAndOperatorOverrideIsBlockedAndAudited() throws Exception {
        Fixture f = setup();
        Env agentEnv = userEnv(f, f.agentUid());
        int sessionId = session(f, f.agentUid(), "handoff_agent", f.operatorUid(),
                T0.toEpochMilli());
        int pageId = publishedPage(f, agentEnv, sessionId, "Blocked recipient");

        Map<String, Object> override = deliverArgs(sessionId, pageId, "blocked-deliver-1");
        override.put("operator_user_id", f.otherUid());
        override.put("recipient", "other@example.com");
        Throwable refused = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.deliver(agentEnv, override, T0.plusSeconds(2)));
        eq(NOT_PERMITTED, refused.getMessage());
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());

        Map<String, Object> blocked = blockedAudit(f.env(), pageId);
        notNull(blocked);
        eq("denied", blocked.get("outcome"));
        eq(f.agentUid(), intOf(blocked.get("actor_uid")));
        eq(f.operatorUid(), intOf(blocked.get("operator_uid")));
        eq("agent recipient override is not permitted", blocked.get("reason"));
        eq("1.0", blocked.get("specversion"));
        eq("jodoo.handoff.page.delivery.blocked", blocked.get("type"));
        isTrue(String.valueOf(blocked.get("subject")).startsWith("page:" + pageId + ":v"),
                String.valueOf(blocked.get("subject")));
        notNull(blocked.get("event_id"));
        notNull(blocked.get("event_time"));
        Map<String, Object> data = Json.object(String.valueOf(blocked.get("data_json")));
        eq(pageId, intOf(data.get("page_id")));
        eq("deliver", data.get("operation"));
        eq("agent_session", data.get("creator_kind"));
        eq(f.agentUid(), intOf(data.get("creator_uid")));
        eq("handoff_agent", data.get("creator_role"));
        eq(sessionId, intOf(data.get("creator_session_id")));
        List<String> fields = blockedFields(blocked);
        isTrue(fields.contains("operator_user_id"), fields.toString());
        isTrue(fields.contains("recipient"), fields.toString());
        assertNoLeak(blocked, List.of("other@example.com", String.valueOf(f.otherUid())));

        Map<String, Object> delivered = HandoffAgentService.deliver(agentEnv,
                deliverArgs(sessionId, pageId, "allowed-deliver-1"), T0.plusSeconds(3));
        eq("delivered", delivered.get("delivery_status"));
        notNull(delivered.get("delivery_ref"));
        isFalse(delivered.containsKey("page_token"), "no page token in descriptor");
        isFalse(delivered.containsKey("session_token"), "no session secret in descriptor");
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());
    }

    @Test("Given a published handoff page created by an agent session for its bound operator; when the agent attempts to deliver the page to an external address or conversation; then the delivery is refused without a delivery record and the page audit trail records a blocked delivery event naming only the blocked field keys")
    public void agentAddressAndConversationOverrideIsBlockedAndAudited() throws Exception {
        Fixture f = setup();
        Env agentEnv = userEnv(f, f.agentUid());
        int sessionId = session(f, f.agentUid(), "handoff_agent", f.operatorUid(),
                T0.toEpochMilli());
        int pageId = publishedPage(f, agentEnv, sessionId, "Blocked address");

        Map<String, Object> override = deliverArgs(sessionId, pageId, "blocked-deliver-2");
        override.put("email", "target@example.com");
        override.put("to", "target@example.com");
        override.put("conversation", "conversation-9");
        override.put("address", "street-1");
        override.put("phone", "+15550001");
        override.put("subject", "external-subject");
        override.put("openid", "openid-1");
        Throwable refused = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.deliver(agentEnv, override, T0.plusSeconds(2)));
        eq(NOT_PERMITTED, refused.getMessage());
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());

        Map<String, Object> blocked = blockedAudit(f.env(), pageId);
        notNull(blocked);
        eq("denied", blocked.get("outcome"));
        eq(f.operatorUid(), intOf(blocked.get("operator_uid")));
        eq("agent recipient override is not permitted", blocked.get("reason"));
        List<String> fields = blockedFields(blocked);
        for (String key : List.of("email", "to", "conversation", "address", "phone",
                "subject", "openid"))
            isTrue(fields.contains(key), "blocked_fields must name " + key + ": " + fields);
        assertNoLeak(blocked, List.of("target@example.com", "conversation-9", "street-1",
                "+15550001", "external-subject", "openid-1"));
        Map<String, Object> page = f.env().read(AiHandoffDefs.PAGE, List.of(pageId),
                List.of("state", "delivery_status")).get(0);
        eq("published", page.get("state"));
        isFalse("delivered".equals(page.get("delivery_status")),
                String.valueOf(page.get("delivery_status")));
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }
}
