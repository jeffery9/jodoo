package jodoo.core.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON codec using only the JDK. */
public final class Json {
    private static final int MAX_DEPTH = 64;
    private Json() {}

    public static Object parse(String s) {
        if (s == null) throw new IllegalArgumentException("JSON input is null");
        Parser p = new Parser(s);
        Object v = p.value();
        p.ws();
        if (p.i != s.length()) throw new IllegalArgumentException("trailing JSON content at " + p.i);
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(String s) {
        Object parsed = parse(s);
        if (!(parsed instanceof Map<?, ?>))
            throw new IllegalArgumentException("JSON root must be an object");
        return (Map<String, Object>) parsed;
    }

    public static String stringify(Object v) {
        return stringify(v, 1024);
    }

    public static String stringify(Object v, int capacity) {
        StringBuilder sb = new StringBuilder(Math.max(32, capacity));
        write(v, sb);
        return sb.toString();
    }

    private static void write(Object v, StringBuilder sb) { write(v, sb, 0); }

    private static void write(Object v, StringBuilder sb, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nesting too deep");
        if (v == null) sb.append("null");
        else if (v instanceof String s) {
            sb.append('"');
            int n = s.length();
            int segment = 0;
            for (int i = 0; i < n; i++) {
                char c = s.charAt(i);
                if (c >= 0x20 && c != '"' && c != '\\') continue;
                if (i > segment) sb.append(s, segment, i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> sb.append(String.format("\\u%04x", (int) c));
                }
                segment = i + 1;
            }
            if (segment < n) sb.append(s, segment, n);
            sb.append('"');
        } else if (v instanceof Number || v instanceof Boolean) {
            if ((v instanceof Double d && !Double.isFinite(d))
                    || (v instanceof Float f && !Float.isFinite(f)))
                throw new IllegalArgumentException("non-finite JSON number");
            sb.append(v);
        }
        else if (v instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                write(String.valueOf(e.getKey()), sb, depth);
                sb.append(':');
                write(e.getValue(), sb, depth + 1);
            }
            sb.append('}');
        } else if (v instanceof Iterable<?> it) {
            sb.append('[');
            boolean first = true;
            for (Object o : it) {
                if (!first) sb.append(',');
                first = false;
                write(o, sb, depth + 1);
            }
            sb.append(']');
        } else sb.append('"').append(v).append('"');
    }

    private static final class Parser {
        final String s;
        int i = 0;
        int depth = 0;
        Parser(String s) { this.s = s; }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        char peek() {
            if (i < s.length() && s.charAt(i) > ' ') return s.charAt(i);
            ws();
            return i < s.length() ? s.charAt(i) : '\0';
        }

        private void enter() {
            if (++depth > MAX_DEPTH) throw new IllegalArgumentException("JSON nesting too deep");
        }

        Object value() {
            char c = peek();
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> str();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        Object literal(String lit, Object v) {
            if (!s.startsWith(lit, i)) throw new IllegalArgumentException("bad literal at " + i);
            i += lit.length();
            return v;
        }

        Map<String, Object> object() {
            enter();
            try {
                i++; // {
                Map<String, Object> m = new LinkedHashMap<>();
                if (peek() == '}') { i++; return m; }
                while (true) {
                    if (peek() != '"') throw new IllegalArgumentException("expected key at " + i);
                    String k = str();
                    if (peek() != ':') throw new IllegalArgumentException("expected ':' at " + i);
                    i++;
                    m.put(k, value());
                    char c = peek();
                    if (c == ',') { i++; continue; }
                    if (c == '}') { i++; return m; }
                    throw new IllegalArgumentException("expected ',' or '}' at " + i);
                }
            } finally { depth--; }
        }

        List<Object> array() {
            enter();
            try {
                i++; // [
                List<Object> out = new ArrayList<>();
                if (peek() == ']') { i++; return out; }
                while (true) {
                    out.add(value());
                    char c = peek();
                    if (c == ',') { i++; continue; }
                    if (c == ']') { i++; return out; }
                    throw new IllegalArgumentException("expected ',' or ']' at " + i);
                }
            } finally { depth--; }
        }

        String str() {
            i++; // "
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c < 0x20)
                    throw new IllegalArgumentException("unescaped control character at " + (i - 1));
                if (c == '\\') {
                    if (i >= s.length())
                        throw new IllegalArgumentException("truncated escape at " + (i - 1));
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (i + 4 > s.length())
                                throw new IllegalArgumentException("truncated unicode escape at " + i);
                            int code;
                            try {
                                code = Integer.parseInt(s.substring(i, i + 4), 16);
                            } catch (NumberFormatException bad) {
                                throw new IllegalArgumentException("bad unicode escape at " + i);
                            }
                            sb.append((char) code);
                            i += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape \\" + e);
                    }
                } else sb.append(c);
            }
            throw new IllegalArgumentException("unterminated string");
        }

        Number number() {
            int start = i;
            // Fast path for non-negative integer literals (the common case for id arrays).
            long fast = 0;
            boolean digits = false;
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') break;
                fast = fast * 10 + (c - '0');
                if (fast > Integer.MAX_VALUE) { i = start; fast = 0; break; }
                digits = true;
                i++;
            }
            if (digits && (i >= s.length() || isDelimiter(s.charAt(i)))) return (int) fast;
            i = start;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            String t = s.substring(start, i);
            if (t.isEmpty()) throw new IllegalArgumentException("expected number at " + start);
            if (t.contains(".") || t.contains("e") || t.contains("E")) {
                double d;
                try { d = Double.parseDouble(t); }
                catch (NumberFormatException bad) {
                    throw new IllegalArgumentException("invalid JSON number at " + start);
                }
                if (!Double.isFinite(d))
                    throw new IllegalArgumentException("non-finite JSON number at " + start);
                return d;
            }
            long v;
            try { v = Long.parseLong(t); }
            catch (NumberFormatException bad) {
                throw new IllegalArgumentException("invalid JSON number at " + start);
            }
            return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE ? (Number) (int) v : v;
        }

        private static boolean isDelimiter(char c) {
            return c == ',' || c == ']' || c == '}' || c == ' ' || c == '\n'
                    || c == '\r' || c == '\t';
        }
    }
}
