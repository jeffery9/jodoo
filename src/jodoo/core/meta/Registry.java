package jodoo.core.meta;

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
 *
 * Odoo inheritance semantics:
 * <ul>
 *   <li>_inherit extension: name empty/equal to parent -> extend target in place;
 *       additional parents are mixins merged into the target in declaration order</li>
 *   <li>_inherit prototype: new name + parent list -> copy fields, method layers,
 *       constraints and _inherits links from parents before own contribution</li>
 *   <li>mixin (AbstractModel): abstractModel flag -> no table/records, contributes
 *       metadata to inheriting concrete models; abstractness is never inherited</li>
 *   <li>_inherits delegation: parent fields appear as proxy fields linked through
 *       a local many2one; writes delegate to the parent record</li>
 * </ul>
 */
public final class Registry {
    public final long generation;
    public final Map<String, Model> models = new LinkedHashMap<>();
    /** Immutable compiled Java server action handlers published by installed addons. */
    public final Map<String, ServerActionHandler> serverActions;
    /** Immutable addon AI tools and provider factories published for this generation. */
    public final AiContributions ai;
    /** Optional automation hook installed by the composition root (R29). */
    public AutomationHook automationHook;
    /** Optional tracked-diff hook installed by addons (R26/R30). */
    public TrackHook trackHook;
    /** Optional realtime bus notification hook installed when the bus is enabled (R30). */
    public BusNotificationHook busHook;
    final Map<String, List<ComputedSpec>> triggers = new HashMap<>();
    final Map<String, List<ReverseTrigger>> reverseTriggers = new HashMap<>();
    final Map<String, List<ProxyEdge>> proxyEdges = new HashMap<>();
    final Map<String, List<CrossTrigger>> crossTriggers = new HashMap<>();
    final Map<FieldKey, Integer> rank = new HashMap<>();
    /** Required non-proxy, non-compute fields and incoming m2o/m2m references per model. */
    final Map<String, List<FieldDef>> requiredFields = new HashMap<>();
    final Map<String, List<IncomingRef>> incomingReferences = new HashMap<>();
    final List<ModelDef> defs;

    /** One concrete model field referencing a comodel target. */
    public record IncomingRef(String model, FieldDef field) {}

    public List<FieldDef> requiredFields(String model) {
        return requiredFields.getOrDefault(model, List.of());
    }

    public List<IncomingRef> incomingReferences(String model) {
        return incomingReferences.getOrDefault(model, List.of());
    }

    public record FieldKey(String model, String field) {}
    public record ComputedSpec(String model, String field, List<String> depends, int rank) {}
    public record ReverseTrigger(String parentModel, String relField, String inverseField,
                                 ComputedSpec spec) {}
    /** One m2o link traversed backwards from a related model to the compute's model. */
    public record Link(String owner, String field) {}
    /** A change on a dotted dependency target recomputes referencing records via reverse m2o links. */
    public record CrossTrigger(String sourceModel, String sourceField, String targetModel,
                               List<Link> back, ComputedSpec spec) {}
    /** A delegated field change propagates to a child computed field via the m2o link. */
    public record ProxyEdge(String child, String linkField, String proxyField,
                            String delegate, String sourceField, ComputedSpec spec) {}

    private record LayerContribution(String module, String name, Method fn, MethodKind kind) {}
    /** Accumulated metadata for one composed contribution (never carries parent abstractness). */
    private static final class Effective {
        final String target;
        final Map<String, FieldDef> fields = new LinkedHashMap<>();
        final List<LayerContribution> methods = new ArrayList<>();
        final List<Constraint> constraints = new ArrayList<>();
        final Map<String, String> delegates = new LinkedHashMap<>();
        final List<String> mods = new ArrayList<>();
        final List<String> inherit = new ArrayList<>();
        String recName;
        final List<String> recNamesSearch = new ArrayList<>();
        boolean abstractModel;
        boolean transientModel;
        boolean immutable;
        int transientMaxHours;
        int transientMaxCount;

        Effective(String target) { this.target = target; }
    }

