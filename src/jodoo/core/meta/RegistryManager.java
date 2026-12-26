package jodoo.core.meta;

import jodoo.core.meta.BootstrapLedger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Online model evolution. Each change composes a new immutable Registry
 * generation and publishes it atomically; Env instances created before the
 * switch continue on their pinned generation.
 */
public final class RegistryManager {
    private static final Pattern MODEL_NAME =
            Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*");

    private final List<ModelDef> baseDefs;
    private List<ModelDef> dynamicDefs = new ArrayList<>();
    private List<ModelDef> moduleDefs = new ArrayList<>();
    private Map<String, ? extends ServerActionHandler> moduleHandlers = Map.of();
    private AiContributions moduleAi = AiContributions.EMPTY;
    private final AtomicReference<Registry> current;
    private final List<Consumer<Registry>> generationListeners = new CopyOnWriteArrayList<>();
    private final BootstrapLedger bootstrapLedger = new BootstrapLedger();
    private AutomationHook automationHook;
    private TrackHook trackHook;
    private BusNotificationHook busHook;

    public RegistryManager(List<ModelDef> base) {
        this.baseDefs = List.copyOf(base);
        this.current = new AtomicReference<>(compose(1L, allDefs(moduleDefs, dynamicDefs), Map.of()));
    }

    /** Installs the ORM automation hook on this manager and all future generations. */
    public RegistryManager automationHook(AutomationHook hook) {
        automationHook = hook;
        current.get().automationHook = hook;
        return this;
    }

    /** Installs the ORM tracked-diff hook on this manager and all future generations. */
    public RegistryManager trackHook(TrackHook hook) {
        trackHook = hook;
        current.get().trackHook = hook;
        return this;
    }

    /** Installs the realtime bus notification hook on this manager and all future generations. */
    public RegistryManager busHook(BusNotificationHook hook) {
        busHook = hook;
        current.get().busHook = hook;
        return this;
    }

    private Registry compose(long generation, List<ModelDef> defs) {
        return compose(generation, defs, Map.of());
    }

    private Registry compose(long generation, List<ModelDef> defs,
                             Map<String, ? extends ServerActionHandler> handlers) {
        return compose(generation, defs, handlers, null);
    }

    private Registry compose(long generation, List<ModelDef> defs,
                             Map<String, ? extends ServerActionHandler> handlers,
                             java.util.Set<String> affected) {
        Registry prev = current == null ? null : current.get();
        Registry next = prev != null && affected != null
                && affected.size() <= Math.max(8, prev.models.size() * 2 / 3)
                ? Registry.composeIncremental(prev, generation, defs, handlers, moduleAi, affected)
                : Registry.compose(generation, defs, handlers, moduleAi);
        next.automationHook = automationHook;
        next.trackHook = trackHook;
        next.busHook = busHook;
        return next;
    }

    /** Per-store ledger of generations already settled by {@code Env.bootstrap}. */
    public BootstrapLedger bootstrapLedger() { return bootstrapLedger; }

    /**
     * Registers a listener invoked after every local generation publication.
     * Listeners must not publish new generations on this manager (use
     * {@link #applySynced} for remote synchronization instead).
     */
    public RegistryManager onGeneration(Consumer<Registry> listener) {
        if (listener == null) throw new IllegalArgumentException("listener is required");
        generationListeners.add(listener);
        return this;
    }

    private void notifyGeneration(Registry next) {
        for (Consumer<Registry> listener : generationListeners) listener.accept(next);
    }

    /**
     * Applies a remote declarative snapshot at an exact generation without firing
     * local generation listeners (used by cross-worker registry synchronization).
     * A stale remote generation is ignored so local generation never moves backwards.
     */
    public synchronized Registry applySynced(long generation, List<ModelDef> declarativeDefs) {
        if (generation < current.get().generation) return current.get();
        List<ModelDef> candidate = List.copyOf(declarativeDefs);
        Registry next = compose(generation, allDefs(candidate, List.of()), moduleHandlers);
        moduleDefs = candidate;
        dynamicDefs.clear();
        current.set(next);
        return next;
    }

    public Registry current() { return current.get(); }
    public long generation() { return current.get().generation; }

    /**
     * True only for the live generation. Older generations remain immutable and
     * usable by pinned {@code Env} instances until they finish, then become
     * collectable (the bootstrap ledger holds them weakly).
     */
    public boolean isCurrent(Registry reg) { return reg != null && reg == current.get(); }

    /** Guards operations that must publish against, or observe, the live generation only. */
    public void requireCurrent(Registry reg) {
        if (!isCurrent(reg))
            throw new IllegalStateException("stale registry generation "
                    + (reg == null ? "null" : reg.generation)
                    + "; current is " + current.get().generation);
    }
    public List<ModelDef> baseDefs() { return baseDefs; }
    /** Serializable declarations (module + dynamic deltas) mirrored by the meta-model. */
    public List<ModelDef> declarativeDefs() {
        List<ModelDef> out = new ArrayList<>(moduleDefs);
        out.addAll(dynamicDefs);
        return out;
    }

