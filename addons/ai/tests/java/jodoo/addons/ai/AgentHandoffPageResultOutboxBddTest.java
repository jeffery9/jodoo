package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffAgentService;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffResultOutboxService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AgentDefs;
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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_result_outbox.feature. */
public class AgentHandoffPageResultOutboxBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"content\":{\"type\":\"object\"},\"note\":{\"type\":\"string\"}},"
            + "\"additionalProperties\":false}";
    private static final String CONFIRM_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"confirm\",\"cancel\"]}},"
            + "\"additionalProperties\":false}";
    private static final String INPUT_CONTRACT = "{\"type\":\"object\",\"required\":[\"note\"],"
            + "\"properties\":{\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String SELECTION_CONTRACT = "{\"type\":\"object\",\"required\":[\"choice\"],"
            + "\"properties\":{\"choice\":{\"enum\":[\"a\",\"b\"]}},\"additionalProperties\":false}";
    private static final String EXCEPTION_CONTRACT = "{\"type\":\"object\",\"required\":[\"resolution\"],"
            + "\"properties\":{\"resolution\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver";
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
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent session read", "model_id", modelId(env, "ai.agent.session"),
                "group_id", group, "perm_read", true, "perm_write", true,
                "perm_create", true, "perm_unlink", true, "active", true));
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
                + "<body><h1>" + marker + "</h1>"
                + "<script>document.body.dataset.ready='1';</script></body></html>";
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        int id = svc.create(userEnv(f, agentUid), "handoff checkpoint", 4, 5_000,
                "test", now, attrs).id();
        setSession(f, id, "awaiting_human");
        return id;
    }

    private static void setSession(Fixture f, int sessionId, String state) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", state);
        vals.put("error", "awaiting human handoff");
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        f.env().write(AgentDefs.SESSION, List.of(sessionId), vals);
        int runId = intOf(sessionRow(f, sessionId).get("run_id"));
        if (runId > 0) {
            Map<String, Object> run = new LinkedHashMap<>();
            run.put("state", state);
            f.env().write(AgentDefs.RUN, List.of(runId), run);
        }
    }

    private static void pendingTool(Fixture f, int sessionId, String name, String argsJson)
            throws Exception {
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("name", name);
        pending.put("arguments_json", argsJson);
        pending.put("tool_call_id", "c1");
        pending.put("sequence", 2);
        pending.put("approved", false);
        f.env().write(AgentDefs.SESSION, List.of(sessionId),
                Map.of("pending_tool_call", Json.stringify(pending)));
    }

    private static Map<String, Object> sessionRow(Fixture f, int sessionId) {
        return f.env().read(AgentDefs.SESSION, List.of(sessionId), List.of("state",
                "generation", "pending_tool_call", "run_id", "resume_count")).get(0);
    }

    private static int createPage(Fixture f, int sessionId, String key, String checkpoint,
                                  String contract, String expiresAt, Instant now) throws Exception {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("name", "Handoff " + checkpoint);
        args.put("document", doc("OUTBOX-" + key));
        args.put("checkpoint_kind", checkpoint);
        args.put("grant_json", GRANT);
        args.put("result_contract_json", contract);
        args.put("publish", true);
        args.put("channel", "chatbox");
        args.put("modes", List.of("url"));
        if (expiresAt != null) args.put("expires_at", expiresAt);
        Map<String, Object> result = HandoffAgentService.create(userEnv(f, f.agentUid()),
                args, now);
        return intOf(result.get("page_id"));
    }

    private static int createSystemPage(Fixture f, String name, String contract, Instant now)
            throws Exception {
        HandoffPageService.PageInput input = new HandoffPageService.PageInput(
                name, f.operatorUid(), 0, "system", f.env().uid, null, 0, 0, 0, 0, 0,
                "input", null, 0, doc(name), null, GRANT, contract, null);
        int pageId = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), now);
        return pageId;
    }

    private static Map<String, Object> complete(Fixture f, int pageId, Map<String, Object> payload,
                                                Instant now) throws Exception {
        return HandoffPageService.complete(userEnv(f, f.operatorUid()), pageId, payload, now);
    }

    private static List<Map<String, Object>> outboxRows(Fixture f, int pageId) {
        List<Integer> ids = f.env().search(AiHandoffDefs.OUTBOX,
                List.of(List.of("page_id", "=", pageId)));
        ids.sort(Integer::compareTo);
        return f.env().read(AiHandoffDefs.OUTBOX, ids, List.of("event_key", "kind", "state",
                "page_version", "attempts", "max_attempts", "next_attempt_at", "last_error",
                "delivered_at", "payload_json", "owning_session_id"));
    }

    private static Map<String, Object> outboxRow(Fixture f, int pageId, String kind) {
        for (Map<String, Object> row : outboxRows(f, pageId))
            if (kind.equals(row.get("kind"))) return row;
        throw new AssertionError("missing outbox row " + kind + " for page " + pageId);
    }

    private static List<Map<String, Object>> messages(Fixture f, int sessionId) {
        List<Integer> ids = f.env().search(AgentDefs.MESSAGE,
                List.of(List.of("session_id", "=", sessionId)));
        List<Map<String, Object>> rows = new ArrayList<>(
                f.env().read(AgentDefs.MESSAGE, ids, List.of("role", "content", "sequence",
                        "tool_name")));
        rows.sort(Comparator.comparingInt(r -> intOf(r.get("sequence"))));
        return rows;
    }

    private static long humanMessagesContaining(Fixture f, int sessionId, String needle) {
        long count = 0;
        for (Map<String, Object> row : messages(f, sessionId)) {
            String role = str(row.get("role"));
            String content = str(row.get("content"));
            if ("human".equals(role) && content != null && content.contains(needle)) count++;
        }
        return count;
    }

    private static long auditCount(Fixture f, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(f, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static List<Map<String, Object>> audits(Fixture f, int pageId) {
        List<Integer> ids = f.env().search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return f.env().read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "reason", "data_json", "page_version"));
    }

    private static Map<String, Object> lastAuditData(Fixture f, int pageId, String eventType,
                                                     String outcome) {
        Map<String, Object> found = null;
        for (Map<String, Object> row : audits(f, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                found = row;
        isTrue(found != null, "missing audit event " + eventType + "/" + outcome);
        return Json.object(String.valueOf(found.get("data_json")));
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    @Test("Given a handoff page attached to a paused owning agent session with a pending approval checkpoint; when the bound operator completes the page with a valid approval decision and the system processes the outbox; then the completion records the immutable result and an idempotent outbox event keyed by page:<id>:result in the same transaction, the consumer delivers the result to the owning session transcript and feeds the existing session handoff with the decision and replacement content, and repeated processing does not duplicate the transcript entry; and invalid completion payloads, non-operator callers and rejected approval decisions are handled explicitly without forging an approval")
    public void completionWritesOutboxAndDeliversApprovalDecisionsIdempotently()
            throws Exception {
        Fixture f = setup();
        int s1 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        pendingTool(f, s1, "handoff_page_create", "{}");
        int page1 = createPage(f, s1, "k-approve", "approval", APPROVAL_CONTRACT, null, T0);
        isTrue(outboxRows(f, page1).isEmpty(), "completion alone writes the outbox event");

        throwsOf(IllegalArgumentException.class,
                () -> complete(f, page1, Map.of("decision", "maybe"), T0.plusSeconds(1)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageService.complete(userEnv(f, f.otherUid()), page1,
                        Map.of("decision", "approve"), T0.plusSeconds(1)));
        isTrue(outboxRows(f, page1).isEmpty(), "failed completion writes no outbox event");
        eq("published", f.env().read(AiHandoffDefs.PAGE, List.of(page1), List.of("state"))
                .get(0).get("state"));

        Map<String, Object> completed = complete(f, page1, Map.of("decision", "approve"),
                T0.plusSeconds(2));
        eq("completed", completed.get("state"));
        eq("approve", completed.get("decision"));
        List<Map<String, Object>> rows = outboxRows(f, page1);
        eq(1, rows.size());
        Map<String, Object> event = rows.get(0);
        eq("page:" + page1 + ":result", event.get("event_key"));
        eq("result", event.get("kind"));
        eq("pending", event.get("state"));
        eq(1, intOf(event.get("page_version")));
        eq(0, intOf(event.get("attempts")));
        eq(s1, intOf(event.get("owning_session_id")));
        Map<String, Object> payload = Json.object(str(event.get("payload_json")));
        eq(f.operatorUid(), intOf(payload.get("operator_user_id")));
        eq("approve", payload.get("decision"));
        eq("approve", Json.object(Json.stringify(payload.get("result"))).get("decision"));
        eq(1L, auditCount(f, page1, "completed", "success"));
        eq("awaiting_human", sessionRow(f, s1).get("state"));
        eq(0L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));

        Map<String, Object> processed = HandoffResultOutboxService.processDue(f.env(),
                T0.plusSeconds(3));
        eq(1, intOf(processed.get("delivered")));
        Map<String, Object> after = outboxRow(f, page1, "result");
        eq("delivered", after.get("state"));
        eq(1, intOf(after.get("attempts")));
        notNull("delivered timestamp", after.get("delivered_at"));
        eq("running", sessionRow(f, s1).get("state"));
        Map<String, Object> pending = Json.object(str(sessionRow(f, s1).get("pending_tool_call")));
        eq(true, pending.get("approved"));
        eq(1L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));
        eq(2L, humanMessagesContaining(f, s1, "\"decision\":\"approve\""));
        eq(1L, auditCount(f, page1, "result.delivered", "success"));
        Map<String, Object> deliveredData = lastAuditData(f, page1, "result.delivered", "success");
        eq(s1, intOf(deliveredData.get("owning_session_id")));
        eq("approve", deliveredData.get("decision"));

        int messageCount = messages(f, s1).size();
        Map<String, Object> replay = HandoffResultOutboxService.processDue(f.env(),
                T0.plusSeconds(4));
        eq(0, intOf(replay.get("processed")));
        eq(messageCount, messages(f, s1).size());
        eq(1, intOf(outboxRow(f, page1, "result").get("attempts")));

        int s2 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_100L);
        pendingTool(f, s2, "handoff_page_create", "{\"name\":\"Bob\"}");
        int page2 = createPage(f, s2, "k-revise", "approval", APPROVAL_CONTRACT, null,
                T0.plusSeconds(5));
        Map<String, Object> revise = new LinkedHashMap<>();
        revise.put("decision", "revise");
        revise.put("content", Map.of("name", "Carol"));
        complete(f, page2, revise, T0.plusSeconds(6));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(7));
        eq("running", sessionRow(f, s2).get("state"));
        Map<String, Object> revisedPending = Json.object(
                str(sessionRow(f, s2).get("pending_tool_call")));
        isTrue(str(revisedPending.get("arguments_json")).contains("Carol"),
                str(revisedPending.get("arguments_json")));
        eq(2L, humanMessagesContaining(f, s2, "\"decision\":\"revise\""));
        eq(1L, humanMessagesContaining(f, s2, "Carol"));

        int s3 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_200L);
        int page3 = createPage(f, s3, "k-reject", "approval", APPROVAL_CONTRACT, null,
                T0.plusSeconds(8));
        complete(f, page3, Map.of("decision", "reject"), T0.plusSeconds(9));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(10));
        eq("rejected", sessionRow(f, s3).get("state"));
        eq(2L, humanMessagesContaining(f, s3, "\"decision\":\"reject\""));
        eq("delivered", outboxRow(f, page3, "result").get("state"));
    }

    @Test("Given handoff pages attached to paused owning sessions for confirmation, input, selection and exception checkpoints; when the bound operator completes each page and the system processes the outbox; then confirmation confirm resumes the session, confirmation cancel records the decision without resuming, and input, selection and exception results are delivered as human transcript messages carrying the validated values; and completion payloads that violate the page result contract are rejected without writing an outbox event")
    public void confirmationInputSelectionAndExceptionDriveSessionExplicitly() throws Exception {
        Fixture f = setup();
        int confirmSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_000L);
        int confirmPage = createPage(f, confirmSession, "k-confirm", "confirmation",
                CONFIRM_CONTRACT, null, T0);
        complete(f, confirmPage, Map.of("decision", "confirm"), T0.plusSeconds(1));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(2));
        eq("running", sessionRow(f, confirmSession).get("state"));
        eq(1L, humanMessagesContaining(f, confirmSession, "\"decision\":\"confirm\""));
        eq(1L, auditCount(f, confirmPage, "result.delivered", "success"));

        int cancelSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_100L);
        int cancelPage = createPage(f, cancelSession, "k-cancel", "confirmation",
                CONFIRM_CONTRACT, null, T0.plusSeconds(3));
        complete(f, cancelPage, Map.of("decision", "cancel"), T0.plusSeconds(4));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(5));
        eq("delivered", outboxRow(f, cancelPage, "result").get("state"));
        eq("awaiting_human", sessionRow(f, cancelSession).get("state"));
        eq(1L, humanMessagesContaining(f, cancelSession, "\"decision\":\"cancel\""));

        int inputSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_200L);
        int inputPage = createPage(f, inputSession, "k-input", "input", INPUT_CONTRACT, null,
                T0.plusSeconds(6));
        complete(f, inputPage, Map.of("note", "ship Friday"), T0.plusSeconds(7));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(8));
        eq("running", sessionRow(f, inputSession).get("state"));
        eq(1L, humanMessagesContaining(f, inputSession, "ship Friday"));

        int selectionSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_300L);
        int selectionPage = createPage(f, selectionSession, "k-selection", "selection",
                SELECTION_CONTRACT, null, T0.plusSeconds(9));
        complete(f, selectionPage, Map.of("choice", "b"), T0.plusSeconds(10));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(11));
        eq("running", sessionRow(f, selectionSession).get("state"));
        eq(1L, humanMessagesContaining(f, selectionSession, "\"choice\":\"b\""));

        int exceptionSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_400L);
        int exceptionPage = createPage(f, exceptionSession, "k-exception", "exception",
                EXCEPTION_CONTRACT, null, T0.plusSeconds(12));
        complete(f, exceptionPage, Map.of("resolution", "escalate"), T0.plusSeconds(13));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(14));
        eq("running", sessionRow(f, exceptionSession).get("state"));
        eq(1L, humanMessagesContaining(f, exceptionSession, "escalate"));

        int badSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_500L);
        int badPage = createPage(f, badSession, "k-bad", "confirmation", CONFIRM_CONTRACT,
                null, T0.plusSeconds(15));
        throwsOf(IllegalArgumentException.class,
                () -> complete(f, badPage, Map.of("decision", "approve"), T0.plusSeconds(16)));
        isTrue(outboxRows(f, badPage).isEmpty(), "invalid contract writes no outbox event");
        eq("published", f.env().read(AiHandoffDefs.PAGE, List.of(badPage), List.of("state"))
                .get(0).get("state"));
    }

    @Test("Given completed handoff pages whose owning execution is missing, terminated or generation-mismatched; when the system processes the outbox repeatedly across the bounded retry budget; then the recorded result stays immutable and audited, the owning execution is never resumed as approved, failure events record each attempt with bounded exponential backoff, a dead-letter event is recorded after the budget is exhausted, and explicit administrative re-delivery delivers the result once; and a paused owning execution receives the redelivered result and resumes according to its checkpoint mapping")
    public void missingTerminatedAndGenerationMismatchedExecutionsRetryAndDeadLetter()
            throws Exception {
        Fixture f = setup();
        int s1 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 3_000L);
        int page1 = createPage(f, s1, "k-terminated", "input", INPUT_CONTRACT, null, T0);
        complete(f, page1, Map.of("note", "x"), T0.plusSeconds(1));
        isTrue(outboxRows(f, page1).size() == 1, "one result outbox event recorded");
        int outboxId = f.env().search(AiHandoffDefs.OUTBOX,
                List.of(List.of("page_id", "=", page1))).get(0);
        setSession(f, s1, "done");

        Map<String, Object> first = HandoffResultOutboxService.processDue(f.env(),
                T0.plusSeconds(2));
        eq(1, intOf(first.get("failed")));
        Map<String, Object> afterFirst = outboxRow(f, page1, "result");
        eq("pending", afterFirst.get("state"));
        eq(1, intOf(afterFirst.get("attempts")));
        eq(T0.plusSeconds(3).toString(), afterFirst.get("next_attempt_at"));
        isTrue(str(afterFirst.get("last_error")).contains("terminated"),
                str(afterFirst.get("last_error")));
        eq("done", sessionRow(f, s1).get("state"));
        eq(0L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));
        eq(1L, auditCount(f, page1, "result.delivery.failed", "failed"));
        isTrue(f.env().read(AiHandoffDefs.PAGE, List.of(page1), List.of("result_json"))
                .get(0).get("result_json") != null, "result stays recorded");

        eq(0, intOf(HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(2))
                .get("processed")));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(3));
        eq(2, intOf(outboxRow(f, page1, "result").get("attempts")));
        eq(T0.plusSeconds(5).toString(), outboxRow(f, page1, "result").get("next_attempt_at"));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(5));
        eq(3, intOf(outboxRow(f, page1, "result").get("attempts")));
        eq(T0.plusSeconds(9).toString(), outboxRow(f, page1, "result").get("next_attempt_at"));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(9));
        eq(4, intOf(outboxRow(f, page1, "result").get("attempts")));
        eq(T0.plusSeconds(17).toString(), outboxRow(f, page1, "result").get("next_attempt_at"));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(17));
        Map<String, Object> dead = outboxRow(f, page1, "result");
        eq("dead_letter", dead.get("state"));
        eq(5, intOf(dead.get("attempts")));
        isNull(dead.get("next_attempt_at"));
        eq(5L, auditCount(f, page1, "result.delivery.failed", "failed"));
        eq(1L, auditCount(f, page1, "result.delivery.dead_letter", "failed"));
        eq(0L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));

        setSession(f, s1, "awaiting_human");
        Map<String, Object> redelivered = HandoffResultOutboxService.redeliver(f.env(), outboxId,
                T0.plusSeconds(20));
        eq("delivered", redelivered.get("state"));
        eq(1, intOf(redelivered.get("attempts")));
        eq("running", sessionRow(f, s1).get("state"));
        eq(1L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));
        eq(1L, auditCount(f, page1, "result.delivered", "success"));
        Map<String, Object> redeliveredAgain = HandoffResultOutboxService.redeliver(f.env(),
                outboxId, T0.plusSeconds(21));
        eq("delivered", redeliveredAgain.get("state"));
        eq(false, redeliveredAgain.get("attempted"));
        eq(1L, humanMessagesContaining(f, s1, "\"type\":\"handoff_result\""));

        int missingPage = createSystemPage(f, "Missing owner", INPUT_CONTRACT, T0.plusSeconds(22));
        complete(f, missingPage, Map.of("note", "missing"), T0.plusSeconds(23));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(24));
        Map<String, Object> missingRow = outboxRow(f, missingPage, "result");
        eq(1, intOf(missingRow.get("attempts")));
        isTrue(str(missingRow.get("last_error")).contains("missing"),
                str(missingRow.get("last_error")));
        eq(1L, auditCount(f, missingPage, "result.delivery.failed", "failed"));

        int s3 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 3_100L);
        int mismatchPage = createPage(f, s3, "k-mismatch", "input", INPUT_CONTRACT, null,
                T0.plusSeconds(25));
        complete(f, mismatchPage, Map.of("note", "mismatch"), T0.plusSeconds(26));
        f.env().write(AgentDefs.SESSION, List.of(s3), Map.of("generation", -999));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(27));
        Map<String, Object> mismatchRow = outboxRow(f, mismatchPage, "result");
        isTrue(str(mismatchRow.get("last_error")).contains("generation mismatch"),
                str(mismatchRow.get("last_error")));
        eq("awaiting_human", sessionRow(f, s3).get("state"));
        eq(0L, humanMessagesContaining(f, s3, "\"type\":\"handoff_result\""));
    }

    @Test("Given published handoff pages attached to paused owning sessions; when a page is revoked or expires and the system processes the outbox; then a non-completed termination event is recorded keyed by page:<id>:termination and delivered to the owning session transcript without resuming it, repeated processing does not duplicate the transcript entry, and a terminated owning execution reports termination delivery failure; and completion after revocation is rejected without writing a result outbox event")
    public void terminationEventsUseOutboxAndNeverResume() throws Exception {
        Fixture f = setup();
        int s1 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 4_000L);
        int page1 = createPage(f, s1, "k-revoke", "approval", APPROVAL_CONTRACT, null, T0);
        HandoffPageService.revoke(userEnv(f, f.operatorUid()), page1, "cancelled by operator",
                T0.plusSeconds(1));
        List<Map<String, Object>> rows = outboxRows(f, page1);
        eq(1, rows.size());
        Map<String, Object> event = rows.get(0);
        eq("page:" + page1 + ":termination", event.get("event_key"));
        eq("termination", event.get("kind"));
        eq("pending", event.get("state"));
        Map<String, Object> payload = Json.object(str(event.get("payload_json")));
        eq("revoked", payload.get("state"));
        eq("cancelled by operator", payload.get("reason"));
        eq("terminated", payload.get("outcome"));

        Map<String, Object> processed = HandoffResultOutboxService.processDue(f.env(),
                T0.plusSeconds(2));
        eq(1, intOf(processed.get("delivered")));
        eq("delivered", outboxRow(f, page1, "termination").get("state"));
        eq("awaiting_human", sessionRow(f, s1).get("state"));
        eq(1L, humanMessagesContaining(f, s1, "\"type\":\"handoff_termination\""));
        eq(1L, humanMessagesContaining(f, s1, "\"outcome\":\"terminated\""));
        eq(1L, humanMessagesContaining(f, s1, "cancelled by operator"));
        eq(1L, auditCount(f, page1, "termination.delivered", "success"));
        int count = messages(f, s1).size();
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(3));
        eq(count, messages(f, s1).size());

        throwsOf(IllegalArgumentException.class,
                () -> complete(f, page1, Map.of("decision", "approve"), T0.plusSeconds(4)));
        eq(1, outboxRows(f, page1).size());
        eq("termination", outboxRow(f, page1, "termination").get("kind"));

        int s2 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 4_100L);
        int page2 = createPage(f, s2, "k-expire", "input", INPUT_CONTRACT,
                T0.plusSeconds(3600).toString(), T0.plusSeconds(5));
        HandoffPageService.expire(f.env(), page2, T0.plusSeconds(7200));
        Map<String, Object> expiredEvent = outboxRow(f, page2, "termination");
        eq("page:" + page2 + ":termination", expiredEvent.get("event_key"));
        eq("expired", Json.object(str(expiredEvent.get("payload_json"))).get("state"));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(7201));
        eq("awaiting_human", sessionRow(f, s2).get("state"));
        eq(1L, humanMessagesContaining(f, s2, "\"state\":\"expired\""));
        eq(1L, auditCount(f, page2, "termination.delivered", "success"));

        int s3 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 4_200L);
        int page3 = createPage(f, s3, "k-dead-termination", "input", INPUT_CONTRACT, null,
                T0.plusSeconds(6));
        setSession(f, s3, "done");
        HandoffPageService.revoke(f.env(), page3, "cancelled", T0.plusSeconds(7));
        HandoffResultOutboxService.processDue(f.env(), T0.plusSeconds(8));
        Map<String, Object> failed = outboxRow(f, page3, "termination");
        eq(1, intOf(failed.get("attempts")));
        isTrue(str(failed.get("last_error")).contains("terminated"),
                str(failed.get("last_error")));
        eq(1L, auditCount(f, page3, "termination.delivery.failed", "failed"));
        eq(0L, humanMessagesContaining(f, s3, "\"type\":\"handoff_termination\""));
        eq("done", sessionRow(f, s3).get("state"));

        setSession(f, s3, "awaiting_human");
        int outboxId = f.env().search(AiHandoffDefs.OUTBOX,
                List.of(List.of("page_id", "=", page3))).get(0);
        HandoffResultOutboxService.redeliver(f.env(), outboxId, T0.plusSeconds(9));
        eq(1L, humanMessagesContaining(f, s3, "\"type\":\"handoff_termination\""));
        eq("awaiting_human", sessionRow(f, s3).get("state"));
    }
}
