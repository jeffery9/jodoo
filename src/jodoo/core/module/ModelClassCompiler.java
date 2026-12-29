package jodoo.core.module;

import jodoo.core.meta.Constraint;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.SqlConstraintDef;
import jodoo.core.model.Field;
import jodoo.core.model.Onchange;
import jodoo.core.model.Private;
import jodoo.core.model.Readonly;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.depends_context;
import jodoo.core.model.ondelete;
import jodoo.core.orm.CrudMethods;
import jodoo.core.orm.Record;
import jodoo.core.orm.RecordAdapters;

import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Internal compiler from explicitly listed developer model classes to the
 * existing {@link ModelDef} IR and {@code AddonCode} contribution records.
 * Pure JDK reflection; no bytecode generation or classpath scanning.
 */
public final class ModelClassCompiler {
    private ModelClassCompiler() {}

    /**
     * Validates and compiles the ordered model classes of one addon. Each
     * class becomes its own {@link ModelDef} contribution, in list order.
     */
    public static List<ModelDef> compile(String module,
                                         List<Class<? extends Record<?>>> classes) {
        if (module == null || !AddonCode.MODEL.matcher(module).matches())
            throw new IllegalArgumentException("invalid module name: " + module);
        List<Class<? extends Record<?>>> list = classes == null ? List.of() : List.copyOf(classes);
        Set<Class<?>> seen = new HashSet<>();
        for (Class<? extends Record<?>> cls : list) {
            if (cls == null) throw new IllegalArgumentException("model class is required");
            if (!seen.add(cls))
                throw new IllegalArgumentException("duplicate model class: " + cls.getName());
        }
        List<ModelDef> out = new ArrayList<>();
        Set<String> owned = new HashSet<>();
        for (Class<? extends Record<?>> cls : list) {
            ModelDef def = compileOne(module, cls);
            if (!def.name.isEmpty() && !owned.add(def.name))
                throw new IllegalArgumentException("duplicate model definition: " + def.name);
            out.add(def);
        }
        return List.copyOf(out);
    }

    private static final Object ABSENT = new Object();
    private static final Set<String> WRITE_CRUD =
            Set.of("create", "write", "unlink", "create_multi", "copy");
    private static final String ONDELETE_GUARD_PATTERN = "_unlink_(if|except)_[a-z0-9_]+";

