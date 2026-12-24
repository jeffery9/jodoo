package jodoo.core.meta;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Translates ir.model / ir.model.fields / ir.model.constraint record mutations
 * into atomic declarative ModelDef replacements, then re-projects the meta rows.
 */
public final class MetaModelMutations {
    private final MetaModel meta;
    private final RegistryManager mgr;
    private final Store store;

    public MetaModelMutations(MetaModel meta, RegistryManager mgr, Store store) {
        this.meta = meta;
        this.mgr = mgr;
        this.store = store;
    }

    public Registry create(String model, Map<String, Object> vals) throws Exception {
        List<ModelDef> next = mgr.declarativeDefs();
        switch (model) {
            case MetaModelDefs.IR_MODEL -> {
                ModelDef def = MetaModelCodec.decodeModelDef(
                        vals, list(vals, "fields"), list(vals, "constraints"), meta.modelNames());
                if (!def.name.isEmpty()) {
                    for (ModelDef existing : mgr.baseDefs())
                        if (existing.name.equals(def.name))
                            throw new IllegalArgumentException("model already exists: " + def.name);
                    for (ModelDef existing : next)
                        if (existing.name.equals(def.name))
                            throw new IllegalArgumentException("model already exists: " + def.name);
                }
                next.add(def);
            }
            case MetaModelDefs.IR_MODEL_FIELD -> {
                String target = targetOf(vals.get("model_id"));
                FieldDef f = MetaModelCodec.decodeField(vals, meta.modelNames());
                appendField(next, target, f);
            }
            case MetaModelDefs.IR_MODEL_CONSTRAINT -> {
                String target = targetOf(vals.get("model_id"));
                List<String> fields = MetaModelCodec.parseList(vals.get("fields"));
                String method = str(vals.get("method"));
                if (fields.isEmpty() || method == null)
                    throw new IllegalArgumentException("constraint requires fields and method");
                ModelDef.Builder ext = ModelDef.define("meta", "").inherit(target);
                ext.constraint(fields, method);
                next.add(ext.build());
            }
            default -> throw new IllegalArgumentException("not a meta model: " + model);
        }
        return meta.replaceDeclarations(next);
    }

    public Registry write(String model, List<Integer> ids, Map<String, Object> vals) throws Exception {
        if (ids.size() != 1) throw new IllegalArgumentException("meta-model write requires exactly one id");
        Map<String, Object> row = row(model, ids.get(0));
        List<ModelDef> next = mgr.declarativeDefs();
        switch (model) {
            case MetaModelDefs.IR_MODEL -> writeModel(next, row, vals);
            case MetaModelDefs.IR_MODEL_FIELD -> writeField(next, row, vals);
            case MetaModelDefs.IR_MODEL_CONSTRAINT -> writeConstraint(next, row, vals);
            default -> throw new IllegalArgumentException("not a meta model: " + model);
        }
        return meta.replaceDeclarations(next);
    }

    public Registry unlink(String model, List<Integer> ids) throws Exception {
        List<ModelDef> next = mgr.declarativeDefs();
        for (int id : ids) {
            Map<String, Object> row = row(model, id);
            switch (model) {
                case MetaModelDefs.IR_MODEL -> {
                    String target = str(row.get("model"));
                    if (isBase(target)) throw new IllegalArgumentException("cannot unlink base model " + target);
                    next.removeIf(d -> target.equals(d.target()));
                }
                case MetaModelDefs.IR_MODEL_FIELD -> {
                    String target = targetOf(row.get("model_id"));
                    String name = str(row.get("name"));
                    if (isBaseField(target, name))
                        throw new IllegalArgumentException("cannot unlink base field " + target + "." + name);
                    removeField(next, target, name);
                }
                case MetaModelDefs.IR_MODEL_CONSTRAINT -> {
                    String target = targetOf(row.get("model_id"));
                    String key = str(row.get("fields")) + ":" + str(row.get("method"));
                    removeConstraint(next, target, key);
                }
                default -> throw new IllegalArgumentException("not a meta model: " + model);
            }
        }
        return meta.replaceDeclarations(next);
    }

    private void writeModel(List<ModelDef> next, Map<String, Object> row, Map<String, Object> vals) {
        String target = str(row.get("model"));
        if (isBase(target)) throw new IllegalArgumentException("cannot alter base model " + target);
        if (vals.containsKey("model") && !target.equals(str(vals.get("model"))))
            throw new IllegalArgumentException("cannot rename model " + target);
        int idx = indexOfPrimary(next, target);
        if (idx < 0) throw new IllegalArgumentException("no declaration for " + target);
        ModelDef.Builder b = next.get(idx).rebuild();
        if (vals.containsKey("rec_name")) b.recName(str(vals.get("rec_name")));
        if (vals.containsKey("abstract")) b.abstractModel(Boolean.TRUE.equals(vals.get("abstract")));
        if (vals.containsKey("inherit"))
            b.clearInherit().inherit(MetaModelCodec.parseList(vals.get("inherit"))
                    .toArray(String[]::new));
        if (vals.containsKey("inherits"))
            for (Map.Entry<String, String> e : MetaModelCodec.parseMap(vals.get("inherits")).entrySet())
                b.inherits(e.getKey(), e.getValue());
        next.set(idx, b.build());
    }

