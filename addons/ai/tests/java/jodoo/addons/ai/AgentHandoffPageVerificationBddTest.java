package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffChannels;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffVerificationService;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_verification.feature. */
public class AgentHandoffPageVerificationBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]}},"
            + "\"additionalProperties\":false}";
    private static final String READ_GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"search\",\"read\"]}]}";
    private static final String SECRET_PROPERTY =
            "jodoo.ai.handoff.channel.signed_callback.secret";
    private static final String SECRET = "test-verification-secret-1";
    private static final String CHANNEL = "signed_callback";
    private static final String TENANT = "app-1";
    private static final Instant T0 = Instant.parse("2026-08-01T10:00:00Z");
    private static final String VERIFY_TOOLS = HandoffVerificationService.TOOL_START
            + ", " + HandoffVerificationService.TOOL_STATUS
            + ", " + HandoffVerificationService.TOOL_PRESENT
            + ", " + HandoffVerificationService.TOOL_RESUME
            + ", " + HandoffVerificationService.TOOL_ABORT;
    private static final List<String> CHALLENGE_FIELDS = List.of(
            "handle", "channel", "tenant", "target_kind", "target_model", "target_res_id",
            "target_subject", "target_display_name", "target_identity_id", "operator_user_id",
            "owner_session_id", "owner_run_id", "owner_objective_id", "creator_uid",
            "creator_role", "state", "presentation_json", "expires_at", "verified_at",
            "denied_at", "cancelled_at", "consumed_at", "verified_identity_id",
            "verified_operator_user_id");

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           int companyUid, int adminUid, int operatorUid, int otherUid,
                           int internalGroup, int limitedGroup, int agentUid, int profileId) {}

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
        int internalGroup = BddSupport.resGroup(env, "Internal User", null);
        int limitedGroup = BddSupport.resGroup(env, "External Limited", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(internalGroup));
        int operator = BddSupport.resUser(env, "operator", "Operator", company,
                List.of(internalGroup));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(internalGroup));
        env.create(AiDefs.AGENT, Map.of(
                "name", "verification_agent", "description", "Managed verification_agent",
                "message_kind", "task", "allowed_tools", VERIFY_TOOLS,
                "provider_name", "scripted", "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.verification_agent", "Verification Agent",
                company, List.of(internalGroup));
        for (String model : List.of("res.partner", "res.users", AiDefs.AGENT,
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX,
                AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, AiHandoffDefs.IDENTITY_AUDIT,
                AiHandoffDefs.VERIFICATION_CHALLENGE)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "internal " + model, "model_id", modelId(env, model),
                    "group_id", internalGroup, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent session read", "model_id", modelId(env, "ai.agent.session"),
                "group_id", internalGroup, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        int profile = env.create(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, Map.of(
                "name", "signed callback profile", "channel", CHANNEL, "tenant", TENANT,
                "group_ids", List.of(limitedGroup), "company_id", company, "active", true));
        return new Fixture(manager, memory, modules, env, company, admin, operator, other,
                internalGroup, limitedGroup, agent, profile);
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

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) return Integer.parseInt(s.trim());
        return 0;
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, agentUid), "verification challenge", 4, 5_000,
                "test", now, attrs).id();
    }

    private static Map<String, Object> startArgs(int sessionId, String key, String channel,
                                                 String tenant, String model, int resId) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("channel", channel);
        args.put("tenant", tenant);
        if (model != null) args.put("target_model", model);
        if (resId > 0) args.put("target_res_id", resId);
        return args;
    }

    private static Map<String, Object> handleArgs(int sessionId, String handle) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("handle", handle);
        return args;
    }

    private static Map<String, Object> mutationArgs(int sessionId, String key, String handle) {
        Map<String, Object> args = handleArgs(sessionId, handle);
        args.put("idempotency_key", key);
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

    private static List<Map<String, Object>> challenges(Env env) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of());
        return env.read(AiHandoffDefs.VERIFICATION_CHALLENGE, ids, CHALLENGE_FIELDS);
    }

    private static int challengeCount(Env env) throws Exception {
        return challenges(env).size();
    }

    private static Map<String, Object> challengeRow(Env env, String handle) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                List.of(List.of("handle", "=", handle)));
        eq(ids.size(), 1);
        return env.read(AiHandoffDefs.VERIFICATION_CHALLENGE, ids, CHALLENGE_FIELDS).get(0);
    }

    private static List<Map<String, Object>> identityAudits(Env env) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.IDENTITY_AUDIT, List.of());
        return env.read(AiHandoffDefs.IDENTITY_AUDIT, ids, List.of("event_type", "outcome",
                "data_json", "actor_uid", "operator_uid", "channel", "reason", "identity_id",
                "specversion", "source", "type", "subject", "event_time"));
    }

    private static long auditCount(Env env, String eventType, String outcome) throws Exception {
        long count = 0;
        for (Map<String, Object> row : identityAudits(env))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> lastAudit(Env env, String eventType, String outcome)
            throws Exception {
        Map<String, Object> last = null;
        for (Map<String, Object> row : identityAudits(env))
            if (eventType.equals(row.get("event_type"))
                    && (outcome == null || outcome.equals(row.get("outcome"))))
                last = row;
        isTrue(last != null, "missing audit event " + eventType + "/" + outcome);
        return last;
    }

    private static Map<String, Object> auditData(Map<String, Object> audit) {
        return Json.object(String.valueOf(audit.get("data_json")));
    }

    private static void assertNoSecrets(Object value) {
        String wire = Json.stringify(value);
        isFalse(wire.contains(SECRET), "response must not contain the channel secret");
        isFalse(wire.contains("signature"), "response must not contain a signature");
        isFalse(wire.contains("nonce"), "response must not contain a nonce");
        isFalse(wire.contains("assertion"), "response must not contain an assertion");
    }

    private static void assertNoSecretInAudits(Env env, List<String> secrets) throws Exception {
        for (Map<String, Object> row : identityAudits(env)) {
            String data = String.valueOf(row.get("data_json"));
            for (String secret : secrets)
                isFalse(data.contains(secret), "identity audit must not contain secret: " + secret);
        }
    }

    private static int createPage(Fixture f, String name, int operatorUid, Instant now)
            throws Exception {
        PageInput input = new PageInput(name, operatorUid, 0, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0,
                "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                        + "<body><h1>" + name + "</h1></body></html>", null, READ_GRANT,
                APPROVAL_CONTRACT, null);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), now.plusSeconds(1));
        return id;
    }

    @Test("Given the ai addon installed with a verification-capable agent session, a signed-callback channel with a configured secret and an external-operator profile bound to the channel and tenant; when an agent starts verification for an authorized business record and repeats the request with the same Idempotency-Key, and then attempts to supply a target subject, an operator or an identity, uses an unregistered or non-verifying channel, references a record without a channel address or acts from another session; then the challenge is bound to the channel address resolved by the system from the authorized record, the idempotent replay returns the same single-use handle and one challenge exists, start responses and audits contain no subject or secrets, every agent-selected target, channel, record and ownership failure fails closed and is audited, and the five verification tools are registered")
    public void systemResolvesTargetsAndRejectsAgentSelection() throws Exception {
        Fixture f = setup();
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            List<String> toolNames = f.env().reg.ai.tools().stream().map(t -> t.name()).toList();
            isTrue(toolNames.containsAll(List.of(HandoffVerificationService.TOOL_START,
                    HandoffVerificationService.TOOL_STATUS,
                    HandoffVerificationService.TOOL_PRESENT,
                    HandoffVerificationService.TOOL_RESUME,
                    HandoffVerificationService.TOOL_ABORT)), "verification tools registered");

            int sessionId = session(f, f.agentUid(), "verification_agent", 0, T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());
            int partnerId = f.env().create("res.partner",
                    Map.of("name", "Bound Partner", "email", "bound@example.com"));
            Map<String, Object> start = startArgs(sessionId, "start-key-1", CHANNEL, TENANT,
                    "res.partner", partnerId);
            Map<String, Object> first = HandoffVerificationService.start(agentEnv, start, T0);
            String handle = str(first.get("handle"));
            isTrue(handle != null && handle.startsWith("vc_"), "handle returned");
            eq("pending", first.get("state"));
            eq(CHANNEL, first.get("channel"));
            eq(T0.plusSeconds(HandoffVerificationService.CHALLENGE_TTL_SECONDS).toString(),
                    first.get("expires_at"));
            isFalse(Json.stringify(first).contains("bound@example.com"),
                    "start response must not reveal the target address");
            assertNoSecrets(first);

            Map<String, Object> replay = HandoffVerificationService.start(agentEnv, start,
                    T0.plusSeconds(1));
            eq(handle, replay.get("handle"));
            eq(challengeCount(f.env()), 1);
            Map<String, Object> row = challengeRow(f.env(), handle);
            eq("record", row.get("target_kind"));
            eq("res.partner", row.get("target_model"));
            eq(partnerId, intOf(row.get("target_res_id")));
            eq("bound@example.com", row.get("target_subject"));
            eq("Bound Partner", row.get("target_display_name"));
            eq(sessionId, intOf(row.get("owner_session_id")));
            eq(f.agentUid(), intOf(row.get("creator_uid")));
            eq("verification_agent", row.get("creator_role"));
            isTrue(auditCount(f.env(), "verification.target_resolved", "success") >= 1,
                    "target resolution audited");
            isTrue(auditCount(f.env(), "verification.challenge_started", "success") >= 1,
                    "challenge start audited");
            Map<String, Object> started = lastAudit(f.env(), "verification.challenge_started",
                    "success");
            Map<String, Object> startedData = auditData(started);
            eq(handle, startedData.get("handle"));
            eq(sessionId, intOf(startedData.get("owner_session_id")));
            eq(partnerId, intOf(startedData.get("target_res_id")));
            eq("record", startedData.get("target_kind"));
            eq(CHANNEL, started.get("channel"));

            for (String field : List.of("target_subject", "operator_user_id",
                    "target_identity_id")) {
                Map<String, Object> bad = startArgs(sessionId, "bad-" + field, CHANNEL, TENANT,
                        "res.partner", partnerId);
                bad.put(field, "target_subject".equals(field) ? "attacker@example.com" : 99);
                int before = challengeCount(f.env());
                Throwable denied = throwsOf(IllegalArgumentException.class,
                        () -> HandoffVerificationService.start(agentEnv, bad, T0));
                eq("handoff page operation is not permitted", denied.getMessage());
                eq(challengeCount(f.env()), before);
                Map<String, Object> rejected = lastAudit(f.env(), "verification.rejected",
                        "denied");
                eq("agent target selection denied", rejected.get("reason"));
            }

            int before = challengeCount(f.env());
            throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.start(agentEnv,
                            startArgs(sessionId, "bad-channel", "carrier_pigeon", TENANT,
                                    "res.partner", partnerId), T0));
            Throwable noCapability = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.start(agentEnv,
                            startArgs(sessionId, "bad-cap", "chatbox", TENANT, "res.partner",
                                    partnerId), T0));
            eq("verification channel is not available", noCapability.getMessage());
            int noEmail = f.env().create("res.partner", Map.of("name", "No Email"));
            throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.start(agentEnv,
                            startArgs(sessionId, "bad-record", CHANNEL, TENANT, "res.partner",
                                    noEmail), T0));
            eq(challengeCount(f.env()), before);
            isTrue(auditCount(f.env(), "verification.rejected", "denied") >= 5,
                    "rejections audited");

            int otherSession = session(f, f.agentUid(), "verification_agent", 0, T0.toEpochMilli());
            Throwable mismatch = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.status(agentEnv,
                            handleArgs(otherSession, handle), T0));
            eq("handoff page operation is not permitted", mismatch.getMessage());
            eq("verification challenge owner mismatch",
                    lastAudit(f.env(), "verification.rejected", "denied").get("reason"));
            assertNoSecretInAudits(f.env(), List.of(SECRET, "bound@example.com",
                    "attacker@example.com"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }

    @Test("Given a target-bound verification challenge for a signed-callback partner address and an external-operator profile; when a valid signed assertion arrives for another subject, then for the bound subject, and later replayed, expired, tampered and aborted assertions are presented; then the mismatched challenge is denied without creating any identity or operator principal, the bound assertion verifies exactly one external identity and shadow principal for the bound subject only, the agent observes only non-secret state and the verified principal reference, resuming consumes the handle and replaying it is rejected, expired, tampered and aborted challenges fail closed with audit, and no verification secret or assertion appears in responses or audits")
    public void verificationBindsOnlyTheResolvedTargetAndRejectsMismatches() throws Exception {
        Fixture f = setup();
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            int sessionId = session(f, f.agentUid(), "verification_agent", 0, T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());
            int partnerId = f.env().create("res.partner",
                    Map.of("name", "Bound Partner", "email", "bound@example.com"));
            int usersBefore = f.env().search("res.users", List.of()).size();

            String handle1 = str(HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "bind-1", CHANNEL, TENANT, "res.partner", partnerId),
                    T0).get("handle"));
            Throwable mismatch = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle1,
                            assertion("attacker@example.com", "Attacker", TENANT, "nonce-v-a1",
                                    T0.plusSeconds(5), SECRET), T0.plusSeconds(5)));
            eq("identity verification failed", mismatch.getMessage());
            eq("denied", challengeRow(f.env(), handle1).get("state"));
            isTrue(auditCount(f.env(), "verification.mismatch", "denied") >= 1,
                    "mismatch audited");
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 0);
            eq(f.env().search("res.users", List.of()).size(), usersBefore);

            String handle2 = str(HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "bind-2", CHANNEL, TENANT, "res.partner", partnerId),
                    T0.plusSeconds(10)).get("handle"));
            Map<String, Object> verified = HandoffVerificationService.verifyChallenge(f.env(),
                    handle2, assertion("bound@example.com", "Bound Person", TENANT, "nonce-v-b1",
                            T0.plusSeconds(15), SECRET), T0.plusSeconds(15));
            eq("verified", verified.get("state"));
            int operatorUid = intOf(verified.get("operator_user_id"));
            int identityId = intOf(verified.get("identity_id"));
            isTrue(operatorUid > 0 && identityId > 0, "verified binding returned");
            eq("Bound Person", verified.get("display_name"));
            eq(CHANNEL, verified.get("channel"));
            isFalse(Json.stringify(verified).contains("bound@example.com"),
                    "status must not reveal the channel subject");
            assertNoSecrets(verified);
            Map<String, Object> verifiedRow = challengeRow(f.env(), handle2);
            eq("verified", verifiedRow.get("state"));
            eq(operatorUid, intOf(verifiedRow.get("verified_operator_user_id")));
            eq(identityId, intOf(verifiedRow.get("verified_identity_id")));
            isTrue(verifiedRow.get("verified_at") != null, "verified_at recorded");
            List<Integer> identities = f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(List.of("channel", "=", CHANNEL), List.of("tenant", "=", TENANT),
                            List.of("subject", "=", "bound@example.com")));
            eq(identities.size(), 1);
            eq(identityId, identities.get(0));
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 1);
            eq(f.env().search("res.users", List.of()).size(), usersBefore + 1);
            Map<String, Object> shadow = f.env().read("res.users", List.of(operatorUid),
                    List.of("login", "password", "active", "company_id", "group_ids")).get(0);
            isTrue(String.valueOf(shadow.get("login")).startsWith("external."),
                    "shadow login prefix");
            Object password = shadow.get("password");
            isTrue(password == null || String.valueOf(password).isBlank(),
                    "shadow principal has no password");
            eq(Boolean.TRUE, shadow.get("active"));
            eq(f.companyUid(), intOf(shadow.get("company_id")));
            List<Integer> shadowGroups = jodoo.core.expr.Values.idsOf(shadow.get("group_ids"));
            eq(shadowGroups, List.of(f.limitedGroup()));
            isTrue(auditCount(f.env(), "verification.verified", "success") >= 1,
                    "verification success audited");
            Map<String, Object> verifiedAudit = lastAudit(f.env(), "verification.verified",
                    "success");
            Map<String, Object> verifiedData = auditData(verifiedAudit);
            eq(identityId, intOf(verifiedData.get("identity_id")));
            eq(operatorUid, intOf(verifiedData.get("operator_user_id")));
            eq("signed_callback", verifiedData.get("verification_method"));
            eq("record", verifiedData.get("target_kind"));

            Map<String, Object> status = HandoffVerificationService.status(agentEnv,
                    handleArgs(sessionId, handle2), T0.plusSeconds(16));
            eq(handle2, status.get("handle"));
            eq("verified", status.get("state"));
            eq(operatorUid, intOf(status.get("operator_user_id")));
            eq(identityId, intOf(status.get("identity_id")));
            eq("Bound Person", status.get("display_name"));
            assertNoSecrets(status);
            isTrue(auditCount(f.env(), "verification.observed", "success") >= 1,
                    "observation audited");

            Map<String, Object> resumed = HandoffVerificationService.resume(agentEnv,
                    mutationArgs(sessionId, "resume-1", handle2), T0.plusSeconds(17));
            eq("verified", resumed.get("state"));
            eq(operatorUid, intOf(resumed.get("operator_user_id")));
            eq(identityId, intOf(resumed.get("identity_id")));
            isTrue(auditCount(f.env(), "verification.resumed", "success") >= 1,
                    "resume audited");
            Throwable replayedStatus = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.status(agentEnv,
                            handleArgs(sessionId, handle2), T0.plusSeconds(18)));
            eq("verification challenge is not available", replayedStatus.getMessage());
            eq("verification handle was already consumed",
                    lastAudit(f.env(), "verification.rejected", "denied").get("reason"));
            Throwable replayedResume = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.resume(agentEnv,
                            mutationArgs(sessionId, "resume-2", handle2), T0.plusSeconds(18)));
            eq("verification challenge is not available", replayedResume.getMessage());
            Throwable replayedVerify = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle2,
                            assertion("bound@example.com", "Bound Person", TENANT, "nonce-v-b2",
                                    T0.plusSeconds(18), SECRET), T0.plusSeconds(18)));
            eq("identity verification failed", replayedVerify.getMessage());
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 1);

            Instant expiredStart = T0.plusSeconds(1000);
            String handle3 = str(HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "bind-3", CHANNEL, TENANT, "res.partner", partnerId),
                    expiredStart).get("handle"));
            Instant expiredNow = expiredStart.plusSeconds(
                    HandoffVerificationService.CHALLENGE_TTL_SECONDS + 1);
            Throwable expired = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle3,
                            assertion("bound@example.com", "Bound Person", TENANT, "nonce-v-b3",
                                    expiredNow, SECRET), expiredNow));
            eq("identity verification failed", expired.getMessage());
            eq("expired", challengeRow(f.env(), handle3).get("state"));
            isTrue(auditCount(f.env(), "verification.expired", "denied") >= 1,
                    "expiry audited");

            Instant tamperedStart = T0.plusSeconds(2000);
            String handle4 = str(HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "bind-4", CHANNEL, TENANT, "res.partner", partnerId),
                    tamperedStart).get("handle"));
            Map<String, Object> tampered = assertion("bound@example.com", "Bound Person", TENANT,
                    "nonce-v-b4", tamperedStart.plusSeconds(5), SECRET);
            tampered.put("subject", "attacker@example.com");
            Throwable badSig = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle4, tampered,
                            tamperedStart.plusSeconds(5)));
            eq("identity verification failed", badSig.getMessage());
            eq("denied", challengeRow(f.env(), handle4).get("state"));
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 1);

            Instant abortStart = T0.plusSeconds(3000);
            String handle5 = str(HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "bind-5", CHANNEL, TENANT, "res.partner", partnerId),
                    abortStart).get("handle"));
            Map<String, Object> abortArgs = mutationArgs(sessionId, "abort-1", handle5);
            abortArgs.put("reason", "target cancelled");
            Map<String, Object> aborted = HandoffVerificationService.abort(agentEnv, abortArgs,
                    abortStart.plusSeconds(2));
            eq("cancelled", aborted.get("state"));
            isTrue(auditCount(f.env(), "verification.cancelled", "success") >= 1,
                    "cancellation audited");
            Throwable afterAbort = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.verifyChallenge(f.env(), handle5,
                            assertion("bound@example.com", "Bound Person", TENANT, "nonce-v-b5",
                                    abortStart.plusSeconds(5), SECRET),
                            abortStart.plusSeconds(5)));
            eq("identity verification failed", afterAbort.getMessage());
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 1);
            eq(f.env().search("res.users", List.of()).size(), usersBefore + 1);

            for (Map<String, Object> audit : identityAudits(f.env())) {
                eq("1.0", audit.get("specversion"));
                eq("jodoo/addons/ai/identity", audit.get("source"));
            }
            assertNoSecretInAudits(f.env(), List.of(SECRET, "nonce-v-b1", "nonce-v-a1",
                    "signature", "bound@example.com", "attacker@example.com"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }

    @Test("Given a verified human interaction target and a paused owning agent session with a configured signed-callback channel; when the agent starts verification for the interaction target, presents the prompt, observes status, aborts a challenge, verifies another challenge and resumes the paused session, and a page write tries to rebind the operator or an inactive operator accesses the page; then presentation, status, abort and resume return only non-secret fields and are audited, resuming verified interaction verification resumes the paused session and binds the existing operator without creating a shadow principal, the page operator binding cannot be changed and inactive operator access is denied and audited")
    public void agentParticipationResumesSessionAndBindingStaysImmutable() throws Exception {
        Fixture f = setup();
        System.setProperty(SECRET_PROPERTY, SECRET);
        try {
            int sessionId = session(f, f.agentUid(), "verification_agent", f.operatorUid(),
                    T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());
            Map<String, Object> first = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "interact-1", CHANNEL, TENANT, null, 0), T0);
            String handle1 = str(first.get("handle"));
            eq("pending", first.get("state"));
            Map<String, Object> row1 = challengeRow(f.env(), handle1);
            eq("interaction", row1.get("target_kind"));
            eq("operator", row1.get("target_subject"));
            eq(f.operatorUid(), intOf(row1.get("operator_user_id")));
            isNull(row1.get("target_identity_id"));
            Map<String, Object> resolved = auditData(lastAudit(f.env(),
                    "verification.target_resolved", "success"));
            eq("interaction", resolved.get("target_kind"));
            eq(f.operatorUid(), intOf(resolved.get("operator_user_id")));

            Map<String, Object> presented = HandoffVerificationService.present(agentEnv,
                    handleArgs(sessionId, handle1), T0.plusSeconds(1));
            eq("pending", presented.get("state"));
            isTrue(presented.get("presentation") instanceof Map<?, ?>,
                    "presentation returned");
            Map<?, ?> presentation = (Map<?, ?>) presented.get("presentation");
            eq("signed_callback", presentation.get("method"));
            eq("Sign the verification challenge for the bound target", presentation.get("prompt"));
            isFalse(Json.stringify(presented).contains("operator"), "no target subject leak");
            assertNoSecrets(presented);
            isTrue(auditCount(f.env(), "verification.presented", "success") >= 1,
                    "presentation audited");

            Map<String, Object> observed = HandoffVerificationService.status(agentEnv,
                    handleArgs(sessionId, handle1), T0.plusSeconds(2));
            eq("pending", observed.get("state"));
            isTrue(auditCount(f.env(), "verification.observed", "success") >= 1,
                    "observation audited");

            Map<String, Object> abortArgs = mutationArgs(sessionId, "abort-interact", handle1);
            abortArgs.put("reason", "no longer needed");
            Map<String, Object> aborted = HandoffVerificationService.abort(agentEnv, abortArgs,
                    T0.plusSeconds(3));
            eq("cancelled", aborted.get("state"));
            Throwable presentAborted = throwsOf(IllegalArgumentException.class,
                    () -> HandoffVerificationService.present(agentEnv,
                            handleArgs(sessionId, handle1), T0.plusSeconds(4)));
            eq("verification challenge is not active", presentAborted.getMessage());
            isTrue(auditCount(f.env(), "verification.cancelled", "success") >= 1,
                    "cancellation audited");

            AgentSessionService sessions = new AgentSessionService(
                    (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
            sessions.pause(f.env(), sessionId, "awaiting identity verification");
            Map<String, Object> second = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "interact-2", CHANNEL, TENANT, null, 0),
                    T0.plusSeconds(10));
            String handle2 = str(second.get("handle"));
            Map<String, Object> verified = HandoffVerificationService.verifyChallenge(f.env(),
                    handle2, assertion("operator", "Operator", TENANT, "nonce-v-i1",
                            T0.plusSeconds(15), SECRET), T0.plusSeconds(15));
            eq("verified", verified.get("state"));
            eq(f.operatorUid(), intOf(verified.get("operator_user_id")));
            isNull(verified.get("identity_id"));
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(), 0);
            Map<String, Object> verifiedRow = challengeRow(f.env(), handle2);
            eq(f.operatorUid(), intOf(verifiedRow.get("verified_operator_user_id")));
            isNull(verifiedRow.get("verified_identity_id"));
            isTrue(auditCount(f.env(), "verification.verified", "success") >= 1,
                    "interaction verification audited");

            Map<String, Object> resumed = HandoffVerificationService.resume(agentEnv,
                    mutationArgs(sessionId, "resume-interact", handle2), T0.plusSeconds(16));
            eq("verified", resumed.get("state"));
            eq(f.operatorUid(), intOf(resumed.get("operator_user_id")));
            eq(Boolean.TRUE, resumed.get("session_resumed"));
            eq("running", f.env().read(AgentDefs.SESSION, List.of(sessionId),
                    List.of("state")).get(0).get("state"));
            Map<String, Object> resumeAudit = auditData(lastAudit(f.env(),
                    "verification.resumed", "success"));
            eq(Boolean.TRUE, resumeAudit.get("session_resumed"));
            assertNoSecrets(resumed);
            isFalse(Json.stringify(resumed).contains("target_subject"),
                    "resume response must not expose the target subject");

            int pageId = createPage(f, "Bound page", f.operatorUid(), T0.plusSeconds(20));
            Throwable rebind = throwsOf(IllegalArgumentException.class,
                    () -> f.env().invoke(AiHandoffDefs.PAGE, List.of(pageId), "write",
                            List.of(pageId), Map.of("operator_user_id", f.otherUid())));
            isTrue(rebind.getMessage().contains("handoff pages are updated"),
                    "page write rejected");
            eq(f.operatorUid(), intOf(f.env().read(AiHandoffDefs.PAGE, List.of(pageId),
                    List.of("operator_user_id")).get(0).get("operator_user_id")));

            f.env().write("res.users", List.of(f.operatorUid()), Map.of("active", false));
            long deniedBefore = f.env().search(AiHandoffDefs.AUDIT, List.of(
                    List.of("page_id", "=", pageId), List.of("event_type", "=", "access.denied")))
                    .size();
            Throwable inactive = throwsOf(IllegalArgumentException.class,
                    () -> HandoffPageService.receipt(f.env(), pageId, T0.plusSeconds(25)));
            eq("handoff page is not available", inactive.getMessage());
            long deniedAfter = f.env().search(AiHandoffDefs.AUDIT, List.of(
                    List.of("page_id", "=", pageId), List.of("event_type", "=", "access.denied")))
                    .size();
            isTrue(deniedAfter > deniedBefore, "inactive operator denial audited");
            Map<String, Object> deniedAudit = f.env().read(AiHandoffDefs.AUDIT,
                    List.of(f.env().search(AiHandoffDefs.AUDIT, List.of(
                            List.of("page_id", "=", pageId),
                            List.of("event_type", "=", "access.denied"))).get(0)),
                    List.of("reason")).get(0);
            eq("operator binding is unavailable", deniedAudit.get("reason"));
            assertNoSecretInAudits(f.env(), List.of(SECRET, "nonce-v-i1", "signature"));
        } finally {
            System.clearProperty(SECRET_PROPERTY);
        }
    }
}
