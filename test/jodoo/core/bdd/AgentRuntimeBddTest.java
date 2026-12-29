package jodoo.core.bdd;

import com.sun.net.httpserver.HttpServer;
import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AiTool;
import jodoo.core.agent.ModelProvider;
import jodoo.core.agent.OpenAiModelProvider;
import jodoo.core.agent.ToolRegistry;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.ApiTokenService;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R21 built-in LLM-agnostic agent runtime. */
public class AgentRuntimeBddTest {
    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;

        Runtime() throws Exception {
            List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
        }
    }

    private static ModelProvider scripted(List<ModelProvider.Reply> replies) {
        AtomicInteger index = new AtomicInteger();
        return (system, messages, tools) -> {
            int i = index.getAndIncrement();
            return i < replies.size() ? replies.get(i) : ModelProvider.text("finished");
        };
    }

    @Test("Given default server configuration; when I request an agent model provider; then the runtime refuses without ai.enabled and an endpoint")
    public void disabledByDefaultAndValidated() {
        throwsOf(IllegalArgumentException.class, () -> AgentService.provider(ServerConfig.defaults()));
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder()
                .aiEnabled(true).aiEndpoint("not-a-url").build());
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder()
                .aiEnabled(true).aiEndpoint("http://127.0.0.1/chat/completions")
                .aiMaxIterations(0).build());
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        notNull(AgentService.provider(cfg));
        eq(cfg.aiMaxIterations(), 8);
    }

    @Test("Given a deterministic fake model provider; when it requests search_read then returns a final answer; then the tool executes on Env and the transcript stores each role")
    public void toolCallsAndTranscript() throws Exception {
        Runtime r = new Runtime();
        int id = r.root.create("res.partner", Map.of("name", "Acme"));
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("search_read",
                        "{\"model\":\"res.partner\",\"domain\":[[\"name\",\"=\",\"Acme\"]],\"fields\":[\"name\"]}"))),
                ModelProvider.text("Found Acme")));
        AgentLoop.Result result = AgentService.run(r.root, "Find Acme", provider, 4, 5_000);
        eq(result.status(), "done");
        eq(result.output(), "Found Acme");
        eq(result.iterations(), 2);
        size(result.steps(), 1);
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("Acme"),
                String.valueOf(result.steps()));
        isFalse(String.valueOf(result.steps().get(0).get("result")).contains("invalid domain term"),
                String.valueOf(result.steps()));
        eq(r.root.read(AgentDefs.RUN, result.runId(), "state"), "done");
        Map<String, Object> inspect = AgentService.inspect(r.root, result.runId());
        List<?> msgs = (List<?>) inspect.get("messages");
        eq(msgs.size(), 4);
        eq(((Map<?, ?>) msgs.get(0)).get("role"), "user");
        eq(((Map<?, ?>) msgs.get(1)).get("role"), "assistant");
        eq(((Map<?, ?>) msgs.get(2)).get("role"), "tool");
        eq(((Map<?, ?>) msgs.get(3)).get("role"), "assistant");
        eq(r.root.read("res.partner", id, "name"), "Acme");
    }

    @Test("Given a deterministic fake model provider; when it calls an unknown tool or an ACL-denied model; then errors are tool results without sudo bypass")
    public void toolAllowlistAclAndProviderErrors() throws Exception {
        Runtime r = new Runtime();
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int sysGroup = BddSupport.resGroup(r.root, "System", null);
        XmlIds.register(r.root, "base", "group_system", jodoo.core.res.ResDefs.RES_GROUPS, sysGroup, true);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(sysGroup));
        int plain = BddSupport.resUser(r.root, "plain", "Plain", company, List.of(group));
        AclService acl = new AclService();
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent tool test", "model_id", BddSupport.modelId(r.root, "res.partner"),
                "perm_read", true, "active", true));
        Env user = new Env(r.mgr.current(), r.store, plain, acl);

        int before = r.store.ids("res.partner").size();
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(
                        new ModelProvider.ToolCall("execute_python", "{}"),
                        new ModelProvider.ToolCall("create",
                                "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Denied\"}}"))),
                ModelProvider.text("recovered")));
        AgentLoop.Result result = AgentService.run(user, "Probe", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 2);
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("unknown tool"),
                String.valueOf(result.steps()));
        isTrue(String.valueOf(result.steps().get(1).get("result")).contains("error"),
                String.valueOf(result.steps()));
        eq(r.store.ids("res.partner").size(), before);

        AgentLoop.Result failed = AgentService.run(r.root, "Fail",
                (system, messages, tools) -> { throw new IllegalStateException("provider down"); },
                2, 5_000);
        eq(failed.status(), "error");
        eq(failed.output(), "provider down");
        eq(r.root.read(AgentDefs.RUN, failed.runId(), "state"), "error");
    }

    @Test("Given a provider that never finishes; when iteration or timeout bounds are reached; then the loop stops deterministically")
    public void iterationAndTimeoutBounds() throws Exception {
        Runtime r = new Runtime();
        ModelProvider loop = (system, messages, tools) -> new ModelProvider.Reply("",
                List.of(new ModelProvider.ToolCall("metadata", "{\"model\":\"res.partner\"}")));
        AgentLoop.Result bounded = AgentService.run(r.root, "Loop", loop, 3, 5_000);
        eq(bounded.status(), "max_iterations");
        eq(bounded.iterations(), 3);
        eq(r.root.read(AgentDefs.RUN, bounded.runId(), "iterations"), 3);

        ModelProvider slow = (system, messages, tools) -> {
            Thread.sleep(250);
            return ModelProvider.text("too late");
        };
        AgentLoop.Result expired = AgentService.run(r.root, "Slow", slow, 8, 50);
        eq(expired.status(), "timeout");
    }

    @Test("Given a local loopback /chat/completions endpoint; when the OpenAI-compatible provider completes; then tool calls and text content are parsed")
    public void openAiProviderLoopback() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> auth = new ArrayList<>();
        List<String> body = new ArrayList<>();
        server.createContext("/chat/completions", ex -> {
            auth.add(ex.getRequestHeaders().getFirst("Authorization"));
            body.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = ("{\"choices\":[{\"message\":{\"content\":\"Checking\",\"tool_calls\":["
                    + "{\"function\":{\"name\":\"metadata\",\"arguments\":\"{\\\"model\\\":\\\"res.partner\\\"}\"}}]}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            OpenAiModelProvider provider = new OpenAiModelProvider(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions",
                    "demo-model", "secret-key", 5_000);
            ModelProvider.Reply reply = provider.complete("system",
                    List.of(new ModelProvider.Message("user", "hi")),
                    new ToolRegistry(RegistryPresets.withResModels(Fixtures.resCompatibleModels())
                            .current()).specs());
            eq(reply.content(), "Checking");
            eq(reply.toolCalls().size(), 1);
            eq(reply.toolCalls().get(0).name(), "metadata");
            eq(Json.object(reply.toolCalls().get(0).argumentsJson()).get("model"), "res.partner");
            eq(auth.get(0), "Bearer secret-key");
            isTrue(body.get(0).contains("demo-model"), body.get(0));
            isTrue(body.get(0).contains("search_read"), body.get(0));
        } finally {
            server.stop(0);
        }
    }

    @Test("Given a local loopback /chat/completions endpoint and a scripted tool call; when the provider completes a request carrying an assistant tool call and a tool result; then the wire includes tool_calls with the call id and tool_call_id on the result turn")
    public void openAiProviderRoundTripsToolCallIds() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> body = new ArrayList<>();
        server.createContext("/chat/completions", ex -> {
            body.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = ("{\"choices\":[{\"message\":{\"content\":null,\"tool_calls\":["
                    + "{\"id\":\"call-1\",\"function\":{\"name\":\"metadata\","
                    + "\"arguments\":\"{\\\"model\\\":\\\"res.partner\\\"}\"}}]}}]}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            OpenAiModelProvider provider = new OpenAiModelProvider(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions",
                    "demo-model", "", 5_000);
            ModelProvider.ToolCall requested = new ModelProvider.ToolCall("call-1",
                    "metadata", "{\"model\":\"res.partner\"}");
            ModelProvider.Reply reply = provider.complete("system", List.of(
                    new ModelProvider.Message("user", "hi"),
                    new ModelProvider.Message("assistant", "", null, List.of(requested)),
                    new ModelProvider.Message("tool", "{}", "call-1", List.of())), List.of());
            eq(reply.toolCalls().size(), 1);
            eq(reply.toolCalls().get(0).id(), "call-1");
            isTrue(body.get(0).contains("\"tool_calls\""), body.get(0));
            isTrue(body.get(0).contains("\"tool_call_id\":\"call-1\""), body.get(0));
            isTrue(body.get(0).contains("\"id\":\"call-1\""), body.get(0));
        } finally {
            server.stop(0);
        }
    }

    @Test("Given a registry with res.partner rows and a scripted tool call; when the agent calls search_read with a nested equality domain; then only the matching row is returned and no invalid domain term is reported")
    public void nestedDomainReachesSearchRead() throws Exception {
        Runtime r = new Runtime();
        r.root.create("res.partner", Map.of("name", "Acme"));
        r.root.create("res.partner", Map.of("name", "Other"));
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("search_read",
                        "{\"model\":\"res.partner\",\"domain\":[[\"name\",\"=\",\"Acme\"]],"
                                + "\"fields\":[\"name\"]}"))),
                ModelProvider.text("done")));
        AgentLoop.Result result = AgentService.run(r.root, "Find Acme", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 1);
        String toolResult = String.valueOf(result.steps().get(0).get("result"));
        isFalse(toolResult.contains("invalid domain term"), toolResult);
        isFalse(toolResult.contains("error"), toolResult);
        isTrue(toolResult.contains("Acme"), toolResult);
        isFalse(toolResult.contains("Other"), toolResult);
    }

    @Test("Given an addon contributing one AI tool, one AI provider and agent skills; when the addon is installed and then uninstalled; then the registry generation carries the contributions only while installed")
    public void addonAiContributionsFollowGeneration() throws Exception {
        Runtime r = new Runtime();
        ModuleManager modules = new ModuleManager(r.mgr, r.store);
        modules.register(AddonPackage.manifest("base"));
        modules.register(AddonPackage.manifest("web"));
        modules.register(AddonPackage.manifest("ai"));
        isTrue(r.mgr.current().ai.tools().isEmpty(), "no contributions before install");
        modules.install("ai");
        Registry installed = r.mgr.current();
        eq(installed.ai.tools().size(), 13);
        eq(installed.ai.tools().get(0).name(), "partner_count");
        eq(installed.ai.tools().get(1).name(), "handoff_page_create");
        eq(installed.ai.tools().get(5).name(), "handoff_page_deliver");
        eq(installed.ai.tools().get(6).name(), "handoff_page_replace");
        eq(installed.ai.tools().get(7).name(), "handoff_identity_verification_start");
        eq(installed.ai.tools().get(11).name(), "handoff_identity_verification_abort");
        eq(installed.ai.tools().get(12).name(), "handoff_page_delivery_status");
        eq(installed.ai.providers().size(), 1);
        eq(installed.ai.providers().get(0).name(), "scripted");
        eq(installed.ai.skills().size(), 2);
        eq(installed.ai.skills().get(0).name(), "partner_review");
        modules.uninstall("ai");
        isTrue(r.mgr.current().ai.tools().isEmpty(), "tool withdrawn on uninstall");
        isTrue(r.mgr.current().ai.providers().isEmpty(), "provider withdrawn on uninstall");
        isTrue(r.mgr.current().ai.skills().isEmpty(), "skills withdrawn on uninstall");
        eq(installed.ai.tools().size(), 13);
        eq(installed.ai.providers().size(), 1);
        eq(installed.ai.skills().size(), 2);
    }

    @Test("Given an installed addon contributing a scripted provider and a read-only AI tool; when the agent runtime starts a run that calls the contributed tool; then the contributed provider is used, the tool executes on the caller Env and the transcript is persisted")
    public void addonProviderAndToolDriveAgentRun() throws Exception {
        Runtime r = new Runtime();
        ModuleManager modules = new ModuleManager(r.mgr, r.store);
        modules.register(AddonPackage.manifest("base"));
        modules.register(AddonPackage.manifest("web"));
        modules.register(AddonPackage.manifest("ai"));
        modules.install("ai");
        Env env = new Env(r.mgr.current(), r.store);
        env.create("res.partner", Map.of("name", "Acme"));
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        ModelProvider contributed = AgentService.provider(env, cfg);
        isFalse(contributed instanceof OpenAiModelProvider, "addon provider takes precedence");
        AgentLoop.Result result = AgentService.start(env, "Count partners", cfg);
        eq(result.status(), "done");
        eq(result.output(), "addon provider done");
        eq(result.iterations(), 2);
        size(result.steps(), 1);
        eq(result.steps().get(0).get("tool"), "partner_count");
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("1"),
                String.valueOf(result.steps().get(0).get("result")));
        Map<String, Object> inspect = AgentService.inspect(env, result.runId());
        List<?> msgs = (List<?>) inspect.get("messages");
        eq(msgs.size(), 4);
        eq(((Map<?, ?>) msgs.get(2)).get("tool_name"), "partner_count");
        eq(env.read(AgentDefs.RUN, result.runId(), "state"), "done");
    }

    @Test("Given an addon contributing duplicate or conflicting names and a factory returning a non-provider; when contributions are published or the provider is resolved; then every attempt is rejected without changing the generation")
    public void hostileAiContributionsAreRejected() {
        AiToolSpec tool = new AiToolSpec("partner_count", "Count partners", Map.of(),
                Set.of(), (AiToolSpec.Handler) (e, a) -> 1);
        throwsOf(IllegalArgumentException.class,
                () -> new AiContributions(List.of(tool, tool), List.of()));
        Registry shadowed = Registry.compose(9L, List.of(), Map.of(),
                new AiContributions(List.of(new AiToolSpec("search_read", "Shadow", Map.of(),
                        Set.of(), (AiToolSpec.Handler) (e, a) -> 0)), List.of()));
        throwsOf(IllegalArgumentException.class, () -> new ToolRegistry(shadowed));
        Registry alien = Registry.compose(10L, List.of(), Map.of(),
                new AiContributions(List.of(),
                        List.of(new AiProviderSpec("alien", cfg -> "not a provider"))));
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        throwsOf(IllegalArgumentException.class, () -> AgentService.provider(alien, cfg));
        eq(alien.ai.providers().size(), 1);
        eq(alien.generation, 10L);
        throwsOf(IllegalArgumentException.class,
                () -> AgentService.provider(alien, cfg, "unknown"));
    }

    private static Registry publishTool(Runtime r, AiToolSpec spec) {
        return r.mgr.setModuleDefs(List.of(), Map.of(), new AiContributions(List.of(spec), List.of()));
    }

    private static ModelProvider oneToolCall(String name, String arguments) {
        return scripted(List.of(
                new ModelProvider.Reply("", List.of(
                        new ModelProvider.ToolCall("call-1", name, arguments))),
                ModelProvider.text("done")));
    }

    @Test("Given a published addon AI tool that creates a partner and a caller Env with an open transaction; when the agent run calls the tool and the caller rolls its transaction back; then business writes roll back while the durable session and transcript persist with a rolled_back marker")
    public void contributedToolRollsBackWhileSessionAndTranscriptPersist() throws Exception {
        Runtime r = new Runtime();
        AiToolSpec writer = new AiToolSpec("create_partner", "Create one partner",
                Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))),
                Set.of("name"), (AiTool) (env, args) ->
                        env.create("res.partner", Map.of("name", String.valueOf(args.get("name")))));
        Registry reg = publishTool(r, writer);
        Env env = new Env(reg, r.store);
        int partners = r.store.ids("res.partner").size();
        int runs = r.store.ids(AgentDefs.RUN).size();
        int messages = r.store.ids(AgentDefs.MESSAGE).size();
        env.beginTransaction();
        AgentLoop.Result result = AgentService.run(env, "Create Bob",
                oneToolCall("create_partner", "{\"name\":\"Bob\"}"), 4, 5_000);
        eq(result.status(), "awaiting_human");
        eq(r.store.ids("res.partner").size(), partners + 1);
        eq(r.store.ids(AgentDefs.RUN).size(), runs + 1);
        env.rollbackTransaction();
        eq(r.store.ids("res.partner").size(), partners);
        eq(r.store.ids(AgentDefs.RUN).size(), runs + 1);
        isTrue(r.store.ids(AgentDefs.MESSAGE).size() > messages, "transcript survives business rollback");
        Map<String, Object> runRow = r.store.get(AgentDefs.RUN, result.runId());
        Object sid = runRow.get("session_id");
        isTrue(sid instanceof Number, "run links a durable session");
        Map<String, Object> sessionRow = r.store.get(AgentDefs.SESSION, ((Number) sid).intValue());
        isTrue(Boolean.TRUE.equals(sessionRow.get("rolled_back")), "session carries rolled_back marker");
        List<?> msgs = (List<?>) AgentService.inspect(env, result.runId()).get("messages");
        isTrue(String.valueOf(((Map<?, ?>) msgs.get(0)).get("content")).contains("rolled_back"),
                String.valueOf(msgs.get(0)));
        isTrue(new ToolRegistry(reg).names().contains("create_partner"));
    }

    @Test("Given a published addon AI tool that raises and a caller Env with an open transaction; when the agent run calls the tool and the caller commits; then the run pauses for human takeover with an error tool result and a persisted transcript")
    public void failingContributedToolKeepsCallerTransactionCommittable() throws Exception {
        Runtime r = new Runtime();
        AiToolSpec failing = new AiToolSpec("failing", "Always raises", Map.of(),
                Set.of(), (AiTool) (env, args) -> { throw new IllegalStateException("tool boom"); });
        Registry reg = publishTool(r, failing);
        Env env = new Env(reg, r.store);
        int partners = r.store.ids("res.partner").size();
        env.beginTransaction();
        int id = env.create("res.partner", Map.of("name", "Survivor"));
        AgentLoop.Result result = AgentService.run(env, "Probe",
                oneToolCall("failing", "{}"), 4, 5_000);
        env.commitTransaction();
        eq(result.status(), "awaiting_human");
        size(result.steps(), 1);
        eq(result.steps().get(0).get("tool"), "failing");
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("tool boom"),
                String.valueOf(result.steps().get(0).get("result")));
        eq(env.read(AgentDefs.RUN, result.runId(), "state"), "awaiting_human");
        List<?> msgs = (List<?>) AgentService.inspect(env, result.runId()).get("messages");
        isTrue(msgs.size() >= 4, "transcript persisted");
        eq(env.read("res.partner", id, "name"), "Survivor");
        eq(r.store.ids("res.partner").size(), partners + 1);
    }

    @Test("Given a registry with published addon AI contributions; when the module publish is rolled back to the previous generation; then the AI contribution table is withdrawn while the pinned generation stays immutable")
    public void rolledBackGenerationRestoresAiContributions() throws Exception {
        Runtime r = new Runtime();
        Registry previous = r.mgr.current();
        AiToolSpec tool = new AiToolSpec("partner_count", "Count partners", Map.of(),
                Set.of(), (AiTool) (env, args) -> env.search("res.partner", jodoo.core.orm.Query.of()).size());
        Registry published = publishTool(r, tool);
        eq(published.ai.tools().size(), 1);
        eq(new ToolRegistry(published).names().size(), 13);
        r.mgr.rollback(previous, List.of());
        eq(r.mgr.current(), previous);
        isTrue(r.mgr.current().ai.tools().isEmpty());
        eq(new ToolRegistry(r.mgr.current()).names().size(), 12);
        eq(published.ai.tools().size(), 1);
        eq(new ToolRegistry(published).names().size(), 13);
    }

    @Test("Given an installed addon contributing a scripted provider and a neutralized database; when a restricted user starts a run through the named provider; then the egress gate throws before any provider call or audit row, and clearing neutralization lets the same run finish with the caller's ACL intact")
    public void agentEgressGateHoldsForRestrictedCallerAndNamedProvider() throws Exception {
        Runtime r = new Runtime();
        ModuleManager modules = new ModuleManager(r.mgr, r.store);
        modules.register(AddonPackage.manifest("base"));
        modules.register(AddonPackage.manifest("web"));
        modules.register(AddonPackage.manifest("ai"));
        modules.install("ai");
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(group));
        int plain = BddSupport.resUser(r.root, "plain", "Plain", company, List.of(group));
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "partner read", "model_id", BddSupport.modelId(r.root, "res.partner"),
                "perm_read", true, "active", true));
        Env user = new Env(r.mgr.current(), r.store, plain, new AclService());
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        Neutralization.setConfigOverride(null);
        try {
            Neutralization.setNeutralized(r.root, true, "admin");
            int runs = r.store.ids(AgentDefs.RUN).size();
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> AgentService.start(user, "Count partners", cfg, "scripted"));
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> AgentService.start(user, "Count partners", cfg));
            eq(r.store.ids(AgentDefs.RUN).size(), runs);
            Neutralization.setNeutralized(r.root, false, "admin");
        } finally {
            Neutralization.setConfigOverride(null);
        }
        int partnersBefore = r.store.ids("res.partner").size();
        AgentLoop.Result result = AgentService.start(user, "Count partners", cfg, "scripted");
        eq(result.status(), "done");
        eq(result.output(), "addon provider done");
        eq(result.iterations(), 2);
        size(result.steps(), 1);
        eq(result.steps().get(0).get("tool"), "partner_count");
        eq(String.valueOf(result.steps().get(0).get("result")),
                String.valueOf(user.search("res.partner", List.of()).size()));
        eq(r.store.ids("res.partner").size(), partnersBefore);
    }

    @Test("Given an ACL-protected partner model and a deterministic provider requesting create; when the restricted caller Env is derived from a sudo view; then the create tool result is an ACL error and no partner row is created")
    public void agentToolsRespectAclOnSudoDerivedUserView() throws Exception {
        Runtime r = new Runtime();
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(group));
        int plain = BddSupport.resUser(r.root, "plain", "Plain", company, List.of(group));
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "partner read", "model_id", BddSupport.modelId(r.root, "res.partner"),
                "perm_read", true, "active", true));
        Env user = new Env(r.mgr.current(), r.store, plain, new AclService());
        Env derived = user.sudo().withUser(plain);
        notNull(derived.acl);
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("create",
                        "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Escalated\"}}"))),
                ModelProvider.text("done")));
        int partnersBefore = r.store.ids("res.partner").size();
        AgentLoop.Result result = AgentService.run(derived, "Probe", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 1);
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("error"),
                String.valueOf(result.steps().get(0).get("result")));
        eq(r.store.ids("res.partner").size(), partnersBefore);
        eq(r.root.read(AgentDefs.RUN, result.runId(), "uid"), plain);
    }

    @Test("Given a loopback chat completions endpoint and a configuration with an API key; when an agent run completes through the OpenAI-compatible provider; then the key is in the header only and absent from the request body, transcript and error output")
    public void aiApiKeyStaysInAuthorizationHeaderOnly() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> auth = new ArrayList<>();
        List<String> body = new ArrayList<>();
        server.createContext("/chat/completions", ex -> {
            auth.add(ex.getRequestHeaders().getFirst("Authorization"));
            body.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = "{\"choices\":[{\"message\":{\"content\":\"Answer\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        try {
            Runtime r = new Runtime();
            Env env = new Env(r.mgr.current(), r.store);
            ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                    .aiEndpoint("http://127.0.0.1:" + server.getAddress().getPort()
                            + "/chat/completions")
                    .aiModel("demo").aiApiKey("sk-secret-42").build();
            AgentLoop.Result result = AgentService.start(env, "hi", cfg);
            eq(result.status(), "done");
            eq(auth.get(0), "Bearer sk-secret-42");
            isFalse(body.get(0).contains("sk-secret-42"), body.get(0));
            isFalse(result.output().contains("sk-secret-42"));
            isFalse(String.valueOf(result.steps()).contains("sk-secret-42"));
            Map<String, Object> inspect = AgentService.inspect(env, result.runId());
            isFalse(String.valueOf(inspect).contains("sk-secret-42"),
                    String.valueOf(inspect));
            isFalse(String.valueOf(env.read(AgentDefs.RUN, result.runId(), "provider"))
                    .contains("sk-secret-42"));
        } finally {
            server.stop(0);
        }
    }

    @Test("Given an rpc-scoped token for a restricted user and an ACL-protected partner model; when the token uid builds the caller Env and a scripted provider requests create; then the tool result is an ACL error, no partner row is created and the run audit stores the token uid")
    public void agentToolsKeepTokenResolvedIdentity() throws Exception {
        Runtime r = new Runtime();
        jodoo.core.res.GroupService.sync(r.root);
        int group = BddSupport.resGroup(r.root, "User", null);
        int company = BddSupport.resCompany(r.root, "Alpha",
                BddSupport.resCurrency(r.root, "USD", "$"));
        BddSupport.resUser(r.root, "admin", "Admin", company, List.of(group));
        int plain = BddSupport.resUser(r.root, "plain", "Plain", company, List.of(group));
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "partner read", "model_id", BddSupport.modelId(r.root, "res.partner"),
                "perm_read", true, "active", true));
        String secret = ApiTokenService.issue(r.root, plain, "agent-token", "rpc",
                Instant.parse("2030-01-01T00:00:00Z"));
        Integer uid = ApiTokenService.authenticate(r.root, ApiTokenService.bearer(secret),
                "rpc", 1_700_000_000_000L);
        eq(uid, plain);
        isNull(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(secret),
                "admin", 1_700_000_000_000L));
        Env tokenEnv = new Env(r.mgr.current(), r.store, uid, new AclService());
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("create",
                        "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Token escalated\"}}"))),
                ModelProvider.text("done")));
        int partnersBefore = r.store.ids("res.partner").size();
        AgentLoop.Result result = AgentService.run(tokenEnv, "Token probe", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 1);
        isTrue(String.valueOf(result.steps().get(0).get("result")).contains("error"),
                String.valueOf(result.steps().get(0).get("result")));
        eq(r.store.ids("res.partner").size(), partnersBefore);
        eq(r.root.read(AgentDefs.RUN, result.runId(), "uid"), plain);
    }
}