    /** Composes defs in Odoo load order: base -> installed modules -> dynamic deltas. */
    private List<ModelDef> allDefs(List<ModelDef> modules, List<ModelDef> dynamic) {
        List<ModelDef> out = new ArrayList<>(baseDefs);
        out.addAll(modules);
        out.addAll(dynamic);
        return out;
    }

    /** Atomically publishes the complete set of installed module contributions in one generation. */
    public synchronized Registry setModuleDefs(List<ModelDef> nextModuleDefs) {
        return setModuleDefs(nextModuleDefs, moduleHandlers, moduleAi);
    }

    /** Atomically publishes module model contributions and compiled server action handlers. */
    public synchronized Registry setModuleDefs(List<ModelDef> nextModuleDefs,
                                               Map<String, ? extends ServerActionHandler> handlers) {
        return setModuleDefs(nextModuleDefs, handlers, moduleAi);
    }

    /** Atomically publishes module contributions and their generation-scoped AI SPI table. */
    public synchronized Registry setModuleDefs(List<ModelDef> nextModuleDefs,
                                               Map<String, ? extends ServerActionHandler> handlers,
                                               AiContributions ai) {
        List<ModelDef> candidate = List.copyOf(nextModuleDefs);
        Map<String, ServerActionHandler> nextHandlers = Map.copyOf(handlers);
        AiContributions nextAi = ai == null ? AiContributions.EMPTY : ai;
        AiContributions savedAi = moduleAi;
        moduleAi = nextAi;
        Registry next;
        try {
            next = compose(current.get().generation + 1,
                    allDefs(candidate, dynamicDefs), nextHandlers);
        } catch (RuntimeException e) {
            moduleAi = savedAi;
            throw e;
        }
        moduleDefs = candidate;
        moduleHandlers = nextHandlers;
        current.set(next);
        notifyGeneration(next);
        return next;
    }

    /** Publishes a new generation with a replaced compiled server action handler table. */
    public synchronized Registry setServerActionHandlers(Map<String, ? extends ServerActionHandler> handlers) {
        Map<String, ServerActionHandler> nextHandlers = Map.copyOf(handlers);
        Registry next = compose(current.get().generation + 1,
                allDefs(moduleDefs, dynamicDefs), nextHandlers);
        moduleHandlers = nextHandlers;
        current.set(next);
        notifyGeneration(next);
        return next;
    }

    /** Restores a previous generation and its module contributions after a failed operation. */
    public synchronized Registry rollback(Registry previous, List<ModelDef> previousModuleDefs) {
        moduleDefs = List.copyOf(previousModuleDefs);
        moduleHandlers = previous.serverActions;
        moduleAi = previous.ai;
        current.set(previous);
        notifyGeneration(previous);
        return previous;
    }

    /**
     * Merges two adjacent pure-extension deltas when doing so preserves exact
     * composition semantics: no method layers, no delegates, no overlapping field
     * names (which would require per-attribute mergeField), and identical inherit.
     */
    private static ModelDef mergeExtension(ModelDef prev, ModelDef delta) {
        if (!prev.module.equals(delta.module)) return null;
        if (!prev.name.isEmpty() || !delta.name.isEmpty()) return null;
        if (!prev.inherit.equals(delta.inherit)) return null;
        if (prev.abstractModel || delta.abstractModel) return null;
        if (!prev.methods.isEmpty() || !delta.methods.isEmpty()) return null;
        if (!prev.delegates.isEmpty() || !delta.delegates.isEmpty()) return null;
        if (!prev.recNamesSearch.isEmpty() || !delta.recNamesSearch.isEmpty()) return null;
        if (prev.recName != null && delta.recName != null && !prev.recName.equals(delta.recName))
            return null;
        java.util.Set<String> names = new java.util.HashSet<>();
        for (FieldDef f : prev.fields) names.add(f.name);
        for (FieldDef f : delta.fields) if (!names.add(f.name)) return null;
        ModelDef.Builder b = ModelDef.extendFor(prev.module, prev.target())
                .inherit(prev.inherit.subList(1, prev.inherit.size()).toArray(String[]::new))
                .recName(delta.recName != null ? delta.recName : prev.recName);
        for (FieldDef f : prev.fields) b.field(f);
        for (FieldDef f : delta.fields) b.field(f);
        for (Constraint c : prev.constraints) b.constraint(c.fields(), c.method());
        for (Constraint c : delta.constraints) b.constraint(c.fields(), c.method());
        return b.build();
    }

    private synchronized Registry publish(ModelDef delta) {
        List<ModelDef> candidate = new ArrayList<>(dynamicDefs);
        if (!candidate.isEmpty()) {
            ModelDef merged = mergeExtension(candidate.get(candidate.size() - 1), delta);
            if (merged != null) candidate.set(candidate.size() - 1, merged);
            else candidate.add(delta);
        } else {
            candidate.add(delta);
        }
        Registry next = compose(current.get().generation + 1,
                allDefs(moduleDefs, candidate), Map.of(),
                Registry.affectedClosure(current.get(), List.of(candidate.get(candidate.size() - 1))));
        dynamicDefs.clear();
        dynamicDefs.addAll(candidate);
        current.set(next);
        notifyGeneration(next);
        return next;
    }

