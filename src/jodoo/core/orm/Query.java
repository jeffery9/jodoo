package jodoo.core.orm;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Domain;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.expr.Values;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Odoo-style ORM query options: domain with active_test, order, offset and limit.
 * Immutable; each withX() returns a new Query so callers can safely reuse a base.
 */
public final class Query {
    public final List<Object> domain;
    public final String order;
    public final Integer offset;
    public final Integer limit;
    public final Boolean activeTest;
    private final List<OrderTerm> terms;

    public Query(List<Object> domain, String order, Integer offset, Integer limit, Boolean activeTest) {
        this.domain = domain == null ? List.of() : List.copyOf(domain);
        this.order = order;
        this.offset = offset;
        this.limit = limit;
        this.activeTest = activeTest;
        this.terms = parseOrder(order);
    }

    public static Query of() { return new Query(List.of(), null, null, null, null); }

    public Query domain(List<Object> d) { return new Query(d, order, offset, limit, activeTest); }
    public Query order(String o) { return new Query(domain, o, offset, limit, activeTest); }
    public Query offset(int o) { return new Query(domain, order, Math.max(0, o), limit, activeTest); }
    public Query limit(int l) { return new Query(domain, order, offset, Math.max(0, l), activeTest); }
    public Query activeTest(boolean v) { return new Query(domain, order, offset, limit, v); }

    /** Same ordering without offset/limit, for candidate sets already paged in SQL. */
    public Query withoutPaging() { return new Query(domain, order, 0, null, activeTest); }

    /** Odoo keyword-argument map carrying only the non-null query options. */
    public Map<String, Object> keywordArgs() {
        Map<String, Object> kw = new LinkedHashMap<>();
        if (order != null) kw.put("order", order);
        if (offset != null) kw.put("offset", offset);
        if (limit != null) kw.put("limit", limit);
        if (activeTest != null) kw.put("active_test", activeTest);
        return kw;
    }

    /** Domain with Odoo's implicit active=true filter when applicable. */
    public List<Object> effectiveDomain(String model, Registry reg) {
        Model m = reg.model(model);
        boolean auto = activeTest == null ? (m != null && m.fields.containsKey("active"))
                : activeTest;
        if (!auto || mentionsField(domain, "active")) return domain;
        List<Object> out = new ArrayList<>(domain);
        if (!out.isEmpty()) out.add(0, "&");
        out.add(List.of("active", "=", true));
        return out;
    }

    public boolean match(Env env, String model, int id) {
        return Domain.match(env, model, id, effectiveDomain(model, env.reg));
    }

    public List<OrderTerm> orderTerms() { return terms; }

    /** Sorts ids by order terms (stable, id ascending tie-break) then applies offset/limit. */
    public List<Integer> select(Env env, String model, Collection<Integer> ids) {
        List<Integer> all = new ArrayList<>(ids);
        if (!terms.isEmpty()) {
            all.sort(sortComparator(env, model));
        } else {
            all.sort(Integer::compareTo);
        }
        int from = offset == null ? 0 : Math.min(offset, all.size());
        int to = limit == null ? all.size() : Math.min(from + limit, all.size());
        return new ArrayList<>(all.subList(from, to));
    }

    private Comparator<Integer> sortComparator(Env env, String model) {
        return (a, b) -> {
            for (OrderTerm t : terms) {
                Object va = first(env, model, a, t.path);
                Object vb = first(env, model, b, t.path);
                int c = compare(va, vb);
                if (c != 0) return t.desc ? -c : c;
            }
            return Integer.compare(a, b);
        };
    }

    private static Object first(Env env, String model, int id, String path) {
        List<Object> vals = Values.path(env, model, id, path);
        return vals.isEmpty() ? null : vals.get(0);
    }

    /** Compares two sort values with nulls last, shared by recordsets and SQL fallbacks. */
    public static int compareValues(Object a, Object b) { return compare(a, b); }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int compare(Object a, Object b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;  // nulls last, Odoo SQL NULLS LAST
        if (b == null) return -1;
        if (a instanceof Number || b instanceof Number || a instanceof Boolean || b instanceof Boolean)
            return DecimalMath.compareLoose(a, b);
        if (a instanceof Comparable c && a.getClass().isInstance(b)) return c.compareTo(b);
        return a.toString().compareTo(b.toString());
    }

    private static boolean mentionsField(List<Object> tokens, String field) {
        for (Object token : tokens) {
            if (token instanceof Collection<?> leaf && leaf.size() == 3
                    && field.equals(String.valueOf(leaf.iterator().next()))) return true;
        }
        return false;
    }

    private static List<OrderTerm> parseOrder(String order) {
        if (order == null || order.isBlank()) return List.of();
        List<OrderTerm> out = new ArrayList<>();
        for (String part : order.split(",")) {
            String[] words = part.trim().split("\\s+");
            if (words.length == 0 || words[0].isEmpty())
                throw new IllegalArgumentException("invalid order clause: " + order);
            boolean desc = words.length > 1 && "desc".equalsIgnoreCase(words[1]);
            if (words.length > 2 && !"asc".equalsIgnoreCase(words[1]) && !"desc".equalsIgnoreCase(words[1]))
                throw new IllegalArgumentException("invalid order clause: " + order);
            out.add(new OrderTerm(words[0].toLowerCase(Locale.ROOT), desc));
        }
        return out;
    }

    public record OrderTerm(String path, boolean desc) {}
}
