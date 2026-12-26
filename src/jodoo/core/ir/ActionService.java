package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Odoo ir.actions* semantics: act_window view precedence, bound action
 * discovery and action descriptors for the webclient.
 */
public final class ActionService {
    private static final int MAX_TAG_LENGTH = 128;
    private static final int MAX_CONTEXT_LENGTH = 4096;
    private static final int MAX_PARAMS_LENGTH = 16384;
    private static final java.util.regex.Pattern CLIENT_TAG = java.util.regex.Pattern.compile(
            "[A-Za-z0-9_.:/-]+");

    private ActionService() {}

    /** Odoo act_window._compute_views: view_ids, then view_id mode, then remaining view_mode. */
    public static List<List<Object>> views(Env env, int actWindowId) {
        Map<String, Object> row = requireRow(env, IrDefs.IR_ACTIONS_ACT_WINDOW, actWindowId);
        List<Map<String, Object>> bindings = new ArrayList<>();
        for (Map<String, Object> b : env.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, List.of(), List.of()))
            if (actWindowId == num(b.get("act_window_id"))) bindings.add(b);
        bindings.sort(Comparator.comparingInt((Map<String, Object> b) -> num(b.get("sequence")))
                .thenComparingInt(b -> num(b.get("id"))));

        List<List<Object>> out = new ArrayList<>();
        Set<String> got = new LinkedHashSet<>();
        for (Map<String, Object> b : bindings) {
            String mode = str(b.get("view_mode"));
            got.add(mode);
            Object vid = b.get("view_id");
            out.add(Arrays.asList(vid == null ? null : num(vid), mode));
        }
        List<String> missing = new ArrayList<>();
        for (String mode : modes(row)) if (!got.contains(mode)) missing.add(mode);

