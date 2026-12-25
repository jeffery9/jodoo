package jodoo.core.web;

import jodoo.core.expr.Expr;
import jodoo.core.meta.FieldDef;
import jodoo.core.store.Json;
import jodoo.core.meta.Model;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.expr.Values;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Odoo-style onchange evaluation for unsaved form values.
 *
 * <p>When the model declares an {@code onchange} method, the ordered method chain
 * executes with the caller's {@link Env} and returns {@code {value, warning}}.
 * Otherwise computed fields whose {@code depends} include the changed field are
 * evaluated against an in-memory overlay store without persisting any record.</p>
 */
public final class OnchangeService {
    private static final int SYNTHETIC_ID = -1;

    private final RegistryManager manager;
    private final Store store;
    private final AccessControl acl;

    public OnchangeService(RegistryManager manager, Store store, AccessControl acl) {
        if (manager == null || store == null)
            throw new IllegalArgumentException("manager and store are required");
        this.manager = manager;
        this.store = store;
        this.acl = acl;
    }

    /** Evaluates an onchange request and returns a result dict filtered by field ACL. */
    public Map<String, Object> evaluate(Env env, String model, Map<String, Object> values,
                                        String fieldName, Map<String, Object> fieldOnchange)
            throws Exception {
        if (model == null || model.isBlank())
            throw new IllegalArgumentException("model is required");
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel)
            throw new IllegalArgumentException("unknown model: " + model);
        Set<String> visible = acl != null && env.uid != Env.SUPERUSER_ID
                ? acl.visibleFields(env, model)
                : ModelIntrospector.fieldsGet(env.reg, model).keySet();
        Map<String, Object> input = cleanValues(values, visible);
        List<String> changed = changedFields(fieldName, input);

        Map<String, Object> raw;
        if (def.methodNames().contains("onchange")) {
            Integer id = input.get("id") instanceof Number n ? n.intValue() : null;
            List<Integer> ids = id == null || id <= 0 ? List.of() : List.of(id);
            Object invoked = env.invoke(model, ids, "onchange", input, fieldName == null ? "" : fieldName,
                    fieldOnchange == null ? Map.of() : fieldOnchange);
            if (!(invoked instanceof Map<?, ?> m))
                throw new IllegalArgumentException("onchange method must return a dictionary");
            raw = Json.object(Json.stringify(m));
        } else {
            raw = computeDependent(env, model, def, input, changed, visible);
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

    private Map<String, Object> computeDependent(Env env, String model, Model def,
                                                  Map<String, Object> input, List<String> changed,
                                                  Set<String> visible) throws Exception {
        Map<String, Object> value = new LinkedHashMap<>();
        List<FieldDef> candidates = new ArrayList<>();
        Set<String> computedNames = new LinkedHashSet<>();
        for (FieldDef f : def.fields.values())
            if (f.compute != null && visible.contains(f.name)) {
                candidates.add(f);
                computedNames.add(f.name);
            }
        if (candidates.isEmpty()) return Map.of("value", value);

        // A form carries the stored value of computed fields; those stale values must not
        // count as user edits and must be refreshed when a real dependency changes.
        List<String> triggers = changed.stream()
                .filter(c -> !computedNames.contains(c)).toList();
        Integer id = input.get("id") instanceof Number n ? n.intValue() : null;
        int rid = id == null || id <= 0 ? SYNTHETIC_ID : id;
        Store overlay = new OverlayStore(store, model, rid, input);
        // Do not bootstrap: the overlay is read-only and bootstrap settles existing stored
        // computes, which would try to write back through the overlay store.
        Env sandbox = new Env(manager.current(), overlay, env.uid, acl);
        for (FieldDef f : candidates) {
            boolean dependsOnChange = f.depends.isEmpty() || triggers.stream().anyMatch(c ->
                    f.depends.stream().anyMatch(d -> d.equals(c) || d.startsWith(c + ".")));
            if (!dependsOnChange) continue;
            Expr.Node node;
            try {
                node = Expr.parse(f.compute);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            Object computed = Values.coerce(f, node.eval(sandbox, model, rid));
            value.put(f.name, computed);
        }
        return Map.of("value", value);
    }

    private static Map<String, Object> filter(Map<String, Object> values, Set<String> visible) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : values.entrySet())
            if (visible.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        return out;
    }

    /** Read-only in-memory store overlay for evaluating computes on unsaved form values. */
    private static final class OverlayStore implements Store {
        private final Store base;
        private final String model;
        private final int id;
        private final Map<String, Object> values;

        private OverlayStore(Store base, String model, int id, Map<String, Object> values) {
            this.base = base;
            this.model = model;
            this.id = id;
            this.values = values;
        }

        @Override
        public Map<String, Object> get(String m, int rid) {
            Map<String, Object> row = base.get(m, rid);
            if (!model.equals(m) || rid != id) return row;
            Map<String, Object> merged = new LinkedHashMap<>(
                    row == null ? Map.of() : row);
            merged.putAll(values);
            merged.remove("id");
            return merged;
        }

        @Override public void put(String m, int rid, Map<String, Object> data) {
            throw new UnsupportedOperationException("onchange is read-only");
        }
        @Override public int nextId(String m) { throw new UnsupportedOperationException("onchange is read-only"); }
        @Override public List<Integer> ids(String m) { return base.ids(m); }
        @Override public void delete(String m, int rid) {
            throw new UnsupportedOperationException("onchange is read-only");
        }
    }
}
