package jodoo.core.expr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Small pure-Java expression language for runtime-authored compute rules.
 * Supports field paths, arithmetic, comparison, logic and sum/count/len/abs/if.
 * No Java compilation or class loading is needed when a rule changes.
 */
public final class Expr {
    private Expr() {}

    @FunctionalInterface
    public interface Node { Object eval(Reader env, String model, int id); }

    public static Node parse(String src) {
        Parser p = new Parser(src);
        Node node = p.parseOr();
        if (!p.peek().equals("EOF"))
            throw new IllegalArgumentException("trailing expression token: " + p.peek());
        return node;
    }

    private static final class Parser {
        private static final int MAX_DEPTH = 128;
        private final List<String> tok = new ArrayList<>();
        private int p = 0;
        private int depth = 0;

        Parser(String s) {
            int i = 0;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (Character.isWhitespace(c)) { i++; continue; }
                if (c == '\'' || c == '"') {
                    int start = ++i;
                    StringBuilder sb = new StringBuilder();
                    while (i < s.length() && s.charAt(i) != c) sb.append(s.charAt(i++));
                    tok.add("STR:" + sb);
                    i++;
                    continue;
                }
                if (Character.isDigit(c) || (c == '.' && i + 1 < s.length() && Character.isDigit(s.charAt(i + 1)))) {
                    int start = i;
                    while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
                    tok.add("NUM:" + s.substring(start, i));
                    continue;
                }
                if (Character.isLetter(c) || c == '_') {
                    int start = i;
                    while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i))
                            || s.charAt(i) == '_' || s.charAt(i) == '.')) i++;
                    tok.add("ID:" + s.substring(start, i));
                    continue;
                }
                String two = i + 1 < s.length() ? s.substring(i, i + 2) : "";
                if (List.of("==", "!=", ">=", "<=", "&&", "||").contains(two)) {
                    tok.add(two); i += 2; continue;
                }
                tok.add(String.valueOf(c));
                i++;
            }
            tok.add("EOF");
        }

        private String peek() { return tok.get(p); }
        private String next() { return tok.get(p++); }
        private boolean eat(String s) { if (peek().equals(s)) { p++; return true; } return false; }
        private boolean eatWord(String w) { if (peek().equals("ID:" + w)) { p++; return true; } return false; }
        private void enter() {
            if (++depth > MAX_DEPTH) throw new IllegalArgumentException("expression nesting too deep");
        }
        private void exit() { depth--; }

        Node parseOr() {
            enter();
            try {
                Node left = parseAnd();
                while (eatWord("or") || eat("||")) {
                    Node r = parseAnd();
                    Node l = left;
                    left = (env, m, id) -> Values.bool(l.eval(env, m, id)) || Values.bool(r.eval(env, m, id));
                }
                return left;
            } finally { exit(); }
        }

        Node parseAnd() {
            Node left = parseNot();
            while (eatWord("and") || eat("&&")) {
                Node r = parseNot();
                Node l = left;
                left = (env, m, id) -> Values.bool(l.eval(env, m, id)) && Values.bool(r.eval(env, m, id));
            }
            return left;
        }

        Node parseNot() {
            if (eatWord("not")) {
                enter();
                try {
                    Node inner = parseNot();
                    return (env, m, id) -> !Values.bool(inner.eval(env, m, id));
                } finally { exit(); }
            }
            return parseCmp();
        }

        Node parseCmp() {
            Node left = parseAdd();
            String op = peek();
            if (List.of("==", "!=", ">", ">=", "<", "<=", "=").contains(op)) {
                next();
                Node r = parseAdd();
                Node l = left;
                return (env, m, id) -> DomainCmp.apply(l.eval(env, m, id), r.eval(env, m, id), op);
            }
            return left;
        }

        Node parseAdd() {
            Node left = parseMul();
            while (peek().equals("+") || peek().equals("-")) {
                String op = next();
                Node r = parseMul();
                Node l = left;
                left = (env, m, id) -> {
                    Object a = l.eval(env, m, id), b = r.eval(env, m, id);
                    if (op.equals("+") && (a instanceof String || b instanceof String))
                        return String.valueOf(a) + String.valueOf(b);
                    double x = Values.num(a), y = Values.num(b);
                    return op.equals("+") ? DecimalMath.add(x, y) : DecimalMath.subtract(x, y);
                };
            }
            return left;
        }

        Node parseMul() {
            Node left = parseUnary();
            while (peek().equals("*") || peek().equals("/")) {
                String op = next();
                Node r = parseUnary();
                Node l = left;
                left = (env, m, id) -> {
                    double x = Values.num(l.eval(env, m, id)), y = Values.num(r.eval(env, m, id));
                    return op.equals("*") ? DecimalMath.multiply(x, y) : DecimalMath.divide(x, y);
                };
            }
            return left;
        }

        Node parseUnary() {
            if (eat("-")) {
                enter();
                try {
                    Node inner = parseUnary();
                    return (env, m, id) -> {
                        try { return DecimalMath.of(inner.eval(env, m, id)).negate().doubleValue(); }
                        catch (IllegalArgumentException ignored) { return 0.0; }
                    };
                } finally { exit(); }
            }
            return parsePrimary();
        }

        Node parsePrimary() {
            String t = next();
            if (t.startsWith("NUM:")) {
                double v = Double.parseDouble(t.substring(4));
                return (env, m, id) -> v == Math.rint(v) ? (Object) (int) v : v;
            }
            if (t.startsWith("STR:")) {
                String v = t.substring(4);
                return (env, m, id) -> v;
            }
            if (t.equals("(")) {
                Node inner = parseOr();
                if (!eat(")")) throw new IllegalArgumentException("missing ')' in expression");
                return inner;
            }
            if (t.startsWith("ID:")) {
                String name = t.substring(3);
                if (eat("(")) {
                    List<Node> args = new ArrayList<>();
                    if (!peek().equals(")")) {
                        args.add(parseOr());
                        while (eat(",")) args.add(parseOr());
                    }
                    if (!eat(")")) throw new IllegalArgumentException("missing ')' in call " + name);
                    return buildCall(name, args);
                }
                return (env, m, id) -> {
                    switch (name) {
                        case "true": return Boolean.TRUE;
                        case "false": return Boolean.FALSE;
                        case "null": return null;
                        default: {
                            List<Object> vals = Values.path(env, m, id, name);
                            return vals.isEmpty() ? null : vals.size() == 1 ? vals.get(0) : vals;
                        }
                    }
                };
            }
            throw new IllegalArgumentException("unexpected token: " + t);
        }

        private Node buildCall(String fn, List<Node> args) {
            return (env, m, id) -> {
                switch (fn) {
                    case "sum": {
                        java.math.BigDecimal s = java.math.BigDecimal.ZERO;
                        for (Object v : flatten(args.get(0).eval(env, m, id))) {
                            try { s = s.add(DecimalMath.of(v)); }
                            catch (IllegalArgumentException ignored) { /* non-numeric values sum as zero */ }
                        }
                        return s.doubleValue();
                    }
                    case "count": return flatten(args.get(0).eval(env, m, id)).size();
                    case "len": {
                        Object v = args.get(0).eval(env, m, id);
                        return v == null ? 0 : v instanceof Collection<?> c ? c.size() : v.toString().length();
                    }
                    case "abs": return Math.abs(Values.num(args.get(0).eval(env, m, id)));
                    case "min": {
                        double best = Double.POSITIVE_INFINITY;
                        for (Object v : flatten(args.get(0).eval(env, m, id))) best = Math.min(best, Values.num(v));
                        return best == Double.POSITIVE_INFINITY ? 0.0 : best;
                    }
                    case "max": {
                        double best = Double.NEGATIVE_INFINITY;
                        for (Object v : flatten(args.get(0).eval(env, m, id))) best = Math.max(best, Values.num(v));
                        return best == Double.NEGATIVE_INFINITY ? 0.0 : best;
                    }
                    case "if": return Values.bool(args.get(0).eval(env, m, id))
                            ? args.get(1).eval(env, m, id) : args.get(2).eval(env, m, id);
                    default: throw new IllegalArgumentException("unknown function: " + fn);
                }
            };
        }

        private List<Object> flatten(Object v) {
            if (v == null) return List.of();
            if (v instanceof Collection<?> c) return new ArrayList<>(c);
            return List.of(v);
        }
    }

    private static final class DomainCmp {
        static Object apply(Object a, Object b, String op) {
            if (a == null || b == null) return switch (op) {
                case "==", "=" -> a == b;
                case "!=" -> a != b;
                default -> false;
            };
            int c;
            try {
                c = (a instanceof Number || b instanceof Number)
                        ? DecimalMath.compare(a, b)
                        : a.toString().compareTo(b.toString());
            } catch (IllegalArgumentException nonDecimal) {
                c = Double.compare(Values.num(a), Values.num(b));
            }
            return switch (op) {
                case "==", "=" -> c == 0;
                case "!=" -> c != 0;
                case ">" -> c > 0;
                case ">=" -> c >= 0;
                case "<" -> c < 0;
                case "<=" -> c <= 0;
                default -> throw new IllegalArgumentException("unknown comparison: " + op);
            };
        }
    }
}