        Object preferred = row.get("view_id");
        if (preferred != null) {
            String type = str(env.read(IrDefs.IR_UI_VIEW, num(preferred), "type"));
            if (type != null && missing.remove(type)) {
                List<List<Object>> reordered = new ArrayList<>();
                reordered.add(List.of(num(preferred), type));
                reordered.addAll(out);
                out = reordered;
            }
        }
        for (String mode : missing) out.add(Arrays.asList(null, mode));
        return out;
    }

    /** Odoo action descriptor ({@code type, views, ...}) used by load_action / get_action. */
    public static Map<String, Object> descriptor(Env env, String actionModel, int actionId) {
        if (!IrDefs.ACTION_MODELS.contains(actionModel))
            throw new IllegalArgumentException("unknown action model: " + actionModel);
        Map<String, Object> row = requireRow(env, actionModel, actionId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", actionId);
        out.put("type", str(row.get("type")) != null ? row.get("type") : actionModel);
        out.put("name", row.get("name"));
        out.put("binding_model_id", row.get("binding_model_id"));
        out.put("binding_type", row.get("binding_type"));
        if (env.reg.model(XmlIds.MODEL) != null)
            out.put("xmlid", XmlIds.externalId(env, actionModel, actionId));
        copyIfPresent(out, row, "target", "context", "domain", "help", "path", "usage", "icon");
        switch (actionModel) {
            case IrDefs.IR_ACTIONS_ACT_WINDOW -> {
                copyIfPresent(out, row, "res_model", "view_mode", "view_id", "search_view_id",
                        "res_id", "limit");
                out.put("views", views(env, actionId));
            }
            case IrDefs.IR_ACTIONS_ACT_URL -> copyIfPresent(out, row, "url", "target");
            case IrDefs.IR_ACTIONS_CLIENT -> {
                copyIfPresent(out, row, "tag", "res_model");
                out.put("params", clientObject(row.get("params"), MAX_PARAMS_LENGTH, "params"));
            }
            case IrDefs.IR_ACTIONS_SERVER -> {
                copyIfPresent(out, row, "state", "code", "method", "value");
                out.put("model_name", env.read(IrDefs.IR_ACTIONS_SERVER, actionId, "model_name"));
            }
            case IrDefs.IR_ACTIONS_REPORT -> copyIfPresent(out, row, "model", "report_name",
                    "report_type", "print_report_name", "attachment", "multi");
            default -> { /* ir.actions.act_window_close has no payload */ }
        }
        return out;
    }

    /** Resolves an external ID to an action descriptor. */
    public static Map<String, Object> resolve(Env env, String xmlid) {
        XmlIds.Ref ref = XmlIds.ref(env, xmlid);
        return descriptor(env, ref.model(), ref.resId());
    }

    /** Bound actions available for a res_model (Odoo binding_model_id / binding_type). */
    public static List<Map<String, Object>> bindings(Env env, String resModel, String bindingType) {
        Integer metaId = null;
        for (Map<String, Object> row : env.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of()))
            if (resModel != null && resModel.equals(row.get("model"))) metaId = num(row.get("id"));
        if (metaId == null) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        for (String model : IrDefs.ACTION_MODELS) {
            if (IrDefs.IR_ACTIONS_ACT_WINDOW_CLOSE.equals(model)) continue;
            for (Map<String, Object> row : env.searchRead(model, List.of(), List.of())) {
                if (row.get("binding_model_id") == null || metaId != num(row.get("binding_model_id"))) continue;
                if (bindingType != null && !bindingType.equals(row.get("binding_type"))) continue;
                out.add(descriptor(env, model, num(row.get("id"))));
            }
        }
        out.sort(Comparator.comparing(d -> str(d.get("name")),
                Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    /** Validates view_mode syntax/uniqueness and res_model existence on act_window. */
    public static void validateActWindow(Env env, Map<String, Object> vals, Integer selfId) {
        Map<String, Object> merged = merged(env, IrDefs.IR_ACTIONS_ACT_WINDOW, vals, selfId);
        Object vm = merged.get("view_mode");
        if (vm == null || str(vm).isBlank())
            throw new IllegalArgumentException("view_mode is required");
        List<String> list = modes(merged);
        if (list.isEmpty() || list.size() != new LinkedHashSet<>(list).size()
                || !IrDefs.VIEW_TYPES.containsAll(list))
            throw new IllegalArgumentException("invalid view_mode: " + vm);
        Object resModel = merged.get("res_model");
        if (resModel != null) {
            jodoo.core.meta.Model target = env.reg.model(str(resModel));
            if (target == null || target.abstractModel)
                throw new IllegalArgumentException("unknown res_model: " + resModel);
        }
    }

    /** Serializes dict-valued client action context/params like Odoo's inverse method. */
    public static Map<String, Object> normalizeClientVals(Map<String, Object> vals) {
        Map<String, Object> out = new LinkedHashMap<>(vals);
        for (String key : List.of("context", "params")) {
            if (out.get(key) instanceof Map<?, ?>)
                out.put(key, Json.stringify(out.get(key)));
        }
        return out;
    }

    /** Validates Odoo ir.actions.client tag, context expression, params dict and destination model. */
    public static void validateClient(Env env, Map<String, Object> vals, Integer selfId) {
        Map<String, Object> merged = merged(env, IrDefs.IR_ACTIONS_CLIENT, vals, selfId);
        Object tag = merged.get("tag");
        String rawTag = str(tag);
        if (rawTag == null || rawTag.isBlank() || rawTag.length() > MAX_TAG_LENGTH
                || rawTag.startsWith("__") || !CLIENT_TAG.matcher(rawTag).matches())
            throw new IllegalArgumentException("invalid client action tag: " + tag);
        clientObject(merged.get("context"), MAX_CONTEXT_LENGTH, "context");
        clientObject(merged.get("params"), MAX_PARAMS_LENGTH, "params");
        Object resModel = merged.get("res_model");
        if (resModel != null && !str(resModel).isBlank() && env.reg.model(str(resModel)) == null)
            throw new IllegalArgumentException("unknown res_model: " + resModel);
    }

    /** Parses a bounded JSON-object payload (Odoo's client action context/params dict). */
    private static Map<String, Object> clientObject(Object raw, int maxLength, String field) {
        if (raw == null) return Map.of();
        if (raw instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            return typed;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || "{}".equals(text)) return Map.of();
        if (text.length() > maxLength)
            throw new IllegalArgumentException("client action " + field + " exceeds " + maxLength + " characters");
        Object parsed;
        try {
            parsed = Json.parse(text);
        } catch (IllegalArgumentException bad) {
            throw new IllegalArgumentException("invalid client action " + field + ": " + bad.getMessage());
        }
        if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("client action " + field + " must be a JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) parsed;
        return out;
    }

    /** Enforces Odoo's unique (act_window_id, view_mode) constraint on view bindings. */
    public static void validateActWindowView(Env env, Map<String, Object> vals, Integer selfId) {
        Map<String, Object> merged = merged(env, IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, vals, selfId);
        if (merged.get("act_window_id") == null || merged.get("view_mode") == null) return;
        int actId = num(merged.get("act_window_id"));
        String mode = str(merged.get("view_mode"));
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW, List.of(), List.of())) {
            int id = num(row.get("id"));
            if (selfId != null && id == selfId) continue;
            if (actId == num(row.get("act_window_id")) && mode.equals(row.get("view_mode")))
                throw new IllegalArgumentException("duplicate view_mode " + mode + " for act_window #" + actId);
        }
    }

    private static Map<String, Object> merged(Env env, String model,
                                              Map<String, Object> vals, Integer selfId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (selfId != null) {
            Map<String, Object> row = env.store.get(model, selfId);
            if (row == null) throw new IllegalArgumentException("missing " + model + " row #" + selfId);
            out.putAll(row);
        }
        out.putAll(vals);
        return out;
    }

    private static Map<String, Object> requireRow(Env env, String model, int id) {
        Map<String, Object> row = env.store.get(model, id);
        if (row == null) throw new IllegalArgumentException("missing " + model + " row #" + id);
        return row;
    }

    private static void copyIfPresent(Map<String, Object> out, Map<String, Object> row, String... keys) {
        for (String k : keys) if (row.containsKey(k)) out.put(k, row.get(k));
    }

    private static List<String> modes(Map<String, Object> row) {
        List<String> out = new ArrayList<>();
        String raw = str(row.get("view_mode"));
        if (raw == null) return out;
        for (String part : raw.split(",", -1)) {
            if (part.isEmpty()) continue;
            if (!part.equals(part.trim()) || part.chars().anyMatch(Character::isWhitespace))
                throw new IllegalArgumentException("invalid view_mode: " + raw);
            out.add(part);
        }
        return out;
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
