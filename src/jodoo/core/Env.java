package jodoo.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Runtime environment pinned to one Registry generation. All writes queue
 * dependency triggers and constraints; flush() settles computes in rank order.
 */
public final class Env {
    public final Registry reg;
    public final Store store;
    public final int uid;

    private final Map<Registry.FieldKey, Set<Integer>> todo = new LinkedHashMap<>();
    private final Map<String, Set<Integer>> checks = new LinkedHashMap<>();
    private final Map<Registry.FieldKey, Expr.Node> compiled = new HashMap<>();
    private final List<Runnable> undo = new ArrayList<>();

    private void put(String model, int id, Map<String, Object> row) {
        Map<String, Object> old = store.get(model, id);
        undo.add(() -> {
            if (old == null) store.delete(model, id);
            else store.put(model, id, old);
        });
        store.put(model, id, row);
    }

    private void delete(String model, int id) {
        Map<String, Object> old = store.get(model, id);
        undo.add(() -> {
            if (old != null) store.put(model, id, old);
        });
        store.delete(model, id);
    }

    private int txDepth = 0;

    private void begin() { if (txDepth++ == 0) undo.clear(); }
    private void commit() { if (--txDepth == 0) undo.clear(); }
    private void abort() { if (--txDepth == 0) rollback(); }

    private void rollback() {
        for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run();
        undo.clear();
        todo.clear();
        checks.clear();
    }

    public Env(Registry reg, Store store) { this(reg, store, 1); }
    public Env(Registry reg, Store store, int uid) {
        this.reg = reg;
        this.store = store;
        this.uid = uid;
    }

    /**
     * Creates an Env after a registry reload: backfills missing field defaults on
     * existing rows (Odoo ir.model.fields semantics) and recomputes all computed fields.
     */
    public static Env bootstrap(Registry reg, Store store) throws Exception {
        Env e = new Env(reg, store);
        e.begin();
        for (Model m : reg.models.values()) {
            if (m.abstractModel) continue; // abstract models have no records
            List<Integer> ids = store.ids(m.name);
            if (ids.isEmpty()) continue;
            for (FieldDef f : m.fields.values()) {
                if (m.proxyFields.containsKey(f.name)) continue;
                if (f.defaultValue != null) {
                    for (int id : ids) {
                        Map<String, Object> row = store.get(m.name, id);
                        if (row != null && !row.containsKey(f.name)) {
                            row.put(f.name, Values.coerce(f, f.defaultValue));
                            e.put(m.name, id, row);
                        }
                    }
                }
                if (f.compute != null) {
                    e.todo.computeIfAbsent(
                            new Registry.FieldKey(m.name, f.name), k -> new LinkedHashSet<>()).addAll(ids);
                }
            }
        }
        e.flush();
        e.commit();
        return e;
    }

    public Object readRaw(String model, int id, String field) {
        Map<String, Object> row = store.get(model, id);
        return row == null ? null : row.get(field);
    }

    public Object read(String model, int id, String field) {
        Model m = reg.model(model);
        if (m == null || m.abstractModel) return null;
        String[] proxy = m.proxyFields.get(field);
        if (proxy != null) {
            Object link = readRaw(model, id, proxy[1]);
            List<Integer> ids = Values.idsOf(link);
            return ids.isEmpty() ? null : read(proxy[0], ids.get(0), field);
        }
        if (!field.equals("id") && !m.fields.containsKey(field)) return null;
        Object raw = readRaw(model, id, field);
        FieldDef f = m.fields.get(field);
        if (raw == null && f != null && f.inverse != null && f.comodel != null
                && (f.type == FieldType.ONE2MANY || f.type == FieldType.MANY2MANY)) {
            List<Integer> out = new ArrayList<>();
            for (int cid : store.ids(f.comodel)) {
                if (Values.idsOf(read(f.comodel, cid, f.inverse)).contains(id)) out.add(cid);
            }
            return out;
        }
        return raw;
    }

    private record Split(Map<String, Object> local,
                         Map<String, Map<String, Object>> delegated,
                         Map<String, String> links,
                         Set<String> proxyFields) {}

