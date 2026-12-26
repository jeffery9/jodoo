package jodoo.core.agent;

import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AutomationDefs;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.Constraint;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R48 bounded, generation-pinned and ACL-filtered projection of the business ontology.
 * Every fact carries a source pointer; anything outside the snapshot or ambiguous is
 * reported with an explicit {@code unknown} marker instead of an invented rule.
 * {@link #simulateChange} evaluates in a rollback-only sandbox {@link Env} with
 * automation and webhook side effects suppressed; nothing is ever committed here.
 */
public final class RuleSnapshotService {
    public static final int MAX_FIELDS = 64;
    public static final int MAX_RULES = 32;
    public static final int MAX_EVIDENCE = 32;
    public static final int MAX_SNAPSHOT_CHARS = 16_384;
    private static final int MAX_DIFF_FIELDS = 32;

    private RuleSnapshotService() {}

    public static Map<String, Object> snapshot(Env env, String model) {
        return snapshot(env, model, env.reg.generation);
    }

    /** Generation-pinned snapshot; a generation mismatch yields an explicit unknown marker. */
    public static Map<String, Object> snapshot(Env env, String model, long expectedGeneration) {
        Neutralization.assertEgressAllowed(env, "ai.reasoning");
        long current = env.reg.generation;
        if (expectedGeneration != current)
            return unknown(current, "generation mismatch: expected " + expectedGeneration
                    + ", current " + current, source("registry", "generation", current));
        Model def = model == null ? null : env.reg.model(model);
        if (def == null || def.abstractModel)
            return unknown(current, "unknown concrete model: " + model,
                    source("registry", "model", current));
        Set<String> visible = visibleFields(env, model, def);
        if (visible.isEmpty())
            return unknown(current, "no visible fields for model: " + model,
                    source("ir.model.fields", model, current));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", current);
        out.put("model", model);
        out.put("unknown", false);
        List<Map<String, Object>> fields = new ArrayList<>();
        for (String name : visible) {
            if (fields.size() >= MAX_FIELDS) break;
            FieldDef f = def.fields.get(name);
            if (f == null) continue;
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("name", name);
            fact.put("type", String.valueOf(f.type));
            fact.put("required", f.required);
            if (f.compute != null) fact.put("compute", f.compute);
            if (f.depends != null && !f.depends.isEmpty()) fact.put("depends", List.copyOf(f.depends));
            if (f.ondelete != null) fact.put("ondelete", String.valueOf(f.ondelete));
            if (f.track) fact.put("track", true);
            if (f.groups != null && !f.groups.isEmpty()) fact.put("groups", List.copyOf(f.groups));
            fact.put("source", source(model, "field:" + name, current));
            fields.add(fact);
        }
        out.put("fields", fields);
        List<Map<String, Object>> methods = new ArrayList<>();
        for (String name : def.methodNames()) {
            if (methods.size() >= MAX_FIELDS) break;
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("name", name);
            fact.put("kind", String.valueOf(def.methodKind(name)));
            fact.put("layers", def.methodChain(name));
            fact.put("source", source(model, "method:" + name, current));
            methods.add(fact);
        }
        out.put("methods", methods);
        List<Map<String, Object>> constraints = new ArrayList<>();
        for (Constraint c : def.constraints()) {
            if (constraints.size() >= MAX_RULES) break;
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("fields", c.fields());
            fact.put("method", c.method());
            fact.put("source", source(model, "constraint:" + c.method(), current));
            constraints.add(fact);
        }
        out.put("constraints", constraints);
        out.put("acl", aclSummary(env, model, current));
        out.put("automation", automation(env, model, current));
        Map<String, Object> process = new LinkedHashMap<>();
        process.put("server_action_count", env.reg.serverActions.size());
        process.put("event_sources", eventSources(env.reg));
        process.put("source", source("registry", "process", current));
        out.put("process", process);
        if (Json.stringify(out).length() > MAX_SNAPSHOT_CHARS)
            return unknown(current, "snapshot bounds exceeded", source("registry", "bounds", current));
        return out;
    }

    /** Explains a record's process position and denial reasons with generation-pinned evidence. */
    public static Map<String, Object> explain(Env env, String model, int recordId) {
        Map<String, Object> snap = snapshot(env, model);
        if (Boolean.TRUE.equals(snap.get("unknown"))) return snap;
        long generation = env.reg.generation;
        Set<String> visible = new LinkedHashSet<>();
        for (Object item : (List<?>) snap.get("fields"))
            visible.add(String.valueOf(((Map<?, ?>) item).get("name")));
        List<Map<String, Object>> rows = env.read(model, List.of(recordId), new ArrayList<>(visible));
        if (rows.isEmpty())
            return unknown(generation, "record not visible: " + model + "#" + recordId,
                    source(model, "record:" + recordId, generation));
        Map<String, Object> out = new LinkedHashMap<>(snap);
        out.put("record", rows.get(0));
        out.put("record_source", source(model, "record:" + recordId, generation));
        List<Map<String, Object>> position = new ArrayList<>();
        for (Object item : (List<?>) snap.get("automation")) {
            Map<?, ?> rule = (Map<?, ?>) item;
            if (Boolean.FALSE.equals(rule.get("active"))) continue;
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("trigger", rule.get("trigger"));
            hit.put("fields", rule.get("trigger_field_ids"));
            hit.put("source", rule.get("source"));
            position.add(hit);
        }
        for (String field : visible) {
            if (!env.reg.triggersFor(model, field).isEmpty()) {
                position.add(Map.of("compute_trigger", field,
                        "source", source(model, "field:" + field, generation)));
                if (position.size() >= MAX_RULES) break;
            }
        }
        out.put("process_position", position);
        Map<String, Object> denial = new LinkedHashMap<>();
        boolean allowed = true;
        try { env.checkAccess(model, "write"); }
        catch (Exception e) { allowed = false; }
        denial.put("allowed", allowed);
        denial.put("reason", allowed ? null : "ACL denied");
        denial.put("source", source(AclDefs.IR_MODEL_ACCESS, model, generation));
        out.put("denial", denial);
        out.put("evidence", evidence(snap, generation));
        return out;
    }

    /** Dry-run simulation with guaranteed rollback and zero external I/O. */
    public static Map<String, Object> simulateChange(Env env, String model, String operation,
                                                     Integer recordId, Map<String, Object> vals) {
        Neutralization.assertEgressAllowed(env, "ai.reasoning");
        Map<String, Object> snap = snapshot(env, model);
        if (Boolean.TRUE.equals(snap.get("unknown"))) return snap;
        long generation = env.reg.generation;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("simulated", true);
        out.put("committed", false);
        out.put("generation", generation);
        out.put("snapshot_generation", generation);
        out.put("model", model);
        out.put("operation", operation);
        out.put("unknown", false);
        Map<String, Object> diff = new LinkedHashMap<>();
        List<Map<String, Object>> hits = new ArrayList<>();
        List<Map<String, Object>> evidence = evidence(snap, generation);
        boolean unknown = false;
        Env sandbox = new Env(env.reg, env.store, env.uid, env.acl)
                .withContext(Map.of("skip_automation", true, "skip_webhook_events", true));
        sandbox.beginTransaction();
        try {
            Map<String, Object> before = null;
            if (recordId != null && !"create".equals(operation)) {
                List<Map<String, Object>> rows = sandbox.read(model, List.of(recordId), List.of());
                if (!rows.isEmpty()) before = rows.get(0);
            }
            Map<String, Object> after = null;
            if ("create".equals(operation)) {
                int created = sandbox.create(model, vals == null ? Map.of() : vals);
                after = sandbox.read(model, List.of(created), List.of()).get(0);
            } else if ("write".equals(operation)) {
                if (recordId == null) unknown = true;
                else {
                    sandbox.write(model, List.of(recordId), vals == null ? Map.of() : vals);
                    after = sandbox.read(model, List.of(recordId), List.of()).get(0);
                }
            } else if ("unlink".equals(operation)) {
                if (recordId == null) unknown = true;
                else sandbox.unlink(model, List.of(recordId));
            } else unknown = true;
            Set<String> changed = new LinkedHashSet<>();
            if (vals != null) changed.addAll(vals.keySet());
            if (before != null) changed.addAll(before.keySet());
            if (after != null) changed.addAll(after.keySet());
            int count = 0;
            for (String field : changed) {
                if (count++ >= MAX_DIFF_FIELDS) break;
                Object oldValue = before == null ? null : before.get(field);
                Object newValue = after == null ? null : after.get(field);
                if (java.util.Objects.equals(oldValue, newValue)) continue;
                Map<String, Object> delta = new LinkedHashMap<>();
                delta.put("before", oldValue);
                delta.put("after", newValue);
                delta.put("source", source(model, "field:" + field, generation));
                diff.put(field, delta);
            }
            for (Object item : (List<?>) snap.get("automation")) {
                Map<?, ?> rule = (Map<?, ?>) item;
                if (Boolean.FALSE.equals(rule.get("active"))) continue;
                String trigger = String.valueOf(rule.get("trigger"));
                boolean match = ("create".equals(operation) && trigger.contains("on_create"))
                        || ("write".equals(operation) && trigger.contains("on_write"))
                        || ("unlink".equals(operation) && trigger.contains("on_unlink"));
                if (match) hits.add(Map.of("kind", "automation", "trigger", trigger,
                        "source", String.valueOf(rule.get("source"))));
            }
            for (Object item : (List<?>) snap.get("constraints")) {
                Map<?, ?> constraint = (Map<?, ?>) item;
                if (vals != null && !java.util.Collections.disjoint(
                        (List<?>) constraint.get("fields"), vals.keySet()))
                    hits.add(Map.of("kind", "constraint",
                            "method", String.valueOf(constraint.get("method")),
                            "source", String.valueOf(constraint.get("source"))));
            }
            if (vals != null) {
                for (String field : vals.keySet()) {
                    for (Registry.ComputedSpec spec : env.reg.triggersFor(model, field))
                        hits.add(Map.of("kind", "compute",
                                "target", spec.model() + "." + spec.field(),
                                "source", source(spec.model(), "field:" + spec.field(), generation)));
                }
            }
            hits.add(Map.of("kind", "cascade", "source",
                    source("registry", "incomingReferences:" + model, generation)));
        } catch (Exception e) {
            hits.add(Map.of("kind", "denial_or_constraint", "error", e.getClass().getSimpleName(),
                    "source", source(AclDefs.IR_MODEL_ACCESS, model, generation)));
        } finally {
            sandbox.rollbackTransaction();
        }
        out.put("diff", diff);
        out.put("hits", hits);
        out.put("evidence", evidence);
        out.put("unknown", unknown);
        return out;
    }

    /** Persists a reasoning conclusion and its evidence in the R46 session transcript. */
    public static void recordReasoning(Env env, int sessionId, int runId, String tool,
                                       Map<String, Object> result) {
        Env sys = new Env(env.reg, env.store);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("session_id", sessionId);
        vals.put("run_id", runId);
        vals.put("tool", tool);
        vals.put("generation", env.reg.generation);
        vals.put("snapshot_generation", result.get("generation") == null
                ? env.reg.generation : result.get("generation"));
        vals.put("conclusion", truncate(Json.stringify(result), 4_096));
        vals.put("evidence", truncate(Json.stringify(result.get("evidence")), 4_096));
        vals.put("unknown", Boolean.TRUE.equals(result.get("unknown")));
        try { sys.create(AgentDefs.REASONING, vals); }
        catch (Exception ignored) { /* reasoning is auxiliary and never aborts the business step */ }
    }

    public static List<Map<String, Object>> reasoning(Env env, int sessionId) {
        Env sys = new Env(env.reg, env.store);
        List<Integer> ids = sys.search(AgentDefs.REASONING,
                Query.of().domain(List.of(List.of("session_id", "=", sessionId))));
        List<Map<String, Object>> rows = sys.read(AgentDefs.REASONING, ids, List.of());
        rows.sort(java.util.Comparator.comparingInt(r -> ((Number) r.get("id")).intValue()));
        return List.copyOf(rows);
    }

    private static Map<String, Object> unknown(long generation, String reason,
                                               Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unknown", true);
        out.put("generation", generation);
        out.put("reason", reason);
        out.put("evidence", List.of(source));
        return out;
    }

    private static Map<String, Object> source(String model, String key, long generation) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", model);
        out.put("key", key);
        out.put("generation", generation);
        return out;
    }

    private static Set<String> visibleFields(Env env, String model, Model def) {
        Set<String> visible = new LinkedHashSet<>();
        if (env.hasAcl()) {
            try { visible.addAll(env.acl.visibleFields(env, model)); }
            catch (Exception e) { return Set.of(); }
        } else visible.addAll(def.fields.keySet());
        visible.retainAll(def.fields.keySet());
        return visible;
    }

    private static Map<String, Object> aclSummary(Env env, String model, long generation) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("can_read", allowed(env, model, "read"));
        out.put("can_write", allowed(env, model, "write"));
        out.put("can_create", allowed(env, model, "create"));
        out.put("can_unlink", allowed(env, model, "unlink"));
        Env sys = env.sudo();
        int rules = 0;
        if (sys.reg.model(jodoo.core.ir.AclDefs.IR_RULE) != null)
            rules = sys.search(jodoo.core.ir.AclDefs.IR_RULE,
                    List.of(List.of("model_id", "=", BddModelId.of(sys, model)))).size();
        out.put("rule_count", rules);
        out.put("source", source(AclDefs.IR_MODEL_ACCESS, model, generation));
        return out;
    }

    private static boolean allowed(Env env, String model, String mode) {
        try { env.checkAccess(model, mode); return true; }
        catch (Exception e) { return false; }
    }

    private static List<Map<String, Object>> automation(Env env, String model, long generation) {
        List<Map<String, Object>> out = new ArrayList<>();
        Env sys = env.sudo();
        if (sys.reg.model(AutomationDefs.MODEL) == null) return out;
        int modelId = BddModelId.of(sys, model);
        List<Map<String, Object>> rows = sys.searchRead(AutomationDefs.MODEL,
                List.of(List.of("model_id", "=", modelId)),
                List.of("id", "name", "trigger", "trigger_field_ids", "active"));
        for (Map<String, Object> row : rows) {
            if (out.size() >= MAX_RULES) break;
            Map<String, Object> fact = new LinkedHashMap<>();
            fact.put("name", row.get("name"));
            fact.put("trigger", row.get("trigger"));
            fact.put("trigger_field_ids", row.get("trigger_field_ids"));
            fact.put("active", row.get("active"));
            fact.put("source", source(AutomationDefs.MODEL,
                    "id:" + row.get("id"), generation));
            out.add(fact);
        }
        return out;
    }

    private static List<Map<String, Object>> eventSources(Registry reg) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (reg.automationHook != null)
            out.add(Map.of("kind", "automation_hook",
                    "class", reg.automationHook.getClass().getSimpleName()));
        if (reg.busHook != null)
            out.add(Map.of("kind", "bus_hook", "class", reg.busHook.getClass().getSimpleName()));
        return out;
    }

    private static List<Map<String, Object>> evidence(Map<String, Object> snap, long generation) {
        List<Map<String, Object>> out = new ArrayList<>();
        // Rule sources take priority over field sources when the evidence cap is reached.
        for (Object item : (List<?>) snap.get("automation")) {
            if (out.size() >= MAX_EVIDENCE) break;
            out.add((Map<String, Object>) ((Map<?, ?>) item).get("source"));
        }
        for (Object item : (List<?>) snap.get("constraints")) {
            if (out.size() >= MAX_EVIDENCE) break;
            out.add((Map<String, Object>) ((Map<?, ?>) item).get("source"));
        }
        for (Object item : (List<?>) snap.get("fields")) {
            if (out.size() >= MAX_EVIDENCE) break;
            out.add((Map<String, Object>) ((Map<?, ?>) item).get("source"));
        }
        out.add(source(AclDefs.IR_MODEL_ACCESS, String.valueOf(snap.get("model")), generation));
        return out;
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max) + "...[truncated]";
    }

    /** Resolves an ir.model id without importing ir internals into this service. */
    private static final class BddModelId {
        static int of(Env env, String model) {
            List<Integer> ids = env.search(MetaModelDefs.IR_MODEL,
                    List.of(List.of("model", "=", model)));
            return ids.isEmpty() ? 0 : ids.get(0);
        }
    }
}
