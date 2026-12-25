package jodoo.core.ir;

import jodoo.core.expr.Expr;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Executes and validates {@code ir.actions.server} records.
 *
 * <p>Odoo's server action states are mapped to pure-JDK business code without
 * Python evaluation or runtime source compilation: {@code code} executes an
 * authored {@link ServerActionCode} block directly, or delegates to a compiled
 * Java handler published by an installed addon when the text matches a registered
 * handler name; {@code object} invokes a named
 * method on the target model's ordered method chain; {@code formula} evaluates
 * the safe {@link Expr} language; {@code multi} runs child actions in sequence;
 * {@code email} is rejected because no mail addon exists.</p>
 *
 * <p>Every execution runs on the caller's {@link Env}, so generation pinning and
 * model, field and record access rules apply to the business code itself.</p>
 */
public final class ServerActionService {
    private static final Set<String> STATES = Set.of("code", "object", "formula", "multi", "email");
    static final Pattern HANDLER_NAME =
            Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    static { ServerActionLanguage.installDefaults(); }

    private ServerActionService() {}

    /** Executes one server action with the caller's active-model / active-ids context. */
    public static Object execute(Env env, int actionId, Map<String, Object> context) throws Exception {
        return execute(env, actionId, context == null ? Map.of() : context, new HashSet<>());
    }

    /** Resolves an external ID and executes the referenced server action. */
    public static Object execute(Env env, String xmlid, Map<String, Object> context) throws Exception {
        XmlIds.Ref ref = XmlIds.ref(env, xmlid);
        if (!IrDefs.IR_ACTIONS_SERVER.equals(ref.model()))
            throw new IllegalArgumentException("not a server action: " + xmlid);
        return execute(env, ref.resId(), context);
    }

    private static Object execute(Env env, int actionId, Map<String, Object> context,
                                  Set<Integer> path) throws Exception {
        if (env.acl != null && env.uid != Env.SUPERUSER_ID)
            env.acl.checkModel(env, IrDefs.IR_ACTIONS_SERVER, "read");
        Map<String, Object> row = env.store.get(IrDefs.IR_ACTIONS_SERVER, actionId);
        if (row == null)
            throw new IllegalArgumentException("missing " + IrDefs.IR_ACTIONS_SERVER + " row #" + actionId);
        if (!path.add(actionId))
            throw new IllegalArgumentException("server action cycle detected at #" + actionId);
        try {
            String state = str(row.get("state"));
            if (state == null || state.isBlank()) state = "code";
            String model = str(context.get("active_model"));
            if (model == null || model.isBlank()) model = str(row.get("model_name"));
            List<Integer> activeIds = ids(context.get("active_ids"));
            if (activeIds.isEmpty() && context.get("active_id") instanceof Number n)
                activeIds = List.of(n.intValue());
            ServerActionContext ctx = new ServerActionContext(env, actionId,
                    row, model, activeIds, context);
            return switch (state) {
                case "code" -> {
                    String code = str(row.get("code"));
                    if (code == null || code.isBlank())
                        throw new IllegalArgumentException("server action code is required");
                    String lang = str(row.get("code_lang"));
                    String effective = lang == null || lang.isBlank() || "jodoo-script".equals(lang)
                            ? (env.reg.serverActions.containsKey(code)
                                || HANDLER_NAME.matcher(code).matches() ? "java-handler" : "jodoo-script")
                            : lang;
                    ServerActionLanguage language = ServerActionLanguage.get(effective);
                    if (language == null)
                        throw new IllegalArgumentException("unknown server action language: " + effective);
                    yield language.execute(env, code, ctx);
                }
                case "object" -> {
                    String method = str(row.get("method"));
                    if (method == null || method.isBlank())
                        throw new IllegalArgumentException("server action method is required");
                    if (model == null || env.reg.model(model) == null)
                        throw new IllegalArgumentException("unknown server action model: " + model);
                    yield env.invoke(model, activeIds, method);
                }
                case "formula" -> {
                    String formula = str(row.get("value"));
                    if (formula == null || formula.isBlank())
                        throw new IllegalArgumentException("server action formula is required");
                    Expr.Node node = Expr.parse(formula);
                    String target = model == null ? "" : model;
                    if (activeIds.isEmpty()) yield node.eval(env, target, 0);
                    List<Object> values = new ArrayList<>();
                    for (int id : activeIds) values.add(node.eval(env, target, id));
                    yield values.size() == 1 ? values.get(0) : values;
                }
                case "multi" -> {
                    List<Integer> children = ids(row.get("child_ids"));
                    children.sort(Comparator.comparingInt((Integer id) -> sequence(env, id))
                            .thenComparingInt(id -> id));
                    Object last = null;
                    for (int child : children) {
                        Object result = execute(env, child, context, path);
                        if (result != null) last = result;
                        if (isActionDescriptor(result)) yield result;
                    }
                    yield last;
                }
                case "email" -> throw new IllegalArgumentException(
                        "server action state email is not supported");
                default -> throw new IllegalArgumentException(
                        "unknown server action state: " + state);
            };
        } finally {
            path.remove(actionId);
        }
    }

