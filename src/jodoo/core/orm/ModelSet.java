package jodoo.core.orm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Typed facade returned by {@link Env#of(Class)}: binds one model class
 * class to the caller's {@link Env} and creates bound recordset views.
 *
 * @param <T> model record class
 */
public final class ModelSet<T extends Record<T>> {
    private final Env env;
    private final Class<T> type;
    private final String modelName;

    ModelSet(Env env, Class<T> type, String modelName) {
        this.env = env;
        this.type = type;
        this.modelName = modelName;
    }

    public Class<T> modelClass() { return type; }

    public String modelName() { return modelName; }

    Env env() { return env; }

    public T browse(int... ids) {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        Integer[] boxed = new Integer[ids.length];
        for (int i = 0; i < ids.length; i++) {
            if (ids[i] <= 0)
                throw new IllegalArgumentException("record id must be positive: " + ids[i]);
            boxed[i] = ids[i];
        }
        return view(List.of(boxed));
    }

    public T browse(List<Integer> ids) {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        for (Object raw : ids) {
            if (!(raw instanceof Number n))
                throw new IllegalArgumentException("record id must be a positive integer: " + raw);
            if (n.longValue() <= 0 || n.doubleValue() != n.longValue())
                throw new IllegalArgumentException("record id must be positive: " + raw);
        }
        return view(List.copyOf(ids));
    }

    /** Creates an unsaved pseudo-record (Odoo {@code Model.new()}) with no values. */
    public T newRecord() { return newRecord(Map.of()); }

    /**
     * Creates an unsaved pseudo-record (Odoo {@code Model.new(values)}): values
     * are validated against the model schema and stored in a single-row overlay;
     * {@link Record#isNew()} is true and {@link Record#update(Map)} edits it
     * without touching the store.
     */
    public T newRecord(Map<String, Object> values) {
        Map<String, Object> input = values == null ? Map.of() : values;
        Map<String, Object> validated = env.validatePseudoValues(modelName, input);
        env.checkAccess(modelName, List.of(), "create");
        for (String field : validated.keySet())
            env.checkFieldAccess(modelName, field, "create");
        OverlayStore overlay = new OverlayStore(env.store, modelName, OverlayStore.NEW_ID,
                validated);
        Map<String, Object> context = new java.util.LinkedHashMap<>(env.context());
        context.put("skip_automation", true);
        Env overlayEnv = Env.overlay(env.reg, overlay, env.uid, null, context);
        try {
            Record<?> record = RecordAdapters.newRecord(type);
            record.bindPseudo(env, modelName, overlay, overlayEnv, type);
            @SuppressWarnings("unchecked")
            T typed = (T) record;
            return typed;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot create typed pseudo-record for "
                    + modelName, e);
        }
    }

    /** Creates a record through CRUD override entry points or {@link Env#create}. */
    public T create(Map<String, Object> values) throws Exception {
        Map<String, Object> vals = values == null ? Map.of() : values;
        Object result = CrudMethods.invoke(env, modelName, "create", List.of(), vals);
        int id;
        if (result == CrudMethods.PASSTHROUGH) {
            id = env.create(modelName, vals);
        } else {
            if (!(result instanceof Number n))
                throw new IllegalArgumentException(modelName + ".create must return a record id");
            id = n.intValue();
        }
        return browse(id);
    }

    /** Atomically creates all records in order through the batch create layer chain. */
    public T create(java.util.List<Map<String, Object>> valuesList) throws Exception {
        if (valuesList == null)
            throw new IllegalArgumentException(modelName + ".create requires value maps");
        java.util.List<Map<String, Object>> items = new java.util.ArrayList<>();
        for (Object item : valuesList) {
            if (!(item instanceof Map<?, ?> map))
                throw new IllegalArgumentException(modelName
                        + ".create expects a list of value maps");
            java.util.Map<String, Object> copy = new java.util.LinkedHashMap<>();
            for (java.util.Map.Entry<?, ?> e : map.entrySet()) {
                if (e.getKey() == null)
                    throw new IllegalArgumentException(modelName
                            + ".create value map key is required");
                copy.put(String.valueOf(e.getKey()), e.getValue());
            }
            items.add(copy);
        }
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "create_multi", java.util.List.of(),
                    java.util.List.copyOf(items));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".create_multi failed", e);
        }
        java.util.List<Integer> ids;
        if (result == CrudMethods.PASSTHROUGH) {
            ids = env.createMulti(modelName, items);
        } else {
            ids = idsOf(result, "create_multi");
        }
        return view(ids);
    }

    /** Duplicates the given records through the copy layer chain. */
    public T copy(List<Integer> ids) throws Exception { return copy(ids, Map.of()); }

    /** Duplicates the given records applying defaults overrides. */
    public T copy(List<Integer> ids, Map<String, Object> defaults) throws Exception {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        Map<String, Object> overrides = defaults == null ? Map.of() : defaults;
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "copy", ids, overrides);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".copy failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return view(env.copy(modelName, ids, overrides));
        return view(CrudMethods.copyIds(modelName, result));
    }

    /** Odoo default_get through the default_get layer chain. */
    public Map<String, Object> defaultGet() throws Exception { return defaultGet(List.of()); }

    /** Odoo default_get for the requested fields through the default_get layer chain. */
    public Map<String, Object> defaultGet(List<String> fields) throws Exception {
        List<String> names = fields == null ? List.of() : List.copyOf(fields);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "default_get", List.of(), names);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".default_get failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return env.defaultGet(modelName, names);
        return CrudMethods.mapOf("default_get", result);
    }

    /** Odoo name_create returning the existing RPC payload shape {@code [id, name]}. */
    public List<Object> nameCreate(String name) throws Exception {
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "name_create", List.of(), name);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".name_create failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return env.nameCreate(modelName, name);
        if (!(result instanceof List<?> raw))
            throw new IllegalArgumentException(modelName + ".name_create must return a list");
        List<Object> out = new java.util.ArrayList<>(raw);
        return out;
    }

    /** Odoo fields_get metadata through the fields_get layer chain (ACL/i18n aware). */
    public Map<String, Object> fieldsGet() {
        return fieldsGet(null);
    }

    /**
     * Odoo fields_get restricted to the given metadata attributes (all when
     * null or empty), routed through the fields_get layer chain.
     */
    public Map<String, Object> fieldsGet(List<String> attributes) {
        List<String> attrs = attributes == null ? null : List.copyOf(attributes);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "fields_get", List.of(), List.of(), attrs);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".fields_get failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return env.fieldsGet(modelName, List.of(), attrs);
        return CrudMethods.mapOf("fields_get", result);
    }

    /**
     * Evaluates an Odoo 20 canonical onchange request
     * ({@code onchange(ids, changes, fieldNames, fieldsSpec)}) through the ORM
     * onchange core: triggered {@code @Onchange} methods and dependent computes
     * run on a non-persistent overlay and the result is filtered by field ACL.
     * {@code ids} may be empty for a new record; {@code fieldNames} and
     * {@code fieldsSpec} are optional.
     */
    public Map<String, Object> onchange(List<Integer> ids, Map<String, Object> changes,
                                        List<String> fieldNames, Map<String, Object> fieldsSpec)
            throws Exception {
        return new OnchangeService(env.store, env.acl)
                .evaluate(env, modelName, ids, changes, fieldNames, fieldsSpec);
    }

    /**
     * Evaluates unsaved onchange values through the ORM onchange core:
     * triggered {@code @Onchange} methods and dependent computes run on a
     * non-persistent overlay and the result is filtered by field ACL.
     */
    public Map<String, Object> onchange(Map<String, Object> values, String fieldName)
            throws Exception {
        return onchange(List.of(), values, OnchangeService.splitFieldNames(fieldName), Map.of());
    }

    /** Invokes a model method with positional arguments and named kwargs. */
    public Object callKw(String method, List<?> args, Map<String, Object> kw) throws Exception {
        if (method == null || method.isBlank())
            throw new IllegalArgumentException("method name is required");
        return env.invokeKw(modelName, List.of(), method,
                args == null ? List.of() : args, kw == null ? Map.of() : kw);
    }

    /** Searches and warms the read path for the matching records. */
    public T searchFetch(List<Object> domain, String... fields) throws Exception {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return searchFetch(Query.of().domain(domain), fields);
    }

    /** Searches and warms the read path for the matching records. */
    public T searchFetch(Query query, String... fields) throws Exception {
        T found = search(query);
        return found.fetch(fields == null ? new String[0] : fields);
    }

    /** Searches through CRUD override entry points or {@link Env#search(List)}. */
    public T search(List<Object> domain) {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return search(Query.of().domain(domain));
    }

    /** Searches through CRUD override entry points or {@link Env#search(Query)}. */
    public T search(Query query) {
        if (query == null) throw new IllegalArgumentException("query is required");
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "search", List.of(),
                    query.domain, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".search failed", e);
        }
        List<Integer> ids;
        if (result == CrudMethods.PASSTHROUGH) {
            ids = env.search(modelName, query);
        } else {
            ids = idsOf(result);
        }
        return view(ids);
    }

    /** Counts matching records through the CRUD search_count override chain. */
    public int searchCount(List<Object> domain) {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return searchCount(Query.of().domain(domain));
    }

    /** Counts matching records through the CRUD search_count override chain. */
    public int searchCount(Query query) {
        if (query == null) throw new IllegalArgumentException("query is required");
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "search_count", List.of(),
                    query.domain, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".search_count failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return env.searchCount(modelName, query);
        if (!(result instanceof Number n))
            throw new IllegalArgumentException(modelName + ".search_count must return a number");
        return n.intValue();
    }

    /** Reads fields for the given ids through the CRUD read override chain. */
    public List<Map<String, Object>> read(List<Integer> ids, String... fields) throws Exception {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        return view(ids).read(fields);
    }

    /** Writes values to the given ids through the CRUD write override chain. */
    public void write(List<Integer> ids, Map<String, Object> values) throws Exception {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        view(ids).write(values);
    }

    /** Deletes the given ids through the CRUD unlink override chain. */
    public boolean unlink(List<Integer> ids) throws Exception {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        return view(ids).unlink();
    }

    /** Displays names for the given ids through the CRUD name_get override chain. */
    public List<Map<String, Object>> nameGet(List<Integer> ids) throws Exception {
        if (ids == null) throw new IllegalArgumentException("ids are required");
        return view(ids).nameGet();
    }

    /** Searches and reads fields through the CRUD search_read override chain. */
    public List<Map<String, Object>> searchRead(List<Object> domain, String... fields) throws Exception {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return searchRead(Query.of().domain(domain), fields);
    }

    /** Searches and reads fields through the CRUD search_read override chain. */
    public List<Map<String, Object>> searchRead(Query query, String... fields) throws Exception {
        if (query == null) throw new IllegalArgumentException("query is required");
        List<String> cols = fields == null ? List.of() : List.of(fields);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "search_read", List.of(),
                    query.domain, cols, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".search_read failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH) return env.searchRead(modelName, query, cols);
        return CrudMethods.rowsOf("search_read", result);
    }

    /** Groups records through the CRUD read_group override chain. */
    public List<Map<String, Object>> readGroup(List<String> groupby, List<String> aggregates,
                                               List<Object> domain) throws Exception {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return readGroup(Query.of().domain(domain), groupby, aggregates);
    }

    /** Groups records through the CRUD read_group override chain. */
    public List<Map<String, Object>> readGroup(Query query, List<String> groupby,
                                               List<String> aggregates) throws Exception {
        if (query == null) throw new IllegalArgumentException("query is required");
        List<String> cols = groupby == null ? List.of() : List.copyOf(groupby);
        List<String> aggs = aggregates == null ? List.of() : List.copyOf(aggregates);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "read_group", List.of(),
                    cols, aggs, query.domain, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".read_group failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH)
            return env.readGroup(modelName, query, cols, aggs);
        return CrudMethods.rowsOf("read_group", result);
    }

    /** Groups records with formatted date/datetime labels through the CRUD formatted_read_group chain. */
    public List<Map<String, Object>> formattedReadGroup(List<Object> domain, List<String> groupby,
                                                        List<String> aggregates) throws Exception {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return formattedReadGroup(Query.of().domain(domain), groupby, aggregates);
    }

    /** Groups records with formatted date/datetime labels through the CRUD formatted_read_group chain. */
    public List<Map<String, Object>> formattedReadGroup(Query query, List<String> groupby,
                                                        List<String> aggregates) throws Exception {
        if (query == null) throw new IllegalArgumentException("query is required");
        List<String> cols = groupby == null ? List.of() : List.copyOf(groupby);
        List<String> aggs = aggregates == null ? List.of() : List.copyOf(aggregates);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "formatted_read_group", List.of(),
                    cols, aggs, query.domain, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".formatted_read_group failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH)
            return env.formattedReadGroup(modelName, query, cols, aggs);
        return CrudMethods.rowsOf("formatted_read_group", result);
    }

    /** Runs formatted_read_group for each grouping set through the CRUD formatted_read_grouping_sets chain. */
    public List<List<Map<String, Object>>> formattedReadGroupingSets(List<Object> domain,
                                                                     List<List<String>> groupingSets,
                                                                     List<String> aggregates) throws Exception {
        if (domain == null) throw new IllegalArgumentException("domain is required");
        return formattedReadGroupingSets(Query.of().domain(domain), groupingSets, aggregates);
    }

    /** Runs formatted_read_group for each grouping set through the CRUD formatted_read_grouping_sets chain. */
    public List<List<Map<String, Object>>> formattedReadGroupingSets(Query query,
                                                                     List<List<String>> groupingSets,
                                                                     List<String> aggregates) throws Exception {
        if (query == null) throw new IllegalArgumentException("query is required");
        List<List<String>> sets = new ArrayList<>();
        if (groupingSets != null) {
            for (List<String> set : groupingSets) {
                if (set == null)
                    throw new IllegalArgumentException(
                            "formatted_read_grouping_sets grouping set must not be null");
                sets.add(List.copyOf(set));
            }
        }
        List<String> aggs = aggregates == null ? List.of() : List.copyOf(aggregates);
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "formatted_read_grouping_sets", List.of(),
                    sets, aggs, query.domain, query.keywordArgs());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".formatted_read_grouping_sets failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH)
            return env.formattedReadGroupingSets(modelName, query, sets, aggs);
        return CrudMethods.rowListsOf("formatted_read_grouping_sets", result);
    }

    /** Searches display names through the CRUD name_search override chain. */
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit)
            throws Exception {
        return nameSearch(needle, domain, limit, "ilike");
    }

    /** Searches display names through the CRUD name_search override chain. */
    public List<Map<String, Object>> nameSearch(String needle, List<Object> domain, int limit,
                                                String operator) throws Exception {
        List<Object> dom = domain == null ? List.of() : domain;
        String op = operator == null || operator.isBlank() ? "ilike" : operator;
        Object result;
        try {
            result = CrudMethods.invoke(env, modelName, "name_search", List.of(),
                    needle, dom, limit, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(modelName + ".name_search failed", e);
        }
        if (result == CrudMethods.PASSTHROUGH)
            return env.nameSearch(modelName, needle, dom, limit, op);
        return CrudMethods.rowsOf("name_search", result);
    }

    private List<Integer> idsOf(Object result) { return idsOf(result, "search"); }

    private List<Integer> idsOf(Object result, String method) {
        if (!(result instanceof List<?> list))
            throw new IllegalArgumentException(modelName + "." + method
                    + " must return a list of ids");
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        for (Object value : list) {
            if (!(value instanceof Number n))
                throw new IllegalArgumentException(method + " result id must be numeric: " + value);
            out.add(n.intValue());
        }
        return List.copyOf(out);
    }

    private T view(List<Integer> ids) {
        try {
            Record<?> record = RecordAdapters.newRecord(type);
            record.bind(env, modelName, ids, type);
            @SuppressWarnings("unchecked")
            T typed = (T) record;
            return typed;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot create typed recordset for " + modelName, e);
        }
    }
}