    /** Separates local writes from _inherits proxy writes, validating each against its owner model. */
    private Split splitDelegated(String model, Map<String, Object> vals) {
        Model m = requireModel(model);
        Map<String, Object> local = new LinkedHashMap<>();
        Map<String, Map<String, Object>> delegated = new LinkedHashMap<>();
        Map<String, String> links = new LinkedHashMap<>();
        Set<String> proxyFields = new LinkedHashSet<>();
        for (Map.Entry<String, Object> e : vals.entrySet()) {
            if (e.getKey().equals("id")) continue;
            String[] proxy = m.proxyOf(e.getKey());
            if (proxy == null) {
                local.put(e.getKey(), e.getValue());
            } else {
                FieldDef pf = requireField(proxy[0], e.getKey());
                delegated.computeIfAbsent(proxy[0], k -> new LinkedHashMap<>())
                        .put(e.getKey(), validate(pf, e.getValue()));
                links.put(proxy[0], proxy[1]);
                proxyFields.add(e.getKey());
            }
        }
        return new Split(local, delegated, links, proxyFields);
    }

    private Object defaultOf(String model, String field) {
        FieldDef f = requireField(model, field);
        return f.defaultValue == null ? null : Values.coerce(f, f.defaultValue);
    }

    public int create(String model, Map<String, Object> vals) throws Exception {
        requireConcrete(model);
        begin();
        try {
            Split split = splitDelegated(model, vals);
            Map<String, Object> local = split.local;
            for (Map.Entry<String, Map<String, Object>> de : split.delegated.entrySet()) {
                String delegate = de.getKey();
                String m2o = split.links.get(delegate);
                Object link = local.containsKey(m2o) ? local.get(m2o) : defaultOf(model, m2o);
                List<Integer> pids = Values.idsOf(link);
                if (pids.isEmpty()) {
                    local.put(m2o, create(delegate, de.getValue()));
                } else if (pids.size() == 1) {
                    write(delegate, pids, de.getValue());
                } else {
                    throw new IllegalArgumentException("ambiguous delegation link " + model + "." + m2o);
                }
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", store.nextId(model));
            for (FieldDef f : reg.model(model).fields.values()) {
                if (reg.model(model).proxyFields.containsKey(f.name)) continue;
                if (f.defaultValue != null && !local.containsKey(f.name))
                    row.put(f.name, Values.coerce(f, f.defaultValue));
            }
            for (Map.Entry<String, Object> e : local.entrySet()) {
                FieldDef f = requireField(model, e.getKey());
                if (f.readonly && f.compute != null) continue;
                row.put(f.name, validate(f, e.getValue()));
            }
            validateRequired(model, row);
            int id = (Integer) row.get("id");
            put(model, id, row);
            Set<String> changed = new HashSet<>(row.keySet());
            changed.addAll(split.proxyFields);
            queueTriggers(model, changed, List.of(id));
            flush();
            commit();
            return id;
        } catch (Exception e) { abort(); throw e; }
    }

    public void write(String model, Collection<Integer> ids, Map<String, Object> vals) throws Exception {
        requireConcrete(model);
        begin();
        try {
            List<Integer> target = List.copyOf(ids);
            Split split = splitDelegated(model, vals);
            Set<String> changed = new LinkedHashSet<>();
            for (Map.Entry<String, Object> e : split.local.entrySet()) {
                FieldDef f = requireField(model, e.getKey());
                if (f.readonly && f.compute != null) continue;
                Object v = validate(f, e.getValue());
                for (int id : target) {
                    Map<String, Object> row = store.get(model, id);
                    if (row == null) continue;
                    if (!java.util.Objects.equals(row.get(f.name), v)) {
                        row.put(f.name, v);
                        put(model, id, row);
                        changed.add(f.name);
                    }
                }
            }
            for (Map.Entry<String, Map<String, Object>> de : split.delegated.entrySet()) {
                String delegate = de.getKey();
                String m2o = split.links.get(delegate);
                for (int id : target) {
                    Map<String, Object> row = store.get(model, id);
                    if (row == null) continue;
                    List<Integer> pids = Values.idsOf(read(model, id, m2o));
                    if (pids.isEmpty()) {
                        row.put(m2o, create(delegate, de.getValue()));
                        put(model, id, row);
                        changed.add(m2o);
                    } else if (pids.size() == 1) {
                        write(delegate, pids, de.getValue());
                    } else {
                        throw new IllegalArgumentException("ambiguous delegation link " + model + "." + m2o);
                    }
                }
            }
            changed.addAll(split.proxyFields);
            if (changed.isEmpty()) { commit(); return; }
            for (int id : target) validateRequired(model, store.get(model, id));
            queueTriggers(model, changed, target);
            flush();
            commit();
        } catch (Exception e) { abort(); throw e; }
    }

    public void unlink(String model, Collection<Integer> ids) {
        requireConcrete(model);
        begin();
        try {
            for (int id : ids) delete(model, id);
            commit();
        } catch (RuntimeException e) { abort(); throw e; }
    }

    public List<Integer> search(String model, List<Object> domain) {
        requireConcrete(model);
        List<Integer> out = new ArrayList<>();
        for (int id : store.ids(model))
            if (Domain.match(this, model, id, domain)) out.add(id);
        return out;
    }

    public List<Map<String, Object>> searchRead(String model, List<Object> domain, List<String> fields) {
        Model m = requireConcrete(model);
        List<String> cols = fields == null || fields.isEmpty() ? m.fieldOrder() : fields;
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : search(model, domain)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            for (String f : cols) if (!f.equals("id")) row.put(f, read(model, id, f));
            out.add(row);
        }
        return out;
    }

