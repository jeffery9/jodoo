package jodoo.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable composed model registry for one generation. Every dynamic model
 * change builds a brand-new Registry; in-flight Env instances keep their own
 * reference to the old generation until they finish.
 */
public final class Registry {
    public final long generation;
    public final Map<String, Model> models = new LinkedHashMap<>();
    final Map<String, List<ComputedSpec>> triggers = new HashMap<>();
    final Map<String, List<ReverseTrigger>> reverseTriggers = new HashMap<>();
    final Map<FieldKey, Integer> rank = new HashMap<>();
    final List<ModelDef> defs;

    public record FieldKey(String model, String field) {}
    public record ComputedSpec(String model, String field, List<String> depends, int rank) {}
    public record ReverseTrigger(String parentModel, String relField, String inverseField,
                                 ComputedSpec spec) {}

    private Registry(long generation, List<ModelDef> defs) {
        this.generation = generation;
        this.defs = List.copyOf(defs);
        compose();
    }

    public static Registry compose(long generation, List<ModelDef> defs) {
        return new Registry(generation, defs);
    }

    private void compose() {
        for (ModelDef d : defs) apply(d);
        expandDelegation();
        buildTriggersAndRank();
        validate();
    }

    private Model ensureModel(String name) {
        return models.computeIfAbsent(name, Model::new);
    }

    private void apply(ModelDef d) {
        String target = d.target();
        Model m = ensureModel(target);
        if (!m.mods.contains(d.module)) m.mods.add(d.module);

        for (FieldDef f : d.fields) {
            FieldDef prev = m.fields.get(f.name);
            if (prev != null && prev.type != f.type) {
                throw new IllegalArgumentException("conflicting type for " + target + "." + f.name);
            }
            m.fields.put(f.name, prev == null ? f : mergeField(prev, f));
        }
        for (Map.Entry<String, Method> e : d.methods.entrySet()) {
            m.methods.computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                    .add(new Model.Layer(d.module, e.getValue()));
        }
        m.constraints.addAll(d.constraints);
        m.delegates.putAll(d.delegates);
    }

    private FieldDef mergeField(FieldDef prev, FieldDef next) {
        FieldDef.Builder b = FieldDef.of(prev.name, prev.type)
                .label(next.label.equals(prev.name) ? prev.label : next.label)
                .required(prev.required || next.required)
                .readonly(prev.readonly || next.readonly)
                .comodel(next.comodel != null ? next.comodel : prev.comodel)
                .inverse(next.inverse != null ? next.inverse : prev.inverse)
                .defaultValue(next.defaultValue != null ? next.defaultValue : prev.defaultValue)
                .compute(next.compute != null ? next.compute : prev.compute,
                        next.depends.isEmpty() ? prev.depends.toArray(String[]::new)
                                : next.depends.toArray(String[]::new))
                .store(next.store);
        if (!prev.selection.isEmpty()) b.selection(prev.selection.toArray(String[]::new));
        if (!next.selection.isEmpty()) b.selection(next.selection.toArray(String[]::new));
        return b.build();
    }

    /** _inherits: expose delegate fields as proxy fields on the child model. */
    private void expandDelegation() {
        for (Model m : models.values()) {
            for (Map.Entry<String, String> e : m.delegates.entrySet()) {
                String delegateName = e.getKey();
                String m2o = e.getValue();
                Model delegate = models.get(delegateName);
                if (delegate == null) throw new IllegalArgumentException("unknown delegate " + delegateName);
                FieldDef link = m.fields.get(m2o);
                if (link == null || link.type != FieldType.MANY2ONE || !delegateName.equals(link.comodel))
                    throw new IllegalArgumentException("invalid delegation link " + m.name + "." + m2o);
                for (FieldDef f : delegate.fields.values()) {
                    if (m.fields.putIfAbsent(f.name, FieldDef.of(f.name, f.type)
                            .label(f.label).required(f.required).readonly(f.readonly)
                            .comodel(f.comodel).inverse(f.inverse)
                            .selection(f.selection.toArray(String[]::new)).build()) == null) {
                        m.proxyFields.put(f.name, new String[]{delegateName, m2o});
                    }
                }
            }
        }
    }

