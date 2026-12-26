package jodoo.core.bdd;

import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.AgentSessionService.Session;
import jodoo.core.agent.AgentSessionService.StepResult;
import jodoo.core.agent.ModelProvider;
import jodoo.core.agent.RuleSnapshotService;
import jodoo.core.agent.ToolRegistry;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AutomationDefs;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R48 business process and rule reasoning. */
public class AgentRuleReasoningBddTest {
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

    private static int automationOnName(Runtime r) throws Exception {
        int modelId = BddSupport.modelId(r.root, "res.partner");
        int actionId = r.root.create(IrDefs.IR_ACTIONS_SERVER,
                Map.of("name", "Notify name change", "model_id", modelId));
        return r.root.create(AutomationDefs.MODEL, Map.of(
                "name", "On name change", "model_id", modelId,
                "trigger", "on_write", "trigger_field_ids", "name",
                "action_id", actionId));
    }

    private static AccessControl restrictedAcl() {
        return new AccessControl() {
            @Override public void checkModel(Env env, String model, String mode) {
                if ("res.partner".equals(model) && "write".equals(mode))
                    throw new IllegalStateException("DENIAL_RULE_SECRET_XYZ forbids write");
            }
            @Override public void checkFields(Env env, String model,
                                              Collection<String> fields, String mode) { }
            @Override public Set<String> visibleFields(Env env, String model) {
                Set<String> out = new java.util.LinkedHashSet<>(
                        env.reg.model(model).fields.keySet());
                out.remove("comment");
                return out;
            }
            @Override public void checkRecords(Env env, String model,
                                               Collection<Integer> ids, String mode) { }
            @Override public void checkCreate(Env env, String model, int id) { }
            @Override public List<Object> ruleDomain(Env env, String model, String mode) {
                return List.of(List.of("name", "!=", "RULE_SECRET_XYZ"));
            }
        };
    }

    @Test("Given a generation-pinned rule snapshot with a model field compute and an automation trigger; when the agent explains a record through the reasoning tool; then the explanation cites verifiable source pointers for the process position and trigger rules")
    public void explainRecordWithEvidencePointers() throws Exception {
        Runtime r = new Runtime();
        automationOnName(r);
        int partner = r.root.create("res.partner", Map.of("name", "Acme"));
        Map<String, Object> snapshot = RuleSnapshotService.snapshot(r.root, "res.partner");
        eq(snapshot.get("generation"), r.mgr.current().generation);
        eq(snapshot.get("model"), "res.partner");
        isTrue(String.valueOf(snapshot.get("fields")).contains("source"), "field source pointers");
        isTrue(String.valueOf(snapshot.get("automation")).contains("base.automation"),
                "automation facts included");
        isFalse(Boolean.TRUE.equals(snapshot.get("unknown")), String.valueOf(snapshot));

        ToolRegistry tools = new ToolRegistry(r.mgr.current());
        Map<String, Object> explained = Json.object(Json.stringify(
                tools.execute(r.root, "explain_record",
                        "{\"model\":\"res.partner\",\"record_id\":" + partner + "}")));
        eq(((Number) explained.get("generation")).longValue(), r.mgr.current().generation);
        eq(explained.get("model"), "res.partner");
        isTrue(String.valueOf(explained.get("process_position")).contains("on_write"),
                String.valueOf(explained.get("process_position")));
        String wire = Json.stringify(explained);
        isTrue(wire.contains("res.partner"), "model source pointer");
        isTrue(wire.contains("base.automation"), "trigger source pointer");
        isTrue(wire.contains("generation"), "generation source pointer");
        isTrue(tools.isPure("explain_record"), "reasoning tool is pure");
    }

    @Test("Given a restricted caller Env with hidden fields and an ACL denial; when the agent explains the denied record; then the explanation reports the denial with source pointers and no hidden field names or rule secrets")
    public void denialExplainedWithoutLeaks() throws Exception {
        Runtime r = new Runtime();
        int partner = r.root.create("res.partner", Map.of("name", "Acme", "comment", "secret-note"));
        Env restricted = new Env(r.mgr.current(), r.store, 7, restrictedAcl());
        Map<String, Object> explained = RuleSnapshotService.explain(restricted, "res.partner", partner);
        Map<?, ?> denial = (Map<?, ?>) explained.get("denial");
        notNull(denial);
        eq(denial.get("allowed"), false);
        isTrue(String.valueOf(denial.get("source")).contains("generation"),
                String.valueOf(denial.get("source")));
        String wire = Json.stringify(explained);
        isFalse(wire.contains("DENIAL_RULE_SECRET_XYZ"), "no ACL rule secret leaked");
        isFalse(wire.contains("secret-note"), "no hidden field value leaked");
        isFalse(wire.contains("\"comment\""), "no hidden field name leaked");
    }