    public Object invoke(String model, Collection<Integer> ids, String method, Object... args) throws Exception {
        Model m = requireConcrete(model);
        List<Model.Layer> chain = m.methods.get(method);
        if (chain == null || chain.isEmpty())
            throw new IllegalArgumentException(model + " has no method " + method);
        Call c = new Call(this, m, List.copyOf(ids), method, chain.size() - 1);
        return chain.get(chain.size() - 1).fn.invoke(c, args);
    }

    private Model requireModel(String model) {
        Model m = reg.model(model);
        if (m == null) throw new IllegalArgumentException("unknown model " + model);
        return m;
    }

    /** Abstract models (mixins) contribute metadata only and cannot hold records. */
    private Model requireConcrete(String model) {
        Model m = requireModel(model);
        if (m.abstractModel)
            throw new IllegalArgumentException("abstract model cannot hold records: " + model);
        return m;
    }

    private FieldDef requireField(String model, String field) {
        FieldDef f = requireModel(model).fields.get(field);
        if (f == null) throw new IllegalArgumentException("unknown field " + model + "." + field);
        return f;
    }

    private Object validate(FieldDef f, Object value) {
        if (!Values.compatible(f.type, value))
            throw new IllegalArgumentException("bad type for " + f.name + ": " + f.type);
        Object v = Values.coerce(f, value);
        if (f.type == FieldType.SELECTION && v != null && !f.selection.contains(v.toString()))
            throw new IllegalArgumentException("invalid selection value " + v + " for " + f.name);
        if (f.type.isRelational() && v != null) {
            for (int id : Values.idsOf(v))
                if (f.comodel != null && store.get(f.comodel, id) == null)
                    throw new IllegalArgumentException("missing " + f.comodel + " record #" + id);
        }
        return v;
    }

    private void validateRequired(String model, Map<String, Object> row) {
        if (row == null) return;
        Model m = reg.model(model);
        for (FieldDef f : m.fields.values()) {
            if (m.proxyFields.containsKey(f.name)) continue;
            if (f.required && f.compute == null && row.get(f.name) == null)
                throw new IllegalArgumentException("missing required field " + model + "." + f.name);
        }
    }

