package jodoo.core.expr;

import jodoo.core.runtime.Store;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Odoo-style prefix domain evaluator: & | ! plus [field, op, value]. */
public final class Domain {
    private Domain() {}

    public static boolean match(Reader env, String model, int id, List<Object> tokens) {
        if (tokens == null || tokens.isEmpty()) return true;
        return parse(tokens, 0, env, model, id).value();
    }

    private static Res parse(List<Object> t, int pos, Reader env, String model, int id) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            Res a = parse(t, pos + 1, env, model, id);
            Res b = parse(t, a.next, env, model, id);
            return new Res(a.value() && b.value(), b.next);
        }
        if ("|".equals(head)) {
            Res a = parse(t, pos + 1, env, model, id);
            Res b = parse(t, a.next, env, model, id);
            return new Res(a.value() || b.value(), b.next);
        }
        if ("!".equals(head)) {
            Res a = parse(t, pos + 1, env, model, id);
            return new Res(!a.value(), a.next);
        }
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        return new Res(leaf(env, model, id, String.valueOf(arr[0]), String.valueOf(arr[1]), arr[2]), pos + 1);
    }

    private static boolean leaf(Reader env, String model, int id, String field, String op, Object expected) {
        List<Object> vals = Values.path(env, model, id, field);
        return switch (op) {
            case "=", "==" -> vals.stream().anyMatch(v -> eq(v, expected));
            case "!=", "<>" -> vals.stream().noneMatch(v -> eq(v, expected));
            case ">" -> vals.stream().anyMatch(v -> cmp(v, expected) > 0);
            case ">=" -> vals.stream().anyMatch(v -> cmp(v, expected) >= 0);
            case "<" -> vals.stream().anyMatch(v -> cmp(v, expected) < 0);
            case "<=" -> vals.stream().anyMatch(v -> cmp(v, expected) <= 0);
            case "in" -> vals.stream().anyMatch(v -> asList(expected).stream().anyMatch(e -> eq(v, e)));
            case "not in" -> vals.stream().noneMatch(v -> asList(expected).stream().anyMatch(e -> eq(v, e)));
            case "ilike" -> vals.stream().anyMatch(v -> like(v, expected, true, false));
            case "not ilike" -> vals.stream().noneMatch(v -> like(v, expected, true, false));
            case "like" -> vals.stream().anyMatch(v -> like(v, expected, false, false));
            case "not like" -> vals.stream().noneMatch(v -> like(v, expected, false, false));
            case "=?", "=ilike" -> !Values.bool(expected)
                    || vals.stream().anyMatch(v -> eq(v, expected));
            default -> throw new IllegalArgumentException("unsupported domain operator: " + op);
        };
    }

    private static List<Object> asList(Object v) {
        if (v instanceof Collection<?> c) return new java.util.ArrayList<>(c);
        return List.of(v);
    }

    /** Odoo ilike/like: substring match, or SQL-style % and _ wildcards when present. */
    private static boolean like(Object value, Object expected, boolean insensitive, boolean negated) {
        if (value == null) return negated;
        String text = insensitive ? value.toString().toLowerCase(Locale.ROOT) : value.toString();
        String pat = String.valueOf(expected);
        if (insensitive) pat = pat.toLowerCase(Locale.ROOT);
        boolean matched;
        if (pat.contains("%") || pat.contains("_")) {
            StringBuilder rx = new StringBuilder("^");
            for (char c : pat.toCharArray()) {
                if (c == '%') rx.append(".*");
                else if (c == '_') rx.append('.');
                else rx.append(Pattern.quote(String.valueOf(c)));
            }
            rx.append('$');
            matched = Pattern.compile(rx.toString(), Pattern.DOTALL).matcher(text).matches();
        } else {
            matched = text.contains(pat);
        }
        return negated != matched;
    }

    private static boolean eq(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number || b instanceof Number) {
            try { return Double.compare(Values.num(a), Values.num(b)) == 0; }
            catch (Exception ignored) {}
        }
        return a.equals(b);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static int cmp(Object a, Object b) {
        if (a == null || b == null) return -1;
        if (a instanceof Number || b instanceof Number) return Double.compare(Values.num(a), Values.num(b));
        if (a instanceof Comparable c && a.getClass().isInstance(b)) return c.compareTo(b);
        return a.toString().compareTo(b.toString());
    }

    /**
     * Returns a superset of ids that may match an indexed prefix domain, or {@code null}
     * when no indexed equality leaf applies. Only top-level {@code &} conjuncts of
     * {@code =}, {@code ==}, {@code =?} and {@code in} leaves on local stored fields
     * are used; every candidate is still checked with {@link #match}.
     */
    public static Set<Integer> candidates(Store store, String model, List<Object> tokens) {
        if (store == null || model == null || tokens == null || tokens.isEmpty()) return null;
        return parseCandidates(store, model, tokens, 0).ids;
    }

    private static Res2 parseCandidates(Store store, String model, List<Object> t, int pos) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        Object head = t.get(pos);
        if ("&".equals(head)) {
            Res2 a = parseCandidates(store, model, t, pos + 1);
            Res2 b = parseCandidates(store, model, t, a.next);
            return new Res2(intersect(a.ids, b.ids), b.next);
        }
        if ("|".equals(head) || "!".equals(head))
            return new Res2(null, skip(t, pos));
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        Object[] arr = leaf.toArray();
        return new Res2(indexedLeaf(store, model,
                String.valueOf(arr[0]), String.valueOf(arr[1]), arr[2]), pos + 1);
    }

    private static int skip(List<Object> t, int pos) {
        if (pos >= t.size()) throw new IllegalArgumentException("unexpected end of domain");
        Object head = t.get(pos);
        if ("&".equals(head) || "|".equals(head)) {
            int a = skip(t, pos + 1);
            return skip(t, a);
        }
        if ("!".equals(head)) return skip(t, pos + 1);
        if (!(head instanceof Collection<?> leaf) || leaf.size() != 3)
            throw new IllegalArgumentException("invalid domain term: " + head);
        return pos + 1;
    }

    private static Set<Integer> indexedLeaf(Store store, String model,
                                            String field, String op, Object expected) {
        if (field.contains(".")) return null;
        if ("=".equals(op) || "==".equals(op)) return lookup(store, model, field, expected);
        if ("=?".equals(op)) return Values.bool(expected)
                ? lookup(store, model, field, expected) : null;
        if ("in".equals(op)) {
            Collection<?> vals = expected instanceof Collection<?> c ? c : List.of(expected);
            Set<Integer> out = new HashSet<>();
            for (Object v : vals) {
                Set<Integer> hits = lookup(store, model, field, v);
                if (hits == null) return null;
                out.addAll(hits);
            }
            return out;
        }
        return null;
    }

    private static Set<Integer> lookup(Store store, String model, String field, Object expected) {
        if (expected != null && !(expected instanceof Number || expected instanceof Boolean
                || expected instanceof CharSequence)) return null;
        return store.indexLookup(model, field, Store.indexKey(expected));
    }

    private static Set<Integer> intersect(Set<Integer> a, Set<Integer> b) {
        if (a == null) return b;
        if (b == null) return a;
        Set<Integer> small = a.size() <= b.size() ? a : b;
        Set<Integer> large = small == a ? b : a;
        Set<Integer> out = new HashSet<>();
        for (int id : small) if (large.contains(id)) out.add(id);
        return out;
    }

    private record Res(boolean value, int next) {}
    private record Res2(Set<Integer> ids, int next) {}
}
