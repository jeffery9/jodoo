package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffAgentService;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDocument;
import jodoo.addons.ai.models.HandoffPageService;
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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_generation.feature. */
public class AgentHandoffPageGenerationBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver";
    private static final Instant T0 = Instant.parse("2026-06-01T00:00:00Z");

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules,
                           Env env, int companyUid, int adminUid, int operatorUid, int otherUid,
                           int groupUid, int agentUid, int agent2Uid, int limitedAgentUid) {}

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
        agentRole(env, "handoff_agent", ALL_TOOLS);
        agentRole(env, "handoff_agent_two", ALL_TOOLS);
        agentRole(env, "limited_agent", "partner_count");
        int agent = BddSupport.resUser(env, "agent.handoff_agent", "Handoff Agent",
                company, List.of(group));
        int agent2 = BddSupport.resUser(env, "agent.handoff_agent_two", "Handoff Agent Two",
                company, List.of(group));
        int limited = BddSupport.resUser(env, "agent.limited_agent", "Limited Agent",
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
                group, agent, agent2, limited);
    }

    private static void agentRole(Env env, String name, String tools) throws Exception {
        env.create(AiDefs.AGENT, Map.of(
                "name", name, "description", "Managed " + name, "message_kind", "task",
                "allowed_tools", tools, "provider_name", "scripted",
                "handoff_policy", "human", "active", true));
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

    private static int identity(Fixture f, String subject, Instant verifiedAt,
                                boolean active) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("channel", "chatbox");
        vals.put("tenant", "app-1");
        vals.put("subject", subject);
        vals.put("operator_user_id", f.operatorUid());
        vals.put("verification_method", "wechat_oauth");
        if (verifiedAt != null) vals.put("verified_at", verifiedAt.toString());
        vals.put("active", active);
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, vals);
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, agentUid), "handoff checkpoint", 4, 5_000,
                "test", now, attrs).id();
    }

    private static Map<String, Object> createArgs(int sessionId, String key, String name,
                                                  String document, boolean publish,
                                                  String channel, List<String> modes) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("name", name);
        args.put("document", document);
        args.put("checkpoint_kind", "approval");
        args.put("grant_json", GRANT);
        args.put("result_contract_json", APPROVAL_CONTRACT);
        if (publish) {
            args.put("publish", true);
            args.put("channel", channel);
            if (modes != null) args.put("modes", modes);
        }
        return args;
    }

    private static Map<String, Object> pageRow(Env env, int pageId) {
        return env.read(AiHandoffDefs.PAGE, List.of(pageId), List.of("state",
                "operator_user_id", "operator_identity_id", "creator_kind", "creator_uid",
                "creator_role", "creator_session_id", "creator_run_id",
                "owning_session_id", "version", "delivery_status", "delivered_at",
                "delivered_version", "token_hash", "token_expires_at",
                "delivery_ref_hash", "published_at")).get(0);
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "page_version",
                "channel"));
    }

    private static long auditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> auditData(Env env, int pageId, String eventType,
                                                 String outcome) {
        Map<String, Object> found = null;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                found = row;
        isTrue(found != null, "missing audit event " + eventType + "/" + outcome);
        return Json.object(String.valueOf(found.get("data_json")));
    }

    private static void assertCreatorAudit(Env env, int pageId, String eventType, int version,
                                           String creatorKind, int creatorUid, int sessionId,
                                           int operatorUid) {
        Map<String, Object> data = auditData(env, pageId, eventType, "success");
        eq(creatorKind, data.get("creator_kind"));
        eq(creatorUid, intOf(data.get("creator_uid")));
        eq(sessionId, intOf(data.get("creator_session_id")));
        eq(operatorUid, intOf(data.get("operator_uid")));
        eq(pageId, intOf(data.get("page_id")));
        eq(version, intOf(data.get("page_version")));
    }

    private static void assertNoSecrets(Map<String, Object> response) {
        String wire = Json.stringify(response);
        isFalse(wire.contains("token"), wire);
        isFalse(wire.contains("session"), wire);
        isFalse(wire.contains(HandoffDeliveryService.PAGE_LINK_PATH), wire);
    }

    @Test("Given an installed ai addon with an operator, a handoff-capable agent role, a limited agent role and durable agent sessions; when a handoff-capable agent session creates a page with an Idempotency-Key and repeats the same request; then the page is bound to the verified human operator with the session as Creator, the response carries page id, state, version and delivery status without secrets, one page exists, and the created audit event records Creator identity, Operator, page id and version; and a role without the handoff capability, a caller passing another session id, an agent session with no verified human identity and an explicit operator not authorized for the actor are rejected without creating a page")
    public void agentCreationRequiresCapabilityAndVerifiedHumanAndIsIdempotent()
            throws Exception {
        Fixture f = setup();
        int s1 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        Env agentEnv = userEnv(f, f.agentUid());
        Map<String, Object> args = createArgs(s1, "create-key-1", "Agent approval",
                doc("AGENT-MARKER"), false, null, null);
        Map<String, Object> r1 = HandoffAgentService.create(agentEnv, args, T0);
        int pageId = intOf(r1.get("page_id"));
        isTrue(pageId > 0, "page id returned");
        eq("draft", r1.get("state"));
        eq(1, intOf(r1.get("version")));
        eq("pending", r1.get("delivery_status"));
        isFalse(r1.containsKey("delivery_ref"), "draft creation has no delivery reference");
        assertNoSecrets(r1);

        Map<String, Object> page = pageRow(f.env(), pageId);
        eq(f.operatorUid(), intOf(page.get("operator_user_id")));
        eq("agent_session", page.get("creator_kind"));
        eq(f.agentUid(), intOf(page.get("creator_uid")));
        eq("handoff_agent", page.get("creator_role"));
        eq(s1, intOf(page.get("creator_session_id")));
        eq(s1, intOf(page.get("owning_session_id")));

        Map<String, Object> r2 = HandoffAgentService.create(agentEnv, args, T0.plusSeconds(1));
        eq(pageId, intOf(r2.get("page_id")));
        eq("draft", r2.get("state"));
        eq(1, intOf(r2.get("version")));
        eq(1, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", s1))).size());

        assertCreatorAudit(f.env(), pageId, "created", 1, "agent_session",
                f.agentUid(), s1, f.operatorUid());

        int limitedSession = session(f, f.limitedAgentUid(), "limited_agent",
                f.operatorUid(), 1_100L);
        Env limitedEnv = userEnv(f, f.limitedAgentUid());
        throwsOf(IllegalArgumentException.class, () -> HandoffAgentService.create(limitedEnv,
                createArgs(limitedSession, "limited-key", "Limited", doc("LIMITED"), false,
                        null, null), T0));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", limitedSession))).size());

        int s2 = session(f, f.agent2Uid(), "handoff_agent_two", f.operatorUid(), 1_200L);
        throwsOf(IllegalArgumentException.class, () -> HandoffAgentService.create(agentEnv,
                createArgs(s2, "cross-key", "Cross", doc("CROSS"), false, null, null), T0));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", s2))).size());

        int noHuman = session(f, f.agentUid(), "handoff_agent", 0, 1_300L);
        Throwable noHumanErr = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.create(agentEnv,
                        createArgs(noHuman, "nohuman-key", "No human", doc("NOHUMAN"),
                                false, null, null), T0));
        isTrue(String.valueOf(noHumanErr.getMessage()).contains("identity verification"),
                noHumanErr.getMessage());
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", noHuman))).size());

        Map<String, Object> explicit = createArgs(s1, "explicit-key", "Explicit",
                doc("EXPLICIT"), false, null, null);
        explicit.put("operator_user_id", f.otherUid());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.create(agentEnv, explicit, T0));
        eq(1, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", s1))).size());

        int operatorSession = session(f, f.operatorUid(), null, 0, 1_400L);
        Map<String, Object> self = createArgs(operatorSession, "self-key", "Self",
                doc("SELF"), false, null, null);
        self.put("operator_user_id", f.operatorUid());
        Map<String, Object> selfRes = HandoffAgentService.create(
                userEnv(f, f.operatorUid()), self, T0);
        eq("draft", selfRes.get("state"));
    }

    @Test("Given an agent-capable system path and a verified external identity bound to the operator; when a page is created with immediate publication and delivery to the bound operator and the request is repeated with the same Idempotency-Key; then the page is published and delivered in the same operation, the response carries page id, state, version, delivery status and a non-transferable delivery reference without token, session secret or link, the repeated request reuses the page with a rotated reference, and the reference redeems to a Page Link; and publication fails closed when the external identity is unverified, and a delivery that cannot bind to the bound operator leaves the page as a recorded undelivered draft with audited failure")
    public void immediatePublishAndBoundDeliveryAreAtomicAndIdempotent() throws Exception {
        Fixture f = setup();
        int identityId = identity(f, "wx-operator", T0, true);
        Env system = f.env();
        Map<String, Object> args = createArgs(0, "publish-key-1", "Immediate",
                doc("IMMEDIATE-MARKER"), true, "chatbox", List.of("url"));
        args.put("operator_user_id", f.operatorUid());
        args.put("operator_identity_id", identityId);
        Map<String, Object> r1 = HandoffAgentService.create(system, args, T0);
        int pageId = intOf(r1.get("page_id"));
        eq("published", r1.get("state"));
        eq(1, intOf(r1.get("version")));
        eq("delivered", r1.get("delivery_status"));
        String ref1 = str(r1.get("delivery_ref"));
        isTrue(ref1 != null && ref1.length() >= 20, "non-transferable delivery reference");
        assertNoSecrets(r1);

        Map<String, Object> page = pageRow(f.env(), pageId);
        eq("published", page.get("state"));
        eq("delivered", page.get("delivery_status"));
        isNull(page.get("token_hash"));
        eq(HandoffDocument.sha256Hex(ref1.getBytes(StandardCharsets.UTF_8)),
                page.get("delivery_ref_hash"));
        assertCreatorAudit(f.env(), pageId, "delivered", 1, "system",
                f.env().uid, 0, f.operatorUid());

        Map<String, Object> r2 = HandoffAgentService.create(system, args, T0.plusSeconds(1));
        eq(pageId, intOf(r2.get("page_id")));
        eq("published", r2.get("state"));
        eq(1, intOf(r2.get("version")));
        eq("delivered", r2.get("delivery_status"));
        String ref2 = str(r2.get("delivery_ref"));
        isTrue(ref2 != null && !ref2.equals(ref1), "reference rotated on replay");
        assertNoSecrets(r2);
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());

        HandoffDeliveryService.Redemption redemption = HandoffDeliveryService.redeemDelivery(
                userEnv(f, f.operatorUid()), pageId, ref2, "url", "chatbox",
                T0.plusSeconds(2));
        isTrue(redemption.pageLink().startsWith(HandoffDeliveryService.PAGE_LINK_PATH),
                redemption.pageLink());
        isTrue(redemption.pageToken() != null && !redemption.pageToken().isBlank(),
                "page token issued on redemption");

        int unverifiedId = identity(f, "wx-unverified", null, true);
        Map<String, Object> unverified = createArgs(0, "unverified-key", "Unverified",
                doc("UNVERIFIED"), true, "chatbox", List.of("url"));
        unverified.put("operator_user_id", f.operatorUid());
        unverified.put("operator_identity_id", unverifiedId);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.create(system, unverified, T0.plusSeconds(3)));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("name", "=", "Unverified"))).size());

        Map<String, Object> badChannel = createArgs(0, "undelivered-key", "Undelivered",
                doc("UNDELIVERED"), true, "email", List.of("url"));
        badChannel.put("operator_user_id", f.operatorUid());
        badChannel.put("operator_identity_id", identityId);
        Map<String, Object> r3 = HandoffAgentService.create(system, badChannel,
                T0.plusSeconds(4));
        int p3 = intOf(r3.get("page_id"));
        eq("draft", r3.get("state"));
        eq("undelivered", r3.get("delivery_status"));
        isFalse(r3.containsKey("delivery_ref"), "undelivered response has no reference");
        Map<String, Object> page3 = pageRow(f.env(), p3);
        eq("draft", page3.get("state"));
        eq("undelivered", page3.get("delivery_status"));
        isNull(page3.get("published_at"));
        isNull(page3.get("token_hash"));
        isNull(page3.get("delivery_ref_hash"));
        isTrue(auditCount(f.env(), p3, "delivery.undelivered", "failed") >= 1,
                "failed delivery must be audited");
        isTrue(auditCount(f.env(), p3, "access.denied", "denied") >= 1,
                "delivery refusal must be audited");
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", p3),
                        List.of("state", "=", "active"))).size());
    }

    @Test("Given a page created by a creator agent session and a published page; when the Creator session updates and publishes the page, the bound Operator revokes their own page, the Creator revokes a page and the system path revokes a page; then updates create new versions, publication transitions draft to published, all operations are audited with Creator identity, Operator, page id and version, and repeated requests with the same Idempotency-Key do not repeat the mutation; and an unrelated agent session or user cannot update, publish or revoke, missing Idempotency-Keys are rejected, and an update after delivery is rejected by the delivered-version freeze")
    public void updatePublishAndRevokeEnforceAuthorizationIdempotencyAndFreeze()
            throws Exception {
        Fixture f = setup();
        int s1 = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        int s2 = session(f, f.agent2Uid(), "handoff_agent_two", f.operatorUid(), 1_001L);
        int operatorSession = session(f, f.operatorUid(), null, 0, 1_002L);
        int otherSession = session(f, f.otherUid(), null, 0, 1_003L);
        Env agent1 = userEnv(f, f.agentUid());
        Env agent2 = userEnv(f, f.agent2Uid());
        Env operator = userEnv(f, f.operatorUid());
        Env other = userEnv(f, f.otherUid());

        Map<String, Object> created = HandoffAgentService.create(agent1,
                createArgs(s1, "k-create", "Versioned", doc("V1"), false, null, null), T0);
        int pageId = intOf(created.get("page_id"));

        Map<String, Object> updArgs = new LinkedHashMap<>();
        updArgs.put("session_id", s1);
        updArgs.put("idempotency_key", "k-update-1");
        updArgs.put("page_id", pageId);
        updArgs.put("document", doc("V2"));
        Map<String, Object> upd = HandoffAgentService.update(agent1, updArgs,
                T0.plusSeconds(1));
        eq(pageId, intOf(upd.get("page_id")));
        eq("draft", upd.get("state"));
        eq(2, intOf(upd.get("version")));
        eq(2, f.env().search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId))).size());
        Map<String, Object> updReplay = HandoffAgentService.update(agent1, updArgs,
                T0.plusSeconds(2));
        eq(2, intOf(updReplay.get("version")));
        eq(2, f.env().search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId))).size());

        Map<String, Object> pubArgs = new LinkedHashMap<>();
        pubArgs.put("session_id", s1);
        pubArgs.put("idempotency_key", "k-publish-1");
        pubArgs.put("page_id", pageId);
        Map<String, Object> pub = HandoffAgentService.publish(agent1, pubArgs,
                T0.plusSeconds(3));
        eq("published", pub.get("state"));
        eq(2, intOf(pub.get("version")));
        Map<String, Object> pubReplay = HandoffAgentService.publish(agent1, pubArgs,
                T0.plusSeconds(4));
        eq("published", pubReplay.get("state"));
        eq(2, intOf(pubReplay.get("version")));

        Map<String, Object> delArgs = new LinkedHashMap<>();
        delArgs.put("session_id", s1);
        delArgs.put("idempotency_key", "k-deliver-1");
        delArgs.put("page_id", pageId);
        delArgs.put("channel", "chatbox");
        delArgs.put("modes", List.of("url"));
        Map<String, Object> delivered = HandoffAgentService.deliver(agent1, delArgs,
                T0.plusSeconds(5));
        eq("delivered", delivered.get("delivery_status"));
        notNull("delivery reference returned", delivered.get("delivery_ref"));
        assertNoSecrets(delivered);

        Map<String, Object> frozenArgs = new LinkedHashMap<>();
        frozenArgs.put("session_id", s1);
        frozenArgs.put("idempotency_key", "k-update-frozen");
        frozenArgs.put("page_id", pageId);
        frozenArgs.put("document", doc("V3"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.update(agent1, frozenArgs, T0.plusSeconds(6)));
        eq(2, f.env().search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId))).size());

        Map<String, Object> noKey = new LinkedHashMap<>();
        noKey.put("session_id", s1);
        noKey.put("page_id", pageId);
        noKey.put("document", doc("V4"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.update(agent1, noKey, T0.plusSeconds(7)));

        Map<String, Object> otherUpd = new LinkedHashMap<>();
        otherUpd.put("session_id", s2);
        otherUpd.put("idempotency_key", "k-other-upd");
        otherUpd.put("page_id", pageId);
        otherUpd.put("document", doc("HACK"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.update(agent2, otherUpd, T0.plusSeconds(8)));
        Map<String, Object> otherPub = new LinkedHashMap<>();
        otherPub.put("session_id", s2);
        otherPub.put("idempotency_key", "k-other-pub");
        otherPub.put("page_id", pageId);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.publish(agent2, otherPub, T0.plusSeconds(8)));
        Map<String, Object> otherRev = new LinkedHashMap<>();
        otherRev.put("session_id", s2);
        otherRev.put("idempotency_key", "k-other-rev");
        otherRev.put("page_id", pageId);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.revoke(agent2, otherRev, T0.plusSeconds(8)));
        Map<String, Object> otherUserRev = new LinkedHashMap<>();
        otherUserRev.put("session_id", otherSession);
        otherUserRev.put("idempotency_key", "k-other-user-rev");
        otherUserRev.put("page_id", pageId);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.revoke(other, otherUserRev, T0.plusSeconds(9)));
        eq("published", pageRow(f.env(), pageId).get("state"));

        Map<String, Object> opRev = new LinkedHashMap<>();
        opRev.put("session_id", operatorSession);
        opRev.put("idempotency_key", "k-op-rev");
        opRev.put("page_id", pageId);
        Map<String, Object> rev = HandoffAgentService.revoke(operator, opRev,
                T0.plusSeconds(10));
        eq("revoked", rev.get("state"));
        eq(pageId, intOf(rev.get("page_id")));
        eq(2, intOf(rev.get("version")));
        eq("revoked", pageRow(f.env(), pageId).get("state"));

        assertCreatorAudit(f.env(), pageId, "updated", 2, "agent_session",
                f.agentUid(), s1, f.operatorUid());
        assertCreatorAudit(f.env(), pageId, "published", 2, "agent_session",
                f.agentUid(), s1, f.operatorUid());
        assertCreatorAudit(f.env(), pageId, "revoked", 2, "agent_session",
                f.agentUid(), s1, f.operatorUid());
        assertCreatorAudit(f.env(), pageId, "delivered", 2, "agent_session",
                f.agentUid(), s1, f.operatorUid());
        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 4,
                "unauthorized and frozen attempts must be audited");

        Map<String, Object> creatorPage = HandoffAgentService.create(agent1,
                createArgs(s1, "k-create-2", "Creator revoked", doc("CR"), false, null, null),
                T0.plusSeconds(11));
        int creatorPageId = intOf(creatorPage.get("page_id"));
        Map<String, Object> creatorRev = new LinkedHashMap<>();
        creatorRev.put("session_id", s1);
        creatorRev.put("idempotency_key", "k-creator-rev");
        creatorRev.put("page_id", creatorPageId);
        Map<String, Object> creatorRevRes = HandoffAgentService.revoke(agent1, creatorRev,
                T0.plusSeconds(12));
        eq("revoked", creatorRevRes.get("state"));

        Map<String, Object> systemPage = HandoffAgentService.create(agent1,
                createArgs(s1, "k-create-3", "System revoked", doc("SR"), false, null, null),
                T0.plusSeconds(13));
        int systemPageId = intOf(systemPage.get("page_id"));
        Map<String, Object> systemRev = new LinkedHashMap<>();
        systemRev.put("idempotency_key", "k-system-rev");
        systemRev.put("page_id", systemPageId);
        Map<String, Object> systemRevRes = HandoffAgentService.revoke(f.env(), systemRev,
                T0.plusSeconds(14));
        eq("revoked", systemRevRes.get("state"));
    }

    @Test("Given an agent session allowed to create and deliver handoff pages; when the agent tool loop creates and delivers pages without supplying a session id in the tool arguments and also attempts another session id and a recipient override; then the tools run with the owning session context, deliver only to the bound operator, return non-transferable delivery references without token, session secret or link, and reject the session mismatch and recipient override attempts")
    public void agentToolsRunInSessionContextAndRejectOverrides() throws Exception {
        Fixture f = setup();
        int otherSession = session(f, f.agent2Uid(), "handoff_agent_two",
                f.operatorUid(), 900L);
        Env agentEnv = userEnv(f, f.agentUid());
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("role", "handoff_agent");
        attrs.put("on_behalf_of_uid", f.operatorUid());

        ModelProvider[] holder = new ModelProvider[] {
                (system, messages, tools) -> ModelProvider.text("ok") };
        AgentSessionService svc = new AgentSessionService((env, s) -> holder[0])
                .withAllowedTools(Set.of("handoff_page_create", "handoff_page_deliver"))
                .withAutoApproveTools(Set.of("handoff_page_create", "handoff_page_deliver"));
        int sessionId = svc.create(agentEnv, "handoff checkpoint", 8, 5_000,
                "driver", 1_000L, attrs).id();
        Map<String, Object> draft = HandoffAgentService.create(agentEnv,
                createArgs(sessionId, "pre-draft-1", "Tool draft", doc("DRAFT"),
                        false, null, null), T0);
        int draftId = intOf(draft.get("page_id"));
        HandoffAgentService.publish(agentEnv, Map.of("session_id", sessionId,
                "idempotency_key", "pre-publish-1", "page_id", draftId), T0.plusSeconds(1));

        Map<String, Object> deliverDraft = new LinkedHashMap<>();
        deliverDraft.put("page_id", draftId);
        deliverDraft.put("idempotency_key", "tool-deliver-1");
        deliverDraft.put("channel", "chatbox");
        deliverDraft.put("modes", List.of("url"));
        Map<String, Object> toolCreate = createArgs(0, "tool-create-1", "Tool page",
                doc("TOOL-MARKER"), true, "chatbox", List.of("url"));
        Map<String, Object> hostileCreate = createArgs(otherSession, "tool-hostile-1",
                "Hostile page", doc("HOSTILE"), false, null, null);
        String overrideJson = "{\"page_id\":" + draftId
                + ",\"idempotency_key\":\"override\",\"channel\":\"chatbox\","
                + "\"modes\":[\"url\"],\"operator_user_id\":" + f.otherUid() + "}";
        AtomicInteger call = new AtomicInteger();
        holder[0] = (system, messages, tools) -> {
            if (call.getAndIncrement() == 0) return new ModelProvider.Reply("", List.of(
                    new ModelProvider.ToolCall("c1", "handoff_page_deliver",
                            Json.stringify(deliverDraft)),
                    new ModelProvider.ToolCall("c2", "handoff_page_create",
                            Json.stringify(toolCreate)),
                    new ModelProvider.ToolCall("c3", "handoff_page_create",
                            Json.stringify(hostileCreate)),
                    new ModelProvider.ToolCall("c4", "handoff_page_deliver", overrideJson)));
            return ModelProvider.text("done");
        };

        Map<String, Object> override = new LinkedHashMap<>();
        override.put("session_id", sessionId);
        override.put("idempotency_key", "direct-override");
        override.put("page_id", draftId);
        override.put("channel", "chatbox");
        override.put("modes", List.of("url"));
        override.put("operator_user_id", f.otherUid());
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.deliver(agentEnv, override, T0));

        AgentSessionService.StepResult first = svc.advance(agentEnv, sessionId,
                "driver", 1_000L, 30_000L);
        eq(4, first.steps().size());
        Map<String, Object> deliverResult = Json.object(
                String.valueOf(first.steps().get(0).get("result")));
        eq("delivered", deliverResult.get("delivery_status"));
        notNull("delivery reference returned", deliverResult.get("delivery_ref"));
        assertNoSecrets(deliverResult);
        Map<String, Object> createdResult = Json.object(
                String.valueOf(first.steps().get(1).get("result")));
        eq("published", createdResult.get("state"));
        eq("delivered", createdResult.get("delivery_status"));
        notNull("delivery reference returned", createdResult.get("delivery_ref"));
        assertNoSecrets(createdResult);
        String hostileResult = String.valueOf(first.steps().get(2).get("result"));
        isTrue(hostileResult.contains("error"), hostileResult);
        String overrideResult = String.valueOf(first.steps().get(3).get("result"));
        isTrue(overrideResult.contains("error"), overrideResult);

        eq(2, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", sessionId))).size());
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("creator_session_id", "=", otherSession))).size());
        Map<String, Object> loopPage = pageRow(f.env(),
                intOf(createdResult.get("page_id")));
        eq(sessionId, intOf(loopPage.get("creator_session_id")));
        eq(f.operatorUid(), intOf(loopPage.get("operator_user_id")));
        eq("delivered", loopPage.get("delivery_status"));
        eq("delivered", pageRow(f.env(), draftId).get("delivery_status"));
        AgentSessionService.StepResult second = svc.advance(agentEnv, sessionId,
                "driver", 1_001L, 30_000L);
        eq("done", second.state());
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }
}
