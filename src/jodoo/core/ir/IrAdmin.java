package jodoo.core.ir;

import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Validation hooks and HTTP adapter for ir.ui.view, ir.ui.menu and ir.actions*. */
public final class IrAdmin {
    public record RpcOutcome(Object result, boolean handled) {}
    public static final RpcOutcome PASSTHROUGH = new RpcOutcome(null, false);

    private final RegistryManager mgr;
    private final Store store;

    public IrAdmin(RegistryManager mgr, Store store) {
        for (String name : irModelNames())
            if (mgr.current().model(name) == null)
                throw new IllegalArgumentException("IR model not registered: " + name);
        this.mgr = mgr;
        this.store = store;
    }

    /** Validates IR semantics before delegating create to Env. */
    public static int validateAndCreate(Env env, String model, Map<String, Object> vals) throws Exception {
        Map<String, Object> effective = IrDefs.IR_UI_VIEW.equals(model)
                ? ViewService.normalizeViewVals(vals)
                : IrDefs.IR_ACTIONS_CLIENT.equals(model)
                ? ActionService.normalizeClientVals(vals) : vals;
        if (IrDefs.IR_ATTACHMENT.equals(model))
            return AttachmentService.validateAndCreate(env, effective);
        validateCreate(env, model, effective);
        return env.create(model, effective);
    }

    /** Validates IR semantics before delegating write to Env. */
    public static void validateAndWrite(Env env, String model, Collection<Integer> ids,
                                        Map<String, Object> vals) throws Exception {
        Map<String, Object> effective = IrDefs.IR_UI_VIEW.equals(model)
                ? ViewService.normalizeViewVals(vals)
                : IrDefs.IR_ACTIONS_CLIENT.equals(model)
                ? ActionService.normalizeClientVals(vals) : vals;
        if (IrDefs.IR_ATTACHMENT.equals(model)) {
            AttachmentService.validateAndWrite(env, ids, effective);
            return;
        }
        validateWrite(env, model, ids, effective);
        env.write(model, ids, effective);
    }

    private static void validateCreate(Env env, String model, Map<String, Object> vals) {
        switch (model) {
            case IrDefs.IR_UI_VIEW -> ViewService.checkInheritance(env, vals, null);
            case IrDefs.IR_UI_MENU -> MenuService.checkParent(env, intOrNull(vals.get("parent_id")), null);
            case IrDefs.IR_ACTIONS_ACT_WINDOW -> ActionService.validateActWindow(env, vals, null);
            case IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW -> ActionService.validateActWindowView(env, vals, null);
            case IrDefs.IR_ACTIONS_CLIENT -> ActionService.validateClient(env, vals, null);
            case IrDefs.IR_ACTIONS_SERVER -> ServerActionService.validate(env, vals, null);
            default -> { /* generic Env validation */ }
        }
    }

    private static void validateWrite(Env env, String model, Collection<Integer> ids,
                                      Map<String, Object> vals) {
        List<Integer> targets = List.copyOf(ids);
        switch (model) {
            case IrDefs.IR_UI_VIEW -> {
                for (int id : targets) ViewService.checkInheritance(env, vals, id);
            }
            case IrDefs.IR_UI_MENU -> {
                for (int id : targets) {
                    Integer parent = vals.containsKey("parent_id")
                            ? intOrNull(vals.get("parent_id"))
                            : intOrNull(env.read(IrDefs.IR_UI_MENU, id, "parent_id"));
                    MenuService.checkParent(env, parent, id);
                }
            }
            case IrDefs.IR_ACTIONS_ACT_WINDOW -> {
                for (int id : targets) ActionService.validateActWindow(env, vals, id);
            }
            case IrDefs.IR_ACTIONS_ACT_WINDOW_VIEW -> {
                for (int id : targets) ActionService.validateActWindowView(env, vals, id);
            }
            case IrDefs.IR_ACTIONS_CLIENT -> {
                for (int id : targets) ActionService.validateClient(env, vals, id);
            }
            case IrDefs.IR_ACTIONS_SERVER -> {
                for (int id : targets) ServerActionService.validate(env, vals, id);
            }
            default -> { /* generic Env validation */ }
        }
    }

