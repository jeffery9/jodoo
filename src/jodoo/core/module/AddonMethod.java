package jodoo.core.module;

import jodoo.core.meta.Call;
import jodoo.core.expr.Expr;
import jodoo.core.meta.CallContext;
import jodoo.core.meta.Method;
import jodoo.core.expr.Values;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative Odoo-style model method authored in an addon package.
 *
 * <p>A method body is a sequence of steps executed against the caller's {@link Env}
 * so model, field and record access rules apply to every ORM operation. Expressions
 * use the existing pure-Java {@link Expr} evaluator; no Java compilation or class
 * loading is performed when an addon is installed or upgraded.</p>
 *
 * <p>Supported steps: {@code write}, {@code create}, {@code unlink},
 * {@code search_read}, {@code read_group}, {@code call} and {@code return}.
 * Values may be literals, {@code $variable} references or {@code expr:...} rules.</p>
 */
public final class AddonMethod implements Method {
    private final String name;
    private final List<String> params;
    private final String access;
    private final List<Map<String, Object>> steps;
    private final Map<String, Expr.Node> compiled = new HashMap<>();

    public AddonMethod(String name, List<String> params, String access,
                       List<Map<String, Object>> steps) {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("addon method requires a name");
        if (access != null && !List.of("read", "write", "create", "unlink").contains(access))
            throw new IllegalArgumentException("invalid method access: " + access);
        this.name = name;
        this.params = List.copyOf(params);
        this.access = access;
        this.steps = List.copyOf(steps);
    }

