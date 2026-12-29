package jodoo.core.orm;

import jodoo.core.expr.Values;
import jodoo.core.expr.Domain;
import jodoo.core.meta.Call;
import jodoo.core.meta.FieldType;
import jodoo.core.model.Field;
import jodoo.core.model.ReferenceValue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.function.Predicate;

/**
 * Typed developer recordset base: an immutable view of one model recordset
 * bound to an {@link Env}. Subclasses are the model classes compiled
 * by {@code jodoo.core.module.ModelClassCompiler}; the public no-argument
 * constructor is used only to create short-lived bound views.
 *
 * @param <T> concrete model class
 */
public abstract class Record<T extends Record<T>> implements Iterable<T> {
    private Env env;
    private String modelName;
    private List<Integer> ids = List.of();
    private Class<? extends Record<?>> viewType;
    private Call activeCall;

    protected Record() {}

    final void bind(Env env, String modelName, List<Integer> ids,
                    Class<? extends Record<?>> viewType) {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (modelName == null || modelName.isBlank())
            throw new IllegalArgumentException("model name is required");
        this.env = env;
        this.modelName = modelName;
        this.ids = ids == null ? List.of() : List.copyOf(ids);
        this.viewType = viewType;
    }

    final void activeCall(Call call) { this.activeCall = call; }

    final Env boundEnv() { return requireBound(); }

    final String modelName() { return requireModel(); }

    private Env requireBound() {
        if (env == null)
            throw new IllegalStateException(getClass().getName()
                    + " is not bound to an Env; obtain records from env.of(Model.class)");
        return env;
    }

    private String requireModel() {
        if (modelName == null)
            throw new IllegalStateException(getClass().getName() + " is not bound to a model");
        return modelName;
    }

    /** Bound execution environment (same instance used to create this recordset). */
    public final Env env() { return requireBound(); }

    /** Immutable snapshot of the recordset ids in caller order. */
    public final List<Integer> ids() {
        requireBound();
        return ids;
    }

    /** The single id of a one-record recordset (Odoo {@code ensure_one}). */
    public final int id() {
        requireBound();
        if (ids.size() != 1)
            throw new IllegalStateException("recordset must contain exactly one record, got "
                    + ids.size());
        return ids.get(0);
    }

    /** Odoo {@code ensure_one}: same singleton rule and error as {@link #id()}. */
    public final int ensureOne() { return id(); }

    private void requireSingletonValue(String label) {
        requireBound();
        if (ids.size() != 1)
            throw new IllegalStateException(label + " requires a single record, got "
                    + ids.size());
    }

    public final int count() {
        requireBound();
        return ids.size();
    }

    public final boolean isEmpty() { return ids.isEmpty(); }

