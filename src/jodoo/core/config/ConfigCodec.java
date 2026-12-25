package jodoo.core.config;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Pure-JDK parser for UTF-8 {@code .properties}, {@code .json}, {@code .toml} and
 * {@code .yaml}/{@code .yml} startup configuration files, plus secret masking for logs.
 *
 * <p>All formats flatten to the same dotted {@link JodooConfig#KEYS} namespace. Nested
 * JSON objects, TOML {@code [section]} tables and YAML indentation maps are concatenated
 * with {@code .}. Unknown keys and invalid values are rejected by {@link JodooConfig}.</p>
 */
public final class ConfigCodec {
    public static final Set<String> SECRET_KEYS = Set.of(
            "server.tlsKeystorePassword", "ai.provider.apiKey");
    public static final String MASK = "********";
    private static final int MAX_DEPTH = 8;

    private ConfigCodec() {}

    /** Returns a copy of effective properties with sensitive values replaced by {@link #MASK}. */
    public static Properties mask(Properties effective) {
        Properties out = new Properties();
        if (effective == null) return out;
        for (String key : effective.stringPropertyNames()) {
            String value = effective.getProperty(key);
            if (SECRET_KEYS.contains(key) && value != null && !value.isBlank()) value = MASK;
            out.setProperty(key, value == null ? "" : value);
        }
        return out;
    }

    /** Loads a UTF-8 config file, dispatching on extension (.properties/.json/.toml/.yaml/.yml). */
    public static Properties load(Path path) throws IOException {
        if (path == null) throw new IllegalArgumentException("path is required");
        if (!Files.isRegularFile(path))
            throw new IllegalArgumentException("config file not found: " + path);
        String content = Files.readString(path, StandardCharsets.UTF_8);
        return parse(path.getFileName().toString(), content);
    }

    /** Parses config content according to the file extension. */
    public static Properties parse(String filename, String content) throws IOException {
        if (filename == null) throw new IllegalArgumentException("filename is required");
        if (content == null) throw new IllegalArgumentException("content is required");
        String lower = filename.toLowerCase(Locale.ROOT);
        Properties p;
        if (lower.endsWith(".json")) p = parseJson(content);
        else if (lower.endsWith(".toml")) p = parseToml(content);
        else if (lower.endsWith(".yaml") || lower.endsWith(".yml")) p = parseYaml(content);
        else {
            Properties raw = new Properties();
            raw.load(new StringReader(content));
            p = new Properties();
            for (String key : raw.stringPropertyNames()) p.setProperty(key, raw.getProperty(key));
        }
        return p;
    }

    /** Parses a flat or nested JSON object into dotted config keys. */
    public static Properties parseJson(String content) {
        JsonParser parser = new JsonParser(content);
        Object root = parser.value(0);
        parser.skipWhitespace();
        if (parser.pos != content.length() || !(root instanceof Map<?, ?> map))
            throw new IllegalArgumentException("config JSON must be a single object");
        Properties out = new Properties();
        flatten(map, "", out, 0);
        return out;
    }

    /** Parses TOML tables ({@code [section]}) and {@code key = value} pairs. */
    public static Properties parseToml(String content) {
        Properties out = new Properties();
        String section = "";
        int lineNo = 0;
        for (String raw : content.split("\n", -1)) {
            lineNo++;
            String line = stripComment(raw).trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("[")) {
                if (!line.endsWith("]") || line.startsWith("[["))
                    throw new IllegalArgumentException("TOML line " + lineNo + ": unsupported table");
                section = line.substring(1, line.length() - 1).trim();
                if (section.isEmpty() || !section.matches("[A-Za-z0-9_.-]+"))
                    throw new IllegalArgumentException("TOML line " + lineNo + ": invalid table");
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("TOML line " + lineNo + ": expected key = value");
            String key = qualify(section, line.substring(0, eq).trim());
            String value = scalar(line.substring(eq + 1).trim(), "TOML line " + lineNo);
            out.setProperty(key, value);
        }
        return out;
    }

    /** Parses YAML indentation-nested {@code key: value} maps into dotted config keys. */
    public static Properties parseYaml(String content) {
        Properties out = new Properties();
        List<Map.Entry<Integer, String>> stack = new ArrayList<>();
        int lineNo = 0;
        for (String raw : content.split("\n", -1)) {
            lineNo++;
            if (raw.indexOf('\t') >= 0)
                throw new IllegalArgumentException("YAML line " + lineNo + ": tabs are not allowed");
            String line = stripComment(raw).trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("- "))
                throw new IllegalArgumentException("YAML line " + lineNo + ": sequences are not supported");
            int indent = raw.length() - raw.stripLeading().length();
            while (!stack.isEmpty() && stack.get(stack.size() - 1).getKey() >= indent)
                stack.remove(stack.size() - 1);
            int colon = line.indexOf(':');
            if (colon <= 0 || (colon + 1 < line.length() && line.charAt(colon + 1) != ' '))
                throw new IllegalArgumentException("YAML line " + lineNo + ": expected key: value");
            String key = unquote(line.substring(0, colon).trim());
            if (key.isEmpty() || !key.matches("[A-Za-z0-9_.-]+"))
                throw new IllegalArgumentException("YAML line " + lineNo + ": invalid key");
            String rest = line.substring(colon + 1).trim();
            StringBuilder qualified = new StringBuilder();
            for (Map.Entry<Integer, String> frame : stack) qualified.append(frame.getValue()).append('.');
            qualified.append(key);
            if (rest.isEmpty()) stack.add(Map.entry(indent, key));
            else out.setProperty(qualified.toString(), scalar(rest, "YAML line " + lineNo));
        }
        return out;
    }

    // ---------- helpers ----------

    private static String qualify(String section, String key) {
        return section.isEmpty() ? key : section + "." + key;
    }

    private static String stripComment(String line) {
        boolean quote = false;
        char delim = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote) {
                if (c == '\\' && delim == '"') { i++; continue; }
                if (c == delim) quote = false;
            } else if (c == '"' || c == '\'') {
                quote = true;
                delim = c;
            } else if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ' || line.charAt(i - 1) == '\t')) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static String scalar(String raw, String where) {
        String v = raw.trim();
        if (v.isEmpty()) return "";
        char first = v.charAt(0);
        if (first == '"' || first == '\'') {
            String quote = String.valueOf(first);
            int end = -1;
            for (int i = 1; i < v.length(); i++) {
                if (v.charAt(i) == '\\' && first == '"') { i++; continue; }
                if (v.charAt(i) == first) { end = i; break; }
            }
            if (end < 0 || end != v.length() - 1)
                throw new IllegalArgumentException(where + ": unterminated quoted string");
            String inner = v.substring(1, end);
            return first == '\'' ? inner : unescapeJson(inner);
        }
        if (v.contains("\"") || v.contains("'") || v.startsWith("{") || v.startsWith("["))
            throw new IllegalArgumentException(where + ": unsupported value: " + v);
        if ("true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v) || "null".equalsIgnoreCase(v))
            return v.toLowerCase(Locale.ROOT).equals("null") ? "" : v.toLowerCase(Locale.ROOT);
        return v;
    }

    private static String unquote(String raw) {
        String v = raw.trim();
        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            String inner = v.substring(1, v.length() - 1);
            return v.startsWith("\"") ? unescapeJson(inner) : inner;
        }
        return v;
    }

    private static String unescapeJson(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\') { sb.append(c); continue; }
            if (++i >= s.length()) throw new IllegalArgumentException("unterminated escape");
            char e = s.charAt(i);
            sb.append(switch (e) {
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'b' -> '\b';
                case 'f' -> '\f';
                case '"', '\\', '/' -> e;
                default -> throw new IllegalArgumentException("unsupported escape: \\" + e);
            });
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void flatten(Map<?, ?> map, String prefix, Properties out, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("config nesting too deep");
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = prefix + String.valueOf(e.getKey());
            Object value = e.getValue();
            if (value instanceof Map<?, ?> nested) flatten(nested, key + ".", out, depth + 1);
            else if (value == null) out.setProperty(key, "");
            else if (value instanceof List<?>)
                throw new IllegalArgumentException("config arrays are not supported: " + key);
            else out.setProperty(key, String.valueOf(value));
        }
    }

    /** Minimal strict JSON value reader for config files. */
    private static final class JsonParser {
        private final String s;
        private int pos;

        JsonParser(String s) { this.s = s; }

        Object value(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("config JSON nesting too deep");
            skipWhitespace();
            if (pos >= s.length()) throw new IllegalArgumentException("unexpected end of JSON");
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> object(depth);
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield number();
                    throw new IllegalArgumentException("unexpected JSON character at " + pos + ": " + c);
                }
            };
        }

        private Map<String, Object> object(int depth) {
            pos++;
            Map<String, Object> out = new LinkedHashMap<>();
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return out; }
            while (true) {
                skipWhitespace();
                if (pos >= s.length() || s.charAt(pos) != '"')
                    throw new IllegalArgumentException("expected JSON object key at " + pos);
                String key = string();
                skipWhitespace();
                if (pos >= s.length() || s.charAt(pos) != ':')
                    throw new IllegalArgumentException("expected ':' at " + pos);
                pos++;
                out.put(key, value(depth + 1));
                skipWhitespace();
                if (pos >= s.length()) throw new IllegalArgumentException("unterminated JSON object");
                char c = s.charAt(pos++);
                if (c == '}') return out;
                if (c != ',') throw new IllegalArgumentException("expected ',' or '}' at " + (pos - 1));
            }
        }

        private String string() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') sb.append(unescapeJson(String.valueOf(s.charAt(pos++))));
                else sb.append(c);
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Object number() {
            int start = pos;
            while (pos < s.length() && "0123456789+-.eE".indexOf(s.charAt(pos)) >= 0) pos++;
            String t = s.substring(start, pos);
            try {
                if (t.contains(".") || t.contains("e") || t.contains("E")) return Double.parseDouble(t);
                long v = Long.parseLong(t);
                return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE ? (Number) (int) v : v;
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid JSON number: " + t, e);
            }
        }

        private Object literal(String token, Object result) {
            if (!s.startsWith(token, pos)) throw new IllegalArgumentException("invalid JSON literal at " + pos);
            pos += token.length();
            return result;
        }

        void skipWhitespace() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) pos++;
        }
    }
}
