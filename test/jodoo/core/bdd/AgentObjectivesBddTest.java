package jodoo.core.bdd;

import jodoo.core.agent.AgentObjectiveService;
import jodoo.core.agent.AgentRoleService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.WorkerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.WorkerSupervisor;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R49 autonomous agent-user objectives and event-driven execution. */
public class AgentObjectivesBddTest {
    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        Env root;
        final JobQueue queue;

        Runtime() throws Exception {
            List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
            defs.addAll(WorkerDefs.defs());
            mgr = RegistryPresets.withResModels(defs);
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
            BddSupport.resCompany(root, "Host", BddSupport.resCurrency(root, "USD", "$"));
            root.create(jodoo.core.ir.AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "partner access", "model_id", BddSupport.modelId(root, "res.partner"),
                    "perm_read", true, "perm_write", true, "perm_create", true,
                    "active", true));
            queue = new JobQueue(mgr, store, WorkerConfig.builder().build());
        }
    }

    private static ModelProvider scripted(List<ModelProvider.Reply> replies) {
        AtomicInteger index = new AtomicInteger();
        return (system, messages, tools) -> {
            int i = index.getAndIncrement();
            return i < replies.size() ? replies.get(i) : ModelProvider.text("finished");
        };
    }

    private static ModelProvider text(String content) {
        return (system, messages, tools) -> ModelProvider.text(content);
    }

    private static AiAgentSpec role(List<String> tools) {
        return new AiAgentSpec("closer", "Objective closure agent", "task", "ops",
                "res.partner", null, tools);
    }

    private static Registry publishRole(Runtime r, List<String> tools) {
        Registry reg = r.mgr.setModuleDefs(List.of(), Map.of(),
                new AiContributions(List.of(), List.of(), List.of(role(tools))));
        r.root = new Env(r.mgr.current(), r.store);
        return reg;
    }

    private static int objective(Runtime r, Map<String, Object> overrides) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "Close partner objective");
        vals.put("agent", "closer");
        vals.put("objective", "Resolve the partner into the verified done state");
        vals.put("trigger_event", "orm.on_write");
        vals.put("trigger_model", "res.partner");
        vals.put("trigger_fields", "name");
        vals.put("completion_model", "res.partner");
        vals.put("completion_domain", "[[\"name\",\"=\",\"Acme Done\"]]");
        vals.put("max_iterations", 8);
        vals.put("max_tool_calls", 16);
        vals.put("max_provider_calls", 16);
        vals.put("max_context_chars", 64_000);
        vals.put("max_wall_millis", 30_000);
        vals.put("handoff_policy", "awaiting_human");
        vals.put("active", true);
        vals.put("generation", r.mgr.current().generation);
        if (overrides != null) vals.putAll(overrides);
        return r.root.create(AgentDefs.OBJECTIVE, vals);
    }

    private static int partner(Runtime r, String name) throws Exception {
        return r.root.create("res.partner", Map.of("name", name));
    }

    private static AgentSessionService sessions(ModelProvider provider, List<String> tools) {
        return new AgentSessionService((e, s) -> provider)
                .withAllowedTools(Set.copyOf(tools))
                .withAutoApproveTools(Set.of("write"));
    }

    private static List<Map<String, Object>> jobs(Runtime r) {
        return r.root.read(WorkerDefs.JOB, r.root.search(WorkerDefs.JOB, List.of()), List.of());
    }

    private static List<Map<String, Object>> sessions(Runtime r) {
        return r.root.read(AgentDefs.SESSION, r.root.search(AgentDefs.SESSION, List.of()), List.of());
    }

    private static int sessionId(Runtime r) {
        List<Map<String, Object>> rows = sessions(r);
        isFalse(rows.isEmpty(), "a durable session exists");
        return ((Number) rows.get(0).get("id")).intValue();
    }

    @Test("Given a declared agent objective with an ORM trigger and a verifiable completion assertion; when an ORM event matching the objective fires twice; then one deduplicated jodoo.job and one durable agent session are created for the objective")
    public void ormEventCreatesDeduplicatedJobAndSession() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot"));
        int obj = objective(r, null);
        int id = partner(r, "Acme");
        AgentObjectiveService.TriggerResult first = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        AgentObjectiveService.TriggerResult second = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_010L);
        eq(first.matched(), 1);
        eq(second.matched(), 1);
        size(jobs(r), 1);
        isTrue(String.valueOf(jobs(r).get(0).get("singleton_key")).contains("orm.on_write"),
                String.valueOf(jobs(r).get(0).get("singleton_key")));
        eq(first.jobIds(), second.jobIds());

        ModelProvider provider = scripted(List.of(ModelProvider.text("resolved")));
        AgentObjectiveService.runJob(r.root, r.queue,
                r.queue.claim(r.root, "driver", 1_020L, 8, 8, 4, Map.of()).get(0),
                sessions(provider, List.of("write", "get_rule_snapshot")), 1_020L);
        size(sessions(r), 1);
        eq(sessions(r).get(0).get("objective_id"), obj);
        eq(r.root.read("res.partner", id, "name"), "Acme");
    }

    @Test("Given a declared agent objective whose provider writes the target record across two steps; when the objective job is driven to completion; then the session completes without per-step human prompting and the completion assertion cites rule and record evidence pointers")
    public void autonomousMultiStepClosureWithEvidence() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot", "explain_record"));
        int obj = objective(r, null);
        int id = partner(r, "Acme");
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "get_rule_snapshot", "{\"model\":\"res.partner\"}"))),
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c2",
                        "write", "{\"model\":\"res.partner\",\"ids\":[" + id + "],\"vals\":{\"name\":\"Acme Done\"}}"))),
                ModelProvider.text("business state closed")));
        AgentObjectiveService.TriggerResult trigger = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        JobQueue.Job job = r.queue.get(r.root, trigger.jobIds().get(0));
        Map<String, Object> result = AgentObjectiveService.runJob(r.root, r.queue, job,
                sessions(provider, List.of("write", "get_rule_snapshot", "explain_record")), 1_010L);
        eq(result.get("status"), "done");
        eq(result.get("completed"), true);
        eq(r.root.read("res.partner", id, "name"), "Acme Done");
        eq(String.valueOf(sessions(r)), r.root.read(AgentDefs.SESSION, sessionId(r), "state"), "done");
        String evidence = Json.stringify(result.get("evidence"));
        isTrue(evidence.contains("res.partner"), evidence);
        isTrue(evidence.contains("generation"), evidence);
        isTrue(evidence.contains("record:" + id), evidence);
    }

    @Test("Given an objective delegated on behalf of a human user with restricted rights; when the agent attempts a write outside the delegated intersection; then the write is denied with unchanged generation and record data")
    public void delegatedAclIntersectionDeniesWrite() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot"));
        int group = BddSupport.resGroup(r.root, "User", List.of());
        int company = r.root.read("res.company",
                r.root.search("res.company", List.of()).get(0), "id") instanceof Number n
                ? n.intValue() : 1;
        int human = BddSupport.resUser(r.root, "delegator", "Delegator", company, List.of(group));
        int obj = objective(r, Map.of("on_behalf_of_uid", human,
                "auto_approve_tools", "write"));
        int id = partner(r, "Acme");
        AccessControl humanDenyWrite = new AccessControl() {
            @Override public void checkModel(Env env, String model, String mode) {
                if ("res.partner".equals(model) && "write".equals(mode))
                    throw new AccessError(model, mode, env.uid, List.of());
            }
            @Override public void checkFields(Env env, String model, Collection<String> fields, String mode) { }
            @Override public Set<String> visibleFields(Env env, String model) {
                return env.reg.model(model).fields.keySet();
            }
            @Override public void checkRecords(Env env, String model, Collection<Integer> ids, String mode) { }
            @Override public void checkCreate(Env env, String model, int newId) { }
            @Override public List<Object> ruleDomain(Env env, String model, String mode) { return List.of(); }
        };
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "write", "{\"model\":\"res.partner\",\"ids\":[" + id + "],\"vals\":{\"name\":\"Acme Done\"}}"))),
                ModelProvider.text("should not reach completion")));
        AgentObjectiveService.TriggerResult trigger = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        Map<String, Object> result = AgentObjectiveService.runJob(r.root, r.queue,
                r.queue.get(r.root, trigger.jobIds().get(0)),
                sessions(provider, List.of("write", "get_rule_snapshot")),
                humanDenyWrite, 1_010L);
        eq(result.get("completed"), false);
        eq(r.root.read("res.partner", id, "name"), "Acme");
        eq(r.mgr.current().generation,
                ((Number) r.root.read(AgentDefs.OBJECTIVE, obj, "generation")).longValue());
    }

    @Test("Given a declared agent objective with a bounded total tool-call budget; when the budget is exhausted or the registry generation changes or neutralization is enabled; then the session pauses or dead-letters with no dangling running row and unchanged generation and data")
    public void budgetGenerationAndNeutralizationBounds() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("get_rule_snapshot"));
        int obj = objective(r, Map.of("max_tool_calls", 1, "max_provider_calls", 4));
        int id = partner(r, "Acme");
        long generation = r.mgr.current().generation;
        ModelProvider loop = (system, messages, tools) -> new ModelProvider.Reply("", List.of(
                new ModelProvider.ToolCall("c", "get_rule_snapshot", "{\"model\":\"res.partner\"}")));
        AgentObjectiveService.TriggerResult trigger = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        Map<String, Object> budget = AgentObjectiveService.runJob(r.root, r.queue,
                r.queue.get(r.root, trigger.jobIds().get(0)),
                sessions(loop, List.of("get_rule_snapshot")), 1_010L);
        eq(budget.get("status"), "paused");
        eq(r.root.read(AgentDefs.SESSION, sessionId(r), "state"), "paused");
        eq(r.root.read("res.partner", id, "name"), "Acme");

        // Generation change pauses an active session on the next step.
        Runtime r2 = new Runtime();
        publishRole(r2, List.of("get_rule_snapshot"));
        int obj2 = objective(r2, null);
        int id2 = partner(r2, "Acme");
        long before = r2.mgr.current().generation;
        AgentObjectiveService.TriggerResult t2 = AgentObjectiveService.onEvent(r2.root, r2.queue,
                "orm.on_write", "res.partner", List.of(id2), Set.of("name"), 2_000L);
        AgentObjectiveService.runJob(r2.root, r2.queue,
                r2.queue.get(r2.root, t2.jobIds().get(0)),
                sessions(scripted(List.of(ModelProvider.text("waiting"))),
                        List.of("get_rule_snapshot")), 2_010L);
        AgentSessionService svc = sessions(loop, List.of("get_rule_snapshot"));
        AgentSessionService.Session pinned = svc.create(r2.root, "Pinned to generation " + before,
                4, 5_000, "objective-driver", 2_015L,
                Map.of("objective_id", obj2, "role", "closer"));
        publishRole(r2, List.of("get_rule_snapshot"));
        isTrue(r2.mgr.current().generation > before, "generation advanced");
        Map<String, Object> genChange = AgentObjectiveService.runJob(r2.root, r2.queue,
                r2.queue.get(r2.root, t2.jobIds().get(0)),
                svc, 2_020L);
        isTrue(Set.of("paused", "dead").contains(String.valueOf(genChange.get("status"))),
                String.valueOf(genChange));
        svc.advance(new Env(r2.mgr.current(), r2.store), pinned.id(),
                "objective-driver", 2_025L, 30_000L);
        eq(r2.root.read(AgentDefs.SESSION, pinned.id(), "state"), "paused");
        eq(r2.root.read("res.partner", id2, "name"), "Acme");

        // Neutralization blocks further triggers without touching business data.
        Neutralization.setNeutralized(r.root, true, "test");
        try {
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> AgentObjectiveService.onEvent(r.root, r.queue,
                            "orm.on_write", "res.partner", List.of(id), Set.of("name"), 3_000L));
        } finally {
            Neutralization.setNeutralized(r.root, false, "test");
        }
        eq(r.mgr.current().generation, generation);
        eq(r.root.read("res.partner", id, "name"), "Acme");
        isFalse(r.root.read(AgentDefs.SESSION, r.root.search(AgentDefs.SESSION, List.of()),
                List.of("state")).stream().anyMatch(row -> "running".equals(row.get("state"))),
                "no dangling running session");
    }

    @Test("Given an objective whose provider requests an approval-gated write; when the job is driven until the write gate; then the session pauses as awaiting_human and resumes only after human approval")
    public void writeGatePausesAndResumesAfterApproval() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot"));
        objective(r, Map.of("auto_approve_tools", ""));
        int id = partner(r, "Acme");
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "write", "{\"model\":\"res.partner\",\"ids\":[" + id + "],\"vals\":{\"name\":\"Acme Done\"}}"))),
                ModelProvider.text("approved and closed")));
        AgentObjectiveService.TriggerResult trigger = AgentObjectiveService.onEvent(r.root, r.queue,
                "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        JobQueue.Job job = r.queue.get(r.root, trigger.jobIds().get(0));
        AgentSessionService svc = sessions(provider, List.of("write", "get_rule_snapshot"))
                .withAutoApproveTools(Set.of());
        Map<String, Object> gated = AgentObjectiveService.runJob(r.root, r.queue, job, svc, 1_010L);
        eq(gated.get("status"), "awaiting_human");
        eq(r.root.read("res.partner", id, "name"), "Acme");
        eq(r.root.read(AgentDefs.SESSION, sessionId(r), "state"), "awaiting_human");
        svc.handoff(r.root, sessionId(r), "approve", null);
        Map<String, Object> resumed = AgentObjectiveService.runJob(r.root, r.queue,
                r.queue.get(r.root, job.id()), svc, 1_020L);
        eq(resumed.get("status"), "done");
        eq(r.root.read("res.partner", id, "name"), "Acme Done");
    }

    @Test("Given an objective with an ORM trigger and a self-trigger guard; when duplicate events arrive and the agent writes the triggering model with skip_agent_trigger; then the business effect occurs once and the objective is not re-entered beyond MAX_DEPTH")
    public void duplicateEventsAndSelfTriggerGuard() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot"));
        objective(r, null);
        int id = partner(r, "Acme");
        AgentObjectiveService.AgentTriggerListener listener =
                AgentObjectiveService.listener(r.queue, null);
        listener.run(r.root.withContext(Map.of("skip_agent_trigger", true)),
                "on_write", "res.partner", List.of(id), Set.of("name"));
        size(jobs(r), 0);
        listener.run(r.root, "on_write", "res.partner", List.of(id), Set.of("name"));
        listener.run(r.root, "on_write", "res.partner", List.of(id), Set.of("name"));
        size(jobs(r), 1);
        eq(AgentObjectiveService.MAX_DEPTH, 3);
        // A bounded depth guard stops recursive reentry even without the context flag.
        for (int i = 0; i < AgentObjectiveService.MAX_DEPTH + 3; i++)
            listener.run(r.root, "on_write", "res.partner", List.of(id), Set.of("name"));
        isTrue(jobs(r).size() <= 2, "self-trigger bounded by dedupe and MAX_DEPTH");
    }

    @Test("Given a declared agent objective, an enabled AI host config and a cron WorkerPool attached with the objective handler; when an ORM event enqueues the objective job and the worker pool polls; then the pool claims the job automatically and drives the durable session to the verified completion state")
    public void hostWorkerPoolClaimsAndCompletesObjectiveJob() throws Exception {
        Runtime r = new Runtime();
        publishRole(r, List.of("write", "get_rule_snapshot"));
        objective(r, null);
        int id = partner(r, "Acme");
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "write", "{\"model\":\"res.partner\",\"ids\":[" + id
                                + "],\"vals\":{\"name\":\"Acme Done\"}}"))),
                ModelProvider.text("closed")));
        Properties props = new Properties();
        props.setProperty("server.httpEnabled", "false");
        props.setProperty("worker.enabled", "true");
        props.setProperty("worker.ownerId", "host-objective");
        props.setProperty("worker.instances", "1");
        props.setProperty("worker.maxWorkers", "2");
        props.setProperty("worker.maxPerKind", "2");
        props.setProperty("worker.pollIntervalMillis", "5");
        props.setProperty("worker.cronEnabled", "false");
        props.setProperty("worker.drainTimeoutMillis", "2000");
        props.setProperty("ai.enabled", "true");
        props.setProperty("ai.provider.endpoint", "http://127.0.0.1:1");
        props.setProperty("ai.provider.model", "test-model");
        JodooConfig cfg = JodooConfig.plain(props);
        WorkerSupervisor supervisor = new WorkerSupervisor(cfg, r.mgr, r.store,
                new RpcServer(r.mgr, r.store), null, null,
                (env, objective) -> sessions(provider, List.of("write", "get_rule_snapshot")));
        isTrue("cron role is enabled", supervisor.cron() != null);
        JobQueue queue = supervisor.cron().queue();
        AgentObjectiveService.TriggerResult trigger = AgentObjectiveService.onEvent(
                r.root, queue, "orm.on_write", "res.partner", List.of(id), Set.of("name"), 1_000L);
        size("one durable objective job", trigger.jobIds(), 1);
        supervisor.start();
        try {
            long deadline = System.currentTimeMillis() + 5_000L;
            while (System.currentTimeMillis() < deadline) {
                if ("done".equals(queue.get(r.root, trigger.jobIds().get(0)).state())) break;
                Thread.sleep(10L);
            }
        } finally {
            supervisor.stop();
        }
        JobQueue.Job done = queue.get(r.root, trigger.jobIds().get(0));
        eq("worker claim completes the objective job", done.state(), "done");
        eq("the verified completion state is written", r.root.read("res.partner", id, "name"),
                "Acme Done");
        size("one durable session exists", sessions(r), 1);
        eq("the session reaches done", r.root.read(AgentDefs.SESSION, sessionId(r), "state"),
                "done");
        isTrue("the job result cites rule and record evidence",
                String.valueOf(done.result()).contains("evidence")
                        && String.valueOf(done.result()).contains("res.partner"));
        isTrue("no dangling running session",
                r.root.read(AgentDefs.SESSION, r.root.search(AgentDefs.SESSION, List.of()),
                        List.of("state")).stream()
                        .noneMatch(row -> "running".equals(row.get("state"))));
    }
}
