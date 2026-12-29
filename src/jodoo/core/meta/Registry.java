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
        String description;
        String order;
        boolean parentStore;
        String parentName;
        boolean logAccess;
        final List<SqlConstraintDef> sqlConstraints = new ArrayList<>();
        final List<String> kwargsMethods = new ArrayList<>();
        final Map<String, List<String>> onchangeMethods = new LinkedHashMap<>();
        final Map<String, List<String>> computeDepends = new LinkedHashMap<>();
        final Map<String, List<String>> contextDepends = new LinkedHashMap<>();
        final List<String> privateMethods = new ArrayList<>();
        final List<String> readonlyMethods = new ArrayList<>();
        final Map<String, Boolean> ondeleteMethods = new LinkedHashMap<>();
        final Map<String, String> annotations = new LinkedHashMap<>();
        final List<ModelDef.AnnotationSource> annotationSources = new ArrayList<>();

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
        checkDeclaredAttributeConflicts(defs);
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
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            if (m.logAccess && !m.abstractModel) addAuditFields(m);
        }
        ensureParentStore(affected);
        expandDelegation(affected);
        resolveComputeDepends(affected);
        resolveContextDepends(affected);
        validate(affected);
        buildTriggersAndRank();
        buildWriteTimeTables();
    }

    /** Materializes Odoo _log_access audit fields on concrete logAccess models. */
    private static void addAuditFields(Model m) {
        m.fields.putIfAbsent("create_uid", FieldDef.of("create_uid", FieldType.INTEGER)
                .label("Created by").readonly(true).build());
        m.fields.putIfAbsent("write_uid", FieldDef.of("write_uid", FieldType.INTEGER)
                .label("Last Updated by").readonly(true).build());
        m.fields.putIfAbsent("create_date", FieldDef.of("create_date", FieldType.DATETIME)
                .label("Created on").readonly(true).build());
        m.fields.putIfAbsent("write_date", FieldDef.of("write_date", FieldType.DATETIME)
                .label("Last Updated on").readonly(true).build());
    }

    /** Rejects conflicting singleton model attributes declared for the same target. */
    private static void checkDeclaredAttributeConflicts(List<ModelDef> defs) {
        Map<String, String> recNames = new HashMap<>();
        Map<String, String> orders = new HashMap<>();
        Map<String, String> descriptions = new HashMap<>();
        Map<String, String> parentNames = new HashMap<>();
        for (ModelDef d : defs) {
            String target = d.target();
            mergeDeclared(target, "recName", recNames, d.recName);
            mergeDeclared(target, "order", orders, d.order);
            mergeDeclared(target, "description", descriptions, d.description);
            if (d.parentNameDeclared)
                mergeDeclared(target, "parent_name", parentNames, d.parentName);
        }
    }

    private static void mergeDeclared(String target, String attr, Map<String, String> seen, String value) {
        if (value == null || value.isEmpty()) return;
        String previous = seen.putIfAbsent(target, value);
        if (previous != null && !previous.equals(value))
            throw new IllegalArgumentException("conflicting " + attr + " on " + target
                    + ": " + previous + " vs " + value);
    }

    /** Precomputes required-field sets and incoming m2o/m2m references for write paths. */
    private void buildWriteTimeTables() {
        for (Model m : models.values()) {
            if (m.abstractModel) continue;
            List<FieldDef> required = new ArrayList<>();
            for (FieldDef f : m.fields.values())
                if (f.required && !f.isComputed() && !m.isProxyField(f.name)) required.add(f);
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
        e.transientModel |= d.transientModel;
        e.immutable |= d.immutable;
        e.transientMaxHours = Math.max(e.transientMaxHours, d.transientMaxHours);
        e.transientMaxCount = Math.max(e.transientMaxCount, d.transientMaxCount);
        e.description = d.description;
        e.order = d.order;
        e.parentStore |= d.parentStore;
        if (d.parentNameDeclared) e.parentName = d.parentName;
        e.logAccess |= d.logAccess;
        e.sqlConstraints.addAll(d.sqlConstraints);
        e.kwargsMethods.addAll(d.kwargsMethods);
        for (Map.Entry<String, List<String>> oc : d.onchangeMethods.entrySet())
            e.onchangeMethods.put(oc.getKey(), oc.getValue());
        for (Map.Entry<String, List<String>> cd : d.computeDepends.entrySet())
            e.computeDepends.put(cd.getKey(), cd.getValue());
        for (Map.Entry<String, List<String>> cd : d.contextDepends.entrySet())
            e.contextDepends.put(cd.getKey(), cd.getValue());
        e.privateMethods.addAll(d.privateMethods);
        e.readonlyMethods.addAll(d.readonlyMethods);
        e.ondeleteMethods.putAll(d.ondeleteMethods);
        e.annotations.putAll(d.annotations);
        e.annotationSources.addAll(d.annotationSources);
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
            acc.transientModel = d.transientModel;
            acc.immutable = d.immutable;
            acc.transientMaxHours = d.transientMaxHours;
            acc.transientMaxCount = d.transientMaxCount;
            acc.parentStore = d.parentStore;
            acc.logAccess = acc.logAccess || d.logAccess;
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
                checkConflict(acc, pe, key);
                merge(acc, pe);
                addAllUnique(acc.inherit, pe.inherit);
                addAllUnique(acc.inherit, List.of(parent));
            }
            Effective own = contribution(d);
            checkConflict(acc, own, key);
            merge(acc, own);
        acc.abstractModel = d.abstractModel;
        acc.transientModel = d.transientModel;
        acc.immutable = d.immutable;
        acc.transientMaxHours = d.transientMaxHours;
        acc.transientMaxCount = d.transientMaxCount;
        acc.parentStore = d.parentStore;
        acc.logAccess = acc.logAccess || d.logAccess;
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
        for (Map.Entry<String, String> e : part.annotations.entrySet())
            acc.annotations.putIfAbsent(e.getKey(), e.getValue());
        for (ModelDef.AnnotationSource src : part.annotationSources)
            if (!acc.annotationSources.contains(src)) acc.annotationSources.add(src);
        acc.transientModel |= part.transientModel;
        acc.immutable |= part.immutable;
        acc.transientMaxHours = Math.max(acc.transientMaxHours, part.transientMaxHours);
        acc.transientMaxCount = Math.max(acc.transientMaxCount, part.transientMaxCount);
        if (part.description != null) acc.description = part.description;
        if (part.order != null) acc.order = part.order;
        if (part.parentStore) acc.parentStore = true;
        if (part.parentName != null) {
            if (acc.parentName == null) acc.parentName = part.parentName;
            else if (!acc.parentName.equals(part.parentName))
                throw new IllegalArgumentException("conflicting parent_name on " + acc.target
                        + ": " + acc.parentName + " vs " + part.parentName);
        }
        acc.logAccess |= part.logAccess;
        for (SqlConstraintDef c : part.sqlConstraints) {
            SqlConstraintDef prev = acc.sqlConstraints.stream()
                    .filter(x -> x.name().equals(c.name())).findFirst().orElse(null);
            if (prev == null) acc.sqlConstraints.add(c);
            else if (!prev.equals(c))
                throw new IllegalArgumentException("duplicate sql constraint " + c.name()
                        + " on " + acc.target);
        }
        for (String kw : part.kwargsMethods) if (!acc.kwargsMethods.contains(kw)) acc.kwargsMethods.add(kw);
        for (Map.Entry<String, List<String>> oc : part.onchangeMethods.entrySet())
            acc.onchangeMethods.put(oc.getKey(), oc.getValue());
        for (Map.Entry<String, List<String>> cd : part.computeDepends.entrySet()) {
            List<String> merged = acc.computeDepends.computeIfAbsent(
                    cd.getKey(), k -> new ArrayList<>());
            for (String dep : cd.getValue()) if (!merged.contains(dep)) merged.add(dep);
        }
        for (Map.Entry<String, List<String>> cd : part.contextDepends.entrySet()) {
            List<String> merged = acc.contextDepends.computeIfAbsent(
                    cd.getKey(), k -> new ArrayList<>());
            for (String key : cd.getValue()) if (!merged.contains(key)) merged.add(key);
        }
        Set<String> partLayers = new HashSet<>();
        for (LayerContribution lc : part.methods) {
            partLayers.add(lc.name);
            if (part.privateMethods.contains(lc.name)) {
                if (!acc.privateMethods.contains(lc.name)) acc.privateMethods.add(lc.name);
            } else acc.privateMethods.remove(lc.name);
            if (part.readonlyMethods.contains(lc.name)) {
                if (!acc.readonlyMethods.contains(lc.name)) acc.readonlyMethods.add(lc.name);
            } else acc.readonlyMethods.remove(lc.name);
            if (part.ondeleteMethods.containsKey(lc.name))
                acc.ondeleteMethods.put(lc.name, part.ondeleteMethods.get(lc.name));
            else acc.ondeleteMethods.remove(lc.name);
        }
        for (String method : part.privateMethods)
            if (!partLayers.contains(method) && !acc.privateMethods.contains(method))
                acc.privateMethods.add(method);
        for (String method : part.readonlyMethods)
            if (!partLayers.contains(method) && !acc.readonlyMethods.contains(method))
                acc.readonlyMethods.add(method);
        for (Map.Entry<String, Boolean> guard : part.ondeleteMethods.entrySet())
            if (!partLayers.contains(guard.getKey()))
                acc.ondeleteMethods.put(guard.getKey(), guard.getValue());
    }

    private static void checkConflict(Effective acc, Effective part, String target) {
        checkSingleton(target, "recName", acc.recName, part.recName);
        checkSingleton(target, "order", acc.order, part.order);
        checkSingleton(target, "description", acc.description, part.description);
        checkSingleton(target, "parent_name", acc.parentName, part.parentName);
    }

    private static void checkSingleton(String target, String attr, String existing, String incoming) {
        if (existing != null && incoming != null && !existing.equals(incoming))
            throw new IllegalArgumentException("conflicting " + attr + " on " + target
                    + ": " + existing + " vs " + incoming);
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
        if (e.description != null) m.description = e.description;
        if (e.order != null) m.order = e.order;
        m.parentStore |= e.parentStore;
        if (e.parentName != null) m.parentName = e.parentName;
        m.logAccess |= e.logAccess;
        for (SqlConstraintDef c : e.sqlConstraints) {
            SqlConstraintDef prev = m.sqlConstraints.stream()
                    .filter(x -> x.name().equals(c.name())).findFirst().orElse(null);
            if (prev == null) m.sqlConstraints.add(c);
            else if (!prev.equals(c))
                throw new IllegalArgumentException("duplicate sql constraint " + c.name()
                        + " on " + e.target);
        }
        for (String kw : e.kwargsMethods) if (!m.kwargsMethods.contains(kw)) m.kwargsMethods.add(kw);
        m.onchangeMethods.putAll(e.onchangeMethods);
        for (Map.Entry<String, List<String>> cd : e.computeDepends.entrySet()) {
            List<String> merged = m.computeDepends.computeIfAbsent(
                    cd.getKey(), k -> new ArrayList<>());
            for (String dep : cd.getValue()) if (!merged.contains(dep)) merged.add(dep);
        }
        for (Map.Entry<String, List<String>> cd : e.contextDepends.entrySet()) {
            List<String> merged = m.contextDepends.computeIfAbsent(
                    cd.getKey(), k -> new ArrayList<>());
            for (String key : cd.getValue()) if (!merged.contains(key)) merged.add(key);
        }
        for (Map.Entry<String, String> en : e.annotations.entrySet())
            m.annotations.putIfAbsent(en.getKey(), en.getValue());
        for (ModelDef.AnnotationSource src : e.annotationSources)
            if (!m.annotationSources.contains(src)) m.annotationSources.add(src);
        addAllUnique(m.mods, e.mods);
        addAllUnique(m.inherit, e.inherit);
        for (FieldDef f : e.fields.values()) {
            FieldDef prev = m.fields.get(f.name);
            if (prev != null && prev.type != f.type)
                throw new IllegalArgumentException("conflicting type for " + e.target + "." + f.name);
            m.fields.put(f.name, prev == null ? f : mergeField(prev, f));
        }
        Set<String> layerNames = new HashSet<>();
        for (LayerContribution lc : e.methods) {
            layerNames.add(lc.name);
            m.methods.computeIfAbsent(lc.name, k -> new ArrayList<>())
                    .add(new Model.Layer(lc.module, lc.fn, lc.kind));
            if (e.privateMethods.contains(lc.name)) {
                if (!m.privateMethods.contains(lc.name)) m.privateMethods.add(lc.name);
            } else m.privateMethods.remove(lc.name);
            if (e.readonlyMethods.contains(lc.name)) {
                if (!m.readonlyMethods.contains(lc.name)) m.readonlyMethods.add(lc.name);
            } else m.readonlyMethods.remove(lc.name);
            if (e.ondeleteMethods.containsKey(lc.name))
                m.ondeleteMethods.put(lc.name, e.ondeleteMethods.get(lc.name));
            else m.ondeleteMethods.remove(lc.name);
        }
        for (String method : e.privateMethods)
            if (!layerNames.contains(method) && !m.privateMethods.contains(method))
                m.privateMethods.add(method);
        for (String method : e.readonlyMethods)
            if (!layerNames.contains(method) && !m.readonlyMethods.contains(method))
                m.readonlyMethods.add(method);
        for (Map.Entry<String, Boolean> guard : e.ondeleteMethods.entrySet())
            if (!layerNames.contains(guard.getKey()))
                m.ondeleteMethods.put(guard.getKey(), guard.getValue());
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
        if (next.help != null) b.help(next.help);
        else if (prev.help != null) b.help(prev.help);
        if (prev.index || next.index) b.index(true);
        if (!prev.copy || !next.copy) b.copy(false);
        if (next.domain != null) b.domain(next.domain);
        else if (prev.domain != null) b.domain(prev.domain);
        if (next.context != null) b.context(next.context);
        else if (prev.context != null) b.context(prev.context);
        String related = next.related != null ? next.related : prev.related;
        if (related != null) {
            if ((next.compute != null || next.computeMethod != null)
                    || (prev.compute != null || prev.computeMethod != null))
                throw new IllegalArgumentException("field cannot have both compute and related: " + prev.name);
            b.related(related);
        }
        if (next.defaultMethod != null) b.defaultMethod(next.defaultMethod);
        else if (prev.defaultMethod != null) b.defaultMethod(prev.defaultMethod);
        if (next.inverseMethod != null) b.inverseMethod(next.inverseMethod);
        else if (prev.inverseMethod != null) b.inverseMethod(prev.inverseMethod);
        if (next.searchMethod != null) b.searchMethod(next.searchMethod);
        else if (prev.searchMethod != null) b.searchMethod(prev.searchMethod);
        if (next.digits >= 0) b.digits(next.digits);
        else if (next.precision != null) b.precision(next.precision);
        else {
            if (prev.digits >= 0) b.digits(prev.digits);
            b.precision(prev.precision);
        }
        if (!prev.selection.isEmpty()) b.selection(prev.selection.toArray(String[]::new));
        if (!next.selection.isEmpty()) b.selection(next.selection.toArray(String[]::new));
        b.selectionLabels(prev).selectionLabels(next);
        if (related == null) {
            String computeMethod = next.computeMethod != null ? next.computeMethod : prev.computeMethod;
            boolean computeVoid = next.computeMethod != null ? next.computeVoid : prev.computeVoid;
            String computeExpr = computeMethod == null
                    ? (next.compute != null ? next.compute : prev.compute) : null;
            String[] deps = next.depends.isEmpty() ? prev.depends.toArray(String[]::new)
                    : next.depends.toArray(String[]::new);
            if (computeMethod != null) {
                b.computeMethod(computeMethod, deps);
                if (computeVoid) b.computeVoid(true);
            }
            else if (computeExpr != null || !prev.depends.isEmpty() || !next.depends.isEmpty())
                b.compute(computeExpr, deps);
        }
        return b.build();
    }

    /** Ensures parentStore declarations add/validate parent_path before triggers and validation. */
    private void ensureParentStore(Set<String> affected) {
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            if (!m.parentStore || m.abstractModel) continue;
            if (m.parentName == null || !m.parentName.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid parent_name on " + m.name
                        + ": " + m.parentName);
            FieldDef parentId = m.fields.get(m.parentName);
            if (parentId == null || parentId.type != FieldType.MANY2ONE
                    || !m.name.equals(parentId.comodel) || !parentId.store)
                throw new IllegalArgumentException("parentStore requires a stored self-referential "
                        + m.parentName + " many2one on " + m.name);
            FieldDef path = m.fields.get("parent_path");
            if (path == null) {
                m.fields.put("parent_path", FieldDef.of("parent_path", FieldType.CHAR)
                        .readonly(true).copy(false).build());
            } else if (path.type != FieldType.CHAR || !path.store) {
                throw new IllegalArgumentException("parentStore requires a stored char parent_path on "
                        + m.name);
            }
        }
    }

    /** Applies @depends annotations from compute methods onto composed field metadata. */
    private void resolveComputeDepends(Set<String> affected) {
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            for (Map.Entry<String, List<String>> e : m.computeDepends.entrySet()) {
                boolean used = false;
                for (Map.Entry<String, FieldDef> fe : new ArrayList<>(m.fields.entrySet())) {
                    FieldDef f = fe.getValue();
                    if (f.computeMethod != null && f.computeMethod.equals(e.getKey())) {
                        used = true;
                        m.fields.put(fe.getKey(), f.withDepends(e.getValue()));
                    }
                }
                if (!used)
                    throw new IllegalArgumentException("depends method is not a compute method: "
                            + e.getKey() + " on " + m.name);
            }
        }
    }

    /** Applies @depends_context keys to their non-stored compute methods. */
    private void resolveContextDepends(Set<String> affected) {
        for (Model m : models.values()) {
            if (affected != null && !affected.contains(m.name)) continue;
            for (Map.Entry<String, List<String>> e : m.contextDepends.entrySet()) {
                String method = e.getKey();
                if (!m.methods.containsKey(method))
                    throw new IllegalArgumentException("depends_context method not found: "
                            + method + " on " + m.name);
                if (m.methodKind(method) == MethodKind.MODEL)
                    throw new IllegalArgumentException(
                            "depends_context method must be a public instance method: "
                                    + method + " on " + m.name);
                boolean used = false;
                for (Map.Entry<String, FieldDef> fe : m.fields.entrySet()) {
                    FieldDef f = fe.getValue();
                    if (f.computeMethod == null || !f.computeMethod.equals(method)) continue;
                    used = true;
                    if (f.store)
                        throw new IllegalArgumentException(
                                "depends_context requires a non-stored compute: "
                                        + m.name + "." + fe.getKey());
                }
                if (!used)
                    throw new IllegalArgumentException(
                            "depends_context method is not a compute method: "
                                    + method + " on " + m.name);
            }
        }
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
                    if (f.help != null) fb.help(f.help);
                    if (f.index) fb.index(true);
                    if (!f.copy) fb.copy(false);
                    if (f.domain != null) fb.domain(f.domain);
                    if (f.context != null) fb.context(f.context);
                    if (f.related != null) fb.related(f.related);
                    if (f.defaultMethod != null) fb.defaultMethod(f.defaultMethod);
                    if (f.ondelete != null) fb.ondelete(f.ondelete);
                    if (f.track) fb.track(true);
                    if (f.companyDependent) fb.companyDependent(true);
                    if (f.translate) fb.translate(true);
                    if (f.store != true) fb.store(f.store);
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
                if (!f.isComputed() || f.depends.isEmpty()) continue;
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
                    if (!cf.isComputed()) continue;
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
                if (f.related != null) validateRelated(m, f);
                if (f.defaultMethod != null && !m.methods.containsKey(f.defaultMethod))
                    throw new IllegalArgumentException("default method not found: " + f.defaultMethod
                            + " for field " + m.name + "." + f.name);
                if (f.inverseMethod != null && !m.methods.containsKey(f.inverseMethod))
                    throw new IllegalArgumentException("inverse method not found: " + f.inverseMethod
                            + " for field " + m.name + "." + f.name);
                if (f.searchMethod != null && !m.methods.containsKey(f.searchMethod))
                    throw new IllegalArgumentException("search method not found: " + f.searchMethod
                            + " for field " + m.name + "." + f.name);
            }
            for (Map.Entry<String, List<String>> oc : m.onchangeMethods.entrySet()) {
                if (!m.methods.containsKey(oc.getKey()))
                    throw new IllegalArgumentException("onchange method not found: " + oc.getKey()
                            + " on " + m.name);
                if (m.methodKind(oc.getKey()) == MethodKind.MODEL)
                    throw new IllegalArgumentException(
                            "onchange method must be a public instance method: "
                                    + oc.getKey() + " on " + m.name);
                for (String field : oc.getValue())
                    if (!m.fields.containsKey(field))
                        throw new IllegalArgumentException("unknown onchange field " + field
                                + " for " + m.name + "." + oc.getKey());
            }
            for (String method : m.privateMethods)
                if (!m.methods.containsKey(method))
                    throw new IllegalArgumentException("private method not found: " + method
                            + " on " + m.name);
            for (String method : m.readonlyMethods) {
                if (!m.methods.containsKey(method))
                    throw new IllegalArgumentException("readonly method not found: " + method
                            + " on " + m.name);
                if (java.util.Set.of("create", "write", "unlink", "create_multi", "copy")
                        .contains(method))
                    throw new IllegalArgumentException(
                            "readonly method cannot override a write operation: " + method
                                    + " on " + m.name);
            }
            for (Map.Entry<String, Boolean> guard : m.ondeleteMethods.entrySet()) {
                if (!m.methods.containsKey(guard.getKey()))
                    throw new IllegalArgumentException("ondelete method not found: "
                            + guard.getKey() + " on " + m.name);
                if (m.methodKind(guard.getKey()) == MethodKind.MODEL)
                    throw new IllegalArgumentException(
                            "ondelete guard must be a public instance method: "
                                    + guard.getKey() + " on " + m.name);
            }
            validateOrder(m);
            validateSqlConstraints(m);
        }
    }

    private void validateRelated(Model owner, FieldDef f) {
        if (f.compute != null || f.computeMethod != null)
            throw new IllegalArgumentException("field cannot have both compute and related: "
                    + owner.name + "." + f.name);
        String[] segs = f.related.split("\\.");
        Model cur = owner;
        for (int i = 0; i < segs.length; i++) {
            FieldDef hop = cur.fields.get(segs[i]);
            if (hop == null)
                throw new IllegalArgumentException("unknown related field " + segs[i]
                        + " on " + cur.name + " for " + owner.name + "." + f.name);
            if (relatedCycle(owner.name, f.name, cur.name, segs[i], new HashSet<>()))
                throw new IllegalArgumentException("cyclic related field "
                        + owner.name + "." + f.name);
            if (i < segs.length - 1) {
                if (!hop.type.isRelational() || hop.comodel == null)
                    throw new IllegalArgumentException("related path segment is not relational: "
                            + cur.name + "." + segs[i] + " for " + owner.name + "." + f.name);
                Model next = models.get(hop.comodel);
                if (next == null)
                    throw new IllegalArgumentException("unknown related comodel " + hop.comodel
                            + " for " + owner.name + "." + f.name);
                cur = next;
            }
        }
    }

    private boolean relatedCycle(String startModel, String startField,
                                 String modelName, String fieldName, Set<String> seen) {
        if (modelName.equals(startModel) && fieldName.equals(startField)) return true;
        if (!seen.add(modelName + "." + fieldName)) return false;
        Model m = models.get(modelName);
        FieldDef f = m == null ? null : m.fields.get(fieldName);
        if (f == null || f.related == null) return false;
        String[] segs = f.related.split("\\.");
        String curModel = modelName;
        for (int i = 0; i < segs.length; i++) {
            Model cm = models.get(curModel);
            FieldDef hop = cm == null ? null : cm.fields.get(segs[i]);
            if (hop == null) return false;
            if (relatedCycle(startModel, startField, curModel, segs[i], seen)) return true;
            if (i < segs.length - 1) curModel = hop.comodel;
        }
        return false;
    }

    private void validateOrder(Model m) {
        if (m.order == null || m.order.isBlank()) return;
        for (String part : m.order.split(",")) {
            String[] words = part.trim().split("\\s+");
            if (words.length == 0 || words[0].isEmpty())
                throw new IllegalArgumentException("invalid order clause on " + m.name + ": " + m.order);
            if (words.length > 2 || (words.length == 2
                    && !"asc".equalsIgnoreCase(words[1]) && !"desc".equalsIgnoreCase(words[1])))
                throw new IllegalArgumentException("invalid order clause on " + m.name + ": " + m.order);
            validateOrderPath(m, words[0].toLowerCase(java.util.Locale.ROOT), m.order);
        }
    }

    private void validateOrderPath(Model owner, String path, String order) {
        String[] segs = path.split("\\.");
        Model cur = owner;
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i];
            if (i == 0 && "id".equals(seg) && segs.length == 1) return;
            FieldDef f = cur.fields.get(seg);
            if (f == null)
                throw new IllegalArgumentException("unknown order field " + seg + " on " + cur.name
                        + " in order " + order);
            if (!f.store)
                throw new IllegalArgumentException("order field is not stored: " + cur.name + "." + seg);
            if (i < segs.length - 1) {
                if (!f.type.isRelational() || f.comodel == null)
                    throw new IllegalArgumentException("order path is not relational: " + cur.name + "." + seg);
                Model next = models.get(f.comodel);
                if (next == null)
                    throw new IllegalArgumentException("unknown order comodel " + f.comodel);
                cur = next;
            }
        }
    }

    private void validateSqlConstraints(Model m) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (SqlConstraintDef c : m.sqlConstraints) {
            if (!c.name().matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid sql constraint name: " + c.name()
                        + " on " + m.name);
            if (!names.add(c.name()))
                throw new IllegalArgumentException("duplicate sql constraint " + c.name()
                        + " on " + m.name);
            java.util.Set<String> fields = new java.util.HashSet<>();
            for (String field : c.fields()) {
                if (!fields.add(field))
                    throw new IllegalArgumentException("duplicate sql constraint field " + field
                            + " on " + m.name + "." + c.name());
                FieldDef f = m.fields.get(field);
                if (f == null)
                    throw new IllegalArgumentException("unknown sql constraint field " + field
                            + " on " + m.name);
                if (!f.store || !scalarComparable(f.type))
                    throw new IllegalArgumentException("sql constraint field must be a stored scalar: "
                            + m.name + "." + field);
            }
        }
    }

    private static boolean scalarComparable(FieldType type) {
        return switch (type) {
            case CHAR, TEXT, HTML, INTEGER, FLOAT, MONETARY, BOOLEAN, DATE, DATETIME,
                    SELECTION, REFERENCE, MANY2ONE -> true;
            default -> false;
        };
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
