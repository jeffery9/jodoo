package jodoo.core.http;

import jodoo.core.module.AddonController;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Odoo-style {@code request.httprequest} facade over {@link AddonController.Request}. */
public final class HttpRequest {
    private final AddonController.Request raw;

    HttpRequest(AddonController.Request raw) {
        this.raw = raw;
    }

    public String method() { return raw.httpMethod(); }

    /** Request path, excluding the query string. */
    public String path() { return raw.uri() == null ? raw.route() : raw.uri(); }

    public String route() { return raw.route(); }

    public Map<String, String> args() {
        return raw.query() == null ? Map.of() : Collections.unmodifiableMap(raw.query());
    }

    public Map<String, Object> values() {
        return raw.body() == null ? Map.of() : Collections.unmodifiableMap(raw.body());
    }

    public Map<String, Object> form() { return values(); }

    public Map<String, String> headers() {
        return raw.headers() == null ? Map.of() : Collections.unmodifiableMap(raw.headers());
    }

    /** Parsed request cookies from the Cookie header; values are URL-decoded when possible. */
    public Map<String, String> cookies() {
        Map<String, String> out = new LinkedHashMap<>();
        String header = raw.header("Cookie");
        if (header == null || header.isBlank()) return out;
        for (String part : header.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            out.put(name, value);
        }
        return Collections.unmodifiableMap(out);
    }

    public String remote_addr() { return raw.remoteAddress(); }

    public String get_data() { return raw.rawBody(); }

    /** Returns the first value found in path parameters, query arguments, then body values. */
    public Object param(String name) {
        if (name == null) return null;
        if (raw.path() != null && raw.path().containsKey(name)) return raw.path().get(name);
        if (raw.query() != null && raw.query().containsKey(name)) return raw.query().get(name);
        if (raw.body() != null && raw.body().containsKey(name)) return raw.body().get(name);
        return null;
    }
}
