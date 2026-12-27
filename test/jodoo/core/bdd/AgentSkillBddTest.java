package jodoo.core.bdd;

import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AgentSkillService;
import jodoo.core.agent.AiProvider;
import jodoo.core.agent.AiTool;
import jodoo.core.agent.ModelProvider;
import jodoo.core.agent.ToolRegistry;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/agent_skills.feature. */
public class AgentSkillBddTest {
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

    private static AiToolSpec partnerCount() {
        return new AiToolSpec("partner_count", "Count accessible partners",
                Map.of("type", "object", "properties", Map.of()), Set.of(),
                (AiTool) (env, args) -> env.search("res.partner", List.of()).size());
    }

    private static Registry publish(Runtime r, AiToolSpec tool, AiProviderSpec provider,
                                    AiSkillSpec... skills) {
        return r.mgr.setModuleDefs(List.of(), Map.of(), new AiContributions(
                tool == null ? List.of() : List.of(tool),
                provider == null ? List.of() : List.of(provider),
                List.of(), List.of(skills)));
    }

    private static ModelProvider scripted(ModelProvider.Reply... replies) {
        AtomicInteger index = new AtomicInteger();
        return (system, messages, tools) -> {
            int i = index.getAndIncrement();
            return i < replies.length ? replies[i] : ModelProvider.text("finished");
        };
    }

    private static int sessionFor(Runtime r, int runId) {
        List<Integer> ids = r.root.search(AgentDefs.SESSION,
                List.of(List.of("run_id", "=", runId)));
        isFalse(ids.isEmpty(), "a durable session exists for run " + runId);
        return ids.get(0);
    }

    @Test("Given a registry with a declared agent skill and a non-empty tool allowlist; when the skill is published in a new generation and then rolled back; then the registry exposes the skill only in the generation that declared it and duplicate names and malformed skill declarations are rejected before publication")
    public void skillsAreGenerationScopedAndValidated() throws Exception {
        Runtime r = new Runtime();
        Registry previous = r.mgr.current();
        AiSkillSpec skill = new AiSkillSpec("partner_review", "Review accessible partners",
                "Count accessible partners and summarize the result.",
                List.of("search_read", "metadata"), "scripted");
        Registry published = publish(r, null, null, skill);
        eq(published.ai.skills().size(), 1);
        eq(published.ai.skill("partner_review").description(), "Review accessible partners");
        eq(published.ai.skill("partner_review").allowedTools(),
                List.of("search_read", "metadata"));
        eq(published.ai.skill("partner_review").providerName(), "scripted");
        eq(r.mgr.current().ai.skill("partner_review").instructions(),
                "Count accessible partners and summarize the result.");

        throwsOf(IllegalArgumentException.class,
                () -> new AiContributions(List.of(), List.of(), List.of(), List.of(skill, skill)));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("Bad Skill", "description", "instructions", List.of("x")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("bad_desc", " ", "instructions", List.of("x")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("long_desc", "d".repeat(257), "instructions",
                        List.of("x")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("bad_instructions", "description", " ",
                        List.of("x")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("long_instructions", "description", "i".repeat(8_193),
                        List.of("x")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("empty_tools", "description", "instructions",
                        List.of()));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("bad_tool", "description", "instructions",
                        List.of("Bad-Tool")));
        throwsOf(IllegalArgumentException.class,
                () -> new AiSkillSpec("bad_provider", "description", "instructions",
                        List.of("search_read"), "Bad Provider"));
        AiSkillSpec normalized = new AiSkillSpec("normalized", "description",
                "instructions", List.of("search_read", "search_read"), " ");
        eq(normalized.allowedTools(), List.of("search_read"));
        isNull(normalized.providerName());

        r.mgr.rollback(previous, List.of());
        isTrue(r.mgr.current().ai.skills().isEmpty(), "skill withdrawn on rollback");
        eq("pinned generation stays immutable", published.ai.skills().size(), 1);
    }

    @Test("Given a published skill declaring partner_count as its only allowed tool and explicit instructions; when the agent runtime runs that skill and the provider first calls partner_count and then requests a disallowed create tool; then the system prompt contains the skill name and instructions and the provider sees only the allowlisted tool, the allowed tool executes on the caller Env while the disallowed tool is rejected without creating records, and the durable session and run store the skill name and composed system prompt")
    public void skillRunComposesPromptRestrictsToolsAndAudits() throws Exception {
        Runtime r = new Runtime();
        r.root.create("res.partner", Map.of("name", "Acme"));
        r.root.create("res.partner", Map.of("name", "Other"));
        AiSkillSpec skill = new AiSkillSpec("partner_review", "Review accessible partners",
                "Use partner_count only and summarize the accessible partner count.",
                List.of("partner_count"));
        publish(r, partnerCount(), null, skill);
        Env env = new Env(r.mgr.current(), r.store);

        List<String> systems = new ArrayList<>();
        List<List<String>> offeredTools = new ArrayList<>();
        ModelProvider provider = (system, messages, tools) -> {
            systems.add(system);
            List<String> names = new ArrayList<>();
            for (ModelProvider.ToolSpec spec : tools) names.add(spec.name());
            offeredTools.add(names);
            boolean toolResultSeen = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (toolResultSeen) return ModelProvider.text("Reviewed");
            return new ModelProvider.Reply("", List.of(
                    new ModelProvider.ToolCall("c1", "partner_count", "{}")));
        };
        AgentLoop.Result result = AgentSkillService.run(env, "partner_review",
                "Review partners", provider, 4, 5_000);
        eq(result.status(), "done");
        eq(result.output(), "Reviewed");
        eq(result.iterations(), 2);
        size(result.steps(), 1);
        eq(result.steps().get(0).get("tool"), "partner_count");
        eq(String.valueOf(result.steps().get(0).get("result")), "2");
        isTrue(systems.get(0).contains("partner_review"), systems.get(0));
        isTrue(systems.get(0).contains("Use partner_count only"), systems.get(0));
        eq(offeredTools.get(0), List.of("partner_count"));
        eq(r.root.read(AgentDefs.RUN, result.runId(), "skill"), "partner_review");
        Map<String, Object> session = r.store.get(AgentDefs.SESSION,
                sessionFor(r, result.runId()));
        eq(session.get("skill"), "partner_review");
        isTrue(String.valueOf(session.get("system_prompt")).contains("Use partner_count only"),
                String.valueOf(session.get("system_prompt")));

        List<Map<String, Object>> listed = AgentSkillService.list(env);
        eq(listed.size(), 1);
        eq(listed.get(0).get("name"), "partner_review");
        eq(listed.get(0).get("allowed_tools"), List.of("partner_count"));
        isFalse(listed.get(0).containsKey("instructions"), "list omits instructions");
        Map<String, Object> described = AgentSkillService.describe(env, "partner_review");
        isTrue(String.valueOf(described.get("instructions")).contains("Use partner_count only"),
                described.toString());

        int partnersBefore = r.store.ids("res.partner").size();
        ModelProvider attacker = (system, messages, tools) -> {
            if (messages.stream().anyMatch(m -> "tool".equals(m.role())))
                return ModelProvider.text("blocked");
            return new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c2",
                    "create", "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Escalated\"}}")));
        };
        AgentLoop.Result blocked = AgentSkillService.run(env, "partner_review",
                "Create a partner", attacker, 4, 5_000);
        eq(blocked.status(), "done");
        size(blocked.steps(), 1);
        isTrue(String.valueOf(blocked.steps().get(0).get("result"))
                .contains("unknown tool: create"),
                String.valueOf(blocked.steps().get(0).get("result")));
        eq(r.store.ids("res.partner").size(), partnersBefore);
    }

