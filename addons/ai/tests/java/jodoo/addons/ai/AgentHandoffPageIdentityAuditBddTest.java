package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffChannels;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffIdentityService;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffVerificationService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_identity_audit.feature. */
public class AgentHandoffPageIdentityAuditBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]}},"
            + "\"additionalProperties\":false}";
    private static final String READ_GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"search\",\"read\"]}]}";
    private static final String SECRET_PROPERTY =
            "jodoo.ai.handoff.channel.signed_callback.secret";
    private static final String SECRET = "test-identity-audit-secret-1";
    private static final String CHANNEL = "signed_callback";
    private static final String TENANT = "app-1";
    private static final Instant T0 = Instant.parse("2026-08-01T10:00:00Z");
    private static final String VERIFY_TOOLS = HandoffVerificationService.TOOL_START
            + ", " + HandoffVerificationService.TOOL_STATUS
            + ", " + HandoffVerificationService.TOOL_PRESENT
            + ", " + HandoffVerificationService.TOOL_RESUME
            + ", " + HandoffVerificationService.TOOL_ABORT;

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           int companyUid, int adminUid, int operatorUid, int groupUid,
                           int agentUid) {}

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
        env.create(AiDefs.AGENT, Map.of(
                "name", "verification_agent", "description", "Managed verification_agent",
                "message_kind", "task", "allowed_tools", VERIFY_TOOLS,
                "provider_name", "scripted", "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.verification_agent", "Verification Agent",
                company, List.of(group));
        for (String model : List.of("res.partner", "res.users", AiDefs.AGENT,
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX,
                AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, AiHandoffDefs.IDENTITY_AUDIT,
                AiHandoffDefs.VERIFICATION_CHALLENGE)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "internal " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent session read", "model_id", modelId(env, "ai.agent.session"),
                "group_id", group, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        env.create(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, Map.of(
                "name", "signed callback profile", "channel", CHANNEL, "tenant", TENANT,
                "group_ids", List.of(group), "company_id", company, "active", true));
        return new Fixture(manager, memory, modules, env, company, admin, operator, group,
                agent);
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

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int publishedPage(Fixture f, String name, int operatorUid, int identityId,
                                     Instant createdAt) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("AUDIT-" + name), null, READ_GRANT,
                APPROVAL_CONTRACT, null);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(),
                createdAt);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(),
                createdAt.plusSeconds(1));
        return id;
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, agentUid), "identity audit", 4, 5_000, "test", now, attrs)
                .id();
    }

    private static Map<String, Object> startArgs(int sessionId, String key, String channel,
                                                 String tenant) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("channel", channel);
        args.put("tenant", tenant);
        return args;
    }

    private static Map<String, Object> assertion(String subject, String display, String tenant,
                                                 String nonce, Instant now, String secret)
            throws Exception {
        long timestamp = now.getEpochSecond();
        String signature = HandoffChannels.sign(CHANNEL, tenant, subject, timestamp, nonce,
                secret);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("channel", CHANNEL);
        out.put("tenant", tenant);
        out.put("subject", subject);
        out.put("display_name", display);
        out.put("timestamp", String.valueOf(timestamp));
        out.put("nonce", nonce);
        out.put("signature", signature);
        return out;
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_id", "specversion", "source",
                "type", "subject", "event_time", "data_json", "event_type", "outcome",
                "actor_uid", "operator_uid", "channel", "reason"));
    }

    private static long auditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> lastAudit(Env env, int pageId, String eventType,
                                                 String outcome) {
        Map<String, Object> last = null;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type"))
                    && (outcome == null || outcome.equals(row.get("outcome"))))
                last = row;
        return last;
    }

    private static Map<String, Object> data(Map<String, Object> audit) {
        return Json.object(String.valueOf(audit.get("data_json")));
    }

    private static Map<String, Object> auditWithChallenge(Env env, int pageId, String eventType,
                                                          int challengeId) {
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type"))
                    && intOf(data(row).get("challenge_id")) == challengeId)
                return row;
        return null;
    }

    private static void assertEnvelope(Map<String, Object> row, int pageId, String eventType,
                                       String outcome) {
        notNull(row);
        eq("1.0", row.get("specversion"));
        eq("jodoo/addons/ai/handoff", row.get("source"));
        eq("jodoo.handoff.page." + eventType, row.get("type"));
        eq(eventType, row.get("event_type"));
        eq(outcome, row.get("outcome"));
        isTrue(String.valueOf(row.get("subject")).startsWith("page:" + pageId + ":v"),
                String.valueOf(row.get("subject")));
        notNull(row.get("event_id"));
        notNull(row.get("event_time"));
    }

    private static void assertNoSecretsInAudits(Env env, int pageId, List<String> secrets) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            String reason = String.valueOf(row.get("reason"));
            for (String secret : secrets)
                if (secret != null && !secret.isBlank()) {
                    isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
                    isFalse(reason.contains(secret), "secret leaked into audit reason: " + secret);
                }
        }
    }

    @Test("Given an active external identity resolved through a signed-callback channel bound to a page; when the bound identity verifies an interaction-target challenge and later rejects a mismatched challenge; then the page audit trail records identity verification and rejection CloudEvents with page id, version, operator, channel, outcome and reason and no verification secrets")
    public void identityVerificationAndRejectionAppendPageAuditEvents() throws Exception {
        Fixture f = setup();
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            Map<String, Object> resolved = HandoffIdentityService.resolveOrProvision(f.env(),
                    CHANNEL, TENANT, assertion("subject-audit-1", "Audit Subject", TENANT,
                            "nonce-resolve-1", T0, SECRET), T0);
            int identityId = intOf(resolved.get("identity_id"));
            int shadowUid = intOf(resolved.get("operator_user_id"));
            isTrue(identityId > 0 && shadowUid > 0, "external identity resolved");
            int pageId = publishedPage(f, "Identity audit", shadowUid, identityId,
                    T0.plusSeconds(1));

            Map<String, Object> created = lastAudit(f.env(), pageId, "identity.verified",
                    "success");
            assertEnvelope(created, pageId, "identity.verified", "success");
            Map<String, Object> createdData = data(created);
            eq(pageId, intOf(createdData.get("page_id")));
            eq(1, intOf(createdData.get("page_version")));
            eq(identityId, intOf(createdData.get("identity_id")));
            eq(shadowUid, intOf(created.get("operator_uid")));
            eq(CHANNEL, createdData.get("channel"));
            eq("signed_callback", createdData.get("verification_method"));
            long verifiedAfterCreate = auditCount(f.env(), pageId, "identity.verified",
                    "success");

            int sessionId = session(f, f.agentUid(), "verification_agent", shadowUid,
                    T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());
            Map<String, Object> start1 = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "identity-audit-1", CHANNEL, TENANT),
                    T0.plusSeconds(5));
            String handle1 = str(start1.get("handle"));
            int challenge1 = f.env().search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                    List.of(List.of("handle", "=", handle1))).get(0);
            eq("interaction", f.env().read(AiHandoffDefs.VERIFICATION_CHALLENGE,
                    List.of(challenge1), List.of("target_kind")).get(0).get("target_kind"));
            Map<String, Object> verified = HandoffVerificationService.verifyChallenge(f.env(),
                    handle1, assertion("subject-audit-1", "Audit Subject", TENANT,
                            "nonce-challenge-2", T0.plusSeconds(6), SECRET),
                    T0.plusSeconds(6));
            eq("verified", verified.get("state"));
            eq(identityId, intOf(verified.get("identity_id")));
            eq(shadowUid, intOf(verified.get("operator_user_id")));

            isTrue(auditCount(f.env(), pageId, "identity.verified", "success")
                    >= verifiedAfterCreate + 1, "verification must be audited on the page");
            Map<String, Object> verifiedEvent = auditWithChallenge(f.env(), pageId,
                    "identity.verified", challenge1);
            assertEnvelope(verifiedEvent, pageId, "identity.verified", "success");
            Map<String, Object> verifiedData = data(verifiedEvent);
            eq(identityId, intOf(verifiedData.get("identity_id")));
            eq(shadowUid, intOf(verifiedEvent.get("operator_uid")));
            eq(CHANNEL, verifiedEvent.get("channel"));

            Map<String, Object> start2 = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "identity-audit-2", CHANNEL, TENANT),
                    T0.plusSeconds(10));
            String handle2 = str(start2.get("handle"));
            int challenge2 = f.env().search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                    List.of(List.of("handle", "=", handle2))).get(0);
            Throwable mismatch = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle2,
                            assertion("other-subject", "Other Subject", TENANT,
                                    "nonce-challenge-3", T0.plusSeconds(11), SECRET),
                            T0.plusSeconds(11)));
            eq("identity verification failed", mismatch.getMessage());
            isTrue(auditCount(f.env(), pageId, "identity.rejected", "denied") >= 1,
                    "rejection must be audited on the page");
            Map<String, Object> rejectedEvent = auditWithChallenge(f.env(), pageId,
                    "identity.rejected", challenge2);
            assertEnvelope(rejectedEvent, pageId, "identity.rejected", "denied");
            eq("verification target mismatch", rejectedEvent.get("reason"));
            Map<String, Object> rejectedData = data(rejectedEvent);
            eq(identityId, intOf(rejectedData.get("identity_id")));
            eq(shadowUid, intOf(rejectedEvent.get("operator_uid")));
            eq(CHANNEL, rejectedEvent.get("channel"));

            assertNoSecretsInAudits(f.env(), pageId, List.of(SECRET, "nonce-resolve-1",
                    "nonce-challenge-2", "nonce-challenge-3", "subject-audit-1",
                    "other-subject", "signature"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }

    @Test("Given a published handoff page bound to an active external identity and its verification event; when the identity is revoked and page delivery and Page Session creation are attempted; then the page audit trail records identity rejection events without delivery or secrets")
    public void revokedIdentityRefusalIsAuditedOnThePage() throws Exception {
        Fixture f = setup();
        int externalUid = BddSupport.resUser(f.env(), "external.audit", "External Audit",
                f.companyUid(), List.of(f.groupUid()));
        int identityId = f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", "openid-audit-2",
                "operator_user_id", externalUid, "verification_method", "wechat_oauth",
                "verified_at", T0.toString(), "active", true));
        int pageId = publishedPage(f, "Identity rejection audit", externalUid, identityId,
                T0.plusSeconds(1));
        Map<String, Object> created = lastAudit(f.env(), pageId, "identity.verified",
                "success");
        assertEnvelope(created, pageId, "identity.verified", "success");
        Map<String, Object> createdData = data(created);
        eq(identityId, intOf(createdData.get("identity_id")));
        eq("chatbox", createdData.get("channel"));
        eq("wechat_oauth", createdData.get("verification_method"));
        eq(1L, auditCount(f.env(), pageId, "identity.verified", "success"));

        HandoffIdentityService.revokeIdentity(f.env(), identityId, T0.plusSeconds(5));
        Throwable delivery = throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), pageId, "chatbox",
                        List.of("url"), "identity-audit-delivery", T0.plusSeconds(6)));
        eq("handoff page is not available", delivery.getMessage());
        Throwable session = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.createSession(userEnv(f, externalUid), pageId,
                        "chatbox", identityId, T0.plusSeconds(7)));
        eq("handoff page is not available", session.getMessage());

        isTrue(auditCount(f.env(), pageId, "identity.rejected", "denied") >= 2,
                "identity refusal must be audited on the page");
        Map<String, Object> rejected = lastAudit(f.env(), pageId, "identity.rejected",
                "denied");
        assertEnvelope(rejected, pageId, "identity.rejected", "denied");
        isTrue(String.valueOf(rejected.get("reason")).contains("inactive"),
                String.valueOf(rejected.get("reason")));
        Map<String, Object> rejectedData = data(rejected);
        eq(identityId, intOf(rejectedData.get("identity_id")));
        eq("chatbox", rejected.get("channel"));
        eq(externalUid, intOf(rejected.get("operator_uid")));
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());
        assertNoSecretsInAudits(f.env(), pageId, List.of("identity-audit-delivery",
                "openid-audit-2"));
    }
}