    private void writeField(List<ModelDef> next, Map<String, Object> row, Map<String, Object> vals) {
        for (String immutable : List.of("name", "ttype", "type", "model_id"))
            if (vals.containsKey(immutable) && !String.valueOf(vals.get(immutable))
                    .equals(String.valueOf(row.get(immutable))))
                throw new IllegalArgumentException("field " + immutable + " is immutable");
        String target = targetOf(row.get("model_id"));
        Map<String, Object> merged = new LinkedHashMap<>(row);
        merged.putAll(vals);
        FieldDef f = MetaModelCodec.decodeField(merged, meta.modelNames());
        int idx = indexOfField(next, target, f.name);
        if (idx < 0) appendField(next, target, f);
        else replaceField(next, idx, f);
    }

    private void writeConstraint(List<ModelDef> next, Map<String, Object> row, Map<String, Object> vals) {
        String target = targetOf(row.get("model_id"));
        String key = str(row.get("fields")) + ":" + str(row.get("method"));
        removeConstraint(next, target, key);
        List<String> fields = MetaModelCodec.parseList(
                vals.getOrDefault("fields", row.get("fields")));
        String method = str(vals.getOrDefault("method", row.get("method")));
        ModelDef.Builder ext = ModelDef.define("meta", "").inherit(target);
        ext.constraint(fields, method);
        next.add(ext.build());
    }

    private void appendField(List<ModelDef> next, String target, FieldDef f) {
        int idx = indexOfField(next, target, f.name);
        if (idx >= 0) replaceField(next, idx, f);
        else next.add(ModelDef.define("meta", "").inherit(target).field(f).build());
    }

    private void replaceField(List<ModelDef> next, int idx, FieldDef f) {
        ModelDef.Builder b = next.get(idx).rebuild().clearFields();
        for (FieldDef existing : next.get(idx).fields) b.field(existing.name.equals(f.name) ? f : existing);
        next.set(idx, b.build());
    }

    private void removeField(List<ModelDef> next, String target, String name) {
        for (int i = next.size() - 1; i >= 0; i--) {
            ModelDef d = next.get(i);
            if (!target.equals(d.target()) || d.fields.stream().noneMatch(f -> f.name.equals(name))) continue;
            ModelDef.Builder b = d.rebuild().clearFields();
            for (FieldDef f : d.fields) if (!f.name.equals(name)) b.field(f);
            if (b.isEmpty()) next.remove(i);
            else next.set(i, b.build());
        }
    }

    private void removeConstraint(List<ModelDef> next, String target, String key) {
        for (int i = next.size() - 1; i >= 0; i--) {
            ModelDef d = next.get(i);
            if (!target.equals(d.target())) continue;
            boolean removed = false;
            ModelDef.Builder b = d.rebuild().clearConstraints();
            for (jodoo.core.meta.Constraint c : d.constraints) {
                String k = String.join(",", c.fields()) + ":" + c.method();
                if (k.equals(key)) removed = true;
                else b.constraint(c.fields(), c.method());
            }
            if (removed) {
                if (b.isEmpty()) next.remove(i);
                else next.set(i, b.build());
            }
        }
    }

    private int indexOfPrimary(List<ModelDef> defs, String target) {
        for (int i = 0; i < defs.size(); i++)
            if (target.equals(defs.get(i).target()) && !defs.get(i).name.isEmpty()) return i;
        return -1;
    }

    private int indexOfField(List<ModelDef> defs, String target, String field) {
        for (int i = 0; i < defs.size(); i++)
            if (target.equals(defs.get(i).target())
                    && defs.get(i).fields.stream().anyMatch(f -> f.name.equals(field))) return i;
        return -1;
    }

    private boolean isBase(String target) {
        return mgr.baseDefs().stream().anyMatch(d -> target.equals(d.target()));
    }

    private boolean isBaseField(String target, String field) {
        return mgr.baseDefs().stream().anyMatch(d -> target.equals(d.target())
                && d.fields.stream().anyMatch(f -> f.name.equals(field)));
    }

    private Map<String, Object> row(String model, int id) {
        Map<String, Object> row = store.get(model, id);
        if (row == null) throw new IllegalArgumentException("unknown " + model + " #" + id);
        return row;
    }

    private String targetOf(Object modelId) {
        String target = meta.modelNames().get(num(modelId));
        if (target == null) throw new IllegalArgumentException("unknown model_id " + modelId);
        return target;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (m.get(key) instanceof List<?> l)
            for (Object o : l) if (o instanceof Map<?, ?> row) out.add((Map<String, Object>) row);
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
