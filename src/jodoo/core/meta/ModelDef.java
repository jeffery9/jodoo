package jodoo.core.meta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One module's declarative contribution to a model, mirroring Odoo's
 * _name / _inherit / _inherits semantics:
 * <ul>
 *   <li>extension: name is empty or appears in inherit -> extend the target in place;
 *       additional inherit entries are mixins merged into the target</li>
 *   <li>prototype: name is new and inherit lists parents -> compose a new model</li>
 *   <li>mixin: abstractModel is true -> AbstractModel, no table/records, contributes
 *       fields/methods/constraints to inheriting concrete models</li>
 *   <li>delegation: delegates maps a parent model to a local many2one link (_inherits)</li>
 * </ul>
 */
public final class ModelDef {
    public final String module;
    public final String name;   // "" = pure extension of inherit[0]
    public final List<String> inherit;
    public final String recName;       // Odoo _rec_name for name_get / name_search
    public final List<String> recNamesSearch; // Odoo _rec_names_search additional search fields
    public final boolean abstractModel; // Odoo AbstractModel / mixin
    public final boolean transientModel; // Odoo TransientModel (_transient)
    /** Append-only model: records cannot be modified or deleted through Env. */
    public final boolean immutable;
    public final int transientMaxHours; // Odoo _transient_max_hours (0 = no age limit)
    public final int transientMaxCount; // Odoo _transient_max_count (0 = no count limit)
    public final Map<String, String> delegates;
    public final List<FieldDef> fields;
    public final Map<String, Method> methods;
    public final Map<String, MethodKind> methodKinds;
    public final List<Constraint> constraints;

    private ModelDef(Builder b) {
        this.module = b.module;
        this.name = b.name;
        this.inherit = List.copyOf(b.inherit);
        this.recName = b.recName;
        this.recNamesSearch = List.copyOf(b.recNamesSearch);
        this.abstractModel = b.abstractModel;
        this.transientModel = b.transientModel;
        this.immutable = b.immutable;
        this.transientMaxHours = b.transientMaxHours;
        this.transientMaxCount = b.transientMaxCount;
        this.delegates = Map.copyOf(b.delegates);
        this.fields = List.copyOf(b.fields);
        this.methods = Map.copyOf(b.methods);
        this.methodKinds = Map.copyOf(b.methodKinds);
        this.constraints = List.copyOf(b.constraints);
    }

    public static Builder define(String name) { return new Builder("base", name); }
    public static Builder define(String module, String name) { return new Builder(module, name); }
    public static Builder extend(String target) { return new Builder("base", "").inherit(target); }
    /** Attributes a pure extension to a specific module (used by addon code layers). */
    public static Builder extendFor(String module, String target) {
        return new Builder(module, "").inherit(target);
    }
    /** Declares an Odoo AbstractModel (mixin) that cannot hold records. */
    public static Builder mixin(String name) { return mixin("base", name); }
    public static Builder mixin(String module, String name) {
        return new Builder(module, name).abstractModel(true);
    }
    /** Extends an existing model in place and mixes in the listed abstract models. */
    public static Builder extend(String target, String... mixins) {
        return new Builder("base", "").inherit(target).inherit(mixins);
    }

    /** Prototype inheritance: define a new model inheriting fields/methods from parents. */
    public static Builder inherit(String module, String name, String... parents) {
        return new Builder(module, name).inherit(parents);
    }

    /** True when this contribution extends an existing model rather than defining a new one. */
    public boolean isExtension() {
        return name.isEmpty() || inherit.isEmpty() || inherit.contains(name);
    }

    public String target() {
        return name.isEmpty() ? inherit.get(0) : name;
    }

    /** Returns a mutable builder preloaded with this declaration (for meta-model edits). */
    public Builder rebuild() {
        Builder b = new Builder(module, name);
        b.inherit.addAll(inherit);
        b.recName = recName;
        b.recNamesSearch.addAll(recNamesSearch);
        b.abstractModel = abstractModel;
        b.transientModel = transientModel;
        b.immutable = immutable;
        b.transientMaxHours = transientMaxHours;
        b.transientMaxCount = transientMaxCount;
        b.delegates.putAll(delegates);
        b.fields.addAll(fields);
        b.methods.putAll(methods);
        b.methodKinds.putAll(methodKinds);
        b.constraints.addAll(constraints);
        return b;
    }