    @Test("Given a sandbox Env with a computed field, a constraint and an automation trigger; when the agent simulates a write through the reasoning tool; then the predicted diff, hits and evidence pointers are returned with complete rollback and zero external I/O; and non-pure tools such as execute_server_action are rejected in sandbox mode")
    public void simulateChangeRollsBackAndRejectsNonPureTools() throws Exception {
        Runtime r = new Runtime();
        automationOnName(r);
        int partner = r.root.create("res.partner", Map.of("name", "Acme"));
        ToolRegistry sandbox = new ToolRegistry(r.mgr.current()).sandboxTools();
        isTrue(sandbox.names().contains("get_rule_snapshot"));
        isTrue(sandbox.names().contains("explain_record"));
        isTrue(sandbox.names().contains("simulate_change"));
        isFalse(sandbox.names().contains("execute_server_action"), "non-pure tool excluded");
        throwsOf(IllegalArgumentException.class,
                () -> sandbox.execute(r.root, "execute_server_action", "{\"xmlid\":\"any\"}"));

        Map<String, Object> result = RuleSnapshotService.simulateChange(r.root, "res.partner",
                "write", partner, Map.of("name", "Acme Updated"));
        eq(result.get("simulated"), true);
        eq(result.get("committed"), false);
        eq(result.get("generation"), r.mgr.current().generation);
        isTrue(String.valueOf(result.get("diff")).contains("Acme Updated"),
                String.valueOf(result.get("diff")));
        isTrue(String.valueOf(result.get("hits")).contains("on_write"),
                String.valueOf(result.get("hits")));
        isTrue(String.valueOf(result.get("evidence")).contains("base.automation"),
                String.valueOf(result.get("evidence")));
        eq(r.root.read("res.partner", partner, "name"), "Acme");
        eq(r.store.ids(IrDefs.IR_MESSAGE_DELIVERY).size(), 0);
    }

    @Test("Given a reasoning session pinned to a registry generation; when the generation changes or neutralization is enabled; then the snapshot is invalidated or blocked with unchanged generation and data; when an out-of-bounds or ambiguous reasoning request occurs; then the result reports unknown and pauses the session for human handoff")
    public void generationNeutralizationAndUnknownHandoff() throws Exception {
        Runtime r = new Runtime();
        int partner = r.root.create("res.partner", Map.of("name", "Acme"));
        long generation = r.mgr.current().generation;
        Map<String, Object> stale = RuleSnapshotService.snapshot(r.root, "res.partner", generation + 1);
        eq(stale.get("unknown"), true);
        isTrue(String.valueOf(stale.get("reason")).contains("generation"),
                String.valueOf(stale.get("reason")));
        eq(r.mgr.current().generation, generation);

        Neutralization.setNeutralized(r.root, true, "test");
        try {
            throwsOf(jodoo.core.integration.Neutralization.NeutralizedException.class,
                    () -> RuleSnapshotService.snapshot(r.root, "res.partner"));
        } finally {
            Neutralization.setNeutralized(r.root, false, "test");
        }
        eq(r.mgr.current().generation, generation);
        eq(r.root.read("res.partner", partner, "name"), "Acme");

        AgentSessionService svc = new AgentSessionService((e, s) -> scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "explain_record", "{\"model\":\"unknown.model\",\"record_id\":1}"))),
                ModelProvider.text("unreachable"))));
        Session session = svc.create(r.root, "Explain unknown model", 4, 5_000, "driver", 1_000L);
        StepResult paused = svc.advance(r.root, session.id(), "driver", 1_000L, 30_000L);
        eq(paused.state(), "awaiting_human");
        List<Map<String, Object>> artifacts = RuleSnapshotService.reasoning(r.root, session.id());
        size(artifacts, 1);
        eq(artifacts.get(0).get("unknown"), true);
        eq(((Number) artifacts.get(0).get("generation")).longValue(), generation);
        eq(r.root.read("res.partner", partner, "name"), "Acme");
    }

    @Test("Given a durable session with a reasoning tool and a write-capable tool; when the provider calls a reasoning tool and then a write tool; then only the reasoning artifact is persisted until a human approves the write")
    public void reasoningNeverWritesWithoutApproval() throws Exception {
        Runtime r = new Runtime();
        int partner = r.root.create("res.partner", Map.of("name", "Acme"));
        ModelProvider provider = scripted(List.of(
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c1",
                        "explain_record", "{\"model\":\"res.partner\",\"record_id\":" + partner + "}"))),
                new ModelProvider.Reply("", List.of(new ModelProvider.ToolCall("c2",
                        "create", "{\"model\":\"res.partner\",\"vals\":{\"name\":\"Unapproved\"}}"))),
                ModelProvider.text("approved")));
        AgentSessionService svc = new AgentSessionService((e, s) -> provider);
        Session session = svc.create(r.root, "Explain then create", 6, 5_000, "driver", 1_000L);
        StepResult first = svc.advance(r.root, session.id(), "driver", 1_000L, 30_000L);
        eq(first.state(), "running");
        size(RuleSnapshotService.reasoning(r.root, session.id()), 1);
        eq(RuleSnapshotService.reasoning(r.root, session.id()).get(0).get("tool"), "explain_record");
        StepResult gated = svc.advance(r.root, session.id(), "driver", 1_050L, 30_000L);
        isTrue("awaiting_human".equals(gated.state()), String.valueOf(gated.steps()));
        eq(r.root.search("res.partner", List.of(List.of("name", "=", "Unapproved"))).size(), 0);
        svc.handoff(r.root, session.id(), "approve", null);
        eq(svc.advance(r.root, session.id(), "driver", 1_100L, 30_000L).state(), "done");
        eq(r.root.search("res.partner", List.of(List.of("name", "=", "Unapproved"))).size(), 1);
        size(RuleSnapshotService.reasoning(r.root, session.id()), 1);
    }
}