    @Test("Given a restricted caller Env whose ACL denies creating partners and a neutralized database; when the agent runtime runs a skill that declares the create tool; then the create tool is an ACL error with no partner row and the run keeps the caller uid, and neutralization rejects the skill run before any provider call or audit row")
    public void skillRunKeepsCallerAclAndNeutralization() throws Exception {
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
        AiSkillSpec skill = new AiSkillSpec("partner_write", "Write a partner",
                "Create a partner only when the caller is allowed.", List.of("create"));
        publish(r, null, null, skill);
        Env user = new Env(r.mgr.current(), r.store, plain, new AclService());
        int partnersBefore = r.store.ids("res.partner").size();
        ModelProvider provider = (system, messages, tools) -> {
            if (messages.stream().anyMatch(m -> "tool".equals(m.role())))
                return ModelProvider.text("done");
            return new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                    "create", "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Escalated\"}}")));
        };
        AgentLoop.Result result = AgentSkillService.run(user, "partner_write",
                "Create partner", provider, 4, 5_000);
        eq(result.status(), "done");
        size(result.steps(), 1);
        String toolResult = String.valueOf(result.steps().get(0).get("result"));
        isTrue(toolResult.contains("error"), toolResult);
        eq(r.store.ids("res.partner").size(), partnersBefore);
        eq(r.root.read(AgentDefs.RUN, result.runId(), "uid"), plain);
        eq(r.store.get(AgentDefs.SESSION, sessionFor(r, result.runId())).get("uid"), plain);

        Neutralization.setConfigOverride(null);
        try {
            Neutralization.setNeutralized(r.root, true, "admin");
            int runs = r.store.ids(AgentDefs.RUN).size();
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> AgentSkillService.run(user, "partner_write", "Blocked",
                            provider, 4, 5_000));
            eq(r.store.ids(AgentDefs.RUN).size(), runs);
            Neutralization.setNeutralized(r.root, false, "admin");
        } finally {
            Neutralization.setConfigOverride(null);
        }
    }

    @Test("Given published skills referencing a missing tool and a missing provider; when the runtime starts them with an available provider, an unknown skill name or ai.enabled disabled; then every rejection is an IllegalArgumentException before any provider call or audit row and the registry generation and stored data stay unchanged")
    public void skillValidationRejectsFailClosed() throws Exception {
        Runtime r = new Runtime();
        AiSkillSpec missingTool = new AiSkillSpec("broken_tool", "Broken tool skill",
                "Use a missing tool.", List.of("missing_tool"));
        AiSkillSpec missingProvider = new AiSkillSpec("named_provider", "Named provider skill",
                "Use the named provider.", List.of("search_read"), "missing_provider");
        publish(r, null, null, missingTool, missingProvider);
        Env env = new Env(r.mgr.current(), r.store);
        long generation = r.mgr.current().generation;
        int runs = r.store.ids(AgentDefs.RUN).size();
        AtomicInteger providerCalls = new AtomicInteger();
        ModelProvider provider = (system, messages, tools) -> {
            providerCalls.incrementAndGet();
            return ModelProvider.text("never");
        };
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.run(env, "broken_tool", "x", provider, 4, 5_000));
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.start(env, "missing_provider", "x",
                        ServerConfig.builder().aiEnabled(true)
                                .aiEndpoint("http://127.0.0.1/chat/completions")
                                .aiModel("demo").build()));
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.run(env, "unknown_skill", "x", provider, 4, 5_000));
        throwsOf(IllegalArgumentException.class,
                () -> AgentSkillService.start(env, "named_provider", "x",
                        ServerConfig.defaults()));
        eq(providerCalls.get(), 0);
        eq(r.mgr.current().generation, generation);
        eq(r.store.ids(AgentDefs.RUN).size(), runs);
        isFalse(new ToolRegistry(r.mgr.current()).names().contains("missing_tool"),
                "missing tool is never registered");
    }

    @Test("Given a published skill with a contributed scripted provider and partner_count tool; when JSON-RPC calls ai_agent_skill_list, ai_agent_skill_describe and ai_agent_skill_run; then the list omits instructions while describe includes them and the run returns a done result")
    public void skillRpcEndpointsListDescribeAndRun() throws Exception {
        Runtime r = new Runtime();
        r.root.create("res.partner", Map.of("name", "Rpc Partner"));
        AiSkillSpec skill = new AiSkillSpec("partner_review", "Review accessible partners",
                "Use partner_count only and summarize the accessible partner count.",
                List.of("partner_count"), "scripted");
        AiProviderSpec providerSpec = new AiProviderSpec("scripted", (AiProvider) cfg ->
                (system, messages, tools) -> {
                    boolean toolSeen = messages.stream().anyMatch(m -> "tool".equals(m.role()));
                    if (toolSeen) return ModelProvider.text("rpc skill done");
                    return new ModelProvider.Reply("", List.of(
                            new ModelProvider.ToolCall("c1", "partner_count", "{}")));
                });
        publish(r, partnerCount(), providerSpec, skill);
        ServerConfig cfg = ServerConfig.builder().aiEnabled(true)
                .aiEndpoint("http://127.0.0.1/chat/completions").aiModel("demo").build();
        RpcServer srv = new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true)
                .withAi(cfg);

        RpcServer.Reply listed = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\","
                + "\"params\":{\"model\":\"ai.agent\",\"method\":\"ai_agent_skill_list\","
                + "\"args\":[]}}");
        eq(listed.status(), 200);
        isTrue(listed.json().contains("partner_review"), listed.json());
        isFalse(listed.json().contains("Use partner_count only"), listed.json());

        RpcServer.Reply described = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\","
                + "\"params\":{\"model\":\"ai.agent\",\"method\":\"ai_agent_skill_describe\","
                + "\"args\":[\"partner_review\"]}}");
        eq(described.status(), 200);
        isTrue(described.json().contains("Use partner_count only"), described.json());

        RpcServer.Reply ran = srv.handleJsonRpc("{\"jsonrpc\":\"2.0\",\"method\":\"call\","
                + "\"params\":{\"model\":\"ai.agent\",\"method\":\"ai_agent_skill_run\","
                + "\"args\":[\"partner_review\",\"Review partners by rpc\"]}}");
        eq(ran.status(), 200);
        Map<String, Object> body = Json.object(ran.json());
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) body.get("result");
        eq(result.get("state"), "done");
        eq(result.get("output"), "rpc skill done");
        List<?> steps = (List<?>) result.get("steps");
        eq(steps.size(), 1);
        eq(((Map<?, ?>) steps.get(0)).get("tool"), "partner_count");
    }
}