    /** Returns a copy attributed to another module (used by module registration). */
    public ModelDef withModule(String module) {
        Builder b = new Builder(module, name);
        b.inherit.addAll(inherit);
        b.recName = recName;
        b.recNamesSearch.addAll(recNamesSearch);
        b.abstractModel = abstractModel;
        b.transientModel = transientModel;
        b.immutable = immutable;
        b.transientMaxHours = transientMaxHours;
        b.transientMaxCount = transientMaxCount;
        b.delegates.putAll(delegates);
        b.fields.addAll(fields);
        b.methods.putAll(methods);
        b.methodKinds.putAll(methodKinds);
        b.constraints.addAll(constraints);
        return b.build();
    }

    public static final class Builder {
        private final String module;
        private final String name;
        private final List<String> inherit = new ArrayList<>();
        private String recName;
        private final List<String> recNamesSearch = new ArrayList<>();
        private boolean abstractModel;
        private boolean transientModel;
        private boolean immutable;
        private int transientMaxHours;
        private int transientMaxCount;
        private final Map<String, String> delegates = new LinkedHashMap<>();
        private final List<FieldDef> fields = new ArrayList<>();
        private final Map<String, Method> methods = new LinkedHashMap<>();
        private final Map<String, MethodKind> methodKinds = new LinkedHashMap<>();
        private final List<Constraint> constraints = new ArrayList<>();

        private Builder(String module, String name) {
            this.module = module;
            this.name = name;
        }
        public Builder inherit(String... names) { inherit.addAll(List.of(names)); return this; }
        public Builder abstractModel(boolean v) { abstractModel = v; return this; }
        public Builder mixin() { return abstractModel(true); }
        /** Marks an append-only model whose records cannot be written or unlinked. */
        public Builder immutable(boolean v) { immutable = v; return this; }
        /** Declares an Odoo TransientModel (_transient) with optional expiration limits. */
        public Builder transientModel(boolean v) { transientModel = v; return this; }
        public Builder transientMaxHours(int v) {
            if (v < 0) throw new IllegalArgumentException("transientMaxHours must be >= 0");
            transientMaxHours = v;
            transientModel = true;
            return this;
        }
        public Builder transientMaxCount(int v) {
            if (v < 0) throw new IllegalArgumentException("transientMaxCount must be >= 0");
            transientMaxCount = v;
            transientModel = true;
            return this;
        }
        public Builder recName(String v) { recName = v; return this; }
        public Builder recNamesSearch(String... v) {
            recNamesSearch.clear();
            recNamesSearch.addAll(List.of(v));
            return this;
        }
        public Builder delegate(String model, String m2oField) { delegates.put(model, m2oField); return this; }
        /** Odoo _inherits spelling; alias of delegate(model, m2oField). */
        public Builder inherits(String model, String m2oField) { return delegate(model, m2oField); }
        public Builder field(FieldDef f) { fields.add(f); return this; }
        public Builder method(String name, Method fn) { return method(name, fn, MethodKind.UNDECLARED); }
        /** Declares a method layer with an explicit model-level or record-level kind. */
        public Builder method(String name, Method fn, MethodKind kind) {
            if (kind == null) throw new IllegalArgumentException("method kind is required: " + name);
            methods.put(name, fn);
            methodKinds.put(name, kind);
            return this;
        }
        public Builder constraint(List<String> fields, String method) {
            constraints.add(new Constraint(fields, method));
            return this;
        }
        public Builder clearFields() { fields.clear(); return this; }
        public Builder clearConstraints() { constraints.clear(); return this; }
        public Builder clearInherit() { inherit.clear(); return this; }
        public int fieldCount() { return fields.size(); }
        public int methodCount() { return methods.size(); }
        public int constraintCount() { return constraints.size(); }
        public boolean isEmpty() {
            return fields.isEmpty() && methods.isEmpty() && constraints.isEmpty()
                    && delegates.isEmpty() && inherit.isEmpty()
                    && recName == null && recNamesSearch.isEmpty() && !abstractModel
                    && !transientModel && transientMaxHours == 0 && transientMaxCount == 0;
        }

        public ModelDef build() {
            if (name.isEmpty() && inherit.isEmpty())
                throw new IllegalArgumentException("pure extension requires inherit");
            return new ModelDef(this);
        }
    }
}
