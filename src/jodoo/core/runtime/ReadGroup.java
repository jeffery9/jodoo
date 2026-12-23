package jodoo.core.runtime;

import jodoo.core.Env;
import jodoo.core.FieldDef;
import jodoo.core.Values;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Odoo read_group: group matched records and evaluate aggregate specs. */
public final class ReadGroup {
    private ReadGroup() {}

    public record Aggregate(String field, String op) {
        public static Aggregate parse(String spec) {
            int colon = spec.lastIndexOf(':');
            if (colon < 0) return new Aggregate(spec, "sum");
            return new Aggregate(spec.substring(0, colon), spec.substring(colon + 1).toLowerCase());
        }
    }

    /** Returns rows containing groupby fields, __count, __domain and each requested aggregate. */
    public static List<Map<String, Object>> execute(Env env, String model, Query query,
                                                    List<String> groupBy, List<String> aggregates) {
        List<String> groups = groupBy == null ? List.of() : groupBy;
        List<Aggregate> aggs = new ArrayList<>();
        if (aggregates != null)
            for (String spec : aggregates) if (spec != null && !spec.isBlank()) aggs.add(Aggregate.parse(spec));

        List<Integer> ids = new ArrayList<>();
        for (int id : env.store.ids(model)) if (query.match(env, model, id)) ids.add(id);
        ids.sort(Integer::compareTo);

        Map<List<Object>, List<Integer>> buckets = new LinkedHashMap<>();
        for (int id : ids) {
            List<Object> key = new ArrayList<>();
            for (String g : groups) {
                List<Object> vals = Values.path(env, model, id, g);
                key.add(vals.isEmpty() ? null : vals.get(0));
            }
            buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(id);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<List<Object>, List<Integer>> e : buckets.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < groups.size(); i++) row.put(groups.get(i), e.getKey().get(i));
            row.put("__count", e.getValue().size());
            row.put("__domain", groupDomain(groups, e.getKey()));
            for (Aggregate a : aggs) row.put(a.field() + ":" + a.op(), aggregate(env, model, e.getValue(), a));
            rows.add(row);
        }

        if (query.order != null && !query.order.isBlank() && !rows.isEmpty()) {
            List<String> orderFields = new ArrayList<>();
            for (String part : query.order.split(",")) orderFields.add(part.trim().split("\\s+")[0]);
            rows.sort(Comparator.comparing((Map<String, Object> r) -> {
                List<Object> key = new ArrayList<>();
                for (String f : orderFields) {
                    Object v = r.containsKey(f) ? r.get(f) : r.get(f + ":sum");
                    key.add(v);
                }
                return key;
            }, ReadGroup::compareRows));
        }
        int from = query.offset == null ? 0 : Math.min(query.offset, rows.size());
        int to = query.limit == null ? rows.size() : Math.min(from + query.limit, rows.size());
        return new ArrayList<>(rows.subList(from, to));
    }

    private static List<Object> groupDomain(List<String> groups, List<Object> key) {
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            if (!out.isEmpty()) out.add("&");
            out.add(List.of(groups.get(i), "=", key.get(i)));
        }
        return out;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int compareRows(List<Object> a, List<Object> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            Object x = a.get(i), y = b.get(i);
            if (x == null && y == null) continue;
            if (x == null) return 1;
            if (y == null) return -1;
            int c;
            if (x instanceof Number || y instanceof Number)
                c = Double.compare(Values.num(x), Values.num(y));
            else if (x instanceof Comparable cx && x.getClass().isInstance(y)) c = cx.compareTo(y);
            else c = x.toString().compareTo(y.toString());
            if (c != 0) return c;
        }
        return 0;
    }

    private static Object aggregate(Env env, String model, List<Integer> ids, Aggregate agg) {
        FieldDef f = env.reg.model(model).fields.get(agg.field());
        if (f == null) throw new IllegalArgumentException("unknown aggregate field " + model + "." + agg.field());
        List<Object> vals = new ArrayList<>();
        for (int id : ids) {
            Object v = env.read(model, id, agg.field());
            if (v != null) vals.add(v);
        }
        return switch (agg.op()) {
            case "count" -> vals.size();
            case "sum" -> {
                double s = 0;
                for (Object v : vals) s += Values.num(v);
                yield s;
            }
            case "avg" -> {
                if (vals.isEmpty()) yield 0.0;
                double s = 0;
                for (Object v : vals) s += Values.num(v);
                yield s / vals.size();
            }
            case "min" -> minMax(vals, true);
            case "max" -> minMax(vals, false);
            default -> throw new IllegalArgumentException("unsupported aggregate: " + agg.op());
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Object minMax(List<Object> vals, boolean min) {
        if (vals.isEmpty()) return null;
        Object best = vals.get(0);
        for (int i = 1; i < vals.size(); i++) {
            Object v = vals.get(i);
            int c;
            if (v instanceof Number || best instanceof Number)
                c = Double.compare(Values.num(v), Values.num(best));
            else if (v instanceof Comparable cmp && v.getClass().isInstance(best)) c = cmp.compareTo(best);
            else c = v.toString().compareTo(best.toString());
            if (min ? c < 0 : c > 0) best = v;
        }
        return best;
    }
}