    private static ModelDef compileOne(String module, Class<? extends Record<?>> cls) {
        validateClass(cls);
        Object nameAttr = readModelAttribute(cls, "_name");
        boolean hasName = nameAttr != ABSENT;
        String modelName = hasName ? parseNameAttribute(cls, nameAttr) : null;
        Object inheritAttr = readModelAttribute(cls, "_inherit");
        boolean hasInherit = inheritAttr != ABSENT;
        if (!hasName && !hasInherit)
            throw new IllegalArgumentException(
                    "model class must declare static _name or _inherit: " + cls.getName());
        List<String> inheritModels = hasInherit
                ? validateInheritModels(cls, parseInheritAttribute(cls, inheritAttr)) : List.of();
        Object inheritsAttr = readModelAttribute(cls, "_inherits");
        String[] delegateEntries = inheritsAttr == ABSENT
                ? new String[0] : parseInheritsAttribute(cls, inheritsAttr);
        boolean extension = hasInherit && (!hasName || inheritModels.contains(modelName));
        String target;
        List<String> mixins = new ArrayList<>();
        if (extension) {
            target = hasName ? modelName : inheritModels.get(0);
            for (String parent : inheritModels)
                if (!parent.equals(target)) mixins.add(parent);
        } else {
            target = modelName;
        }

        boolean abstractFlag = booleanAttribute(cls, "_abstract", false);
        if (extension && abstractFlag)
            throw new IllegalArgumentException(
                    "abstract model cannot extend an existing model: " + cls.getName());
        String recName = stringAttribute(cls, "_rec_name", null);
        boolean transientFlag = booleanAttribute(cls, "_transient", false);
        int transientMaxHours = intAttribute(cls, "_transient_max_hours", 0);
        int transientMaxCount = intAttribute(cls, "_transient_max_count", 0);
        boolean immutableFlag = booleanAttribute(cls, "_immutable", false);
        String[] recNamesSearch = stringArrayAttribute(cls, "_rec_names_search");
        String description = stringAttribute(cls, "_description", "");
        String order = stringAttribute(cls, "_order", "");
        boolean parentStore = booleanAttribute(cls, "_parent_store", false);
        String parentName = stringAttribute(cls, "_parent_name", null);
        if (parentName != null) {
            if (parentName.isEmpty() || !parentName.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid _parent_name: " + parentName
                        + " on " + cls.getName());
            if (extension)
                throw new IllegalArgumentException("extension must not declare or change _parent_name: "
                        + cls.getName());
        }
        boolean logAccess = booleanAttribute(cls, "_log_access", false);
        SqlConstraint[] sqlConstraints = sqlConstraintsAttribute(cls);
        validateModelFlags(cls, target, transientMaxHours, transientMaxCount, immutableFlag,
                transientFlag, recNamesSearch);
        String recNameFlag = recName == null || recName.isEmpty() ? null : recName;

        List<FieldDef> fields = compileFields(cls);
        Map<String, String> delegates = compileDelegates(cls, target,
                !extension && abstractFlag, delegateEntries);
        List<AddonCode.MethodSpec> methods = new ArrayList<>();
        List<String> kwargsMethods = new ArrayList<>();
        List<Constraint> constraints = new ArrayList<>();
        Map<String, Class<?>> methodOwners = new HashMap<>();
        Map<String, java.lang.reflect.Method> declaredMethods = new HashMap<>();
        Map<String, List<String>> onchangeMethods = new TreeMap<>();
        Map<String, List<String>> computeDepends = new TreeMap<>();
        Map<String, List<String>> contextDepends = new TreeMap<>();
        List<String> privateMethods = new ArrayList<>();
        List<String> readonlyMethods = new ArrayList<>();
        Map<String, Boolean> ondeleteMethods = new LinkedHashMap<>();
        for (Class<?> owner : inheritanceChain(cls)) {
            boolean declared = owner == cls;
            for (java.lang.reflect.Method method : owner.getDeclaredMethods()) {
                if (method.isSynthetic() || method.isBridge()) continue;
                Onchange onchangeAnn = method.getAnnotation(Onchange.class);
                if (onchangeAnn != null) {
                    if (!Modifier.isPublic(method.getModifiers()))
                        throw new IllegalArgumentException("onchange method must be public: "
                                + method.getName() + " on " + cls.getName());
                    if (Modifier.isStatic(method.getModifiers()))
                        throw new IllegalArgumentException(
                                "onchange method must be a public instance method: "
                                        + method.getName() + " on " + cls.getName());
                    if (method.getParameterCount() != 0)
                        throw new IllegalArgumentException("onchange method must take no parameters: "
                                + method.getName() + " on " + cls.getName());
                }
                jodoo.core.model.depends dependsAnn =
                        method.getAnnotation(jodoo.core.model.depends.class);
                if (dependsAnn != null) {
                    if (!Modifier.isPublic(method.getModifiers()))
                        throw new IllegalArgumentException("depends method must be public: "
                                + method.getName() + " on " + cls.getName());
                    if (Modifier.isStatic(method.getModifiers()))
                        throw new IllegalArgumentException(
                                "depends method must be a public instance method: "
                                        + method.getName() + " on " + cls.getName());
                    if (method.getParameterCount() != 0)
                        throw new IllegalArgumentException(
                                "depends method must take no parameters: "
                                        + method.getName() + " on " + cls.getName());
                }
                depends_context contextAnn = method.getAnnotation(depends_context.class);
                if (contextAnn != null) {
                    if (!Modifier.isPublic(method.getModifiers()))
                        throw new IllegalArgumentException("depends_context method must be public: "
                                + method.getName() + " on " + cls.getName());
                    if (Modifier.isStatic(method.getModifiers()))
                        throw new IllegalArgumentException(
                                "depends_context method must be a public instance method: "
                                        + method.getName() + " on " + cls.getName());
                    if (method.getParameterCount() != 0)
                        throw new IllegalArgumentException(
                                "depends_context method must take no parameters: "
                                        + method.getName() + " on " + cls.getName());
                }
                ondelete ondeleteAnn = method.getAnnotation(ondelete.class);
                if (ondeleteAnn != null) {
                    if (!Modifier.isPublic(method.getModifiers()))
                        throw new IllegalArgumentException("ondelete method must be public: "
                                + method.getName() + " on " + cls.getName());
                    if (Modifier.isStatic(method.getModifiers()))
                        throw new IllegalArgumentException(
                                "ondelete method must be a public instance method: "
                                        + method.getName() + " on " + cls.getName());
                    if (method.getParameterCount() != 0)
                        throw new IllegalArgumentException(
                                "ondelete method must take no parameters: "
                                        + method.getName() + " on " + cls.getName());
                    if (!method.getName().matches(ONDELETE_GUARD_PATTERN))
                        throw new IllegalArgumentException(
                                "invalid ondelete guard method: " + method.getName()
                                        + " on " + cls.getName()
                                        + " (expected _unlink_if_* or _unlink_except_*)");
                }
                Private privateAnn = method.getAnnotation(Private.class);
                if (privateAnn != null && !Modifier.isPublic(method.getModifiers()))
                    throw new IllegalArgumentException("private method must be public: "
                            + method.getName() + " on " + cls.getName());
                Readonly readonlyAnn = method.getAnnotation(Readonly.class);
                if (readonlyAnn != null && !Modifier.isPublic(method.getModifiers()))
                    throw new IllegalArgumentException("readonly method must be public: "
                            + method.getName() + " on " + cls.getName());
                jodoo.core.model.Constraint constraintAnn =
                        method.getAnnotation(jodoo.core.model.Constraint.class);
                boolean isPublic = Modifier.isPublic(method.getModifiers());
                if (constraintAnn != null && (declared || isPublic)) {
                    if (!isPublic)
                        throw new IllegalArgumentException("constraint method must be public: "
                                + method.getName() + " on " + cls.getName());
                    if (Modifier.isStatic(method.getModifiers()))
                        throw new IllegalArgumentException("constraint method must be a public instance method: "
                                + method.getName() + " on " + cls.getName());
                }
                if (!isPublic) continue;
                String javaName = method.getName();
                if (isObjectMethod(javaName)) continue;
                String name = CrudMethods.canonicalName(javaName);
                boolean isBase = CrudMethods.isCanonical(name);
                if ((onchangeAnn != null || dependsAnn != null || contextAnn != null) && isBase)
                    throw new IllegalArgumentException(
                            (onchangeAnn != null ? "onchange"
                                    : dependsAnn != null ? "depends" : "depends_context")
                                    + " method must not override a CRUD method: "
                                    + javaName + " on " + cls.getName());
                if (readonlyAnn != null && WRITE_CRUD.contains(name))
                    throw new IllegalArgumentException(
                            "readonly method cannot override a write operation: "
                                    + javaName + " on " + cls.getName());
                if (!isBase && !AddonCode.METHOD.matcher(javaName).matches()) {
                    if (declared)
                        throw new IllegalArgumentException("invalid model method name: " + javaName
                                + " on " + cls.getName());
                    continue;
                }
                boolean isStatic = Modifier.isStatic(method.getModifiers());
                if (!declared && isStatic) continue;
                Class<?> previousOwner = methodOwners.putIfAbsent(name, owner);
                if (previousOwner != null) {
                    if (previousOwner == owner)
                        throw new IllegalArgumentException(
                                "overloaded public model method is not supported: "
                                        + javaName + " on " + cls.getName());
                    continue;
                }
                if (isBase && isStatic)
                    throw new IllegalArgumentException("CRUD base method must be a public instance method: "
                            + javaName + " on " + cls.getName());
                if (isBase) validateCrudSignature(name, method, cls);
                declaredMethods.put(name, method);
                validateDeclaredSearchMethods(cls, fields, javaName, name, method);
                validateDisplayNameMethod(cls, javaName, method);
                if (onchangeAnn != null)
                    onchangeMethods.put(name, compileOnchangeFields(cls, name, onchangeAnn.value()));
                if (dependsAnn != null)
                    computeDepends.put(name, compileDependsFields(cls, name, dependsAnn.value()));
                if (contextAnn != null)
                    contextDepends.put(name,
                            compileDependsContextKeys(cls, name, contextAnn.value()));
                if (privateAnn != null) privateMethods.add(name);
                if (readonlyAnn != null) readonlyMethods.add(name);
                if (ondeleteAnn != null)
                    ondeleteMethods.put(name, ondeleteAnn.at_uninstall());
                if (hasKwargs(method)) kwargsMethods.add(name);
                MethodKind kind = isBase || "onchange".equals(name) ? MethodKind.UNDECLARED
                        : (isStatic ? MethodKind.MODEL : MethodKind.RECORD);
                jodoo.core.meta.Method adapter = isStatic
                        ? RecordAdapters.modelMethod(cls, target, method)
                        : RecordAdapters.recordMethod(cls, target, method);
                methods.add(new AddonCode.MethodSpec(target, name, adapter, kind));
                if (constraintAnn != null)
                    constraints.add(compileConstraint(cls, name, constraintAnn));
            }
        }
        validateComputeMethods(cls, fields, declaredMethods);
        validateDefaultMethods(cls, fields, declaredMethods);
        validateInverseMethods(cls, fields, declaredMethods);
        validateSearchMethods(cls, fields, declaredMethods);
        validateRelatedFirstHop(cls, fields);
        fields = markVoidComputes(fields, declaredMethods);
        fields = applyDependsAnnotations(fields, computeDepends);

        String annotationLabel = extension ? "Inherit" : "Model";
        if (!extension) {
            AddonCode.ModelSpec spec = new AddonCode.ModelSpec(target, recNameFlag, fields,
                    abstractFlag, inheritModels);
            ModelDef.Builder b = ModelDef.define(module, spec.name());
            if (abstractFlag) b.mixin();
            if (recNameFlag != null) b.recName(recNameFlag);
            if (transientFlag || transientMaxHours > 0 || transientMaxCount > 0)
                b.transientModel(true);
            if (transientMaxHours > 0) b.transientMaxHours(transientMaxHours);
            if (transientMaxCount > 0) b.transientMaxCount(transientMaxCount);
            if (immutableFlag) b.immutable(true);
            if (recNamesSearch.length > 0) b.recNamesSearch(recNamesSearch);
            if (!description.isBlank()) b.description(description);
            if (!order.isBlank()) b.order(order);
            if (parentStore) b.parentStore(true);
            if (parentName != null) b.parentName(parentName);
            if (logAccess) b.logAccess(true);
            for (SqlConstraintDef sc : compileSqlConstraints(cls, sqlConstraints))
                b.sqlConstraint(sc.name(), sc.fields(), sc.message());
            for (String kw : kwargsMethods) b.kwargsMethod(kw);
            for (Map.Entry<String, List<String>> oc : onchangeMethods.entrySet())
                b.onchangeMethod(oc.getKey(), oc.getValue().toArray(String[]::new));
            for (Map.Entry<String, List<String>> cd : computeDepends.entrySet())
                b.computeDepends(cd.getKey(), cd.getValue().toArray(String[]::new));
            for (Map.Entry<String, List<String>> cd : contextDepends.entrySet())
                b.contextDepends(cd.getKey(), cd.getValue().toArray(String[]::new));
            for (String method : privateMethods) b.privateMethod(method);
            for (String method : readonlyMethods) b.readonlyMethod(method);
            for (Map.Entry<String, Boolean> guard : ondeleteMethods.entrySet())
                b.ondeleteMethod(guard.getKey(), guard.getValue());
            b.annotation("annotation", annotationLabel);
            b.annotation("java_class", cls.getName());
            b.annotationSource(annotationLabel, cls.getName(), module);
            for (String parent : spec.inherit()) b.inherit(parent);
            for (FieldDef field : spec.fields()) b.field(field);
            for (AddonCode.MethodSpec method : methods)
                b.javaMethod(method.name(), method.body(), method.kind());
            for (Constraint constraint : constraints)
                b.constraint(constraint.fields(), constraint.method());
            for (Map.Entry<String, String> delegate : delegates.entrySet())
                b.inherits(delegate.getKey(), delegate.getValue());
            return b.build();
        }
        AddonCode.ExtensionSpec spec = new AddonCode.ExtensionSpec(target, recNameFlag, fields, constraints);
        ModelDef.Builder b = ModelDef.extendFor(module, spec.inherit());
        for (String mixin : mixins) b.inherit(mixin);
        if (recNameFlag != null) b.recName(recNameFlag);
        if (transientFlag || transientMaxHours > 0 || transientMaxCount > 0)
            b.transientModel(true);
        if (transientMaxHours > 0) b.transientMaxHours(transientMaxHours);
        if (transientMaxCount > 0) b.transientMaxCount(transientMaxCount);
        if (immutableFlag) b.immutable(true);
        if (recNamesSearch.length > 0) b.recNamesSearch(recNamesSearch);
        if (!description.isBlank()) b.description(description);
        if (!order.isBlank()) b.order(order);
        if (parentStore) b.parentStore(true);
        if (logAccess) b.logAccess(true);
        for (SqlConstraintDef sc : compileSqlConstraints(cls, sqlConstraints))
            b.sqlConstraint(sc.name(), sc.fields(), sc.message());
        for (String kw : kwargsMethods) b.kwargsMethod(kw);
        for (Map.Entry<String, List<String>> oc : onchangeMethods.entrySet())
            b.onchangeMethod(oc.getKey(), oc.getValue().toArray(String[]::new));
        for (Map.Entry<String, List<String>> cd : computeDepends.entrySet())
            b.computeDepends(cd.getKey(), cd.getValue().toArray(String[]::new));
        for (Map.Entry<String, List<String>> cd : contextDepends.entrySet())
            b.contextDepends(cd.getKey(), cd.getValue().toArray(String[]::new));
        for (String method : privateMethods) b.privateMethod(method);
        for (String method : readonlyMethods) b.readonlyMethod(method);
        for (Map.Entry<String, Boolean> guard : ondeleteMethods.entrySet())
            b.ondeleteMethod(guard.getKey(), guard.getValue());
        b.annotation("annotation", annotationLabel);
        b.annotation("java_class", cls.getName());
        b.annotationSource(annotationLabel, cls.getName(), module);
        for (FieldDef field : spec.fields()) b.field(field);
        for (AddonCode.MethodSpec method : methods)
            b.javaMethod(method.name(), method.body(), method.kind());
        for (Constraint constraint : spec.constraints())
            b.constraint(constraint.fields(), constraint.method());
        for (Map.Entry<String, String> delegate : delegates.entrySet())
            b.inherits(delegate.getKey(), delegate.getValue());
        return b.build();
    }

