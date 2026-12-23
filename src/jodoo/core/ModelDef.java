package jodoo.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One module's declarative contribution to a model. */
public final class ModelDef {
    public final String module;
    public final String name;   // "" = pure extension of inherit[0]
    public final List<String> inherit;
    public final Map<String, String> delegates;
    public final List<FieldDef> fields;
    public final Map<String, Method> methods;
    public final List<Constraint> constraints;

    private ModelDef(Builder b) {
        this.module = b.module;
        this.name = b.name;
        this.inherit = List.copyOf(b.inherit);
        this.delegates = Map.copyOf(b.delegates);
        this.fields = List.copyOf(b.fields);
        this.methods = Map.copyOf(b.methods);
        this.constraints = List.copyOf(b.constraints);
    }

    public static Builder define(String name) { return new Builder("base", name); }
    public static Builder define(String module, String name) { return new Builder(module, name); }
    public static Builder extend(String target) { return new Builder("base", "").inherit(target); }

    public String target() {
        return name.isEmpty() ? inherit.get(0) : name;
    }

    public static final class Builder {
        private final String module;
        private final String name;
        private final List<String> inherit = new ArrayList<>();
        private final Map<String, String> delegates = new LinkedHashMap<>();
        private final List<FieldDef> fields = new ArrayList<>();
        private final Map<String, Method> methods = new LinkedHashMap<>();
        private final List<Constraint> constraints = new ArrayList<>();

        private Builder(String module, String name) {
            this.module = module;
            this.name = name;
        }
        public Builder inherit(String... names) { inherit.addAll(List.of(names)); return this; }
        public Builder delegate(String model, String m2oField) { delegates.put(model, m2oField); return this; }
        public Builder field(FieldDef f) { fields.add(f); return this; }
        public Builder method(String name, Method fn) { methods.put(name, fn); return this; }
        public Builder constraint(List<String> fields, String method) {
            constraints.add(new Constraint(fields, method));
            return this;
        }
        public ModelDef build() {
            if (name.isEmpty() && inherit.isEmpty())
                throw new IllegalArgumentException("pure extension requires inherit");
            return new ModelDef(this);
        }
    }
}
