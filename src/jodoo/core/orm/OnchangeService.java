package jodoo.core.orm;

import jodoo.core.expr.Expr;
import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * ORM onchange evaluation for unsaved form values.
 *
 * <p>Staged input and {@code @Onchange} method writes live in an in-memory
 * overlay and never persist. Triggered {@code @Onchange} methods run first on
 * that overlay, then dependent computed fields are refreshed, and finally a
 * legacy three-parameter {@code onchange} method layer (if declared) runs on
 * top with the staged result as its {@code invokeSuper} base.</p>
 */
public final class OnchangeService {
    static final String BASE_CONTEXT_KEY = "onchange_base_value";
    private static final int SYNTHETIC_ID = -1;

    private final Store store;
    private final AccessControl acl;

    public OnchangeService(Store store, AccessControl acl) {
        if (store == null) throw new IllegalArgumentException("store is required");
        this.store = store;
        this.acl = acl;
    }

    /** Evaluates an onchange request and returns a result dict filtered by field ACL. */
    public Map<String, Object> evaluate(Env env, String model, Map<String, Object> values,
                                        String fieldName, Map<String, Object> fieldOnchange)
            throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (model == null || model.isBlank())
            throw new IllegalArgumentException("model is required");
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel)
            throw new IllegalArgumentException("unknown model: " + model);
        boolean restricted = acl != null && env.uid != Env.SUPERUSER_ID;
        if (restricted) acl.checkModel(env, model, "read");
        Set<String> visible = restricted
                ? acl.visibleFields(env, model)
                : ModelIntrospector.fieldsGet(env.reg, model).keySet();
        Map<String, Object> input = cleanValues(values, visible);
        List<String> changed = changedFields(fieldName, input);

        Integer id = input.get("id") instanceof Number n ? n.intValue() : null;
        int rid = id == null || id <= 0 ? SYNTHETIC_ID : id;
        StagedStore overlay = new StagedStore(store, model, rid, input);
        Env sandbox = Env.overlay(env.reg, overlay, env.uid, null,
                Map.of("skip_automation", true));

        Map<String, Object> base = evaluateStaged(sandbox, overlay, model, def, rid, changed, visible);
        Map<String, Object> raw;
        if (def.methodNames().contains("onchange")) {
            Env layered = sandbox.withContext(Map.of(BASE_CONTEXT_KEY, base));
            Object invoked = layered.invoke(model, List.of(rid), "onchange", input,
                    fieldName == null ? "" : fieldName,
                    fieldOnchange == null ? Map.of() : fieldOnchange);
            if (!(invoked instanceof Map<?, ?> m))
                throw new IllegalArgumentException("onchange method must return a dictionary");
            raw = Json.object(Json.stringify(m));
        } else {
            raw = Map.of("value", base);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        Object value = raw.get("value");
        Map<String, Object> filtered = value instanceof Map<?, ?> m
                ? filter(Json.object(Json.stringify(m)), visible) : Map.of();
        out.put("value", filtered);
        if (raw.get("warning") instanceof Map<?, ?> w)
            out.put("warning", Json.object(Json.stringify(w)));
        if (raw.get("domain") instanceof Map<?, ?> d)
            out.put("domain", filterDomains(Json.object(Json.stringify(d)), visible));
        return out;
    }

    private static Map<String, Object> evaluateStaged(Env sandbox, StagedStore overlay,
                                                      String model, Model def, int rid,
                                                      List<String> changed, Set<String> visible)
            throws Exception {
        Set<String> changedSet = new LinkedHashSet<>(changed);
        for (Map.Entry<String, List<String>> e : def.onchangeMethods.entrySet()) {
            boolean watch = false;
            for (String field : e.getValue())
                if (changedSet.contains(field)) { watch = true; break; }
            if (!watch) continue;
            sandbox.invoke(model, List.of(rid), e.getKey());
        }
        Map<String, Object> value = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : overlay.touchedValues().entrySet())
            if (visible.contains(e.getKey())) value.put(e.getKey(), e.getValue());

        Set<String> computed = new LinkedHashSet<>();
        for (FieldDef f : def.fields.values())
            if (f.compute != null || f.computeMethod != null) computed.add(f.name);
        Set<String> triggers = new LinkedHashSet<>();
        for (String c : changed) if (!computed.contains(c)) triggers.add(c);
        for (String t : overlay.touchedFields()) if (!computed.contains(t)) triggers.add(t);

        for (FieldDef f : def.fields.values()) {
            if (!visible.contains(f.name)) continue;
            if (f.compute == null && f.computeMethod == null) continue;
            boolean depends = f.depends.isEmpty() || triggers.stream().anyMatch(c ->
                    f.depends.stream().anyMatch(d -> d.equals(c) || d.startsWith(c + ".")));
            if (!depends) continue;
            Object computedValue;
            if (f.compute != null && f.computeMethod == null) {
                Expr.Node node;
                try {
                    node = Expr.parse(f.compute);
                } catch (IllegalArgumentException ignored) {
                    continue;
                }
                computedValue = Values.coerce(f, node.eval(sandbox, model, rid));
            } else {
                computedValue = sandbox.computeField(model, rid, f);
            }
            value.put(f.name, computedValue);
            overlay.stageSilent(f.name, computedValue);
        }
        return value;
    }

    /** Staged base value handed to a legacy onchange layer's invokeSuper. */
    static Map<String, Object> baseValue(Env env) {
        Object base = env.context().get(BASE_CONTEXT_KEY);
        if (!(base instanceof Map<?, ?> m)) return Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    /** Filters onchange domain leaves so hidden fields cannot be referenced by clients. */
    private static Map<String, Object> filterDomains(Map<String, Object> domains, Set<String> visible) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : domains.entrySet()) {
            if (!(e.getValue() instanceof List<?> raw)) continue;
            List<Object> filtered = filterDomainTerms(raw, visible);
            if (!filtered.isEmpty()) out.put(e.getKey(), filtered);
        }
        return out;
    }

    private static List<Object> filterDomainTerms(List<?> terms, Set<String> visible) {
        List<Object> out = new ArrayList<>();
        for (Object term : terms) {
            if (term instanceof String op && List.of("&", "|", "!").contains(op)) {
                out.add(op);
            } else if (term instanceof List<?> leaf) {
                if (leaf.size() == 3 && leaf.get(0) instanceof String field
                        && ("id".equals(field) || visible.contains(field)))
                    out.add(List.copyOf(leaf));
                else if (leaf.size() > 1 && leaf.get(0) instanceof String op
                        && List.of("&", "|", "!").contains(op))
                    out.add(filterDomainTerms(leaf, visible));
            }
        }
        return out;
    }

    private static Map<String, Object> cleanValues(Map<String, Object> values, Set<String> visible) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (values == null) return out;
        for (Map.Entry<String, Object> e : values.entrySet())
            if ("id".equals(e.getKey()) || visible.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        return out;
    }

    private static List<String> changedFields(String fieldName, Map<String, Object> values) {
        Set<String> out = new LinkedHashSet<>();
        if (fieldName != null && !fieldName.isBlank())
            for (String part : fieldName.split(",")) if (!part.isBlank()) out.add(part.trim());
        for (String key : values.keySet()) if (!"id".equals(key)) out.add(key);
        return new ArrayList<>(out);
    }

    private static Map<String, Object> filter(Map<String, Object> values, Set<String> visible) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : values.entrySet())
            if (visible.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        return out;
    }

    /** Writable in-memory overlay for one model record; other models or rows stay read-only. */
    private static final class StagedStore implements Store {
        private final Store base;
        private final String model;
        private final int id;
        private final Map<String, Object> staged = new LinkedHashMap<>();
        private final Set<String> touched = new LinkedHashSet<>();

        private StagedStore(Store base, String model, int id, Map<String, Object> input) {
            this.base = base;
            this.model = model;
            this.id = id;
            if (input != null)
                for (Map.Entry<String, Object> e : input.entrySet())
                    if (!"id".equals(e.getKey())) staged.put(e.getKey(), e.getValue());
        }

        @Override
        public Map<String, Object> get(String m, int rid) {
            if (!model.equals(m) || rid != id) return base.get(m, rid);
            Map<String, Object> row = base.get(m, rid);
            Map<String, Object> merged = new LinkedHashMap<>(row == null ? Map.of() : row);
            merged.putAll(staged);
            merged.remove("id");
            return merged;
        }

        @Override
        public void put(String m, int rid, Map<String, Object> data) {
            if (!model.equals(m) || rid != id)
                throw new UnsupportedOperationException("onchange is read-only");
            Map<String, Object> next = new LinkedHashMap<>(data == null ? Map.of() : data);
            next.remove("id");
            Map<String, Object> prev = get(model, id);
            for (Map.Entry<String, Object> e : next.entrySet())
                if (!Objects.equals(prev.get(e.getKey()), e.getValue()))
                    touched.add(e.getKey());
            for (Iterator<String> it = touched.iterator(); it.hasNext();)
                if (!next.containsKey(it.next())) it.remove();
            staged.clear();
            staged.putAll(next);
        }

        @Override public int nextId(String m) {
            throw new UnsupportedOperationException("onchange is read-only");
        }

        @Override public List<Integer> ids(String m) { return base.ids(m); }

        @Override public void delete(String m, int rid) {
            throw new UnsupportedOperationException("onchange is read-only");
        }

        private void stageSilent(String field, Object value) { staged.put(field, value); }

        private Set<String> touchedFields() { return touched; }

        private Map<String, Object> touchedValues() {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String field : touched) out.put(field, staged.get(field));
            return out;
        }
    }
}