    private static Object readModelAttribute(Class<? extends Record<?>> cls, String name) {
        java.lang.reflect.Field field;
        try {
            field = cls.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            return ABSENT;
        }
        if (!Modifier.isStatic(field.getModifiers()))
            throw new IllegalArgumentException("model attribute " + name + " must be static: "
                    + cls.getName());
        try {
            field.setAccessible(true);
            return field.get(null);
        } catch (IllegalAccessException | RuntimeException e) {
            throw new IllegalArgumentException("cannot read model attribute " + name
                    + " on " + cls.getName(), e);
        }
    }

    private static String parseNameAttribute(Class<? extends Record<?>> cls, Object value) {
        if (value == null)
            throw new IllegalArgumentException("model attribute _name must not be null: "
                    + cls.getName());
        if (!(value instanceof String name))
            throw new IllegalArgumentException("model attribute _name must be a String: "
                    + cls.getName());
        if (!AddonCode.MODEL.matcher(name).matches())
            throw new IllegalArgumentException("invalid model name: " + name + " on "
                    + cls.getName());
        return name;
    }

    private static String[] parseInheritAttribute(Class<? extends Record<?>> cls, Object value) {
        if (value == null)
            throw new IllegalArgumentException("model attribute _inherit must not be null: "
                    + cls.getName());
        if (value instanceof String str) return new String[]{str};
        if (value instanceof String[] arr) return arr.clone();
        throw new IllegalArgumentException("model attribute _inherit must be String or String[]: "
                + cls.getName());
    }

