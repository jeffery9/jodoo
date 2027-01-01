package jodoo.core.orm;

import jodoo.core.meta.Method;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.lang.reflect.Modifier;

/**
 * Reflection adapters that project public Java model methods into existing
 * {@link Method} layers. Pure JDK reflection: no bytecode generation or proxies.
 * Internal plumbing for {@code jodoo.core.module.ModelClassCompiler}.
 */
public final class RecordAdapters {
    private static final ConcurrentHashMap<Class<? extends Record<?>>, Constructor<? extends Record<?>>>
            CONSTRUCTORS = new ConcurrentHashMap<>();

    private RecordAdapters() {}

    /** Compiled parameter metadata: JSON scalar, kwargs map, varargs tail, or typed model record/recordset. */
    private record ParamInfo(Class<?> rawType, boolean kwargs, boolean varargs,
                             boolean recordParam, boolean modelSetParam,
                             Class<? extends Record<?>> recordClass,
                             String modelName) {}

    /** Builds a RECORD layer that binds the concrete model class to the call recordset. */
    public static Method recordMethod(Class<? extends Record<?>> type, String modelName,
                                      java.lang.reflect.Method method) {
        ParamInfo[] infos = validate(type, method, false);
        Class<?>[] params = method.getParameterTypes();
        String label = modelName + "." + method.getName();
        boolean optionalOperator = isNameSearch(method);
        boolean onchange = isOnchange(method);
        boolean optionalAttributes = isFieldsGet(method);
        return (call, args) -> {
            Env env = Env.of(call.env);
            Record<?> record = newRecord(type);
            record.bind(env, modelName, call.ids, type);
            record.activeCall(call);
            try {
                Object[] converted = convert(label, params, infos, args, false, env,
                        optionalOperator, onchange, optionalAttributes);
                return method.invoke(record, converted);
            } catch (InvocationTargetException e) {
                throw unwrap(e);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot access " + label, e);
            } finally {
                record.activeCall(null);
            }
        };
    }

    /** Builds a MODEL layer that injects {@code Env} as the first argument. */
    public static Method modelMethod(Class<? extends Record<?>> type, String modelName,
                                     java.lang.reflect.Method method) {
        ParamInfo[] infos = validate(type, method, true);
        Class<?>[] params = method.getParameterTypes();
        String label = modelName + "." + method.getName();
        boolean optionalOperator = isNameSearch(method);
        boolean onchange = isOnchange(method);
        boolean optionalAttributes = isFieldsGet(method);
        return (call, args) -> {
            Env env = Env.of(call.env);
            try {
                Object[] converted = convert(label, params, infos, args, true, env,
                        optionalOperator, onchange, optionalAttributes);
                return method.invoke(null, converted);
            } catch (InvocationTargetException e) {
                throw unwrap(e);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("cannot access " + label, e);
            }
        };
    }

    private static boolean isNameSearch(java.lang.reflect.Method method) {
        return "name_search".equals(method.getName()) || "nameSearch".equals(method.getName());
    }

    private static boolean isOnchange(java.lang.reflect.Method method) {
        return "onchange".equals(method.getName());
    }

    private static boolean isFieldsGet(java.lang.reflect.Method method) {
        return "fields_get".equals(method.getName()) || "fieldsGet".equals(method.getName());
    }

