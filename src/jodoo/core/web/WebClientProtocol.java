package jodoo.core.web;

import jodoo.core.orm.CrudMethods;
import jodoo.core.store.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.expr.Values;
import jodoo.core.ir.ActionService;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.ReportService;
import jodoo.core.ir.ServerActionService;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResDefs;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Odoo-style webclient endpoints: session, action loading and dataset services.
 *
 * <p>All endpoints evaluate through {@link Env} with the caller's uid and the
 * attached {@link AccessControl}, so model ACLs, field groups and record rules
 * are enforced identically to JSON-RPC. Read-only IR descriptors are read via
 * an internal root environment and then filtered by the caller's permissions.</p>
 */
public final class WebClientProtocol {
    public static final String VERSION = "1.0";

    private final RegistryManager manager;
    private final Store store;
    private final ModuleManager modules;
    private final AccessControl acl;
    private final OnchangeService onchange;
    private final MetaAdmin metaAdmin;

    public WebClientProtocol(RegistryManager manager, Store store, ModuleManager modules,
                             AccessControl acl) {
        if (manager == null || store == null || modules == null)
            throw new IllegalArgumentException("manager, store and modules are required");
        this.manager = manager;
        this.store = store;
        this.modules = modules;
        this.acl = acl;
        this.onchange = new OnchangeService(manager, store, acl);
        this.metaAdmin = manager.current().model(MetaModelDefs.IR_MODEL) == null
                ? null : new MetaAdmin(manager, store,
                        jodoo.core.orm.EnvRecordOps.factory(manager, store));
    }

