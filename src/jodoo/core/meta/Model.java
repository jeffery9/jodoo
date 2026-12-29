package jodoo.core.meta;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Composed, immutable model: metadata fields + ordered method layers. */
public final class Model {
    public final String name;
    public final Map<String, FieldDef> fields = new LinkedHashMap<>();
    public final List<String> mods = new ArrayList<>();
    public final List<String> inherit = new ArrayList<>();           // Odoo _inherit parent chain
    public final Map<String, String> inherits = new LinkedHashMap<>(); // Odoo _inherits: delegate -> m2o
    public boolean abstractModel;                                     // Odoo AbstractModel (mixin)
    public boolean transientModel;                                    // Odoo TransientModel (_transient)
    public boolean immutable;                                         // append-only records
    public int transientMaxHours;                                     // Odoo _transient_max_hours
    public int transientMaxCount;                                     // Odoo _transient_max_count
    /** Declaration metadata merged from ModelDef annotations (annotation origin, java_class). */
    public final Map<String, String> annotations = new LinkedHashMap<>();
    /** Every declaration source contributing to this composed model. */
    public final List<ModelDef.AnnotationSource> annotationSources = new ArrayList<>();
    public String recName = "name";                                   // Odoo _rec_name
    public final List<String> recNamesSearch = new ArrayList<>();     // Odoo _rec_names_search
    public String description;                                        // Odoo _description
    public String order;                                              // Odoo _order default ordering
    public boolean parentStore;                                       // Odoo _parent_store
    public String parentName = "parent_id";                           // Odoo _parent_name
    public boolean logAccess;                                         // Odoo _log_access metadata
    public final List<SqlConstraintDef> sqlConstraints = new ArrayList<>();
    public final List<String> kwargsMethods = new ArrayList<>();
    /** Onchange method name to ordered trigger fields declared with @Onchange. */
    public final Map<String, List<String>> onchangeMethods = new LinkedHashMap<>();
    /** Compute method name to ordered dependency paths declared with @depends. */
    public final Map<String, List<String>> computeDepends = new LinkedHashMap<>();
    /** Compute method name to ordered context keys declared with @depends_context. */
    public final Map<String, List<String>> contextDepends = new LinkedHashMap<>();
    /** Methods marked with @Private (rejected at the RPC boundary). */
    public final List<String> privateMethods = new ArrayList<>();
    /** Methods marked with @Readonly (RPC calls run in a read-only environment). */
    public final List<String> readonlyMethods = new ArrayList<>();
    /** Unlink guard methods declared with @ondelete, mapped to their at_uninstall flag. */
    public final Map<String, Boolean> ondeleteMethods = new LinkedHashMap<>();
    final List<String> mixins = new ArrayList<>();                   // abstract parents in inherit chain
    final Map<String, List<Layer>> methods = new LinkedHashMap<>();
    final List<Constraint> constraints = new ArrayList<>();
    final Map<String, String[]> proxyFields = new LinkedHashMap<>(); // field -> {delegate, m2o, sourceField}

    Model(String name) { this.name = name; }

    public List<String> fieldOrder() { return List.copyOf(fields.keySet()); }
    public List<String> inheritChain() { return List.copyOf(inherit); }
    public Map<String, String> delegates() { return Map.copyOf(inherits); }
    public boolean isMixin() { return abstractModel; }
    public List<String> mixins() { return List.copyOf(mixins); }
    public List<String> methodChain(String method) {
        List<Layer> layers = methods.get(method);
        if (layers == null) return List.of();
        List<String> out = new ArrayList<>();
        for (Layer l : layers) out.add(l.module);
        return out;
    }
    public List<Constraint> constraints() { return List.copyOf(constraints); }
    public List<SqlConstraintDef> sqlConstraints() { return List.copyOf(sqlConstraints); }
    /** True when the method declares a trailing @Kwargs map parameter. */
    public boolean hasKwargs(String method) { return kwargsMethods.contains(method); }
    /** True when the method is marked @Private and rejected at the RPC boundary. */
    public boolean isPrivate(String method) { return privateMethods.contains(method); }
    /** True when RPC calls to the method run in a read-only environment. */
    public boolean isReadonly(String method) { return readonlyMethods.contains(method); }
    /** Ordered context keys declared for a compute method via @depends_context. */
    public List<String> contextDepends(String method) {
        List<String> keys = contextDepends.get(method);
        return keys == null ? List.of() : List.copyOf(keys);
    }
    /** Unlink guard methods and their at_uninstall flags in composition order. */
    public Map<String, Boolean> ondeleteMethods() { return Map.copyOf(ondeleteMethods); }
    public List<String> methodNames() { return List.copyOf(methods.keySet()); }
    /** Ordered method layers for {@code method}, from base to top; empty when absent. */
    public List<Method> methodLayers(String method) {
        List<Layer> layers = methods.get(method);
        if (layers == null) return List.of();
        List<Method> out = new ArrayList<>(layers.size());
        for (Layer l : layers) out.add(l.fn);
        return out;
    }
    /** Invokes the top method layer; layers may delegate downward via Call.invokeSuper. */
    public Object invoke(CallContext env, List<Integer> ids, String method, Object... args)
            throws Exception {
        List<Layer> layers = methods.get(method);
        if (layers == null || layers.isEmpty())
            throw new IllegalArgumentException(name + " has no method " + method);
        int depth = layers.size() - 1;
        MethodKind kind = layers.get(depth).kind;
        List<Integer> effective = kind == MethodKind.MODEL ? List.of() : ids;
        if (kind == MethodKind.RECORD && effective.isEmpty())
            throw new IllegalArgumentException(name + "." + method + " requires a recordset");
        return layers.get(depth).fn.invoke(
                new Call(env, this, effective, method, depth, args, kind), args);
    }
    /** Declared kind of the outermost layer, or UNDECLARED for legacy methods. */
    public MethodKind methodKind(String method) {
        List<Layer> layers = methods.get(method);
        return layers == null || layers.isEmpty()
                ? MethodKind.UNDECLARED : layers.get(layers.size() - 1).kind;
    }
    public boolean isProxyField(String field) { return proxyFields.containsKey(field); }
    /** Returns {delegateModel, m2oLinkField, sourceField} for an _inherits proxy field. */
    public String[] proxyOf(String field) { return proxyFields.get(field); }

    static final class Layer {
        final String module;
        final Method fn;
        final MethodKind kind;
        Layer(String module, Method fn, MethodKind kind) {
            this.module = module;
            this.fn = fn;
            this.kind = kind == null ? MethodKind.UNDECLARED : kind;
        }
    }
}