    static Record<?> newRecord(Class<? extends Record<?>> type) {
        if (type == null) throw new IllegalArgumentException("record class is required");
        try {
            Constructor<? extends Record<?>> ctor = CONSTRUCTORS.get(type);
            if (ctor == null) {
                ctor = type.getConstructor();
                CONSTRUCTORS.putIfAbsent(type, ctor);
            }
            return ctor.newInstance();
        } catch (NoSuchMethodException e) {
            throw new IllegalArgumentException("model class must have a public no-argument constructor: "
                    + type.getName(), e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            if (cause instanceof Error err) throw err;
            throw new IllegalStateException("cannot instantiate model class " + type.getName(), cause);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot instantiate model class " + type.getName(), e);
        }
    }

    private static ParamInfo[] validate(Class<? extends Record<?>> type,
                                        java.lang.reflect.Method method, boolean staticKind) {
        if (type == null || method == null)
            throw new IllegalArgumentException("model class and method are required");
        if (!Modifier.isPublic(type.getModifiers()))
            throw new IllegalArgumentException("model class must be public: " + type.getName());
        if (!Modifier.isPublic(method.getModifiers()))
            throw new IllegalArgumentException("model method must be public: "
                    + type.getName() + "." + method.getName());
        boolean isStatic = Modifier.isStatic(method.getModifiers());
        if (isStatic != staticKind)
            throw new IllegalArgumentException("model method visibility mismatch: "
                    + type.getName() + "." + method.getName());
        if (!Modifier.isPublic(method.getDeclaringClass().getModifiers()))
            method.trySetAccessible();
        Class<?>[] params = method.getParameterTypes();
        if (staticKind && (params.length == 0 || params[0] != Env.class))
            throw new IllegalArgumentException("model method " + type.getName() + "."
                    + method.getName() + " must take Env as its first parameter");
        return paramInfos(type, method, staticKind);
    }

    private static ParamInfo[] paramInfos(Class<? extends Record<?>> type,
                                          java.lang.reflect.Method method, boolean staticKind) {
        Class<?>[] params = method.getParameterTypes();
        Type[] genericTypes = method.getGenericParameterTypes();
        Annotation[][] parameterAnnotations = method.getParameterAnnotations();
        ParamInfo[] infos = new ParamInfo[params.length];
        int start = staticKind ? 1 : 0;
        for (int i = 0; i < params.length; i++) {
            if (i < start) {
                infos[i] = new ParamInfo(params[i], false, false, false, false, null, null);
                continue;
            }
            boolean kwargs = false;
            for (Annotation annotation : parameterAnnotations[i]) {
                if (!(annotation instanceof jodoo.core.model.Kwargs)) continue;
                if (i != params.length - 1)
                    throw new IllegalArgumentException("@Kwargs must be the trailing parameter: "
                            + method.getName() + " on " + method.getDeclaringClass().getName());
                if (params[i] != Map.class)
                    throw new IllegalArgumentException("@Kwargs parameter must be a Map: "
                            + method.getName() + " on " + method.getDeclaringClass().getName());
                kwargs = true;
            }
            Class<?> param = params[i];
            if (kwargs) {
                infos[i] = new ParamInfo(param, true, false, false, false, null, null);
            } else if (i == params.length - 1 && param == Object[].class && method.isVarArgs()) {
                infos[i] = new ParamInfo(param, false, true, false, false, null, null);
            } else if (param == ModelSet.class) {
                Class<? extends Record<?>> modelClass = modelSetType(genericTypes[i], method, i);
                infos[i] = new ParamInfo(param, false, false, false, true, modelClass,
                        modelName(modelClass));
            } else if (param != Record.class && Record.class.isAssignableFrom(param)) {
                @SuppressWarnings("unchecked")
                Class<? extends Record<?>> recordClass = (Class<? extends Record<?>>) param;
                String modelName = modelName(recordClass);
                if (modelName == null)
                    throw new IllegalArgumentException("typed record parameter must be a model class: "
                            + recordClass.getName() + " on " + method.getName());
                infos[i] = new ParamInfo(param, false, false, true, false, recordClass, modelName);
            } else if (supported(param)) {
                infos[i] = new ParamInfo(param, false, false, false, false, null, null);
            } else {
                throw new IllegalArgumentException("unsupported parameter type "
                        + param.getName() + " on model method " + type.getName()
                        + "." + method.getName());
            }
        }
        return infos;
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Record<?>> modelSetType(Type genericType,
                                                            java.lang.reflect.Method method, int index) {
        if (!(genericType instanceof ParameterizedType pt)
                || pt.getActualTypeArguments().length != 1
                || !(pt.getActualTypeArguments()[0] instanceof Class<?> raw)
                || raw == Record.class || !Record.class.isAssignableFrom(raw))
            throw new IllegalArgumentException("ModelSet parameter requires a typed model class: "
                    + genericType.getTypeName() + " on " + method.getName());
        Class<? extends Record<?>> modelClass = (Class<? extends Record<?>>) raw;
        String name = modelName(modelClass);
        if (name == null)
            throw new IllegalArgumentException("ModelSet parameter requires a model class: "
                    + modelClass.getName() + " on " + method.getName());
        return modelClass;
    }

    private static String modelName(Class<? extends Record<?>> type) {
        return jodoo.core.model.ModelAttributes.modelName(type);
    }

    private static boolean supported(Class<?> type) {
        return type == String.class
                || type == boolean.class || type == Boolean.class
                || type == int.class || type == Integer.class
                || type == long.class || type == Long.class
                || type == double.class || type == Double.class
                || type == List.class || type == Map.class || type == Object.class;
    }

    private static Object[] convert(String label, Class<?>[] params, ParamInfo[] infos,
                                    Object[] rawArgs, boolean staticKind, Env env,
                                    boolean optionalOperator, boolean onchange,
                                    boolean optionalAttributes) {
        Object[] args = rawArgs == null ? new Object[0] : rawArgs;
        int start = staticKind ? 1 : 0;
        int total = params.length - start;
        if (onchange) args = adaptOnchange(args, total);
        if (optionalAttributes) {
            if (total == 1 && args.length == 2) args = new Object[] { args[0] };
            else if (total == 2 && args.length == 1) args = new Object[] { args[0], null };
        }
        int kwargsIndex = -1;
        for (int i = 0; i < infos.length; i++) if (infos[i].kwargs()) kwargsIndex = i;
        boolean varargs = total > 0 && infos[infos.length - 1].varargs();
        if (kwargsIndex >= 0) {
            int positional = total - 1;
            if (args.length == positional) {
                Object[] padded = new Object[total];
                System.arraycopy(args, 0, padded, 0, positional);
                padded[positional] = new LinkedHashMap<String, Object>();
                args = padded;
            } else if (args.length != total) {
                throw new IllegalArgumentException(label + " expects " + positional
                        + " argument(s), got " + args.length);
            }
        } else if (varargs) {
            if (args.length < total - 1)
                throw new IllegalArgumentException(label + " expects at least "
                        + (total - 1) + " argument(s), got " + args.length);
        } else if (args.length != total) {
            if (optionalOperator && total == 3 && args.length == 4) {
                args = Arrays.copyOf(args, 3);
            } else if (optionalOperator && total == 4 && args.length == 3) {
                Object[] padded = Arrays.copyOf(args, 4);
                padded[3] = "ilike";
                args = padded;
            } else {
                throw new IllegalArgumentException(label + " expects " + total
                        + " argument(s), got " + args.length);
            }
        }
        Object[] converted = new Object[params.length];
        if (staticKind) converted[0] = env;
        for (int i = start; i < params.length; i++) {
            if (infos[i].varargs()) {
                int offset = i - start;
                Object[] tail = new Object[args.length - offset];
                for (int j = 0; j < tail.length; j++) {
                    Object arg = args[offset + j];
                    if (!isJsonValue(arg)) throw badArg(label, offset + j, Object.class, arg);
                    tail[j] = arg;
                }
                converted[i] = tail;
                continue;
            }
            converted[i] = convertArg(label, i - start, infos[i], args[i - start], env);
        }
        return converted;
    }

    /**
     * Adapts onchange layer arguments between the canonical four-argument
     * {@code (ids, changes, field_names, fields_spec)} form and the legacy
     * three-argument {@code (values, field_name, field_onchange)} form.
     */
    private static Object[] adaptOnchange(Object[] args, int total) {
        if (total == 3 && args.length == 4)
            return new Object[] { args[1], OnchangeService.joinFieldNames(args[2]), args[3] };
        if (total == 4 && args.length == 3)
            return new Object[] { List.of(), args[0], OnchangeService.fieldNames(args[1]), args[2] };
        return args;
    }

    private static Object convertArg(String label, int index, ParamInfo info,
                                     Object arg, Env env) {
        Class<?> param = info.rawType();
        if (info.kwargs()) {
            if (arg == null) return new LinkedHashMap<String, Object>();
            if (arg instanceof Map<?, ?>) return arg;
            throw badArg(label, index, param, arg);
        }
        if (info.recordParam()) return convertRecord(label, index, info, arg, env);
        if (info.modelSetParam()) return convertModelSet(label, index, info, arg, env);
        if (param == Object.class) {
            if (isJsonValue(arg)) return arg;
            throw badArg(label, index, param, arg);
        }
        if (param == String.class) {
            if (arg == null) return null;
            if (arg instanceof String s) return s;
            throw badArg(label, index, param, arg);
        }
        boolean wrapper = param == Boolean.class || param == Integer.class
                || param == Long.class || param == Double.class;
        if (arg == null) {
            if (wrapper || param == List.class || param == Map.class) return null;
            throw badArg(label, index, param, null);
        }
        if (param == boolean.class || param == Boolean.class) {
            if (arg instanceof Boolean b) return b;
            if (arg instanceof String s) {
                String v = s.trim();
                if ("true".equalsIgnoreCase(v)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(v)) return Boolean.FALSE;
            }
            if (arg instanceof Number n) {
                BigDecimal bd = decimal(n, label, index, param, arg);
                if (bd.compareTo(BigDecimal.ZERO) == 0) return Boolean.FALSE;
                if (bd.compareTo(BigDecimal.ONE) == 0) return Boolean.TRUE;
            }
            throw badArg(label, index, param, arg);
        }
        if (param == int.class || param == Integer.class) {
            if (arg instanceof Number n) return exactInt(n, label, index, param, arg);
            if (arg instanceof String s) {
                try { return java.lang.Integer.parseInt(s.trim()); }
                catch (NumberFormatException e) { throw badArg(label, index, param, arg); }
            }
            throw badArg(label, index, param, arg);
        }
        if (param == long.class || param == Long.class) {
            if (arg instanceof Number n) return exactLong(n, label, index, param, arg);
            if (arg instanceof String s) {
                try { return java.lang.Long.parseLong(s.trim()); }
                catch (NumberFormatException e) { throw badArg(label, index, param, arg); }
            }
            throw badArg(label, index, param, arg);
        }
        if (param == double.class || param == Double.class) {
            if (arg instanceof Number n) {
                if (n instanceof Double d && !Double.isFinite(d)) throw badArg(label, index, param, arg);
                if (n instanceof Float f && !Float.isFinite(f)) throw badArg(label, index, param, arg);
                double d = n.doubleValue();
                if (!Double.isFinite(d)) throw badArg(label, index, param, arg);
                return d;
            }
            if (arg instanceof String s) {
                try {
                    double d = java.lang.Double.parseDouble(s.trim());
                    if (!Double.isFinite(d)) throw badArg(label, index, param, arg);
                    return d;
                } catch (NumberFormatException e) { throw badArg(label, index, param, arg); }
            }
            throw badArg(label, index, param, arg);
        }
        if (param == List.class) {
            if (arg instanceof List<?>) return arg;
            throw badArg(label, index, param, arg);
        }
        if (param == Map.class) {
            if (arg instanceof Map<?, ?>) return arg;
            throw badArg(label, index, param, arg);
        }
        throw badArg(label, index, param, arg);
    }

    private static Object convertRecord(String label, int index, ParamInfo info,
                                        Object arg, Env env) {
        Class<?> param = info.rawType();
        if (arg == null) return null;
        if (arg instanceof Record<?> rec) {
            if (rec.boundEnv() != env)
                throw new IllegalArgumentException(label + ": argument " + index
                        + " record belongs to a different Env");
            if (!info.modelName().equals(rec.modelName()))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects " + info.modelName() + " record but got " + rec.modelName());
            if (!info.recordClass().isInstance(rec))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects " + info.recordClass().getSimpleName()
                        + " but got " + rec.getClass().getSimpleName());
            return rec;
        }
        if (arg instanceof Number n) {
            int id = exactInt(n, label, index, param, arg);
            if (id <= 0) throw badArg(label, index, param, arg);
            return bindRecord(info, env, List.of(id));
        }
        if (arg instanceof List<?> list) {
            List<Integer> ids = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Number n)) throw badArg(label, index, param, arg);
                int id = exactInt(n, label, index, param, arg);
                if (id <= 0) throw badArg(label, index, param, arg);
                ids.add(id);
            }
            return bindRecord(info, env, List.copyOf(ids));
        }
        throw badArg(label, index, param, arg);
    }

    private static Record<?> bindRecord(ParamInfo info, Env env, List<Integer> ids) {
        Record<?> record = newRecord(info.recordClass());
        record.bind(env, info.modelName(), ids, info.recordClass());
        return record;
    }

    private static Object convertModelSet(String label, int index, ParamInfo info,
                                          Object arg, Env env) {
        Class<?> param = info.rawType();
        if (arg == null) return null;
        if (arg instanceof ModelSet<?> set) {
            if (set.env() != env)
                throw new IllegalArgumentException(label + ": argument " + index
                        + " ModelSet belongs to a different Env");
            if (!info.modelName().equals(set.modelName()))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects " + info.modelName() + " ModelSet but got " + set.modelName());
            if (!info.recordClass().equals(set.modelClass()))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects ModelSet<" + info.recordClass().getSimpleName()
                        + "> but got " + set.modelClass().getSimpleName());
            return set;
        }
        if (arg instanceof Record<?> rec) {
            if (rec.boundEnv() != env)
                throw new IllegalArgumentException(label + ": argument " + index
                        + " record belongs to a different Env");
            if (!info.modelName().equals(rec.modelName()))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects " + info.modelName() + " record but got " + rec.modelName());
            if (!info.recordClass().isInstance(rec))
                throw new IllegalArgumentException(label + ": argument " + index
                        + " expects " + info.recordClass().getSimpleName()
                        + " but got " + rec.getClass().getSimpleName());
            return modelSetOf(info.recordClass(), env, info.modelName());
        }
        throw badArg(label, index, param, arg);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ModelSet<?> modelSetOf(Class<? extends Record<?>> type, Env env, String modelName) {
        return new ModelSet(env, type, modelName);
    }

    private static BigDecimal decimal(Number n, String label, int index, Class<?> param, Object arg) {
        if (n instanceof Double d && !Double.isFinite(d)) throw badArg(label, index, param, arg);
        if (n instanceof Float f && !Float.isFinite(f)) throw badArg(label, index, param, arg);
        try {
            return n instanceof BigDecimal b ? b : new BigDecimal(n.toString());
        } catch (NumberFormatException e) {
            throw badArg(label, index, param, arg);
        }
    }

    private static int exactInt(Number n, String label, int index, Class<?> param, Object arg) {
        try {
            return decimal(n, label, index, param, arg).intValueExact();
        } catch (ArithmeticException e) {
            throw badArg(label, index, param, arg);
        }
    }

    private static long exactLong(Number n, String label, int index, Class<?> param, Object arg) {
        try {
            return decimal(n, label, index, param, arg).longValueExact();
        } catch (ArithmeticException e) {
            throw badArg(label, index, param, arg);
        }
    }

    private static boolean isJsonValue(Object v) {
        if (v == null || v instanceof String || v instanceof Boolean || v instanceof Number)
            return v == null || !(v instanceof Double d) || Double.isFinite(d);
        if (v instanceof List<?> list) {
            for (Object item : list) if (!isJsonValue(item)) return false;
            return true;
        }
        if (v instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!(e.getKey() instanceof String)) return false;
                if (!isJsonValue(e.getValue())) return false;
            }
            return true;
        }
        return false;
    }

    private static IllegalArgumentException badArg(String label, int index,
                                                  Class<?> param, Object arg) {
        return new IllegalArgumentException(label + ": argument " + index + " expects "
                + param.getSimpleName() + " but got "
                + (arg == null ? "null" : arg.getClass().getSimpleName()));
    }

    private static Exception unwrap(InvocationTargetException e) {
        Throwable cause = e.getCause();
        if (cause instanceof Exception ex) return ex;
        if (cause instanceof Error err) throw err;
        return new IllegalStateException("model method invocation failed", cause);
    }
}