    private Registry(long generation, List<ModelDef> defs,
                     Map<String, ? extends ServerActionHandler> serverActions,
                     AiContributions ai) {
        this(generation, defs, serverActions, ai, null, null);
    }

    /**
     * Incremental composition: reuses unchanged {@link Model} instances from
     * {@code base} and recomposes only the affected dependency closure, while
     * rebuilding generation-global rank, trigger and reference tables.
     */
    private Registry(long generation, List<ModelDef> defs,
                     Map<String, ? extends ServerActionHandler> serverActions,
                     AiContributions ai, Registry base, Set<String> affected) {
        this.generation = generation;
        this.defs = List.copyOf(defs);
        this.serverActions = Map.copyOf(serverActions);
        this.ai = ai == null ? AiContributions.EMPTY : ai;
        if (base == null || affected == null) {
            compose(null);
        } else {
            Set<String> seen = new HashSet<>();
            for (ModelDef d : defs) {
                String target = d.target();
                if (seen.add(target)) {
                    Model unchanged = !affected.contains(target) ? base.models.get(target) : null;
                    models.put(target, unchanged != null ? unchanged : new Model(target));
                }
            }
            compose(affected);
        }
    }

    public static Registry compose(long generation, List<ModelDef> defs) {
        return compose(generation, defs, Map.of(), AiContributions.EMPTY);
    }

    public static Registry compose(long generation, List<ModelDef> defs,
                                   Map<String, ? extends ServerActionHandler> serverActions) {
        return compose(generation, defs, serverActions, AiContributions.EMPTY);
    }

    /** Composes a generation with its generation-scoped addon AI contributions. */
    public static Registry compose(long generation, List<ModelDef> defs,
                                   Map<String, ? extends ServerActionHandler> serverActions,
                                   AiContributions ai) {
        return new Registry(generation, defs, serverActions, ai);
    }

    /**
     * Composes a new generation incrementally from {@code base}, recomposing only
     * the given dependency closure. Callers must ensure the closure covers every
     * model affected by the delta (see {@link #affectedClosure}).
     */
    public static Registry composeIncremental(Registry base, long generation, List<ModelDef> defs,
                                              Map<String, ? extends ServerActionHandler> serverActions,
                                              Set<String> affected) {
        return composeIncremental(base, generation, defs, serverActions,
                AiContributions.EMPTY, affected);
    }

    /** Incremental composition carrying the generation's addon AI contributions. */
    public static Registry composeIncremental(Registry base, long generation, List<ModelDef> defs,
                                              Map<String, ? extends ServerActionHandler> serverActions,
                                              AiContributions ai, Set<String> affected) {
        return new Registry(generation, defs, serverActions, ai, base, affected);
    }

    /**
     * Dependency closure of a declaration delta over a composed registry:
     * direct targets, their inherited parents and comodels, plus every transitive
     * inheritance or {@code _inherits} descendant whose composed model depends on them.
     * Generation-global compute rank, trigger and reference tables are rebuilt from
     * the composed models, so they need no extra closure entries.
     */
    public static Set<String> affectedClosure(Registry base, List<ModelDef> deltas) {
        Set<String> affected = new java.util.LinkedHashSet<>();
        for (ModelDef d : deltas) {
            affected.add(d.target());
            affected.addAll(d.inherit);
            affected.addAll(d.delegates.keySet());
            for (FieldDef f : d.fields) if (f.comodel != null) affected.add(f.comodel);
        }
        boolean changed;
        do {
            changed = false;
            for (Model m : base.models.values()) {
                if (affected.contains(m.name)) continue;
                boolean hit = false;
                for (String parent : m.inherit) if (affected.contains(parent)) { hit = true; break; }
                if (!hit) for (String delegate : m.inherits.keySet())
                    if (affected.contains(delegate)) { hit = true; break; }
                if (hit) { affected.add(m.name); changed = true; }
            }
        } while (changed);
        return affected;
    }

