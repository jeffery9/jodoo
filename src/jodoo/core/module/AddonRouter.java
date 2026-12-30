package jodoo.core.module;

import jodoo.core.store.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.res.PublicUserService;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dispatches HTTP requests to controller routes declared by installed addon packages.
 *
 * <p>Route visibility follows the {@link ModuleManager} lifecycle: routes of an
 * uninstalled addon are never matched, and the registry generation is pinned to
 * the current {@link Env} at dispatch time. Authentication modes mirror Odoo's
 * {@code auth='none' | 'public' | 'user'} controller contracts.</p>
 */
public final class AddonRouter {
    public record Result(int status, String contentType, String body,
                         Map<String, String> headers, byte[] raw,
                         java.util.List<String> setCookies) {
        public Result(int status, String contentType, String body) {
            this(status, contentType, body, Map.of());
        }
        public Result(int status, String contentType, String body,
                      Map<String, String> headers) {
            this(status, contentType, body, headers, null, java.util.List.of());
        }

        public Result {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
            setCookies = setCookies == null ? java.util.List.of() : java.util.List.copyOf(setCookies);
        }
    }

    private static final String JSON = "application/json; charset=utf-8";
    private static final String TEXT = "text/html; charset=utf-8";
    private static final int DEFAULT_MAX_BODY_BYTES = 1024 * 1024;

    private final RegistryManager manager;
    private final Store store;
    private final ModuleManager modules;
    private final AccessControl acl;
    private final boolean strictAuth;
    private final int publicUid;
    private final int maxBodyBytes;

    public AddonRouter(RegistryManager manager, Store store, ModuleManager modules,
                       AccessControl acl) {
        this(manager, store, modules, acl, false, Env.SUPERUSER_ID, DEFAULT_MAX_BODY_BYTES);
    }

    /**
     * @param strictAuth when true, {@code auth='user'} uses only the server-derived sessionUid,
     *                   {@code auth='public'} uses {@code publicUid}, and request bounds are enforced
     * @param publicUid  non-superuser principal for {@code auth='public'} routes
     */
    public AddonRouter(RegistryManager manager, Store store, ModuleManager modules,
                       AccessControl acl, boolean strictAuth, int publicUid, int maxBodyBytes) {
        if (maxBodyBytes < 1) throw new IllegalArgumentException("maxBodyBytes must be positive");
        if (publicUid < 1) throw new IllegalArgumentException("publicUid must be positive");
        this.manager = manager;
        this.store = store;
        this.modules = modules;
        this.acl = acl;
        this.strictAuth = strictAuth;
        this.publicUid = publicUid;
        this.maxBodyBytes = maxBodyBytes;
    }

    public boolean strictAuth() { return strictAuth; }

    /** Returns all controller routes of installed addons in deterministic specificity order. */
    public List<AddonController> routes() {
        List<AddonController> out = new ArrayList<>();
        for (String name : modules.installed()) out.addAll(AddonPackage.controllers(name));
        out.sort(Comparator.comparingInt(AddonRouter::specificity).reversed());
        checkConflicts(out);
        return out;
    }

