package jodoo.core.module;

import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One Odoo-style HTTP endpoint declared by an addon package, analogous to
 * {@code @http.route} on an {@code http.Controller}.
 *
 * <p>Routes are either declarative (dispatching to a model method evaluated
 * through {@code Env} or to a static/json result template) or backed by a Java
 * {@link Handler} contributed by an {@link AddonCode} implementation. Path
 * parameters use Odoo's {@code <int:id>} or {@code <name>} syntax.</p>
 */
public final class AddonController {
    private static final Pattern SEGMENT = Pattern.compile(
            "^<(int:)?([a-z][a-z0-9_]*)>$|^\\{([a-z][a-z0-9_]*)\\}$");

    /** Per-request context passed to a Java-defined controller handler. */
    public record Request(String addon, String route, String httpMethod,
                          Map<String, Object> path, Map<String, String> query,
                          Map<String, Object> body, int uid,
                          Map<String, String> headers, int sessionUid, String rawBody,
                          String uri, String remoteAddress) {
        public Request(String addon, String route, String httpMethod,
                       Map<String, Object> path, Map<String, String> query,
                       Map<String, Object> body, int uid) {
            this(addon, route, httpMethod, path, query, body, uid, Map.of(), 0, null, null, null);
        }

        public Request {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        /** Returns the first request header matching {@code name} case-insensitively, or null. */
        public String header(String name) {
            if (name == null) return null;
            for (Map.Entry<String, String> entry : headers.entrySet())
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name))
                    return entry.getValue();
            return null;
        }
    }

    /** Java implementation of one HTTP endpoint contributed by an addon. */
    @FunctionalInterface
    public interface Handler {
        Object handle(Env env, Request request) throws Exception;
    }

    public final String addon;
    public final String route;
    public final List<String> methods;
    public final String auth;
    public final String type;
    public final String model;
    public final String method;
    public final Object ids;
    public final List<Object> args;
    public final Object result;
    public final String contentType;
    public final Handler handler;
    public final boolean csrf;
    public final boolean website;
    public final boolean staticRoute;
    private final Pattern pattern;
    private final List<String> names;
    private final List<Boolean> integers;

    public AddonController(String addon, String route, List<String> methods, String auth,
                           String type, String model, String method, Object ids,
                           List<Object> args, Object result, String contentType) {
        this(addon, route, methods, auth, type, model, method, ids, args, result, contentType, null);
    }

    /** Creates a code-defined controller route backed by a Java handler. */
    public static AddonController code(String addon, String route, List<String> methods,
                                       String auth, String type, String contentType,
                                       Handler handler) {
        if (handler == null)
            throw new IllegalArgumentException("code controller requires a handler: " + route);
        return new AddonController(addon, route, methods, auth, type, null, null,
                null, List.of(), null, contentType, handler);
    }

    public AddonController(String addon, String route, List<String> methods, String auth,
                           String type, String model, String method, Object ids,
                           List<Object> args, Object result, String contentType,
                           Handler handler) {
        this(addon, route, methods, auth, type, model, method, ids, args, result,
                contentType, handler, true, false, false);
    }

    /** Full constructor including Odoo-compatible {@code csrf}, {@code website} and {@code static} flags. */
    public AddonController(String addon, String route, List<String> methods, String auth,
                           String type, String model, String method, Object ids,
                           List<Object> args, Object result, String contentType,
                           Handler handler, boolean csrf, boolean website, boolean staticRoute) {
        if (website || staticRoute)
            throw new IllegalArgumentException("website and static controller flags are reserved: " + route);
        if (addon == null || !ModuleManifest.NAME.matcher(addon).matches())
            throw new IllegalArgumentException("invalid controller addon: " + addon);
        if (route == null || !route.startsWith("/") || route.contains(".."))
            throw new IllegalArgumentException("invalid controller route: " + route);
        if (auth != null && !List.of("none", "public", "user").contains(auth))
            throw new IllegalArgumentException("invalid controller auth: " + auth);
        if (type != null && !List.of("json", "http").contains(type))
            throw new IllegalArgumentException("invalid controller type: " + type);
        if (method != null && (model == null || model.isBlank()))
            throw new IllegalArgumentException("controller method requires a model: " + route);
        if (method == null && result == null && handler == null)
            throw new IllegalArgumentException("controller requires method, result or handler: " + route);
        this.addon = addon;
        this.route = route;
        List<String> normalized = new ArrayList<>();
        for (String m : methods == null || methods.isEmpty() ? List.of("GET") : methods)
            normalized.add(m.toUpperCase());
        this.methods = List.copyOf(normalized);
        this.auth = auth == null ? "user" : auth;
        this.type = type == null ? "json" : type;
        this.model = model;
        this.method = method;
        this.ids = ids;
        this.args = args == null ? List.of() : List.copyOf(args);
        this.result = result;
        this.contentType = contentType;
        this.handler = handler;
        this.csrf = csrf;
        this.website = website;
        this.staticRoute = staticRoute;
        StringBuilder regex = new StringBuilder("^");
        List<String> captureNames = new ArrayList<>();
        List<Boolean> captureIntegers = new ArrayList<>();
        for (String part : route.split("/")) {
            if (part.isEmpty()) continue;
            regex.append('/');
            Matcher m = SEGMENT.matcher(part);
            if (m.matches()) {
                String name = m.group(2) != null ? m.group(2) : m.group(3);
                boolean asInt = m.group(1) != null;
                captureNames.add(name);
                captureIntegers.add(asInt);
                regex.append(asInt ? "([0-9]+)" : "([^/]+)");
            } else regex.append(Pattern.quote(part));
        }
        regex.append("/?$");
        this.pattern = Pattern.compile(regex.toString());
        this.names = List.copyOf(captureNames);
        this.integers = List.copyOf(captureIntegers);
    }

    /** Parses one route declaration from a controllers JSON file. */
    @SuppressWarnings("unchecked")
    public static AddonController fromMap(String addon, Map<String, Object> spec) {
        if (spec == null) throw new IllegalArgumentException("controller declaration is required");
        java.util.Set<String> allowed = java.util.Set.of("route", "methods", "auth", "type",
                "model", "method", "ids", "args", "result", "content_type",
                "csrf", "website", "static");
        for (Object key : spec.keySet())
            if (key == null || !allowed.contains(String.valueOf(key)))
                throw new IllegalArgumentException("unknown controller key: " + key);
        List<String> methods = new ArrayList<>();
        if (spec.get("methods") instanceof List<?> list)
            for (Object o : list) methods.add(String.valueOf(o).toUpperCase());
        List<Object> args = new ArrayList<>();
        if (spec.get("args") instanceof List<?> list) args.addAll(list);
        boolean csrf = !Boolean.FALSE.equals(spec.get("csrf"));
        boolean website = Boolean.TRUE.equals(spec.get("website"));
        boolean staticRoute = Boolean.TRUE.equals(spec.get("static"));
        return new AddonController(addon, str(spec.get("route")), methods, str(spec.get("auth")),
                str(spec.get("type")), str(spec.get("model")), str(spec.get("method")),
                spec.get("ids"), args, spec.get("result"), str(spec.get("content_type")),
                null, csrf, website, staticRoute);
    }

    /** Returns extracted path parameters when the route matches, or null otherwise. */
    public Map<String, Object> match(String path) {
        if (path == null) return null;
        Matcher m = pattern.matcher(path);
        if (!m.find()) return null;
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < names.size(); i++) {
            String raw = m.group(i + 1);
            out.put(names.get(i), integers.get(i) ? Integer.parseInt(raw) : raw);
        }
        return out;
    }

    public boolean allows(String httpMethod) {
        return methods.contains(httpMethod.toUpperCase());
    }

    public Set<String> methods() { return new LinkedHashSet<>(methods); }

    /** Compiled route pattern string, used for deterministic ordering and conflict detection. */
    public String patternKey() { return pattern.pattern(); }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
