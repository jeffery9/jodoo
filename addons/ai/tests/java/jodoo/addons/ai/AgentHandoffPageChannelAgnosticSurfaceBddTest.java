package jodoo.addons.ai;

import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffJsonSchema;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffPageSessionService.SessionGrant;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_channel_agnostic_surface.feature. */
public class AgentHandoffPageChannelAgnosticSurfaceBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\",\"search\",\"search_read\"],"
            + "\"fields\":[\"name\"]}]}";
    private static final String SURFACE_SCHEMA = "jodoo.handoff_page.surface.v1";

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           RpcServer server, SessionStore sessions, int companyUid, int adminUid,
                           int operatorUid, int otherUid, int groupUid) {}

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
        for (String model : List.of("res.partner", "res.users",
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        SessionStore sessions = new SessionStore(600_000, false);
        RpcServer server = new RpcServer(manager, memory, modules, true, true, true)
                .withAuth(sessions, "user");
        return new Fixture(manager, memory, modules, env, server, sessions, company, admin,
                operator, other, group);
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
        return raw instanceof Number n ? n.intValue() : 0;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int identity(Fixture f, String channel, String subject, int operatorUid,
                                Instant verifiedAt) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", channel, "tenant", "app-1", "subject", subject,
                "operator_user_id", operatorUid, "verification_method", "wechat_oauth",
                "verified_at", verifiedAt.toString(), "active", true));
    }

    private static int publishedPage(Fixture f, String name, int operatorUid, int identityId,
                                     Instant createdAt, String expiresAt) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("SURFACE-" + name), null, GRANT,
                APPROVAL_CONTRACT, expiresAt);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(),
                createdAt);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(),
                createdAt.plusSeconds(1));
        return id;
    }

    private static String cookieFor(Fixture f, int uid) {
        SessionStore.Session session = f.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static Map<String, String> headers(String sessionToken, String csrfToken,
                                               String idempotencyKey) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Host", "localhost:8069");
        out.put("Origin", "http://localhost:8069");
        out.put("Sec-Fetch-Site", "same-origin");
        if (sessionToken != null)
            out.put(HandoffPageRuntime.SESSION_HEADER, sessionToken);
        if (csrfToken != null) out.put(HandoffPageRuntime.CSRF_HEADER, csrfToken);
        if (idempotencyKey != null) out.put("Idempotency-Key", idempotencyKey);
        return out;
    }

    private static RpcServer.Reply get(Fixture f, String path, String cookie,
                                       Map<String, String> headers) {
        return f.server().handleWeb("GET", path, null, null, cookie, headers);
    }

    private static RpcServer.Reply post(Fixture f, String path, String body, String cookie,
                                        Map<String, String> headers) {
        return f.server().handleWeb("POST", path, null, body, cookie, headers);
    }

    private static String surfacePath(int pageId, String action) {
        return "/web/ai/handoff/surface/" + pageId + "/" + action;
    }

    private static Map<String, Object> body(RpcServer.Reply reply) {
        return Json.object(reply.json());
    }

    private static void assertProblem(RpcServer.Reply reply, int status, String detail) {
        eq(status, reply.status());
        isTrue(reply.contentType().startsWith("application/problem+json"),
                reply.contentType());
        Map<String, Object> problem = body(reply);
        eq("urn:jodoo:problem:handoff/" + (status == 404 ? "not-found"
                : status == 400 ? "bad-request" : "forbidden"), problem.get("type"));
        eq(status, intOf(problem.get("status")));
        if (detail != null) eq(detail, problem.get("detail"));
        notNull(problem.get("title"));
        notNull(problem.get("instance"));
    }

    private static void assertIsolationHeaders(RpcServer.Reply reply) {
        eq("no-store", reply.headers().get("Cache-Control"));
        eq("no-referrer", reply.headers().get("Referrer-Policy"));
        eq("nosniff", reply.headers().get("X-Content-Type-Options"));
        notNull(reply.headers().get("Content-Security-Policy"));
    }

    private static List<Map<String, Object>> audits(Env env, int pageId) {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "reason", "data_json", "channel"));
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
            String reason = String.valueOf(row.get("reason"));
            for (String secret : secrets)
                if (secret != null && !secret.isBlank()) {
                    isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
                    isFalse(reason.contains(secret), "secret leaked into audit reason: " + secret);
                }
        }
    }

    private static String tokenOf(String pageLink) {
        int index = pageLink == null ? -1 : pageLink.indexOf("token=");
        return index < 0 ? null : pageLink.substring(index + "token=".length());
    }

    @Test("Given a published handoff page bound to an external operator identity and a verified channel Page Session; when the external operator's surface requests delivery, redeems the delivery reference for a Page Link and reads delivery status using the Page Session, and also attempts requests without a Page Session, without a CSRF token, on another channel and with a session bound to another page; then the Page Session requests succeed without returning page tokens, Page Session secrets or exchange codes, and every missing, CSRF-invalid, cross-channel or cross-page attempt fails closed with generic Problem Details and audited denial without secrets")
    public void externalPageSessionAuthenticatesInteractionSurface() throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        int externalUid = BddSupport.resUser(f.env(), "external.surface", "External Surface",
                f.companyUid(), List.of(f.groupUid()));
        int identityId = identity(f, "chatbox", "openid-external-surface", externalUid, base);
        int pageId = publishedPage(f, "External surface", externalUid, identityId, base,
                expiresAt);
        SessionGrant grant = HandoffPageSessionService.createSession(userEnv(f, externalUid),
                pageId, "chatbox", identityId, base.plusSeconds(2));
        Map<String, String> sessionHeaders = headers(grant.sessionToken(), grant.csrfToken(),
                null);

        RpcServer.Reply delivered = post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null,
                headers(grant.sessionToken(), grant.csrfToken(), "external-surface-1"));
        eq(200, delivered.status());
        assertIsolationHeaders(delivered);
        Map<String, Object> deliveredBody = body(delivered);
        eq(SURFACE_SCHEMA, deliveredBody.get("schema_version"));
        eq("delivered", deliveredBody.get("delivery_status"));
        String deliveredWire = Json.stringify(deliveredBody);
        isFalse(deliveredWire.contains("token"), deliveredWire);
        isFalse(deliveredWire.contains("csrf"), deliveredWire);
        isFalse(deliveredWire.contains("exchange_code"), deliveredWire);
        isFalse(deliveredWire.contains("session"), deliveredWire);
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) deliveredBody.get("handoff_page");
        HandoffJsonSchema.validateDescriptor(descriptor);
        String deliveryRef = str(descriptor.get("delivery_ref"));
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());

        RpcServer.Reply redeemed = post(f, surfacePath(pageId, "redeem"),
                "{\"delivery_ref\":\"" + deliveryRef
                        + "\",\"mode\":\"url\",\"channel\":\"chatbox\"}",
                null, sessionHeaders);
        eq(200, redeemed.status());
        assertIsolationHeaders(redeemed);
        Map<String, Object> redeemedBody = body(redeemed);
        eq("url", redeemedBody.get("mode"));
        String pageLink = str(redeemedBody.get("page_link"));
        isTrue(pageLink != null && pageLink.startsWith(HandoffDeliveryService.PAGE_LINK_PATH
                + pageId + "?token="), String.valueOf(pageLink));
        String pageToken = tokenOf(pageLink);
        isTrue(pageToken != null && pageToken.length() >= 32, "page token");
        notNull(redeemedBody.get("token_expires_at"));
        isFalse(redeemedBody.containsKey("exchange_code"), "url mode has no exchange code");
        isFalse(redeemedBody.containsKey("page_token"), "page token only in the link");

        RpcServer.Reply status = get(f, surfacePath(pageId, "delivery-status"), null,
                headers(grant.sessionToken(), null, null));
        eq(200, status.status());
        assertIsolationHeaders(status);
        eq("delivered", body(status).get("delivery_status"));
        eq(pageId, intOf(body(status).get("page_id")));

        int deniedBefore = (int) auditCount(f.env(), pageId, "access.denied", "denied");
        assertProblem(post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null,
                headers(null, null, "no-session-key")), 404, "handoff page is not available");
        assertProblem(post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null,
                headers(grant.sessionToken(), null, "no-csrf-key")),
                403, "request verification failed");
        assertProblem(post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"api\",\"modes\":[\"url\"]}", null,
                headers(grant.sessionToken(), grant.csrfToken(), "wrong-channel-key")),
                404, "handoff page is not available");

        int secondPage = publishedPage(f, "External second", externalUid, identityId, base,
                expiresAt);
        SessionGrant secondGrant = HandoffPageSessionService.createSession(
                userEnv(f, externalUid), secondPage, "chatbox", identityId, base.plusSeconds(3));
        RpcServer.Reply secondDelivered = post(f, surfacePath(secondPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null,
                headers(secondGrant.sessionToken(), secondGrant.csrfToken(), "external-surface-2"));
        eq(200, secondDelivered.status());
        @SuppressWarnings("unchecked")
        Map<String, Object> secondDescriptor = (Map<String, Object>) body(secondDelivered)
                .get("handoff_page");
        String secondRef = str(secondDescriptor.get("delivery_ref"));
        assertProblem(post(f, surfacePath(secondPage, "redeem"),
                "{\"delivery_ref\":\"" + secondRef
                        + "\",\"mode\":\"url\",\"channel\":\"api\"}",
                null, headers(secondGrant.sessionToken(), secondGrant.csrfToken(), null)),
                404, "handoff page is not available");
        eq("active", f.env().read(AiHandoffDefs.DELIVERY,
                f.env().search(AiHandoffDefs.DELIVERY,
                        List.of(List.of("page_id", "=", secondPage))).get(0), "state"));

        int thirdPage = publishedPage(f, "External third", externalUid, identityId, base,
                expiresAt);
        assertProblem(post(f, surfacePath(thirdPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null,
                headers(grant.sessionToken(), grant.csrfToken(), "cross-page-key")),
                404, "handoff page is not available");
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", thirdPage))).size());
        assertProblem(get(f, surfacePath(thirdPage, "delivery-status"), null,
                headers(grant.sessionToken(), null, null)),
                404, "handoff page is not available");

        isTrue(auditCount(f.env(), pageId, "delivered", "success") >= 1,
                "Page Session delivery must be audited");
        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= deniedBefore + 3,
                "surface denials must be audited");
        isTrue(auditCount(f.env(), thirdPage, "access.denied", "denied") >= 2,
                "cross-page denials must be audited");
        assertNoSecretsInAudits(f.env(), pageId, List.of(grant.sessionToken(),
                grant.csrfToken(), deliveryRef, pageToken, "external-surface-1",
                "no-session-key", "no-csrf-key", "wrong-channel-key"));
        assertNoSecretsInAudits(f.env(), thirdPage, List.of(grant.sessionToken(),
                grant.csrfToken(), "cross-page-key"));
    }

    @Test("Given a published handoff page bound to an external operator identity on the api channel and a published handoff page bound to an internal operator; when the external operator uses the cookie Page Session and the internal operator uses the jodoo session cookie on the surface delivery, redemption and status routes, and a foreign operator attempts surface delivery; then both the external channel and the internal cookie session succeed, the foreign operator is denied and audited, and no token, Page Session secret or exchange code appears in audits")
    public void interactionSurfaceAuthenticationIsChannelAgnostic() throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        int externalUid = BddSupport.resUser(f.env(), "external.api", "External Api",
                f.companyUid(), List.of(f.groupUid()));
        int identityId = identity(f, "api", "openid-api-surface", externalUid, base);
        int externalPage = publishedPage(f, "Api surface", externalUid, identityId, base,
                expiresAt);
        SessionGrant grant = HandoffPageSessionService.createSession(userEnv(f, externalUid),
                externalPage, "api", identityId, base.plusSeconds(2));
        String sessionCookie = HandoffPageRuntime.PAGE_SESSION_COOKIE + "="
                + grant.sessionToken();

        RpcServer.Reply delivered = post(f, surfacePath(externalPage, "deliver"),
                "{\"channel\":\"api\",\"modes\":[\"url\"]}", sessionCookie,
                headers(null, grant.csrfToken(), "api-surface-1"));
        eq(200, delivered.status());
        Map<String, Object> deliveredBody = body(delivered);
        eq("delivered", deliveredBody.get("delivery_status"));
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) deliveredBody.get("handoff_page");
        HandoffJsonSchema.validateDescriptor(descriptor);
        String deliveryRef = str(descriptor.get("delivery_ref"));

        RpcServer.Reply redeemed = post(f, surfacePath(externalPage, "redeem"),
                "{\"delivery_ref\":\"" + deliveryRef
                        + "\",\"mode\":\"url\",\"channel\":\"api\"}",
                sessionCookie, headers(null, grant.csrfToken(), null));
        eq(200, redeemed.status());
        String pageLink = str(body(redeemed).get("page_link"));
        isTrue(pageLink != null && pageLink.startsWith(HandoffDeliveryService.PAGE_LINK_PATH
                + externalPage + "?token="), String.valueOf(pageLink));
        String pageToken = tokenOf(pageLink);

        RpcServer.Reply externalStatus = get(f, surfacePath(externalPage, "delivery-status"),
                sessionCookie, headers(null, null, null));
        eq(200, externalStatus.status());
        eq("delivered", body(externalStatus).get("delivery_status"));

        int internalPage = publishedPage(f, "Internal surface", f.operatorUid(), 0, base,
                expiresAt);
        String operatorCookie = cookieFor(f, f.operatorUid());
        RpcServer.Reply internalDelivered = post(f, surfacePath(internalPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie,
                headers(null, null, "internal-surface-1"));
        eq(200, internalDelivered.status());
        @SuppressWarnings("unchecked")
        Map<String, Object> internalDescriptor = (Map<String, Object>) body(internalDelivered)
                .get("handoff_page");
        String internalRef = str(internalDescriptor.get("delivery_ref"));
        RpcServer.Reply internalRedeemed = post(f, surfacePath(internalPage, "redeem"),
                "{\"delivery_ref\":\"" + internalRef
                        + "\",\"mode\":\"url\",\"channel\":\"chatbox\"}",
                operatorCookie, headers(null, null, null));
        eq(200, internalRedeemed.status());
        String internalLink = str(body(internalRedeemed).get("page_link"));
        isTrue(internalLink != null && internalLink.startsWith(
                HandoffDeliveryService.PAGE_LINK_PATH + internalPage + "?token="),
                String.valueOf(internalLink));
        String internalToken = tokenOf(internalLink);
        RpcServer.Reply internalStatus = get(f, surfacePath(internalPage, "delivery-status"),
                operatorCookie, headers(null, null, null));
        eq(200, internalStatus.status());
        eq("delivered", body(internalStatus).get("delivery_status"));

        int deniedBefore = (int) auditCount(f.env(), externalPage, "access.denied", "denied");
        assertProblem(post(f, surfacePath(externalPage, "deliver"),
                "{\"channel\":\"api\",\"modes\":[\"url\"]}", cookieFor(f, f.otherUid()),
                headers(null, null, "foreign-surface-1")),
                404, "handoff page is not available");
        isTrue(auditCount(f.env(), externalPage, "access.denied", "denied") >= deniedBefore + 1,
                "foreign operator denial must be audited");
        assertNoSecretsInAudits(f.env(), externalPage, List.of(grant.sessionToken(),
                grant.csrfToken(), deliveryRef, pageToken, "api-surface-1",
                "foreign-surface-1"));
        assertNoSecretsInAudits(f.env(), internalPage, List.of(internalRef, internalToken,
                "internal-surface-1"));
    }
}