    /**
     * Reads a field from the first record; returns null on an empty recordset.
     * Multi-record compatibility accessor: use {@link #mapped(Field)} for
     * all values or {@link #ensureOne()} to guard the singleton.
     */
    @SuppressWarnings("unchecked")
    public final <F> F get(Field<F> field) {
        if (field == null) throw new IllegalArgumentException("field is required");
        Env env = requireBound();
        String fieldName = field.name();
        if (ids.isEmpty()) return null;
        String model = requireModel();
        if (env.readOverrideActive(model)) return (F) convert(field.type(), fieldName,
                env.read(model, ids.get(0), fieldName));
        int id = ids.get(0);
        Object over;
        try {
            over = CrudMethods.invoke(env, model, "read",
                    List.of(id), List.of(id), List.of(fieldName));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + ".read failed", e);
        }
        Object raw;
        if (over == CrudMethods.PASSTHROUGH) {
            raw = env.read(model, id, fieldName);
        } else {
            if (!(over instanceof List<?> rows))
                throw new IllegalArgumentException("read must return a list of row maps");
            if (rows.isEmpty()) {
                raw = null;
            } else {
                Object first = rows.get(0);
                if (!(first instanceof Map<?, ?> row))
                    throw new IllegalArgumentException("read returned a non-map row");
                raw = row.get(fieldName);
            }
        }
        return (F) convert(field.type(), fieldName, raw);
    }

    /**
     * Reads a field directly from the ORM layer, bypassing any CRUD read override.
     * Multi-record compatibility accessor: reads the first record.
     */
    @SuppressWarnings("unchecked")
    public final <F> F getRaw(Field<F> field) {
        if (field == null) throw new IllegalArgumentException("field is required");
        Env env = requireBound();
        if (ids.isEmpty()) return null;
        String fieldName = field.name();
        return (F) convert(field.type(), fieldName,
                env.read(requireModel(), ids.get(0), fieldName));
    }

    /** Keeps ids that still exist in the store, preserving order. */
    public final T exists() {
        Env env = requireBound();
        if (ids.isEmpty()) return viewOf(List.of());
        Map<Integer, Map<String, Object>> rows = env.store.getAll(requireModel(), ids);
        List<Integer> out = new ArrayList<>();
        for (int id : ids) if (rows.get(id) != null) out.add(id);
        return viewOf(out);
    }

    /** Keeps records whose single-record view satisfies the predicate. */
    public final T filtered(Predicate<T> predicate) {
        if (predicate == null) throw new IllegalArgumentException("predicate is required");
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            if (predicate.test(viewOf(List.of(id)))) out.add(id);
        }
        return viewOf(out);
    }

    /** Keeps records matching an Odoo domain, preserving order. */
    public final T filteredDomain(List<Object> domain) {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        Env env = requireBound();
        String model = requireModel();
        List<Integer> out = new ArrayList<>();
        for (int id : ids)
            if (Domain.match(env, model, id, domain)) out.add(id);
        return viewOf(out);
    }

    /** Reads one field per record through the read path; relational fields flatten to ids. */
    public final <F> List<Object> mapped(Field<F> field) {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (ids.isEmpty()) return List.of();
        String name = field.name();
        List<Map<String, Object>> rows;
        try {
            rows = read(name);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(requireModel() + ".read failed", e);
        }
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object value = row.get(name);
            if (field.type().isRelational()) out.addAll(Values.idsOf(value));
            else out.add(value);
        }
        return out;
    }

    /** Sorts the recordset by an explicit order clause (id ascending tie-break). */
    public final T sorted(String order) {
        Env env = requireBound();
        List<Integer> sorted = Query.of().order(order).select(env, requireModel(), ids);
        return viewOf(sorted);
    }

    public final T union(T other) {
        requireSame(other, "union");
        List<Integer> out = new ArrayList<>(ids);
        for (int id : other.ids()) if (!out.contains(id)) out.add(id);
        return viewOf(out);
    }

    public final T subtract(T other) {
        requireSame(other, "subtract");
        List<Integer> out = new ArrayList<>(ids);
        out.removeAll(other.ids());
        return viewOf(out);
    }

    public final T intersect(T other) {
        requireSame(other, "intersect");
        List<Integer> out = new ArrayList<>(ids);
        out.retainAll(other.ids());
        return viewOf(out);
    }

    /** Duplicates the recordset (all records) without default overrides. */
    public final T copy() throws Exception { return copy(Map.of()); }

    /**
     * Duplicates the recordset through the CRUD {@code copy} method layer,
     * applying defaults overrides and {@code Field.copy} semantics.
     */
    public final T copy(Map<String, Object> defaults) throws Exception {
        Env env = requireBound();
        if (ids.isEmpty()) return viewOf(List.of());
        Map<String, Object> overrides = defaults == null ? Map.of() : defaults;
        String model = requireModel();
        Object result;
        try {
            result = CrudMethods.invoke(env, model, "copy", ids, overrides);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + ".copy failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH)
            return viewOf(env.copy(model, ids, overrides));
        return viewOf(CrudMethods.copyIds(model, result));
    }

    /**
     * Warms the existing read path/cache for the given fields without persisting
     * and returns this typed recordset.
     */
    public final T fetch(String... fields) throws Exception {
        Env env = requireBound();
        if (!ids.isEmpty()) read(fields == null ? new String[0] : fields);
        return viewOf(ids);
    }

    /**
     * Invokes a model method with positional arguments and named kwargs;
     * non-empty kwargs require a trailing {@code @Kwargs} map parameter.
     */
    public final Object callKw(String method, List<?> args, Map<String, Object> kw)
            throws Exception {
        if (method == null || method.isBlank())
            throw new IllegalArgumentException("method name is required");
        Env env = requireBound();
        return env.invokeKw(requireModel(), ids, method,
                args == null ? List.of() : args, kw == null ? Map.of() : kw);
    }

    /** Reads a many2one field as its typed comodel record; null when unset or empty. */
    public final <R extends Record<R>> R getMany2one(Field<Integer> field) {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (field.type() != FieldType.MANY2ONE)
            throw new IllegalArgumentException(field.name() + " is not a many2one field");
        Env env = requireBound();
        if (ids.isEmpty()) return null;
        Integer id = get(field);
        if (id == null) return null;
        String comodelName = field.comodel();
        if (comodelName == null || !env.recordExists(comodelName, id))
            throw new IllegalArgumentException("missing " + comodelName + " record #" + id);
        ModelSet<R> comodel = comodelSet(env, field);
        return comodel.browse(id);
    }

    /** Reads any relation field as a typed comodel recordset (empty when unset). */
    public final <R extends Record<R>> R related(Field<?> field) {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (!field.type().isRelational())
            throw new IllegalArgumentException(field.name() + " is not a relation field");
        Env env = requireBound();
        if (ids.isEmpty()) return Record.<R>comodelSet(env, field).browse(List.of());
        Object raw = get(field);
        List<Integer> relIds = Values.idsOf(raw);
        String comodelName = field.comodel();
        for (int id : relIds)
            if (comodelName == null || !env.recordExists(comodelName, id))
                throw new IllegalArgumentException("missing " + comodelName + " record #" + id);
        return Record.<R>comodelSet(env, field).browse(relIds);
    }

    @SuppressWarnings("unchecked")
    private static <R extends Record<R>> ModelSet<R> comodelSet(Env env, Field<?> field) {
        Class<?> raw = field.comodelClass();
        if (raw == null || !Record.class.isAssignableFrom(raw) || raw == Record.class)
            throw new IllegalArgumentException(field.name() + " has no typed comodel class");
        return env.of((Class<R>) raw);
    }

    /**
     * Writes one field to every id in the recordset through the CRUD write chain.
     * Multi-record compatibility accessor: {@code set} writes all records.
     * x2many fields accept a collection of ids, a command tuple list or a
     * single {@link Command}.
     */
    public final <F> void set(Field<F> field, F value) throws Exception {
        if (field == null) throw new IllegalArgumentException("field is required");
        Env env = requireBound();
        String fieldName = field.name();
        if (ids.isEmpty()) return;
        FieldType type = field.type();
        boolean x2many = type == FieldType.ONE2MANY || type == FieldType.MANY2MANY;
        if (x2many && value != null && !(value instanceof Collection<?>)
                && !(value instanceof Command))
            throw new IllegalArgumentException(fieldName + " expects a collection of ids");
        if (!x2many && value instanceof Command)
            throw new IllegalArgumentException(fieldName + " is not an x2many field");
        if (env.stageCompute(requireModel(), ids, fieldName, value)) return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put(fieldName, value);
        writeValues(vals);
    }

    /** Applies one x2many {@link Command} to every record through the CRUD write chain. */
    public final void set(Field<?> field, Command value) throws Exception {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (value == null) throw new IllegalArgumentException("command is required");
        Env env = requireBound();
        FieldType type = field.type();
        if (type != FieldType.ONE2MANY && type != FieldType.MANY2MANY)
            throw new IllegalArgumentException(field.name() + " is not an x2many field");
        if (ids.isEmpty()) return;
        if (env.stageCompute(requireModel(), ids, field.name(), value)) return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put(field.name(), value);
        writeValues(vals);
    }

    /** Writes several fields to every id in the recordset through the CRUD write chain. */
    public final void write(Map<String, Object> values) throws Exception {
        if (values == null) throw new IllegalArgumentException("values are required");
        writeValues(values);
    }

    /** Deletes the recordset through the CRUD unlink chain. */
    public final boolean unlink() throws Exception {
        Env env = requireBound();
        if (ids.isEmpty()) return true;
        Object over = CrudMethods.invoke(env, requireModel(), "unlink", ids, ids);
        if (over == CrudMethods.PASSTHROUGH) env.unlink(requireModel(), ids);
        return true;
    }

    /** Reads fields for the recordset through the CRUD read chain. */
    public final List<Map<String, Object>> read(String... fields) throws Exception {
        Env env = requireBound();
        if (ids.isEmpty()) return List.of();
        String model = requireModel();
        List<String> cols = fields == null || fields.length == 0
                ? env.reg.model(model).fieldOrder() : List.of(fields);
        if (env.readOverrideActive(model)) return env.read(model, ids, cols);
        Object over = CrudMethods.invoke(env, model, "read", ids, ids, cols);
        if (over == CrudMethods.PASSTHROUGH) return env.read(model, ids, cols);
        return CrudMethods.rowsOf("read", over);
    }

    /** Automatic Odoo 20 display name of the singleton record through the read chain. */
    public final String displayName() throws Exception {
        requireSingletonValue("display_name");
        List<Map<String, Object>> rows = read("display_name");
        Object raw = rows.isEmpty() ? null : rows.get(0).get("display_name");
        return raw == null ? null : String.valueOf(raw);
    }

    /** Displays record names through the CRUD name_get chain. */
    public final List<Map<String, Object>> nameGet() throws Exception {
        Env env = requireBound();
        if (ids.isEmpty()) return List.of();
        Object over = CrudMethods.invoke(env, requireModel(), "name_get", ids, ids);
        if (over == CrudMethods.PASSTHROUGH) return env.nameGet(requireModel(), ids);
        return CrudMethods.rowsOf("name_get", over);
    }

    private void writeValues(Map<String, Object> values) throws Exception {
        Env env = requireBound();
        if (ids.isEmpty()) return;
        Map<String, Object> vals = values == null ? Map.of() : values;
        Object over = CrudMethods.invoke(env, requireModel(), "write", ids, ids, vals);
        if (over == CrudMethods.PASSTHROUGH) env.write(requireModel(), ids, vals);
    }

    /** Writes a many2one link from a typed comodel record; null clears the link. */
    public final <R extends Record<R>> void setMany2one(Field<Integer> field, R record)
            throws Exception {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (field.type() != FieldType.MANY2ONE)
            throw new IllegalArgumentException(field.name() + " is not a many2one field");
        if (record != null) checkComodel(field, record);
        set(field, record == null ? null : record.id());
    }

    /** Writes an one2many/many2many link list from a typed comodel recordset. */
    public final <R extends Record<R>> void setRelated(Field<List<Integer>> field, R records)
            throws Exception {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (field.type() != FieldType.ONE2MANY && field.type() != FieldType.MANY2MANY)
            throw new IllegalArgumentException(field.name() + " is not an x2many field");
        if (records != null) checkComodel(field, records);
        set(field, records == null ? List.of() : records.ids());
    }

    private void checkComodel(Field<?> field, Record<?> record) {
        Env env = requireBound();
        if (record.env() != env)
            throw new IllegalArgumentException(field.name() + " record belongs to a different Env");
        String comodel = field.comodel();
        if (comodel == null || !comodel.equals(record.modelName))
            throw new IllegalArgumentException(field.name() + " expects a " + comodel
                    + " record but got " + record.modelName);
    }

    /** Invokes the model method chain from the outermost layer. */
    public final Object call(String method, Object... args) throws Exception {
        if (method == null || method.isBlank())
            throw new IllegalArgumentException("method name is required");
        Env env = requireBound();
        return env.invoke(requireModel(), ids, method, args == null ? new Object[0] : args);
    }

    /**
     * Delegates to the previous layer through {@link Call#invokeSuper(Object...)}.
     * Available only while this recordset executes as a registered method layer.
     */
    protected final Object invokeSuper(Object... args) throws Exception {
        Call call = activeCall;
        if (call == null) {
            String model = modelName == null ? getClass().getName() : modelName;
            throw new IllegalStateException(model
                    + ": invokeSuper is only available during method-layer dispatch");
        }
        return call.invokeSuper(args == null ? new Object[0] : args);
    }

    /** Reads a {@code Date} field as {@link LocalDate}; null/empty stays null. */
    public final LocalDate getDate(Field<String> field) {
        requireFieldType(field, FieldType.DATE);
        requireSingletonValue(field.name());
        String raw = get(field);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("invalid date value for " + field.name()
                    + ": " + raw, e);
        }
    }

    /** Writes a {@link LocalDate} into a {@code Date} field as ISO yyyy-MM-dd. */
    public final void setDate(Field<String> field, LocalDate value) throws Exception {
        requireFieldType(field, FieldType.DATE);
        set(field, value == null ? null : value.toString());
    }

    /** Reads a {@code DateTime} field as {@link Instant}; null/empty stays null. */
    public final Instant getInstant(Field<String> field) {
        requireFieldType(field, FieldType.DATETIME);
        requireSingletonValue(field.name());
        String raw = get(field);
        if (raw == null || raw.isEmpty()) return null;
        String text = raw.trim();
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(text).toInstant();
            } catch (DateTimeParseException e2) {
                throw new IllegalArgumentException("invalid datetime value for " + field.name()
                        + ": " + raw, e);
            }
        }
    }

    /** Writes an {@link Instant} into a {@code DateTime} field as ISO-8601 UTC. */
    public final void setInstant(Field<String> field, Instant value) throws Exception {
        requireFieldType(field, FieldType.DATETIME);
        set(field, value == null ? null : value.toString());
    }

    /** Reads a {@code Reference} field as a typed {@link ReferenceValue}. */
    public final ReferenceValue getReference(Field<String> field) {
        requireFieldType(field, FieldType.REFERENCE);
        requireSingletonValue(field.name());
        String raw = get(field);
        if (raw == null || raw.isEmpty()) return null;
        return ReferenceValue.parse(raw);
    }

    /** Writes a {@link ReferenceValue} into a {@code Reference} field. */
    public final void setReference(Field<String> field, ReferenceValue value) throws Exception {
        requireFieldType(field, FieldType.REFERENCE);
        set(field, value == null ? null : value.format());
    }

    private static void requireFieldType(Field<?> field, FieldType expected) {
        if (field == null) throw new IllegalArgumentException("field is required");
        if (field.type() != expected)
            throw new IllegalArgumentException(field.name() + " is not a "
                    + expected.name().toLowerCase(java.util.Locale.ROOT) + " field");
    }

    private void requireSame(T other, String op) {
        if (other == null) throw new IllegalArgumentException(op + " requires a recordset");
        Env env = requireBound();
        String model = requireModel();
        if (other == null || other.env() != env || !model.equals(other.modelName())
                || other.getClass() != getClass())
            throw new IllegalArgumentException("recordset model/env/class mismatch for " + op);
    }

    @SuppressWarnings("unchecked")
    private T viewOf(List<Integer> newIds) {
        Env env = requireBound();
        String model = requireModel();
        Class<?> raw = viewType == null ? getClass() : viewType;
        Class<? extends Record<?>> type = (Class<? extends Record<?>>) raw;
        try {
            Record<?> record = RecordAdapters.newRecord(type);
            record.bind(env, model, newIds, type);
            return (T) record;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot create typed recordset for " + model, e);
        }
    }

    @Override
    public final Iterator<T> iterator() {
        Env env = requireBound();
        String model = requireModel();
        Class<?> rawType = viewType == null ? getClass() : viewType;
        @SuppressWarnings("unchecked")
        Class<? extends Record<?>> type = (Class<? extends Record<?>>) rawType;
        List<Integer> snapshot = ids;
        return new Iterator<>() {
            private int index;

            @Override public boolean hasNext() { return index < snapshot.size(); }

            @SuppressWarnings("unchecked")
            @Override public T next() {
                if (index >= snapshot.size()) throw new NoSuchElementException();
                Record<?> record = RecordAdapters.newRecord(type);
                record.bind(env, model, List.of(snapshot.get(index++)), type);
                return (T) record;
            }
        };
    }

    private static Object convert(FieldType type, String fieldName, Object raw) {
        if (raw == null) {
            return type == FieldType.ONE2MANY || type == FieldType.MANY2MANY
                    ? List.of() : null;
        }
        switch (type) {
            case INTEGER:
                if (raw instanceof Number n) return n.intValue();
                break;
            case FLOAT:
            case MONETARY:
                if (raw instanceof Number n) return n.doubleValue();
                break;
            case BOOLEAN:
                if (raw instanceof Boolean b) return b;
                break;
            case CHAR:
            case TEXT:
            case HTML:
            case DATE:
            case DATETIME:
            case SELECTION:
            case BINARY:
            case IMAGE:
            case GEOMETRY:
            case REFERENCE:
                if (raw instanceof String s) return s;
                break;
            case JSON:
                return raw;
            case MANY2ONE:
                if (raw instanceof Number n) return n.intValue();
                break;
            case ONE2MANY:
            case MANY2MANY: {
                List<Integer> out = new ArrayList<>();
                if (raw instanceof Number n) {
                    out.add(n.intValue());
                } else if (raw instanceof Collection<?> values) {
                    for (Object value : values) {
                        if (!(value instanceof Number n))
                            throw new ClassCastException("cannot convert " + type
                                    + " element for field " + fieldName);
                        out.add(n.intValue());
                    }
                } else {
                    break;
                }
                return List.copyOf(out);
            }
            default:
                break;
        }
        throw new ClassCastException("cannot convert " + raw.getClass().getName()
                + " to " + type + " for field " + fieldName);
    }
}
