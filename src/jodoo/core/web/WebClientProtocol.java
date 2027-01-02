package jodoo.core.web;

import jodoo.core.orm.CrudMethods;
import jodoo.core.store.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.expr.Values;
import jodoo.core.ir.ActionService;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.ReportService;
import jodoo.core.ir.ServerActionService;
import jodoo.core.ir.ViewIrCompiler;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelDefs;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.release.Release;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Odoo-style webclient endpoints: session, action loading and dataset services.
 *
 * <p>All endpoints evaluate through {@link Env} with the caller's uid and the
 * attached {@link AccessControl}, so model ACLs, field groups and record rules
 * are enforced identically to JSON-RPC. Read-only IR descriptors are read via
 * an internal root environment and then filtered by the caller's permissions.</p>
 */
public final class WebClientProtocol {
    public static final String VERSION = Release.VERSION;

    private final RegistryManager manager;
    private final Store store;
    private final ModuleManager modules;
    private final AccessControl acl;
    private final OnchangeService onchange;
    private final MetaAdmin metaAdmin;
    private final MethodDispatcher dispatcher;
    private final ModuleMetaAdmin moduleMetaAdmin;
    /** Per-uid active company selection, mirroring Odoo's session allowed_company_ids. */
    private final Map<Integer, Integer> sessionCompany = new ConcurrentHashMap<>();

    public WebClientProtocol(RegistryManager manager, Store store, ModuleManager modules,
                             AccessControl acl) {
        if (manager == null || store == null || modules == null)
            throw new IllegalArgumentException("manager, store and modules are required");
        this.manager = manager;
        this.store = store;
        this.modules = modules;
        this.acl = acl;
        this.onchange = new OnchangeService(manager, store, acl);
        this.dispatcher = new MethodDispatcher(acl, this.onchange);
        this.metaAdmin = manager.current().model(MetaModelDefs.IR_MODEL) == null
                ? null : new MetaAdmin(manager, store,
                        jodoo.core.orm.EnvRecordOps.factory(manager, store));
        this.moduleMetaAdmin = manager.current().model(IrModuleDefs.IR_MODULE_MODULE) == null
                ? null : new ModuleMetaAdmin(manager, store, modules);
    }

