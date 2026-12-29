package jodoo.core.orm;

import jodoo.core.meta.Call;
import jodoo.core.meta.Model;

import jodoo.core.expr.Values;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Base ORM CRUD method layers and the dispatch bridge for addon CRUD overrides.
 *
 * <p>Odoo resolves ORM operations through the model method chain, so an addon
 * can override {@code create}, {@code write}, {@code unlink}, {@code read},
 * {@code search}, {@code search_count}, {@code search_read}, {@code read_group},
 * {@code name_get} or {@code name_search} and delegate to the underlying ORM
 * with {@link Call#invokeSuper(Object...)}. The parity layers additionally cover
 * {@code copy}, {@code default_get}, {@code name_create}, {@code fields_get},
 * {@code onchange} and batch create ({@code create_multi}). This class supplies
 * the implicit bottom layer of those chains and lets the dataset and JSON-RPC
 * dispatchers enter the chain only when a model actually declares an override;
 * models without overrides keep the direct {@link Env} path.</p>
 *
 * <p>Canonical argument signatures (also used by declarative and Java addon
 * method layers): {@code create(vals)}, {@code write(ids, vals)},
 * {@code unlink(ids)}, {@code read(ids, fields)}, {@code search(domain, kw)},
 * {@code search_count(domain, kw)}, {@code search_read(domain, fields, kw)},
 * {@code read_group(groupby, aggregates, domain, kw)},
 * {@code _read_group(groupby, aggregates, domain, kw)},
 * {@code name_get(ids)}, {@code name_search(needle, domain, limit, operator)},
 * {@code copy(ids, defaults)}, {@code default_get(fields)},
 * {@code name_create(name)}, {@code fields_get(requested, attributes)},
 * {@code onchange(ids, changes, field_names, fields_spec)} (a legacy
 * three-argument {@code onchange(values, field_name, field_onchange)} layer is
 * accepted for compatibility), {@code create_multi(vals_list)}.
 * {@code kw} is always a map and carries {@code order}, {@code offset},
 * {@code limit}, {@code active_test}, {@code domain}, {@code fields},
 * {@code groupby} or {@code aggregates}.</p>
 */
public final class CrudMethods {
    /** Sentinel returned by {@link #invoke} when the model has no override layer. */
    public static final Object PASSTHROUGH = new Object();

    /** Standard ORM methods that have an implicit base layer. */
    public static final Set<String> BASE = Set.of(
            "create", "write", "unlink", "read", "search", "search_count",
            "search_read", "read_group", "_read_group", "formatted_read_group",
            "formatted_read_grouping_sets", "name_get", "name_search");

    /** All canonical overridable method-layer names (the original ten plus parity helpers). */
    public static final Set<String> CANONICAL = Set.of(
            "create", "write", "unlink", "read", "search", "search_count",
            "search_read", "read_group", "_read_group", "formatted_read_group",
            "formatted_read_grouping_sets", "name_get", "name_search",
            "copy", "default_get", "name_create", "fields_get", "onchange",
            "create_multi");

    private CrudMethods() {}

    public static boolean isBase(String method) {
        String name = canonicalName(method);
        return name != null && BASE.contains(name);
    }

    /** True when the method belongs to the canonical overridable method-layer set. */
    public static boolean isCanonical(String method) {
        String name = canonicalName(method);
        return name != null && CANONICAL.contains(name);
    }

    /** Maps Java camelCase CRUD override names to their ORM snake_case method names. */
    public static String canonicalName(String javaName) {
        if (javaName == null) return null;
        return switch (javaName) {
            case "searchCount" -> "search_count";
            case "searchRead" -> "search_read";
            case "readGroup" -> "read_group";
            case "formattedReadGroup" -> "formatted_read_group";
            case "formattedReadGroupingSets" -> "formatted_read_grouping_sets";
            case "nameGet" -> "name_get";
            case "nameSearch" -> "name_search";
            case "createMulti" -> "create_multi";
            case "copyRecord" -> "copy";
            case "defaultGet" -> "default_get";
            case "nameCreate" -> "name_create";
            case "fieldsGet" -> "fields_get";
            default -> javaName;
        };
    }

    /** True when the composed model declares at least one layer for a canonical CRUD method. */
    public static boolean overridden(Model model, String method) {
        String name = canonicalName(method);
        if (!isCanonical(name) || model == null) return false;
        return !model.methodLayers(name).isEmpty();
    }

    /**
     * Invokes the model method chain when a canonical CRUD method is overridden,
     * otherwise returns {@link #PASSTHROUGH} so the caller uses direct ORM dispatch.
     */
    public static Object invoke(Env env, String model, String method,
                                List<Integer> ids, Object... args) throws Exception {
        String name = canonicalName(method);
        if (!isCanonical(name)) return PASSTHROUGH;
        Model def = env.reg.model(model);
        if (def == null) return PASSTHROUGH;
        if ("read_group".equals(name) && def.methodLayers(name).isEmpty())
            return def.methodLayers("_read_group").isEmpty() ? PASSTHROUGH
                    : env.invoke(model, ids, "_read_group", args);
        return def.methodLayers(name).isEmpty() ? PASSTHROUGH
                : env.invoke(model, ids, name, args);
    }

    /** Executes the implicit bottom ORM layer reached by {@link Call#invokeSuper}. */
    public static Object invokeBase(Env env, String model, List<Integer> ids,
                                    String method, Object... args) throws Exception {
        String name = canonicalName(method);
        return switch (name == null ? "" : name) {
            case "create" -> env.create(model, map(args, 0));
            case "write" -> {
                env.write(model, ints(args, 0), map(args, 1));
                yield true;
            }
            case "unlink" -> {
                env.unlink(model, ints(args, 0));
                yield true;
            }
            case "read" -> {
                List<String> fields = args.length > 1 ? strings(args[1])
                        : env.reg.model(model).fieldOrder();
                yield env.read(model, ints(args, 0), fields);
            }
            case "search" -> env.search(model, queryOf(args, 0));
            case "search_count" -> env.searchCount(model, queryOf(args, 0));
            case "search_read" -> env.searchRead(model, queryOf(args, 0),
                    args.length > 1 ? strings(args[1]) : List.of());
            case "read_group" -> {
                Model def = env.reg.model(model);
                if (def != null && !def.methodLayers("_read_group").isEmpty())
                    yield env.invoke(model, List.of(), "_read_group", args);
                yield env.readGroup(model, queryOf(args, 2),
                        strings(args.length > 0 ? args[0] : null),
                        strings(args.length > 1 ? args[1] : null));
            }
            case "_read_group" -> env.readGroup(model, queryOf(args, 2),
                    strings(args.length > 0 ? args[0] : null),
                    strings(args.length > 1 ? args[1] : null));
            case "formatted_read_group" -> env.formattedReadGroup(model, queryOf(args, 2),
                    strings(args.length > 0 ? args[0] : null),
                    strings(args.length > 1 ? args[1] : null));
            case "formatted_read_grouping_sets" -> env.formattedReadGroupingSets(model, queryOf(args, 2),
                    groupingSets(args.length > 0 ? args[0] : null),
                    strings(args.length > 1 ? args[1] : null));
            case "name_get" -> env.nameGet(model, ints(args, 0));
            case "name_search" -> env.nameSearch(model,
                    args.length > 0 && args[0] != null ? String.valueOf(args[0]) : null,
                    args.length > 1 && args[1] instanceof List<?> l ? list(l)
                            : List.of(),
                    args.length > 2 && args[2] instanceof Number n ? n.intValue() : 0,
                    args.length > 3 && args[3] != null ? String.valueOf(args[3]) : "ilike");
            case "copy" -> env.copy(model, ids, map(args, 0));
            case "default_get" -> env.defaultGet(model, strings(args.length > 0 ? args[0] : null));
            case "name_create" -> env.nameCreate(model,
                    args.length > 0 && args[0] != null ? String.valueOf(args[0]) : null);
            case "fields_get" -> env.fieldsGet(model,
                    strings(args.length > 0 ? args[0] : null),
                    args.length > 1 ? strings(args[1]) : null);
            case "onchange" -> Map.of("value", OnchangeService.baseValue(env));
            case "create_multi" -> env.createMulti(model, maps(args, 0));
            default -> throw new IllegalStateException(model + " has no base CRUD method " + method);
        };
    }

    /** Builds a Query from an optional keyword map and a positional domain argument. */
    public static Query queryOf(Map<String, Object> kw, Object positionalDomain) {
        Query q = Query.of();
        Object domain = kw.containsKey("domain") ? kw.get("domain") : positionalDomain;
        if (domain instanceof List<?> l) q = q.domain(list(l));
        if (kw.get("order") != null) q = q.order(String.valueOf(kw.get("order")));
        if (kw.get("offset") instanceof Number n) q = q.offset(n.intValue());
        if (kw.get("limit") instanceof Number n) q = q.limit(n.intValue());
        if (kw.containsKey("active_test")) q = q.activeTest(Values.bool(kw.get("active_test")));
        return q;
    }

    /** Validates a CRUD override result as a map and returns a defensive string-keyed copy. */
    public static Map<String, Object> mapOf(String method, Object result) {
        if (!(result instanceof Map<?, ?> map))
            throw new IllegalArgumentException(method + " must return a map");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : map.entrySet())
            out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    /** Validates a CRUD override result as a list of positive record ids. */
    public static List<Integer> idList(String method, Object result) {
        if (!(result instanceof List<?> list))
            throw new IllegalArgumentException(method + " must return a list of record ids");
        List<Integer> out = new ArrayList<>();
        for (Object value : list) {
            if (!(value instanceof Number n)) throw new IllegalArgumentException(
                    method + " must return a list of record ids");
            out.add(copyId(method, n));
        }
        return List.copyOf(out);
    }

    /** Validates a copy override result as one or more positive record ids. */
    public static List<Integer> copyIds(String model, Object result) {
        if (result instanceof Number n) return List.of(copyId(model, n));
        if (result instanceof List<?> list) {
            List<Integer> out = new ArrayList<>();
            for (Object value : list) {
                if (!(value instanceof Number n))
                    throw new IllegalArgumentException(model + ".copy must return record ids");
                out.add(copyId(model, n));
            }
            return List.copyOf(out);
        }
        throw new IllegalArgumentException(model + ".copy must return a list of ids");
    }

    private static int copyId(String model, Number n) {
        try {
            int id = new java.math.BigDecimal(n.toString()).intValueExact();
            if (id <= 0) throw new IllegalArgumentException(model + ".copy id must be positive: " + n);
            return id;
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException(model + ".copy id must be a positive integer: " + n);
        }
    }

    /** Validates a CRUD override result as a list of row maps and returns defensive copies. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> rowsOf(String method, Object result) {
        if (!(result instanceof List<?> rows))
            throw new IllegalArgumentException(method + " must return a list of row maps");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?>))
                throw new IllegalArgumentException(method + " returned a non-map row");
            out.add(new LinkedHashMap<>((Map<String, Object>) item));
        }
        return List.copyOf(out);
    }

    /** Validates a CRUD override result as a list of row-map lists (grouping sets). */
    @SuppressWarnings("unchecked")
    public static List<List<Map<String, Object>>> rowListsOf(String method, Object result) {
        if (!(result instanceof List<?> sets))
            throw new IllegalArgumentException(method + " must return a list of grouping set rows");
        List<List<Map<String, Object>>> out = new ArrayList<>();
        for (Object set : sets) {
            if (!(set instanceof List<?> rows))
                throw new IllegalArgumentException(method + " must return a list of grouping set rows");
            List<Map<String, Object>> copied = new ArrayList<>();
            for (Object item : rows) {
                if (!(item instanceof Map<?, ?>))
                    throw new IllegalArgumentException(method + " returned a non-map row");
                copied.add(new LinkedHashMap<>((Map<String, Object>) item));
            }
            out.add(List.copyOf(copied));
        }
        return List.copyOf(out);
    }

    /** Parses a grouping-sets argument (a list of lists of groupby expressions). */
    public static List<List<String>> groupingSets(Object raw) {
        if (!(raw instanceof List<?> sets)) return List.of();
        List<List<String>> out = new ArrayList<>();
        for (Object set : sets) {
            if (set == null) {
                out.add(List.of());
                continue;
            }
            if (!(set instanceof List<?> items))
                throw new IllegalArgumentException("grouping sets must be a list of lists");
            List<String> group = new ArrayList<>();
            for (Object item : items) group.add(String.valueOf(item));
            out.add(group);
        }
        return out;
    }

    private static Query queryOf(Object[] args, int domainIndex) {
        Map<String, Object> kw = map(args, args.length - 1);
        Object positional = args.length > domainIndex ? args[domainIndex] : null;
        return queryOf(kw, positional);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object[] args, int index) {
        return args.length > index && args[index] instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
    }

    /** Validates a CRUD override result as a list of value maps for batch create. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> maps(Object[] args, int index) {
        if (args.length <= index || args[index] == null) return List.of();
        if (!(args[index] instanceof List<?> items))
            throw new IllegalArgumentException("create_multi expects a list of value maps");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> m))
                throw new IllegalArgumentException("create_multi expects a list of value maps");
            out.add(new LinkedHashMap<>((Map<String, Object>) m));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(List<?> values) {
        return (List<Object>) values;
    }

    private static List<Integer> ints(Object[] args, int index) {
        return args.length > index ? Values.idsOf(args[index]) : List.of();
    }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }
}