    private void compose(Set<String> affected) {
        Map<String, List<ModelDef>> byTarget = new LinkedHashMap<>();
        for (ModelDef d : defs) byTarget.computeIfAbsent(d.target(), k -> new ArrayList<>()).add(d);

        Map<String, Effective> cache = new HashMap<>();
        Set<String> visiting = new HashSet<>();
        List<Effective> contributions = new ArrayList<>();
        for (ModelDef d : defs) {
            contributions.add(d.isExtension()
                    ? resolveExtension(d, byTarget, cache, visiting)
                    : resolvePrototype(d, byTarget, cache, visiting));
        }
        for (Effective e : contributions)
            if (affected == null || affected.contains(e.target)) apply(e);
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            if (!m.transientModel || m.abstractModel) continue;
            m.fields.putIfAbsent("create_date", FieldDef.of("create_date", FieldType.DATETIME)
                    .readonly(true).build());
            m.methods.put("_transient_vacuum", List.of(new Model.Layer("base", (c, a) ->
                    jodoo.core.orm.Env.of(c.env).transientVacuum(c.model.name),
                    MethodKind.UNDECLARED)));
        }
        expandDelegation(affected);
        buildTriggersAndRank();
        buildWriteTimeTables();
        validate(affected);
    }

    /** Precomputes required-field sets and incoming m2o/m2m references for write paths. */
    private void buildWriteTimeTables() {
        for (Model m : models.values()) {
            if (m.abstractModel) continue;
            List<FieldDef> required = new ArrayList<>();
            for (FieldDef f : m.fields.values())
                if (f.required && f.compute == null && !m.isProxyField(f.name)) required.add(f);
            if (!required.isEmpty()) requiredFields.put(m.name, List.copyOf(required));
            for (FieldDef f : m.fields.values()) {
                if ((f.type == FieldType.MANY2ONE || f.type == FieldType.MANY2MANY)
                        && f.comodel != null)
                    incomingReferences.computeIfAbsent(f.comodel, k -> new ArrayList<>())
                            .add(new IncomingRef(m.name, f));
            }
        }
        incomingReferences.replaceAll((k, v) -> List.copyOf(v));
    }

    private Model ensureModel(String name) {
        return models.computeIfAbsent(name, Model::new);
    }

    private Effective contribution(ModelDef d) {
        Effective e = new Effective(d.target());
        for (FieldDef f : d.fields) e.fields.put(f.name, f);
        for (Map.Entry<String, Method> m : d.methods.entrySet())
            e.methods.add(new LayerContribution(d.module, m.getKey(), m.getValue(),
                    d.methodKinds.getOrDefault(m.getKey(), MethodKind.UNDECLARED)));
        e.constraints.addAll(d.constraints);
        e.delegates.putAll(d.delegates);
        e.mods.add(d.module);
        e.recName = d.recName;
        e.recNamesSearch.addAll(d.recNamesSearch);
        e.abstractModel = d.abstractModel;
        if (!d.isExtension()) e.inherit.addAll(d.inherit);
        return e;
    }

    /** Resolve one prototype definition against all parents, recursively. */
    private Effective resolvePrototype(ModelDef d, Map<String, List<ModelDef>> byTarget,
                                       Map<String, Effective> cache, Set<String> visiting) {
        String key = d.target();
        if (cache.containsKey(key)) return cache.get(key);
        if (!visiting.add(key)) throw new IllegalStateException("cyclic _inherit: " + key);
        try {
            Effective acc = new Effective(key);
            for (String parent : d.inherit) {
                if (parent.equals(key)) continue;
                Effective pe = resolveParent(parent, byTarget, cache, visiting);
                merge(acc, pe);
                addAllUnique(acc.inherit, pe.inherit);
                addAllUnique(acc.inherit, List.of(parent));
            }
            merge(acc, contribution(d));
            acc.abstractModel = d.abstractModel; // abstractness is declared, never inherited
            cache.put(key, acc);
            return acc;
        } finally {
            visiting.remove(key);
        }
    }

    /** Resolve an in-place extension that may also mix in additional abstract models. */
    private Effective resolveExtension(ModelDef d, Map<String, List<ModelDef>> byTarget,
                                       Map<String, Effective> cache, Set<String> visiting) {
        String key = d.target();
        if (!visiting.add(key)) throw new IllegalStateException("cyclic _inherit: " + key);
        try {
            Effective acc = new Effective(key);
            for (String parent : d.inherit) {
                if (parent.equals(key)) continue;
                Effective pe = resolveParent(parent, byTarget, cache, visiting);
                merge(acc, pe);
                addAllUnique(acc.inherit, pe.inherit);
                addAllUnique(acc.inherit, List.of(parent));
            }
            merge(acc, contribution(d));
        acc.abstractModel = d.abstractModel;
        acc.transientModel = d.transientModel;
        acc.immutable = d.immutable;
        acc.transientMaxHours = d.transientMaxHours;
        acc.transientMaxCount = d.transientMaxCount;
        return acc;
        } finally {
            visiting.remove(key);
        }
    }

    private Effective resolveParent(String parent, Map<String, List<ModelDef>> byTarget,
                                    Map<String, Effective> cache, Set<String> visiting) {
        List<ModelDef> list = byTarget.get(parent);
        if (list == null || list.isEmpty())
            throw new IllegalArgumentException("unknown _inherit target " + parent);
        Effective acc = new Effective(parent);
        for (ModelDef pd : list) {
            Effective part = pd.isExtension()
                    ? resolveExtension(pd, byTarget, cache, visiting)
                    : resolvePrototype(pd, byTarget, cache, visiting);
            merge(acc, part);
        }
        return acc;
    }

    private void merge(Effective acc, Effective part) {
        for (FieldDef f : part.fields.values()) {
            FieldDef prev = acc.fields.get(f.name);
            if (prev != null && prev.type != f.type)
                throw new IllegalArgumentException("conflicting type for " + acc.target + "." + f.name);
            acc.fields.put(f.name, prev == null ? f : mergeField(prev, f));
        }
        acc.methods.addAll(part.methods);
        acc.constraints.addAll(part.constraints);
        acc.delegates.putAll(part.delegates);
        addAllUnique(acc.mods, part.mods);
        addAllUnique(acc.inherit, part.inherit);
        if (part.recName != null) acc.recName = part.recName;
        addAllUnique(acc.recNamesSearch, part.recNamesSearch);
    }

    private void addAllUnique(List<String> into, List<String> from) {
        for (String s : from) if (!into.contains(s)) into.add(s);
    }

    private void apply(Effective e) {
        Model m = ensureModel(e.target);
        m.abstractModel |= e.abstractModel;
        m.transientModel |= e.transientModel;
        m.immutable |= e.immutable;
        m.transientMaxHours = Math.max(m.transientMaxHours, e.transientMaxHours);
        m.transientMaxCount = Math.max(m.transientMaxCount, e.transientMaxCount);
        if (e.recName != null) m.recName = e.recName;
        addAllUnique(m.recNamesSearch, e.recNamesSearch);
        addAllUnique(m.mods, e.mods);
        addAllUnique(m.inherit, e.inherit);
        for (FieldDef f : e.fields.values()) {
            FieldDef prev = m.fields.get(f.name);
            if (prev != null && prev.type != f.type)
                throw new IllegalArgumentException("conflicting type for " + e.target + "." + f.name);
            m.fields.put(f.name, prev == null ? f : mergeField(prev, f));
        }
        for (LayerContribution lc : e.methods)
            m.methods.computeIfAbsent(lc.name, k -> new ArrayList<>())
                    .add(new Model.Layer(lc.module, lc.fn, lc.kind));
        m.constraints.addAll(e.constraints);
        m.inherits.putAll(e.delegates);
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
                .store(next.store)
                .ondelete(next.ondelete != null ? next.ondelete : prev.ondelete)
                .currencyField(next.currencyField != null ? next.currencyField : prev.currencyField)
                .companyDependent(prev.companyDependent || next.companyDependent)
                .translate(prev.translate || next.translate)
                .track(prev.track || next.track);
        if (next.maskPolicy != null) b.mask(next.maskPolicy, next.revealGroups.toArray(String[]::new));
        else if (prev.maskPolicy != null) b.mask(prev.maskPolicy, prev.revealGroups.toArray(String[]::new));
        if (next.protectMode != null) b.protect(next.protectMode, next.keyId);
        else if (prev.protectMode != null) b.protect(prev.protectMode, prev.keyId);
        if (next.groups.size() > 0) b.groups(next.groups.toArray(String[]::new));
        else if (prev.groups.size() > 0) b.groups(prev.groups.toArray(String[]::new));
        if (next.srid != prev.srid) b.srid(next.srid);
        if (next.geometryType != null) b.geometryType(next.geometryType);
        else if (prev.geometryType != null) b.geometryType(prev.geometryType);
        if (next.digits >= 0) b.digits(next.digits);
        else if (next.precision != null) b.precision(next.precision);
        else {
            if (prev.digits >= 0) b.digits(prev.digits);
            b.precision(prev.precision);
        }
        if (!prev.selection.isEmpty()) b.selection(prev.selection.toArray(String[]::new));
        if (!next.selection.isEmpty()) b.selection(next.selection.toArray(String[]::new));
        b.selectionLabels(prev).selectionLabels(next);
        return b.build();
    }

    /** _inherits: expose delegate fields as proxy fields on the child model. */
    private void expandDelegation(Set<String> affected) {
        Map<String, String> edges = new HashMap<>();
        for (Model m : models.values()) {
            if (m.abstractModel) continue; // abstract models have no records or delegation links
            for (String delegate : m.inherits.keySet()) edges.put(m.name, delegate);
        }
        for (String start : edges.keySet()) {
            Set<String> seen = new HashSet<>();
            String cur = start;
            while (cur != null) {
                if (!seen.add(cur)) throw new IllegalStateException("cyclic _inherits: " + start);
                cur = edges.get(cur);
            }
        }
        for (Model m : models.values()) {
            if (m.abstractModel || (affected != null && !affected.contains(m.name))) continue;
            for (Map.Entry<String, String> e : m.inherits.entrySet()) {
                String delegateName = e.getKey();
                String m2o = e.getValue();
                Model delegate = models.get(delegateName);
                if (delegate == null) throw new IllegalArgumentException("unknown delegate " + delegateName);
                if (delegate.abstractModel)
                    throw new IllegalArgumentException("abstract model cannot be a delegation target: "
                            + delegateName);
                FieldDef link = m.fields.get(m2o);
                if (link == null || link.type != FieldType.MANY2ONE || !delegateName.equals(link.comodel))
                    throw new IllegalArgumentException("invalid delegation link " + m.name + "." + m2o);
                for (FieldDef f : delegate.fields.values()) {
                    FieldDef.Builder fb = FieldDef.of(f.name, f.type)
                            .label(f.label).required(f.required).readonly(f.readonly)
                            .comodel(f.comodel).inverse(f.inverse)
                            .selection(f.selection.toArray(String[]::new))
                            .selectionLabels(f)
                            .precision(f.precision).currencyField(f.currencyField);
                    if (f.digits >= 0) fb.digits(f.digits);
                    if (m.fields.putIfAbsent(f.name, fb.build()) == null) {
                        m.proxyFields.put(f.name, new String[]{delegateName, m2o, f.name});
                    }
                }
            }
        }
    }

    private void buildTriggersAndRank() {
        // Mixin computes are resolved in each concrete inheritor, where all fields exist.
        Map<FieldKey, Set<FieldKey>> graph = new HashMap<>();
        for (Model m : models.values()) {
            if (m.abstractModel) continue;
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
                    addCrossTriggers(m.name, path, spec);
                }
            }
        }
        // _inherits proxy fields are related fields: parent field -> child proxy,
        // and parent field changes propagate to child computes depending on the proxy.
        for (Model m : models.values()) {
            if (m.abstractModel) continue;
            for (String[] proxy : m.proxyFields.values()) {
                String delegate = proxy[0], m2o = proxy[1], source = proxy[2];
                String edgeKey = delegate + "." + source;
                graph.computeIfAbsent(new FieldKey(delegate, source), k -> new HashSet<>())
                        .add(new FieldKey(m.name, source));
                for (FieldDef cf : m.fields.values()) {
                    if (cf.compute == null) continue;
                    for (String path : cf.depends) {
                        if (path.equals(source)) {
                            ComputedSpec spec = new ComputedSpec(m.name, cf.name, cf.depends, 0);
                            proxyEdges.computeIfAbsent(edgeKey, k -> new ArrayList<>())
                                    .add(new ProxyEdge(m.name, m2o, source, delegate, source, spec));
                        }
                    }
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
        for (List<ProxyEdge> list : proxyEdges.values()) {
            list.replaceAll(pe -> new ProxyEdge(pe.child(), pe.linkField(), pe.proxyField(),
                    pe.delegate(), pe.sourceField(),
                    new ComputedSpec(pe.spec().model(), pe.spec().field(), pe.spec().depends(),
                            rank.getOrDefault(new FieldKey(pe.spec().model(), pe.spec().field()), 0))));
        }
        for (List<CrossTrigger> list : crossTriggers.values()) {
            list.replaceAll(ct -> new CrossTrigger(ct.sourceModel(), ct.sourceField(), ct.targetModel(),
                    ct.back(), new ComputedSpec(ct.spec().model(), ct.spec().field(),
                            ct.spec().depends(), rank.getOrDefault(
                                    new FieldKey(ct.spec().model(), ct.spec().field()), 0))));
        }
    }

    /** Registers reverse m2o triggers for dotted depends such as partner_id.name. */
    private void addCrossTriggers(String model, String path, ComputedSpec spec) {
        String[] seg = path.split("\\.");
        if (seg.length < 2) return;
        String cur = model;
        List<Link> back = new ArrayList<>();
        for (int i = 0; i < seg.length - 1; i++) {
            Model cm = models.get(cur);
            FieldDef rel = cm == null ? null : cm.fields.get(seg[i]);
            if (rel == null || rel.type != FieldType.MANY2ONE || rel.comodel == null) return;
            back.add(new Link(cur, rel.name));
            cur = rel.comodel;
            crossTriggers.computeIfAbsent(cur + "." + seg[i + 1], k -> new ArrayList<>())
                    .add(new CrossTrigger(cur, seg[i + 1], model, List.copyOf(back), spec));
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

    private void validate(Set<String> affected) {
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            for (String parent : m.inherit) {
                if (!models.containsKey(parent))
                    throw new IllegalArgumentException("unknown _inherit target " + parent + " on " + m.name);
                if (models.get(parent).abstractModel) m.mixins.add(parent);
            }
            for (FieldDef f : m.fields.values()) {
                if (f.type == FieldType.SELECTION && f.selection.isEmpty())
                    throw new IllegalArgumentException("selection needs values: " + m.name + "." + f.name);
                if (f.type.isRelational() && f.comodel != null) {
                    Model comodel = models.get(f.comodel);
                    if (comodel == null)
                        throw new IllegalArgumentException("unknown comodel " + f.comodel
                                + " on " + m.name + "." + f.name);
                    if (comodel.abstractModel)
                        throw new IllegalArgumentException("abstract model cannot be used as comodel: "
                                + f.comodel + " on " + m.name + "." + f.name);
                }
            }
        }
    }

    public Model model(String name) { return models.get(name); }
    /** Original declarative contributions in load order (before inheritance expansion). */
    public List<ModelDef> defs() { return defs; }
    public int rankOf(String model, String field) {
        return rank.getOrDefault(new FieldKey(model, field), 0);
    }
    public List<ComputedSpec> triggersFor(String model, String field) {
        return triggers.getOrDefault(model + "." + field, List.of());
    }
    public List<ProxyEdge> proxyEdgesFor(String model, String field) {
        return proxyEdges.getOrDefault(model + "." + field, List.of());
    }
    public List<ReverseTrigger> reverseTriggersFor(String model) {
        return reverseTriggers.getOrDefault(model, List.of());
    }
    public List<CrossTrigger> crossTriggersFor(String model, String field) {
        return crossTriggers.getOrDefault(model + "." + field, List.of());
    }
}
