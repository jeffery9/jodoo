package jodoo.core.orm;

import jodoo.core.expr.Values;
import jodoo.core.expr.Domain;
import jodoo.core.meta.Call;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.model.Field;
import jodoo.core.model.ReferenceValue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Function;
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
    private boolean pseudo;
    private OverlayStore pseudoStore;
    private Env pseudoEnv;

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
        this.pseudo = false;
        this.pseudoStore = null;
        this.pseudoEnv = null;
    }

    /** Binds an unsaved pseudo-record backed by a single-row overlay store. */
    final void bindPseudo(Env env, String modelName, OverlayStore store, Env overlayEnv,
                          Class<? extends Record<?>> viewType) {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (modelName == null || modelName.isBlank())
            throw new IllegalArgumentException("model name is required");
        if (store == null) throw new IllegalArgumentException("pseudo store is required");
        if (overlayEnv == null) throw new IllegalArgumentException("pseudo env is required");
        this.env = env;
        this.modelName = modelName;
        this.ids = List.of(OverlayStore.NEW_ID);
        this.viewType = viewType;
        this.pseudo = true;
        this.pseudoStore = store;
        this.pseudoEnv = overlayEnv;
    }

    final void activeCall(Call call) { this.activeCall = call; }

    /** True for an unsaved pseudo-record created by {@code ModelSet.newRecord}. */
    public final boolean isNew() { return pseudo; }

    final Env boundEnv() { return requireBound(); }

    /** Model name bound to this recordset (concrete model for inherited mixins). */
    public final String modelName() { return requireModel(); }

    /** Concrete model of the active method-layer call, or the bound model when called directly. */
    public final String activeModelName() {
        Call call = activeCall;
        return call != null ? call.model.name : requireModel();
    }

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
        if (pseudo) return pseudoGet(field);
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
        if (pseudo) return pseudoGet(field);
        Env env = requireBound();
        if (ids.isEmpty()) return null;
        String fieldName = field.name();
        return (F) convert(field.type(), fieldName,
                env.read(requireModel(), ids.get(0), fieldName));
    }

    /** Keeps ids that still exist in the store, preserving order. */
    public final T exists() {
        if (pseudo) return viewPseudo();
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
        if (pseudo) return predicate.test(viewPseudo()) ? viewPseudo() : viewOf(List.of());
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            if (predicate.test(viewOf(List.of(id)))) out.add(id);
        }
        return viewOf(out);
    }

    /** Keeps records matching an Odoo domain, preserving order. */
    public final T filteredDomain(List<Object> domain) {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        if (pseudo) {
            resetPseudoCache();
            return Domain.match(pseudoEnv, requireModel(), OverlayStore.NEW_ID, domain)
                    ? viewPseudo() : viewOf(List.of());
        }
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

    /** Applies a mapper to every record and flattens collection results. */
    public final <R> List<R> mapped(Function<T, R> mapper) {
        if (mapper == null) throw new IllegalArgumentException("mapper is required");
        List<R> out = new ArrayList<>();
        for (int id : ids) {
            R value = mapper.apply(singleView(id));
            if (value instanceof Collection<?> col) {
                for (Object item : col) {
                    @SuppressWarnings("unchecked")
                    R cast = (R) item;
                    out.add(cast);
                }
            } else {
                out.add(value);
            }
        }
        return out;
    }

    /** Reads a field or dotted path per record, flattening relational values. */
    public final List<Object> mapped(String path) {
        if (path == null || path.isBlank())
            throw new IllegalArgumentException("mapped path is required");
        Env env = requireBound();
        Model def = env.reg.model(requireModel());
        if (def == null) throw new IllegalArgumentException("unknown model: " + requireModel());
        if ("id".equals(path)) return new ArrayList<>(ids);
        FieldDef f = def.fields.get(path);
        if (f != null || "display_name".equals(path)) {
            List<Map<String, Object>> rows;
            try {
                rows = read(path);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(requireModel() + ".read failed", e);
            }
            List<Object> out = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                Object value = row.get(path);
                if (f != null && f.type.isRelational()) out.addAll(Values.idsOf(value));
                else out.add(value);
            }
            return out;
        }
        List<Object> out = new ArrayList<>();
        for (int id : ids) out.addAll(Values.path(env, requireModel(), id, path));
        return out;
    }

    /** Groups records by a field value preserving first-seen key and record order. */
    public final <K> Map<K, T> grouped(Field<K> field) {
        if (field == null) throw new IllegalArgumentException("key field is required");
        return groupedBy(records -> convert(field.type(), field.name(),
                records.pseudoRaw(field.name())));
    }

    /** Groups records by a dotted field path preserving first-seen key and record order. */
    public final Map<Object, T> grouped(String path) {
        if (path == null || path.isBlank())
            throw new IllegalArgumentException("group key is required");
        return groupedBy(records -> pathValue(records.id(), path));
    }

    /** Groups records by a key function preserving first-seen key and record order. */
    public final <K> Map<K, T> grouped(Function<T, K> key) {
        if (key == null) throw new IllegalArgumentException("group key is required");
        return groupedBy(records -> key.apply(records.typedView()));
    }

    @SuppressWarnings("unchecked")
    private <K> Map<K, T> groupedBy(Function<T, Object> key) {
        Map<Object, List<Integer>> buckets = new LinkedHashMap<>();
        for (int id : ids) {
            Object k = key.apply(singleView(id));
            buckets.computeIfAbsent(k, ignored -> new ArrayList<>()).add(id);
        }
        Map<K, T> out = new LinkedHashMap<>();
        for (Map.Entry<Object, List<Integer>> e : buckets.entrySet())
            out.put((K) e.getKey(), pseudo ? viewPseudo() : viewOf(e.getValue()));
        return out;
    }

    /** Sorts the recordset by an explicit order clause (id ascending tie-break). */
    public final T sorted(String order) {
        Env env = pseudo ? pseudoEnv : requireBound();
        List<Integer> sorted = Query.of().order(order).select(env, requireModel(), ids);
        return pseudo ? viewPseudo() : viewOf(sorted);
    }

    /** Sorts the recordset by a field key with optional reverse order (stable, nulls last). */
    public final T sorted(Field<?> key, boolean reverse) {
        if (key == null) throw new IllegalArgumentException("key field is required");
        return sortedByValues(records -> convert(key.type(), key.name(), records.pseudoRaw(key.name())),
                reverse);
    }

    /** Sorts the recordset by a dotted field path key with optional reverse order. */
    public final T sorted(String key, boolean reverse) {
        if (key == null || key.isBlank())
            throw new IllegalArgumentException("sort key is required");
        String path = key;
        return sortedByValues(records -> pathValue(records.id(), path), reverse);
    }

    /** Sorts the recordset by a computed key function with optional reverse order. */
    public final T sorted(Function<T, ?> key, boolean reverse) {
        if (key == null) throw new IllegalArgumentException("sort key is required");
        return sortedByValues(records -> key.apply(records.typedView()), reverse);
    }

    private T sortedByValues(Function<T, Object> key, boolean reverse) {
        Env env = requireBound();
        List<Integer> order = new ArrayList<>(ids);
        Map<Integer, Object> keys = new LinkedHashMap<>();
        for (int id : order) keys.put(id, key.apply(singleView(id)));
        order.sort((a, b) -> {
            int c = Query.compareValues(keys.get(a), keys.get(b));
            if (c != 0) return reverse ? -c : c;
            return Integer.compare(a, b);
        });
        return pseudo ? viewPseudo() : viewOf(order);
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
        if (pseudo) throw new IllegalStateException("new record cannot be copied; persist it first");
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
        return pseudo ? viewPseudo() : viewOf(ids);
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
        if (pseudo) { update(Map.of(field.name(), value)); return; }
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
        if (pseudo) throw new IllegalStateException("new record does not support x2many commands");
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
        if (pseudo)
            throw new IllegalStateException("new record is not persisted; use update()");
        writeValues(values);
    }

    /**
     * Updates values on an unsaved pseudo-record (Odoo {@code record.update(values)}).
     * Values are validated and stored in the overlay; dependent computed fields
     * are evaluated on read. Stored records reject this method (use {@link #write}).
     */
    public final void update(Map<String, Object> values) throws Exception {
        if (values == null) throw new IllegalArgumentException("values are required");
        if (!pseudo)
            throw new IllegalStateException("update() is only available on new pseudo-records; use write()");
        Env env = requireBound();
        String model = requireModel();
        Map<String, Object> validated = env.validatePseudoValues(model, values);
        env.checkAccess(model, "create");
        for (String key : validated.keySet()) env.checkFieldAccess(model, key, "create");
        if (validated.isEmpty()) return;
        Map<String, Object> merged = new LinkedHashMap<>(pseudoStore.get(model, OverlayStore.NEW_ID));
        merged.putAll(validated);
        pseudoStore.put(model, OverlayStore.NEW_ID, merged);
        resetPseudoCache();
    }

    private void resetPseudoCache() {
        if (pseudoEnv != null)
            pseudoEnv.invalidateRecordset(requireModel(), List.of(OverlayStore.NEW_ID));
    }

    /** Deletes the recordset through the CRUD unlink chain. */
    public final boolean unlink() throws Exception {
        if (pseudo) throw new IllegalStateException("new record is not persisted");
        Env env = requireBound();
        if (ids.isEmpty()) return true;
        Object over = CrudMethods.invoke(env, requireModel(), "unlink", ids, ids);
        if (over == CrudMethods.PASSTHROUGH) env.unlink(requireModel(), ids);
        return true;
    }

    /** Reads fields for the recordset through the CRUD read chain. */
    public final List<Map<String, Object>> read(String... fields) throws Exception {
        if (pseudo) return pseudoRead(fields);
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

    /** Marks fields modified on this recordset and queues dependent stored computes. */
    public final Set<String> modified(String... fields) {
        if (pseudo)
            throw new IllegalStateException("modified() is only available on stored records");
        if (fields == null) throw new IllegalArgumentException("fields are required");
        return requireBound().modified(requireModel(), ids, List.of(fields));
    }

    /** Settles pending computes and constraints for this recordset (Odoo flush_recordset). */
    public final void flushRecordset() throws Exception {
        if (pseudo) return;
        requireBound().flushRecordset(requireModel(), ids);
    }

    /** Drops cached prefetched rows for this recordset (Odoo invalidate_recordset). */
    public final void invalidateRecordset() {
        if (pseudo) return;
        requireBound().invalidateRecordset(requireModel(), ids);
    }

    /** Odoo get_metadata for every record in the recordset. */
    public final List<Map<String, Object>> getMetadata() {
        Env env = requireBound();
        String model = requireModel();
        if (pseudo) {
            env.checkAccess(model, List.of(), "read");
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("id", OverlayStore.NEW_ID);
            meta.put("create_date", null);
            meta.put("create_uid", null);
            meta.put("write_date", null);
            meta.put("write_uid", null);
            meta.put("xmlid", null);
            meta.put("noupdate", false);
            return List.of(meta);
        }
        return env.getMetadata(model, ids);
    }

    /** Odoo has_access(operation) for this recordset. */
    public final boolean hasAccess(String operation) {
        Env env = requireBound();
        return env.hasAccess(requireModel(), pseudo ? List.of() : ids, operation);
    }

    /** Odoo check_access(operation) raising {@link AccessError} when denied. */
    public final void checkAccess(String operation) {
        Env env = requireBound();
        env.checkAccess(requireModel(), pseudo ? List.of() : ids, operation);
    }

    /** Odoo has_field_access(field, operation). */
    public final boolean hasFieldAccess(Field<?> field, String operation) {
        if (field == null) throw new IllegalArgumentException("field is required");
        return requireBound().hasFieldAccess(requireModel(), field.name(), operation);
    }

    /** Odoo has_field_access(field, operation) by field name. */
    public final boolean hasFieldAccess(String field, String operation) {
        return requireBound().hasFieldAccess(requireModel(), field, operation);
    }

    /** Odoo check_field_access(field, operation). */
    public final void checkFieldAccess(Field<?> field, String operation) {
        if (field == null) throw new IllegalArgumentException("field is required");
        requireBound().checkFieldAccess(requireModel(), field.name(), operation);
    }

    /** Odoo check_field_access(field, operation) by field name. */
    public final void checkFieldAccess(String field, String operation) {
        requireBound().checkFieldAccess(requireModel(), field, operation);
    }

    /** Odoo res.users has_group(group) through the model method layer. */
    public final boolean hasGroup(String group) {
        if (group == null || group.isBlank())
            throw new IllegalArgumentException("group xmlid is required");
        Env env = requireBound();
        String model = requireModel();
        if (!"res.users".equals(model))
            throw new IllegalArgumentException("hasGroup is only available on res.users records");
        if (pseudo) throw new IllegalStateException("new record has no stored user id");
        Object result;
        try {
            result = env.invoke(model, ids, "has_group", group);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(model + ".has_group failed", e);
        }
        if (!(result instanceof Boolean b))
            throw new IllegalStateException(model + ".has_group must return a boolean");
        return b;
    }

    /** Odoo recordset sudo(): same ids and model bound to a superuser view. */
    public final T sudo() { return viewIn(requireBound().sudo()); }

    /** Odoo recordset with_context(values): same ids and model bound to a context view. */
    public final T withContext(Map<String, Object> values) {
        return viewIn(requireBound().withContext(values));
    }

    /** Odoo recordset with_user(uid): same ids and model bound to another user view. */
    public final T withUser(int uid) { return viewIn(requireBound().withUser(uid)); }

    /** Odoo recordset with_company(company): switches allowed_company_ids to one company. */
    public final T withCompany(int companyId) {
        if (companyId <= 0)
            throw new IllegalArgumentException("company id must be positive: " + companyId);
        return withContext(Map.of("allowed_company_ids", List.of(companyId)));
    }

    /** Odoo recordset with_company(companies): switches allowed_company_ids to the list. */
    public final T withCompany(List<Integer> companyIds) {
        if (companyIds == null || companyIds.isEmpty())
            throw new IllegalArgumentException("company ids are required");
        List<Integer> out = new ArrayList<>();
        for (Object raw : companyIds) {
            if (!(raw instanceof Number n) || n.intValue() <= 0)
                throw new IllegalArgumentException("company id must be positive: " + raw);
            int id = n.intValue();
            if (out.contains(id))
                throw new IllegalArgumentException("duplicate company id: " + id);
            out.add(id);
        }
        return withContext(Map.of("allowed_company_ids", List.copyOf(out)));
    }

    /** Odoo recordset with_env(env): rebinds the same ids and model to a compatible Env. */
    public final T withEnv(Env target) {
        if (target == null) throw new IllegalArgumentException("env is required");
        Env env = requireBound();
        if (target.reg != env.reg || target.store != env.store)
            throw new IllegalArgumentException(
                    "withEnv requires the same Registry generation and store");
        return viewIn(target);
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
        if (pseudo)
            throw new IllegalStateException("new record is not persisted; cannot call model methods");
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
        if (pseudo) {
            boolean[] consumed = {false};
            return new Iterator<>() {
                @Override public boolean hasNext() { return !consumed[0]; }
                @Override public T next() {
                    if (consumed[0]) throw new NoSuchElementException();
                    consumed[0] = true;
                    return viewPseudo();
                }
            };
        }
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

    @SuppressWarnings("unchecked")
    private <F> F pseudoGet(Field<F> field) {
        Env env = requireBound();
        String model = requireModel();
        String name = field.name();
        env.checkAccess(model, List.of(), "read");
        env.checkFieldAccess(model, name, "read");
        Object raw = pseudoRaw(name);
        return (F) convert(field.type(), name, raw);
    }

    Object pseudoRaw(String fieldName) {
        if (pseudo) {
            String model = requireModel();
            resetPseudoCache();
            if ("id".equals(fieldName)) return OverlayStore.NEW_ID;
            Model def = pseudoEnv.reg.model(model);
            if (def == null) return null;
            if (def.proxyOf(fieldName) != null)
                return pseudoEnv.read(model, OverlayStore.NEW_ID, fieldName);
            if ("display_name".equals(fieldName))
                return pseudoEnv.read(model, OverlayStore.NEW_ID, fieldName);
            FieldDef f = def.fields.get(fieldName);
            if (f == null) return null;
            if (f.isComputed()) {
                if (!f.store) return pseudoEnv.read(model, OverlayStore.NEW_ID, fieldName);
                return pseudoEnv.computeField(model, OverlayStore.NEW_ID, f);
            }
            return pseudoEnv.read(model, OverlayStore.NEW_ID, fieldName);
        }
        if ("id".equals(fieldName)) return id();
        try {
            List<Map<String, Object>> rows = read(fieldName);
            return rows.isEmpty() ? null : rows.get(0).get(fieldName);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(requireModel() + ".read failed", e);
        }
    }

    private List<Map<String, Object>> pseudoRead(String... fields) throws Exception {
        Env env = requireBound();
        String model = requireModel();
        Model def = env.reg.model(model);
        env.checkAccess(model, List.of(), "read");
        List<String> cols = fields == null || fields.length == 0
                ? def.fieldOrder() : List.of(fields);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", OverlayStore.NEW_ID);
        for (String col : cols) {
            if ("id".equals(col)) continue;
            if (!"display_name".equals(col) && !def.fields.containsKey(col)) {
                row.put(col, null);
                continue;
            }
            env.checkFieldAccess(model, col, "read");
            FieldDef f = def.fields.get(col);
            Object raw = pseudoRaw(col);
            row.put(col, f == null ? raw : convert(f.type, col, raw));
        }
        return List.of(row);
    }

    private Object pathValue(int id, String path) {
        Env env = pseudo ? pseudoEnv : requireBound();
        String model = requireModel();
        if ("id".equals(path)) return id;
        Model def = env.reg.model(model);
        FieldDef f = def == null ? null : def.fields.get(path);
        if (f != null || "display_name".equals(path)) {
            Object raw;
            if (pseudo) {
                raw = pseudoRaw(path);
            } else {
                try {
                    List<Map<String, Object>> rows = singleView(id).read(path);
                    raw = rows.isEmpty() ? null : rows.get(0).get(path);
                } catch (Exception e) {
                    throw new IllegalStateException(model + ".read failed", e);
                }
            }
            return f == null ? raw : convert(f.type, path, raw);
        }
        List<Object> values = Values.path(env, model, id, path);
        if (values.isEmpty()) return null;
        if (values.size() == 1) return values.get(0);
        return List.copyOf(values);
    }

    private T singleView(int id) {
        if (pseudo && id == OverlayStore.NEW_ID) return viewPseudo();
        return viewOf(List.of(id));
    }

    @SuppressWarnings("unchecked")
    T typedView() { return (T) this; }

    private T viewPseudo() { return buildView(requireBound()); }

    private T viewIn(Env target) {
        Env env = requireBound();
        if (target == null) throw new IllegalArgumentException("env is required");
        if (target.reg != env.reg || target.store != env.store)
            throw new IllegalArgumentException(
                    "withEnv requires the same Registry generation and store");
        return buildView(target);
    }

    @SuppressWarnings("unchecked")
    private T buildView(Env target) {
        String model = requireModel();
        Class<?> raw = viewType == null ? getClass() : viewType;
        Class<? extends Record<?>> type = (Class<? extends Record<?>>) raw;
        try {
            Record<?> record = RecordAdapters.newRecord(type);
            if (pseudo) {
                Map<String, Object> context = new LinkedHashMap<>(target.context());
                context.put("skip_automation", true);
                Env overlay = Env.overlay(target.reg, pseudoStore, target.uid, null, context);
                record.bindPseudo(target, model, pseudoStore, overlay, type);
            } else {
                record.bind(target, model, ids, type);
            }
            return (T) record;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot create typed recordset for " + model, e);
        }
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