    public WebApp.Response handle(String method, String path, String query, String body) {
        return switch (path == null ? "" : path) {
            case "/web/session" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> sessionPost(body)) : safe(() -> sessionGet(query));
            case "/web/profile" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> profilePost(query, body)) : readOnly(method, () -> profileGet(query));
            case "/web/action/load" -> readOnly(method, () -> actionLoad(query));
            case "/web/action/run" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> actionRun(body)) : methodNotAllowed();
            case "/web/action/load_breadcrumbs" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> actionLoadBreadcrumbs(body)) : methodNotAllowed();
            case "/web/action/bindings" -> readOnly(method, () -> actionBindings(query));
            case "/web/action/report" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> actionReport(body)) : methodNotAllowed();
            case "/web/dataset/search_read" -> readOnly(method, () -> searchRead(query));
            case "/web/dataset/call_kw" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> callKw(body)) : methodNotAllowed();
            case "/web/dataset/onchange" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> onchange(body)) : methodNotAllowed();
            case "/web/dataset/load_views" -> readOnly(method, () -> loadViews(query));
            case "/web/dataset/read_group" -> readOnly(method, () -> readGroup(query));
            default -> json(404, Map.of("error", "unknown route"));
        };
    }

    private static WebApp.Response readOnly(String method, Handler handler) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                ? safe(handler) : methodNotAllowed();
    }

    private static WebApp.Response methodNotAllowed() {
        return json(405, Map.of("error", "method not allowed"));
    }

    @FunctionalInterface
    private interface Handler { WebApp.Response get() throws Exception; }

    private static WebApp.Response safe(Handler action) {
        try {
            return action.get();
        } catch (AccessError e) {
            return json(403, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return json(400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(400, Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private Env env(int uid) throws Exception {
        return Env.bootstrap(manager.current(), store, uid, acl, manager.bootstrapLedger());
    }

    /** Builds a caller-scoped Env with an Odoo-style context from query or JSON body. */
    private Env env(int uid, Object rawContext) throws Exception {
        Env base = env(uid);
        if (rawContext instanceof Map<?, ?> m) {
            Map<String, Object> ctx = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet())
                if (e.getKey() != null && e.getValue() != null)
                    ctx.put(String.valueOf(e.getKey()), e.getValue());
            return ctx.isEmpty() ? base : base.withContext(ctx);
        }
        if (rawContext instanceof String s && !s.isBlank()) {
            try {
                Object parsed = Json.parse(s);
                if (parsed instanceof Map<?, ?> m) return env(uid, m);
            } catch (Exception ignored) { }
        }
        return base;
    }

    private static Env root(RegistryManager mgr, Store store) throws Exception {
        return Env.bootstrap(mgr.current(), store, Env.SUPERUSER_ID, null, mgr.bootstrapLedger());
    }

    // ---------- session ----------

    private WebApp.Response sessionGet(String query) throws Exception {
        return json(200, session(uid(query)));
    }

    private WebApp.Response sessionPost(String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        String action = String.valueOf(req.getOrDefault("action", ""));
        if ("get_session".equals(action)) return json(200, session(uidOf(req.get("uid"))));
        if (!"set_uid".equals(action))
            throw new IllegalArgumentException("unsupported session action: " + action);
        Object rawUid = req.get("uid");
        if (rawUid instanceof Number n && n.intValue() <= 0)
            throw new IllegalArgumentException("uid must be positive");
        int uid = uidOf(req.get("uid"));
        return json(200, session(uid));
    }

    private Map<String, Object> session(int uid) throws Exception {
        Env root = root(manager, store);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uid", uid);
        out.put("generation", manager.generation());
        out.put("version", VERSION);
        out.put("db", "jodoo");
        out.put("models", manager.current().models.size());
        out.put("activeApp", WebBackend.NAME);
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", uid);
        Map<String, Object> company = new LinkedHashMap<>();
        if (root.reg.model(ResDefs.RES_USERS) != null) {
            for (Map<String, Object> row : root.searchRead(ResDefs.RES_USERS,
                    List.of(List.of("id", "=", uid)), List.of("name", "login", "company_id"))) {
                user.put("name", row.get("name"));
                user.put("login", row.get("login"));
                if (row.get("company_id") != null) {
                    int cid = (int) Values.num(row.get("company_id"));
                    user.put("company_id", cid);
                    if (root.reg.model(ResDefs.RES_COMPANY) != null) {
                        Map<String, Object> c = new LinkedHashMap<>();
                        c.put("name", root.read(ResDefs.RES_COMPANY, cid, "name"));
                        c.put("currency_id", root.read(ResDefs.RES_COMPANY, cid, "currency_id"));
                        company.put("id", cid);
                        company.put("name", c.get("name"));
                        company.put("currency_id", c.get("currency_id"));
                    }
                }
                break;
            }
        }
        out.put("user", user);
        out.put("company", company);
        if (user.get("name") != null) out.put("name", user.get("name"));
        if (user.get("login") != null) out.put("login", user.get("login"));
        if (user.get("company_id") != null) out.put("company_id", user.get("company_id"));
        out.put("user_context", Map.of("lang", "en_US", "uid", uid));
        out.put("view_info", viewInfo(root));
        return out;
    }

    /** OWCS §13.1 view_type_domain: open set built from installed view types. */
    private Map<String, Object> viewInfo(Env root) {
        Map<String, Object> info = new LinkedHashMap<>();
        for (String type : IrDefs.VIEW_TYPES)
            if (!"qweb".equals(type) && !"card".equals(type))
                info.put(type, Map.of("multi_record", !"form".equals(type)));
        if (root.reg.model(IrDefs.IR_UI_VIEW) != null)
            for (Map<String, Object> row : root.searchRead(IrDefs.IR_UI_VIEW,
                    List.of(), List.of("type"))) {
                String type = String.valueOf(row.get("type"));
                if (!"qweb".equals(type) && !"card".equals(type))
                    info.putIfAbsent(type, Map.of("multi_record", !"form".equals(type)));
            }
        return info;
    }

    // ---------- profile ----------

    /** Editable profile fields exposed by the Odoo-style My Profile menu. */
    private static final List<String> PROFILE_FIELDS = List.of(
            "name", "login", "email", "phone", "company_id", "lang", "tz", "function", "signature");
    private static final Set<String> PROFILE_EDITABLE = Set.of(
            "name", "email", "phone", "lang", "tz", "function", "signature");

    private WebApp.Response profileGet(String query) throws Exception {
        return json(200, profilePayload(root(manager, store), uidOf(uid(query))));
    }

    private WebApp.Response profilePost(String query, String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        Object rawUid = req.get("uid");
        if (!(rawUid instanceof Number n) || n.intValue() <= 0)
            throw new IllegalArgumentException("profile uid must be a positive number");
        int uid = n.intValue();
        Map<String, String> q = parseQuery(query);
        if (q.containsKey("uid") && !q.get("uid").isBlank()) {
            int sessionUid;
            try {
                sessionUid = Integer.parseInt(q.get("uid").trim());
            } catch (NumberFormatException bad) {
                throw new IllegalArgumentException("invalid session uid: " + q.get("uid"));
            }
            if (sessionUid != uid)
                throw new IllegalArgumentException("profile uid must match the session uid");
        }
        Map<String, Object> values = req.get("values") instanceof Map<?, ?> m
                ? Json.object(Json.stringify(m)) : Map.of();
        for (String key : values.keySet())
            if (!PROFILE_EDITABLE.contains(key))
                throw new IllegalArgumentException("profile field not allowed: " + key);
        Env root = root(manager, store);
        root.write(ResDefs.RES_USERS, List.of(uid), values);
        return json(200, profilePayload(root, uid));
    }

    private Map<String, Object> profilePayload(Env root, int uid) throws Exception {
        if (root.reg.model(ResDefs.RES_USERS) == null || root.store.get(ResDefs.RES_USERS, uid) == null)
            throw new IllegalArgumentException("unknown profile user: " + uid);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uid", uid);
        out.put("id", uid);
        for (String field : PROFILE_FIELDS)
            out.put(field, root.read(ResDefs.RES_USERS, uid, field));
        Map<String, Object> all = ModelIntrospector.fieldsGet(root.reg, ResDefs.RES_USERS);
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String field : PROFILE_FIELDS)
            if (all.get(field) != null) fields.put(field, all.get(field));
        out.put("fields", fields);
        try {
            Map<String, Object> view = ViewService.getView(root, ResDefs.RES_USERS, "form", null);
            out.put("arch", view.get("arch"));
            out.put("ir", view.get("ir"));
        } catch (IllegalArgumentException missing) {
            out.put("arch", "");
            out.put("ir", null);
        }
        return out;
    }

    // ---------- action ----------

    /** Actions bound to a model via binding_model_id / binding_type (Odoo cog context actions). */
    private WebApp.Response actionBindings(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = requireModel(q.get("model"));
        String bindingType = q.get("binding_type");
        Env root = root(manager, store);
        return json(200, Map.of("actions",
                ActionService.bindings(root, model,
                        bindingType == null || bindingType.isBlank() ? "action" : bindingType)));
    }

    private WebApp.Response actionLoad(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        Env root = root(manager, store);
        Map<String, Object> descriptor;
        String rawActionId = q.get("action_id");
        if (q.containsKey("xmlid") && !q.get("xmlid").isBlank()) {
            descriptor = ActionService.resolve(root, q.get("xmlid"));
        } else if (rawActionId != null && !rawActionId.isBlank()) {
            descriptor = resolveActionRef(root, rawActionId, q.get("action_model"));
        } else {
            throw new IllegalArgumentException("action_id is required");
        }
        Map<String, Object> out = new LinkedHashMap<>(descriptor);
        out.put("executable", true);
        if (IrDefs.IR_ACTIONS_ACT_WINDOW_CLOSE.equals(descriptor.get("type")))
            out.put("close", true);
        return json(200, out);
    }

    /** OWCS §13.2 action_load_result: numeric id, dotted xmlid or action path. */
    private Map<String, Object> resolveActionRef(Env root, String ref, String preferredModel) {
        if (preferredModel != null && !preferredModel.isBlank()) {
            if (!IrDefs.ACTION_MODELS.contains(preferredModel))
                throw new IllegalArgumentException("unknown action model: " + preferredModel);
            return ActionService.descriptor(root, preferredModel, parseIntId(ref, preferredModel));
        }
        if (ref.matches("\\d+") || ref.matches("-\\d+")) {
            int id = parseIntId(ref, "action");
            if (root.reg.model(IrDefs.IR_ACTIONS_ACTIONS) != null) {
                Map<String, Object> base = root.store.get(IrDefs.IR_ACTIONS_ACTIONS, id);
                if (base != null) {
                    String type = String.valueOf(base.get("type"));
                    if (IrDefs.ACTION_MODELS.contains(type))
                        return ActionService.descriptor(root, type, id);
                }
            }
            for (String model : IrDefs.ACTION_MODELS)
                if (root.store.get(model, id) != null)
                    return ActionService.descriptor(root, model, id);
            throw new IllegalArgumentException("missing action: " + ref);
        }
        if (ref.contains(",")) {
            String[] parsed = Values.parseReference(ref);
            if (!IrDefs.ACTION_MODELS.contains(parsed[0]))
                throw new IllegalArgumentException("unknown action model: " + parsed[0]);
            return ActionService.descriptor(root, parsed[0], Integer.parseInt(parsed[1]));
        }
        if (ref.contains(".")) return ActionService.resolve(root, ref);
        for (String model : IrDefs.ACTION_MODELS) {
            if (root.reg.model(model) == null || !root.reg.model(model).fields.containsKey("path")) continue;
            for (Map<String, Object> row : root.searchRead(model,
                    List.of(List.of("path", "=", ref)), List.of("id", "type")))
                return ActionService.descriptor(root, model, ((Number) row.get("id")).intValue());
        }
        throw new IllegalArgumentException("missing action: " + ref);
    }

    private Map<String, Object> resolveActionRef(Env root, String ref) {
        return resolveActionRef(root, ref, null);
    }

    private static int parseIntId(Object raw, String label) {
        try {
            if (raw instanceof Number n) return n.intValue();
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (RuntimeException bad) {
            throw new IllegalArgumentException("invalid " + label + " id: " + raw);
        }
    }

    /** OWCS §13.2 action_breadcrumbs_result: one display_name or error entry per controller. */
    private WebApp.Response actionLoadBreadcrumbs(String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        Object raw = req.get("actions");
        if (!(raw instanceof List<?> list))
            throw new IllegalArgumentException("actions must be a list");
        Env root = root(manager, store);
        Env caller = env(uidOf(req.get("uid")));
        List<Map<String, Object>> out = new ArrayList<>();
        for (int idx = 0; idx < list.size(); idx++) {
            Map<String, Object> desc = list.get(idx) instanceof Map<?, ?> m
                    ? Json.object(Json.stringify(m)) : Map.of();
            Object actionRef = desc.get("action");
            Object model = desc.get("model");
            Object resId = desc.get("resId");
            if (actionRef == null && model == null)
                throw new IllegalArgumentException("Actions should have either an action (id or path) or a model");
            if (actionRef == null && resId == null)
                throw new IllegalArgumentException("Actions with a model should also have a resId");
            try {
                String display;
                if (actionRef != null) {
                    Map<String, Object> act = actionRef instanceof Map<?, ?> m
                            ? Json.object(Json.stringify(m))
                            : resolveActionRef(root, String.valueOf(actionRef));
                    String type = actionType(act);
                    if (IrDefs.IR_ACTIONS_SERVER.equals(type)) {
                        if (act.get("path") == null || String.valueOf(act.get("path")).isBlank())
                            throw new IllegalArgumentException("A server action must have a path to be restored");
                        Object result = ServerActionService.execute(caller, parseIntId(act.get("id"), "action"),
                                Map.of());
                        act = result instanceof Map<?, ?> m
                                ? Json.object(Json.stringify(m))
                                : Map.of("type", IrDefs.IR_ACTIONS_ACT_WINDOW_CLOSE);
                        type = actionType(act);
                    }
                    String name = actionDisplayName(act);
                    if (IrDefs.IR_ACTIONS_CLIENT.equals(type) && idx + 1 < list.size()) {
                        Object next = list.get(idx + 1) instanceof Map<?, ?> m ? m.get("action") : null;
                        if (next != null && String.valueOf(actionRef).equals(String.valueOf(next)))
                            throw new IllegalArgumentException("Client actions don't have multi-record views");
                    }
                    if ("new".equals(String.valueOf(resId))) display = "New";
                    else if (resId != null && act.get("res_model") instanceof String rm && !rm.isBlank())
                        display = breadcrumbRecordName(caller, rm, resId);
                    else if (resId != null) display = name;
                    else {
                        String targetModel = act.get("res_model") instanceof String rm ? rm : null;
                        if (targetModel != null && !IrDefs.IR_ACTIONS_CLIENT.equals(type)) {
                            checkModelRead(caller, targetModel);
                            display = hasMultiRecordView(root, act, targetModel) ? name : null;
                        } else display = name;
                    }
                } else {
                    String targetModel = String.valueOf(model);
                    display = "new".equals(String.valueOf(resId))
                            ? "New" : breadcrumbRecordName(caller, targetModel, resId);
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("display_name", display);
                out.add(entry);
            } catch (Exception e) {
                out.add(Map.of("error", e.getMessage() == null ? "unknown action" : e.getMessage()));
            }
        }
        return json(200, Map.of("result", out));
    }

    private static String actionType(Map<String, Object> act) {
        return act.get("type") == null ? "" : String.valueOf(act.get("type"));
    }

    private static String actionDisplayName(Map<String, Object> act) {
        for (String key : List.of("display_name", "name")) {
            Object value = act.get(key);
            if (value != null && !String.valueOf(value).isBlank()) return String.valueOf(value);
        }
        return null;
    }

    private String breadcrumbRecordName(Env env, String model, Object resId) {
        if (env.reg.model(model) == null) throw new IllegalArgumentException("unknown model: " + model);
        int id = parseIntId(resId, "record");
        if (env.store.get(model, id) == null)
            throw new IllegalArgumentException("missing record " + model + "," + id);
        List<Map<String, Object>> got = env.nameGet(model, List.of(id));
        return got.isEmpty() ? model + "," + id : String.valueOf(got.get(0).get("name"));
    }

    private boolean hasMultiRecordView(Env root, Map<String, Object> act, String model) {
        if (act.get("views") instanceof List<?> views)
            for (Object v : views)
                if (v instanceof List<?> pair && pair.size() > 1) {
                    String mode = String.valueOf(pair.get(1));
                    if (!"form".equals(mode) && !"search".equals(mode)) return true;
                }
            else return false;
        for (String type : List.of("list", "kanban", "graph", "pivot", "calendar")) {
            try {
                Map<String, Object> view = ViewService.getView(root, model, type, null);
                if (view.get("arch") instanceof String arch && !arch.isBlank()) return true;
            } catch (IllegalArgumentException noView) { /* try next multi-record view type */ }
        }
        return false;
    }

    /** Odoo-style /report/{pdf,html,text}/{report_name}?ids=1,2 raw document route. */
    public WebApp.Response report(String method, String path, String query) {
        return readOnly(method, () -> {
            String[] parts = path.split("/");
            if (parts.length < 4)
                throw new IllegalArgumentException("expected /report/<format>/<report_name>");
            String format = parts[2];
            String reportName = java.net.URLDecoder.decode(
                    String.join("/", Arrays.copyOfRange(parts, 3, parts.length)),
                    StandardCharsets.UTF_8);
            Map<String, String> q = parseQuery(query);
            Env env = env(uid(q), q.get("context"));
            List<Integer> ids = parseIds(q.get("ids"));
            ReportService.Rendered rendered = ReportService.renderByName(env, reportName, ids, format);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Disposition", "inline; filename=\"" + rendered.filename() + "\"");
            return new WebApp.Response(200, rendered.mimetype(), "", rendered.content(), headers);
        });
    }

    /** JSON report action entry point for the webclient SDK. */
    private WebApp.Response actionReport(String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        Env env = env(uidOf(req.get("uid")), req.get("context"));
        List<Integer> ids = jsonIds(req.get("active_ids"));
        String name = req.get("report_name") instanceof String s ? s : null;
        String format = req.get("format") instanceof String s ? s : null;
        String xmlid = req.get("xmlid") instanceof String s ? s : null;
        ReportService.Rendered rendered;
        boolean hasAction = (xmlid != null && !xmlid.isBlank()) || req.get("action_id") != null;
        if (!hasAction && name != null && !name.isBlank()) {
            rendered = ReportService.renderByName(env, name, ids, format);
        } else {
            int reportId = xmlid != null && !xmlid.isBlank()
                    ? XmlIds.ref(env, xmlid).resId() : parseIntId(req.get("action_id"), "action_id");
            rendered = ReportService.render(env, reportId, ids,
                    req.get("data") instanceof Map<?, ?> m ? Json.object(Json.stringify(m)) : Map.of(),
                    format);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", "/report/" + (rendered.mimetype().contains("html") ? "html"
                : rendered.mimetype().contains("plain") ? "text" : "pdf") + "/"
                + nameOf(env, req, name, xmlid) + "?ids=" + joinIds(ids));
        out.put("filename", rendered.filename());
        out.put("mimetype", rendered.mimetype());
        out.put("size", rendered.content().length);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("result", out);
        result.put("generation", env.reg.generation);
        return json(200, result);
    }

    private static String nameOf(Env env, Map<String, Object> req, String name, String xmlid) {
        if (name != null && !name.isBlank()) return name;
        if (xmlid != null && !xmlid.isBlank()) return xmlid;
        Map<String, Object> report = env.store.get(IrDefs.IR_ACTIONS_REPORT,
                parseIntId(req.get("action_id"), "action_id"));
        return report == null ? "" : String.valueOf(report.get("report_name"));
    }

    private static List<Integer> parseIds(String raw) {
        List<Integer> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(parseIntId(trimmed, "id"));
        }
        return out;
    }

    private static List<Integer> jsonIds(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) out.add(parseIntId(item, "id"));
        } else if (raw != null && !String.valueOf(raw).isBlank()) {
            for (String part : String.valueOf(raw).split(","))
                if (!part.trim().isEmpty()) out.add(parseIntId(part.trim(), "id"));
        }
        return out;
    }

    private static String joinIds(List<Integer> ids) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(ids.get(i));
        }
        return sb.toString();
    }

    private static String str(Object value) { return value == null ? null : String.valueOf(value); }

    /** Executes an ir.actions.server row through compiled Java business code. */
    private WebApp.Response actionRun(String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        Env caller = env(uidOf(req.get("uid")));
        int actionId;
        Object xmlid = req.get("xmlid");
        if (xmlid instanceof String s && !s.isBlank()) {
            XmlIds.Ref ref = XmlIds.ref(caller, s);
            if (!IrDefs.IR_ACTIONS_SERVER.equals(ref.model()))
                throw new IllegalArgumentException("not a server action: " + s);
            actionId = ref.resId();
        } else if (req.get("action_id") instanceof Number n) {
            actionId = n.intValue();
        } else if (req.get("action_id") instanceof String s && !s.isBlank()) {
            actionId = Integer.parseInt(s.trim());
        } else {
            throw new IllegalArgumentException("action_id or xmlid is required");
        }
        Map<String, Object> ctx = new LinkedHashMap<>();
        if (req.get("context") instanceof Map<?, ?> m)
            ctx.putAll(Json.object(Json.stringify(m)));
        if (req.get("active_model") != null) ctx.put("active_model", req.get("active_model"));
        if (req.get("active_ids") != null) ctx.put("active_ids", req.get("active_ids"));
        if (req.get("active_id") != null) ctx.put("active_id", req.get("active_id"));
        Object result = ServerActionService.execute(caller, actionId, ctx);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("result", result);
        out.put("generation", caller.reg.generation);
        return json(200, out);
    }

    // ---------- dataset ----------

    private WebApp.Response searchRead(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = requireModel(q.get("model"));
        Env env = env(uid(q), q.get("context"));
        checkModelRead(env, model);
        List<Object> domain = parseDomain(q.get("domain"));
        Query base = Query.of().domain(domain);
        if (q.containsKey("sort")) base = base.order(q.get("sort"));
        Map<String, Object> countKw = new LinkedHashMap<>();
        if (base.activeTest != null) countKw.put("active_test", base.activeTest);
        Object totalOver = CrudMethods.invoke(env, model, "search_count", List.of(), domain, countKw);
        int total = totalOver == CrudMethods.PASSTHROUGH
                ? env.searchCount(model, base) : ((Number) totalOver).intValue();
        Query paged = base;
        if (q.containsKey("offset")) paged = paged.offset(nonNegative(q.get("offset"), "offset"));
        if (q.containsKey("limit")) paged = paged.limit(nonNegative(q.get("limit"), "limit"));
        Set<String> visible = visibleFields(env, model);
        List<String> cols = columns(q.get("fields"), visible);
        Map<String, Object> kw = queryKw(paged);
        Object over = CrudMethods.invoke(env, model, "search_read", List.of(), domain, cols, kw);
        List<Map<String, Object>> records;
        if (over != CrudMethods.PASSTHROUGH) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> overridden = (List<Map<String, Object>>) over;
            records = overridden;
        } else {
            records = new ArrayList<>();
            for (int id : env.search(model, paged)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", id);
                for (String f : cols) row.put(f, env.read(model, id, f));
                records.add(row);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("length", records.size());
        out.put("total", total);
        out.put("generation", env.reg.generation);
        out.put("fields", filterFields(ModelIntrospector.fieldsGet(env.reg, model), visible));
        out.put("chatter", env.reg.model(model) != null
                && env.reg.model(model).mixins().contains("mail.thread"));
        return json(200, out);
    }

    private WebApp.Response callKw(String body) {
        Map<String, Object> req = Json.object(body);
        String model = String.valueOf(req.get("model") == null ? "" : req.get("model"));
        String method = String.valueOf(req.get("method") == null ? "" : req.get("method"));
        if (model.isBlank() || method.isBlank())
            throw new IllegalArgumentException("model and method are required");
        if (manager.current().model(model) == null)
            throw new IllegalArgumentException("unknown model: " + model);
        List<?> args = req.get("args") instanceof List<?> l ? l : List.of();
        Map<String, Object> kwargs = req.get("kwargs") instanceof Map<?, ?> m
                ? Json.object(Json.stringify(m)) : Map.of();
        int uid = uidOf(req.get("uid"));
        try {
            Env env = env(uid, req.get("context"));
            if (metaAdmin != null && MetaModelDefs.isDeclarationModel(model)) {
                String mode = switch (method) {
                    case "create" -> "create";
                    case "write" -> "write";
                    case "unlink" -> "unlink";
                    default -> "read";
                };
                if (acl != null && env.uid != Env.SUPERUSER_ID)
                    acl.checkModel(env, model, mode);
                MetaAdmin.RpcOutcome outcome = metaAdmin.handleRpc(model, method, args, kwargs);
                if (outcome != MetaAdmin.PASSTHROUGH) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("result", outcome.result());
                    out.put("generation", outcome.generation());
                    return json(200, out);
                }
            }
            Object result = dispatch(env, model, method, args, kwargs);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", result);
            out.put("generation", manager.generation());
            return json(200, out);
        } catch (AccessError e) {
            return json(403, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(400, Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private WebApp.Response onchange(String body) {
        Map<String, Object> req = Json.object(body == null || body.isBlank() ? "{}" : body);
        String model = req.get("model") == null ? "" : String.valueOf(req.get("model"));
        if (model.isBlank() || manager.current().model(model) == null)
            return json(400, Map.of("error", "unknown model: " + model));
        Map<String, Object> values = req.get("values") instanceof Map<?, ?> m
                ? Json.object(Json.stringify(m)) : Map.of();
        Map<String, Object> spec = req.get("field_onchange") instanceof Map<?, ?> m
                ? Json.object(Json.stringify(m)) : Map.of();
        String field = req.get("field_name") == null ? "" : String.valueOf(req.get("field_name"));
        int uid = uidOf(req.get("uid"));
        try {
            Env env = env(uid, req.get("context"));
            checkModelRead(env, model);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", onchange.evaluate(env, model, values, field, spec));
            out.put("generation", manager.generation());
            return json(200, out);
        } catch (AccessError e) {
            return json(403, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(400, Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private Object dispatch(Env env, String model, String method, List<?> args,
                            Map<String, Object> kw) throws Exception {
        return switch (method) {
            case "create" -> {
                Object over = CrudMethods.invoke(env, model, method, List.of(), map(args, 0));
                yield over == CrudMethods.PASSTHROUGH ? env.create(model, map(args, 0)) : over;
            }
            case "write" -> {
                List<Integer> ids = ints(args, 0);
                Object over = CrudMethods.invoke(env, model, method, ids, ids, map(args, 1));
                if (over == CrudMethods.PASSTHROUGH) env.write(model, ids, map(args, 1));
                yield true;
            }
            case "unlink" -> {
                List<Integer> ids = ints(args, 0);
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                if (over == CrudMethods.PASSTHROUGH) env.unlink(model, ids);
                yield true;
            }
            case "read" -> {
                List<Integer> ids = ints(args, 0);
                List<String> fields = strings(args.size() > 1 ? args.get(1) : kw.get("fields"));
                Object over = CrudMethods.invoke(env, model, method, ids, ids, fields);
                if (over != CrudMethods.PASSTHROUGH) yield over;
                List<Map<String, Object>> rows = new ArrayList<>();
                for (int id : ids) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", id);
                    for (String f : fields)
                        if (!f.equals("id")) row.put(f, env.read(model, id, f));
                    rows.add(row);
                }
                yield rows;
            }
            case "search" -> {
                Query q = queryOf(kw, args);
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.search(model, q) : over;
            }
            case "search_count" -> {
                Query q = queryOf(kw, args);
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.searchCount(model, q) : over;
            }
            case "search_read" -> {
                Query q = queryOf(kw, args);
                List<String> fields = kw.containsKey("fields") ? strings(kw.get("fields"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, fields, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.searchRead(model, q, fields) : over;
            }
            case "read_group" -> {
                Query q = queryOf(kw, args);
                List<String> groupBy = kw.containsKey("groupby") ? strings(kw.get("groupby"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                List<String> aggregates = kw.containsKey("aggregates") ? strings(kw.get("aggregates"))
                        : (args.size() > 2 ? strings(args.get(2)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        groupBy, aggregates, q.domain, kw);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.readGroup(model, q, groupBy, aggregates) : over;
            }
            case "name_get" -> {
                List<Integer> ids = ints(args, 0);
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                yield over == CrudMethods.PASSTHROUGH ? env.nameGet(model, ids) : over;
            }
            case "onchange" -> {
                Map<String, Object> vals = !args.isEmpty() && args.get(0) instanceof Map<?, ?> m
                        ? Json.object(Json.stringify(m)) : Map.of();
                String field = args.size() > 1 ? String.valueOf(args.get(1)) : "";
                Map<String, Object> spec = args.size() > 2 && args.get(2) instanceof Map<?, ?> m
                        ? Json.object(Json.stringify(m)) : Map.of();
                yield onchange.evaluate(env, model, vals, field, spec);
            }
            case "fields_get" -> visibleFields(env, model);
            case "load_menus" -> MenuService.loadMenus(env);
            case "get_action" -> args.size() >= 2 && args.get(0) instanceof String s
                    && args.get(1) instanceof Number n
                    ? ActionService.descriptor(env, s, n.intValue())
                    : ActionService.resolve(env, String.valueOf(args.isEmpty() ? "" : args.get(0)));
            case "get_view" -> ViewService.getView(env, model,
                    args.size() > 1 ? String.valueOf(args.get(1)) : "form",
                    args.size() > 2 && args.get(2) instanceof Number n ? n.intValue() : null);
            case "get_views" -> ActionService.views(env, ints(args, 0).get(0));
            default -> {
                jodoo.core.meta.Model target = env.reg.model(model);
                jodoo.core.meta.MethodKind kind = target == null
                        ? jodoo.core.meta.MethodKind.UNDECLARED : target.methodKind(method);
                if (kind == jodoo.core.meta.MethodKind.MODEL)
                    yield env.invoke(model, List.of(), method, args.toArray());
                yield env.invoke(model, ints(args, 0), method,
                        args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
            }
        };
    }

    private WebApp.Response loadViews(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = requireModel(q.get("model"));
        Env env = env(uid(q), q.get("context"));
        checkModelRead(env, model);
        Env root = root(manager, store);
        Map<String, Object> info = viewInfo(root);
        Set<String> visible = visibleFields(env, model);
        Map<String, Object> views = new LinkedHashMap<>();
        Map<String, Object> models = new LinkedHashMap<>();
        models.put(model, Map.of("fields",
                filterFields(ModelIntrospector.fieldsGet(env.reg, model), visible)));
        for (String type : csv(q.getOrDefault("views", "list,form,search"))) {
            if (!info.containsKey(type))
                throw new IllegalArgumentException("unknown view type: " + type);
            Map<String, Object> descriptor;
            try {
                descriptor = root.reg.model(IrDefs.IR_UI_VIEW) != null
                        ? ViewService.getView(root, model, type, null)
                        : Map.of("id", 0, "model", model, "type", type, "arch", "");
            } catch (IllegalArgumentException noView) {
                descriptor = Map.of("id", 0, "model", model, "type", type, "arch", "");
            }
            Map<String, Object> desc = new LinkedHashMap<>(descriptor);
            Map<String, Object> viewModels = new LinkedHashMap<>();
            viewModels.put(model, new ArrayList<>(visible));
            collectRelatedModels(env, model, visible, viewModels, models);
            desc.put("models", viewModels);
            views.put(type, desc);
        }
        Map<String, Object> fields = filterFields(ModelIntrospector.fieldsGet(env.reg, model), visible);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("views", views);
        out.put("models", models);
        out.put("fields", fields);
        out.put("generation", env.reg.generation);
        out.put("filters", defaultFilters(fields));
        out.put("groupby", defaultGroupBy(fields));
        out.put("chatter", env.reg.model(model) != null
                && env.reg.model(model).mixins().contains("mail.thread"));
        return json(200, out);
    }

    private WebApp.Response readGroup(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = requireModel(q.get("model"));
        List<String> groupBy = csv(q.get("groupby"));
        if (groupBy.isEmpty()) throw new IllegalArgumentException("groupby is required");
        Env env = env(uid(q), q.get("context"));
        checkModelRead(env, model);
        List<String> aggregates = csv(q.get("aggregates"));
        List<Map<String, Object>> groups = env.readGroup(model,
                Query.of().domain(parseDomain(q.get("domain"))), groupBy,
                aggregates);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("groups", groups);
        out.put("generation", env.reg.generation);
        out.put("fields", filterFields(ModelIntrospector.fieldsGet(env.reg, model),
                visibleFields(env, model)));
        return json(200, out);
    }

    // ---------- helpers ----------

    private String requireModel(String model) {
        if (model == null || manager.current().model(model) == null)
            throw new IllegalArgumentException("unknown model: " + model);
        return model;
    }

    private void checkModelRead(Env env, String model) {
        if (acl != null && env.uid != Env.SUPERUSER_ID)
            acl.checkModel(env, model, "read");
    }

    /** OWCS §13.1 view_descriptor.models: related models and their visible field names. */
    private void collectRelatedModels(Env env, String model, Set<String> visible,
                                      Map<String, Object> viewModels,
                                      Map<String, Object> models) {
        Map<String, Object> fields = ModelIntrospector.fieldsGet(env.reg, model);
        for (String name : visible) {
            Object raw = fields.get(name);
            if (!(raw instanceof Map<?, ?> fm)) continue;
            Object comodel = fm.get("comodel");
            if (!(comodel instanceof String rel) || env.reg.model(rel) == null) continue;
            Set<String> relVisible = visibleFields(env, rel);
            viewModels.put(rel, new ArrayList<>(relVisible));
            models.putIfAbsent(rel, Map.of("fields",
                    filterFields(ModelIntrospector.fieldsGet(env.reg, rel), relVisible)));
        }
    }

    private Set<String> visibleFields(Env env, String model) {
        return acl != null && env.uid != Env.SUPERUSER_ID
                ? acl.visibleFields(env, model) : ModelIntrospector.fieldsGet(env.reg, model).keySet();
    }

    private static Map<String, Object> filterFields(Map<String, Object> all, Set<String> visible) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : all.entrySet())
            if (visible.contains(e.getKey())) out.put(e.getKey(), e.getValue());
        return out;
    }

    private static List<String> columns(String raw, Set<String> visible) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            out.addAll(visible);
        } else {
            for (String f : csv(raw)) if (visible.contains(f)) out.add(f);
        }
        return out;
    }

    private static List<Object> parseDomain(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        Object parsed = Json.parse(raw);
        if (!(parsed instanceof List<?> l))
            throw new IllegalArgumentException("domain must be a JSON array");
        @SuppressWarnings("unchecked")
        List<Object> out = (List<Object>) l;
        return out;
    }

    private static Map<String, Object> map(List<?> args, int index) {
        if (args.size() <= index || !(args.get(index) instanceof Map<?, ?> m))
            throw new IllegalArgumentException("argument " + index + " must be an object");
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) m;
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> ints(List<?> args, int index) {
        if (args.size() <= index || !(args.get(index) instanceof List<?> l))
            throw new IllegalArgumentException("argument " + index + " must be a list");
        List<Integer> out = new ArrayList<>();
        for (Object o : l) if (o instanceof Number n) out.add(n.intValue());
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object o) {
        if (o instanceof List<?> l) return (List<Object>) l;
        Object parsed = Json.parse(Json.stringify(o));
        if (parsed instanceof List<?> l) return (List<Object>) l;
        throw new IllegalArgumentException("domain must be a list");
    }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }

    private static Map<String, Object> queryKw(Query q) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (q.order != null) out.put("order", q.order);
        if (q.offset != null) out.put("offset", q.offset);
        if (q.limit != null) out.put("limit", q.limit);
        if (q.activeTest != null) out.put("active_test", q.activeTest);
        return out;
    }

    private static Query queryOf(Map<String, Object> kw, List<?> args) {
        Query q = Query.of();
        if (kw.containsKey("domain")) q = q.domain(list(kw.get("domain")));
        else if (!args.isEmpty() && args.get(0) instanceof List<?>) q = q.domain(list(args.get(0)));
        if (kw.containsKey("order")) q = q.order(String.valueOf(kw.get("order")));
        if (kw.containsKey("limit") && kw.get("limit") instanceof Number n) q = q.limit(n.intValue());
        if (kw.containsKey("offset") && kw.get("offset") instanceof Number n) q = q.offset(n.intValue());
        return q;
    }

    private static List<Object> defaultFilters(Map<String, Object> fields) {
        List<Object> out = new ArrayList<>();
        for (String name : List.of("active", "company_id", "type", "state")) {
            if (fields.containsKey(name)) out.add(Map.of("name", name, "type", "filter"));
        }
        return out;
    }

    private static List<Map<String, Object>> defaultGroupBy(Map<String, Object> fields) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            Map<?, ?> meta = e.getValue() instanceof Map<?, ?> m ? m : Map.of();
            String type = String.valueOf(meta.get("type"));
            if (Set.of("many2one", "selection", "boolean", "date", "datetime").contains(type)) {
                Object label = meta.get("string");
                out.add(Map.of("name", e.getKey(), "string",
                        label == null ? e.getKey() : String.valueOf(label)));
                if (out.size() >= 8) break;
            }
        }
        return out;
    }

    private static int nonNegative(String raw, String name) {
        int v = Integer.parseInt(raw);
        if (v < 0) throw new IllegalArgumentException(name + " must not be negative");
        return v;
    }

    private static List<String> csv(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            Object parsed = Json.parse(trimmed);
            if (parsed instanceof List<?> l) {
                for (Object part : l) {
                    String p = String.valueOf(part).trim();
                    if (!p.isEmpty()) out.add(p);
                }
                return out;
            }
        }
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private static int uid(String query) { return uid(parseQuery(query)); }
    private static int uid(Map<String, ?> q) { return uidOf(q.get("uid")); }
    private static int uidOf(Object o) {
        if (o instanceof Number n && n.intValue() > 0) return n.intValue();
        if (o instanceof String s) {
            try {
                int v = Integer.parseInt(s.trim());
                if (v > 0) return v;
            } catch (NumberFormatException ignored) { }
        }
        return Env.SUPERUSER_ID;
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> out = new LinkedHashMap<>();
        if (query == null || query.isBlank()) return out;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            if (k.isEmpty()) continue;
            try {
                out.put(URLDecoder.decode(k, StandardCharsets.UTF_8.name()),
                        URLDecoder.decode(v, StandardCharsets.UTF_8.name()));
            } catch (UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        return out;
    }

    private static WebApp.Response json(int status, Object value) {
        return new WebApp.Response(status, "application/json; charset=utf-8", Json.stringify(value));
    }
}
