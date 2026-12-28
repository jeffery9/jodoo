package jodoo.core.orm;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable Odoo x2many write command (codes 0-6), usable through typed
 * factories, Odoo command tuples/arrays, and existing list/map RPC payloads.
 *
 * <pre>
 * 0 create(values)     1 update(id, values)   2 delete(id)
 * 3 unlink(id)         4 link(ids...)         5 clear()
 * 6 set(ids...)
 * </pre>
 */
public final class Command {
    public static final int CREATE = 0;
    public static final int UPDATE = 1;
    public static final int DELETE = 2;
    public static final int UNLINK = 3;
    public static final int LINK = 4;
    public static final int CLEAR = 5;
    public static final int SET = 6;

    private final int code;
    private final Map<String, Object> values;
    private final List<Integer> ids;
    private final int id;
    private final Env recordEnv;
    private final String recordModel;

    private Command(int code, Map<String, Object> values, List<Integer> ids, int id,
                    Env recordEnv, String recordModel) {
        this.code = code;
        this.values = values;
        this.ids = ids;
        this.id = id;
        this.recordEnv = recordEnv;
        this.recordModel = recordModel;
    }

    public int code() { return code; }
    public Map<String, Object> values() { return values; }
    public int id() { return id; }
    public List<Integer> ids() { return ids; }

    public static Command create(Map<String, Object> values) {
        Map<String, Object> copy = copyValues(values, "create");
        return new Command(CREATE, copy, List.of(), 0, null, null);
    }

    public static Command update(int id, Map<String, Object> values) {
        requireId(id, "update");
        Map<String, Object> copy = copyValues(values, "update");
        return new Command(UPDATE, copy, List.of(), id, null, null);
    }

    public static Command delete(int id) {
        requireId(id, "delete");
        return new Command(DELETE, Map.of(), List.of(), id, null, null);
    }

    public static Command unlink(int id) {
        requireId(id, "unlink");
        return new Command(UNLINK, Map.of(), List.of(), id, null, null);
    }

    public static Command link(int... ids) {
        List<Integer> list = intIds(ids, true, "link");
        return new Command(LINK, Map.of(), list, 0, null, null);
    }

    public static Command link(List<Integer> ids) {
        List<Integer> list = intIds(ids, true, "link");
        return new Command(LINK, Map.of(), list, 0, null, null);
    }

    /** Links records of a matching model from the same Env. */
    public static Command link(Record<?> records) {
        if (records == null) throw new IllegalArgumentException("link records are required");
        List<Integer> list = records.ids();
        if (list.isEmpty()) throw new IllegalArgumentException("command requires target ids");
        return new Command(LINK, Map.of(), list, 0,
                records.boundEnv(), records.modelName());
    }

    public static Command clear() {
        return new Command(CLEAR, Map.of(), List.of(), 0, null, null);
    }

    public static Command set(int... ids) {
        List<Integer> list = intIds(ids, false, "set");
        return new Command(SET, Map.of(), list, 0, null, null);
    }

    public static Command set(List<Integer> ids) {
        List<Integer> list = intIds(ids, false, "set");
        return new Command(SET, Map.of(), list, 0, null, null);
    }

    /** Replaces the relation with the given records (same Env and model enforced). */
    public static Command set(Record<?> records) {
        if (records == null) throw new IllegalArgumentException("set records are required");
        return new Command(SET, Map.of(), records.ids(), 0,
                records.boundEnv(), records.modelName());
    }

