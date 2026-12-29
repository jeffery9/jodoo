package jodoo.core.expr;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Field value coercion and dot-path traversal across relations. */
public final class Values {
    private Values() {}

    public static Object scalar(Reader env, String model, int id, String field) {
        List<Object> found = path(env, model, id, field);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Returns all values reachable along a dot path; relational hops any-match. */
    public static List<Object> path(Reader env, String model, int id, String path) {
        List<Object> current = List.of(id);
        String curModel = model;
        String[] segs = path.split("\\.");
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i];
            Model m = env.model(curModel);
            if (m == null) return List.of();
            FieldDef found = m.fields.get(seg);
            boolean pseudoId = found == null && "id".equals(seg);
            boolean pseudoDisplay = found == null && "display_name".equals(seg);
            FieldDef f = pseudoId || pseudoDisplay ? null : found;
            if (f == null && !pseudoId && !pseudoDisplay) return List.of();
            List<Object> next = new ArrayList<>();
            for (Object o : current) {
                if (!(o instanceof Integer rid)) continue;
                Object v = pseudoId ? rid : env.read(curModel, rid, seg);
                if (v == null) continue;
                if (f != null && f.type.isRelational()) next.addAll(idsOf(v));
                else next.add(v);
            }
            current = next;
            if (f != null && f.type.isRelational()) curModel = f.comodel;
            if (current.isEmpty()) break;
        }
        return current;
    }

    public static List<Integer> idsOf(Object v) {
        List<Integer> out = new ArrayList<>();
        if (v instanceof Integer i) out.add(i);
        else if (v instanceof Number n) out.add(n.intValue());
        else if (v instanceof Collection<?> c) {
            for (Object o : c) if (o instanceof Number n) out.add(n.intValue());
        }
        return out;
    }

    public static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof String s && !s.isEmpty()) {
            try { return Double.parseDouble(s); } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    public static boolean bool(Object v) {
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        return v != null && !v.toString().isEmpty();
    }

    /** Parses Odoo Reference notation {@code "model,id"} or RPC pair {@code [model, id]}. */
    public static String[] parseReference(Object v) {
        String model;
        String id;
        if (v instanceof List<?> l) {
            if (l.size() != 2) throw new IllegalArgumentException("invalid reference: " + v);
            model = String.valueOf(l.get(0));
            id = String.valueOf(l.get(1));
        } else {
            String s = String.valueOf(v);
            int comma = s.indexOf(',');
            if (comma < 0) throw new IllegalArgumentException("invalid reference: " + s);
            model = s.substring(0, comma).trim();
            id = s.substring(comma + 1).trim();
        }
        if (!model.matches("[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)*"))
            throw new IllegalArgumentException("invalid reference model: " + model);
        try {
            if (Integer.parseInt(id) <= 0) throw new NumberFormatException();
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid reference id: " + id);
        }
        return new String[]{model, id};
    }

    /** Odoo float_round semantics: exact decimal quantize with HALF_UP. */
    public static double round(double value, int digits) {
        if (digits < 0 || digits > 18)
            throw new IllegalArgumentException("digits out of range 0..18: " + digits);
        if (!Double.isFinite(value))
            throw new IllegalArgumentException("non-finite numeric value: " + value);
        return BigDecimal.valueOf(value).setScale(digits, RoundingMode.HALF_UP).doubleValue();
    }

    public static Object coerce(FieldDef f, Object v) {
        if (v == null) return null;
        return switch (f.type) {
            case INTEGER -> ((Number) v).intValue();
            case FLOAT -> {
                double d = ((Number) v).doubleValue();
                yield f.digits >= 0 ? round(d, f.digits) : d;
            }
            case MONETARY -> {
                double d = ((Number) v).doubleValue();
                yield f.digits >= 0 ? round(d, f.digits) : d;
            }
            case BOOLEAN -> Values.bool(v);
            case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE -> v.toString();
            case JSON -> v;
            case GEOMETRY -> jodoo.core.geo.GeoGeometry.parse(v, f).toWkt();
            case MANY2ONE -> idsOf(v).stream().findFirst().orElse(null);
            case ONE2MANY, MANY2MANY -> idsOf(v);
            case REFERENCE -> {
                String[] ref = parseReference(v);
                yield ref[0] + "," + ref[1];
            }
        };
    }

    /** Sentinel canonical key for a missing or null field value. */
    Object NULL_KEY = jodoo.core.store.Store.NULL_KEY;

    /** Canonical key for equality indexes, shared with {@code Store} implementations. */
    static Object indexKey(Object value) { return jodoo.core.store.Store.indexKey(value); }

    public static boolean compatible(FieldType t, Object v) {
        if (v == null) return true;
        return switch (t) {
            case INTEGER, FLOAT, MONETARY -> v instanceof Number;
            case BOOLEAN -> v instanceof Boolean;
            case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE -> v instanceof String;
            case JSON -> true;
            case GEOMETRY -> v instanceof jodoo.core.geo.GeoGeometry
                    || v instanceof CharSequence || v instanceof Map<?, ?>;
            case MANY2ONE -> v instanceof Number || v instanceof Collection<?>;
            case ONE2MANY, MANY2MANY -> v instanceof Collection<?> || v instanceof Number;
            case REFERENCE -> v instanceof String
                    || (v instanceof List<?> l && l.size() == 2);
        };
    }
}