    /** Rejects two routes with an identical compiled pattern and method set (JAC-ROUTE-001). */
    public static void checkConflicts(Collection<AddonController> routes) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (AddonController c : routes) {
            String key = c.patternKey() + "|" + c.methods;
            if (!seen.add(key))
                throw new IllegalArgumentException("ambiguous controller routes: " + c.addon + " " + c.route);
        }
    }

    /** Higher value means a more specific route pattern. */
    public static int specificity(AddonController c) {
        int score = 0;
        for (String part : c.route.split("/")) {
            if (part.isEmpty()) continue;
            if (part.startsWith("<int:") || part.startsWith("{")) score += 2;
            else if (part.startsWith("<")) score += 1;
            else score += 10;
        }
        return score;
    }

    /** Returns the route matching {@code path} and allowing {@code method}, or null. */
    public AddonController routeFor(String method, String path) {
        if (path == null || method == null) return null;
        for (AddonController c : routes())
            if (c.match(path) != null && c.allows(method)) return c;
        return null;
    }

    /** Returns true when the route requires CSRF validation for this HTTP method. */
    public static boolean requiresCsrf(AddonController route, String method) {
        return "user".equals(route.auth) && route.csrf
                && java.util.Set.of("POST", "PUT", "PATCH", "DELETE")
                        .contains(method == null ? "" : method.toUpperCase(java.util.Locale.ROOT));
    }

    /** Returns true when any installed addon declares a route matching {@code path}. */
    public boolean matches(String path) {
        if (path == null) return false;
        for (AddonController c : routes()) if (c.match(path) != null) return true;
        return false;
    }

    /** Returns a null result when no installed addon declares a matching path. */
    public Result dispatch(String method, String path, String query, String body) {
        return dispatch(method, path, query, body, Map.of(), 0, null);
    }

    /** Dispatches with request headers and the authenticated session uid resolved by the HTTP layer. */
    public Result dispatch(String method, String path, String query, String body,
                           Map<String, String> headers, int sessionUid) {
        return dispatch(method, path, query, body, headers, sessionUid, null);
    }

    /** Dispatches with request headers, session uid and the peer network address. */
    public Result dispatch(String method, String path, String query, String body,
                           Map<String, String> headers, int sessionUid, String remoteAddress) {
        Map<String, Object> matched = null;
        AddonController route = null;
        for (AddonController c : routes()) {
            Map<String, Object> params = c.match(path);
            if (params != null) { matched = params; route = c; break; }
        }
        if (route == null) return null;
        if (!route.allows(method))
            return strictAuth
                    ? problem(405, "Method Not Allowed", "method not allowed for route " + route.route)
                    : json(405, Map.of("error", "method not allowed", "route", route.route));
        if (strictAuth && "user".equals(route.auth) && sessionUid <= 0)
            return problem(401, "Unauthorized", "authentication required");
        if (strictAuth && body != null && body.length() > maxBodyBytes)
            return problem(413, "Payload Too Large", "request body exceeds limit");
        try {
            Map<String, String> q = parseQuery(query, strictAuth);
            Map<String, Object> parsedBody;
            try {
                parsedBody = parseBody(body);
            } catch (IllegalArgumentException malformed) {
                if (route.handler == null) throw malformed;
                parsedBody = Map.of("_invalid", true);
            }
            int uid = callerUid(route, q, parsedBody, sessionUid);
            Env env = "none".equals(route.auth) ? null
                    : Env.bootstrap(manager.current(), store, uid, acl, manager.bootstrapLedger());
            if (strictAuth && "public".equals(route.auth))
                PublicUserService.ensure(env.sudo());
            Object value = route.result;
            if (route.handler != null) {
                AddonController.Request request = new AddonController.Request(
                        route.addon, route.route, method, matched, q, parsedBody, uid,
                        headers, sessionUid, body, path, remoteAddress);
                value = route.handler.handle(env, request);
                if (value instanceof Result result) return result;
            } else if (route.method != null) {
                if (env == null)
                    throw new IllegalArgumentException("controller method requires authentication");
                jodoo.core.meta.Model target = manager.current().model(route.model);
                jodoo.core.meta.MethodKind kind = target == null
                        ? jodoo.core.meta.MethodKind.UNDECLARED
                        : target.methodKind(route.method);
                List<Integer> ids = route.ids == null || kind == jodoo.core.meta.MethodKind.MODEL
                        ? List.of()
                        : toIds(resolve(route.ids, matched, q, parsedBody, uid));
                if (kind == jodoo.core.meta.MethodKind.RECORD && ids.isEmpty())
                    throw new IllegalArgumentException(route.model + "." + route.method
                            + " requires a recordset");
                List<Object> args = new ArrayList<>();
                for (Object a : route.args)
                    args.add(resolve(a, matched, q, parsedBody, uid));
                value = env.invoke(route.model, ids, route.method, args.toArray());
            } else {
                value = resolve(route.result, matched, q, parsedBody, uid);
            }
            if ("http".equals(route.type) && value instanceof String text)
                return new Result(200, route.contentType == null ? TEXT : route.contentType, text);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", value);
            out.put("generation", manager.generation());
            out.put("route", route.route);
            out.put("addon", route.addon);
            return json(200, out);
        } catch (AccessError e) {
            return strictAuth ? problem(403, "Forbidden", "access denied")
                    : json(403, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            String detail = e.getMessage() == null ? "invalid request" : e.getMessage();
            return strictAuth ? problem(400, "Bad Request", detail)
                    : json(400, Map.of("error", detail));
        } catch (Exception e) {
            return strictAuth ? problem(500, "Internal Server Error", "controller execution failed")
                    : json(400, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    private static Result problem(int status, String title, String detail) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "about:blank");
        out.put("title", title);
        out.put("status", status);
        out.put("detail", detail == null ? "" : detail);
        return new Result(status, "application/problem+json; charset=utf-8",
                Json.stringify(out));
    }

    private int callerUid(AddonController route, Map<String, String> q,
                          Map<String, Object> body, int sessionUid) {
        if ("none".equals(route.auth)) return 0;
        if ("public".equals(route.auth)) return publicUid;
        if (strictAuth) {
            if (sessionUid <= 0) throw new IllegalArgumentException("authentication required");
            return sessionUid;
        }
        Object raw = body.get("uid");
        if (raw == null && body.get("context") instanceof Map<?, ?> ctx)
            raw = ctx.get("uid");
        if (raw == null) raw = q.get("uid");
        if (raw == null) throw new IllegalArgumentException("authentication required");
        if (raw instanceof Number n && n.intValue() > 0) return n.intValue();
        try {
            int uid = Integer.parseInt(String.valueOf(raw));
            if (uid <= 0) throw new IllegalArgumentException("invalid uid");
            return uid;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("authentication required");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseBody(String body) {
        if (body == null || body.isBlank()) return Map.of();
        Object parsed = Json.parse(body);
        if (parsed instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return Map.of("_raw", parsed);
    }

    /** Resolves {@code $path.*}, {@code $query.*}, {@code $body.*} and {@code $uid} templates. */
    private static Object resolve(Object spec, Map<String, Object> path, Map<String, String> q,
                                  Map<String, Object> body, int uid) {
        if (spec instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
                out.put(String.valueOf(e.getKey()), resolve(e.getValue(), path, q, body, uid));
            return out;
        }
        if (spec instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l) out.add(resolve(o, path, q, body, uid));
            return out;
        }
        if (!(spec instanceof String s)) return spec;
        if (s.equals("$uid")) return uid;
        if (s.equals("$path")) return path;
        if (s.equals("$query")) return q;
        if (s.equals("$body")) return body;
        if (s.startsWith("$path.")) return pathValue(path, s.substring(6));
        if (s.startsWith("$query.")) return q.get(s.substring(7));
        if (s.startsWith("$body.")) return bodyValue(body, s.substring(6));
        return s;
    }

    private static List<Integer> toIds(Object value) {
        List<Integer> out = new ArrayList<>();
        if (value instanceof Collection<?> c) {
            for (Object o : c) addId(out, o);
        } else addId(out, value);
        return out;
    }

    private static void addId(List<Integer> out, Object o) {
        if (o instanceof Number n) out.add(n.intValue());
        else if (o != null) {
            try { out.add(Integer.parseInt(String.valueOf(o))); }
            catch (NumberFormatException ignored) { /* invalid id is ignored */ }
        }
    }

    private static Object pathValue(Map<String, Object> path, String key) {
        return path.get(key);
    }

    private static Object bodyValue(Map<String, Object> body, String key) {
        Object cur = body;
        for (String part : key.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(part);
        }
        return cur;
    }

    private static Map<String, String> parseQuery(String query, boolean strict) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null || query.isBlank()) return out;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            if (k.isEmpty()) continue;
            try {
                String key = URLDecoder.decode(k, StandardCharsets.UTF_8.name());
                if (strict && out.containsKey(key))
                    throw new IllegalArgumentException("duplicate query parameter: " + key);
                out.put(key, URLDecoder.decode(v, StandardCharsets.UTF_8.name()));
            } catch (UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    private static Result json(int status, Object value) {
        return new Result(status, JSON, Json.stringify(value));
    }
}
