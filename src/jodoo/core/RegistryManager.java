package jodoo.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Online model evolution. Each change composes a new immutable Registry
 * generation and publishes it atomically; Env instances created before the
 * switch continue on their pinned generation.
 */
public final class RegistryManager {
    private static final Pattern MODEL_NAME =
            Pattern.compile("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*");

    private final List<ModelDef> defs;
    private final AtomicReference<Registry> current;

    public RegistryManager(List<ModelDef> base) {
        this.defs = new ArrayList<>(base);
        this.current = new AtomicReference<>(Registry.compose(1L, defs));
    }

    public Registry current() { return current.get(); }
    public long generation() { return current.get().generation; }

    private synchronized Registry publish(ModelDef delta) {
        List<ModelDef> candidate = new ArrayList<>(defs);
        candidate.add(delta);
        Registry next = Registry.compose(current.get().generation + 1, candidate);
        defs.clear();
        defs.addAll(candidate);
        current.set(next);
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
        FieldDef f = FieldDef.of(field, prev.type).compute(expr, depends).build();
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
}
