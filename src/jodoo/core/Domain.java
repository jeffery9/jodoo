package jodoo.core;

import jodoo.core.orm.Env;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Odoo-style prefix domain evaluator: & | ! plus [field, op, value]. */
public final class Domain {
    private Domain() {}

    public static boolean match(Env env, String model, int id, List<Object> tokens) {
        if (tokens == null || tokens.isEmpty()) return true;
        return parse(tokens, 0, env, model, id).value();
    }

    private static Res parse(List<Object> t, int pos, Env env, String model, int id) {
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

    private static boolean leaf(Env env, String model, int id, String field, String op, Object expected) {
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

    private record Res(boolean value, int next) {}
}
