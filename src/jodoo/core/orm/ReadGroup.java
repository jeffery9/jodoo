package jodoo.core.orm;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Domain;
import jodoo.core.expr.Principal;
import jodoo.core.expr.Temporal;
import jodoo.core.expr.Values;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.store.Store;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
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

    /** One parsed read_group column: plain field, date granularity or date number property. */
    private record GroupSpec(String key, String field, FieldType type,
                             String granularity, String property) {}

    private record GroupOptions(ZoneId zone, int weekStart) {}

    /**
     * Maps read_group expressions to the base model fields whose ACL must be checked:
     * {@code field:granularity}, {@code field:property} and {@code field.property}.
     */
    public static List<String> accessFields(List<String> groupBy) {
        if (groupBy == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String g : groupBy) {
            if (g == null) { out.add(null); continue; }
            int cut = g.indexOf(':');
            if (cut < 0) cut = g.indexOf('.');
            out.add(cut > 0 ? g.substring(0, cut) : g);
        }
        return out;
    }

    private static GroupSpec parseGroup(Model m, String spec, String model) {
        if (spec == null || spec.isBlank())
            throw new IllegalArgumentException("invalid groupby field: " + spec);
        int colon = spec.indexOf(':');
        if (colon >= 0) {
            String field = spec.substring(0, colon);
            String selector = spec.substring(colon + 1);
            if (field.isEmpty() || selector.isEmpty())
                throw new IllegalArgumentException("invalid groupby expression: " + spec);
            FieldDef f = m == null ? null : m.fields.get(field);
            if (f == null)
                throw new IllegalArgumentException("unknown groupby field " + model + "." + field);
            if (f.type != FieldType.DATE && f.type != FieldType.DATETIME)
                throw new IllegalArgumentException("groupby granularity requires a DATE or DATETIME field: "
                        + model + "." + spec);
            if (Temporal.isGranularity(selector))
                return new GroupSpec(spec, field, f.type, selector, null);
            if (Temporal.isProperty(selector)) {
                if (!Temporal.supports(f.type, selector))
                    throw new IllegalArgumentException("date property " + selector
                            + " is not supported for " + f.type + " field " + model + "." + field);
                return new GroupSpec(spec, field, f.type, null, selector);
            }
            throw new IllegalArgumentException("unknown groupby granularity or property: " + spec);
        }
        int dot = spec.indexOf('.');
        if (dot > 0) {
            String field = spec.substring(0, dot);
            String selector = spec.substring(dot + 1);
            FieldDef f = m == null ? null : m.fields.get(field);
            if (f == null)
                throw new IllegalArgumentException("unknown groupby field " + model + "." + field);
            if (f.type == FieldType.DATE || f.type == FieldType.DATETIME) {
                if (selector.isEmpty() || selector.indexOf('.') >= 0)
                    throw new IllegalArgumentException("invalid groupby date property: " + spec);
                if (!Temporal.isProperty(selector))
                    throw new IllegalArgumentException("unknown date property " + selector
                            + " in groupby " + model + "." + spec);
                if (!Temporal.supports(f.type, selector))
                    throw new IllegalArgumentException("date property " + selector
                            + " is not supported for " + f.type + " field " + model + "." + field);
                return new GroupSpec(spec, field, f.type, null, selector);
            }
            if (f.type.isRelational()) return new GroupSpec(spec, spec, null, null, null);
            throw new IllegalArgumentException("invalid groupby expression: " + spec);
        }
        if ("id".equals(spec)) return new GroupSpec(spec, spec, FieldType.INTEGER, null, null);
        if ("display_name".equals(spec)) return new GroupSpec(spec, spec, FieldType.CHAR, null, null);
        FieldDef f = m == null ? null : m.fields.get(spec);
        if (f == null)
            throw new IllegalArgumentException("unknown groupby field " + model + "." + spec);
        return new GroupSpec(spec, spec, f.type, null, null);
    }

    private static GroupOptions options(Env env) {
        return new GroupOptions(Temporal.zone(env.context()), weekStart(env));
    }

    /** Reads the active language's res.lang week_start (1=Monday..7=Sunday), defaulting to Sunday. */
    private static int weekStart(Env env) {
        if (env.reg.model("res.lang") == null) return 7;
        String lang = I18nService.activeLang(env);
        try {
            List<Integer> ids = env.search("res.lang", Query.of()
                    .domain(List.of(List.of("code", "=", lang))).activeTest(false));
            if (ids.isEmpty())
                ids = env.search("res.lang", Query.of()
                        .domain(List.of(List.of("url_code", "=", lang))).activeTest(false));
            if (ids.isEmpty()) return 7;
            Object raw = env.read("res.lang", ids.get(0), "week_start");
            int value = raw == null ? 7 : Integer.parseInt(String.valueOf(raw).trim());
            return value >= 1 && value <= 7 ? value : 7;
        } catch (RuntimeException e) {
            return 7;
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
        return execute(env, model, query, effective, rule, groupBy, aggregates, principal, false);
    }

    /** Same as {@link #execute} with formatted date/datetime granularity group labels. */
    public static List<Map<String, Object>> executeFormatted(Env env, String model, Query query,
                                                             List<Object> effective, List<Object> rule,
                                                             List<String> groupBy, List<String> aggregates,
                                                             Principal principal) {
        return execute(env, model, query, effective, rule, groupBy, aggregates, principal, true);
    }

    private static List<Map<String, Object>> execute(Env env, String model, Query query,
                                                     List<Object> effective, List<Object> rule,
                                                     List<String> groupBy, List<String> aggregates,
                                                     Principal principal, boolean formatted) {
        List<String> groups = groupBy == null ? List.of() : groupBy;
        Model m = env.reg.model(model);
        List<GroupSpec> specs = new ArrayList<>();
        for (String g : groups) specs.add(parseGroup(m, g, model));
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
        if (spec != null && spec.exact()) {
            List<String> pushGroups = pushableGroups(m, specs);
            List<String> pushAggs = pushableAggregates(m, aggs);
            if (pushGroups != null && pushAggs != null) {
                List<Store.GroupRow> pushed =
                        env.store.groupCandidates(model, spec, pushGroups, pushAggs);
                if (pushed != null)
                    return formatRows(finish(pushedRows(m, groups, aggs, pushed), query),
                            specs, formatted);
            }
        }

        GroupOptions opts = options(env);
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
            for (GroupSpec gs : specs) key.add(groupValue(env, model, id, gs, opts));
            buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(id);
        }

        int rangeIndex = rangeIndex(specs);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map.Entry<List<Object>, List<Integer>> e : buckets.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 0; i < specs.size(); i++)
                row.put(specs.get(i).key(), e.getKey().get(i));
            row.put("__count", e.getValue().size());
            row.put("__domain", groupDomain(specs, e.getKey(), opts));
            if (rangeIndex >= 0) {
                GroupSpec rg = specs.get(rangeIndex);
                Object label = e.getKey().get(rangeIndex);
                row.put("__range", label == null ? null : Temporal.range(
                        rg.type(), String.valueOf(label), rg.granularity(), opts.zone()));
            }
            for (Aggregate a : aggs) row.put(a.field() + ":" + a.op(), aggregate(env, model, e.getValue(), a));
            rows.add(row);
        }
        return formatRows(finish(rows, query), specs, formatted);
    }

    /** Replaces date/datetime granularity labels with formatted labels after ordering/paging. */
    private static List<Map<String, Object>> formatRows(List<Map<String, Object>> rows,
                                                        List<GroupSpec> specs, boolean formatted) {
        if (!formatted) return rows;
        for (Map<String, Object> row : rows) {
            for (GroupSpec gs : specs) {
                if (gs.granularity() == null) continue;
                Object label = row.get(gs.key());
                if (label != null)
                    row.put(gs.key(), Temporal.formattedLabel(String.valueOf(label), gs.granularity()));
            }
        }
        return rows;
    }

    private static Object groupValue(Env env, String model, int id, GroupSpec gs, GroupOptions opts) {
        if (gs.granularity() != null) {
            Object raw = Values.scalar(env, model, id, gs.field());
            return Temporal.groupLabel(gs.type(), raw, gs.granularity(), opts.zone(), opts.weekStart());
        }
        if (gs.property() != null) {
            Object raw = Values.scalar(env, model, id, gs.field());
            return Temporal.property(gs.type(), raw, gs.property(), opts.zone());
        }
        List<Object> vals = Values.path(env, model, id, gs.key());
        return vals.isEmpty() ? null : vals.get(0);
    }

    private static int rangeIndex(List<GroupSpec> specs) {
        for (int i = 0; i < specs.size(); i++)
            if (specs.get(i).granularity() != null) return i;
        return -1;
    }

    /** Stored local scalar group fields the SQL GROUP BY pushdown can reproduce exactly. */
    private static List<String> pushableGroups(Model m, List<GroupSpec> specs) {
        if (m == null) return null;
        List<String> out = new ArrayList<>();
        for (GroupSpec g : specs) {
            if (g.granularity() != null || g.property() != null) return null;
            if (!pushableScalar(m, g.field())) return null;
            out.add(g.key());
        }
        return out;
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
        if (f.isComputed() && !f.store) return false;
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
        List<GroupSpec> plain = new ArrayList<>();
        for (String g : groups) plain.add(new GroupSpec(g, g, null, null, null));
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
            row.put("__domain", groupDomain(plain, key, null));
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

    private static List<Object> groupDomain(List<GroupSpec> specs, List<Object> key,
                                            GroupOptions opts) {
        List<Object> leaves = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++) {
            GroupSpec gs = specs.get(i);
            Object value = key.get(i);
            if (gs.granularity() != null) {
                if (value == null) {
                    leaves.add(Arrays.asList(gs.field(), "=", null));
                } else {
                    List<String> range = Temporal.range(gs.type(), String.valueOf(value),
                            gs.granularity(), opts.zone());
                    leaves.add(List.of(gs.field(), ">=", range.get(0)));
                    leaves.add(List.of(gs.field(), "<", range.get(1)));
                }
            } else if (gs.property() != null) {
                String path = gs.field() + "." + gs.property();
                leaves.add(value == null ? Arrays.asList(path, "=", null)
                        : List.of(path, "=", value));
            } else {
                leaves.add(value == null ? Arrays.asList(gs.key(), "=", null)
                        : List.of(gs.key(), "=", value));
            }
        }
        if (leaves.isEmpty()) return List.of();
        List<Object> out = new ArrayList<>();
        for (int i = 0; i < leaves.size() - 1; i++) out.add("&");
        out.addAll(leaves);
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
                c = DecimalMath.compareLoose(x, y);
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
                java.math.BigDecimal s = java.math.BigDecimal.ZERO;
                for (Object v : vals) s = s.add(DecimalMath.of(v));
                yield s.doubleValue();
            }
            case "avg" -> {
                if (vals.isEmpty()) yield 0.0;
                java.math.BigDecimal s = java.math.BigDecimal.ZERO;
                for (Object v : vals) s = s.add(DecimalMath.of(v));
                yield s.divide(java.math.BigDecimal.valueOf(vals.size()), DecimalMath.MAX_DIGITS,
                        java.math.RoundingMode.HALF_UP).doubleValue();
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
                c = DecimalMath.compareLoose(v, best);
            else if (v instanceof Comparable cmp && v.getClass().isInstance(best)) c = cmp.compareTo(best);
            else c = v.toString().compareTo(best.toString());
            if (min ? c < 0 : c > 0) best = v;
        }
        return best;
    }
}
