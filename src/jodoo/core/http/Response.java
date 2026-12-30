package jodoo.core.http;

import jodoo.core.module.AddonRouter;
import jodoo.core.store.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Odoo-style {@code Response} facade, convertible to {@link AddonRouter.Result}. */
public final class Response {
    private static final Set<String> SAFE_SAMESITE = Set.of("Strict", "Lax", "None");

    private final Object data;
    private final Map<String, String> headers;
    private final int status;
    private final String mimetype;
    private final List<String> setCookies;

    public Response(Object data, List<String[]> headers, Integer status, String mimetype) {
        this.data = data;
        this.status = status == null ? 200 : status;
        if (this.status < 100 || this.status > 599)
            throw new IllegalArgumentException("invalid response status: " + this.status);
        this.mimetype = mimetype == null || mimetype.isBlank()
                ? "text/html; charset=utf-8" : mimetype;
        this.headers = new LinkedHashMap<>();
        this.setCookies = new ArrayList<>();
        if (headers != null) {
            for (String[] h : headers) {
                if (h == null || h.length < 2 || h[0] == null || h[1] == null
                        || h[0].isBlank() || containsControl(h[0]) || containsControl(h[1]))
                    throw new IllegalArgumentException("invalid response header");
                if ("Set-Cookie".equalsIgnoreCase(h[0])) setCookies.add(h[1]);
                else this.headers.put(h[0], h[1]);
            }
        }
    }

    public Response(Object data) {
        this(data, null, null, null);
    }

    public Object data() { return data; }

    public int status() { return status; }

    public String mimetype() { return mimetype; }

    public Map<String, String> headers() { return Map.copyOf(headers); }

    public List<String> setCookies() { return List.copyOf(setCookies); }

    public Response set_header(String key, String value) {
        if (key == null || key.isBlank() || value == null || containsControl(key)
                || containsControl(value))
            throw new IllegalArgumentException("invalid response header");
        headers.put(key, value);
        return this;
    }

    /** Appends a {@code Set-Cookie} header; options: secure, httponly, samesite, path, max_age, expires. */
    public Response set_cookie(String key, String value, Map<String, Object> options) {
        cookiePair(key, value);
        StringBuilder out = new StringBuilder();
        out.append(key).append('=').append(value).append("; Path=")
                .append(pathOf(options));
        Long maxAge = longOf(options, "max_age");
        if (maxAge != null) out.append("; Max-Age=").append(maxAge);
        Object expires = options == null ? null : options.get("expires");
        if (expires != null && !String.valueOf(expires).isBlank()) {
            String text = String.valueOf(expires);
            if (containsControl(text)) throw new IllegalArgumentException("invalid cookie expires");
            out.append("; Expires=").append(text);
        }
        String sameSite = strOf(options, "samesite");
        if (sameSite != null && !SAFE_SAMESITE.contains(sameSite))
            throw new IllegalArgumentException("invalid cookie samesite");
        if (sameSite != null) out.append("; SameSite=").append(sameSite);
        if (boolOf(options, "httponly")) out.append("; HttpOnly");
        if (boolOf(options, "secure")) out.append("; Secure");
        setCookies.add(out.toString());
        return this;
    }

    public Response set_cookie(String key, String value) {
        return set_cookie(key, value, Map.of());
    }

    /** Expires a cookie immediately. */
    public Response delete_cookie(String key, Map<String, Object> options) {
        return set_cookie(key, "", expiredOptions(options));
    }

    public Response delete_cookie(String key) {
        return delete_cookie(key, Map.of());
    }

    private static Map<String, Object> expiredOptions(Map<String, Object> options) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (options != null) out.putAll(options);
        out.put("max_age", 0L);
        out.put("expires", "Thu, 01 Jan 1970 00:00:00 GMT");
        return out;
    }

    /** Converts this facade into the router's transport-independent reply. */
    public AddonRouter.Result toResult() {
        byte[] raw = data instanceof byte[] bytes ? bytes : null;
        String body = raw == null
                ? (data == null ? "" : (data instanceof String s ? s : Json.stringify(data)))
                : "";
        return new AddonRouter.Result(status, mimetype, body, headers, raw, setCookies);
    }

    private static void cookiePair(String key, String value) {
        if (key == null || key.isBlank() || value == null || value.length() > 4096
                || containsControl(key) || containsControl(value)
                || key.contains(";") || key.contains("=") || value.contains(";"))
            throw new IllegalArgumentException("invalid cookie name or value");
    }

    private static boolean containsControl(String text) {
        for (int i = 0; i < text.length(); i++)
            if (text.charAt(i) < 0x20 || text.charAt(i) == 0x7f) return true;
        return false;
    }

    private static String pathOf(Map<String, Object> options) {
        String path = strOf(options, "path");
        if (path == null || path.isBlank()) return "/";
        if (containsControl(path) || path.contains(";"))
            throw new IllegalArgumentException("invalid cookie path");
        return path;
    }

    private static String strOf(Map<String, Object> options, String key) {
        Object v = options == null ? null : options.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static Long longOf(Map<String, Object> options, String key) {
        Object v = options == null ? null : options.get(key);
        if (!(v instanceof Number n)) return null;
        long value = n.longValue();
        if (value < 0) throw new IllegalArgumentException("invalid cookie " + key);
        return value;
    }

    private static boolean boolOf(Map<String, Object> options, String key) {
        Object v = options == null ? null : options.get(key);
        return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v));
    }
}