    public WebApp.Response handle(String method, String path, String query, String body) {
        if (path != null && path.startsWith("/web/dataset/call_kw/")) {
            return "POST".equalsIgnoreCase(method)
                    ? safe(() -> callKwPath(path, body)) : methodNotAllowed();
        }
        if (path != null && path.startsWith("/web/dataset/call_button/")) {
            return "POST".equalsIgnoreCase(method)
                    ? safe(() -> callButtonPath(path, body)) : methodNotAllowed();
        }
        return switch (path == null ? "" : path) {
            case "/web/session" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> sessionPost(body)) : safe(() -> sessionGet(query));
            case "/web/session/get_session_info" -> readOnly(method, () -> sessionGet(query));
            case "/web/session/switch_company" -> "POST".equalsIgnoreCase(method)
                    ? safe(() -> switchCompany(body)) : methodNotAllowed();
            case "/web/webclient/version_info" -> readOnly(method, () -> json(200, versionInfoPayload()));
            case "/web/webclient/load_menus" -> readOnly(method, () -> loadMenus(query));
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
            return error(403, e.getMessage(), "odoo.exceptions.AccessError");
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage(), "odoo.exceptions.ValidationError");
        } catch (Exception e) {
            return error(400, e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "odoo.exceptions.UserError");
        }
    }

    /** Odoo JSON error envelope: {error: {code, message, data: {name, message, arguments, debug}}}. */
    private static WebApp.Response error(int status, String message, String exceptionName) {
        String text = message == null ? "Unknown error" : message;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("name", exceptionName == null ? "odoo.exceptions.UserError" : exceptionName);
        data.put("message", text);
        data.put("arguments", List.of());
        data.put("debug", "");
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", status);
        err.put("message", text);
        err.put("data", data);
        return json(status, Map.of("error", err));
    }

    private Env env(int uid) throws Exception {
        Env base = Env.bootstrap(manager.current(), store, uid, acl, manager.bootstrapLedger());
        Integer selected = sessionCompany.get(uid);
        return selected == null ? base : base.withContext(Map.of("allowed_company_ids", List.of(selected)));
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
        if ("switch_company".equals(action)) return switchCompany(body);
        if (!"get_session".equals(action))
            throw new IllegalArgumentException("unsupported session action: " + action);
        return json(200, session(uidOf(req.get("uid"))));
    }

    /** Odoo session company switch: validates res.users.company_ids and never changes uid. */
    private WebApp.Response switchCompany(String body) throws Exception {
        Map<String, Object> req = Json.object(body);
        int uid = uidOf(req.get("uid"));
        Object raw = req.get("company_id");
        if (!(raw instanceof Number n) || n.intValue() <= 0)
            throw new IllegalArgumentException("company_id must be a positive number");
        int target = n.intValue();
        Env root = root(manager, store);
        List<Integer> allowed = allowedCompanyIds(root, uid);
        if (!allowed.contains(target))
            throw new IllegalArgumentException("company is not allowed for the current user: " + target);
        sessionCompany.put(uid, target);
        return json(200, session(uid));
    }

    private static final int DEFAULT_ACTIVE_IDS_LIMIT = 20000;
    private static final int DEFAULT_MAX_FILE_UPLOAD_SIZE = 128 * 1024 * 1024;
    private static final int MAX_AVATAR_BASE64 = 256 * 1024;

    /** Normalizes res.partner.image_1920 into a CSP-safe image source, or null. */
    public static String safeAvatar(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.length() > MAX_AVATAR_BASE64 + 64) return null;
        String base64 = value;
        String mime = null;
        if (value.startsWith("data:image/")) {
            int comma = value.indexOf(',');
            if (comma < 0) return null;
            String meta = value.substring("data:image/".length(), comma);
            if (!meta.matches("(?:png|jpeg|jpg|gif|webp);base64")) return null;
            mime = meta.substring(0, meta.indexOf(';'));
            base64 = value.substring(comma + 1);
        } else if (value.startsWith("/web/content/") || value.startsWith("/web/image/")) {
            return value.matches("/web/(?:content|image)/[A-Za-z0-9_?=&./-]+") ? value : null;
        }
        if (base64.isEmpty() || base64.length() > MAX_AVATAR_BASE64
                || !base64.matches("[A-Za-z0-9+/=\\r\\n]+")) return null;
        byte[] bytes;
        try { bytes = java.util.Base64.getMimeDecoder().decode(base64); }
        catch (IllegalArgumentException e) { return null; }
        if (mime == null) {
            if (bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 'P'
                    && bytes[2] == 'N' && bytes[3] == 'G') mime = "png";
            else if (bytes.length >= 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8
                    && bytes[2] == (byte) 0xff) mime = "jpeg";
            else if (bytes.length >= 4 && bytes[0] == 'G' && bytes[1] == 'I'
                    && bytes[2] == 'F' && bytes[3] == '8') mime = "gif";
            else if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I'
                    && bytes[2] == 'F' && bytes[3] == 'F' && bytes[8] == 'W'
                    && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') mime = "webp";
            else return null;
        }
        return "data:image/" + mime + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes);
    }

    private Map<String, Object> versionInfoPayload() {
        Map<String, Object> out = new LinkedHashMap<>();
        releaseFields(out);
        return out;
    }

    private static void releaseFields(Map<String, Object> out) {
        out.put("product", Release.PRODUCT);
        out.put("edition", Release.EDITION);
        out.put("version", Release.VERSION);
        out.put("codename", Release.CODENAME);
        out.put("server_version", Release.VERSION);
        out.put("server_version_info", Release.VERSION_INFO);
        out.put("server_serie", Release.SERIE);
    }

    public Map<String, Object> session(int uid) throws Exception {
        Env root = root(manager, store);
        List<Integer> allowedCompanies = allowedCompanyIds(root, uid);
        Integer selectedCompany = sessionCompany.get(uid);
        if (selectedCompany != null && !allowedCompanies.contains(selectedCompany)) {
            sessionCompany.remove(uid);
            selectedCompany = null;
        }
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
        boolean hasUser = false;
        String name = null, login = null, lang = null, tz = null, avatar = null;
        Integer companyId = null, partnerId = null;
        boolean share = true;
        Model userModel = root.reg.model(ResDefs.RES_USERS);
        if (userModel != null) {
            List<String> wanted = existingFields(root, ResDefs.RES_USERS,
                    "name", "login", "company_id", "partner_id", "share", "lang", "tz",
                    "image_1920");
            for (Map<String, Object> row : root.searchRead(ResDefs.RES_USERS,
                    List.of(List.of("id", "=", uid)), wanted)) {
                hasUser = true;
                if (row.get("name") != null) name = String.valueOf(row.get("name"));
                if (row.get("login") != null) login = String.valueOf(row.get("login"));
                if (row.get("lang") != null) lang = String.valueOf(row.get("lang"));
                if (row.get("tz") != null) tz = String.valueOf(row.get("tz"));
                if (row.get("image_1920") instanceof String image)
                    avatar = safeAvatar(image);
                if (row.get("share") != null) share = Values.bool(row.get("share"));
                if (row.get("partner_id") instanceof Number n) partnerId = n.intValue();
                if (row.get("company_id") instanceof Number n) companyId = n.intValue();
                if (name != null) user.put("name", name);
                if (login != null) user.put("login", login);
                if (companyId != null) user.put("company_id", companyId);
                if (partnerId != null) user.put("partner_id", partnerId);
                break;
            }
        }
        if (name == null) name = "Administrator";
        if (login == null) login = "admin";
        user.put("name", name);
        user.put("login", login);
        boolean superuser = uid == Env.SUPERUSER_ID;
        boolean internal = superuser;
        boolean system = superuser;
        boolean admin = superuser;
        boolean isPublic = false;
        boolean isRegularUser = hasXmlid(root, "base.group_user_regular")
                && GroupService.hasGroup(root, uid, "base.group_user_regular");
        Map<String, Object> groups = new LinkedHashMap<>();
        if (hasUser && !superuser) {
            boolean hasGroupXmlids = hasXmlid(root, "base.group_user");
            internal = hasGroupXmlids ? GroupService.hasGroup(root, uid, "base.group_user") : !share;
            system = hasXmlid(root, "base.group_system")
                    && GroupService.hasGroup(root, uid, "base.group_system");
            admin = hasXmlid(root, "base.group_erp_manager")
                    && GroupService.hasGroup(root, uid, "base.group_erp_manager");
            isPublic = hasXmlid(root, "base.group_public")
                    ? GroupService.hasGroup(root, uid, "base.group_public") : false;
            if (root.reg.model(ResDefs.RES_GROUPS) != null
                    && userModel != null && userModel.fields.containsKey("all_group_ids")) {
                Object rawGroups = root.read(ResDefs.RES_USERS, uid, "all_group_ids");
                for (int gid : Values.idsOf(rawGroups)) {
                    String xmlid = null;
                    try { xmlid = XmlIds.externalId(root, ResDefs.RES_GROUPS, gid); }
                    catch (Exception ignored) { /* groups without an external id are skipped */ }
                    if (xmlid != null && !xmlid.isBlank()) groups.put(xmlid, true);
                }
            }
        }
        groups.putIfAbsent("base.group_user", internal);
        groups.putIfAbsent("base.group_system", system);
        groups.putIfAbsent("base.group_erp_manager", admin);
        groups.putIfAbsent("base.group_public", isPublic);
        groups.putIfAbsent("base.group_user_regular", isRegularUser);
        groups.putIfAbsent("base.group_allow_export", internal && !isPublic);
        if ((companyId != null || !allowedCompanies.isEmpty())
                && root.reg.model(ResDefs.RES_COMPANY) != null) {
            Integer effective = selectedCompany != null ? selectedCompany
                    : (companyId != null && allowedCompanies.contains(companyId) ? companyId
                    : (allowedCompanies.isEmpty() ? companyId : allowedCompanies.get(0)));
            companyId = effective;
            if (companyId != null) user.put("company_id", companyId);
            List<String> companyFields = existingFields(root, ResDefs.RES_COMPANY,
                    "name", "currency_id");
            Map<String, Object> c = new LinkedHashMap<>();
            for (Map<String, Object> row : root.searchRead(ResDefs.RES_COMPANY,
                    List.of(List.of("id", "=", companyId)), companyFields)) {
                c.put("name", row.get("name"));
                c.put("currency_id", row.get("currency_id"));
                break;
            }
            company.put("id", companyId);
            company.put("name", c.get("name"));
            company.put("currency_id", c.get("currency_id"));
        }
        out.put("user", user);
        out.put("company", company);
        out.put("name", name);
        out.put("login", login);
        out.put("username", login);
        out.put("avatar", avatar);
        out.put("partner_id", partnerId);
        if (companyId != null) out.put("company_id", companyId);
        String language = lang != null && !lang.isBlank() ? lang : "en_US";
        Map<String, Object> userContext = new LinkedHashMap<>();
        userContext.put("lang", language);
        userContext.put("uid", uid);
        if (companyId != null) userContext.put("allowed_company_ids", List.of(companyId));
        if (tz != null && !tz.isBlank()) userContext.put("tz", tz);
        out.put("user_context", userContext);
        out.put("is_system", system);
        out.put("is_admin", admin);
        out.put("is_public", isPublic);
        out.put("is_internal_user", internal);
        out.put("is_regular_user", isRegularUser);
        out.put("registry_hash", registryHash());
        Map<String, Object> partnerInfo = partnerInfo(root, partnerId);
        out.put("partner_display_name", partnerInfo.get("display_name"));
        out.put("partner_write_date", partnerInfo.get("write_date"));
        out.put("quick_login", false);
        out.put("device_salt", sha256Hex("jodoo:" + out.get("db") + ":" + manager.generation()));
        out.put("support_url", "https://www.jodoo.com/support");
        out.put("web.base.url", "http://localhost:8080");
        out.put("test_mode", false);
        out.put("profile_session", null);
        out.put("profile_collectors", Map.of());
        out.put("profile_params", Map.of());
        out.put("translation_hash", sha256Hex("jodoo:i18n:" + language).substring(0, 16));
        out.put("active_ids_limit", DEFAULT_ACTIVE_IDS_LIMIT);
        out.put("max_file_upload_size", DEFAULT_MAX_FILE_UPLOAD_SIZE);
        out.put("home_action_id", null);
        out.put("view_info", viewInfo(root));
        out.put("groups", groups);
        out.put("currencies", currencies(root));
        out.put("user_settings", Map.of());
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("lang", language);
        bundle.put("debug", "");
        out.put("bundle_params", bundle);
        if (internal) {
            out.put("show_effect", true);
            out.put("user_companies",
                    userCompanies(root, uid, companyId, allowedCompanies));
        }
        releaseFields(out);
        return out;
    }

    private String registryHash() {
        List<String> names = new ArrayList<>(manager.current().models.keySet());
        Collections.sort(names);
        StringBuilder seed = new StringBuilder().append(manager.generation()).append(':');
        for (String name : names) seed.append(name).append(',');
        return sha256Hex(seed.toString()).substring(0, 16);
    }

    private static String sha256Hex(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return hex.toString();
        } catch (NoSuchAlgorithmException missing) {
            return Integer.toHexString(raw.hashCode());
        }
    }

    private static Map<String, Object> partnerInfo(Env root, Integer partnerId) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (partnerId == null || root.reg.model(ResDefs.RES_PARTNER) == null) return out;
        List<String> fields = existingFields(root, ResDefs.RES_PARTNER,
                "display_name", "name", "write_date");
        for (Map<String, Object> row : root.searchRead(ResDefs.RES_PARTNER,
                List.of(List.of("id", "=", partnerId)), fields)) {
            Object display = row.get("display_name");
            if (display == null) display = row.get("name");
            out.put("display_name", display);
            out.put("write_date", row.get("write_date"));
            break;
        }
        return out;
    }

    private static boolean hasXmlid(Env env, String xmlid) {
        try { return env.ref(xmlid) != null; }
        catch (Exception missing) { return false; }
    }

    private static List<String> existingFields(Env env, String model, String... names) {
        Model m = env.reg.model(model);
        List<String> out = new ArrayList<>();
        if (m == null) return out;
        for (String name : names) if (m.fields.containsKey(name)) out.add(name);
        return out;
    }

    private static Map<String, Object> currencies(Env root) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (root.reg.model(ResDefs.RES_CURRENCY) == null) return out;
        List<String> fields = existingFields(root, ResDefs.RES_CURRENCY,
                "name", "symbol", "position", "decimal_places", "rounding");
        for (Map<String, Object> row : root.searchRead(ResDefs.RES_CURRENCY, List.of(), fields)) {
            Object id = row.get("id");
            if (id == null) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            for (String f : fields) entry.put(f, row.get(f));
            out.put(String.valueOf(id), entry);
        }
        return out;
    }

    /** Companies a uid may activate: res.users.company_ids, falling back to company_id. */
    private static List<Integer> allowedCompanyIds(Env root, int uid) {
        Map<String, Object> user = root.store.get(ResDefs.RES_USERS, uid);
        List<Integer> ids = user == null ? List.of() : Values.idsOf(user.get("company_ids"));
        if (ids.isEmpty() && user != null) ids = Values.idsOf(user.get("company_id"));
        if (ids.isEmpty() && uid == Env.SUPERUSER_ID && root.reg.model(ResDefs.RES_COMPANY) != null) {
            List<Integer> all = new ArrayList<>();
            for (Map<String, Object> row : root.searchRead(ResDefs.RES_COMPANY, List.of(), List.of("id")))
                if (row.get("id") instanceof Number n) all.add(n.intValue());
            ids = all;
        }
        return List.copyOf(new LinkedHashSet<>(ids));
    }

    private static Map<String, Object> userCompanies(Env root, int uid,
                                                     Integer currentCompanyId,
                                                     List<Integer> allowedIds) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> allowed = new LinkedHashMap<>();
        Map<Integer, Map<String, Object>> all = new LinkedHashMap<>();
        Set<Integer> allowedSet = new LinkedHashSet<>(allowedIds);
        if (root.reg.model(ResDefs.RES_COMPANY) != null) {
            List<String> fields = existingFields(root, ResDefs.RES_COMPANY,
                    "name", "currency_id", "sequence", "child_ids", "parent_id");
            for (Map<String, Object> row : root.searchRead(ResDefs.RES_COMPANY, List.of(), fields)) {
                if (!(row.get("id") instanceof Number n)) continue;
                int id = n.intValue();
                Map<String, Object> company = companyDescriptor(row, true);
                all.put(id, company);
                if (allowedSet.contains(id)) allowed.put(String.valueOf(id), company);
            }
        }
        Map<String, Object> disallowedAncestors = new LinkedHashMap<>();
        for (Integer id : allowedSet) {
            Set<Integer> seen = new LinkedHashSet<>();
            Integer cursor = id;
            while (cursor != null && seen.add(cursor)) {
                Map<String, Object> row = all.get(cursor);
                if (row == null) break;
                Object parent = row.get("parent_id");
                cursor = parent instanceof Number n ? n.intValue()
                        : (parent instanceof List<?> list && !list.isEmpty()
                            && list.get(0) instanceof Number pn ? pn.intValue() : null);
                if (cursor != null && !allowedSet.contains(cursor) && all.containsKey(cursor))
                    disallowedAncestors.put(String.valueOf(cursor),
                            companyDescriptor(all.get(cursor), false));
            }
        }
        out.put("current_company", currentCompanyId);
        out.put("allowed_company_ids", currentCompanyId == null ? List.of() : List.of(currentCompanyId));
        out.put("allowed_companies", allowed);
        out.put("disallowed_ancestor_companies", disallowedAncestors);
        out.put("companies", allowed);
        return out;
    }

    private static Map<String, Object> companyDescriptor(Map<String, Object> row, boolean withCurrency) {
        Map<String, Object> company = new LinkedHashMap<>();
        company.put("id", row.get("id"));
        company.put("name", row.get("name"));
        company.put("sequence", row.get("sequence") != null ? row.get("sequence") : 10);
        company.put("child_ids", row.get("child_ids") != null ? row.get("child_ids") : List.of());
        company.put("parent_id", row.get("parent_id"));
        if (withCurrency && row.containsKey("currency_id"))
            company.put("currency_id", row.get("currency_id"));
        return company;
    }

    /** JWC-VIEW-001: authoritative open view-type domain from ir.ui.view. */
    private Map<String, Object> viewInfo(Env root) {
        return ViewService.viewInfo(root);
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
        boolean virtual = root.reg.model(ResDefs.RES_USERS) == null
                || root.store.get(ResDefs.RES_USERS, uid) == null;
        if (virtual) {
            Map<String, Object> synthetic = profilePayload(root, uid);
            for (String key : values.keySet())
                if (PROFILE_FIELDS.contains(key)) synthetic.put(key, values.get(key));
            return json(200, synthetic);
        }
        root.write(ResDefs.RES_USERS, List.of(uid), values);
        return json(200, profilePayload(root, uid));
    }

    private Map<String, Object> profilePayload(Env root, int uid) throws Exception {
        boolean hasUser = root.reg.model(ResDefs.RES_USERS) != null
                && root.store.get(ResDefs.RES_USERS, uid) != null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uid", uid);
        out.put("id", uid);
        for (String field : PROFILE_FIELDS) {
            if (hasUser) out.put(field, root.read(ResDefs.RES_USERS, uid, field));
            else out.put(field, virtualProfileValue(field));
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        if (root.reg.model(ResDefs.RES_USERS) != null) {
            Map<String, Object> all = ModelIntrospector.fieldsGet(root.reg, ResDefs.RES_USERS);
            for (String field : PROFILE_FIELDS)
                if (all.get(field) != null) fields.put(field, all.get(field));
        }
        if (fields.isEmpty() || !hasUser) {
            for (String field : PROFILE_FIELDS)
                fields.putIfAbsent(field, Map.of("type", "char",
                        "string", FieldDef.humanize(field), "readonly", !PROFILE_EDITABLE.contains(field)));
        }
        out.put("fields", fields);
        try {
            Map<String, Object> view = ViewService.getView(root, ResDefs.RES_USERS, "form", null);
            out.put("arch", view.get("arch"));
            out.put("ir", view.get("ir"));
        } catch (IllegalArgumentException missing) {
            StringBuilder arch = new StringBuilder("<form><sheet><group>");
            for (String field : PROFILE_FIELDS)
                arch.append("<field name=\"").append(field).append("\"/>");
            arch.append("</group></sheet></form>");
            out.put("arch", arch.toString());
            out.put("ir", null);
        }
        return out;
    }

    /** Defaults for the virtual superuser identity when no res.users row is installed. */
    private static Object virtualProfileValue(String field) {
        return switch (field) {
            case "name" -> "Administrator";
            case "login" -> "admin";
            case "lang" -> "en_US";
            case "tz" -> "UTC";
            default -> "";
        };
    }

    /** JWC-MENU-001: Odoo /web/webclient/load_menus endpoint returning the web_menus map. */
    private WebApp.Response loadMenus(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        Env env = env(uid(q));
        if (env.reg.model(IrDefs.IR_UI_MENU) == null) return json(200, Map.of());
        String debug = q.get("debug");
        boolean debugMode = debug != null && !debug.isBlank()
                && !"0".equals(debug) && !"false".equalsIgnoreCase(debug);
        return json(200, MenuService.loadWebMenus(env, debugMode));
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
        return json(200, descriptor);
    }

    /** OWS §13.2 action_load_result: numeric id, dotted xmlid or action path. */
    private Map<String, Object> resolveActionRef(Env root, String ref, String preferredModel) {
        List<String> actionModels = ActionService.actionModels(root);
        if (preferredModel != null && !preferredModel.isBlank()) {
            if (!ActionService.isActionModel(root, preferredModel))
                throw new IllegalArgumentException("unknown action model: " + preferredModel);
            return ActionService.descriptor(root, preferredModel, parseIntId(ref, preferredModel));
        }
        if (ref.matches("\\d+") || ref.matches("-\\d+")) {
            int id = parseIntId(ref, "action");
            if (root.reg.model(IrDefs.IR_ACTIONS_ACTIONS) != null) {
                Map<String, Object> base = root.store.get(IrDefs.IR_ACTIONS_ACTIONS, id);
                if (base != null) {
                    String type = String.valueOf(base.get("type"));
                    if (ActionService.isActionModel(root, type))
                        return ActionService.descriptor(root, type, id);
                }
            }
            for (String model : actionModels)
                if (root.store.get(model, id) != null)
                    return ActionService.descriptor(root, model, id);
            throw new IllegalArgumentException("missing action: " + ref);
        }
        if (ref.contains(",")) {
            String[] parsed = Values.parseReference(ref);
            if (!ActionService.isActionModel(root, parsed[0]))
                throw new IllegalArgumentException("unknown action model: " + parsed[0]);
            return ActionService.descriptor(root, parsed[0], Integer.parseInt(parsed[1]));
        }
        if (ref.contains(".")) return ActionService.resolve(root, ref);
        for (String model : actionModels) {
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

    /** OWS §13.2 action_breadcrumbs_result: one display_name or error entry per controller. */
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
        Map<String, Object> cleaned = ActionService.cleanDescriptor(caller, result);
        return cleaned == null ? json(200, false) : json(200, cleaned);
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
        Map<String, Object> kw = paged.keywordArgs();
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

    private WebApp.Response callKwPath(String path, String body) throws Exception {
        String rest = path.substring("/web/dataset/call_kw/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1)
            return error(400, "model and method are required", "odoo.exceptions.ValidationError");
        String model = URLDecoder.decode(rest.substring(0, slash), StandardCharsets.UTF_8.name());
        String method = URLDecoder.decode(rest.substring(slash + 1), StandardCharsets.UTF_8.name());
        Map<String, Object> req = Json.object(body == null || body.isBlank() ? "{}" : body);
        return callKw(model, method, req);
    }

    /**
     * Routes ir.module* lifecycle buttons from the Applications catalog to
     * {@link ModuleMetaAdmin}. Only system administrators may enable or disable addons.
     */
    private Object moduleRpc(Env env, String model, String method, List<?> args) throws Exception {
        if (moduleMetaAdmin == null || !IrModuleDefs.isIrModuleModel(model)) return null;
        if (!Set.of("button_immediate_install", "button_immediate_uninstall",
                "button_immediate_upgrade", "button_install", "button_uninstall",
                "button_upgrade", "all_dependencies").contains(method)) return null;
        Env root = root(manager, store);
        boolean allowed = env.uid == Env.SUPERUSER_ID
                || (hasXmlid(root, "base.group_system")
                    && GroupService.hasGroup(root, env.uid, "base.group_system"));
        if (!allowed)
            throw new AccessError(model, "write", env.uid, List.of("base.group_system"));
        if ("button_immediate_uninstall".equals(method) && !args.isEmpty()) {
            Object first = args.get(0);
            List<?> ids = first instanceof List<?> l ? l : List.of(first);
            if (!ids.isEmpty()) {
                Object name = env.read(IrModuleDefs.IR_MODULE_MODULE,
                        ((Number) ids.get(0)).intValue(), "name");
                if ("base".equals(name) || "web".equals(name))
                    throw new IllegalArgumentException("core module cannot be disabled: " + name);
            }
        }
        ModuleMetaAdmin.RpcOutcome outcome = moduleMetaAdmin.handleRpc(env, model, method, args);
        return outcome.handled() ? outcome.result() : null;
    }

    /** JWC-ACTION-008: POST /web/dataset/call_button/<model>/<method> invokes a button method. */
    private WebApp.Response callButtonPath(String path, String body) throws Exception {
        String rest = path.substring("/web/dataset/call_button/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1)
            return error(400, "model and method are required", "odoo.exceptions.ValidationError");
        String model = URLDecoder.decode(rest.substring(0, slash), StandardCharsets.UTF_8.name());
        String method = URLDecoder.decode(rest.substring(slash + 1), StandardCharsets.UTF_8.name());
        Map<String, Object> req = Json.object(body == null || body.isBlank() ? "{}" : body);
        try {
            if (manager.current().model(model) == null)
                throw new IllegalArgumentException("unknown model: " + model);
            List<?> args = req.get("args") instanceof List<?> l ? l : List.of();
            Map<String, Object> kwargs = req.get("kwargs") instanceof Map<?, ?> m
                    ? new LinkedHashMap<>(Json.object(Json.stringify(m))) : new LinkedHashMap<>();
            int uid = uidOf(req.get("uid"));
            // Odoo RPC context is environment metadata, never a method keyword argument.
            Object rawContext = kwargs.containsKey("context")
                    ? kwargs.remove("context") : req.get("context");
            Env env = env(uid, rawContext);
            Object moduleResult = moduleRpc(env, model, method, args);
            Object result = moduleResult != null ? moduleResult
                    : dispatcher.dispatch(env, model, method, args, kwargs);
            Map<String, Object> cleaned = ActionService.cleanDescriptor(env, result);
            return cleaned == null ? json(200, false) : json(200, cleaned);
        } catch (AccessError e) {
            return error(403, e.getMessage(), "odoo.exceptions.AccessError");
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage(), "odoo.exceptions.ValidationError");
        } catch (Exception e) {
            return error(400, e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "odoo.exceptions.UserError");
        }
    }

    private WebApp.Response callKw(String body) {
        Map<String, Object> req = Json.object(body);
        return callKw(null, null, req);
    }

    private WebApp.Response callKw(String pathModel, String pathMethod, Map<String, Object> req) {
        String model = pathModel != null && !pathModel.isBlank() ? pathModel
                : String.valueOf(req.get("model") == null ? "" : req.get("model"));
        String method = pathMethod != null && !pathMethod.isBlank() ? pathMethod
                : String.valueOf(req.get("method") == null ? "" : req.get("method"));
        try {
            if (model.isBlank() || method.isBlank())
                throw new IllegalArgumentException("model and method are required");
            if (manager.current().model(model) == null)
                throw new IllegalArgumentException("unknown model: " + model);
            List<?> args = req.get("args") instanceof List<?> l ? l : List.of();
            Map<String, Object> kwargs = req.get("kwargs") instanceof Map<?, ?> m
                    ? new LinkedHashMap<>(Json.object(Json.stringify(m))) : new LinkedHashMap<>();
            int uid = uidOf(req.get("uid"));
            Object rawContext = kwargs.containsKey("context")
                    ? kwargs.remove("context") : req.get("context");
            Env env = env(uid, rawContext);
            if (metaAdmin != null && MetaModelDefs.isDeclarationModel(model)) {
                String mode = switch (method) {
                    case "create" -> "create";
                    case "write" -> "write";
                    case "unlink", "web_unlink" -> "unlink";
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
            Object moduleResult = moduleRpc(env, model, method, args);
            Object result = moduleResult != null ? moduleResult
                    : dispatcher.dispatch(env, model, method, args, kwargs);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("result", result);
            out.put("generation", manager.generation());
            return json(200, out);
        } catch (AccessError e) {
            return error(403, e.getMessage(), "odoo.exceptions.AccessError");
        } catch (IllegalArgumentException e) {
            return error(400, e.getMessage(), "odoo.exceptions.ValidationError");
        } catch (Exception e) {
            return error(400, e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "odoo.exceptions.UserError");
        }
    }

    private WebApp.Response onchange(String body) {
        Map<String, Object> req = Json.object(body == null || body.isBlank() ? "{}" : body);
        String model = req.get("model") == null ? "" : String.valueOf(req.get("model"));
        if (model.isBlank() || manager.current().model(model) == null)
            return error(400, "unknown model: " + model, "odoo.exceptions.ValidationError");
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
            return error(403, e.getMessage(), "odoo.exceptions.AccessError");
        } catch (Exception e) {
            return error(400, e.getClass().getSimpleName() + ": " + e.getMessage(),
                    "odoo.exceptions.UserError");
        }
    }

    private WebApp.Response loadViews(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = requireModel(q.get("model"));
        Env env = env(uid(q), forwardViewContext(q.get("context")));
        checkModelRead(env, model);
        Env root = root(manager, store);
        Map<String, Object> info = viewInfo(root);
        Set<String> visible = visibleFields(env, model);
        boolean toolbar = flag(q, "toolbar");
        boolean loadFilters = flag(q, "load_filters");
        boolean mobile = flag(q, "mobile");
        boolean debug = flag(q, "debug");
        Integer actionId = intOption(q, "action_id");
        Integer embeddedActionId = intOption(q, "embedded_action_id");
        Integer embeddedParentResId = intOption(q, "embedded_parent_res_id");
        Integer customViewId = intOption(q, "view_id");
        Map<String, Integer> customByType = new LinkedHashMap<>();
        if (customViewId != null) {
            if (root.reg.model(IrDefs.IR_UI_VIEW) == null)
                throw new IllegalArgumentException("missing view: " + customViewId);
            Map<String, Object> row = root.store.get(IrDefs.IR_UI_VIEW, customViewId);
            if (row == null)
                throw new IllegalArgumentException("missing view: " + customViewId);
            if (!model.equals(String.valueOf(row.get("model"))))
                throw new IllegalArgumentException("view " + customViewId + " does not belong to " + model);
            if ("extension".equals(String.valueOf(row.get("mode"))))
                throw new IllegalArgumentException("view " + customViewId + " must be a primary view");
            String customType = String.valueOf(row.get("type"));
            if (!info.containsKey(customType))
                throw new IllegalArgumentException("unknown view type: " + customType);
            customByType.put(customType, customViewId);
        }
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("toolbar", toolbar);
        options.put("load_filters", loadFilters);
        options.put("mobile", mobile);
        options.put("debug", debug);
        if (actionId != null) options.put("action_id", actionId);
        if (embeddedActionId != null) options.put("embedded_action_id", embeddedActionId);
        if (embeddedParentResId != null) options.put("embedded_parent_res_id", embeddedParentResId);
        Map<String, Object> views = new LinkedHashMap<>();
        Map<String, Object> models = new LinkedHashMap<>();
        models.put(model, Map.of("fields",
                filterFields(ModelIntrospector.fieldsGet(env.reg, model), visible)));
        List<String> requestedTypes = new ArrayList<>(csv(q.getOrDefault("views", "list,form,search")));
        for (String customType : customByType.keySet())
            if (!requestedTypes.contains(customType)) requestedTypes.add(customType);
        for (String type : requestedTypes) {
            if (!info.containsKey(type))
                throw new IllegalArgumentException("unknown view type: " + type);
            Integer explicitId = customByType.get(type);
            Map<String, Object> descriptor;
            try {
                descriptor = root.reg.model(IrDefs.IR_UI_VIEW) != null
                        ? ViewService.getView(root, model, type, explicitId)
                        : Map.of("id", 0, "model", model, "type", type, "arch", "");
            } catch (IllegalArgumentException noView) {
                descriptor = Map.of("id", 0, "model", model, "type", type, "arch", "");
            }
            Map<String, Object> desc = new LinkedHashMap<>(descriptor);
            String arch = desc.get("arch") instanceof String a ? a : "";
            if (arch.isBlank()) {
                arch = fallbackArch(type, visible);
                desc.put("arch", arch);
                desc.put("ir", ViewIrCompiler.compile(arch));
            }
            if (explicitId != null) desc.put("custom_view_id", explicitId);
            Map<String, Object> viewModels = new LinkedHashMap<>();
            viewModels.put(model, new ArrayList<>(visible));
            collectRelatedModels(env, model, visible, viewModels, models);
            desc.put("models", viewModels);
            if ("search".equals(type) && loadFilters) {
                List<Map<String, Object>> ir = irFilters(env, model, actionId, embeddedActionId,
                        embeddedParentResId);
                desc.put("irFilters", ir);
                desc.put("filters", ir);
            }
            views.put(type, desc);
        }
        Map<String, Object> fields = filterFields(ModelIntrospector.fieldsGet(env.reg, model), visible);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("views", views);
        out.put("models", models);
        if (toolbar) out.put("toolbar", toolbar(env, model, views.keySet()));
        out.put("options", options);
        out.put("fields", fields);
        out.put("generation", env.reg.generation);
        out.put("filters", defaultFilters(fields));
        out.put("groupby", defaultGroupBy(fields));
        out.put("chatter", env.reg.model(model) != null
                && env.reg.model(model).mixins().contains("mail.thread"));
        return json(200, out);
    }

    /** Synthesizes a usable arch from visible field metadata when no ir.ui.view exists. */
    private static String fallbackArch(String type, java.util.Collection<String> visible) {
        int limit = "form".equals(type) ? 12 : 8;
        StringBuilder arch = new StringBuilder("<").append(type).append(">");
        if ("form".equals(type)) arch.append("<sheet><group>");
        int count = 0;
        for (String field : visible) {
            if (count >= limit) break;
            if ("id".equals(field) || "__last_update".equals(field)) continue;
            arch.append("<field name=\"").append(field.replace("\"", "&quot;")).append("\"/>");
            count++;
        }
        if ("form".equals(type)) arch.append("</group></sheet>");
        return arch.append("</").append(type).append(">").toString();
    }

    /** JWC-VIEW-004: only context.lang and *_view_ref keys reach the backend view loader. */
    private static Object forwardViewContext(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Object parsed = Json.parse(raw);
            if (!(parsed instanceof Map<?, ?> m)) return null;
            Map<String, Object> kept = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) {
                String key = String.valueOf(e.getKey());
                if ("lang".equals(key) || key.endsWith("_view_ref"))
                    kept.put(key, e.getValue());
            }
            return kept.isEmpty() ? null : kept;
        } catch (RuntimeException bad) {
            return null;
        }
    }

    private static Integer intOption(Map<String, String> q, String key) {
        String raw = q.get(key);
        if (raw == null || raw.isBlank()) return null;
        try { return Integer.valueOf(raw.trim()); }
        catch (NumberFormatException bad) {
            throw new IllegalArgumentException("invalid " + key + ": " + raw);
        }
    }

    private static boolean flag(Map<String, String> q, String key) {
        String raw = q.get(key);
        if (raw == null) return false;
        String v = raw.trim().toLowerCase(java.util.Locale.ROOT);
        return "1".equals(v) || "true".equals(v) || "yes".equals(v) || "on".equals(v);
    }

    /** JWC-VIEW-003: per-view toolbar map (context actions and print bindings). */
    private Map<String, Object> toolbar(Env env, String model, Set<String> viewTypes) {
        List<Map<String, Object>> actions = ActionService.bindings(env, model, "action");
        List<Map<String, Object>> reports = ActionService.bindings(env, model, "report");
        Map<String, Object> out = new LinkedHashMap<>();
        for (String type : viewTypes) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("action", actions);
            entry.put("report", reports);
            out.put(type, entry);
        }
        return out;
    }

    /** JWC-VIEW-008: scoped ir.filters records for the search view when load_filters is set. */
    private List<Map<String, Object>> irFilters(Env env, String model, Integer actionId,
                                                Integer embeddedActionId, Integer embeddedParentResId) {
        if (env.reg.model("ir.filters") == null) return List.of();
        List<String> wanted = existingFields(env, "ir.filters", "name", "is_default", "domain",
                "context", "sort", "user_ids", "action_id", "embedded_action_id",
                "embedded_parent_res_id", "model_id", "user_id");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead("ir.filters",
                List.of(List.of("model_id", "=", model)), wanted)) {
            if (row.get("model_id") != null && !model.equals(String.valueOf(row.get("model_id"))))
                continue;
            if (!matchesScope(row.get("action_id"), actionId)
                    || !matchesScope(row.get("embedded_action_id"), embeddedActionId)
                    || !matchesScope(row.get("embedded_parent_res_id"), embeddedParentResId))
                continue;
            out.add(row);
        }
        return out;
    }

    private static boolean matchesScope(Object raw, Integer expected) {
        if (expected == null || raw == null) return true;
        try { return Integer.valueOf(String.valueOf(raw).trim()).equals(expected); }
        catch (NumberFormatException ignored) { return false; }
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

    /** OWS §13.1 view_descriptor.models: related models and their visible field names. */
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