    /** Routes IR semantic methods; returns PASSTHROUGH for unrelated calls. */
    public RpcOutcome handleRpc(Env env, String model, String method, List<?> args) throws Exception {
        if (!IrDefs.isIrModel(model)) return PASSTHROUGH;
        Object result = switch (method) {
            case "create" -> validateAndCreate(env, model, asMap(args.get(0)));
            case "write" -> {
                validateAndWrite(env, model, ints(args.get(0)), asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                env.unlink(model, ints(args.get(0)));
                yield true;
            }
            case "get_view" -> {
                String lang = args.size() > 3 && args.get(3) != null ? str(args.get(3)) : null;
                boolean postprocess = args.size() > 4
                        ? jodoo.core.expr.Values.bool(args.get(4)) : true;
                yield ViewService.getView(env, str(args.get(0)),
                        args.size() > 1 ? str(args.get(1)) : "form",
                        args.size() > 2 ? intOrNull(args.get(2)) : null,
                        lang == null ? jodoo.core.orm.I18nService.activeLang(env) : lang,
                        postprocess);
            }
            case "combined_arch" -> ViewService.combinedArch(env, ints(args.get(0)).get(0));
            case "load_menus" -> MenuService.loadMenus(env);
            case "load_web_menus" -> MenuService.loadWebMenus(env,
                    args.size() > 0 && jodoo.core.expr.Values.bool(args.get(0)));
            case "get_action" -> args.size() >= 2 && args.get(0) instanceof String s
                    && args.get(1) instanceof Number n
                    ? ActionService.descriptor(env, s, n.intValue())
                    : ActionService.resolve(env, str(args.get(0)));
            case "get_views" -> ActionService.views(env, ints(args.get(0)).get(0));
            case "get_bindings" -> ActionService.bindings(env, str(args.get(0)),
                    args.size() > 1 ? str(args.get(1)) : "action");
            case "generate_access_token" -> IrDefs.IR_ATTACHMENT.equals(model)
                    ? AttachmentService.generateAccessTokens(env, args.isEmpty() ? List.of() : ints(args.get(0)))
                    : null;
            case "create_unique" -> IrDefs.IR_ATTACHMENT.equals(model)
                    ? AttachmentService.createUnique(env, args.isEmpty() ? Map.of() : asMap(args.get(0)))
                    : null;
            default -> null;
        };
        return result == null ? PASSTHROUGH : new RpcOutcome(result, true);
    }

    /** Handles /admin IR actions; returns null for unknown actions. */
    public Map<String, Object> handle(String action, Map<String, Object> req) throws Exception {
        Env env = new Env(mgr.current(), store);
        return switch (action) {
            case "get_ir_models" -> {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("generation", mgr.generation());
                List<Map<String, Object>> models = new ArrayList<>();
                for (String name : irModelNames())
                    models.add(Map.of("model", name, "records", env.searchCount(name,
                            jodoo.core.orm.Query.of())));
                out.put("ir_models", models);
                yield out;
            }
            case "get_view" -> ViewService.getView(env, str(req.get("model")),
                    str(req.getOrDefault("view_type", "form")), intOrNull(req.get("view_id")));
            case "load_menus" -> MenuService.loadMenus(env);
            case "load_web_menus" -> MenuService.loadWebMenus(env,
                    jodoo.core.expr.Values.bool(req.get("debug")));
            case "get_action" -> ActionService.resolve(env, str(req.get("xmlid")));
            case "get_bindings" -> Map.of("actions", ActionService.bindings(env,
                    str(req.get("res_model")), str(req.getOrDefault("binding_type", "action"))));
            default -> null;
        };
    }

    private static List<String> irModelNames() {
        List<String> out = new ArrayList<>(IrDefs.names());
        out.addAll(IrModuleDefs.names());
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Integer intOrNull(Object o) {
        return o instanceof Number n ? n.intValue()
                : o == null ? null : Integer.parseInt(String.valueOf(o));
    }

    private static List<Integer> ints(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }
}