    /** Validates server action state semantics before create or write. */
    public static void validate(Env env, Map<String, Object> vals, Integer selfId) {
        Map<String, Object> merged = merged(env, vals, selfId);
        String state = str(merged.get("state"));
        if (state == null || state.isBlank()) state = "code";
        if (!STATES.contains(state))
            throw new IllegalArgumentException("unknown server action state: " + state);
        switch (state) {
            case "code" -> {
                String code = str(merged.get("code"));
                if (code == null || code.isBlank())
                    throw new IllegalArgumentException("server action code is required");
                String lang = str(merged.get("code_lang"));
                if (lang != null && ServerActionLanguage.get(lang) == null)
                    throw new IllegalArgumentException("unknown server action language: " + lang);
                boolean legacyHandler = lang == null || lang.isBlank() || "jodoo-script".equals(lang);
                if (legacyHandler) {
                    if (!HANDLER_NAME.matcher(code).matches()) {
                        try { ServerActionCode.validate(code); }
                        catch (IllegalArgumentException e) {
                            throw new IllegalArgumentException("invalid server action code: " + e.getMessage());
                        }
                    }
                } else {
                    try { ServerActionLanguage.get(lang).validate(code); }
                    catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("invalid server action code: " + e.getMessage());
                    }
                }
            }
            case "object" -> {
                String method = str(merged.get("method"));
                if (method == null || method.isBlank())
                    throw new IllegalArgumentException("server action method is required");
            }
            case "formula" -> {
                String value = str(merged.get("value"));
                if (value == null || value.isBlank())
                    throw new IllegalArgumentException("server action formula is required");
                try { Expr.parse(value); }
                catch (RuntimeException e) {
                    throw new IllegalArgumentException("invalid formula: " + value);
                }
            }
            case "multi" -> {
                List<Integer> children = ids(merged.get("child_ids"));
                if (children.isEmpty())
                    throw new IllegalArgumentException("server action children are required");
                checkCycle(env, selfId, children, new HashSet<>());
            }
            default -> { /* email is intentionally storable but not executable */ }
        }
    }

    private static void checkCycle(Env env, Integer selfId, List<Integer> children,
                                   Set<Integer> path) {
        if (selfId == null) return;
        if (!path.add(selfId))
            throw new IllegalArgumentException("server action cycle detected: " + selfId);
        for (int child : children) {
            if (child == selfId || path.contains(child))
                throw new IllegalArgumentException("server action cycle detected: " + child);
            Map<String, Object> row = env.store.get(IrDefs.IR_ACTIONS_SERVER, child);
            if (row != null && "multi".equals(str(row.get("state"))))
                checkCycle(env, child, ids(row.get("child_ids")), path);
        }
        path.remove(selfId);
    }

    private static int sequence(Env env, int actionId) {
        Map<String, Object> row = env.store.get(IrDefs.IR_ACTIONS_SERVER, actionId);
        Object seq = row == null ? null : row.get("sequence");
        return seq instanceof Number n ? n.intValue() : 5;
    }

    private static boolean isActionDescriptor(Object result) {
        return result instanceof Map<?, ?> m && m.get("type") instanceof String s
                && s.startsWith("ir.actions.");
    }

    private static Map<String, Object> merged(Env env, Map<String, Object> vals, Integer selfId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (selfId != null) {
            Map<String, Object> row = env.store.get(IrDefs.IR_ACTIONS_SERVER, selfId);
            if (row == null)
                throw new IllegalArgumentException("missing ir.actions.server row #" + selfId);
            out.putAll(row);
        }
        out.putAll(vals);
        return out;
    }

    private static List<Integer> ids(Object o) {
        List<Integer> out = new ArrayList<>();
        if (o instanceof List<?> list) {
            for (Object x : list)
                if (x instanceof Number n) out.add(n.intValue());
                else if (x != null) out.add(Integer.parseInt(String.valueOf(x)));
        } else if (o instanceof Number n) {
            out.add(n.intValue());
        }
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
