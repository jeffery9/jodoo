package jodoo.core.http;

import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Compiles Odoo-named {@code @route} methods on {@link Controller} subclasses into
 * {@link AddonController} records so the existing router remains the single dispatch authority.
 */
public final class ControllerRegistry {
    private static final Set<String> AUTH = Set.of("none", "public", "user");
    private static final Set<String> TYPES = Set.of("http", "json");
    private static final Set<String> VERBS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    private ControllerRegistry() {}

    /** Returns all routes declared on one Controller subclass, in deterministic method order. */
    public static List<AddonController> from(Class<?> cls, String addon) {
        if (cls == null || !Controller.class.isAssignableFrom(cls) || Modifier.isAbstract(cls.getModifiers()))
            throw new IllegalArgumentException("controller class must extend jodoo.core.http.Controller: " + cls);
        if (addon == null || addon.isBlank())
            throw new IllegalArgumentException("addon is required for controller: " + cls.getName());
        Object instance;
        try {
            Constructor<?> ctor = cls.getConstructor();
            instance = ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("controller requires a public no-arg constructor: "
                    + cls.getName(), e);
        }
        Method[] methods = cls.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(Method::getName)
                .thenComparingInt(Method::getParameterCount));
        List<AddonController> out = new ArrayList<>();
        for (Method m : methods) {
            route spec = m.getAnnotation(route.class);
            if (spec == null) continue;
            out.add(compile(addon, instance, m, spec));
        }
        return List.copyOf(out);
    }

    private static AddonController compile(String addon, Object instance, Method method, route spec) {
        String path = spec.route() != null && !spec.route().isBlank() ? spec.route() : spec.value();
        if (path == null || !path.startsWith("/") || path.contains("..")
                || path.chars().anyMatch(Character::isWhitespace))
            throw new IllegalArgumentException("invalid controller route: " + path);
        if (!AUTH.contains(spec.auth()))
            throw new IllegalArgumentException("invalid controller auth: " + spec.auth());
        if (!TYPES.contains(spec.type()))
            throw new IllegalArgumentException("invalid controller type: " + spec.type());
        if (spec.website() || spec.static_route())
            throw new IllegalArgumentException("website and static controller flags are reserved: " + path);
        if (Modifier.isStatic(method.getModifiers()) || !Modifier.isPublic(method.getModifiers()))
            throw new IllegalArgumentException("route method must be public and non-static: " + method.getName());
        int params = method.getParameterCount();
        if (params > 1 || (params == 1 && method.getParameterTypes()[0] != AddonController.Request.class))
            throw new IllegalArgumentException("route method accepts zero or one AddonController.Request: "
                    + method.getName());
        List<String> verbs = new ArrayList<>();
        for (String v : spec.methods()) {
            String upper = v.toUpperCase(Locale.ROOT);
            if (!VERBS.contains(upper))
                throw new IllegalArgumentException("invalid controller method: " + v);
            verbs.add(upper);
        }
        boolean csrf = spec.csrf();
        AddonController.Handler handler = (env, raw) -> invoke(instance, method, env, raw);
        return new AddonController(addon, path, verbs, spec.auth(), spec.type(),
                null, null, null, List.of(), null, null, handler, csrf, false, false);
    }

    private static Object invoke(Object instance, Method method, Env env, AddonController.Request raw)
            throws Exception {
        Object csrf = env != null ? env.context().get("csrf_token") : null;
        request previous = request.bind(env, raw, csrf == null ? "" : String.valueOf(csrf), null, null);
        try {
            Object value = method.getParameterCount() == 0
                    ? method.invoke(instance)
                    : method.invoke(instance, raw);
            if (value instanceof Response response) return response.toResult();
            return value;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            throw new IllegalStateException("controller method failed: " + method.getName(), cause);
        } finally {
            request.restore(previous);
        }
    }
}