    private static List<String> validateInheritModels(Class<? extends Record<?>> cls,
                                                       String[] entries) {
        if (entries == null || entries.length == 0)
            throw new IllegalArgumentException("_inherit must list at least one model: "
                    + cls.getName());
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String model : entries) {
            if (model == null || !AddonCode.MODEL.matcher(model).matches())
                throw new IllegalArgumentException("invalid inherit model: " + model
                        + " on " + cls.getName());
            if (!seen.add(model))
                throw new IllegalArgumentException("duplicate inherit model: " + model
                        + " on " + cls.getName());
            out.add(model);
        }
        return List.copyOf(out);
    }

    private static String[] parseInheritsAttribute(Class<? extends Record<?>> cls, Object value) {
        if (value == null)
            throw new IllegalArgumentException("model attribute _inherits must not be null: "
                    + cls.getName());
        if (!(value instanceof Map<?, ?> map))
            throw new IllegalArgumentException("model attribute _inherits must be a Map: "
                    + cls.getName());
        List<String> entries = new ArrayList<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (!(e.getKey() instanceof String model) || !(e.getValue() instanceof String field)) {
                throw new IllegalArgumentException(
                        "invalid _inherits entry on " + cls.getName()
                                + " (expected model:linkField map): " + e.getKey());
            }
            entries.add(model + ":" + field);
        }
        return entries.toArray(String[]::new);
    }

    private static boolean booleanAttribute(Class<? extends Record<?>> cls, String name,
                                            boolean fallback) {
        Object value = readModelAttribute(cls, name);
        if (value == ABSENT) return fallback;
        if (!(value instanceof Boolean b))
            throw new IllegalArgumentException("model attribute " + name
                    + " must be a boolean: " + cls.getName());
        return b;
    }

    private static int intAttribute(Class<? extends Record<?>> cls, String name, int fallback) {
        Object value = readModelAttribute(cls, name);
        if (value == ABSENT) return fallback;
        if (!(value instanceof Integer i))
            throw new IllegalArgumentException("model attribute " + name
                    + " must be an int: " + cls.getName());
        return i;
    }

    private static String stringAttribute(Class<? extends Record<?>> cls, String name,
                                          String fallback) {
        Object value = readModelAttribute(cls, name);
        if (value == ABSENT) return fallback;
        if (value == null)
            throw new IllegalArgumentException("model attribute " + name
                    + " must not be null: " + cls.getName());
        if (!(value instanceof String s))
            throw new IllegalArgumentException("model attribute " + name
                    + " must be a String: " + cls.getName());
        return s;
    }

    private static String[] stringArrayAttribute(Class<? extends Record<?>> cls, String name) {
        Object value = readModelAttribute(cls, name);
        if (value == ABSENT) return new String[0];
        if (value == null)
            throw new IllegalArgumentException("model attribute " + name
                    + " must not be null: " + cls.getName());
        if (!(value instanceof String[] arr))
            throw new IllegalArgumentException("model attribute " + name
                    + " must be a String[]: " + cls.getName());
        return arr.clone();
    }

    private static SqlConstraint[] sqlConstraintsAttribute(Class<? extends Record<?>> cls) {
        Object value = readModelAttribute(cls, "_sql_constraints");
        if (value == ABSENT) return new SqlConstraint[0];
        if (value == null)
            throw new IllegalArgumentException("model attribute _sql_constraints"
                    + " must not be null: " + cls.getName());
        if (!(value instanceof SqlConstraint[] arr))
            throw new IllegalArgumentException("model attribute _sql_constraints"
                    + " must be SqlConstraint[]: " + cls.getName());
        return arr.clone();
    }

    private static void validateModelFlags(Class<? extends Record<?>> cls, String model,
                                           int transientMaxHours, int transientMaxCount,
                                           boolean immutable, boolean transientModel,
                                           String[] recNamesSearch) {
        if (transientMaxHours < 0)
            throw new IllegalArgumentException("_transient_max_hours must be >= 0 on "
                    + cls.getName());
        if (transientMaxCount < 0)
            throw new IllegalArgumentException("_transient_max_count must be >= 0 on "
                    + cls.getName());
        if (immutable && (transientModel || transientMaxHours > 0 || transientMaxCount > 0))
            throw new IllegalArgumentException("immutable model cannot be transient: "
                    + model + " on " + cls.getName());
        Set<String> seen = new HashSet<>();
        for (String field : recNamesSearch) {
            if (field == null || !AddonCode.METHOD.matcher(field).matches())
                throw new IllegalArgumentException("invalid _rec_names_search field: " + field
                        + " on " + cls.getName());
            if (!seen.add(field))
                throw new IllegalArgumentException("duplicate _rec_names_search field: " + field
                        + " on " + cls.getName());
        }
    }

    private static List<SqlConstraintDef> compileSqlConstraints(
            Class<? extends Record<?>> cls, SqlConstraint[] constraints) {
        List<SqlConstraintDef> out = new ArrayList<>();
        if (constraints == null) return out;
        Set<String> names = new HashSet<>();
        for (SqlConstraint constraint : constraints) {
            if (constraint == null)
                throw new IllegalArgumentException("sql constraint must not be null on "
                        + cls.getName());
            String name = constraint.name();
            if (name == null || !AddonCode.METHOD.matcher(name).matches())
                throw new IllegalArgumentException("invalid sql constraint name: " + name
                        + " on " + cls.getName());
            if (!names.add(name))
                throw new IllegalArgumentException("duplicate sql constraint " + name
                        + " on " + cls.getName());
            String[] fieldsArr = constraint.fields();
            if (fieldsArr == null || fieldsArr.length == 0)
                throw new IllegalArgumentException("sql constraint must list fields: " + name
                        + " on " + cls.getName());
            Set<String> fields = new HashSet<>();
            List<String> list = new ArrayList<>();
            for (String field : fieldsArr) {
                if (field == null || !AddonCode.METHOD.matcher(field).matches())
                    throw new IllegalArgumentException("invalid sql constraint field: " + field
                            + " on " + cls.getName() + "." + name);
                if (!fields.add(field))
                    throw new IllegalArgumentException("duplicate sql constraint field: " + field
                            + " on " + cls.getName() + "." + name);
                list.add(field);
            }
            out.add(new SqlConstraintDef(name, List.copyOf(list), constraint.message()));
        }
        return out;
    }
    private static boolean hasKwargs(java.lang.reflect.Method method) {
        Annotation[][] annotations = method.getParameterAnnotations();
        boolean found = false;
        for (int i = 0; i < annotations.length; i++) {
            for (Annotation annotation : annotations[i]) {
                if (!(annotation instanceof jodoo.core.model.Kwargs)) continue;
                if (i != annotations.length - 1)
                    throw new IllegalArgumentException("@Kwargs must be the trailing parameter: "
                            + method.getName() + " on " + method.getDeclaringClass().getName());
                if (method.getParameterTypes()[i] != Map.class)
                    throw new IllegalArgumentException("@Kwargs parameter must be a Map: "
                            + method.getName() + " on " + method.getDeclaringClass().getName());
                found = true;
            }
        }
        return found;
    }

    private static void validateDefaultMethods(Class<? extends Record<?>> cls, List<FieldDef> fields,
                                               Map<String, java.lang.reflect.Method> declared) {
        for (FieldDef field : fields) {
            if (field.defaultMethod == null) continue;
            java.lang.reflect.Method method = declared.get(field.defaultMethod);
            if (method == null)
                throw new IllegalArgumentException("default method not found: "
                        + field.defaultMethod + " for field " + field.name + " on " + cls.getName());
            if (!Modifier.isStatic(method.getModifiers()))
                throw new IllegalArgumentException("default method must be a public static method: "
                        + field.defaultMethod + " on " + cls.getName());
            if (method.getParameterCount() != 1
                    || method.getParameterTypes()[0] != jodoo.core.orm.Env.class)
                throw new IllegalArgumentException("default method must take Env as its only parameter: "
                        + field.defaultMethod + " on " + cls.getName());
            validateValueReturn(field, method.getReturnType(), "default method", cls);
        }
    }

    private static void validateInverseMethods(Class<? extends Record<?>> cls, List<FieldDef> fields,
                                               Map<String, java.lang.reflect.Method> declared) {
        for (FieldDef field : fields) {
            if (field.inverseMethod == null) continue;
            java.lang.reflect.Method method = declared.get(field.inverseMethod);
            if (method == null)
                throw new IllegalArgumentException("inverse method not found: "
                        + field.inverseMethod + " for field " + field.name + " on " + cls.getName());
            if (Modifier.isStatic(method.getModifiers()))
                throw new IllegalArgumentException("inverse method must be a public instance method: "
                        + field.inverseMethod + " on " + cls.getName());
            if (method.getParameterCount() != 1)
                throw new IllegalArgumentException("inverse method must take exactly one parameter: "
                        + field.inverseMethod + " on " + cls.getName());
            validateValueParam(field, method.getParameterTypes()[0], "inverse method "
                    + field.inverseMethod, cls);
            if (method.getReturnType() != void.class)
                throw new IllegalArgumentException("inverse method must return void: "
                        + field.inverseMethod + " on " + cls.getName());
        }
    }

    private static void validateDeclaredSearchMethods(Class<? extends Record<?>> cls, List<FieldDef> fields,
                                                      String javaName, String canonical,
                                                      java.lang.reflect.Method method) {
        for (FieldDef field : fields) {
            if (field.searchMethod == null) continue;
            if (!field.searchMethod.equals(javaName) && !field.searchMethod.equals(canonical)) continue;
            validateSearchMethodSignature(cls, field.searchMethod, method);
        }
    }

    private static void validateDisplayNameMethod(Class<? extends Record<?>> cls, String javaName,
                                                  java.lang.reflect.Method method) {
        if ("_compute_display_name".equals(javaName)) {
            if (Modifier.isStatic(method.getModifiers()))
                throw new IllegalArgumentException(
                        "display name compute method must be a public instance method: "
                                + "_compute_display_name on " + cls.getName());
            if (method.getParameterCount() != 0 || method.getReturnType() != String.class)
                throw new IllegalArgumentException(
                        "display name compute method must take no parameters and return a String: "
                                + "_compute_display_name on " + cls.getName());
        }
        if ("_search_display_name".equals(javaName)) {
            if (!Modifier.isStatic(method.getModifiers()))
                throw new IllegalArgumentException(
                        "display name search method must be a public static method: "
                                + "_search_display_name on " + cls.getName());
            if (method.getParameterCount() != 3
                    || method.getParameterTypes()[0] != jodoo.core.orm.Env.class
                    || method.getParameterTypes()[1] != String.class
                    || method.getParameterTypes()[2] != Object.class)
                throw new IllegalArgumentException(
                        "display name search method must take (Env, String, Object): "
                                + "_search_display_name on " + cls.getName());
            if (!List.class.isAssignableFrom(method.getReturnType()))
                throw new IllegalArgumentException(
                        "display name search method must return a List: "
                                + "_search_display_name on " + cls.getName());
        }
    }

    private static void validateSearchMethodSignature(Class<? extends Record<?>> cls, String name,
                                                      java.lang.reflect.Method method) {
        if (!Modifier.isStatic(method.getModifiers()))
            throw new IllegalArgumentException("search method must be a public static method: "
                    + name + " on " + cls.getName());
        if (method.getParameterCount() != 3
                || method.getParameterTypes()[0] != jodoo.core.orm.Env.class
                || method.getParameterTypes()[1] != String.class
                || method.getParameterTypes()[2] != Object.class)
            throw new IllegalArgumentException("search method must take (Env, String, Object): "
                    + name + " on " + cls.getName());
        if (!List.class.isAssignableFrom(method.getReturnType()))
            throw new IllegalArgumentException("search method must return a List: "
                    + name + " on " + cls.getName());
    }

    private static void validateSearchMethods(Class<? extends Record<?>> cls, List<FieldDef> fields,
                                              Map<String, java.lang.reflect.Method> declared) {
        for (FieldDef field : fields) {
            if (field.searchMethod == null) continue;
            java.lang.reflect.Method method = declared.get(field.searchMethod);
            if (method == null) continue;
            validateSearchMethodSignature(cls, field.searchMethod, method);
        }
    }

    private static void validateValueParam(FieldDef field, Class<?> param, String label,
                                           Class<? extends Record<?>> cls) {
        if (param == Object.class) return;
        boolean ok = switch (field.type) {
            case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE, GEOMETRY, REFERENCE ->
                    param == String.class;
            case INTEGER, MANY2ONE -> param == int.class || param == Integer.class
                    || param == long.class || param == Long.class || param == Number.class;
            case FLOAT, MONETARY ->
                    param == double.class || param == Double.class || param == float.class
                            || param == Float.class || param == Number.class;
            case BOOLEAN -> param == boolean.class || param == Boolean.class;
            case ONE2MANY, MANY2MANY -> List.class.isAssignableFrom(param);
            case JSON -> param == Map.class || List.class.isAssignableFrom(param)
                    || param == String.class || param == Number.class
                    || param == boolean.class || param == Boolean.class;
            default -> true;
        };
        if (!ok)
            throw new IllegalArgumentException(label + " takes " + param.getName()
                    + " which is incompatible with field " + field.name + " of type "
                    + field.type + " on " + cls.getName());
    }

    private static List<String> compileOnchangeFields(Class<? extends Record<?>> cls, String method,
                                                      String[] fields) {
        if (fields == null || fields.length == 0)
            throw new IllegalArgumentException("onchange must watch at least one field: "
                    + method + " on " + cls.getName());
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String field : fields) {
            if (field == null || !AddonCode.METHOD.matcher(field).matches())
                throw new IllegalArgumentException("invalid onchange field: " + field
                        + " on " + cls.getName() + "." + method);
            if (!seen.add(field))
                throw new IllegalArgumentException("duplicate onchange field: " + field
                        + " on " + cls.getName() + "." + method);
            names.add(field);
        }
        return List.copyOf(names);
    }

    private static List<String> compileDependsFields(Class<? extends Record<?>> cls, String method,
                                                     String[] fields) {
        if (fields == null || fields.length == 0)
            throw new IllegalArgumentException("depends must list at least one field: "
                    + method + " on " + cls.getName());
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String field : fields) {
            if (field == null || !field.matches("[a-z_][a-z0-9_]*(\\.[a-z_][a-z0-9_]*)*"))
                throw new IllegalArgumentException("invalid depends field: " + field
                        + " on " + cls.getName() + "." + method);
            if (!seen.add(field))
                throw new IllegalArgumentException("duplicate depends field: " + field
                        + " on " + cls.getName() + "." + method);
            names.add(field);
        }
        return List.copyOf(names);
    }

    private static List<String> compileDependsContextKeys(Class<? extends Record<?>> cls,
                                                          String method, String[] keys) {
        if (keys == null || keys.length == 0)
            throw new IllegalArgumentException(
                    "depends_context must list at least one key: " + method
                            + " on " + cls.getName());
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String key : keys) {
            if (key == null || !key.matches("[A-Za-z_][A-Za-z0-9_]*"))
                throw new IllegalArgumentException("invalid depends_context key: " + key
                        + " on " + cls.getName() + "." + method);
            if (!seen.add(key))
                throw new IllegalArgumentException("duplicate depends_context key: " + key
                        + " on " + cls.getName() + "." + method);
            names.add(key);
        }
        return List.copyOf(names);
    }

    private static List<FieldDef> applyDependsAnnotations(List<FieldDef> fields,
                                                           Map<String, List<String>> computeDepends) {
        if (computeDepends.isEmpty()) return fields;
        List<FieldDef> out = new ArrayList<>(fields.size());
        for (FieldDef f : fields) {
            List<String> extra = f.computeMethod == null ? null
                    : computeDepends.get(f.computeMethod);
            out.add(extra == null ? f : f.withDepends(extra));
        }
        return out;
    }

    private static void validateRelatedFirstHop(Class<? extends Record<?>> cls, List<FieldDef> fields) {
        Map<String, FieldDef> byName = new HashMap<>();
        for (FieldDef f : fields) byName.put(f.name, f);
        for (FieldDef field : fields) {
            if (field.related == null) continue;
            if (field.compute != null || field.computeMethod != null)
                throw new IllegalArgumentException("field cannot have both compute and related: "
                        + field.name + " on " + cls.getName());
            String[] segs = field.related.split("\\.");
            FieldDef first = byName.get(segs[0]);
            // A missing first hop may resolve to an _inherits proxy field once the
            // composed registry expands delegation; Registry.validateRelated checks it
            // before publication.
            if (first != null && segs.length > 1
                    && (!first.type.isRelational() || first.comodel == null))
                throw new IllegalArgumentException("related path segment is not relational: "
                        + segs[0] + " for " + field.name + " on " + cls.getName());
        }
    }

    private static void validateComputeMethods(Class<? extends Record<?>> cls, List<FieldDef> fields,
                                               Map<String, java.lang.reflect.Method> declared) {
        for (FieldDef field : fields) {
            if (field.computeMethod == null) continue;
            java.lang.reflect.Method method = declared.get(field.computeMethod);
            if (method == null)
                throw new IllegalArgumentException("compute method not found: "
                        + field.computeMethod + " for field " + field.name + " on " + cls.getName());
            if (Modifier.isStatic(method.getModifiers()))
                throw new IllegalArgumentException("compute method must be a public instance method: "
                        + field.computeMethod + " on " + cls.getName());
            if (method.getParameterCount() != 0)
                throw new IllegalArgumentException("compute method must take no parameters: "
                        + field.computeMethod + " on " + cls.getName());
            validateComputeReturn(field, method, cls);
        }
    }

    /** Validates that a value-returning compute method matches its field's Java value type. */
    private static void validateComputeReturn(FieldDef field, java.lang.reflect.Method method,
                                              Class<? extends Record<?>> cls) {
        Class<?> ret = method.getReturnType();
        if (ret == void.class) return;
        validateValueReturn(field, ret, "compute method " + field.computeMethod, cls);
    }

    private static void validateValueReturn(FieldDef field, Class<?> ret, String label,
                                            Class<? extends Record<?>> cls) {
        boolean ok = switch (field.type) {
            case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE, GEOMETRY, REFERENCE ->
                    ret == String.class;
            case INTEGER, MANY2ONE -> ret == int.class || ret == Integer.class;
            case FLOAT, MONETARY ->
                    ret == double.class || ret == Double.class || ret == float.class
                            || ret == Float.class || ret == Number.class;
            case BOOLEAN -> ret == boolean.class || ret == Boolean.class;
            case ONE2MANY, MANY2MANY -> List.class.isAssignableFrom(ret);
            case JSON -> ret == Object.class || Map.class.isAssignableFrom(ret)
                    || List.class.isAssignableFrom(ret) || ret == String.class
                    || Number.class.isAssignableFrom(ret) || ret == boolean.class
                    || ret == Boolean.class;
            default -> true;
        };
        if (!ok)
            throw new IllegalArgumentException(label
                    + " returns " + ret.getName() + " which is incompatible with field "
                    + field.name + " of type " + field.type + " on " + cls.getName());
    }

    /** Marks compute-method fields whose method returns void (value assigned via Record.set). */
    private static List<FieldDef> markVoidComputes(List<FieldDef> fields,
                                                   Map<String, java.lang.reflect.Method> declared) {
        List<FieldDef> out = new ArrayList<>(fields.size());
        for (FieldDef f : fields) {
            if (f.computeMethod != null) {
                java.lang.reflect.Method method = declared.get(f.computeMethod);
                if (method != null && method.getReturnType() == void.class) {
                    out.add(f.withComputeVoid());
                    continue;
                }
            }
            out.add(f);
        }
        return out;
    }

    /** Validates CRUD base override parameter count, parameter types and return type. */
    private static void validateCrudSignature(String name, java.lang.reflect.Method method,
                                              Class<? extends Record<?>> cls) {
        int count = method.getParameterCount();
        boolean ok = switch (name) {
            case "create", "unlink", "name_get", "copy", "default_get", "name_create",
                    "create_multi" -> count == 1;
            case "fields_get" -> count == 1 || count == 2;
            case "write", "read", "search", "search_count" -> count == 2;
            case "search_read" -> count == 3;
            case "read_group", "_read_group", "formatted_read_group",
                    "formatted_read_grouping_sets" -> count == 4;
            case "onchange" -> count == 3 || count == 4;
            case "name_search" -> count == 3 || count == 4;
            default -> true;
        };
        if (!ok)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid parameter count (" + count + ") on " + cls.getName());
        Class<?>[] params = method.getParameterTypes();
        switch (name) {
            case "create" -> requireMapParam(name, params, 0, cls);
            case "write" -> {
                requireListParam(name, params, 0, cls);
                requireMapParam(name, params, 1, cls);
            }
            case "unlink", "name_get" -> requireListParam(name, params, 0, cls);
            case "read" -> {
                requireListParam(name, params, 0, cls);
                requireListParam(name, params, 1, cls);
            }
            case "search", "search_count" -> {
                requireListParam(name, params, 0, cls);
                requireMapParam(name, params, 1, cls);
            }
            case "search_read" -> {
                requireListParam(name, params, 0, cls);
                requireListParam(name, params, 1, cls);
                requireMapParam(name, params, 2, cls);
            }
            case "read_group", "_read_group", "formatted_read_group",
                    "formatted_read_grouping_sets" -> {
                requireListParam(name, params, 0, cls);
                requireListParam(name, params, 1, cls);
                requireListParam(name, params, 2, cls);
                requireMapParam(name, params, 3, cls);
            }
            case "name_search" -> {
                requireStringParam(name, params, 0, cls);
                requireListParam(name, params, 1, cls);
                requireLimitParam(name, params, 2, cls);
                if (count == 4) requireStringParam(name, params, 3, cls);
            }
            case "copy" -> requireMapParam(name, params, 0, cls);
            case "default_get", "create_multi" -> requireListParam(name, params, 0, cls);
            case "name_create" -> requireStringParam(name, params, 0, cls);
            case "fields_get" -> {
                requireListParam(name, params, 0, cls);
                if (count == 2) requireListParam(name, params, 1, cls);
            }
            case "onchange" -> {
                if (count == 4) {
                    requireListParam(name, params, 0, cls);
                    requireMapParam(name, params, 1, cls);
                    requireListParam(name, params, 2, cls);
                    requireMapParam(name, params, 3, cls);
                } else {
                    requireMapParam(name, params, 0, cls);
                    requireStringParam(name, params, 1, cls);
                    requireMapParam(name, params, 2, cls);
                }
            }
            default -> { }
        }
        validateCrudReturn(name, method.getReturnType(), cls);
    }

    private static void validateCrudReturn(String name, Class<?> ret,
                                           Class<? extends Record<?>> cls) {
        boolean ok = switch (name) {
            case "create", "search_count" -> ret == int.class || ret == Integer.class
                    || ret == long.class || ret == Long.class || ret == Number.class;
            case "write", "unlink" -> ret == boolean.class || ret == Boolean.class;
            case "read", "search", "search_read", "read_group", "_read_group",
                    "formatted_read_group", "formatted_read_grouping_sets",
                    "name_get", "name_search", "name_create", "create_multi" ->
                    List.class.isAssignableFrom(ret);
            case "copy" -> List.class.isAssignableFrom(ret) || ret == int.class
                    || ret == Integer.class || ret == long.class || ret == Long.class
                    || ret == Number.class;
            case "default_get", "fields_get", "onchange" -> Map.class.isAssignableFrom(ret);
            default -> true;
        };
        if (!ok)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid return type " + ret.getName() + " on " + cls.getName());
    }

    private static void requireMapParam(String name, Class<?>[] params, int index,
                                        Class<? extends Record<?>> cls) {
        Class<?> type = params[index];
        if (type != Map.class)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid parameter type " + type.getName() + " at index "
                    + index + " (expected java.util.Map) on " + cls.getName());
    }

    private static void requireListParam(String name, Class<?>[] params, int index,
                                         Class<? extends Record<?>> cls) {
        Class<?> type = params[index];
        if (type != List.class)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid parameter type " + type.getName() + " at index "
                    + index + " (expected java.util.List) on " + cls.getName());
    }

    private static void requireStringParam(String name, Class<?>[] params, int index,
                                           Class<? extends Record<?>> cls) {
        Class<?> type = params[index];
        if (type != String.class)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid parameter type " + type.getName() + " at index "
                    + index + " (expected java.lang.String) on " + cls.getName());
    }

    private static void requireLimitParam(String name, Class<?>[] params, int index,
                                          Class<? extends Record<?>> cls) {
        Class<?> type = params[index];
        if (type != int.class && type != Integer.class)
            throw new IllegalArgumentException("CRUD base method " + name
                    + " has an invalid parameter type " + type.getName() + " at index "
                    + index + " (expected int) on " + cls.getName());
    }

    private static boolean hasModelDeclaration(Class<?> cls) {
        return declaredStaticAttribute(cls, "_name") || declaredStaticAttribute(cls, "_inherit");
    }

    private static boolean declaredStaticAttribute(Class<?> cls, String name) {
        try {
            return Modifier.isStatic(cls.getDeclaredField(name).getModifiers());
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    /** Model class plus non-model Java superclasses, most specific first. */
    private static List<Class<?>> inheritanceChain(Class<?> cls) {
        List<Class<?>> out = new ArrayList<>();
        out.add(cls);
        for (Class<?> c = cls.getSuperclass(); c != null && c != Record.class && c != Object.class;
             c = c.getSuperclass()) {
            if (hasModelDeclaration(c)) break;
            out.add(c);
        }
        return out;
    }

    private static Map<String, String> compileDelegates(Class<? extends Record<?>> cls,
                                                        String modelName, boolean abstractModel,
                                                        String[] entries) {
        if (entries == null || entries.length == 0) return Map.of();
        if (abstractModel)
            throw new IllegalArgumentException("abstract model cannot declare inherits: "
                    + modelName + " on " + cls.getName());
        Map<String, String> delegates = new LinkedHashMap<>();
        Set<String> fields = new HashSet<>();
        for (String entry : entries) {
            if (entry == null)
                throw new IllegalArgumentException("invalid inherits entry: null on " + cls.getName());
            String[] parts = entry.split(":", -1);
            if (parts.length != 2)
                throw new IllegalArgumentException("invalid inherits entry: " + entry
                        + " on " + cls.getName());
            String delegateModel = parts[0];
            String linkField = parts[1];
            if (!AddonCode.MODEL.matcher(delegateModel).matches())
                throw new IllegalArgumentException("invalid delegate model: " + entry
                        + " on " + cls.getName());
            if (!AddonCode.METHOD.matcher(linkField).matches())
                throw new IllegalArgumentException("invalid delegate field: " + entry
                        + " on " + cls.getName());
            if (delegates.containsKey(delegateModel))
                throw new IllegalArgumentException("duplicate delegate model: " + delegateModel
                        + " on " + cls.getName());
            if (!fields.add(linkField))
                throw new IllegalArgumentException("duplicate delegate field: " + linkField
                        + " on " + cls.getName());
            delegates.put(delegateModel, linkField);
        }
        return delegates;
    }

    private static Constraint compileConstraint(Class<? extends Record<?>> cls, String method,
                                                jodoo.core.model.Constraint ann) {
        String[] fields = ann.value();
        if (fields == null || fields.length == 0)
            throw new IllegalArgumentException("constraint must watch at least one field: "
                    + method + " on " + cls.getName());
        List<String> names = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String field : fields) {
            if (field == null || !AddonCode.METHOD.matcher(field).matches())
                throw new IllegalArgumentException("invalid constraint field: " + field
                        + " on " + cls.getName() + "." + method);
            if (!seen.add(field))
                throw new IllegalArgumentException("duplicate constraint field: " + field
                        + " on " + cls.getName() + "." + method);
            names.add(field);
        }
        return new Constraint(List.copyOf(names), method);
    }

    private static void validateClass(Class<? extends Record<?>> cls) {
        if (cls == null) throw new IllegalArgumentException("model class is required");
        if (!Modifier.isPublic(cls.getModifiers()))
            throw new IllegalArgumentException("model class must be public: " + cls.getName());
        if (cls.getEnclosingClass() != null) {
            if (!Modifier.isStatic(cls.getModifiers()))
                throw new IllegalArgumentException("nested model class must be static: " + cls.getName());
            for (Class<?> outer = cls.getEnclosingClass(); outer != null; outer = outer.getEnclosingClass())
                if (!Modifier.isPublic(outer.getModifiers()))
                    throw new IllegalArgumentException("enclosing class of model class must be public: "
                            + cls.getName());
        }
        Class<?> raw = cls;
        if (raw == Record.class || !Record.class.isAssignableFrom(raw))
            throw new IllegalArgumentException("model class must extend Record: " + cls.getName());
        if (cls.isInterface() || Modifier.isAbstract(cls.getModifiers()))
            throw new IllegalArgumentException("model class must be concrete: " + cls.getName());
        try {
            cls.getConstructor();
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException(
                    "model class must have a public no-argument constructor: " + cls.getName(), e);
        }
    }

    private static List<FieldDef> compileFields(Class<? extends Record<?>> cls) {
        List<FieldDef> out = new ArrayList<>();
        List<Class<?>> chain = new ArrayList<>(inheritanceChain(cls));
        java.util.Collections.reverse(chain);
        Map<String, Class<?>> declaredAt = new HashMap<>();
        for (Class<?> owner : chain) {
            for (java.lang.reflect.Field javaField : owner.getDeclaredFields()) {
                if (javaField.isSynthetic()) continue;
                if (!Modifier.isStatic(javaField.getModifiers())) continue;
                if (!Field.class.isAssignableFrom(javaField.getType())) continue;
                Object value;
                try {
                    javaField.setAccessible(true);
                    value = javaField.get(null);
                } catch (IllegalAccessException | RuntimeException e) {
                    throw new IllegalArgumentException("cannot read field descriptor "
                            + owner.getName() + "." + javaField.getName(), e);
                }
                if (!(value instanceof Field<?> descriptor))
                    throw new IllegalArgumentException("field descriptor is null: "
                            + owner.getName() + "." + javaField.getName());
                String name = javaField.getName();
                Class<?> previous = declaredAt.putIfAbsent(name, owner);
                if (previous != null)
                    throw new IllegalArgumentException("duplicate model field " + name
                            + " declared on " + owner.getName() + " and " + previous.getName()
                            + " in " + cls.getName());
                descriptor.bindName(name);
                out.add(descriptor.toDef(name));
            }
        }
        return out;
    }

    private static boolean isObjectMethod(String name) {
        return switch (name) {
            case "toString", "hashCode", "equals", "getClass", "clone",
                 "finalize", "notify", "notifyAll", "wait" -> true;
            default -> false;
        };
    }
}
