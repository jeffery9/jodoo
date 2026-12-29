package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffAgentService;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDocument;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffPageSessionService.SessionGrant;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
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

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_replacement.feature. */
public class AgentHandoffPageReplacementBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\",\"search\",\"search_read\"],"
            + "\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver, "
            + "handoff_page_replace, handoff_page_delivery_status";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           RpcServer server, SessionStore sessions, int companyUid, int adminUid,
                           int operatorUid, int otherUid, int groupUid, int agentUid) {}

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
                "message_kind", "task", "allowed_tools", ALL_TOOLS, "provider_name", "scripted",
                "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.handoff_agent", "Handoff Agent", company,
                List.of(group));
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
                "group_id", group, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        SessionStore sessions = new SessionStore(600_000, false);
        RpcServer server = new RpcServer(manager, memory, modules, true, true, true)
                .withAuth(sessions, "user");
        return new Fixture(manager, memory, modules, env, server, sessions, company, admin,
                operator, other, group, agent);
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

    private static String hashOf(String document) {
        return HandoffDocument.validate(document, null, HandoffLimits.defaults()).hash();
    }

    private static int identity(Fixture f, String subject, Instant verifiedAt) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", subject,
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", verifiedAt.toString(), "active", true));
    }

    private static int session(Fixture f, int uid, String role, int onBehalfUid, long now)
            throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, uid), "handoff checkpoint", 4, 5_000, "test", now, attrs)
                .id();
    }

    private static String cookieFor(Fixture f, int uid) {
        SessionStore.Session session = f.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static RpcServer.Reply get(Fixture f, String path, String cookie) {
        return get(f, path, cookie, null);
    }

    private static RpcServer.Reply get(Fixture f, String path, String cookie,
                                       String pageSession) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Host", "localhost:8069");
        if (pageSession != null)
            headers.put("X-Jodoo-Page-Session", pageSession);
        return f.server().handleWeb("GET", path, null, null, cookie, headers);
    }

    private static Map<String, Object> page(Env env, int pageId) throws Exception {
        return env.read(AiHandoffDefs.PAGE, List.of(pageId), List.of("id", "name", "state",
                "version", "content_hash", "document", "document_format", "grant_json",
                "result_contract_json", "delivered_version", "delivered_at", "delivery_status",
                "delivery_ref_hash", "token_hash", "token_expires_at", "revoke_reason",
                "revoked_at", "replaces_page_id", "creator_kind", "creator_uid",
                "creator_session_id", "operator_user_id", "operator_identity_id",
                "expires_at", "published_at")).get(0);
    }

    private static Map<String, Object> versionRow(Env env, int pageId, int version)
            throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.VERSION,
                List.of(List.of("page_id", "=", pageId), List.of("version", "=", version)));
        eq(1, ids.size());
        return env.read(AiHandoffDefs.VERSION, List.of(ids.get(0)),
                List.of("document", "content_hash")).get(0);
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "page_version", "actor_uid", "operator_uid", "reason", "data_json"));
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
        Map<String, Object> found = null;
        for (Map<String, Object> row : audits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                found = row;
        notNull(found);
        return found;
    }

    private static void assertNoSecretsInAudits(Env env, int pageId, List<String> secrets) {
        for (Map<String, Object> row : audits(env, pageId)) {
            String data = String.valueOf(row.get("data_json"));
            for (String secret : secrets)
                if (secret != null && !secret.isBlank())
                    isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
        }
    }

    private static Map<String, Object> replaceArgs(int sessionId, String key, int pageId,
                                                   String document, String channel,
                                                   List<String> modes) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        if (key != null) args.put("idempotency_key", key);
        args.put("page_id", pageId);
        if (document != null) args.put("document", document);
        if (channel != null) args.put("channel", channel);
        if (modes != null) args.put("modes", modes);
        return args;
    }

    private static Map<String, Object> createArgs(int sessionId, String key, String name,
                                                  boolean publish, String channel,
                                                  List<String> modes) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("name", name);
        args.put("document", doc("CREATE-" + name));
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

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    @Test("Given a published handoff page updated to a newer version before delivery and a delivered handoff page; when the bound operator opens the Page Link before delivery and after delivery, and the page document and describe routes are read; then before delivery the Page Link resolves the latest published version's immutable document and content hash, after delivery it resolves the delivered version even if the page row changed, and completion records that resolved version")
    public void pageLinkResolvesLatestPublishedVersionBeforeDeliveryAndDeliveredVersionAfterwards()
            throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        Env operator = userEnv(f, f.operatorUid());
        String cookie = cookieFor(f, f.operatorUid());

        int pageId = HandoffPageService.createDraft(f.env(), new PageInput("Versioned",
                f.operatorUid(), 0, "user", f.adminUid(), null, 0, 0, 0, 0, 0, "approval",
                null, 0, doc("VERSION-ONE"), null, GRANT, APPROVAL_CONTRACT, expiresAt),
                HandoffLimits.defaults(), base);
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), base.plusSeconds(1));
        HandoffPageService.update(f.env(), pageId,
                new HandoffPageService.UpdateInput(null, doc("VERSION-TWO"), null, null, null),
                HandoffLimits.defaults(), base.plusSeconds(2));
        Map<String, Object> v2 = versionRow(f.env(), pageId, 2);
        eq(doc("VERSION-TWO"), v2.get("document"));

        String tokenBefore = HandoffDeliveryService.rotatePageToken(operator, pageId, Instant.now());
        Map<String, Object> openedBefore = HandoffDeliveryService.openPage(operator, pageId,
                tokenBefore, f.operatorUid(), 0, Instant.now());
        eq(2, intOf(openedBefore.get("version")));
        eq(doc("VERSION-TWO"), openedBefore.get("document"));
        eq(v2.get("content_hash"), openedBefore.get("content_hash"));
        String basePath = "/web/ai/handoff/" + pageId + "/" + tokenBefore;
        RpcServer.Reply docBefore = get(f, basePath + "/document", cookie);
        eq(200, docBefore.status());
        eq("text/html; charset=utf-8", docBefore.contentType());
        eq(doc("VERSION-TWO"), docBefore.json());
        SessionGrant browserSession = HandoffPageSessionService.createBrowserSession(
                operator, pageId, Instant.now());
        RpcServer.Reply describeBefore = get(f, basePath + "/describe", cookie,
                browserSession.sessionToken());
        eq(200, describeBefore.status());
        Map<String, Object> describeBody = Json.object(describeBefore.json());
        eq(2, intOf(describeBody.get("version")));
        eq(v2.get("content_hash"), describeBody.get("content_hash"));

        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url"), "k-version-deliver", Instant.now());
        eq(2, intOf(page(f.env(), pageId).get("delivered_version")));
        HandoffDeliveryService.Redemption redemption = HandoffDeliveryService.redeemDelivery(
                operator, pageId, str(descriptor.get("delivery_ref")), "url", "chatbox",
                Instant.now());
        String deliveredToken = redemption.pageToken();
        Map<String, Object> openedAfter = HandoffDeliveryService.openPage(operator, pageId,
                deliveredToken, f.operatorUid(), 0, Instant.now());
        eq(2, intOf(openedAfter.get("version")));
        eq(doc("VERSION-TWO"), openedAfter.get("document"));
        eq(v2.get("content_hash"), openedAfter.get("content_hash"));

        f.env().write(AiHandoffDefs.PAGE, List.of(pageId), Map.of(
                "document", doc("DRIFTED-ROW"), "content_hash", "drifted-hash", "version", 99));
        Map<String, Object> resolvedAfterDrift = HandoffDeliveryService.openPage(operator,
                pageId, deliveredToken, f.operatorUid(), 0, Instant.now());
        eq(2, intOf(resolvedAfterDrift.get("version")));
        eq(doc("VERSION-TWO"), resolvedAfterDrift.get("document"));
        eq(v2.get("content_hash"), resolvedAfterDrift.get("content_hash"));
        String driftBase = "/web/ai/handoff/" + pageId + "/" + deliveredToken;
        RpcServer.Reply docAfter = get(f, driftBase + "/document", cookie);
        eq(200, docAfter.status());
        eq(doc("VERSION-TWO"), docAfter.json());
        Map<String, Object> describeAfter = Json.object(get(f, driftBase + "/describe",
                cookie, browserSession.sessionToken()).json());
        eq(2, intOf(describeAfter.get("version")));
        eq(v2.get("content_hash"), describeAfter.get("content_hash"));

        Map<String, Object> completed = HandoffPageService.complete(operator, pageId,
                Map.of("decision", "approve"), Instant.now());
        eq(2, intOf(completed.get("version")));
        eq(2, intOf(lastAudit(f.env(), pageId, "completed", "success").get("page_version")));
        List<Integer> outboxIds = f.env().search(AiHandoffDefs.OUTBOX,
                List.of(List.of("page_id", "=", pageId), List.of("kind", "=", "result")));
        eq(1, outboxIds.size());
        Map<String, Object> outbox = f.env().read(AiHandoffDefs.OUTBOX, outboxIds,
                List.of("page_version", "payload_json")).get(0);
        eq(2, intOf(outbox.get("page_version")));
        eq(2, intOf(Json.object(str(outbox.get("payload_json"))).get("page_version")));
        Map<String, Object> receipt = HandoffPageService.receipt(operator, pageId, Instant.now());
        eq(2, intOf(receipt.get("version")));
        eq(doc("VERSION-TWO"), receipt.get("document"));
        eq(v2.get("content_hash"), receipt.get("content_hash"));
    }

    @Test("Given a delivered page with an active delivery reference, page token, exchange code and Page Session; when the Creator replaces the delivered page with a new document; then a new page instance is created with the previous page reference and re-delivered through the delivery contract, and the previous page is revoked as replaced with its delivery references, page token, exchange codes and Page Sessions invalidated, and the replacement is audited with Creator identity, Operator, page id and version without secrets")
    public void replacingDeliveredPageCreatesNewInstanceAndInvalidatesPreviousCredentials()
            throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        Env operator = userEnv(f, f.operatorUid());
        Env agent = userEnv(f, f.agentUid());
        int identityId = identity(f, "openid-replace", base);
        int creatorSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        int pageId = HandoffPageService.createDraft(f.env(), new PageInput("Replaceable",
                f.operatorUid(), identityId, "agent_session", f.agentUid(), "handoff_agent",
                creatorSession, 0, 0, 0, 0, "approval", null, 0, doc("REPLACE-ONE"), null,
                GRANT, APPROVAL_CONTRACT, expiresAt), HandoffLimits.defaults(), base);
        HandoffPageService.publish(f.env(), pageId, HandoffLimits.defaults(), base.plusSeconds(1));
        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                pageId, "chatbox", List.of("url", "embed"), "k-replace-deliver-1",
                base.plusSeconds(2));
        HandoffDeliveryService.Redemption redemption = HandoffDeliveryService.redeemDelivery(
                operator, pageId, str(descriptor.get("delivery_ref")), "embed", "chatbox",
                base.plusSeconds(3));
        String oldToken = redemption.pageToken();
        SessionGrant grant = HandoffPageSessionService.redeemExchange(operator, pageId,
                redemption.exchangeCode(), base.plusSeconds(4));
        String extraExchange = HandoffPageSessionService.issueExchange(operator, pageId,
                "chatbox", identityId, base.plusSeconds(5));
        Map<String, Object> secondDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                f.env(), pageId, "chatbox", List.of("url"), "k-replace-deliver-2",
                base.plusSeconds(6));
        String activeRef = str(secondDescriptor.get("delivery_ref"));

        Map<String, Object> opened = HandoffDeliveryService.openPage(operator, pageId, oldToken,
                f.operatorUid(), identityId, base.plusSeconds(7));
        eq(1, intOf(opened.get("version")));
        notNull(HandoffPageSessionService.validateSession(f.env(), pageId, grant.sessionToken(),
                null, false, null, null, null, base.plusSeconds(7)));

        Instant replaceAt = base.plusSeconds(10);
        Map<String, Object> replaced = HandoffAgentService.replace(agent,
                replaceArgs(creatorSession, "k-replace-1", pageId, doc("REPLACE-TWO"),
                        "chatbox", List.of("url", "embed")), replaceAt);
        int newId = intOf(replaced.get("page_id"));
        isTrue(newId > 0 && newId != pageId, "replacement must create a new page instance");
        eq("published", replaced.get("state"));
        eq(1, intOf(replaced.get("version")));
        eq("delivered", replaced.get("delivery_status"));
        eq(pageId, intOf(replaced.get("replaces_page_id")));
        eq("revoked", replaced.get("previous_state"));
        String newRef = str(replaced.get("delivery_ref"));
        isTrue(newRef != null && newRef.length() >= 32, "replacement delivery reference");

        Map<String, Object> newPage = page(f.env(), newId);
        eq("published", newPage.get("state"));
        eq(1, intOf(newPage.get("version")));
        eq(pageId, intOf(newPage.get("replaces_page_id")));
        eq("delivered", newPage.get("delivery_status"));
        eq(1, intOf(newPage.get("delivered_version")));
        eq(hashOf(doc("REPLACE-TWO")), newPage.get("content_hash"));
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", newId))).size());
        eq(1L, auditCount(f.env(), newId, "delivered", "success"));
        Map<String, Object> replacedNewAudit = lastAudit(f.env(), newId, "replaced", "success");
        eq(f.agentUid(), intOf(replacedNewAudit.get("actor_uid")));
        eq(f.operatorUid(), intOf(replacedNewAudit.get("operator_uid")));
        isTrue(str(replacedNewAudit.get("data_json")).contains(
                "\"replaces_page_id\":" + pageId), str(replacedNewAudit.get("data_json")));

        Map<String, Object> oldPage = page(f.env(), pageId);
        eq("revoked", oldPage.get("state"));
        eq("replaced", oldPage.get("revoke_reason"));
        eq(replaceAt.toString(), oldPage.get("revoked_at"));
        isNull(oldPage.get("token_hash"));
        isNull(oldPage.get("token_expires_at"));
        isNull(oldPage.get("delivery_ref_hash"));
        eq("expired", oldPage.get("delivery_status"));
        eq(1L, auditCount(f.env(), pageId, "revoked", "success"));
        Map<String, Object> replacedOldAudit = lastAudit(f.env(), pageId, "replaced", "success");
        eq(f.agentUid(), intOf(replacedOldAudit.get("actor_uid")));
        eq(f.operatorUid(), intOf(replacedOldAudit.get("operator_uid")));
        eq(1, intOf(replacedOldAudit.get("page_version")));
        isTrue(str(replacedOldAudit.get("data_json")).contains(
                "\"replacement_page_id\":" + newId), str(replacedOldAudit.get("data_json")));
        eq("expired", HandoffDeliveryService.deliveryStatus(f.env(), pageId,
                replaceAt.plusSeconds(1)).get("delivery_status"));

        throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.redeemDelivery(operator, pageId, activeRef, "url",
                        "chatbox", replaceAt.plusSeconds(2)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.openPage(operator, pageId, oldToken,
                        f.operatorUid(), identityId, replaceAt.plusSeconds(2)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.redeemExchange(operator, pageId, extraExchange,
                        replaceAt.plusSeconds(2)));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffPageSessionService.validateSession(f.env(), pageId,
                        grant.sessionToken(), null, false, null, null, null,
                        replaceAt.plusSeconds(2)));
        for (int deliveryId : f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId)))) {
            String state = str(f.env().read(AiHandoffDefs.DELIVERY, deliveryId, "state"));
            isTrue(!"active".equals(state), "old delivery must not stay active: " + state);
        }
        for (int exchangeId : f.env().search(AiHandoffDefs.EXCHANGE,
                List.of(List.of("page_id", "=", pageId)))) {
            String state = str(f.env().read(AiHandoffDefs.EXCHANGE, exchangeId, "state"));
            isTrue(!"active".equals(state), "old exchange must not stay active: " + state);
        }
        for (int sessionId : f.env().search(AiHandoffDefs.SESSION,
                List.of(List.of("page_id", "=", pageId)))) {
            eq("revoked", str(f.env().read(AiHandoffDefs.SESSION, sessionId, "state")));
        }

        HandoffDeliveryService.Redemption newRedemption = HandoffDeliveryService.redeemDelivery(
                operator, newId, newRef, "url", "chatbox", replaceAt.plusSeconds(3));
        Map<String, Object> newOpened = HandoffDeliveryService.openPage(operator, newId,
                newRedemption.pageToken(), f.operatorUid(), identityId,
                replaceAt.plusSeconds(4));
        eq(1, intOf(newOpened.get("version")));
        eq(doc("REPLACE-TWO"), newOpened.get("document"));
        eq(hashOf(doc("REPLACE-TWO")), newOpened.get("content_hash"));

        assertNoSecretsInAudits(f.env(), pageId, List.of(oldToken, activeRef,
                str(descriptor.get("delivery_ref")), extraExchange, grant.sessionToken(),
                grant.csrfToken(), "k-replace-1"));
        assertNoSecretsInAudits(f.env(), newId, List.of(newRef, newRedemption.pageToken(),
                "k-replace-1"));
    }

    @Test("Given delivered pages and unrelated or non-creator callers; when the Creator replaces a page repeatedly with the same Idempotency-Key, an unrelated session, the operator or a missing Idempotency-Key attempts replacement, an undelivered page is replaced, or the replacement delivery fails; then repeated requests return the same replacement page without repeating the mutation, unauthorized and missing-key attempts are rejected and audited without secrets, undelivered pages are not replaced, and failed delivery rolls back the replacement leaving the previous page and its credentials intact")
    public void replacementAuthorizationIdempotencyAndFailedDeliveryFailClosed()
            throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        Env operator = userEnv(f, f.operatorUid());
        Env agent = userEnv(f, f.agentUid());
        int creatorSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        int otherSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_001L);
        int operatorSession = session(f, f.operatorUid(), null, 0, 1_002L);

        Map<String, Object> created = HandoffAgentService.create(agent,
                createArgs(creatorSession, "k-create-replace", "Idempotent", true, "chatbox",
                        List.of("url")), base);
        int pageId = intOf(created.get("page_id"));
        Map<String, Object> replaceArgs = replaceArgs(creatorSession, "k-rep-idem", pageId,
                doc("IDEMPOTENT-TWO"), null, null);
        Map<String, Object> first = HandoffAgentService.replace(agent, replaceArgs,
                base.plusSeconds(2));
        int newId = intOf(first.get("page_id"));
        isTrue(newId > 0 && newId != pageId, "first replacement creates a new page");
        Map<String, Object> second = HandoffAgentService.replace(agent, replaceArgs,
                base.plusSeconds(3));
        eq(newId, intOf(second.get("page_id")));
        eq("published", second.get("state"));
        eq(pageId, intOf(second.get("replaces_page_id")));
        eq(1, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("replaces_page_id", "=", pageId))).size());
        eq(1L, auditCount(f.env(), pageId, "replaced", "success"));
        Map<String, Object> newPage = page(f.env(), newId);
        eq("chatbox", str(f.env().read(AiHandoffDefs.DELIVERY,
                f.env().search(AiHandoffDefs.DELIVERY,
                        List.of(List.of("page_id", "=", newId))).get(0), "channel")));
        eq(doc("IDEMPOTENT-TWO"), newPage.get("document"));

        Map<String, Object> otherCreated = HandoffAgentService.create(agent,
                createArgs(creatorSession, "k-create-other", "Authorized", true, "chatbox",
                        List.of("url")), base);
        int otherPage = intOf(otherCreated.get("page_id"));
        long deniedBefore = auditCount(f.env(), otherPage, "access.denied", "denied");
        Throwable unrelated = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.replace(agent,
                        replaceArgs(otherSession, "k-rep-unrelated", otherPage, doc("NO"), null,
                                null), base.plusSeconds(4)));
        eq("handoff page operation is not permitted", unrelated.getMessage());
        Throwable operatorDenied = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.replace(operator,
                        replaceArgs(operatorSession, "k-rep-operator", otherPage, doc("NO"),
                                null, null), base.plusSeconds(5)));
        eq("handoff page operation is not permitted", operatorDenied.getMessage());
        Throwable missingKey = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.replace(agent,
                        replaceArgs(creatorSession, null, otherPage, doc("NO"), null, null),
                        base.plusSeconds(6)));
        eq("Idempotency-Key is required", missingKey.getMessage());
        eq("published", page(f.env(), otherPage).get("state"));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("replaces_page_id", "=", otherPage))).size());
        isTrue(auditCount(f.env(), otherPage, "access.denied", "denied") >= deniedBefore + 2,
                "unauthorized replacements must be audited");

        Map<String, Object> undelivered = HandoffAgentService.create(agent,
                createArgs(creatorSession, "k-create-undelivered", "Undelivered", false, null,
                        null), base);
        int undeliveredPage = intOf(undelivered.get("page_id"));
        HandoffPageService.publish(f.env(), undeliveredPage, HandoffLimits.defaults(),
                base.plusSeconds(1));
        eq(0, intOf(page(f.env(), undeliveredPage).get("delivered_version")));
        Throwable notDelivered = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.replace(agent,
                        replaceArgs(creatorSession, "k-rep-undelivered", undeliveredPage,
                                doc("NO"), "chatbox", List.of("url")), base.plusSeconds(2)));
        isTrue(String.valueOf(notDelivered.getMessage()).contains("not delivered"),
                notDelivered.getMessage());
        eq("published", page(f.env(), undeliveredPage).get("state"));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("replaces_page_id", "=", undeliveredPage))).size());

        Map<String, Object> failCreated = HandoffAgentService.create(agent,
                createArgs(creatorSession, "k-create-fail", "Failing", true, "chatbox",
                        List.of("url")), base);
        int failPage = intOf(failCreated.get("page_id"));
        HandoffDeliveryService.Redemption tokenRedemption = HandoffDeliveryService.redeemDelivery(
                operator, failPage, str(failCreated.get("delivery_ref")), "url", "chatbox",
                base.plusSeconds(2));
        String keepToken = tokenRedemption.pageToken();
        Map<String, Object> keepDelivery = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                failPage, "chatbox", List.of("url"), "k-fail-deliver-2", base.plusSeconds(3));
        String keepRef = str(keepDelivery.get("delivery_ref"));
        Map<String, Object> before = page(f.env(), failPage);
        Throwable failed = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.replace(agent,
                        replaceArgs(creatorSession, "k-rep-fail", failPage, doc("FAILED"),
                                "unknown-channel", List.of("url")), base.plusSeconds(4)));
        notNull(failed);
        Map<String, Object> after = page(f.env(), failPage);
        eq("published", after.get("state"));
        eq(before.get("token_hash"), after.get("token_hash"));
        eq(before.get("delivery_ref_hash"), after.get("delivery_ref_hash"));
        eq(before.get("version"), after.get("version"));
        eq("delivered", after.get("delivery_status"));
        eq(0, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("replaces_page_id", "=", failPage))).size());
        eq(0L, auditCount(f.env(), failPage, "replaced", "success"));
        boolean audited = false;
        for (Map<String, Object> row : audits(f.env(), failPage))
            if ("access.denied".equals(row.get("event_type"))
                    && str(row.get("data_json")).contains("\"operation\":\"replace\""))
                audited = true;
        isTrue(audited, "failed replacement must be audited as denied");
        Map<String, Object> stillOpen = HandoffDeliveryService.openPage(operator, failPage,
                keepToken, f.operatorUid(), 0, base.plusSeconds(5));
        eq("published", stillOpen.get("state"));
        HandoffDeliveryService.Redemption stillRedeemable = HandoffDeliveryService.redeemDelivery(
                operator, failPage, keepRef, "url", "chatbox", base.plusSeconds(6));
        notNull(stillRedeemable.pageToken());
        Map<String, Object> retried = HandoffAgentService.replace(agent,
                replaceArgs(creatorSession, "k-rep-fail", failPage, doc("RETRIED"), "chatbox",
                        List.of("url")), base.plusSeconds(7));
        int retriedId = intOf(retried.get("page_id"));
        isTrue(retriedId > 0 && retriedId != failPage, "retry after rollback succeeds");
        eq("published", page(f.env(), retriedId).get("state"));
        eq(failPage, intOf(page(f.env(), retriedId).get("replaces_page_id")));

        assertNoSecretsInAudits(f.env(), failPage, List.of(keepToken, keepRef, "k-rep-fail",
                str(failCreated.get("delivery_ref"))));
        assertNoSecretsInAudits(f.env(), newId, List.of("k-rep-idem", str(first.get("delivery_ref"))));
        assertNoSecretsInAudits(f.env(), otherPage, List.of("k-rep-unrelated", "k-rep-operator"));
    }
}
