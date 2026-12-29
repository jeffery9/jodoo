package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffAgentService;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffJsonSchema;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_surface_delivery.feature. */
public class AgentHandoffPageSurfaceDeliveryBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\",\"search\",\"search_read\"],"
            + "\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver, "
            + "handoff_page_delivery_status";
    private static final String SURFACE_SCHEMA = "jodoo.handoff_page.surface.v1";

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

    private static int identity(Fixture f, String subject, Instant verifiedAt) throws Exception {
        return f.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", subject,
                "operator_user_id", f.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", verifiedAt.toString(), "active", true));
    }

    private static int publishedPage(Fixture f, String name, int identityId, Instant createdAt,
                                     String expiresAt) throws Exception {
        PageInput input = new PageInput(name, f.operatorUid(), identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0, doc("SURFACE-MARKER"), null, GRANT,
                APPROVAL_CONTRACT, expiresAt);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(),
                createdAt);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(),
                createdAt.plusSeconds(1));
        return id;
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

    private static Map<String, Object> createArgs(int sessionId, String key, String name,
                                                  boolean publish, String channel,
                                                  List<String> modes) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("name", name);
        args.put("document", doc("SURFACE-" + name));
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

    private static String cookieFor(Fixture f, int uid) {
        SessionStore.Session session = f.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static Map<String, String> headers(String idempotencyKey) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Host", "localhost:8069");
        if (idempotencyKey != null) out.put("Idempotency-Key", idempotencyKey);
        return out;
    }

    private static RpcServer.Reply get(Fixture f, String path, String query, String cookie) {
        return f.server().handleWeb("GET", path, query, null, cookie, headers(null));
    }

    private static RpcServer.Reply post(Fixture f, String path, String body, String cookie,
                                        String idempotencyKey) {
        return f.server().handleWeb("POST", path, null, body, cookie,
                headers(idempotencyKey));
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
            for (String secret : secrets)
                if (secret != null && !secret.isBlank())
                    isFalse(data.contains(secret), "secret leaked into audit data: " + secret);
        }
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        return 0;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static Map<String, Object> bootOf(String html) {
        Matcher matcher = Pattern.compile(
                "<script type=\"application/json\" id=\"jodoo-handoff-boot\">(.*?)</script>",
                Pattern.DOTALL).matcher(html);
        isTrue(matcher.find(), "missing boot data element");
        return Json.object(matcher.group(1));
    }

    @Test("Given a published handoff page bound to an operator and an authenticated interaction surface session; when the operator's surface requests delivery over HTTP with the Idempotency-Key header, channel and modes and repeats the request with the same header; then the response carries a versioned additive handoff_page descriptor with no token, session secret or exchange code, the repeat reuses the delivery record with a rotated reference, and missing, mismatched or oversized Idempotency-Key headers are rejected without delivery; and anonymous, other-operator, unpublished-page and recipient-override requests fail closed with a generic 404 Problem Details and audited denial without secrets")
    public void surfaceDeliveryPathDeliversInlineDescriptorAndHonorsHttpIdempotencyKey()
            throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        int pageId = publishedPage(f, "Surface", 0, base, expiresAt);
        String operatorCookie = cookieFor(f, f.operatorUid());

        RpcServer.Reply first = post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\",\"embed\"]}", operatorCookie,
                "surface-idem-1");
        eq(200, first.status());
        isTrue(first.contentType().startsWith("application/json"), first.contentType());
        assertIsolationHeaders(first);
        Map<String, Object> firstBody = body(first);
        eq(SURFACE_SCHEMA, firstBody.get("schema_version"));
        eq("delivered", firstBody.get("delivery_status"));
        isFalse(first.json().contains("token"), first.json());
        isFalse(first.json().contains("csrf"), first.json());
        isFalse(first.json().contains("exchange_code"), first.json());
        isFalse(first.json().contains("session"), first.json());
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) firstBody.get("handoff_page");
        String validated = HandoffJsonSchema.validateDescriptor(descriptor);
        Map<String, Object> parsed = Json.object(validated);
        eq(pageId, intOf(parsed.get("page_id")));
        eq("chatbox", parsed.get("channel"));
        eq(List.of("url", "embed"), parsed.get("modes"));
        eq(6, parsed.size());
        String ref1 = str(parsed.get("delivery_ref"));
        isTrue(ref1 != null && ref1.length() >= 32, "delivery reference entropy");
        List<Integer> deliveries = f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId)));
        eq(1, deliveries.size());
        eq(1L, auditCount(f.env(), pageId, "delivered", "success"));

        RpcServer.Reply repeat = post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie,
                "surface-idem-1");
        eq(200, repeat.status());
        String ref2 = str(((Map<?, ?>) body(repeat).get("handoff_page")).get("delivery_ref"));
        isFalse(ref1.equals(ref2), "idempotent repeat must rotate the reference");
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId))).size());
        eq(2L, auditCount(f.env(), pageId, "delivered", "success"));

        int bodyPage = publishedPage(f, "Body key", 0, base, expiresAt);
        RpcServer.Reply bodyKey = post(f, surfacePath(bodyPage, "deliver"),
                "{\"channel\":\"api\",\"modes\":[\"url\"],\"idempotency_key\":\"body-key-1\"}",
                operatorCookie, null);
        eq(200, bodyKey.status());
        eq("delivered", body(bodyKey).get("delivery_status"));
        eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", bodyPage))).size());

        int hostileKeyPage = publishedPage(f, "Bad keys", 0, base, expiresAt);
        int deniedBefore = (int) auditCount(f.env(), hostileKeyPage, "access.denied", "denied");
        assertProblem(post(f, surfacePath(hostileKeyPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie, null),
                400, "Idempotency-Key is required");
        assertProblem(post(f, surfacePath(hostileKeyPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"],\"idempotency_key\":\"body-1\"}",
                operatorCookie, "header-1"), 400, "Idempotency-Key is required");
        assertProblem(post(f, surfacePath(hostileKeyPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie,
                "k".repeat(300)), 400, "Idempotency-Key is required");
        assertProblem(post(f, surfacePath(hostileKeyPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie,
                "bad\r\nkey"), 400, "Idempotency-Key is required");
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", hostileKeyPage))).size());
        isTrue(auditCount(f.env(), hostileKeyPage, "access.denied", "denied") >= deniedBefore + 4,
                "rejected keys must be audited");

        int anonPage = publishedPage(f, "Anonymous", 0, base, expiresAt);
        assertProblem(post(f, surfacePath(anonPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", null, "anon-key"),
                404, "handoff page is not available");
        assertProblem(post(f, surfacePath(anonPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", cookieFor(f, f.otherUid()),
                "other-key"), 404, "handoff page is not available");
        assertProblem(post(f, surfacePath(anonPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"],\"recipient\":\"someone\"}",
                operatorCookie, "override-key"), 404, "handoff page is not available");
        assertProblem(post(f, surfacePath(anonPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"],\"operator_user_id\":"
                        + f.otherUid() + "}", operatorCookie, "override-key-2"),
                404, "handoff page is not available");
        assertProblem(post(f, surfacePath(anonPage, "deliver"),
                "{\"channel\":\"unknown-channel\",\"modes\":[\"url\"]}", operatorCookie,
                "bad-channel-key"), 404, "handoff page is not available");
        eq(0, f.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", anonPage))).size());
        isTrue(auditCount(f.env(), anonPage, "access.denied", "denied") >= 5,
                "hostile delivery attempts must be audited");

        int draftPage = HandoffPageService.createDraft(f.env(), new PageInput("Draft surface",
                f.operatorUid(), 0, "user", f.adminUid(), null, 0, 0, 0, 0, 0, "approval",
                null, 0, doc("DRAFT"), null, GRANT, APPROVAL_CONTRACT, expiresAt),
                HandoffLimits.defaults(), base);
        assertProblem(post(f, surfacePath(draftPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"url\"]}", operatorCookie, "draft-key"),
                404, "handoff page is not available");
        isTrue(auditCount(f.env(), draftPage, "access.denied", "denied") >= 1,
                "unpublished surface delivery must be audited");

        assertNoSecretsInAudits(f.env(), pageId, List.of(ref1, ref2, "surface-idem-1"));
        assertNoSecretsInAudits(f.env(), hostileKeyPage,
                List.of("body-1", "header-1", "bad\r\nkey"));

        int headerSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 2_000L);
        Env agentEnv = userEnv(f, f.agentUid());
        Env withHeader = agentEnv.withContext(Map.of("http_idempotency_key", "hdr-agent-1"));
        Map<String, Object> headerArgs = createArgs(headerSession, null, "Header key", false,
                null, null);
        headerArgs.remove("idempotency_key");
        Map<String, Object> headerCreated = HandoffAgentService.create(withHeader,
                headerArgs, base);
        int headerPage = intOf(headerCreated.get("page_id"));
        isTrue(headerPage > 0, "agent create must use the forwarded Idempotency-Key header");
        Map<String, Object> headerReplay = HandoffAgentService.create(withHeader, headerArgs,
                base.plusSeconds(1));
        eq(headerPage, intOf(headerReplay.get("page_id")));
        eq(1, f.env().search(AiHandoffDefs.PAGE,
                List.of(List.of("name", "=", "Header key"))).size());
        Map<String, Object> mismatchArgs = new LinkedHashMap<>(headerArgs);
        mismatchArgs.put("idempotency_key", "other-key");
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.create(withHeader, mismatchArgs, base.plusSeconds(2)));
        Env badHeader = agentEnv.withContext(Map.of("http_idempotency_key", "bad\r\nkey"));
        throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.create(badHeader, headerArgs, base.plusSeconds(3)));
    }

    @Test("Given handoff pages in pending, delivered, denied, undelivered and expired delivery states; when the Creator session, the bound operator and the system path request delivery status through the agent tool and the surface route; then each caller receives the explicit delivery status without secrets and unrelated callers are denied and audited")
    public void deliveryStatusIsReportedExplicitlyToCreator() throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        Env agent = userEnv(f, f.agentUid());
        Env operator = userEnv(f, f.operatorUid());
        Env other = userEnv(f, f.otherUid());
        int creatorSession = session(f, f.agentUid(), "handoff_agent", f.operatorUid(), 1_000L);
        int operatorSession = session(f, f.operatorUid(), null, 0, 1_001L);
        int otherSession = session(f, f.otherUid(), null, 0, 1_002L);

        int pendingPage = publishedPage(f, "Pending", 0, base, expiresAt);
        Map<String, Object> pendingStatus = HandoffDeliveryService.deliveryStatus(f.env(),
                pendingPage, base);
        eq("pending", pendingStatus.get("delivery_status"));
        eq(pendingPage, intOf(pendingStatus.get("page_id")));
        String operatorCookie = cookieFor(f, f.operatorUid());
        RpcServer.Reply surfacePending = get(f, surfacePath(pendingPage, "delivery-status"),
                null, operatorCookie);
        eq(200, surfacePending.status());
        assertIsolationHeaders(surfacePending);
        eq("pending", body(surfacePending).get("delivery_status"));

        int deliveredPage = publishedPage(f, "Delivered", 0, base, expiresAt);
        HandoffDeliveryService.deliverToBoundOperator(f.env(), deliveredPage, "chatbox",
                List.of("url"), "status-idem-delivered", base);
        eq("delivered", HandoffDeliveryService.deliveryStatus(f.env(), deliveredPage, base)
                .get("delivery_status"));
        eq("delivered", body(get(f, surfacePath(deliveredPage, "delivery-status"), null,
                operatorCookie)).get("delivery_status"));

        int deniedPage = publishedPage(f, "Denied", 0, base, expiresAt);
        throwsOf(IllegalArgumentException.class,
                () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), deniedPage,
                        "unknown-channel", List.of("url"), "status-idem-denied", base));
        eq("denied", HandoffDeliveryService.deliveryStatus(f.env(), deniedPage, base)
                .get("delivery_status"));
        eq("denied", body(get(f, surfacePath(deniedPage, "delivery-status"), null,
                operatorCookie)).get("delivery_status"));

        Map<String, Object> undeliveredCreate = HandoffAgentService.create(agent,
                createArgs(creatorSession, "status-create-undelivered", "Undelivered", true,
                        "unknown-channel", List.of("url")), base);
        eq("undelivered", undeliveredCreate.get("delivery_status"));
        int undeliveredPage = intOf(undeliveredCreate.get("page_id"));
        eq("undelivered", HandoffDeliveryService.deliveryStatus(f.env(), undeliveredPage,
                base).get("delivery_status"));

        int expiringPage = publishedPage(f, "Expiring", 0, base,
                base.plusSeconds(60).toString());
        HandoffDeliveryService.deliverToBoundOperator(f.env(), expiringPage, "chatbox",
                List.of("url"), "status-idem-expiring", base.plusSeconds(1));
        eq("expired", HandoffDeliveryService.deliveryStatus(f.env(), expiringPage,
                base.plusSeconds(61)).get("delivery_status"));

        Map<String, Object> created = HandoffAgentService.create(agent,
                createArgs(creatorSession, "status-create-delivered", "Creator delivered",
                        true, "chatbox", List.of("url")), base);
        int creatorPage = intOf(created.get("page_id"));
        eq("delivered", created.get("delivery_status"));
        Map<String, Object> creatorStatus = HandoffAgentService.deliveryStatus(agent,
                Map.of("session_id", creatorSession, "page_id", creatorPage), base);
        eq("delivered", creatorStatus.get("delivery_status"));
        eq(creatorPage, intOf(creatorStatus.get("page_id")));
        String creatorWire = Json.stringify(creatorStatus);
        isFalse(creatorWire.contains("token"), creatorWire);
        isFalse(creatorWire.contains("session"), creatorWire);
        isFalse(creatorWire.contains("exchange"), creatorWire);
        isFalse(creatorWire.contains("delivery_ref"), creatorWire);
        eq("delivered", HandoffAgentService.deliveryStatus(operator,
                Map.of("session_id", operatorSession, "page_id", creatorPage), base)
                .get("delivery_status"));
        eq("delivered", HandoffAgentService.deliveryStatus(f.env(),
                Map.of("page_id", creatorPage), base).get("delivery_status"));

        int deniedAudits = (int) auditCount(f.env(), creatorPage, "access.denied", "denied");
        Throwable unrelated = throwsOf(IllegalArgumentException.class,
                () -> HandoffAgentService.deliveryStatus(other,
                        Map.of("session_id", otherSession, "page_id", creatorPage), base));
        eq("handoff page operation is not permitted", unrelated.getMessage());
        isTrue(auditCount(f.env(), creatorPage, "access.denied", "denied") > deniedAudits,
                "unrelated status request must be audited");
        assertProblem(get(f, surfacePath(creatorPage, "delivery-status"), null,
                cookieFor(f, f.otherUid())), 404, "handoff page is not available");
        assertProblem(get(f, surfacePath(creatorPage, "delivery-status"), null, null),
                404, "handoff page is not available");
        isTrue(auditCount(f.env(), creatorPage, "access.denied", "denied") >= deniedAudits + 3,
                "surface status denials must be audited");
        assertNoSecretsInAudits(f.env(), creatorPage,
                List.of("status-create-delivered", "status-idem-delivered"));
    }

    @Test("Given a delivered page bound to an operator and a verified external identity with embed mode; when the bound operator redeems the reference over the surface route and the surface opens the isolated embed route with the one-time exchange code; then the redemption returns a one-time exchange code without a page link, token or session secret, the embed shell renders the sandboxed runtime shell with boot data and isolation headers, Page Operations work through the issued Page Session, and replay or invalid codes fail closed and are audited")
    public void embeddedSurfaceRenderingExchangesCodeForIsolatedShell() throws Exception {
        Fixture f = setup();
        Instant base = Instant.now();
        String expiresAt = base.plusSeconds(3600).toString();
        int identityId = identity(f, "openid-surface-embed", base);
        int pageId = publishedPage(f, "Embed", identityId, base, expiresAt);
        String operatorCookie = cookieFor(f, f.operatorUid());

        RpcServer.Reply delivered = post(f, surfacePath(pageId, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"embed\"]}", operatorCookie,
                "embed-idem-1");
        eq(200, delivered.status());
        Map<String, Object> deliveredBody = body(delivered);
        @SuppressWarnings("unchecked")
        Map<String, Object> descriptor = (Map<String, Object>) deliveredBody.get("handoff_page");
        HandoffJsonSchema.validateDescriptor(descriptor);
        eq(List.of("embed"), descriptor.get("modes"));
        String deliveryRef = str(descriptor.get("delivery_ref"));
        isFalse(delivered.json().contains("exchange_code"), delivered.json());
        isFalse(delivered.json().contains("token"), delivered.json());

        RpcServer.Reply redeemed = post(f, surfacePath(pageId, "redeem"),
                "{\"delivery_ref\":\"" + deliveryRef
                        + "\",\"mode\":\"embed\",\"channel\":\"chatbox\"}",
                operatorCookie, null);
        eq(200, redeemed.status());
        assertIsolationHeaders(redeemed);
        Map<String, Object> redeemedBody = body(redeemed);
        eq(SURFACE_SCHEMA, redeemedBody.get("schema_version"));
        eq(pageId, intOf(redeemedBody.get("page_id")));
        eq(1, intOf(redeemedBody.get("version")));
        eq("embed", redeemedBody.get("mode"));
        eq(surfacePath(pageId, "embed"), redeemedBody.get("embed_url"));
        String exchangeCode = str(redeemedBody.get("exchange_code"));
        isTrue(exchangeCode != null && exchangeCode.length() >= 32,
                "embed redemption must return a one-time exchange code");
        isFalse(redeemedBody.containsKey("page_link"), "embed mode must not return a page link");
        isFalse(redeemedBody.containsKey("page_token"), "embed mode must not return a page token");
        String redeemWire = Json.stringify(redeemedBody);
        isFalse(redeemWire.contains("session"), redeemWire);
        isFalse(redeemWire.contains("csrf"), redeemWire);
        eq("consumed", f.env().read(AiHandoffDefs.DELIVERY,
                f.env().search(AiHandoffDefs.DELIVERY,
                        List.of(List.of("page_id", "=", pageId))).get(0), "state"));

        RpcServer.Reply embed = get(f, surfacePath(pageId, "embed"),
                "code=" + java.net.URLEncoder.encode(exchangeCode,
                        java.nio.charset.StandardCharsets.UTF_8), null);
        eq(200, embed.status());
        isTrue(embed.contentType().startsWith("text/html"), embed.contentType());
        eq(HandoffPageRuntime.HOST_CSP, embed.headers().get("Content-Security-Policy"));
        eq("no-store", embed.headers().get("Cache-Control"));
        eq("no-referrer", embed.headers().get("Referrer-Policy"));
        eq("nosniff", embed.headers().get("X-Content-Type-Options"));
        isTrue(embed.json().contains("sandbox=\"allow-scripts\""), "sandboxed frame");
        isFalse(embed.json().contains("allow-same-origin"), "frame must not allow same origin");
        isFalse(embed.json().contains(exchangeCode), "shell must not echo the exchange code");
        Map<String, Object> boot = bootOf(embed.json());
        eq(pageId, intOf(boot.get("page_id")));
        String sessionToken = str(boot.get("session_token"));
        String csrfToken = str(boot.get("csrf_token"));
        String basePath = str(boot.get("base_path"));
        isTrue(sessionToken != null && sessionToken.length() >= 32, "page session token");
        isTrue(csrfToken != null && csrfToken.length() >= 32, "page csrf token");
        isTrue(basePath != null && basePath.startsWith("/web/ai/handoff/" + pageId + "/"),
                String.valueOf(basePath));

        Map<String, String> describeHeaders = new LinkedHashMap<>();
        describeHeaders.put("Host", "localhost:8069");
        describeHeaders.put("Origin", "http://localhost:8069");
        describeHeaders.put("Sec-Fetch-Site", "same-origin");
        describeHeaders.put(HandoffPageRuntime.SESSION_HEADER, sessionToken);
        RpcServer.Reply describe = f.server().handleWeb("GET", basePath + "/describe", null,
                null, null, describeHeaders);
        eq(200, describe.status());
        Map<String, Object> describeBody = body(describe);
        eq(pageId, intOf(describeBody.get("page_id")));
        eq("published", describeBody.get("state"));

        int deniedBefore = (int) auditCount(f.env(), pageId, "access.denied", "denied");
        assertProblem(get(f, surfacePath(pageId, "embed"),
                "code=" + java.net.URLEncoder.encode(exchangeCode,
                        java.nio.charset.StandardCharsets.UTF_8), null),
                404, "handoff page is not available");
        assertProblem(get(f, surfacePath(pageId, "embed"), "code=invalid-code", null),
                404, "handoff page is not available");
        assertProblem(get(f, surfacePath(pageId, "embed"), null, null),
                404, "handoff page is not available");
        isTrue(auditCount(f.env(), pageId, "access.denied", "denied") >= deniedBefore + 3,
                "embed replay and invalid codes must be audited");

        int internalPage = publishedPage(f, "Internal embed", 0, base, expiresAt);
        RpcServer.Reply internalDelivered = post(f, surfacePath(internalPage, "deliver"),
                "{\"channel\":\"chatbox\",\"modes\":[\"embed\"]}", operatorCookie,
                "embed-idem-internal");
        eq(200, internalDelivered.status());
        @SuppressWarnings("unchecked")
        Map<String, Object> internalDescriptor = (Map<String, Object>) body(internalDelivered)
                .get("handoff_page");
        assertProblem(post(f, surfacePath(internalPage, "redeem"),
                "{\"delivery_ref\":\"" + internalDescriptor.get("delivery_ref")
                        + "\",\"mode\":\"embed\",\"channel\":\"chatbox\"}",
                operatorCookie, null), 404, "handoff page is not available");
        assertProblem(get(f, surfacePath(internalPage, "embed"), "code=whatever", null),
                404, "handoff page is not available");

        String pathToken = basePath.substring(basePath.lastIndexOf('/') + 1);
        assertNoSecretsInAudits(f.env(), pageId,
                List.of(exchangeCode, sessionToken, csrfToken, pathToken, deliveryRef));
    }
}
