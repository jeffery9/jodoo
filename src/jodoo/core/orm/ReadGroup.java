package jodoo.core.orm;

import jodoo.core.expr.Domain;
import jodoo.core.expr.Principal;
import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.store.Store;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /**
     * Returns rows containing groupby fields, __count, __domain and each requested
     * aggregate. Exact candidate specifications over stored scalar fields are pushed
     * into one parameterised SQL GROUP BY query when the store supports it; every
     * other case evaluates the compiled domain and record rule over candidate ids.
     */
    public static List<Map<String, Object>> execute(Env env, String model, Query query,
                                                    List<Object> effective, List<Object> rule,
                                                    List<String> groupBy, List<String> aggregates,
                                                    Principal principal) {
        List<String> groups = groupBy == null ? List.of() : groupBy;
        List<Aggregate> aggs = new ArrayList<>();
        if (aggregates != null)
            for (String spec : aggregates) if (spec != null && !spec.isBlank()) {
                Aggregate agg = Aggregate.parse(spec);
                // __count is always emitted as its own row key.
                if (!"__count".equals(agg.field())) aggs.add(agg);
            }

        Store.CandidateSpec spec = Domain.candidateSpec(env, model, effective);
        if (spec != null && rule != null && !rule.isEmpty()) {
            Store.CandidateSpec ruleSpec = Domain.candidateSpec(env, model, rule);
            spec = Domain.andSpecs(spec, ruleSpec);
        }
        Model m = env.reg.model(model);
        if (spec != null && spec.exact()) {
            List<String> pushGroups = pushableGroups(m, groups);
            List<String> pushAggs = pushableAggregates(m, aggs);
            if (pushGroups != null && pushAggs != null) {
                List<Store.GroupRow> pushed =
                        env.store.groupCandidates(model, spec, pushGroups, pushAggs);
                if (pushed != null) return finish(pushedRows(m, groups, aggs, pushed), query);
            }
        }

        Domain.Compiled compiled = Domain.compile(env, model, effective, principal);
        Domain.Compiled ruleCompiled = rule == null || rule.isEmpty()
                ? null : Domain.compile(env, model, rule, principal);
        List<Integer> ids = new ArrayList<>();
        List<Integer> pushedIds = spec == null ? null
                : env.store.candidateIds(model, spec, List.of(), null, null);
        if (pushedIds != null) ids.addAll(pushedIds);
        else ids.addAll(env.store.ids(model));
        ids.sort(Integer::compareTo);
        env.prefetch(model, ids);
        List<Integer> matched = new ArrayList<>();
        for (int id : ids)
            if (compiled.match(env, id)
                    && (ruleCompiled == null || ruleCompiled.match(env, id)))
                matched.add(id);

        Map<List<Object>, List<Integer>> buckets = new LinkedHashMap<>();
        for (int id : matched) {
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
        return finish(rows, query);
    }

    /** Stored local scalar group fields the SQL GROUP BY pushdown can reproduce exactly. */
    private static List<String> pushableGroups(Model m, List<String> groups) {
        if (m == null) return null;
        for (String g : groups) if (!pushableScalar(m, g)) return null;
        return List.copyOf(groups);
    }

    /** Numeric stored fields and ops the SQL aggregate pushdown can reproduce exactly. */
    private static List<String> pushableAggregates(Model m, List<Aggregate> aggs) {
        if (m == null) return null;
        List<String> out = new ArrayList<>();
        for (Aggregate a : aggs) {
            if (!Set.of("count", "sum", "avg", "min", "max").contains(a.op())) return null;
            if (a.field() == null || !pushableScalar(m, a.field())) return null;
            FieldDef f = m.fields.get(a.field());
            if (!"count".equals(a.op())
                    && !switch (f.type) {
                        case INTEGER, FLOAT, MONETARY -> true;
                        default -> false;
                    }) return null;
            out.add(a.field() + ":" + a.op());
        }
        return out;
    }

    private static boolean pushableScalar(Model m, String name) {
        FieldDef f = m.fields.get(name);
        if (f == null || m.proxyOf(name) != null) return false;
        if (f.compute != null && !f.store) return false;
        if (!unmasked(f) || I18nService.isTranslatable(f)) return false;
        return switch (f.type) {
            case INTEGER, FLOAT, MONETARY, BOOLEAN, CHAR, TEXT, SELECTION, DATE, DATETIME -> true;
            default -> false;
        };
    }

    private static boolean unmasked(FieldDef f) {
        if (f.maskPolicy != null && !"none".equals(f.maskPolicy)) return false;
        return f.protectMode == null || "none".equals(f.protectMode);
    }

    private static List<Map<String, Object>> pushedRows(Model m, List<String> groups,
                                                        List<Aggregate> aggs,
                                                        List<Store.GroupRow> pushed) {
        List<Store.GroupRow> sorted = new ArrayList<>(pushed);
        sorted.sort(Comparator.comparingInt(Store.GroupRow::firstId));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Store.GroupRow gr : sorted) {
            Map<String, Object> row = new LinkedHashMap<>();
            List<Object> key = new ArrayList<>();
            for (int i = 0; i < groups.size(); i++) {
                FieldDef f = m.fields.get(groups.get(i));
                Object raw = gr.keys().size() > i ? gr.keys().get(i) : null;
                Object value = raw == null ? null : Values.coerce(f, raw);
                key.add(value);
                row.put(groups.get(i), value);
            }
            row.put("__count", gr.count());
            row.put("__domain", groupDomain(groups, key));
            for (Aggregate a : aggs) {
                String k = a.field() + ":" + a.op();
                row.put(k, normalizeAggregate(m, a, gr.aggregates().get(k)));
            }
            rows.add(row);
        }
        return rows;
    }

    /** Restores Java aggregate value types from raw SQL numeric results. */
    private static Object normalizeAggregate(Model m, Aggregate a, Object raw) {
        if (raw == null) {
            return "sum".equals(a.op()) || "avg".equals(a.op()) ? Double.valueOf(0.0) : null;
        }
        if (!(raw instanceof Number n)) return raw;
        return switch (a.op()) {
            case "count" -> Integer.valueOf(n.intValue());
            case "sum", "avg" -> Double.valueOf(n.doubleValue());
            case "min", "max" -> {
                FieldDef f = m.fields.get(a.field());
                yield f == null ? raw : Values.coerce(f, raw);
            }
            default -> raw;
        };
    }

    private static List<Map<String, Object>> finish(List<Map<String, Object>> rows, Query query) {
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
            out.add(java.util.Arrays.asList(groups.get(i), "=", key.get(i)));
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
            case "bbox", "geo_bbox" -> boundingBox(f, vals);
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

    /** Union bounding box for GEOMETRY read_group aggregates, mapped through R35 if needed. */
    private static Object boundingBox(FieldDef f, List<Object> vals) {
        if (f.type != FieldType.GEOMETRY)
            throw new IllegalArgumentException("bbox aggregate requires a GEOMETRY field: " + f.name);
        jodoo.core.geo.GeoGeometry.Bbox out = null;
        for (Object v : vals) {
            try {
                jodoo.core.geo.GeoGeometry.Bbox b = jodoo.core.geo.GeoGeometry.parse(v, f).bbox();
                out = out == null ? b : out.union(b);
            } catch (IllegalArgumentException ignored) { /* skip unreadable geometry */ }
        }
        return out == null ? null : out.toList();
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
