package jodoo.core.model;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.OnDelete;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable developer field descriptor. Every modifier returns a new descriptor
 * carrying the previous attributes; descriptors hold no business data and create
 * no Registry entries until a model class is compiled at addon activation.
 *
 * <p>The Java static field identifier is the ORM field name. It is bound to the
 * descriptor when the compiler scans the declaring model class, so
 * {@code Record.get/set} can resolve the column through the same descriptor
 * instance passed by the developer.</p>
 *
 * @param <T> Java value type observed through {@link jodoo.core.orm.Record#get}
 */
public final class Field<T> {
    private final FieldType type;
    private String fieldName;
    private String label;
    private boolean required;
    private boolean readonly;
    private String comodel;
    private Class<?> comodelClass;
    private String inverse;
    private List<String> selection = List.of();
    private Map<String, String> selectionLabels = Map.of();
    private Object defaultValue;
    private String compute;
    private String computeMethod;
    private List<String> depends = List.of();
    private boolean store = true;
    private OnDelete ondelete;
    private int digits = -1;
    private String precision;
    private String currencyField;
    private List<String> groups = List.of();
    private boolean companyDependent;
    private boolean translate;
    private String maskPolicy;
    private List<String> revealGroups = List.of();
    private String protectMode;
    private String keyId;
    private int srid;
    private String geometryType;
    private boolean track;
    private String help;
    private boolean index;
    private boolean copy = true;
    private String domain;
    private String context;
    private String related;
    private String defaultMethod;
    private String inverseMethod;
    private String searchMethod;
    private boolean explicitReadonly;

    private Field(FieldType type) {
        if (type == null) throw new IllegalArgumentException("field type is required");
        this.type = type;
    }

    static <T> Field<T> of(FieldType type) { return new Field<>(type); }

    private Field<T> dup() {
        Field<T> f = new Field<>(type);
        f.fieldName = fieldName;
        f.label = label;
        f.required = required;
        f.readonly = readonly;
        f.comodel = comodel;
        f.comodelClass = comodelClass;
        f.inverse = inverse;
        f.selection = selection;
        f.selectionLabels = selectionLabels;
        f.defaultValue = defaultValue;
        f.compute = compute;
        f.computeMethod = computeMethod;
        f.depends = depends;
        f.store = store;
        f.ondelete = ondelete;
        f.digits = digits;
        f.precision = precision;
        f.currencyField = currencyField;
        f.groups = groups;
        f.companyDependent = companyDependent;
        f.translate = translate;
        f.maskPolicy = maskPolicy;
        f.revealGroups = revealGroups;
        f.protectMode = protectMode;
        f.keyId = keyId;
        f.srid = srid;
        f.geometryType = geometryType;
        f.track = track;
        f.help = help;
        f.index = index;
        f.copy = copy;
        f.domain = domain;
        f.context = context;
        f.related = related;
        f.defaultMethod = defaultMethod;
        f.inverseMethod = inverseMethod;
        f.searchMethod = searchMethod;
        f.explicitReadonly = explicitReadonly;
        return f;
    }

    /** ORM {@link FieldType} of this descriptor. */
    public FieldType type() { return type; }

    /** ORM field name assigned from the Java static field identifier at compile time. */
    public String name() {
        if (fieldName == null)
            throw new IllegalStateException("field descriptor is not bound to a model field identifier");
        return fieldName;
    }

    /** Binds the Java static field identifier as the ORM field name (compiler entry point). */
    public synchronized void bindName(String name) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("field name is required");
        if (fieldName == null) {
            fieldName = name;
        } else if (!fieldName.equals(name)) {
            throw new IllegalArgumentException("field descriptor already bound to "
                    + fieldName + ", cannot rebind to " + name);
        }
    }

    /** Sets the comodel (used by relation factories). */
    Field<T> withComodel(String value) {
        Field<T> f = dup();
        f.comodel = value;
        return f;
    }

    /** Binds the comodel Java class (used by typed relation accessors). */
    Field<T> withComodelClass(Class<?> value) {
        Field<T> f = dup();
        f.comodelClass = value;
        return f;
    }

    /** Comodel model name for relation fields, or null for scalar fields. */
    public String comodel() { return comodel; }

    /** Comodel Java record class for typed relation accessors, or null when unavailable. */
    public Class<?> comodelClass() { return comodelClass; }

    /** Sets the inverse field name (used by {@code fields.One2many}). */
    Field<T> withInverse(String value) {
        Field<T> f = dup();
        f.inverse = value;
        return f;
    }

    /** Sets selection keys (used by the {@code fields.Selection(...)} factory). */
    Field<T> selectionKeys(String... keys) {
        Field<T> f = dup();
        f.selection = List.copyOf(Arrays.asList(keys == null ? new String[0] : keys));
        f.selectionLabels = Map.of();
        return f;
    }

    public Field<T> label(String value) {
        Field<T> f = dup();
        f.label = value;
        return f;
    }

    public Field<T> required() { return required(true); }

    public Field<T> required(boolean value) {
        Field<T> f = dup();
        f.required = value;
        return f;
    }

    public Field<T> readonly() { return readonly(true); }

    public Field<T> readonly(boolean value) {
        Field<T> f = dup();
        f.readonly = value;
        f.explicitReadonly = true;
        return f;
    }

    public Field<T> defaultValue(T value) {
        Field<T> f = dup();
        f.defaultValue = value;
        return f;
    }

    public Field<T> selectionLabel(String key, String label) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("empty selection key");
        Field<T> f = dup();
        Map<String, String> labels = new LinkedHashMap<>(selectionLabels);
        labels.put(key, label);
        f.selectionLabels = Map.copyOf(labels);
        return f;
    }

    public Field<T> compute(String expression, String... dependsOn) {
        if (related != null)
            throw new IllegalArgumentException("field cannot have both compute and related");
        if (computeMethod != null)
            throw new IllegalArgumentException("field already has a compute method");
        List<String> deps = List.copyOf(Arrays.asList(
                dependsOn == null ? new String[0] : dependsOn));
        Field<T> f = dup();
        f.compute = expression;
        f.depends = deps;
        if (expression != null) f.readonly = true;
        return f;
    }

    /** Declares a Java compute method layer evaluated by Env as a computed field. */
    public Field<T> computeMethod(String method, String... dependsOn) {
        if (related != null)
            throw new IllegalArgumentException("field cannot have both compute and related");
        if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid compute method name: " + method);
        if (compute != null)
            throw new IllegalArgumentException("field already has a compute expression");
        List<String> deps = List.copyOf(Arrays.asList(
                dependsOn == null ? new String[0] : dependsOn));
        Field<T> f = dup();
        f.computeMethod = method;
        f.depends = deps;
        f.readonly = true;
        return f;
    }

    public Field<T> store(boolean value) {
        Field<T> f = dup();
        f.store = value;
        return f;
    }

    public Field<T> inverse(String value) {
        Field<T> f = dup();
        f.inverse = value;
        return f;
    }

    public Field<T> digits(int decimalPlaces) {
        if (decimalPlaces < 0 || decimalPlaces > 18)
            throw new IllegalArgumentException("digits out of range 0..18: " + decimalPlaces);
        Field<T> f = dup();
        f.digits = decimalPlaces;
        f.precision = null;
        return f;
    }

    public Field<T> precision(String name) {
        if (name != null && name.isBlank())
            throw new IllegalArgumentException("empty decimal precision name");
        Field<T> f = dup();
        f.precision = name;
        if (name != null) f.digits = -1;
        return f;
    }

    public Field<T> currencyField(String field) {
        Field<T> f = dup();
        f.currencyField = field;
        return f;
    }

    public Field<T> groups(String... values) {
        Field<T> f = dup();
        List<String> list = new ArrayList<>(groups);
        for (String value : values == null ? new String[0] : values) {
            if (value == null) throw new IllegalArgumentException("group entry is required");
            for (String part : value.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) list.add(trimmed);
            }
        }
        f.groups = List.copyOf(list);
        return f;
    }

    public Field<T> companyDependent() { return companyDependent(true); }

    public Field<T> companyDependent(boolean value) {
        Field<T> f = dup();
        f.companyDependent = value;
        return f;
    }

    public Field<T> translate() { return translate(true); }

    public Field<T> translate(boolean value) {
        Field<T> f = dup();
        f.translate = value;
        return f;
    }

    public Field<T> mask(String policy, String... reveal) {
        if (policy == null || !List.of("none", "partial", "email", "phone", "card", "full")
                .contains(policy))
            throw new IllegalArgumentException("invalid mask policy: " + policy);
        Field<T> f = dup();
        f.maskPolicy = policy;
        List<String> list = new ArrayList<>();
        if (reveal != null)
            for (String group : reveal) {
                if (group == null) throw new IllegalArgumentException("reveal group is required");
                for (String part : group.split(",")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) list.add(trimmed);
                }
            }
        f.revealGroups = List.copyOf(list);
        return f;
    }

    public Field<T> protect(String mode, String keyId) {
        if (mode == null || !List.of("encrypt", "tokenize").contains(mode))
            throw new IllegalArgumentException("invalid protect mode: " + mode);
        if (keyId == null || keyId.isBlank())
            throw new IllegalArgumentException("protect mode requires a key id");
        Field<T> f = dup();
        f.protectMode = mode;
        f.keyId = keyId;
        return f;
    }

    public Field<T> track() { return track(true); }

    public Field<T> track(boolean value) {
        Field<T> f = dup();
        f.track = value;
        return f;
    }

    public Field<T> ondelete(OnDelete value) {
        Field<T> f = dup();
        f.ondelete = value;
        return f;
    }

    public Field<T> srid(int value) {
        if (value < 0 || value > 999999)
            throw new IllegalArgumentException("invalid srid: " + value);
        Field<T> f = dup();
        f.srid = value;
        return f;
    }

    public Field<T> geometryType(String value) {
        Field<T> f = dup();
        f.geometryType = value;
        return f;
    }

    public Field<T> help(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("help must not be blank");
        Field<T> f = dup();
        f.help = value;
        return f;
    }

    public Field<T> index() { return index(true); }

    public Field<T> index(boolean value) {
        Field<T> f = dup();
        f.index = value;
        return f;
    }

    public Field<T> copy() { return copy(true); }

    public Field<T> copy(boolean value) {
        Field<T> f = dup();
        f.copy = value;
        return f;
    }

    public Field<T> domain(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("domain must not be blank");
        Field<T> f = dup();
        f.domain = value;
        return f;
    }

    public Field<T> domain(List<Object> value) {
        if (value == null) throw new IllegalArgumentException("domain must not be null");
        Field<T> f = dup();
        f.domain = jodoo.core.store.Json.stringify(value);
        return f;
    }

    public Field<T> context(String value) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("context must not be blank");
        Field<T> f = dup();
        f.context = value;
        return f;
    }

    public Field<T> related(String path) {
        if (path == null || path.isBlank())
            throw new IllegalArgumentException("related path is required");
        if (compute != null || computeMethod != null)
            throw new IllegalArgumentException("field cannot have both compute and related");
        for (String seg : path.split("\\.", -1))
            if (!seg.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid related path: " + path);
        Field<T> f = dup();
        f.related = path;
        f.depends = List.of(path);
        if (!explicitReadonly) f.readonly = true;
        return f;
    }

    public Field<T> defaultMethod(String method) {
        if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid default method name: " + method);
        if (defaultValue != null)
            throw new IllegalArgumentException("field cannot have both default value and default method");
        Field<T> f = dup();
        f.defaultMethod = method;
        return f;
    }

    /** Declares a Java inverse method writing a computed field back on write. */
    public Field<T> inverseMethod(String method) {
        if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid inverse method name: " + method);
        Field<T> f = dup();
        f.inverseMethod = method;
        return f;
    }

    /** Declares a public static model method replacing this field's domain predicate. */
    public Field<T> searchMethod(String method) {
        if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid search method name: " + method);
        Field<T> f = dup();
        f.searchMethod = method;
        return f;
    }

    /** Compiles this descriptor into the existing metadata IR under the given ORM name. */
    public FieldDef toDef(String name) {
        FieldDef.Builder b = FieldDef.of(name, type);
        if (label != null) b.label(label);
        if (required) b.required(true);
        if (readonly) b.readonly(true);
        if (comodel != null) b.comodel(comodel);
        if (inverse != null) b.inverse(inverse);
        if (!selection.isEmpty()) b.selection(selection.toArray(String[]::new));
        for (Map.Entry<String, String> e : selectionLabels.entrySet())
            b.selectionLabel(e.getKey(), e.getValue());
        if (defaultValue != null) b.defaultValue(defaultValue);
        if (computeMethod != null) b.computeMethod(computeMethod, depends.toArray(String[]::new));
        else if (compute != null) b.compute(compute, depends.toArray(String[]::new));
        if (!store) b.store(false);
        if (ondelete != null) b.ondelete(ondelete);
        if (digits >= 0) b.digits(digits);
        if (precision != null) b.precision(precision);
        if (currencyField != null) b.currencyField(currencyField);
        if (!groups.isEmpty()) b.groups(groups.toArray(String[]::new));
        if (companyDependent) b.companyDependent(true);
        if (translate) b.translate(true);
        if (maskPolicy != null) b.mask(maskPolicy, revealGroups.toArray(String[]::new));
        if (protectMode != null) b.protect(protectMode, keyId);
        if (srid > 0) b.srid(srid);
        if (geometryType != null) b.geometryType(geometryType);
        if (track) b.track(true);
        if (help != null) b.help(help);
        if (index) b.index(true);
        if (!copy) b.copy(false);
        if (domain != null) b.domain(domain);
        if (context != null) b.context(context);
        if (related != null) {
            b.related(related);
            if (!readonly) b.readonly(false);
        }
        if (defaultMethod != null) b.defaultMethod(defaultMethod);
        if (inverseMethod != null) b.inverseMethod(inverseMethod);
        if (searchMethod != null) b.searchMethod(searchMethod);
        return b.build();
    }
}