    private void queueTriggers(String model, Set<String> changed, List<Integer> ids) {
        for (String field : changed) {
            checks.computeIfAbsent(model + "." + field, k -> new LinkedHashSet<>()).addAll(ids);
            for (Registry.ComputedSpec spec : reg.triggersFor(model, field)) {
                for (String path : spec.depends()) {
                    if (!path.split("\\.")[0].equals(field)) continue;
                    List<Integer> affected = resolveTargets(model, ids, path);
                    if (affected.isEmpty()) continue;
                    todo.computeIfAbsent(new Registry.FieldKey(spec.model(), spec.field()),
                            k -> new LinkedHashSet<>()).addAll(affected);
                    checks.computeIfAbsent(spec.model() + "." + spec.field(),
                            k -> new LinkedHashSet<>()).addAll(affected);
                }
            }
            // _inherits: a delegated field change propagates to child computes via the link.
            for (Registry.ProxyEdge pe : reg.proxyEdgesFor(model, field)) {
                List<Integer> children = new ArrayList<>();
                for (int cid : store.ids(pe.child())) {
                    List<Integer> links = Values.idsOf(read(pe.child(), cid, pe.linkField()));
                    for (int pid : links) if (ids.contains(pid)) { children.add(cid); break; }
                }
                if (children.isEmpty()) continue;
                Registry.FieldKey key = new Registry.FieldKey(pe.spec().model(), pe.spec().field());
                todo.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(children);
                checks.computeIfAbsent(pe.spec().model() + "." + pe.spec().field(),
                        k -> new LinkedHashSet<>()).addAll(children);
            }
        }
        // Inverse relation: a line change marks its parent's relational trigger.
        for (Registry.ReverseTrigger rt : reg.reverseTriggers.getOrDefault(model, List.of())) {
            List<Integer> parents = new ArrayList<>();
            for (int id : ids) parents.addAll(Values.idsOf(read(model, id, rt.inverseField())));
            if (parents.isEmpty()) continue;
            Registry.FieldKey key = new Registry.FieldKey(rt.spec().model(), rt.spec().field());
            todo.computeIfAbsent(key, k -> new LinkedHashSet<>()).addAll(parents);
            checks.computeIfAbsent(rt.spec().model() + "." + rt.spec().field(),
                    k -> new LinkedHashSet<>()).addAll(parents);
        }
    }

    private List<Integer> resolveTargets(String model, List<Integer> ids, String path) {
        String[] seg = path.split("\\.");
        if (seg.length == 1) return ids;
        List<Integer> current = ids;
        String curModel = model;
        for (int i = 0; i < seg.length - 1; i++) {
            FieldDef f = requireField(curModel, seg[i]);
            List<Integer> next = new ArrayList<>();
            for (int id : current) {
                Object v = read(curModel, id, seg[i]);
                if (f.type.isRelational()) next.addAll(Values.idsOf(v));
            }
            current = next;
            curModel = f.comodel;
            if (current.isEmpty()) break;
        }
        return current;
    }

    public void flush() throws Exception {
        Set<String> processedConstraints = new HashSet<>();
        int guard = 0;
        while (!todo.isEmpty() || !checks.isEmpty()) {
            if (++guard > 100000) throw new IllegalStateException("flush did not converge");
            if (!todo.isEmpty()) {
                Registry.FieldKey key = todo.keySet().stream()
                        .min((a, b) -> {
                            int c = Integer.compare(reg.rankOf(a.model(), a.field()),
                                    reg.rankOf(b.model(), b.field()));
                            return c != 0 ? c : (a.model() + "." + a.field())
                                    .compareTo(b.model() + "." + b.field());
                        }).orElseThrow();
                Set<Integer> batch = todo.remove(key);
                FieldDef f = requireField(key.model(), key.field());
                Expr.Node node = compiled.computeIfAbsent(key, k -> Expr.parse(f.compute));
                for (int id : batch) {
                    Object value = Values.coerce(f, node.eval(this, key.model(), id));
                    Map<String, Object> row = store.get(key.model(), id);
                    if (row == null || java.util.Objects.equals(row.get(key.field()), value)) continue;
                    row.put(key.field(), value);
                    put(key.model(), id, row);
                    queueTriggers(key.model(), Set.of(key.field()), List.of(id));
                }
            } else {
                String key = checks.keySet().iterator().next();
                Set<Integer> ids = checks.remove(key);
                String ck = key + ":" + ids.hashCode();
                if (!processedConstraints.add(ck)) continue;
                int dot = key.lastIndexOf('.');
                String modelName = key.substring(0, dot), field = key.substring(dot + 1);
                for (Constraint c : requireModel(modelName).constraints()) {
                    if (!c.fields().contains(field)) continue;
                    invoke(modelName, ids, c.method());
                }
            }
        }
    }
}
