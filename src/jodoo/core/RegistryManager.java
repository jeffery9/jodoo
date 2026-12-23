package jodoo.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Online model evolution. Each change composes a new immutable Registry
 * generation and publishes it atomically; Env instances created before the
 * switch continue on their pinned generation.
 */
public final class RegistryManager {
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

    public synchronized Registry addModel(ModelDef def) { return publish(def); }

    public Registry addField(String model, FieldDef field) {
        return publish(ModelDef.define("dyn", "").inherit(model).field(field).build());
    }

    public Registry setCompute(String model, String field, String expr, String... depends) {
        FieldDef prev = current().model(model).fields.get(field);
        if (prev == null) throw new IllegalArgumentException("unknown field " + model + "." + field);
        FieldDef f = FieldDef.of(field, prev.type).compute(expr, depends).build();
        return publish(ModelDef.define("dyn", "").inherit(model).field(f).build());
    }

    public Registry addMethod(String model, String name, Method fn) {
        return publish(ModelDef.define("dyn", "").inherit(model).method(name, fn).build());
    }

    public Registry addConstraint(String model, List<String> fields, String method) {
        return publish(ModelDef.define("dyn", "").inherit(model)
                .constraint(fields, method).build());
    }
}