    private void buildTriggersAndRank() {
        Map<FieldKey, Set<FieldKey>> graph = new HashMap<>();
        for (Model m : models.values()) {
            for (FieldDef f : m.fields.values()) {
                if (f.compute == null || f.depends.isEmpty()) continue;
                for (String path : f.depends) {
                    if (path == null || path.isEmpty()) continue;
                    String root = path.split("\\.")[0];
                    ComputedSpec spec = new ComputedSpec(m.name, f.name, f.depends, 0);
                    triggers.computeIfAbsent(m.name + "." + root, k -> new ArrayList<>()).add(spec);
                    FieldDef rel = m.fields.get(root);
                    if (rel != null && rel.type.isRelational() && rel.comodel != null && rel.inverse != null) {
                        reverseTriggers.computeIfAbsent(rel.comodel, k -> new ArrayList<>())
                                .add(new ReverseTrigger(m.name, root, rel.inverse, spec));
                    }
                    addRankEdges(m.name, path, new FieldKey(m.name, f.name), graph);
                }
            }
        }
        // Kahn topological sort; computed fields with no incoming edge get rank 0.
        Map<FieldKey, Integer> indeg = new HashMap<>();
        for (FieldKey k : graph.keySet()) indeg.put(k, 0);
        for (Set<FieldKey> outs : graph.values())
            for (FieldKey to : outs) indeg.merge(to, 1, Integer::sum);
        ArrayDeque<FieldKey> q = new ArrayDeque<>();
        for (Map.Entry<FieldKey, Integer> e : indeg.entrySet())
            if (e.getValue() == 0) q.add(e.getKey());
        int visited = 0;
        while (!q.isEmpty()) {
            FieldKey k = q.poll();
            visited++;
            int r = rank.getOrDefault(k, 0);
            for (FieldKey to : graph.getOrDefault(k, Set.of())) {
                rank.merge(to, r + 1, Math::max);
                int d = indeg.merge(to, -1, Integer::sum);
                if (d == 0) q.add(to);
            }
        }
        if (visited != indeg.size()) throw new IllegalStateException("cyclic compute dependency detected");
        for (List<ComputedSpec> list : triggers.values()) {
            list.replaceAll(c -> new ComputedSpec(c.model(), c.field(), c.depends(),
                    rank.getOrDefault(new FieldKey(c.model(), c.field()), 0)));
            list.sort((a, b) -> Integer.compare(a.rank(), b.rank()));
        }
        for (List<ReverseTrigger> list : reverseTriggers.values()) {
            list.replaceAll(rt -> new ReverseTrigger(rt.parentModel(), rt.relField(), rt.inverseField(),
                    new ComputedSpec(rt.spec().model(), rt.spec().field(), rt.spec().depends(),
                            rank.getOrDefault(new FieldKey(rt.spec().model(), rt.spec().field()), 0))));
        }
    }

    private void addRankEdges(String model, String path, FieldKey target, Map<FieldKey, Set<FieldKey>> graph) {
        String[] seg = path.split("\\.");
        FieldDef f = models.get(model).fields.get(seg[0]);
        if (f == null) throw new IllegalArgumentException("unknown depends field " + model + "." + seg[0]);
        if (seg.length == 1) {
            FieldKey src = new FieldKey(model, seg[0]);
            if (target.equals(src)) throw new IllegalStateException("self-dependent compute " + target);
            graph.computeIfAbsent(src, k -> new HashSet<>()).add(target);
        } else if (f.type.isRelational() && f.comodel != null) {
            addRankEdges(f.comodel, String.join(".", java.util.Arrays.copyOfRange(seg, 1, seg.length)),
                    target, graph);
        }
    }

    private void validate() {
        for (Model m : models.values()) {
            for (FieldDef f : m.fields.values()) {
                if (f.type == FieldType.SELECTION && f.selection.isEmpty())
                    throw new IllegalArgumentException("selection needs values: " + m.name + "." + f.name);
                if (f.type.isRelational() && f.comodel != null && !models.containsKey(f.comodel))
                    throw new IllegalArgumentException("unknown comodel " + f.comodel + " on " + m.name + "." + f.name);
            }
        }
    }

    public Model model(String name) { return models.get(name); }
    public int rankOf(String model, String field) {
        return rank.getOrDefault(new FieldKey(model, field), 0);
    }
    public List<ComputedSpec> triggersFor(String model, String field) {
        return triggers.getOrDefault(model + "." + field, List.of());
    }
}
