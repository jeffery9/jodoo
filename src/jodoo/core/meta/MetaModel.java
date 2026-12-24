package jodoo.core.meta;

import jodoo.core.runtime.Store;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Meta-model service: keeps ir.model / ir.model.fields / ir.model.constraint
 * records isomorphic to declarative {@link ModelDef}s, and lets meta-model
 * records drive online Registry evolution.
 *
 * RegistryManager remains the runtime authority; meta-model rows are its
 * serializable declaration projection (and its reload source). Java method
 * layers live in baseDefs and are never serialized into meta-model rows.
 */
public final class MetaModel {
    /** Minimal record operations required by meta-model projection, implemented by orm.Env at the composition root. */
    public interface RecordOps {
        List<Map<String, Object>> searchRead(String model, List<Object> domain, List<String> fields)
                throws Exception;
        int create(String model, Map<String, Object> vals) throws Exception;
        void write(String model, Collection<Integer> ids, Map<String, Object> vals) throws Exception;
        void unlink(String model, Collection<Integer> ids);
    }

    @FunctionalInterface
    public interface RecordOpsFactory { RecordOps create(); }

    private final RegistryManager mgr;
    private final Store store;
    private final RecordOpsFactory ops;

    public MetaModel(RegistryManager mgr, Store store, RecordOpsFactory ops) {
        if (mgr.current().model(MetaModelDefs.IR_MODEL) == null)
            throw new IllegalArgumentException("RegistryManager has no meta models");
        this.mgr = mgr;
        this.store = store;
        this.ops = Objects.requireNonNull(ops, "ops");
    }

