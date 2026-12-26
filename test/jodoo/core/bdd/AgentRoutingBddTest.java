package jodoo.core.bdd;

import jodoo.core.agent.AgentMessageRouter;
import jodoo.core.agent.AgentRoleService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.HttpGatewayChannel;
import jodoo.core.message.MessageChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R47 first-class internal agent users and message routing. */
public class AgentRoutingBddTest {
    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;
        final MessageService messages;

        Runtime() throws Exception {
            List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
            BddSupport.resCompany(root, "Host", BddSupport.resCurrency(root, "USD", "$"));
            messages = new MessageService(0, 0);
        }
    }

    private static ModelProvider text(String content) {
        return (system, messages, tools) -> ModelProvider.text(content);
    }

    private static AiAgentSpec salesRole(List<String> tools) {
        return new AiAgentSpec("sales_agent", "Sales triage agent", "task", "sales",
                "res.partner", null, tools);
    }

    private static Registry publishRoles(Runtime r, AiAgentSpec... specs) {
        return r.mgr.setModuleDefs(List.of(), Map.of(),
                new AiContributions(List.of(), List.of(), List.of(specs)));
    }

    private static HttpGatewayChannel signedChannel() {
        return new HttpGatewayChannel("gw", "webhook", "http://127.0.0.1/in", "s3cr3t",
                null, Map.of(), 1_000);
    }

    private static String signedBody(String id, String key, String domain, String model,
                                     String extra) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", id);
        body.put("from", "external-agent");
        body.put("subject", "task");
        body.put("body", "Please handle this request");
        body.put("idempotency_key", key);
        body.put("message_kind", "task");
        body.put("domain", domain);
        if (model != null) body.put("model", model);
        if (extra != null) {
            Map<String, Object> parsed = Json.object(extra);
            body.putAll(parsed);
        }
        return Json.stringify(body);
    }

    private static MessageEnvelope envelope(String id, String key, String kind, String domain,
                                            String model, Map<String, Object> metadata) {
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("message_kind", kind);
        if (domain != null) safe.put("domain", domain);
        if (model != null) safe.put("model", model);
        if (metadata != null) safe.putAll(metadata);
        return new MessageEnvelope(id, MessageEnvelope.Direction.INBOUND, "gw", List.of(),
                "external-agent", kind, "Please handle this request", safe, key, null);
    }

    private static int runByEnvelope(Env env, String key) {
        List<Integer> ids = env.search(AgentDefs.RUN,
                List.of(List.of("envelope_id", "=", key)));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    private static List<Map<String, Object>> runs(Env env) {
        List<Integer> ids = env.search(AgentDefs.RUN, List.of());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : env.read(AgentDefs.RUN, ids, List.of())) out.add(row);
        return out;
    }

    private static AccessControl denyWrite(String model) {
        return new AccessControl() {
            @Override public void checkModel(Env env, String m, String mode) {
                if (model.equals(m) && "write".equals(mode))
                    throw new IllegalStateException("ACL denied write on " + m);
            }
            @Override public void checkFields(Env env, String m, Collection<String> fields, String mode) { }
            @Override public Set<String> visibleFields(Env env, String m) { return Set.of(); }
            @Override public void checkRecords(Env env, String m, Collection<Integer> ids, String mode) { }
            @Override public void checkCreate(Env env, String m, int id) { }
            @Override public List<Object> ruleDomain(Env env, String m, String mode) { return List.of(); }
        };
    }

    @Test("Given a published generation-scoped agent role and a signed webhook channel; when an external agent sends a signed message; then the message routes to the internal agent user with an audited run, envelope id and message-level acknowledgement")
    public void signedWebhookRoutesToInternalAgent() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishRoles(r, salesRole(List.of("search_read", "metadata")));
        Env env = new Env(reg, r.store);
        HttpGatewayChannel channel = signedChannel();
        r.messages.register(channel);
        r.messages.addRouter(new AgentMessageRouter((e, s) -> text("Found 0 partners")));

        String body = signedBody("msg-1", "key-1", "sales", "res.partner", null);
        DeliveryReceipt receipt = channel.ingestWebhook(env, r.messages, body,
                HttpGatewayChannel.sign(body, "s3cr3t"));
        eq(receipt.status(), DeliveryReceipt.Status.RECEIVED);
        int agentUid = AgentRoleService.uidFor(env, "sales_agent");
        isTrue(agentUid > 0, "dedicated res.users principal provisioned");
        eq(env.read(ResDefs.RES_USERS, agentUid, "login"), "agent.sales_agent");
        int runId = runByEnvelope(env, "key-1");
        isTrue(runId > 0, "audited ai.agent.run carries envelope id");
        eq(env.read(AgentDefs.RUN, runId, "agent"), "sales_agent");
        eq(env.read(AgentDefs.RUN, runId, "uid"), agentUid);
        eq(env.read(AgentDefs.RUN, runId, "state"), "done");
        Object sid = env.read(AgentDefs.RUN, runId, "session_id");
        isTrue(sid instanceof Number, "session linked");
        Map<String, Object> session = env.read(AgentDefs.SESSION, List.of(((Number) sid).intValue()),
                List.of("role", "envelope_id", "uid")).get(0);
        eq(session.get("role"), "sales_agent");
        eq(session.get("envelope_id"), "key-1");
        eq(session.get("uid"), agentUid);
        Map<String, Object> ack = AgentMessageRouter.ack(env, runId);
        eq(ack.get("status"), "accepted");
        eq(ack.get("agent"), "sales_agent");
        eq(ack.get("summary"), "Found 0 partners");
        String wire = Json.stringify(ack);
        isFalse(wire.contains("tool_calls"), "no tool schemas in ack");
        isFalse(wire.contains("search_read"), "no internal tool catalog in ack");
        isFalse(wire.contains("messages"), "no transcript internals in ack");
    }

    @Test("Given an internal agent role and a registered inbound router; when the same envelope id is routed twice; then only one run and one durable session are created; when an unroutable or forged-identity envelope is routed; then it dead-letters with unchanged generation and data")
    public void deduplicationAndDeadLetter() throws Exception {
        Runtime r = new Runtime();
        publishRoles(r, salesRole(List.of("metadata")));
        Env env = new Env(r.mgr.current(), r.store);
        AgentMessageRouter router = new AgentMessageRouter((e, s) -> text("ok"));
        r.messages.addRouter(router);
        long generation = r.mgr.current().generation;
        int denied = env.search("res.partner", List.of(List.of("name", "=", "Denied"))).size();

        MessageEnvelope valid = envelope("msg-1", "key-dup", "task", "sales", "res.partner", Map.of());
        router.route(env, valid);
        router.route(env, valid);
        eq(runs(env).size(), 1);
        eq(r.store.ids(AgentDefs.SESSION).size(), 1);

        MessageEnvelope unknown = envelope("msg-2", "key-unknown", "task", "legal", "res.partner", Map.of());
        router.route(env, unknown);
        eq(AgentMessageRouter.deadLetters(env).size(), 1);
        eq(AgentMessageRouter.deadLetters(env).get(0).get("reason"), "unroutable");

        MessageEnvelope forged = envelope("msg-3", "key-forged", "task", "sales", "res.partner",
                Map.of("uid", "1", "tool_calls", "create", "sudo", "true"));
        router.route(env, forged);
        eq(runs(env).size(), 2);
        eq(env.search("res.partner", List.of(List.of("name", "=", "Denied"))).size(), denied);
        eq(r.mgr.current().generation, generation);
        int forgedRun = runByEnvelope(env, "key-forged");
        isTrue(forgedRun > 0);
        eq(env.read(AgentDefs.RUN, forgedRun, "uid"), AgentRoleService.uidFor(env, "sales_agent"));
        List<Map<String, Object>> sessionMessages = env.read(AgentDefs.MESSAGE, env.search(
                AgentDefs.MESSAGE, List.of(List.of("session_id", "=", env.read(AgentDefs.RUN,
                        forgedRun, "session_id")))), List.of("role"));
        for (Map<String, Object> m : sessionMessages)
            isFalse("tool".equals(m.get("role")), "forged tool call never executed");
    }

    @Test("Given an internal agent role restricted to an allowlist of tools; when an external message tries to forge a uid or request a tool call; then no tool catalog is exposed and no business write occurs; when the agent user or the delegating human lacks write access; then the delegated write is denied without sudo elevation")
    public void toolAllowlistAndAclIntersection() throws Exception {
        Runtime r = new Runtime();
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int sysGroup = BddSupport.resGroup(r.root, "System", null);
        XmlIds.register(r.root, "base", "group_system", ResDefs.RES_GROUPS, sysGroup, true);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(sysGroup));
        int human = BddSupport.resUser(r.root, "human", "Human", company, List.of(group));
        AclService acl = new AclService();
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent acl test", "model_id", BddSupport.modelId(r.root, "res.partner"),
                "perm_read", true, "active", true));
        Registry reg = publishRoles(r, salesRole(List.of("create", "search_read")));
        Env root = new Env(reg, r.store);
        AgentMessageRouter router = new AgentMessageRouter((e, s) -> (system, messages, tools) -> {
            isFalse(tools.size() > 2, "role tool subset exposed");
            return new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                    "create", "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Denied\"}}")));
        });
        int denied = root.search("res.partner", List.of(List.of("name", "=", "Denied"))).size();

        // Delegating human ACL ∩ agent ACL: agent lacks perm_write in ir.model.access.
        router.route(new Env(reg, r.store, human, acl),
                envelope("msg-1", "key-acl", "task", "sales", "res.partner", Map.of()));
        eq(root.search("res.partner", List.of(List.of("name", "=", "Denied"))).size(), denied);
        int runId = runByEnvelope(root, "key-acl");
        isTrue(runId > 0);
        Map<String, Object> session = root.read(AgentDefs.SESSION,
                List.of(((Number) root.read(AgentDefs.RUN, runId, "session_id")).intValue()),
                List.of("on_behalf_of_uid", "uid")).get(0);
        eq(session.get("on_behalf_of_uid"), human);
        eq(session.get("uid"), AgentRoleService.uidFor(root, "sales_agent"));

        // Agent user ACL grants write, but the delegating human Env denies it.
        r.root.write(AclDefs.IR_MODEL_ACCESS,
                r.root.search(AclDefs.IR_MODEL_ACCESS, List.of()), Map.of("perm_write", true));
        router.route(new Env(reg, r.store, human,
                        AgentRoleService.intersect(acl, denyWrite("res.partner"))),
                envelope("msg-2", "key-human-denied", "task", "sales", "res.partner", Map.of()));
        eq(root.search("res.partner", List.of(List.of("name", "=", "Denied"))).size(), denied);

        String rpcServer = Files.readString(Path.of("src/jodoo/core/http/RpcServer.java"));
        isFalse(rpcServer.contains("ai_tools_list"), "no external tool discovery RPC");
        isFalse(rpcServer.contains("ai_tool_execute"), "no external direct tool invocation RPC");
    }

    @Test("Given two overlapping agent roles or a failing provider; when an ambiguous or failing message is routed; then ambiguous messages dead-letter and failing runs pause for human handoff with a message-level acknowledgement")
    public void ambiguousAndFailingRuns() throws Exception {
        Runtime r = new Runtime();
        publishRoles(r, salesRole(List.of("metadata")),
                new AiAgentSpec("support_agent", "Support triage", "task", "sales",
                        "res.partner", null, List.of("read")));
        Env env = new Env(r.mgr.current(), r.store);
        AgentMessageRouter router = new AgentMessageRouter((e, s) -> text("ok"));
        r.messages.addRouter(router);
        long generation = r.mgr.current().generation;

        router.route(env, envelope("msg-1", "key-ambiguous", "task", "sales", "res.partner", Map.of()));
        eq(runs(env).size(), 0);
        eq(AgentMessageRouter.deadLetters(env).size(), 1);
        eq(AgentMessageRouter.deadLetters(env).get(0).get("reason"), "ambiguous");
        eq(r.mgr.current().generation, generation);

        publishRoles(r, salesRole(List.of("metadata")));
        Env next = new Env(r.mgr.current(), r.store);
        AgentMessageRouter failing = new AgentMessageRouter((e, s) ->
                (system, messages, tools) -> { throw new IllegalStateException("provider down"); });
        r.messages.addRouter(failing);
        failing.route(next, envelope("msg-2", "key-fail", "task", "sales", "res.partner", Map.of()));
        int runId = runByEnvelope(next, "key-fail");
        isTrue(runId > 0);
        eq(next.read(AgentDefs.RUN, runId, "state"), "awaiting_human");
        Map<String, Object> ack = AgentMessageRouter.ack(next, runId);
        eq(ack.get("status"), "awaiting_human");
        isFalse(Json.stringify(ack).contains("provider down"), "no raw exception in ack");
    }

    @Test("Given an installed agent role with a provisioned agent user; when the role contribution is withdrawn in a new generation; then the dedicated agent user is removed and subsequent messages dead-letter")
    public void uninstallWithdrawsAgentUserAndRouting() throws Exception {
        Runtime r = new Runtime();
        publishRoles(r, salesRole(List.of("metadata")));
        Env env = new Env(r.mgr.current(), r.store);
        AgentMessageRouter router = new AgentMessageRouter((e, s) -> text("ok"));
        r.messages.addRouter(router);
        MessageEnvelope msg = envelope("msg-1", "key-1", "task", "sales", "res.partner", Map.of());
        router.route(env, msg);
        int agentUid = AgentRoleService.uidFor(env, "sales_agent");
        isTrue(agentUid > 0, "agent user provisioned while installed");
        eq(runs(env).size(), 1);

        Registry withdrawn = publishRoles(r);
        Env next = new Env(withdrawn, r.store);
        eq(next.reg.ai.roles().size(), 0);
        router.route(next, envelope("msg-2", "key-2", "task", "sales", "res.partner", Map.of()));
        eq(AgentRoleService.uidFor(next, "sales_agent"), 0);
        eq(runs(next).size(), 1);
        eq(AgentMessageRouter.deadLetters(next).size(), 1);
        eq(AgentMessageRouter.deadLetters(next).get(0).get("reason"), "unroutable");
    }

    @Test("Given a host webhook composition with ai.enabled; when an unroutable inbound message is ingested through the composed message service; then the production router dead-letters it without external egress")
    public void hostCompositionInstallsInternalAgentRouter() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.baseModels());
        defs.addAll(jodoo.core.message.WebhookDefs.defs());
        defs.addAll(jodoo.core.bus.BusDefs.defs());
        RegistryManager mgr = RegistryPresets.withResModels(defs);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        jodoo.core.config.ServerConfig cfg = jodoo.core.config.ServerConfig.builder()
                .aiEnabled(true).aiEndpoint("http://127.0.0.1/chat/completions")
                .aiModel("demo").build();
        jodoo.host.WebhookComposition.Composition composed =
                jodoo.host.WebhookComposition.compose(mgr, store, "host-key", cfg);
        composed.messages().ingestInternal(root,
                envelope("msg-host", "key-host", "task", "none", null, Map.of()));
        eq(AgentMessageRouter.deadLetters(root).size(), 1);
        eq(AgentMessageRouter.deadLetters(root).get(0).get("reason"), "unroutable");
    }
}
