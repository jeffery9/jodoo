package jodoo.addons.ai;

import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffDeliveryService.Redemption;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageRuntime;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffPageSessionService;
import jodoo.addons.ai.models.HandoffPageSessionService.SessionGrant;
import jodoo.addons.ai.models.HandoffResultOutboxService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.bdd.BddSupport;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.WorkerConfig;
import jodoo.core.db.DatabaseCatalog;
import jodoo.core.http.DatabaseManager;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
import jodoo.core.http.WorkerSupervisor;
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
import jodoo.core.worker.WorkerDefs;
import jodoo.core.worker.WorkerPool;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_worker_lifecycle.feature. */
public class AgentHandoffPageWorkerLifecycleBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]},"
            + "\"note\":{\"type\":\"string\"}},\"additionalProperties\":false}";
    private static final String GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"read\"],\"fields\":[\"name\"]}]}";
    private static final String ALL_TOOLS = "handoff_page_create, handoff_page_update, "
            + "handoff_page_publish, handoff_page_revoke, handoff_page_deliver";

    private record Db(String name, RegistryManager manager, Store store, ModuleManager modules,
                      Env env, RpcServer server, SessionStore sessions, int companyUid,
                      int adminUid, int operatorUid, int agentUid, int groupUid) {}

    private record Shell(String path, String cookie, String sessionToken, String csrfToken) {}

    private static Db buildDb(String name, SessionStore sessions) throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store store = new MemoryStore();
        new MetaAdmin(manager, store, EnvRecordOps.factory(manager, store));
        ModuleManager modules = new ModuleManager(manager, store);
        new ModuleMetaAdmin(manager, store, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        new MetaAdmin(manager, store, EnvRecordOps.factory(manager, store));
        Env env = new Env(manager.current(), store);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, name, currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        int operator = BddSupport.resUser(env, "operator", "Operator", company, List.of(group));
        env.create(AiDefs.AGENT, Map.of(
                "name", "handoff_agent", "description", "Managed handoff_agent",
                "message_kind", "task", "allowed_tools", ALL_TOOLS,
                "provider_name", "scripted", "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.handoff_agent", "Handoff Agent",
                company, List.of(group));
        for (String model : List.of("res.partner", "res.users", AiDefs.AGENT,
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX,
                AgentDefs.SESSION, AgentDefs.RUN, AgentDefs.MESSAGE)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "operator " + model, "model_id", modelId(env, model),
                    "group_id", group, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        RpcServer server = new RpcServer(manager, store, modules, true, true, true)
                .withAuth(sessions, "user");
        return new Db(name, manager, store, modules, env, server, sessions, company, admin,
                operator, agent, group);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Env userEnv(Db db, int uid) {
        return new Env(db.manager().current(), db.store(), uid, new AclService());
    }

    private static String doc(String marker) {
        return "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                + "<body><h1>" + marker + "</h1></body></html>";
    }

    private static String str(Object raw) { return raw == null ? null : String.valueOf(raw); }

    private static int intOf(Object raw) {
        return raw instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(raw));
    }

    private static int session(Db db, int operatorUid, Instant now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("role", "handoff_agent");
        attrs.put("on_behalf_of_uid", operatorUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        int id = svc.create(userEnv(db, db.agentUid()), "handoff checkpoint", 4, 5_000,
                "test", now.toEpochMilli(), attrs).id();
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "awaiting_human");
        vals.put("error", "awaiting human handoff");
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        db.env().write(AgentDefs.SESSION, List.of(id), vals);
        int runId = intOf(db.env().read(AgentDefs.SESSION, List.of(id), List.of("run_id"))
                .get(0).get("run_id"));
        if (runId > 0)
            db.env().write(AgentDefs.RUN, List.of(runId), Map.of("state", "awaiting_human"));
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("name", "handoff_page_create");
        pending.put("arguments_json", "{}");
        pending.put("tool_call_id", "c1");
        pending.put("sequence", 2);
        pending.put("approved", false);
        db.env().write(AgentDefs.SESSION, List.of(id),
                Map.of("pending_tool_call", Json.stringify(pending)));
        return id;
    }

    private static int publishedPage(Db db, int operatorUid, int identityId, int owningSessionId,
                                     String name, Instant now, Instant expiresAt) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "system", db.env().uid,
                null, 0, 0, owningSessionId, 0, 0, "approval", null, 0, doc(name), null,
                GRANT, APPROVAL_CONTRACT, expiresAt.toString());
        int id = HandoffPageService.createDraft(db.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(db.env(), id, HandoffLimits.defaults(), now);
        return id;
    }

    private static Map<String, Object> complete(Db db, int pageId, Instant now) throws Exception {
        return HandoffPageService.complete(userEnv(db, db.operatorUid()), pageId,
                Map.of("decision", "approve"), now);
    }

    private static Map<String, Object> outboxRow(Db db, int pageId, String kind) {
        for (Map<String, Object> row : outboxRows(db, pageId))
            if (kind.equals(row.get("kind"))) return row;
        throw new AssertionError("missing outbox row " + kind + " for page " + pageId);
    }

    private static List<Map<String, Object>> outboxRows(Db db, int pageId) {
        List<Integer> ids = db.env().search(AiHandoffDefs.OUTBOX,
                List.of(List.of("page_id", "=", pageId)));
        ids.sort(Integer::compareTo);
        return db.env().read(AiHandoffDefs.OUTBOX, ids, List.of("event_key", "kind", "state",
                "attempts", "next_attempt_at", "page_id", "owning_session_id", "delivered_at"));
    }

    private static List<Map<String, Object>> messages(Db db, int sessionId) {
        List<Integer> ids = db.env().search(AgentDefs.MESSAGE,
                List.of(List.of("session_id", "=", sessionId)));
        return db.env().read(AgentDefs.MESSAGE, ids, List.of("role", "content", "sequence"));
    }

    private static long humanMessagesContaining(Db db, int sessionId, String needle) {
        long count = 0;
        for (Map<String, Object> row : messages(db, sessionId)) {
            String role = str(row.get("role"));
            String content = str(row.get("content"));
            if ("human".equals(role) && content != null && content.contains(needle)) count++;
        }
        return count;
    }

    private static List<Integer> outboxCrons(Db db) {
        return db.env().search(WorkerDefs.IR_CRON,
                List.of(List.of("model", "=", AiHandoffDefs.OUTBOX),
                        List.of("method", "=", "action_process_due")));
    }

    private static JodooConfig workerConfig(String owner, int instances) {
        Properties props = new Properties();
        props.setProperty("server.httpEnabled", "false");
        props.setProperty("worker.enabled", "true");
        props.setProperty("worker.ownerId", owner);
        props.setProperty("worker.instances", String.valueOf(instances));
        props.setProperty("worker.maxWorkers", "2");
        props.setProperty("worker.maxPerKind", "2");
        props.setProperty("worker.pollIntervalMillis", "5");
        props.setProperty("worker.cronEnabled", "true");
        props.setProperty("worker.drainTimeoutMillis", "2000");
        return JodooConfig.plain(props);
    }

    private static void waitFor(String what, Check check, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (check.ok()) return;
            Thread.sleep(10L);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private interface Check { boolean ok() throws Exception; }

    private static int identity(Db db, String subject, Instant now) throws Exception {
        return db.env().create(AiHandoffDefs.EXTERNAL_IDENTITY, Map.of(
                "channel", "chatbox", "tenant", "app-1", "subject", subject,
                "operator_user_id", db.operatorUid(), "verification_method", "wechat_oauth",
                "verified_at", now.toString(), "active", true));
    }

    private static String tokenFor(Db db, int pageId, String channel, Instant now) throws Exception {
        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                db.env(), pageId, channel, List.of("url"), "idem-" + db.name() + "-" + pageId, now);
        Redemption redeemed = HandoffDeliveryService.redeemDelivery(userEnv(db, db.operatorUid()),
                pageId, str(descriptor.get("delivery_ref")), "url", channel, now.plusSeconds(2));
        return redeemed.pageToken();
    }

    private static String cookieFor(Db db, int uid) {
        SessionStore.Session session = db.sessions().create(uid, Map.of("uid", uid));
        return "session_id=" + session.id();
    }

    private static Map<String, String> headers(String sessionToken, String csrfToken) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("Host", "localhost:8069");
        out.put("Origin", "http://localhost:8069");
        out.put("Sec-Fetch-Site", "same-origin");
        if (sessionToken != null) out.put(HandoffPageRuntime.SESSION_HEADER, sessionToken);
        if (csrfToken != null) out.put(HandoffPageRuntime.CSRF_HEADER, csrfToken);
        return out;
    }

    private static RpcServer.Reply get(RpcServer server, String path, String cookie,
                                       Map<String, String> headers) {
        return server.handleWeb("GET", path, null, null, cookie, headers);
    }

    private static Map<String, Object> bootOf(String html) {
        Matcher matcher = Pattern.compile(
                "<script type=\"application/json\" id=\"jodoo-handoff-boot\">(.*?)</script>",
                Pattern.DOTALL).matcher(html);
        isTrue(matcher.find(), "missing boot data element");
        return Json.object(matcher.group(1));
    }

    private static Shell openShell(Db db, RpcServer server, int pageId, String token,
                                   int operatorUid) {
        String path = "/web/ai/handoff/" + pageId + "/" + token;
        String cookie = cookieFor(db, operatorUid);
        RpcServer.Reply reply = get(server, path, cookie, headers(null, null));
        eq(reply.status(), 200);
        Map<String, Object> boot = bootOf(reply.json());
        return new Shell(path, cookie, str(boot.get("session_token")),
                str(boot.get("csrf_token")));
    }

    private static Map<String, Object> problem(RpcServer.Reply reply) {
        isTrue(reply.contentType().startsWith("application/problem+json"),
                "expected problem+json, got " + reply.contentType());
        Map<String, Object> out = Json.object(reply.json());
        isTrue(out.get("type") instanceof String && !String.valueOf(out.get("type")).isBlank(),
                "missing type");
        eq(((Number) out.get("status")).intValue(), reply.status());
        isTrue(out.get("instance") instanceof String && !String.valueOf(out.get("instance")).isBlank(),
                "missing instance");
        isFalse(reply.json().contains("Exception"), "problem must not carry stack traces");
        return out;
    }

    @Test("Given a store with worker models where installing the ai addon declares one active ir.cron outbox processor, a completed handoff page whose result outbox event is due, and a second completed page whose result event is not yet due; when the host WorkerSupervisor cron pool polls; then the due event is delivered to the owning session transcript exactly once, the cron job completes and advances nextcall, the future event stays pending until its next attempt time passes, and a later poll does not duplicate the delivery")
    public void outboxCronSchedulingDeliversDueResultsAutomatically() throws Exception {
        Db db = buildDb("alpha", new SessionStore(600_000, false));
        Instant now = Instant.now();
        List<Integer> crons = outboxCrons(db);
        eq(crons.size(), 1);
        Map<String, Object> cron = db.env().read(WorkerDefs.IR_CRON, crons,
                List.of("method", "active", "interval_type", "interval_number", "state")).get(0);
        eq(cron.get("method"), "action_process_due");
        eq(cron.get("active"), true);
        eq(cron.get("interval_type"), "minutes");
        eq(intOf(cron.get("interval_number")), 1);

        int s1 = session(db, db.operatorUid(), now);
        int duePage = publishedPage(db, db.operatorUid(), 0, s1, "Due",
                now.minusSeconds(2), now.plusSeconds(7200));
        complete(db, duePage, now.minusSeconds(1));
        int s2 = session(db, db.operatorUid(), now);
        int futurePage = publishedPage(db, db.operatorUid(), 0, s2, "Future",
                now.minusSeconds(2), now.plusSeconds(7200));
        complete(db, futurePage, now.plusSeconds(3600));
        eq(outboxRow(db, duePage, "result").get("state"), "pending");
        eq(outboxRow(db, futurePage, "result").get("state"), "pending");

        WorkerSupervisor supervisor = new WorkerSupervisor(workerConfig("host-outbox", 2),
                db.manager(), db.store(), db.server(), null, null);
        supervisor.start();
        try {
            waitFor("due outbox delivery", () ->
                    "delivered".equals(outboxRow(db, duePage, "result").get("state")), 5_000L);
            Thread.sleep(100L);
            eq(outboxRow(db, futurePage, "result").get("state"), "pending");
            eq(humanMessagesContaining(db, s1, "\"type\":\"handoff_result\""), 1L);
            eq(humanMessagesContaining(db, s2, "\"type\":\"handoff_result\""), 0L);

            Map<String, Object> afterCron = db.env().read(WorkerDefs.IR_CRON, crons,
                    List.of("lastcall", "nextcall")).get(0);
            notNull("cron lastcall recorded", afterCron.get("lastcall"));
            isTrue(Instant.parse(str(afterCron.get("nextcall"))).isAfter(now),
                    "nextcall must advance after the cron run");
            List<Integer> jobs = db.env().search(WorkerDefs.JOB,
                    List.of(List.of("kind", "=", "ir.cron")));
            eq(jobs.size(), 1);
            eq(db.env().read(WorkerDefs.JOB, jobs, List.of("state")).get(0).get("state"), "done");

            db.env().write(AiHandoffDefs.OUTBOX,
                    List.of(intOf(outboxRow(db, futurePage, "result").get("id"))),
                    Map.of("next_attempt_at", now.minusSeconds(1).toString()));
            db.env().write(WorkerDefs.IR_CRON, crons,
                    Map.of("nextcall", now.minusSeconds(1).toString()));
            waitFor("future outbox delivery", () ->
                    "delivered".equals(outboxRow(db, futurePage, "result").get("state")), 5_000L);
            eq(humanMessagesContaining(db, s2, "\"type\":\"handoff_result\""), 1L);
            eq(db.env().read(AgentDefs.SESSION, List.of(s1),
                    List.of("state")).get(0).get("state"), "running");
        } finally {
            supervisor.stop();
        }

        int messageCount = messages(db, s1).size();
        Map<String, Object> replay = HandoffResultOutboxService.processDue(db.env(),
                Instant.now().plusSeconds(2));
        eq(intOf(replay.get("processed")), 0);
        eq(messages(db, s1).size(), messageCount);
        eq(intOf(outboxRow(db, duePage, "result").get("attempts")), 1);
        eq(intOf(outboxRow(db, futurePage, "result").get("attempts")), 1);
    }

    @Test("Given a store with a due handoff result outbox event and a cron worker pool with two instances sharing one queue; when the pool polls and then stops; then one cron job processes the event, the result is delivered once with a single transcript entry, and after stop a newly due outbox event is not processed")
    public void multipleWorkerInstancesProcessDueOutboxOnceAndStopCleanly() throws Exception {
        Db db = buildDb("alpha", new SessionStore(600_000, false));
        Instant now = Instant.now();
        List<Integer> crons = outboxCrons(db);
        eq(crons.size(), 1);
        int s1 = session(db, db.operatorUid(), now);
        int page1 = publishedPage(db, db.operatorUid(), 0, s1, "Multi",
                now.minusSeconds(2), now.plusSeconds(7200));
        complete(db, page1, now.minusSeconds(1));

        WorkerConfig config = WorkerConfig.builder()
                .ownerId("multi-worker")
                .instances(2)
                .maxWorkers(2)
                .maxPerKind(2)
                .pollIntervalMillis(5)
                .cronEnabled(true)
                .drainTimeoutMillis(2_000)
                .build();
        WorkerPool pool = new WorkerPool(db.manager(), db.store(), config);
        pool.start();
        try {
            waitFor("outbox delivery", () ->
                    "delivered".equals(outboxRow(db, page1, "result").get("state")), 5_000L);
            Thread.sleep(100L);
        } finally {
            pool.stop();
        }
        eq(humanMessagesContaining(db, s1, "\"type\":\"handoff_result\""), 1L);
        eq(intOf(outboxRow(db, page1, "result").get("attempts")), 1);
        List<Integer> jobs = db.env().search(WorkerDefs.JOB,
                List.of(List.of("kind", "=", "ir.cron")));
        eq(jobs.size(), 1);
        eq(db.env().read(WorkerDefs.JOB, jobs, List.of("state")).get(0).get("state"), "done");

        int s2 = session(db, db.operatorUid(), now.plusSeconds(1));
        int page2 = publishedPage(db, db.operatorUid(), 0, s2, "After stop",
                now.minusSeconds(2), now.plusSeconds(7200));
        complete(db, page2, now.plusSeconds(1));
        db.env().write(WorkerDefs.IR_CRON, crons,
                Map.of("nextcall", now.minusSeconds(1).toString()));
        Thread.sleep(150L);
        eq(outboxRow(db, page2, "result").get("state"), "pending");
        eq(humanMessagesContaining(db, s2, "\"type\":\"handoff_result\""), 0L);
    }

    @Test("Given a DatabaseManager with isolated alpha and beta databases that both install the ai addon with worker models and hold completed handoff pages, and two HTTP workers sharing alpha's store and session store; when the supervisor runs per-database cron workers and alpha credentials are presented to beta while a Page Session created on one alpha worker is used and rotated on the other; then each database's outbox is delivered only in its own store, cross-database page tokens, exchange codes, delivery references and Page Sessions are denied generically without changing page, session, exchange, delivery or outbox state in either database, and the shared Page Session works and rotates consistently across both alpha workers")
    public void databaseIsolationAndCrossWorkerPageSessions() throws Exception {
        Instant now = Instant.now();
        DatabaseCatalog.Memory catalog = new DatabaseCatalog.Memory("alpha", "beta");
        Map<String, Db> built = new LinkedHashMap<>();
        DatabaseManager dbs = new DatabaseManager(catalog, "^.*$", "", "", 8, name -> {
            try {
                Db db = buildDb(name, new SessionStore(600_000, false));
                built.put(name, db);
                return new DatabaseManager.Holder(name, db.store(), db.manager(), db.modules(),
                        new AclService(), db.server());
            } catch (Exception e) {
                throw new IllegalStateException("cannot build database " + name, e);
            }
        }, c -> null, c -> null);
        dbs.resolve("alpha");
        dbs.resolve("beta");
        Db alpha = built.get("alpha");
        Db beta = built.get("beta");
        isTrue(alpha.store() != beta.store(), "stores must be isolated");
        isTrue(alpha.manager() != beta.manager(), "registries must be isolated");

        int alphaSession = session(alpha, alpha.operatorUid(), now);
        int alphaWorkerPage = publishedPage(alpha, alpha.operatorUid(), 0, alphaSession,
                "Alpha worker", now.minusSeconds(2), now.plusSeconds(7200));
        complete(alpha, alphaWorkerPage, now.minusSeconds(1));

        int betaRuntimePage = publishedPage(beta, beta.operatorUid(), 0, 0,
                "Beta runtime", now.minusSeconds(2), now.plusSeconds(7200));
        int betaSession = session(beta, beta.operatorUid(), now);
        int betaWorkerPage = publishedPage(beta, beta.operatorUid(), 0, betaSession,
                "Beta worker", now.minusSeconds(2), now.plusSeconds(7200));
        complete(beta, betaWorkerPage, now.minusSeconds(1));
        isTrue(alphaWorkerPage != betaWorkerPage, "worker page ids must differ across databases");

        int alphaRuntimePage = publishedPage(alpha, alpha.operatorUid(), 0, 0,
                "Alpha runtime", now.minusSeconds(2), now.plusSeconds(7200));
        int alphaIdentity = identity(alpha, "openid-alpha", now);
        int alphaExternalPage = publishedPage(alpha, alpha.operatorUid(), alphaIdentity, 0,
                "Alpha external", now.minusSeconds(2), now.plusSeconds(7200));
        int betaIdentity = identity(beta, "openid-beta", now);
        int betaExternalPage = publishedPage(beta, beta.operatorUid(), betaIdentity, 0,
                "Beta external", now.minusSeconds(2), now.plusSeconds(7200));

        // Cross-database page token is denied generically.
        String betaRuntimeToken = tokenFor(beta, betaRuntimePage, "web", now);
        String alphaToken = tokenFor(alpha, alphaRuntimePage, "web", now);
        RpcServer.Reply crossToken = get(beta.server(),
                "/web/ai/handoff/" + betaRuntimePage + "/" + alphaToken + "/describe",
                cookieFor(beta, beta.operatorUid()), headers(null, null));
        eq(crossToken.status(), 404);
        Map<String, Object> crossBody = problem(crossToken);
        eq(crossBody.get("type"), "urn:jodoo:problem:handoff/not-found");
        isFalse(crossToken.json().contains("Alpha worker"), "no page content in denial");

        // Cross-database exchange code is denied without consuming the source code.
        String alphaCode = HandoffPageSessionService.issueExchange(alpha.env(),
                alphaExternalPage, "chatbox", alphaIdentity, now);
        throwsOf(IllegalArgumentException.class, () ->
                HandoffPageSessionService.redeemExchange(beta.env(), betaExternalPage,
                        alphaCode, now.plusSeconds(3)));
        eq(str(alpha.env().read(AiHandoffDefs.EXCHANGE,
                alpha.env().search(AiHandoffDefs.EXCHANGE,
                        List.of(List.of("page_id", "=", alphaExternalPage))),
                List.of("state")).get(0).get("state")), "active");
        isTrue(beta.env().search(AiHandoffDefs.EXCHANGE, List.of()).isEmpty(),
                "beta must not hold alpha exchange codes");

        // Cross-database delivery reference is denied without consuming the source reference.
        Map<String, Object> alphaDescriptor = HandoffDeliveryService.deliverToBoundOperator(
                alpha.env(), alphaRuntimePage, "web", List.of("url"), "idem-cross", now);
        String alphaRef = str(alphaDescriptor.get("delivery_ref"));
        int betaDeliveries = beta.env().search(AiHandoffDefs.DELIVERY, List.of()).size();
        throwsOf(IllegalArgumentException.class, () ->
                HandoffDeliveryService.redeemDelivery(userEnv(beta, beta.operatorUid()),
                        betaRuntimePage, alphaRef, "url", "web", now.plusSeconds(2)));
        eq(beta.env().search(AiHandoffDefs.DELIVERY, List.of()).size(), betaDeliveries);
        List<Integer> alphaDeliveries = alpha.env().search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", alphaRuntimePage)));
        eq(alpha.env().read(AiHandoffDefs.DELIVERY, alphaDeliveries, List.of("state"))
                .stream().filter(r -> "active".equals(r.get("state"))).count(), 1L);

        // Cross-database Page Session is denied generically on the beta runtime.
        String betaExternalToken = tokenFor(beta, betaExternalPage, "chatbox", now);
        SessionGrant alphaExternalGrant = HandoffPageSessionService.createSession(alpha.env(),
                alphaExternalPage, "chatbox", alphaIdentity, now.plusSeconds(1));
        RpcServer.Reply crossSession = get(beta.server(),
                "/web/ai/handoff/" + betaExternalPage + "/" + betaExternalToken + "/describe",
                null, headers(alphaExternalGrant.sessionToken(), alphaExternalGrant.csrfToken()));
        eq(crossSession.status(), 404);
        Map<String, Object> crossSessionBody = problem(crossSession);
        eq(crossSessionBody.get("type"), "urn:jodoo:problem:handoff/not-found");
        isTrue(beta.env().search(AiHandoffDefs.SESSION,
                List.of(List.of("page_id", "=", betaExternalPage))).isEmpty(),
                "beta must not hold alpha Page Sessions");
        eq(alpha.env().search(AiHandoffDefs.SESSION,
                List.of(List.of("page_id", "=", alphaExternalPage))).size(), 1);

        // Two HTTP workers of the same database share the Page Session and the HTTP session store.
        RpcServer workerB = new RpcServer(alpha.manager(), alpha.store(), alpha.modules(),
                true, true, true).withAuth(alpha.sessions(), "user");
        isTrue(alpha.server().sessions() == alpha.sessions()
                && workerB.sessions() == alpha.sessions(), "one HTTP session store per worker role");
        Shell shell = openShell(alpha, alpha.server(), alphaRuntimePage, alphaToken,
                alpha.operatorUid());
        RpcServer.Reply onB = get(workerB, shell.path() + "/describe", shell.cookie(),
                headers(shell.sessionToken(), shell.csrfToken()));
        eq(onB.status(), 200);
        SessionGrant rotated = HandoffPageSessionService.rotateSession(
                userEnv(alpha, alpha.operatorUid()), alphaRuntimePage, shell.sessionToken(),
                shell.csrfToken(), "http://localhost:8069", "http://localhost:8069",
                "same-origin", now.plusSeconds(2));
        RpcServer.Reply oldOnA = get(alpha.server(), shell.path() + "/describe",
                shell.cookie(), headers(shell.sessionToken(), shell.csrfToken()));
        eq(oldOnA.status(), 404);
        problem(oldOnA);
        RpcServer.Reply newOnA = get(alpha.server(), shell.path() + "/describe",
                shell.cookie(), headers(rotated.sessionToken(), rotated.csrfToken()));
        eq(newOnA.status(), 200);
        List<Map<String, Object>> alphaSessions = alpha.env().read(AiHandoffDefs.SESSION,
                alpha.env().search(AiHandoffDefs.SESSION,
                        List.of(List.of("page_id", "=", alphaRuntimePage))),
                List.of("state"));
        eq(alphaSessions.stream().filter(r -> "active".equals(r.get("state"))).count(), 1L);
        eq(alphaSessions.stream().filter(r -> "revoked".equals(r.get("state"))).count(), 1L);

        // The host supervisor runs per-database cron workers and each outbox stays in its store.
        WorkerSupervisor supervisor = new WorkerSupervisor(workerConfig("host-multi-db", 1),
                alpha.manager(), alpha.store(), alpha.server(), null, dbs);
        isTrue(supervisor.databaseWorkers().containsKey("beta"),
                "beta must get a per-database cron worker");
        isFalse(supervisor.databaseWorkers().containsKey("alpha"),
                "alpha is the primary store and must not be duplicated");
        supervisor.start();
        try {
            waitFor("alpha outbox delivery", () ->
                    "delivered".equals(outboxRow(alpha, alphaWorkerPage, "result").get("state")),
                    5_000L);
            waitFor("beta outbox delivery", () ->
                    "delivered".equals(outboxRow(beta, betaWorkerPage, "result").get("state")),
                    5_000L);
            Thread.sleep(100L);
        } finally {
            supervisor.stop();
        }
        eq(outboxRows(alpha, alphaWorkerPage).size(), 1);
        eq(outboxRows(beta, betaWorkerPage).size(), 1);
        eq(humanMessagesContaining(alpha, alphaSession, "\"type\":\"handoff_result\""), 1L);
        eq(humanMessagesContaining(beta, betaSession, "\"type\":\"handoff_result\""), 1L);
        eq(humanMessagesContaining(alpha, alphaSession, "\"page_id\":" + alphaWorkerPage), 1L);
        eq(humanMessagesContaining(beta, betaSession, "\"page_id\":" + betaWorkerPage), 1L);
        eq(humanMessagesContaining(alpha, alphaSession, "\"page_id\":" + betaWorkerPage), 0L);
        eq(humanMessagesContaining(beta, betaSession, "\"page_id\":" + alphaWorkerPage), 0L);
        isTrue(alpha.store().ids(AiHandoffDefs.OUTBOX).size() == 1
                && beta.store().ids(AiHandoffDefs.OUTBOX).size() == 1,
                "each store keeps only its own outbox events");
    }
}
