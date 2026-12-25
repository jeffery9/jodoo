package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.meta.CallContext;
import jodoo.core.meta.MetaModelDefs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * R29: evaluates active base.automation rules on the caller's CallContext
 * (Env), with no implicit sudo and a bounded reentry depth.
 */
public final class AutomationService {
    private static final int MAX_DEPTH = 5;
    private static final ThreadLocal<AtomicInteger> DEPTH =
            ThreadLocal.withInitial(AtomicInteger::new);
    private static final ThreadLocal<Set<Integer>> ACTIVE =
            ThreadLocal.withInitial(HashSet::new);

    private AutomationService() {}

    public static void run(CallContext ctx, String trigger, String model,
                           Collection<Integer> ids, Set<String> fields) throws Exception {
        if (Boolean.TRUE.equals(ctx.context().get("skip_automation"))) return;
        if (ids == null || ids.isEmpty()) return;
        if (ctx.ids(AutomationDefs.MODEL).isEmpty()) return;
        if (DEPTH.get().incrementAndGet() > MAX_DEPTH) {
            DEPTH.get().decrementAndGet();
            throw new IllegalStateException("automation reentry bound exceeded (" + MAX_DEPTH + ")");
        }
        try {
            List<Integer> rules = ctx.search(AutomationDefs.MODEL,
                    List.of(List.of("active", "=", true)));
            if (rules.isEmpty()) return;
            List<Map<String, Object>> rows = ctx.read(AutomationDefs.MODEL, rules,
                    List.of("name", "model_id", "trigger", "trigger_field_ids", "action_id", "sequence"));
            rows.sort(Comparator.comparingInt(r -> r.get("sequence") instanceof Number n ? n.intValue() : 10));
            List<Integer> target = List.copyOf(ids);
            for (Map<String, Object> row : rows) {
                if (!matches(ctx, row, trigger, model, fields)) continue;
                int actionId = Values.idsOf(row.get("action_id")).stream().findFirst().orElse(0);
                if (actionId == 0) continue;
                if (!ACTIVE.get().add(actionId)) continue;
                try {
                    Map<String, Object> context = new LinkedHashMap<>();
                    context.put("active_model", model);
                    context.put("active_ids", target);
                    context.put("active_id", target.get(0));
                    ctx.invoke(IrDefs.IR_ACTIONS_SERVER, List.of(actionId), "run", context);
                } finally {
                    ACTIVE.get().remove(actionId);
                }
            }
        } finally {
            DEPTH.get().decrementAndGet();
            if (DEPTH.get().get() == 0) ACTIVE.remove();
        }
    }

    private static boolean matches(CallContext ctx, Map<String, Object> row,
                                   String trigger, String model, Set<String> fields) {
        List<Integer> modelIds = Values.idsOf(row.get("model_id"));
        if (modelIds.isEmpty()) return false;
        Object target = ctx.read(MetaModelDefs.IR_MODEL, modelIds.get(0), "model");
        if (target == null || !model.equals(String.valueOf(target))) return false;
        String ruleTrigger = String.valueOf(row.get("trigger"));
        boolean triggerMatch = ruleTrigger.equals(trigger)
                || ("on_create_or_write".equals(ruleTrigger)
                    && ("on_create".equals(trigger) || "on_write".equals(trigger)));
        if (!triggerMatch) return false;
        if ("on_write".equals(trigger)) {
            Object watch = row.get("trigger_field_ids");
            if (watch != null && !String.valueOf(watch).isBlank()) {
                Set<String> watched = new HashSet<>();
                for (String part : String.valueOf(watch).split(",")) {
                    String f = part.trim();
                    if (!f.isEmpty()) watched.add(f);
                }
                if (fields == null || fields.stream().noneMatch(watched::contains)) return false;
            }
        }
        return true;
    }
}
