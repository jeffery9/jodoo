package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffPageSessionService.SessionGrant;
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
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_session.feature. */
public class AgentHandoffPageSessionBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";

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
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION,
                AiHandoffDefs.EXCHANGE)) {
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

    private static int identity(Fixture f, String subject, Instant t0) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "wechat", "tenant", "app-1", "subject", subject,
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", t0.toString(), "active", true));
    }

    private static int publishedPage(Fixture f, String name, int identityId, Instant t0,
                                     String expiresAt) throws Exception {
        PageInput input = new PageInput(name, f.operatorUid(), identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("SESSION-MARKER"), null, GRANT,
                APPROVAL_CONTRACT, expiresAt);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), t0);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), t0.plusSeconds(1));
        return id;
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "channel"));
    }

    private static long auditCount(Env env, int pageId, String eventType, String outcome) {
        long count = 0;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static void assertNoSecretsInAudits(Env env, int pageId, List<String> secrets) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            isFalse(data.contains("SESSION-MARKER"), data);
            for (String secret : secrets)
                isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
        }
    }

    private static Map<String, Object> validate(Fixture f, int pageId, SessionGrant grant,
                                                boolean stateChanging, Instant now) throws Exception {
        return HandoffPageSessionService.validateSession(f.env(), pageId, grant.sessionToken(),
                grant.csrfToken(), stateChanging, "https://handoff.example",
                "https://handoff.example", "same-origin", now);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    @Test("Given a published handoff page bound to an internal operator and a verified external identity; when the channel issues a one-time exchange code and redeems it for a Page Session; then the exchange code and session and CSRF tokens are stored only as hashes and audited without secrets, and the exchange code is single-use and creates a session bound to the page, operator, identity and channel")
    public void exchangeIssuanceAndRedemptionEstablishHashedSession() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-06-01T00:00:00Z");
        int identityId = identity(f, "openid-session-1", t0);
        int pageId = publishedPage(f, "Session", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        String code = HandoffPageSessionService.issueExchange(f.env(), pageId, "wechat",
                identityId, now);
        isTrue(code != null && code.length() >= 32, "exchange code must be opaque: " + code);
        List<Integer> exchangeIds = f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", pageId)));
        eq(1, exchangeIds.size());
        Map<String, Object> exchange = f.env().read(AiHandoffDefs.EXCHANGE, exchangeIds,
                List.of("code_hash", "state", "expires_at", "operator_user_id",
                        "operator_identity_id", "channel", "consumed_at")).get(0);
        isTrue(String.valueOf(exchange.get("code_hash")).matches("[0-9a-f]{64}"),
                "exchange code must be stored as a SHA-256 hex hash");
        isFalse(code.equals(exchange.get("code_hash")), "plaintext code must not be stored");
        eq("active", exchange.get("state"));
        eq("wechat", exchange.get("channel"));
        eq(f.operatorUid(), intOf(exchange.get("operator_user_id")));
        eq(identityId, intOf(exchange.get("operator_identity_id")));
        eq(now.plus(HandoffPageSessionService.MAX_EXCHANGE_TTL).toString(),
                exchange.get("expires_at"));
        eq(1L, auditCount(f.env(), pageId, "exchange.issued", "success"));

        Instant redeemAt = now.plusSeconds(5);
        SessionGrant grant = HandoffPageSessionService.redeemExchange(f.env(), pageId, code,
                redeemAt);
        isTrue(grant.sessionId() > 0, "session id");
        eq(pageId, grant.pageId());
        eq("wechat", grant.channel());
        isTrue(grant.sessionToken().length() >= 32, "session token entropy");
        isTrue(grant.csrfToken().length() >= 32, "csrf token entropy");
        isFalse(grant.sessionToken().equals(grant.csrfToken()), "tokens must differ");
        eq(redeemAt.plus(HandoffPageSessionService.SESSION_TTL), grant.expiresAt());
        eq(redeemAt.plus(HandoffPageSessionService.IDLE_TIMEOUT), grant.idleExpiresAt());

        Map<String, Object> session = f.env().read(AiHandoffDefs.SESSION,
                List.of(grant.sessionId()), List.of("session_hash", "csrf_hash", "state",
                        "operator_user_id", "operator_identity_id", "channel", "page_id",
                        "expires_at", "idle_expires_at", "last_seen_at")).get(0);
        isTrue(String.valueOf(session.get("session_hash")).matches("[0-9a-f]{64}"),
                "session token must be stored as a hash");
        isTrue(String.valueOf(session.get("csrf_hash")).matches("[0-9a-f]{64}"),
                "csrf token must be stored as a hash");
        isFalse(grant.sessionToken().equals(session.get("session_hash")));
        isFalse(grant.csrfToken().equals(session.get("csrf_hash")));
        eq("active", session.get("state"));
        eq(f.operatorUid(), intOf(session.get("operator_user_id")));
        eq(identityId, intOf(session.get("operator_identity_id")));
        eq(pageId, intOf(session.get("page_id")));

        Map<String, Object> consumed = f.env().read(AiHandoffDefs.EXCHANGE, exchangeIds,
                List.of("state", "consumed_at")).get(0);
        eq("consumed", consumed.get("state"));
        eq(redeemAt.toString(), consumed.get("consumed_at"));
        eq(1L, auditCount(f.env(), pageId, "exchange.redeemed", "success"));
        eq(1L, auditCount(f.env(), pageId, "session.created", "success"));

        Throwable replay = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), pageId, code,
                        redeemAt.plusSeconds(1)));
        eq("handoff page is not available", replay.getMessage());
        eq(1L, auditCount(f.env(), pageId, "access.denied", "denied"));

        Map<String, Object> validated = validate(f, pageId, grant, true, redeemAt.plusSeconds(10));
        eq(pageId, intOf(validated.get("page_id")));
        eq(grant.sessionId(), intOf(validated.get("session_id")));
        eq("published", validated.get("state"));
        eq("wechat", validated.get("channel"));
        eq(f.operatorUid(), intOf(validated.get("operator_user_id")));

        SessionGrant direct = HandoffPageSessionService.createSession(f.env(), pageId, "wechat",
                identityId, redeemAt.plusSeconds(20));
        isTrue(direct.sessionId() > grant.sessionId(), "adapter-created session");
        eq(2L, auditCount(f.env(), pageId, "session.created", "success"));
        validate(f, pageId, direct, false, redeemAt.plusSeconds(21));

        assertNoSecretsInAudits(f.env(), pageId, List.of(code, grant.sessionToken(),
                grant.csrfToken(), direct.sessionToken(), direct.csrfToken()));
    }

    @Test("Given a published page with an active Page Session and a verified external identity; when exchange codes are replayed, expired, cross-page, blank or used after the identity is revoked, and session validation uses wrong tokens, wrong CSRF, wrong Origin, wrong Sec-Fetch-Site or expired idle and page deadlines; then every attempt fails with an operator-safe denial and is audited without secrets, and expired sessions and exchange codes are marked expired")
    public void hostileExchangeAndSessionAttemptsDeniedAndAudited() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-06-02T00:00:00Z");
        int identityId = identity(f, "openid-session-2", t0);
        int pageId = publishedPage(f, "Hostile session", identityId, t0, null);
        int otherPage = publishedPage(f, "Other session", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        SessionGrant grant = HandoffPageSessionService.createSession(f.env(), pageId, "wechat",
                identityId, now);

        Throwable blank = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), pageId, "  ",
                        now.plusSeconds(1)));
        eq("handoff page is not available", blank.getMessage());
        Throwable nullCode = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), pageId, null,
                        now.plusSeconds(1)));
        eq("handoff page is not available", nullCode.getMessage());

        String crossCode = HandoffPageSessionService.issueExchange(f.env(), pageId, "wechat",
                identityId, now.plusSeconds(2));
        int crossId = f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", pageId))).get(0);
        Throwable crossPage = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), otherPage, crossCode,
                        now.plusSeconds(3)));
        eq("handoff page is not available", crossPage.getMessage());
        eq("active", f.env().read(AiHandoffDefs.EXCHANGE, crossId, "state"));

        String expiringCode = HandoffPageSessionService.issueExchange(f.env(), pageId, "wechat",
                identityId, now.plusSeconds(4));
        int expiringId = 0;
        for (int id : f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", pageId))))
            if (id != crossId) expiringId = id;
        isTrue(expiringId > 0, "expiring exchange id");
        Throwable expiredCode = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), pageId, expiringCode,
                        now.plusSeconds(4).plus(HandoffPageSessionService.MAX_EXCHANGE_TTL)
                                .plusSeconds(1)));
        eq("handoff page is not available", expiredCode.getMessage());
        eq("expired", f.env().read(AiHandoffDefs.EXCHANGE, expiringId, "state"));

        Throwable wrongToken = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId, "not-a-token",
                        grant.csrfToken(), true, "https://handoff.example",
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", wrongToken.getMessage());
        Throwable wrongPage = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), otherPage,
                        grant.sessionToken(), grant.csrfToken(), true, "https://handoff.example",
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", wrongPage.getMessage());
        Throwable wrongCsrf = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), "bad-csrf", true, "https://handoff.example",
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", wrongCsrf.getMessage());
        Throwable missingCsrf = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), null, true, "https://handoff.example",
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", missingCsrf.getMessage());
        Throwable wrongOrigin = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), grant.csrfToken(), true, "https://evil.example",
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", wrongOrigin.getMessage());
        Throwable missingOrigin = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), grant.csrfToken(), true, null,
                        "https://handoff.example", "same-origin", now.plusSeconds(10)));
        eq("handoff page is not available", missingOrigin.getMessage());
        Throwable crossSite = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), grant.csrfToken(), true, "https://handoff.example",
                        "https://handoff.example", "cross-site", now.plusSeconds(10)));
        eq("handoff page is not available", crossSite.getMessage());
        Throwable missingSite = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), grant.csrfToken(), true, "https://handoff.example",
                        "https://handoff.example", null, now.plusSeconds(10)));
        eq("handoff page is not available", missingSite.getMessage());

        Map<String, Object> readOnly = HandoffPageSessionService.validateSession(f.env(), pageId,
                grant.sessionToken(), null, false, null, null, null, now.plusSeconds(11));
        eq("published", readOnly.get("state"));

        int identity2 = identity(f, "openid-session-revoked", t0);
        int revokedIdentityPage = publishedPage(f, "Revoked identity", identity2, t0, null);
        String identityCode = HandoffPageSessionService.issueExchange(f.env(), revokedIdentityPage,
                "wechat", identity2, now.plusSeconds(12));
        SessionGrant identityGrant = HandoffPageSessionService.createSession(f.env(),
                revokedIdentityPage, "wechat", identity2, now.plusSeconds(12));
        f.env().write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identity2),
                Map.of("active", false));
        Throwable revokedIssue = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.issueExchange(f.env(), revokedIdentityPage,
                        "wechat", identity2, now.plusSeconds(13)));
        eq("handoff page is not available", revokedIssue.getMessage());
        Throwable revokedRedeem = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), revokedIdentityPage,
                        identityCode, now.plusSeconds(13)));
        eq("handoff page is not available", revokedRedeem.getMessage());
        Throwable revokedValidate = throwsOf(IllegalArgumentException.class,
                () -> validate(f, revokedIdentityPage, identityGrant, false, now.plusSeconds(14)));
        eq("handoff page is not available", revokedValidate.getMessage());

        int idlePage = publishedPage(f, "Idle", identityId, t0, null);
        SessionGrant idleGrant = HandoffPageSessionService.createSession(f.env(), idlePage,
                "wechat", identityId, now);
        Instant idleDeadline = now.plus(HandoffPageSessionService.IDLE_TIMEOUT);
        Throwable idle = throwsOf(IllegalArgumentException.class,
                () -> validate(f, idlePage, idleGrant, false, idleDeadline));
        eq("handoff page is not available", idle.getMessage());
        eq("expired", f.env().read(AiHandoffDefs.SESSION, idleGrant.sessionId(), "state"));

        int cappedPage = publishedPage(f, "Capped", identityId, t0, t0.plusSeconds(300).toString());
        SessionGrant cappedGrant = HandoffPageSessionService.createSession(f.env(), cappedPage,
                "wechat", identityId, now);
        eq(t0.plusSeconds(300), cappedGrant.expiresAt());
        Throwable pageExpired = throwsOf(IllegalArgumentException.class,
                () -> validate(f, cappedPage, cappedGrant, true, t0.plusSeconds(301)));
        eq("handoff page is not available", pageExpired.getMessage());
        eq("expired", f.env().read(AiHandoffDefs.SESSION, cappedGrant.sessionId(), "state"));

        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= 10,
                "hostile session attempts must be audited");
        isTrue(auditCount(f.env(), revokedIdentityPage, "access.denied", "denied") >= 3,
                "revoked identity attempts must be audited");
        assertNoSecretsInAudits(f.env(), pageId, List.of(crossCode, expiringCode,
                grant.sessionToken(), grant.csrfToken()));
        assertNoSecretsInAudits(f.env(), revokedIdentityPage, List.of(identityCode,
                identityGrant.sessionToken(), identityGrant.csrfToken()));
    }

    @Test("Given a published page with an active Page Session and an outstanding exchange code; when the session rotates, is revoked by a non-operator and the operator, the page completes and later pages are revoked or expired; then rotation revokes the previous session and issues new tokens, only the operator or system revokes a session, completion revokes exchange codes but keeps read-only session validation, and page revocation or expiry revokes sessions and exchange codes")
    public void rotationRevocationCompletionAndWithdrawalInvalidateCredentials() throws Exception {
        Fixture f = setup();
        Instant t0 = Instant.parse("2026-06-03T00:00:00Z");
        int identityId = identity(f, "openid-session-3", t0);
        int pageId = publishedPage(f, "Rotate", identityId, t0, null);
        Instant now = t0.plusSeconds(2);

        SessionGrant first = HandoffPageSessionService.createSession(f.env(), pageId, "wechat",
                identityId, now);
        SessionGrant rotated = HandoffPageSessionService.rotateSession(f.env(), pageId,
                first.sessionToken(), first.csrfToken(), "https://handoff.example",
                "https://handoff.example", "same-origin", now.plusSeconds(10));
        isTrue(rotated.sessionId() > first.sessionId(), "rotated session id");
        isFalse(rotated.sessionToken().equals(first.sessionToken()), "new session token");
        isFalse(rotated.csrfToken().equals(first.csrfToken()), "new csrf token");
        eq(first.sessionId(), intOf(f.env().read(AiHandoffDefs.SESSION,
                List.of(rotated.sessionId()), List.of("rotated_from_id")).get(0)
                .get("rotated_from_id")));
        eq("revoked", f.env().read(AiHandoffDefs.SESSION, first.sessionId(), "state"));
        eq("rotated", f.env().read(AiHandoffDefs.SESSION, first.sessionId(), "revoke_reason"));
        Throwable oldToken = throwsOf(IllegalArgumentException.class,
                () -> validate(f, pageId, first, false, now.plusSeconds(11)));
        eq("handoff page is not available", oldToken.getMessage());
        eq(1L, auditCount(f.env(), pageId, "session.rotated", "success"));
        validate(f, pageId, rotated, true, now.plusSeconds(12));

        Env other = otherEnv(f);
        Throwable otherRevoke = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.revokeSession(other, pageId, rotated.sessionId(),
                        "no", now.plusSeconds(13)));
        eq("handoff page is not available", otherRevoke.getMessage());
        Throwable wrongPageRevoke = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.revokeSession(f.env(), pageId + 999,
                        rotated.sessionId(), "no", now.plusSeconds(13)));
        eq("handoff page is not available", wrongPageRevoke.getMessage());
        isTrue(HandoffPageSessionService.revokeSession(f.env(), pageId, rotated.sessionId(),
                "operator signed out", now.plusSeconds(14)), "operator must revoke own session");
        eq("revoked", f.env().read(AiHandoffDefs.SESSION, rotated.sessionId(), "state"));
        eq("operator signed out", f.env().read(AiHandoffDefs.SESSION,
                rotated.sessionId(), "revoke_reason"));
        isFalse(HandoffPageSessionService.revokeSession(f.env(), pageId, rotated.sessionId(),
                "again", now.plusSeconds(15)), "already revoked session");
        Throwable revokedToken = throwsOf(IllegalArgumentException.class,
                () -> validate(f, pageId, rotated, false, now.plusSeconds(16)));
        eq("handoff page is not available", revokedToken.getMessage());

        int completePage = publishedPage(f, "Complete", identityId, t0, null);
        SessionGrant completeGrant = HandoffPageSessionService.createSession(f.env(),
                completePage, "wechat", identityId, now);
        String completeCode = HandoffPageSessionService.issueExchange(f.env(), completePage,
                "wechat", identityId, now.plusSeconds(1));
        HandoffPageService.complete(operatorEnv(f), completePage, Map.of("decision", "approve"),
                now.plusSeconds(2));
        for (int id : f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", completePage))))
            eq("revoked", f.env().read(AiHandoffDefs.EXCHANGE, id, "state"));
        Throwable completeCodeRedeem = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), completePage, completeCode,
                        now.plusSeconds(3)));
        eq("handoff page is not available", completeCodeRedeem.getMessage());
        Map<String, Object> receiptRead = HandoffPageSessionService.validateSession(f.env(),
                completePage, completeGrant.sessionToken(), null, false, null, null, null,
                now.plusSeconds(3));
        eq("completed", receiptRead.get("state"));
        Throwable completeStateChange = throwsOf(IllegalArgumentException.class,
                () -> validate(f, completePage, completeGrant, true, now.plusSeconds(3)));
        eq("handoff page is not available", completeStateChange.getMessage());

        int revokePage = publishedPage(f, "Revoke", identityId, t0, null);
        SessionGrant revokeGrant = HandoffPageSessionService.createSession(f.env(), revokePage,
                "wechat", identityId, now);
        String revokeCode = HandoffPageSessionService.issueExchange(f.env(), revokePage, "wechat",
                identityId, now.plusSeconds(1));
        HandoffPageService.revoke(f.env(), revokePage, "withdrawn", now.plusSeconds(2));
        eq("revoked", f.env().read(AiHandoffDefs.SESSION, revokeGrant.sessionId(), "state"));
        eq("revoked", f.env().read(AiHandoffDefs.SESSION, revokeGrant.sessionId(),
                "revoke_reason"));
        for (int id : f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", revokePage))))
            eq("revoked", f.env().read(AiHandoffDefs.EXCHANGE, id, "state"));
        Throwable revokedPageSession = throwsOf(IllegalArgumentException.class,
                () -> validate(f, revokePage, revokeGrant, false, now.plusSeconds(3)));
        eq("handoff page is not available", revokedPageSession.getMessage());
        Throwable revokedPageCode = throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(f.env(), revokePage, revokeCode,
                        now.plusSeconds(3)));
        eq("handoff page is not available", revokedPageCode.getMessage());

        int expirePage = publishedPage(f, "Expire", identityId, t0, t0.plusSeconds(60).toString());
        SessionGrant expireGrant = HandoffPageSessionService.createSession(f.env(), expirePage,
                "wechat", identityId, now);
        HandoffPageService.expire(f.env(), expirePage, t0.plusSeconds(61));
        eq("revoked", f.env().read(AiHandoffDefs.SESSION, expireGrant.sessionId(), "state"));
        eq("expired", f.env().read(AiHandoffDefs.SESSION, expireGrant.sessionId(),
                "revoke_reason"));
        Throwable expiredPageSession = throwsOf(IllegalArgumentException.class,
                () -> validate(f, expirePage, expireGrant, false, now.plusSeconds(62)));
        eq("handoff page is not available", expiredPageSession.getMessage());

        assertNoSecretsInAudits(f.env(), pageId, List.of(first.sessionToken(),
                first.csrfToken(), rotated.sessionToken(), rotated.csrfToken()));
        assertNoSecretsInAudits(f.env(), completePage, List.of(completeCode,
                completeGrant.sessionToken(), completeGrant.csrfToken()));
    }
}
