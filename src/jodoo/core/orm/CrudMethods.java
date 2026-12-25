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
 * with {@link Call#invokeSuper(Object...)}. This class supplies the implicit
 * bottom layer of those chains and lets the dataset and JSON-RPC dispatchers
 * enter the chain only when a model actually declares an override; models
 * without overrides keep the direct {@link Env} path.</p>
 *
 * <p>Canonical argument signatures (also used by declarative and Java addon
 * method layers): {@code create(vals)}, {@code write(ids, vals)},
 * {@code unlink(ids)}, {@code read(ids, fields)}, {@code search(domain, kw)},
 * {@code search_count(domain, kw)}, {@code search_read(domain, fields, kw)},
 * {@code read_group(groupby, aggregates, domain, kw)}, {@code name_get(ids)},
 * {@code name_search(needle, domain, limit)}. {@code kw} is always a map and
 * carries {@code order}, {@code offset}, {@code limit}, {@code active_test},
 * {@code domain}, {@code fields}, {@code groupby} or {@code aggregates}.</p>
 */
public final class CrudMethods {
    /** Sentinel returned by {@link #invoke} when the model has no override layer. */
    public static final Object PASSTHROUGH = new Object();

    /** Standard ORM methods that have an implicit base layer. */
    public static final Set<String> BASE = Set.of(
            "create", "write", "unlink", "read", "search", "search_count",
            "search_read", "read_group", "name_get", "name_search");

    private CrudMethods() {}

    public static boolean isBase(String method) {
        return method != null && BASE.contains(method);
    }

    /** True when the composed model declares at least one layer for a base CRUD method. */
    public static boolean overridden(Model model, String method) {
        if (!isBase(method) || model == null) return false;
        return !model.methodLayers(method).isEmpty();
    }

    /**
     * Invokes the model method chain when a base CRUD method is overridden,
     * otherwise returns {@link #PASSTHROUGH} so the caller uses direct ORM dispatch.
     */
    public static Object invoke(Env env, String model, String method,
                                List<Integer> ids, Object... args) throws Exception {
        return overridden(env.reg.model(model), method)
                ? env.invoke(model, ids, method, args) : PASSTHROUGH;
    }

    /** Executes the implicit bottom ORM layer reached by {@link Call#invokeSuper}. */
    public static Object invokeBase(Env env, String model, List<Integer> ids,
                                    String method, Object... args) throws Exception {
        return switch (method) {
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
                List<Map<String, Object>> rows = new ArrayList<>();
                for (int id : ints(args, 0)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    for (String f : fields)
                        if (!f.equals("id")) row.put(f, env.read(model, id, f));
                    rows.add(row);
                }
                yield rows;
            }
            case "search" -> env.search(model, queryOf(args, 0));
            case "search_count" -> env.searchCount(model, queryOf(args, 0));
            case "search_read" -> env.searchRead(model, queryOf(args, 0),
                    args.length > 1 ? strings(args[1]) : List.of());
            case "read_group" -> env.readGroup(model, queryOf(args, 2),
                    strings(args.length > 0 ? args[0] : null),
                    strings(args.length > 1 ? args[1] : null));
            case "name_get" -> env.nameGet(model, ints(args, 0));
            case "name_search" -> env.nameSearch(model,
                    args.length > 0 && args[0] != null ? String.valueOf(args[0]) : null,
                    args.length > 1 && args[1] instanceof List<?> l ? list(l)
                            : List.of(),
                    args.length > 2 && args[2] instanceof Number n ? n.intValue() : 0,
                    args.length > 3 && args[3] != null ? String.valueOf(args[3]) : "ilike");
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