    /** Parses a typed command or an Odoo command tuple/array (code 0-6). */
    public static Command from(Object raw) {
        if (raw instanceof Command command) return command;
        if (raw == null) throw new IllegalArgumentException("x2many command is required");
        if (!(raw instanceof List<?> tuple))
            throw new IllegalArgumentException("invalid x2many command: " + raw);
        if (tuple.isEmpty() || !(tuple.get(0) instanceof Number n))
            throw new IllegalArgumentException("invalid x2many command: " + raw);
        int code = exactInt(n, "x2many command code");
        switch (code) {
            case CREATE -> {
                requireArity(tuple, 2, code);
                return create(valuesArg(tuple.get(1), code));
            }
            case UPDATE -> {
                requireArity(tuple, 3, code);
                return update(idArg(tuple.get(1), code), valuesArg(tuple.get(2), code));
            }
            case DELETE -> {
                requireArity(tuple, 2, code);
                return delete(idArg(tuple.get(1), code));
            }
            case UNLINK -> {
                requireArity(tuple, 2, code);
                return unlink(idArg(tuple.get(1), code));
            }
            case LINK -> {
                requireArity(tuple, 2, code);
                Object arg = tuple.get(1);
                if (arg instanceof Number num) return link(exactInt(num, "link id"));
                if (arg instanceof Collection<?> col) return link(listIds(col, true, "link"));
                throw new IllegalArgumentException("invalid link command target: " + arg);
            }
            case CLEAR -> {
                requireArity(tuple, 1, code);
                return clear();
            }
            case SET -> {
                requireArity(tuple, 3, code);
                if (!(tuple.get(1) instanceof Number z) || exactInt(z, "set model id") != 0)
                    throw new IllegalArgumentException("invalid set command: " + raw);
                Object arg = tuple.get(2);
                if (!(arg instanceof Collection<?> col))
                    throw new IllegalArgumentException("invalid set command ids: " + arg);
                return set(listIds(col, false, "set"));
            }
            default -> throw new IllegalArgumentException("unknown x2many command code: " + code);
        }
    }

    void checkTarget(Env env, String targetModel, String fieldLabel) {
        if (recordEnv != null && recordEnv != env)
            throw new IllegalArgumentException("command record belongs to a different Env for "
                    + fieldLabel);
        if (recordModel != null && !recordModel.equals(targetModel))
            throw new IllegalArgumentException("command record model " + recordModel
                    + " does not match comodel " + targetModel + " for " + fieldLabel);
    }

    private static void requireArity(List<?> tuple, int arity, int code) {
        if (tuple.size() != arity)
            throw new IllegalArgumentException("x2many command " + code + " expects "
                    + (arity - 1) + " argument(s), got " + (tuple.size() - 1));
    }

    private static int idArg(Object raw, int code) {
        if (raw instanceof Number n) return exactInt(n, "command " + code + " id");
        throw new IllegalArgumentException("command " + code + " expects a record id, got " + raw);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> valuesArg(Object raw, int code) {
        if (!(raw instanceof Map<?, ?> map))
            throw new IllegalArgumentException("command " + code + " expects a value map, got " + raw);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet()) {
            if (e.getKey() == null)
                throw new IllegalArgumentException("command " + code + " value key is required");
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static Map<String, Object> copyValues(Map<String, Object> values, String label) {
        if (values == null)
            throw new IllegalArgumentException(label + " command values are required");
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) values).entrySet()) {
            if (e.getKey() == null)
                throw new IllegalArgumentException(label + " command value key is required");
            copy.put(String.valueOf(e.getKey()), e.getValue());
        }
        return java.util.Collections.unmodifiableMap(copy);
    }

    private static void requireId(int id, String label) {
        if (id <= 0) throw new IllegalArgumentException(label + " command id must be positive: " + id);
    }

    private static int exactInt(Number n, String label) {
        try {
            return new java.math.BigDecimal(n.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("invalid " + label + ": " + n);
        }
    }

    private static List<Integer> intIds(int[] raw, boolean nonEmpty, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " ids are required");
        List<Integer> out = new ArrayList<>(raw.length);
        for (int id : raw) {
            if (id <= 0) throw new IllegalArgumentException(label + " id must be positive: " + id);
            out.add(id);
        }
        if (nonEmpty && out.isEmpty())
            throw new IllegalArgumentException("command requires target ids");
        return List.copyOf(out);
    }

    private static List<Integer> intIds(List<Integer> raw, boolean nonEmpty, String label) {
        if (raw == null) throw new IllegalArgumentException(label + " ids are required");
        return listIds(raw, nonEmpty, label);
    }

    private static List<Integer> listIds(Collection<?> raw, boolean nonEmpty, String label) {
        List<Integer> out = new ArrayList<>(raw.size());
        for (Object o : raw) {
            if (!(o instanceof Number n))
                throw new IllegalArgumentException(label + " ids must be integers: " + o);
            int id = exactInt(n, label + " id");
            if (id <= 0) throw new IllegalArgumentException(label + " id must be positive: " + id);
            out.add(id);
        }
        if (nonEmpty && out.isEmpty())
            throw new IllegalArgumentException("command requires target ids");
        return List.copyOf(out);
    }
}
