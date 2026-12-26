package jodoo.core.bdd;

import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.AgentSessionService.Session;
import jodoo.core.agent.AgentSessionService.StepResult;
import jodoo.core.agent.AiTool;
import jodoo.core.agent.ModelProvider;
import jodoo.core.agent.ToolRegistry;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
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

/** Gherkin BDD scenarios for R46 durable agent session and human handoff. */
public class AgentSessionBddTest {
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

    private static ModelProvider text(String content) {
        return (system, messages, tools) -> ModelProvider.text(content);
    }

    private static ModelProvider toolCall(String id, String name, String args) {
        return scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall(id, name, args))),
                ModelProvider.text("done")));
    }

    private static AgentSessionService byIteration(Map<Integer, ModelProvider> providers) {
        return new AgentSessionService((env, session) -> providers.getOrDefault(
                session.iterationCount(), text("finished")));
    }

    private static Registry publishWriter(Runtime r) {
        AiToolSpec writer = writerSpec();
        return r.mgr.setModuleDefs(List.of(), Map.of(), new AiContributions(List.of(writer), List.of()));
    }

    private static AiToolSpec writerSpec() {
        return new AiToolSpec("create_partner", "Create one partner",
                Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))),
                Set.of("name"), (AiTool) (env, args) ->
                        env.create("res.partner", Map.of("name", String.valueOf(args.get("name")))));
    }

    private static List<Map<String, Object>> messages(AgentSessionService svc, Env env, int sessionId) {
        return (List<Map<String, Object>>) svc.inspect(env, sessionId).get("messages");
    }

    private static int partners(Env env) {
        return env.search("res.partner", List.of()).size();
    }

    private static List<Object> partnerNames(Env env) {
        List<Map<String, Object>> rows = env.read("res.partner",
                env.search("res.partner", List.of()), List.of("name"));
        List<Object> names = new ArrayList<>();
        for (Map<String, Object> row : rows) names.add(row.get("name"));
        return names;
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

    @Test("Given a persisted agent session with a scripted provider and an approval-gated write tool; when the driver advances one step and a fresh driver reloads the session; then the iteration count and message history match the persisted state and the next step continues without re-executing already committed tool calls")
    public void sessionSurvivesProcessRestartAndResumes() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishWriter(r);
        Env env = new Env(reg, r.store);
        String args = "{\"name\":\"Alice\"}";
        AgentSessionService first = byIteration(Map.of(0, toolCall("c1", "create_partner", args)));
        Session created = first.create(env, "Create Alice", 4, 5_000, "driver-1", 1_000L);
        eq(created.state(), "running");
        eq(created.generation(), reg.generation);
        eq(created.uid(), Env.SUPERUSER_ID);
        isTrue(created.runId() > 0, "session links an ai.agent.run");
        StepResult paused = first.advance(env, created.id(), "driver-1", 1_000L, 30_000L);
        eq(paused.state(), "awaiting_human");
        eq(paused.iterations(), 1);
        isTrue(String.valueOf(first.get(env, created.id()).pendingToolCall()).contains("create_partner"),
                String.valueOf(first.get(env, created.id()).pendingToolCall()));
        eq(partners(env), 0);

        AgentSessionService restarted = byIteration(Map.of(1, text("Alice created")));
        Session reloaded = restarted.get(env, created.id());
        eq(reloaded.iterationCount(), 1);
        eq(restarted.inspect(env, created.id()).get("state"), "awaiting_human");
        size(messages(restarted, env, created.id()), 2);

        Map<String, Object> handoff = restarted.handoff(env, created.id(), "approve", null);
        eq(String.valueOf(handoff.get("state")), "running");
        StepResult done = restarted.advance(env, created.id(), "driver-2", 1_100L, 30_000L);
        eq(done.state(), "done");
        eq(done.output(), "Alice created");
        eq(done.iterations(), 2);
        eq(partners(env), 1);
        eq(partnerNames(env).get(0), "Alice");
        List<Map<String, Object>> msgs = messages(restarted, env, created.id());
        eq(msgs.get(2).get("role"), "human");
        isTrue(String.valueOf(msgs.get(2).get("content")).contains("\"actor_uid\":1"),
                String.valueOf(msgs.get(2).get("content")));
        eq(msgs.get(3).get("role"), "tool");
        eq(msgs.get(3).get("tool_call_id"), "c1");
        eq(msgs.get(3).get("tool_name"), "create_partner");
    }

    @Test("Given a session awaiting human approval of a pending write tool call; when a human approves the pending call; then the call executes once with the persisted arguments and the decision is appended with actor uid; when a second awaiting session is revised and a third is rejected; then revised arguments are used and the rejected session ends without executing the tool")
    public void approveReviseAndRejectHandoff() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishWriter(r);
        Env env = new Env(reg, r.store);
        AgentSessionService svc = new AgentSessionService((e, session) ->
                session.iterationCount() == 0
                        ? toolCall("c1", "create_partner", "{\"name\":\"Bob\"}")
                        : text("ok"));
        int approved = svc.create(env, "Create Bob", 4, 5_000, "driver", 1_000L).id();
        int revised = svc.create(env, "Create Bob", 4, 5_000, "driver", 1_000L).id();
        int rejected = svc.create(env, "Create Bob", 4, 5_000, "driver", 1_000L).id();
        for (int id : List.of(approved, revised, rejected))
            eq(svc.advance(env, id, "driver", 1_000L, 30_000L).state(), "awaiting_human");

        svc.handoff(env, approved, "approve", null);
        eq(svc.advance(env, approved, "driver", 1_100L, 30_000L).state(), "done");
        eq(partners(env), 1);
        eq(partnerNames(env).get(0), "Bob");

        svc.handoff(env, revised, "revise", "{\"name\":\"Carol\"}");
        eq(svc.advance(env, revised, "driver", 1_100L, 30_000L).state(), "done");
        eq(partners(env), 2);
        isTrue(partnerNames(env).contains("Carol"),
                String.valueOf(partnerNames(env)));

        Map<String, Object> decision = svc.handoff(env, rejected, "reject", "not allowed");
        eq(String.valueOf(decision.get("state")), "rejected");
        eq(svc.get(env, rejected).state(), "rejected");
        eq(partners(env), 2);
        isTrue(String.valueOf(messages(svc, env, rejected).get(2).get("content"))
                .contains("\"decision\":\"reject\""), String.valueOf(messages(svc, env, rejected)));
    }

    @Test("Given a session with one committed tool call and an exhausted provider step; when the session reaches max_iterations and a fresh driver advances it again; then the committed tool call is not repeated and the transcript retains every prior message")
    public void exhaustedSessionDoesNotRepeatCommittedTools() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishWriter(r);
        Env env = new Env(reg, r.store);
        AgentSessionService svc = new AgentSessionService((e, s) -> scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "create_partner", "{\"name\":\"Dave\"}"))),
                ModelProvider.text("still thinking"),
                ModelProvider.text("still thinking"))))
                .withApprovalTools(Set.of());
        Session created = svc.create(env, "Create Dave", 2, 5_000, "driver", 1_000L);
        eq(svc.advance(env, created.id(), "driver", 1_000L, 30_000L).state(), "running");
        eq(partners(env), 1);
        StepResult ended = svc.advance(env, created.id(), "driver", 1_050L, 30_000L);
        eq(ended.state(), "max_iterations");
        eq(ended.iterations(), 2);
        int before = messages(svc, env, created.id()).size();
        int beforePartners = partners(env);

        AgentSessionService fresh = new AgentSessionService((e, s) -> {
            throw new IllegalStateException("driver must not call provider after terminal state");
        });
        StepResult again = fresh.advance(env, created.id(), "driver-2", 1_100L, 30_000L);
        eq(again.state(), "max_iterations");
        eq(partners(env), beforePartners);
        eq(messages(fresh, env, created.id()).size(), before);
    }

    @Test("Given a claimed session pinned to lease epoch one; when a stale driver with an older epoch attempts to commit a step; then the stale step is fenced and the session state is unchanged; when the provider raises an Error or the caller business transaction rolls back; then the session leaves running state with the transcript preserved and a rolled_back marker")
    public void leaseFencingErrorAndBusinessRollback() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishWriter(r);
        Env env = new Env(reg, r.store);
        AgentSessionService provider = byIteration(Map.of(0, toolCall("c1", "create_partner",
                "{\"name\":\"Erin\"}")));
        Session claimed = provider.create(env, "Create Erin", 4, 5_000, "driver-1", 1_000L);
        eq(claimed.leaseEpoch(), 1);
        StepResult stale = provider.step(env, claimed.id(), "driver-1", 0, 1_000L);
        isTrue(stale.stale(), "stale driver is fenced");
        eq(provider.get(env, claimed.id()).state(), "running");
        eq(provider.get(env, claimed.id()).leaseEpoch(), 1);

        AgentSessionService crashing = new AgentSessionService((e, s) -> {
            throw new AssertionError("provider crash");
        });
        StepResult failed = crashing.step(env, claimed.id(), "driver-1", 1, 1_010L);
        eq(failed.state(), "error");
        isTrue(String.valueOf(failed.output()).contains("provider crash"), String.valueOf(failed.output()));
        eq(provider.get(env, claimed.id()).state(), "error");
        isTrue(provider.get(env, claimed.id()).rolledBack(), "Error leaves a rollback marker");
        isTrue(messages(provider, env, claimed.id()).size() >= 2, "transcript survives Error");
        isTrue(String.valueOf(messages(provider, env, claimed.id()).get(1).get("content"))
                .contains("provider crash"), String.valueOf(messages(provider, env, claimed.id())));

        Env tx = new Env(reg, r.store);
        tx.beginTransaction();
        AgentSessionService rollbackSvc = new AgentSessionService((e, s) -> toolCall("c2",
                "create_partner", "{\"name\":\"Frank\"}"))
                .withApprovalTools(Set.of());
        Session inTx = rollbackSvc.create(tx, "Create Frank", 4, 5_000, "driver-1", 2_000L);
        StepResult stepped = rollbackSvc.advance(tx, inTx.id(), "driver-1", 2_000L, 30_000L);
        eq(stepped.iterations(), 1);
        eq(partners(tx), 1);
        tx.rollbackTransaction();
        eq(partners(env), 0);
        Session persisted = rollbackSvc.get(env, inTx.id());
        isFalse("running".equals(persisted.state()), "no dangling running session after rollback: " + persisted.state() + " err=" + persisted.error() + " rolled=" + persisted.rolledBack());
        isTrue(persisted.rolledBack(), "session records rolled_back marker");
        isTrue(String.valueOf(messages(rollbackSvc, env, inTx.id()).get(0).get("content"))
                .contains("rolled_back"), "transcript records rolled_back marker");
    }

    @Test("Given a durable session pinned to a registry generation; when a different uid or an ACL-denied human attempts to hand off the session; then the handoff is refused with unchanged generation and data; when neutralization is enabled for a restricted caller; then the step is blocked with unchanged generation and data")
    public void crossUidAclAndNeutralizationAreBlocked() throws Exception {
        Runtime r = new Runtime();
        Registry reg = publishWriter(r);
        Env env = new Env(reg, r.store);
        AgentSessionService svc = byIteration(Map.of(0, toolCall("c1", "create_partner",
                "{\"name\":\"Grace\"}")));
        Session session = svc.create(env, "Create Grace", 4, 5_000, "driver", 1_000L);
        eq(svc.advance(env, session.id(), "driver", 1_000L, 30_000L).state(), "awaiting_human");
        long generation = svc.get(env, session.id()).generation();

        Env otherUid = new Env(reg, r.store, 42);
        throwsOf(IllegalArgumentException.class,
                () -> svc.handoff(otherUid, session.id(), "approve", null));
        Env aclDenied = new Env(reg, r.store, Env.SUPERUSER_ID, denyWrite(AgentDefs.SESSION));
        throwsOf(Exception.class, () -> svc.handoff(aclDenied, session.id(), "approve", null));
        eq(svc.get(env, session.id()).generation(), generation);
        eq(svc.get(env, session.id()).state(), "awaiting_human");
        eq(partners(env), 0);

        Neutralization.setNeutralized(r.root, true, "test");
        try {
            StepResult blocked = svc.advance(env, session.id(), "driver", 1_100L, 30_000L);
            eq(blocked.state(), "error");
            isTrue(String.valueOf(blocked.output()).contains("neutralized"),
                    String.valueOf(blocked.output()));
            eq(svc.get(env, session.id()).generation(), generation);
            eq(partners(env), 0);
        } finally {
            Neutralization.setNeutralized(r.root, false, "test");
        }
    }

    @Test("Given a durable session pinned to an older registry generation; when a driver advances the session against the current generation; then the session pauses with pending_tool_call and transcript intact; and human migration re-validates the pending call against the new generation before resuming")
    public void generationChangePausesUntilHumanMigration() throws Exception {
        Runtime r = new Runtime();
        Registry oldReg = publishWriter(r);
        Env env = new Env(oldReg, r.store);
        AgentSessionService svc = byIteration(Map.of(
                0, toolCall("c1", "create_partner", "{\"name\":\"Heidi\"}"),
                1, text("Heidi created")));
        Session created = svc.create(env, "Create Heidi", 4, 5_000, "driver", 1_000L);
        eq(svc.advance(env, created.id(), "driver", 1_000L, 30_000L).state(), "awaiting_human");
        int beforeMsgs = messages(svc, env, created.id()).size();

        Registry newReg = publishWriter(r);
        isTrue(newReg.generation > oldReg.generation, "generation advanced");
        Env nextEnv = new Env(newReg, r.store);
        StepResult paused = svc.advance(nextEnv, created.id(), "driver", 1_100L, 30_000L);
        eq(paused.state(), "paused");
        Session pausedRow = svc.get(nextEnv, created.id());
        eq(pausedRow.generation(), oldReg.generation);
        isTrue(String.valueOf(pausedRow.pendingToolCall()).contains("create_partner"),
                String.valueOf(pausedRow.pendingToolCall()));
        eq(messages(svc, nextEnv, created.id()).size(), beforeMsgs);

        Map<String, Object> migrated = svc.handoff(nextEnv, created.id(), "migrate", null);
        eq(String.valueOf(migrated.get("state")), "running");
        eq(svc.get(nextEnv, created.id()).generation(), newReg.generation);
        eq(svc.get(nextEnv, created.id()).resumeCount(), 1);
        isTrue(String.valueOf(messages(svc, nextEnv, created.id()).get(beforeMsgs).get("content"))
                .contains("\"decision\":\"migrate\""), "migration decision audited");
        eq(svc.advance(nextEnv, created.id(), "driver", 1_200L, 30_000L).state(), "done");
        eq(partners(nextEnv), 1);
    }
}
