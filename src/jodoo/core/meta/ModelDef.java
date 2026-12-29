package jodoo.core.meta;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    /** Declaration metadata (e.g. Java annotation origin/class) for introspection. */
    public final Map<String, String> annotations;
    /** Every declaration source contributing to this model (one entry per model class). */
    public final List<AnnotationSource> annotationSources;
    /** Optional Odoo _description metadata. */
    public final String description;
    /** Optional Odoo _order default ordering expression. */
    public final String order;
    /** Odoo _parent_store flag: parent_path is maintained for parent_id hierarchies. */
    public final boolean parentStore;
    /** Odoo _parent_name field name (defaults to parent_id). */
    public final String parentName;
    /** True when _parent_name was declared explicitly rather than defaulted. */
    public final boolean parentNameDeclared;
    /** Odoo _log_access flag metadata (stamping is opt-in in a later phase). */
    public final boolean logAccess;
    /** Declarative model-level unique constraints. */
    public final List<SqlConstraintDef> sqlConstraints;
    /** Methods whose trailing parameter is annotated with @Kwargs. */
    public final List<String> kwargsMethods;
    /** Onchange method name to ordered trigger fields declared with @Onchange. */
    public final Map<String, List<String>> onchangeMethods;
    /** Compute method name to ordered dependency paths declared with @depends. */
    public final Map<String, List<String>> computeDepends;
    /** Compute method name to ordered context keys declared with @depends_context. */
    public final Map<String, List<String>> contextDepends;
    /** Methods marked with @Private (rejected at the RPC boundary). */
    public final List<String> privateMethods;
    /** Methods marked with @Readonly (RPC calls run in a read-only environment). */
    public final List<String> readonlyMethods;
    /** Unlink guard methods declared with @ondelete, mapped to their at_uninstall flag. */
    public final Map<String, Boolean> ondeleteMethods;

    /** One Java/declarative declaration source: annotation origin, class and module. */
    public record AnnotationSource(String annotation, String javaClass, String module) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("annotation", annotation);
            out.put("java_class", javaClass);
            out.put("module", module);
            return out;
        }
    }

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
        this.annotations = Map.copyOf(b.annotations);
        this.annotationSources = List.copyOf(b.annotationSources);
        this.description = b.description;
        this.order = b.order;
        this.parentStore = b.parentStore;
        this.parentName = b.parentName;
        this.parentNameDeclared = b.parentNameDeclared;
        this.logAccess = b.logAccess;
        this.sqlConstraints = List.copyOf(b.sqlConstraints);
        this.kwargsMethods = List.copyOf(b.kwargsMethods);
        Map<String, List<String>> onchange = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : b.onchangeMethods.entrySet())
            onchange.put(e.getKey(), List.copyOf(e.getValue()));
        this.onchangeMethods = java.util.Collections.unmodifiableMap(onchange);
        Map<String, List<String>> dependsMap = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : b.computeDepends.entrySet())
            dependsMap.put(e.getKey(), List.copyOf(e.getValue()));
        this.computeDepends = java.util.Collections.unmodifiableMap(dependsMap);
        Map<String, List<String>> contextMap = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : b.contextDepends.entrySet())
            contextMap.put(e.getKey(), List.copyOf(e.getValue()));
        this.contextDepends = java.util.Collections.unmodifiableMap(contextMap);
        this.privateMethods = List.copyOf(b.privateMethods);
        this.readonlyMethods = List.copyOf(b.readonlyMethods);
        this.ondeleteMethods = java.util.Collections.unmodifiableMap(
                new LinkedHashMap<>(b.ondeleteMethods));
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
        b.annotations.putAll(annotations);
        b.annotationSources.addAll(annotationSources);
        b.description = description;
        b.order = order;
        b.parentStore = parentStore;
        b.parentName = parentName;
        b.parentNameDeclared = parentNameDeclared;
        b.logAccess = logAccess;
        b.sqlConstraints.addAll(sqlConstraints);
        b.kwargsMethods.addAll(kwargsMethods);
        b.onchangeMethods.putAll(onchangeMethods);
        for (Map.Entry<String, List<String>> cd : computeDepends.entrySet())
            b.computeDepends.put(cd.getKey(), cd.getValue());
        for (Map.Entry<String, List<String>> cd : contextDepends.entrySet())
            b.contextDepends.put(cd.getKey(), cd.getValue());
        b.privateMethods.addAll(privateMethods);
        b.readonlyMethods.addAll(readonlyMethods);
        b.ondeleteMethods.putAll(ondeleteMethods);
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
        b.annotations.putAll(annotations);
        b.annotationSources.addAll(annotationSources);
        b.description = description;
        b.order = order;
        b.parentStore = parentStore;
        b.parentName = parentName;
        b.parentNameDeclared = parentNameDeclared;
        b.logAccess = logAccess;
        b.sqlConstraints.addAll(sqlConstraints);
        b.kwargsMethods.addAll(kwargsMethods);
        b.onchangeMethods.putAll(onchangeMethods);
        for (Map.Entry<String, List<String>> cd : computeDepends.entrySet())
            b.computeDepends.put(cd.getKey(), cd.getValue());
        for (Map.Entry<String, List<String>> cd : contextDepends.entrySet())
            b.contextDepends.put(cd.getKey(), cd.getValue());
        b.privateMethods.addAll(privateMethods);
        b.readonlyMethods.addAll(readonlyMethods);
        b.ondeleteMethods.putAll(ondeleteMethods);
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
        private final Map<String, String> annotations = new LinkedHashMap<>();
        private final List<AnnotationSource> annotationSources = new ArrayList<>();
        private String description;
        private String order;
        private boolean parentStore;
        private String parentName = "parent_id";
        private boolean parentNameDeclared;
        private boolean logAccess;
        private final List<SqlConstraintDef> sqlConstraints = new ArrayList<>();
        private final List<String> kwargsMethods = new ArrayList<>();
        private final Map<String, List<String>> onchangeMethods = new LinkedHashMap<>();
        private final Map<String, List<String>> computeDepends = new LinkedHashMap<>();
        private final Map<String, List<String>> contextDepends = new LinkedHashMap<>();
        private final List<String> privateMethods = new ArrayList<>();
        private final List<String> readonlyMethods = new ArrayList<>();
        private final Map<String, Boolean> ondeleteMethods = new LinkedHashMap<>();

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
            return method(name, fn, kind, true);
        }
        /**
         * Declares a Java-compiled method layer whose adapter owns argument
         * adaptation (for example {@code RecordAdapters} for typed parameters).
         */
        public Builder javaMethod(String name, Method fn, MethodKind kind) {
            return method(name, fn, kind, false);
        }
        private Builder method(String name, Method fn, MethodKind kind,
                               boolean adaptDeclarative) {
            if (kind == null) throw new IllegalArgumentException("method kind is required: " + name);
            Method body = adaptDeclarative && "onchange".equals(name)
                    ? legacyOnchange(fn) : fn;
            methods.put(name, body);
            methodKinds.put(name, kind);
            return this;
        }
        /** Keeps raw declarative onchange lambdas on the legacy three-argument shape. */
        private static Method legacyOnchange(Method fn) {
            return (call, args) -> {
                Object[] next = args;
                if (args != null && args.length == 4) {
                    Object rawFields = args[2];
                    String fieldName;
                    if (rawFields instanceof List<?> list) {
                        List<String> names = new ArrayList<>();
                        for (Object item : list) if (item != null) names.add(String.valueOf(item));
                        fieldName = String.join(",", names);
                    } else {
                        fieldName = rawFields == null ? "" : String.valueOf(rawFields);
                    }
                    next = new Object[] { args[1], fieldName, args[3] };
                }
                return fn.invoke(call, next);
            };
        }
        public Builder constraint(List<String> fields, String method) {
            constraints.add(new Constraint(fields, method));
            return this;
        }
        /** Records declaration metadata (annotation origin and Java class name). */
        public Builder annotation(String key, String value) {
            if (key == null || key.isBlank())
                throw new IllegalArgumentException("annotation metadata key is required");
            if (value == null) annotations.remove(key);
            else annotations.put(key, value);
            return this;
        }
        /** Records one declaration source contributing to the composed model. */
        public Builder annotationSource(String annotation, String javaClass, String module) {
            if (annotation == null || annotation.isBlank())
                throw new IllegalArgumentException("annotation source kind is required");
            annotationSources.add(new AnnotationSource(annotation, javaClass, module));
            return this;
        }
        public Builder description(String v) {
            if (v != null && v.isBlank()) throw new IllegalArgumentException("description must not be blank");
            description = v == null || v.isEmpty() ? null : v;
            return this;
        }
        public Builder order(String v) {
            if (v != null && v.isBlank()) throw new IllegalArgumentException("order must not be blank");
            order = v == null || v.isEmpty() ? null : v.trim();
            return this;
        }
        public Builder parentStore(boolean v) { parentStore = v; return this; }
        /** Odoo _parent_store spelling alias. */
        public Builder parentStore() { return parentStore(true); }
        /** Odoo _parent_name field name; defaults to parent_id. */
        public Builder parentName(String v) {
            if (v == null || !v.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid parent_name: " + v);
            parentName = v;
            parentNameDeclared = true;
            return this;
        }
        public Builder logAccess(boolean v) { logAccess = v; return this; }
        public Builder sqlConstraint(String name, List<String> fields, String message) {
            sqlConstraints.add(new SqlConstraintDef(name, fields, message));
            return this;
        }
        public Builder sqlConstraint(String name, String... fields) {
            return sqlConstraint(name, java.util.Arrays.asList(fields == null ? new String[0] : fields), "");
        }
        public Builder kwargsMethod(String method) {
            if (method == null || method.isBlank())
                throw new IllegalArgumentException("kwargs method name is required");
            if (!kwargsMethods.contains(method)) kwargsMethods.add(method);
            return this;
        }
        /** Declares a no-argument onchange method layer triggered by the named fields. */
        public Builder onchangeMethod(String method, String... fields) {
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid onchange method name: " + method);
            if (fields == null || fields.length == 0)
                throw new IllegalArgumentException("onchange must watch at least one field: " + method);
            List<String> list = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String field : fields) {
                if (field == null || !field.matches("[a-z_][a-z0-9_]*"))
                    throw new IllegalArgumentException("invalid onchange field: " + field
                            + " on " + method);
                if (!seen.add(field))
                    throw new IllegalArgumentException("duplicate onchange field: " + field
                            + " on " + method);
                list.add(field);
            }
            onchangeMethods.put(method, List.copyOf(list));
            return this;
        }
        /** Declares @depends dependency paths for a compute method. */
        public Builder computeDepends(String method, String... depends) {
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid depends method name: " + method);
            if (depends == null || depends.length == 0)
                throw new IllegalArgumentException("depends must list at least one field: " + method);
            List<String> list = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String field : depends) {
                if (field == null || !field.matches("[a-z_][a-z0-9_]*(\\.[a-z_][a-z0-9_]*)*"))
                    throw new IllegalArgumentException("invalid depends field: " + field
                            + " on " + method);
                if (!seen.add(field))
                    throw new IllegalArgumentException("duplicate depends field: " + field
                            + " on " + method);
                list.add(field);
            }
            computeDepends.put(method, List.copyOf(list));
            return this;
        }
        /** Declares @depends_context context keys for a non-stored compute method. */
        public Builder contextDepends(String method, String... keys) {
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid depends_context method name: " + method);
            if (keys == null || keys.length == 0)
                throw new IllegalArgumentException(
                        "depends_context must list at least one key: " + method);
            List<String> list = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String key : keys) {
                if (key == null || !key.matches("[A-Za-z_][A-Za-z0-9_]*"))
                    throw new IllegalArgumentException("invalid depends_context key: " + key
                            + " on " + method);
                if (!seen.add(key))
                    throw new IllegalArgumentException("duplicate depends_context key: " + key
                            + " on " + method);
                list.add(key);
            }
            contextDepends.put(method, List.copyOf(list));
            return this;
        }
        /** Marks a model method as @Private (not callable through RPC). */
        public Builder privateMethod(String method) {
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid private method name: " + method);
            if (!privateMethods.contains(method)) privateMethods.add(method);
            return this;
        }
        /** Marks a model method as @Readonly (RPC calls run in a read-only environment). */
        public Builder readonlyMethod(String method) {
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid readonly method name: " + method);
            if (!readonlyMethods.contains(method)) readonlyMethods.add(method);
            return this;
        }
        /** Declares an @ondelete guard method and its at_uninstall flag. */
        public Builder ondeleteMethod(String method, boolean atUninstall) {
            if (method == null || !method.matches("_unlink_(if|except)_[a-z0-9_]+"))
                throw new IllegalArgumentException("invalid ondelete guard method: " + method
                        + " (expected _unlink_if_* or _unlink_except_*)");
            Boolean previous = ondeleteMethods.put(method, atUninstall);
            if (previous != null && previous != atUninstall)
                throw new IllegalArgumentException("conflicting at_uninstall for ondelete guard: "
                        + method);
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
                    && !transientModel && !immutable && transientMaxHours == 0 && transientMaxCount == 0
                    && annotations.isEmpty() && annotationSources.isEmpty()
                    && description == null && order == null && !parentStore && !parentNameDeclared
                    && !logAccess
                    && sqlConstraints.isEmpty() && kwargsMethods.isEmpty()
                    && onchangeMethods.isEmpty() && computeDepends.isEmpty()
                    && contextDepends.isEmpty() && privateMethods.isEmpty()
                    && readonlyMethods.isEmpty() && ondeleteMethods.isEmpty();
        }

        public ModelDef build() {
            if (name.isEmpty() && inherit.isEmpty())
                throw new IllegalArgumentException("pure extension requires inherit");
            return new ModelDef(this);
        }
    }
}