    private void requireAbsentModel(String name) {
        if (name == null || !MODEL_NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid model name: " + name);
        if (current().models.containsKey(name))
            throw new IllegalArgumentException("model already exists: " + name);
    }

    private void requireModel(String model) {
        if (current().model(model) == null)
            throw new IllegalArgumentException("unknown model " + model);
    }

    /** Creates a brand-new model at runtime; duplicate or malformed names are rejected. */
    public synchronized Registry addModel(ModelDef def) {
        requireAbsentModel(def.target());
        return publish(def);
    }

    /** Creates a model from a name and a list of fields in one generation. */
    public synchronized Registry addModel(String name, List<FieldDef> fields) {
        requireAbsentModel(name);
        ModelDef.Builder b = ModelDef.define("dyn", name);
        for (FieldDef f : fields) b.field(f);
        return publish(b.build());
    }

    /** Creates an abstract mixin (Odoo AbstractModel) at runtime. */
    public synchronized Registry addMixin(String name, List<FieldDef> fields) {
        requireAbsentModel(name);
        ModelDef.Builder b = ModelDef.mixin("dyn", name);
        for (FieldDef f : fields) b.field(f);
        return publish(b.build());
    }

    /** Adds one field to an existing model. */
    public Registry addField(String model, FieldDef field) {
        return addFields(model, List.of(field));
    }

    /** Adds several fields to an existing model in a single atomic generation. */
    public synchronized Registry addFields(String model, List<FieldDef> fields) {
        requireModel(model);
        if (fields == null || fields.isEmpty()) return current();
        ModelDef.Builder b = ModelDef.define("dyn", "").inherit(model);
        for (FieldDef f : fields) b.field(f);
        return publish(b.build());
    }

    public synchronized Registry setCompute(String model, String field, String expr, String... depends) {
        requireModel(model);
        FieldDef prev = current().model(model).fields.get(field);
        if (prev == null) throw new IllegalArgumentException("unknown field " + model + "." + field);
        FieldDef f = FieldDef.of(field, prev.type).compute(expr, depends)
                .store(prev.store).build();
        return publish(ModelDef.define("dyn", "").inherit(model).field(f).build());
    }

    public synchronized Registry addMethod(String model, String name, Method fn) {
        requireModel(model);
        return publish(ModelDef.define("dyn", "").inherit(model).method(name, fn).build());
    }

    public synchronized Registry addConstraint(String model, List<String> fields, String method) {
        requireModel(model);
        return publish(ModelDef.define("dyn", "").inherit(model)
                .constraint(fields, method).build());
    }

    /** Adds an _inherits delegation link to an existing model in one atomic generation. */
    public synchronized Registry addInherits(String model, String delegate, String m2oField) {
        requireModel(model);
        return publish(ModelDef.define("dyn", "").inherit(model)
                .inherits(delegate, m2oField).build());
    }

    /** Mixes one or more abstract models into an existing concrete model in one generation. */
    public synchronized Registry applyMixin(String model, String... mixins) {
        requireModel(model);
        if (mixins == null || mixins.length == 0) return current();
        for (String mixin : mixins) {
            Model target = current().model(mixin);
            if (target == null || !target.abstractModel)
                throw new IllegalArgumentException("unknown mixin " + mixin);
        }
        return publish(ModelDef.define("dyn", "").inherit(model).inherit(mixins).build());
    }

    /** Atomically publishes a complete declaration (extension, prototype, mixin or delegation). */
    public synchronized Registry addDeclaration(ModelDef def) {
        List<ModelDef> candidate = new ArrayList<>(dynamicDefs);
        candidate.add(def);
        Registry next = compose(current.get().generation + 1,
                allDefs(moduleDefs, candidate), Map.of(),
                Registry.affectedClosure(current.get(), List.of(candidate.get(candidate.size() - 1))));
        dynamicDefs = candidate;
        current.set(next);
        notifyGeneration(next);
        return next;
    }

    /** Atomically replaces all module/dynamic declarations in one generation. */
    public synchronized Registry replaceDeclarativeDefs(List<ModelDef> nextDeclarative) {
        List<ModelDef> candidate = List.copyOf(nextDeclarative);
        Registry next = compose(current.get().generation + 1,
                allDefs(candidate, List.of()), moduleHandlers);
        moduleDefs = candidate;
        dynamicDefs.clear();
        current.set(next);
        notifyGeneration(next);
        return next;
    }

    /** Restores a previous generation and its exact declaration set after a failed operation. */
    public synchronized Registry rollbackTo(Registry previous) {
        List<ModelDef> defs = previous.defs();
        int base = Math.min(baseDefs.size(), defs.size());
        moduleDefs = new ArrayList<>(defs.subList(base, defs.size()));
        moduleAi = previous.ai;
        dynamicDefs.clear();
        current.set(previous);
        notifyGeneration(previous);
        return previous;
    }
}