    /** Parses a JSON method declaration into a compiled declarative method layer. */
    @SuppressWarnings("unchecked")
    public static AddonMethod fromMap(Map<String, Object> spec) {
        String name = str(spec.get("name"));
        List<String> params = new ArrayList<>();
        if (spec.get("params") instanceof List<?> list)
            for (Object p : list) params.add(str(p));
        String access = spec.get("access") == null ? null : str(spec.get("access"));
        List<Map<String, Object>> steps = new ArrayList<>();
        if (spec.get("steps") instanceof List<?> list)
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m))
                    throw new IllegalArgumentException("method step must be an object: " + name);
                steps.add((Map<String, Object>) m);
            }
        if (steps.isEmpty())
            throw new IllegalArgumentException("addon method requires steps: " + name);
        for (Map<String, Object> step : steps) {
            String op = str(step.get("op"));
            if (!List.of("write", "create", "unlink", "search_read", "read_group", "call", "return")
                    .contains(op))
                throw new IllegalArgumentException("unknown addon method op: " + op);
            if ("call".equals(op) && str(step.get("method")) == null)
                throw new IllegalArgumentException("call step requires method: " + name);
        }
        return new AddonMethod(name, params, access, steps);
    }

    public String name() { return name; }
    public List<String> params() { return params; }
    public String access() { return access; }
    public List<Map<String, Object>> steps() { return steps; }

    @Override
    public Object invoke(Call call, Object... args) throws Exception {
        CallContext env = call.env;
        if (access != null && env.hasAcl() && env.uid() != CallContext.SUPERUSER_ID)
            env.checkAccess(call.model.name, access);
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("ids", call.ids);
        vars.put("uid", env.uid());
        vars.put("args", List.of(args));
        for (int i = 0; i < params.size(); i++)
            vars.put(params.get(i), i < args.length ? args[i] : null);
        if (args.length > 0 && args[args.length - 1] instanceof Map<?, ?> kw)
            for (Map.Entry<?, ?> e : kw.entrySet())
                vars.put(String.valueOf(e.getKey()), e.getValue());
        Object result = Boolean.TRUE;
        for (Map<String, Object> step : steps) {
            String op = str(step.get("op"));
            if (op == null) throw new IllegalArgumentException("method step requires op: " + name);
            switch (op) {
                case "write" -> {
                    String model = model(step, call.model.name);
                    List<Integer> ids = targetIds(step, call, vars);
                    if (containsExpr(step.get("values")) && ids.size() > 1) {
                        for (int id : ids)
                            env.write(model, List.of(id), values(step.get("values"), call, vars, id));
                    } else if (!ids.isEmpty()) {
                        env.write(model, ids, values(step.get("values"), call, vars,
                                ids.size() == 1 ? ids.get(0) : null));
                    }
                }
                case "create" -> {
                    String model = model(step, call.model.name);
                    int id = env.create(model, values(step.get("values"), call, vars, null));
                    bind(step, vars, id);
                }
                case "unlink" -> {
                    String model = model(step, call.model.name);
                    List<Integer> ids = targetIds(step, call, vars);
                    if (!ids.isEmpty()) env.unlink(model, ids);
                }
                case "search_read" -> {
                    String model = model(step, call.model.name);
                    Query q = query(step, call, vars);
                    List<String> fields = strings(step.get("fields"));
                    bind(step, vars, env.searchRead(model, q, fields));
                }
                case "read_group" -> {
                    String model = model(step, call.model.name);
                    Query q = query(step, call, vars);
                    bind(step, vars, env.readGroup(model, q, strings(step.get("groupby")),
                            strings(step.get("aggregates"))));
                }
                case "call" -> {
                    String method = str(step.get("method"));
                    if (method == null) throw new IllegalArgumentException("call step requires method");
                    Object[] callArgs = argList(step.get("args"), call, vars).toArray();
                    Object value = Boolean.TRUE.equals(step.get("super"))
                            ? call.invokeSuper(callArgs)
                            : env.invoke(model(step, call.model.name), callIds(step, call, vars),
                                    method, callArgs);
                    bind(step, vars, value);
                }
                case "return" -> {
                    return resolve(step.get("value"), call, vars);
                }
                default -> throw new IllegalArgumentException("unknown addon method op: " + op);
            }
        }
        return result;
    }

    private String model(Map<String, Object> step, String fallback) {
        String v = str(step.get("model"));
        return v == null || v.isBlank() ? fallback : v;
    }

    private List<Integer> callIds(Map<String, Object> step, Call call, Map<String, Object> vars) {
        if (step.containsKey("ids")) return ints(resolve(step.get("ids"), call, vars));
        return call.ids;
    }

    private List<Integer> targetIds(Map<String, Object> step, Call call, Map<String, Object> vars) {
        String model = model(step, call.model.name);
        if (step.containsKey("domain"))
            return call.env.search(model, list(step.get("domain"), call, vars));
        return callIds(step, call, vars);
    }

    private Query query(Map<String, Object> step, Call call, Map<String, Object> vars) {
        Query q = Query.of();
        if (step.containsKey("domain")) q = q.domain(list(step.get("domain"), call, vars));
        if (step.get("order") != null) q = q.order(str(step.get("order")));
        if (step.get("limit") instanceof Number n) q = q.limit(n.intValue());
        if (step.get("offset") instanceof Number n) q = q.offset(n.intValue());
        if (step.get("active_test") instanceof Boolean b) q = q.activeTest(b);
        return q;
    }

    private static void bind(Map<String, Object> step, Map<String, Object> vars, Object value) {
        String key = str(step.get("bind"));
        if (key != null && !key.isBlank()) vars.put(key, value);
    }

    private static boolean containsExpr(Object spec) {
        if (spec instanceof String s) return s.startsWith("expr:");
        if (spec instanceof Map<?, ?> m)
            for (Object v : m.values()) if (containsExpr(v)) return true;
        if (spec instanceof List<?> l)
            for (Object v : l) if (containsExpr(v)) return true;
        return false;
    }

    private Map<String, Object> values(Object spec, Call call, Map<String, Object> vars,
                                       Integer singleId) {
        if (spec == null) return Map.of();
        if (!(spec instanceof Map<?, ?> m))
            throw new IllegalArgumentException("step values must be an object");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet())
            out.put(String.valueOf(e.getKey()), resolve(e.getValue(), call, vars, singleId));
        return out;
    }

    private List<Object> argList(Object spec, Call call, Map<String, Object> vars) {
        if (spec == null) return List.of();
        if (!(spec instanceof List<?> list))
            throw new IllegalArgumentException("step args must be a list");
        List<Object> out = new ArrayList<>();
        for (Object o : list) out.add(resolve(o, call, vars));
        return out;
    }

    private List<Object> list(Object spec, Call call, Map<String, Object> vars) {
        if (spec == null) return List.of();
        if (!(spec instanceof List<?> list))
            throw new IllegalArgumentException("step domain must be a list");
        List<Object> out = new ArrayList<>();
        for (Object o : list) out.add(resolve(o, call, vars));
        return out;
    }

    /** Resolves literals, {@code $var} bindings and {@code expr:...} rules against the current ids. */
    private Object resolve(Object spec, Call call, Map<String, Object> vars) {
        return resolve(spec, call, vars, null);
    }

    private Object resolve(Object spec, Call call, Map<String, Object> vars, Integer singleId) {
        if (spec instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
                out.put(String.valueOf(e.getKey()), resolve(e.getValue(), call, vars, singleId));
            return out;
        }
        if (spec instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object o : l) out.add(resolve(o, call, vars, singleId));
            return out;
        }
        if (!(spec instanceof String s)) return spec;
        if (s.startsWith("expr:")) {
            Expr.Node node = compiled.computeIfAbsent(s.substring(5), Expr::parse);
            if (singleId != null) return node.eval(Env.of(call.env), call.model.name, singleId);
            List<Object> values = new ArrayList<>();
            for (int id : call.ids)
                values.add(node.eval(Env.of(call.env), call.model.name, id));
            return values.size() == 1 ? values.get(0) : values;
        }
        if (s.startsWith("$")) return path(vars, s.substring(1));
        return s;
    }

    private static Object path(Map<String, Object> vars, String path) {
        Object cur = vars;
        for (String part : path.split("\\.")) {
            if (part.isEmpty()) return null;
            if (cur instanceof Map<?, ?> m) {
                cur = m.get(part);
            } else if (cur instanceof List<?> l) {
                try { cur = l.get(Integer.parseInt(part)); }
                catch (Exception e) { return null; }
            } else return null;
        }
        return cur;
    }

    private static List<Integer> ints(Object value) {
        return value == null ? List.of() : Values.idsOf(value);
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object o : l) out.add(str(o));
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