    /** Pure in-memory projection of all declarations in the current generation. */
    public List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<ModelDef> defs = mgr.current().defs();
        int base = mgr.baseDefs().size();
        for (int i = 0; i < defs.size(); i++) {
            ModelDef d = defs.get(i);
            out.add(MetaModelCodec.encodeModelRow(d, i < base ? "base" : "manual", List.of(d.module)));
            for (FieldDef f : d.fields) {
                Map<String, Object> row = MetaModelCodec.encodeFieldRow(f, -1, null);
                row.put("model", d.target());
                out.add(row);
            }
            for (jodoo.core.meta.Constraint c : d.constraints) {
                Map<String, Object> row = MetaModelCodec.encodeConstraintRow(-1, c.fields(), c.method());
                row.put("model", d.target());
                out.add(row);
            }
        }
        return out;
    }

    /** Idempotently projects the current Registry declarations into Store records. */
    public synchronized void sync() throws Exception {
        RecordOps e = ops.create();
        Map<String, Integer> modelIds = new LinkedHashMap<>();
        Map<Integer, String> modelNames = new HashMap<>();
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of())) {
            modelIds.put(str(row.get("model")), num(row.get("id")));
            modelNames.put(num(row.get("id")), str(row.get("model")));
        }
        List<ModelDef> defs = mgr.current().defs();
        int base = mgr.baseDefs().size();
        Set<String> expected = new LinkedHashSet<>();
        for (int i = 0; i < defs.size(); i++) {
            ModelDef d = defs.get(i);
            String target = d.target();
            expected.add(target);
            Map<String, Object> row = MetaModelCodec.encodeModelRow(d,
                    i < base ? "base" : "manual", List.of(d.module));
            Integer id = modelIds.get(target);
            if (id == null) {
                id = e.create(MetaModelDefs.IR_MODEL, row);
                modelIds.put(target, id);
                modelNames.put(id, target);
            } else {
                e.write(MetaModelDefs.IR_MODEL, List.of(id), row);
            }
        }
        for (String stale : List.copyOf(modelIds.keySet()))
            if (!expected.contains(stale)) e.unlink(MetaModelDefs.IR_MODEL, List.of(modelIds.get(stale)));
        syncFields(e, defs, modelIds);
        syncConstraints(e, defs, modelIds);
    }

    private void syncFields(RecordOps e, List<ModelDef> defs, Map<String, Integer> modelIds) throws Exception {
        Map<Integer, Map<String, Integer>> existing = new HashMap<>();
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of())) {
            int mid = num(row.get("model_id"));
            existing.computeIfAbsent(mid, k -> new LinkedHashMap<>())
                    .put(str(row.get("name")), num(row.get("id")));
        }
        Map<Integer, Map<String, FieldDef>> expected = new LinkedHashMap<>();
        for (ModelDef d : defs) {
            Map<String, FieldDef> byName = expected.computeIfAbsent(modelIds.get(d.target()),
                    k -> new LinkedHashMap<>());
            for (FieldDef f : d.fields) byName.put(f.name, f);
        }
        for (Map.Entry<Integer, Map<String, FieldDef>> entry : expected.entrySet()) {
            int mid = entry.getKey();
            Map<String, Integer> cur = existing.computeIfAbsent(mid, k -> new LinkedHashMap<>());
            for (FieldDef f : entry.getValue().values()) {
                Integer comodelId = f.comodel == null ? null : modelIds.get(f.comodel);
                Map<String, Object> row = MetaModelCodec.encodeFieldRow(f, mid, comodelId);
                Integer fid = cur.get(f.name);
                if (fid == null) cur.put(f.name, e.create(MetaModelDefs.IR_MODEL_FIELD, row));
                else e.write(MetaModelDefs.IR_MODEL_FIELD, List.of(fid), row);
            }
            for (String stale : List.copyOf(cur.keySet()))
                if (!entry.getValue().containsKey(stale)) {
                    e.unlink(MetaModelDefs.IR_MODEL_FIELD, List.of(cur.get(stale)));
                    cur.remove(stale);
                }
        }
    }

    private void syncConstraints(RecordOps e, List<ModelDef> defs, Map<String, Integer> modelIds) throws Exception {
        Map<Integer, Map<String, Integer>> existing = new HashMap<>();
        for (Map<String, Object> row : e.searchRead(MetaModelDefs.IR_MODEL_CONSTRAINT, List.of(), List.of())) {
            int mid = num(row.get("model_id"));
            String key = str(row.get("fields")) + ":" + str(row.get("method"));
            existing.computeIfAbsent(mid, k -> new LinkedHashMap<>()).put(key, num(row.get("id")));
        }
        Map<Integer, Set<String>> expected = new LinkedHashMap<>();
        for (ModelDef d : defs)
            for (jodoo.core.meta.Constraint c : d.constraints)
                expected.computeIfAbsent(modelIds.get(d.target()), k -> new LinkedHashSet<>())
                        .add(String.join(",", c.fields()) + ":" + c.method());
        for (Map.Entry<Integer, Set<String>> entry : expected.entrySet()) {
            int mid = entry.getKey();
            Map<String, Integer> cur = existing.computeIfAbsent(mid, k -> new LinkedHashMap<>());
            for (String key : entry.getValue()) {
                int split = key.lastIndexOf(':');
                List<String> fields = MetaModelCodec.parseList(key.substring(0, split));
                String method = key.substring(split + 1);
                Map<String, Object> row = MetaModelCodec.encodeConstraintRow(mid, fields, method);
                Integer cid = cur.get(key);
                if (cid == null) cur.put(key, e.create(MetaModelDefs.IR_MODEL_CONSTRAINT, row));
                else e.write(MetaModelDefs.IR_MODEL_CONSTRAINT, List.of(cid), row);
            }
            for (String stale : List.copyOf(cur.keySet()))
                if (!entry.getValue().contains(stale)) {
                    e.unlink(MetaModelDefs.IR_MODEL_CONSTRAINT, List.of(cur.get(stale)));
                    cur.remove(stale);
                }
        }
    }

    /** Atomically replaces declarative defs, re-projects meta rows, and rolls back on failure. */
    public synchronized Registry replaceDeclarations(List<ModelDef> next) throws Exception {
        Registry prev = mgr.current();
        try {
            mgr.replaceDeclarativeDefs(next);
            sync();
            return mgr.current();
        } catch (Exception ex) {
            mgr.rollbackTo(prev);
            throw ex;
        }
    }

    /** Declares a new model from an ir.model-shaped record (with inline fields/constraints). */
    public synchronized Registry defineModel(Map<String, Object> spec) throws Exception {
        ModelDef def = MetaModelCodec.decodeModelDef(spec, list(spec, "fields"), list(spec, "constraints"),
                modelNames());
        Registry prev = mgr.current();
        try {
            mgr.addDeclaration(def);
            sync();
            return mgr.current();
        } catch (Exception ex) {
            mgr.rollbackTo(prev);
            throw ex;
        }
    }

    /** Adds a field through an ir.model.fields-shaped record. */
    public synchronized Registry defineField(String model, Map<String, Object> spec) throws Exception {
        if (mgr.current().model(model) == null) throw new IllegalArgumentException("unknown model " + model);
        FieldDef field = MetaModelCodec.decodeField(spec, modelNames());
        Registry prev = mgr.current();
        try {
            mgr.addField(model, field);
            sync();
            return mgr.current();
        } catch (Exception ex) {
            mgr.rollbackTo(prev);
            throw ex;
        }
    }

    /** Rebuilds declarative ModelDefs from non-base meta-model rows and publishes one generation. */
    public synchronized Registry reload() throws Exception {
        RecordOps e = ops.create();
        List<Map<String, Object>> rows = e.searchRead(MetaModelDefs.IR_MODEL, List.of(), List.of());
        Map<Integer, String> names = new HashMap<>();
        List<Map<String, Object>> manual = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            int id = num(row.get("id"));
            names.put(id, str(row.get("model")));
            if (!"base".equals(row.get("state"))) manual.add(row);
        }
        List<Map<String, Object>> fieldRows = e.searchRead(MetaModelDefs.IR_MODEL_FIELD, List.of(), List.of());
        List<Map<String, Object>> constraintRows =
                e.searchRead(MetaModelDefs.IR_MODEL_CONSTRAINT, List.of(), List.of());
        List<ModelDef> decoded = new ArrayList<>();
        for (Map<String, Object> row : manual) {
            int id = num(row.get("id"));
            decoded.add(MetaModelCodec.decodeModelDef(row,
                    filterBy(fieldRows, "model_id", id), filterBy(constraintRows, "model_id", id), names));
        }
        return replaceDeclarations(decoded);
    }

    public Map<Integer, String> modelNames() {
        Map<Integer, String> out = new HashMap<>();
        for (int id : store.ids(MetaModelDefs.IR_MODEL)) {
            Map<String, Object> row = store.get(MetaModelDefs.IR_MODEL, id);
            if (row != null) out.put(id, str(row.get("model")));
        }
        return out;
    }

    private static List<Map<String, Object>> filterBy(List<Map<String, Object>> rows,
                                                      String key, int expected) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows)
            if (Objects.equals(num(row.get(key)), expected)) out.add(row);
        return out;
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
