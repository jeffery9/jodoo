package jodoo.core.http;

import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Odoo-style {@code request} facade bound to the executing thread for one controller dispatch.
 *
 * <p>Bound in {@code AddonRouter} before handler invocation and cleared in a {@code finally}
 * block so pooled HTTP and worker threads never leak identity, session or CSRF state.</p>
 */
public final class request {
    private static final ThreadLocal<request> CURRENT = new ThreadLocal<>();
    private static volatile SessionStore hostStore;
    private static volatile Session.Authenticator hostAuthenticator;

    /** Configures the host session store and credential verifier used by {@code request.session()}. */
    public static void configureSessionHost(SessionStore store, Session.Authenticator authenticator) {
        hostStore = store;
        hostAuthenticator = authenticator;
    }

    private final Env env;
    private final AddonController.Request raw;
    private final String csrfToken;
    private final SessionStore store;
    private final Session.Authenticator authenticator;
    private final HttpRequest httprequest;
    private final Session session;

    private request(Env env, AddonController.Request raw, String csrfToken,
                    SessionStore store, Session.Authenticator authenticator) {
        this.env = env;
        this.raw = raw;
        this.csrfToken = csrfToken == null ? "" : csrfToken;
        this.store = store == null ? hostStore : store;
        this.authenticator = authenticator == null ? hostAuthenticator : authenticator;
        this.httprequest = new HttpRequest(raw);
        String sessionId = raw == null ? null : SessionStore.sessionId(raw.header("Cookie"));
        SessionStore.Session stored = store == null || sessionId == null
                ? null : store.get(sessionId);
        int uid = env != null ? env.uid : (raw == null ? 0 : raw.uid());
        Map<String, Object> context = stored == null ? Map.of() : stored.context();
        String db = String.valueOf(context.getOrDefault("db", ""));
        this.session = new Session(uid, db, sessionId, context, store, authenticator);
    }

    public static request current() {
        request r = CURRENT.get();
        if (r == null) throw new IllegalStateException("no active controller request");
        return r;
    }

    /** Binds the request for the current thread; returns the previous binding, if any. */
    public static request bind(Env env, AddonController.Request raw, String csrfToken,
                               SessionStore store, Session.Authenticator authenticator) {
        request previous = CURRENT.get();
        CURRENT.set(new request(env, raw, csrfToken, store, authenticator));
        return previous;
    }

    /** Restores the previous binding or clears the thread-local when none remains. */
    public static void restore(request previous) {
        if (previous == null) CURRENT.remove();
        else CURRENT.set(previous);
    }

    public static void clear() { CURRENT.remove(); }

    public Env env() { return env; }

    public int uid() { return session.uid(); }

    public Session session() { return session; }

    public HttpRequest httprequest() { return httprequest; }

    /** Merged path, query and body parameters; later sources override earlier ones. */
    public Map<String, Object> params() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw.path() != null) out.putAll(raw.path());
        if (raw.query() != null) out.putAll(raw.query());
        if (raw.body() != null) out.putAll(raw.body());
        return Collections.unmodifiableMap(out);
    }

    public String csrf_token() { return csrfToken; }

    public Response make_response(Object data, List<String[]> headers,
                                  Integer status, String mimetype) {
        return new Response(data, headers, status, mimetype);
    }

    public Response make_response(Object data) {
        return make_response(data, null, null, null);
    }

    public Response make_json_response(Object data, Integer status) {
        return new Response(Json.stringify(data == null ? Map.of() : data),
                List.<String[]>of(new String[]{"Content-Type", "application/json; charset=utf-8"}),
                status == null ? 200 : status, "application/json; charset=utf-8");
    }

    public Response make_json_response(Object data) {
        return make_json_response(data, null);
    }

    public Response redirect(String location, int code) {
        if (location == null || location.isBlank()
                || location.contains("\r") || location.contains("\n"))
            throw new IllegalArgumentException("invalid redirect location");
        return new Response("", List.<String[]>of(new String[]{"Location", location}), code,
                "text/plain; charset=utf-8");
    }
}
