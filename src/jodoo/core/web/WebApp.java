package jodoo.core.web;

import jodoo.core.store.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AttachmentFilestore;
import jodoo.core.ir.AttachmentService;
import jodoo.core.ir.AttachmentServing;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleState;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Backend web layer serving the Odoo-style {@code web} addon and installed addon assets.
 *
 * <p>Every JSON response is derived from the current immutable {@code Registry}
 * generation and evaluated through {@link Env} with the caller's uid, so the
 * model, field and record access rules apply identically to the web app and to
 * JSON-RPC. Static assets are pure JDK text with no external references.</p>
 */
public final class WebApp {
    public record Response(int status, String contentType, String body, byte[] raw,
                           Map<String, String> headers) {
        public Response(int status, String contentType, String body, byte[] raw) {
            this(status, contentType, body, raw, Map.of());
        }

        public Response(int status, String contentType, String body) {
            this(status, contentType, body, null);
        }

        /** Exact response bytes; binary addon assets bypass UTF-8 decoding. */
        public byte[] bytes() {
            return raw != null ? raw : body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static final String HTML = "text/html; charset=utf-8";
    private static final String CSS = "text/css; charset=utf-8";
    private static final String JS = "application/javascript; charset=utf-8";
    private static final String XML = "application/xml; charset=utf-8";
    private static final String JSON_TYPE = "application/json; charset=utf-8";
    /** Progressive shell response header matching apps/web-client nativeFallback. */
    public static final String SHELL_HEADER = "X-WebClient-Shell";
    public static final String SHELL_VALUE = "jodoo";
    private static final String CSP = "default-src 'self'; style-src 'self'; script-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; frame-ancestors 'self'";
    private static final Map<String, String> SHELL_HEADERS = Map.of(
            "Content-Security-Policy", CSP,
            SHELL_HEADER, SHELL_VALUE,
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "no-store");
    private static final Map<String, String> STATIC_HEADERS = Map.of(
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "no-cache");
    private static final Map<String, String> API_HEADERS = Map.of(
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "no-store",
            SHELL_HEADER, SHELL_VALUE);
    /** Error responses keep CSP, nosniff and no-store so hostile bodies are never cached or sniffed. */
    private static final Map<String, String> ERROR_HEADERS = Map.of(
            "Content-Security-Policy", CSP,
            "X-Content-Type-Options", "nosniff",
            "Cache-Control", "no-store");
    final RegistryManager manager;
    private final Store store;
    private final ModuleManager modules;
    final AccessControl acl;
    private final AttachmentFilestore filestore;
    private final WebClientProtocol protocol;

    public WebApp(RegistryManager manager, Store store, ModuleManager modules, AccessControl acl) {
        this(manager, store, modules, acl, null);
    }

    /** Like {@link #WebApp(RegistryManager, Store, ModuleManager, AccessControl)}, with attachment filestore. */
    public WebApp(RegistryManager manager, Store store, ModuleManager modules, AccessControl acl,
                  AttachmentFilestore filestore) {
        if (manager == null || store == null || modules == null)
            throw new IllegalArgumentException("manager, store and modules are required");
        this.manager = manager;
        this.store = store;
        this.modules = modules;
        this.acl = acl;
        this.filestore = filestore;
        this.protocol = new WebClientProtocol(manager, store, modules, acl);
    }

    public ModuleManager modules() { return modules; }

    public WebApp(RegistryManager manager, Store store, ModuleManager modules) {
        this(manager, store, modules,
                manager.current().model(AclDefs.IR_MODEL_ACCESS) != null
                        ? new jodoo.core.ir.AclService() : null);
    }

    /** Handles a web-app route; returns 404 for unknown paths and 405 for non-read methods. */
    public Response handle(String method, String path, String query) {
        return handle(method, path, query, null);
    }

    /** Handles a web-app route with an optional POST body for dataset and session calls. */
    public Response handle(String method, String path, String query, String body) {
        if (!"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method)
                && !"POST".equalsIgnoreCase(method))
            return withHeaders(json(405, Map.of("error", "method not allowed")), path);
        try {
            if (modules.info(WebBackend.NAME).state() != ModuleState.INSTALLED)
                return withHeaders(json(404, Map.of("error", "web module is not installed")), path);
        } catch (IllegalArgumentException notRegistered) {
            return withHeaders(json(404, Map.of("error", "web module is not installed")), path);
        }
        Response response = switch (path == null ? "" : path) {
            case "/web", "/web/" -> readOnly(method, () -> new Response(200, HTML, SsrRenderer.render(this, query)));
            case "/web/app.css" -> readOnly(method, () -> new Response(200, CSS, WebBackend.css()));
            case "/web/app.js" -> readOnly(method, () -> new Response(200, JS, WebBackend.js()));
            case "/web/wasm/domain.wasm" -> readOnly(method, () -> new Response(200,
                    "application/wasm", "", AddonPackage.bytes(WebBackend.NAME,
                            "static/wasm/" + jodoo.core.web.wasm.WasmKernelGenerator.FILE)));
            case "/web/apps" -> readOnly(method, () -> json(200, apps(env(uid(query)))));
            case "/web/bootstrap" -> readOnly(method, () -> json(200, bootstrap(env(uid(query)))));
            case "/web/view" -> readOnly(method, () -> view(query));
            case "/web/session", "/web/profile", "/web/action/load", "/web/action/run",
                 "/web/action/load_breadcrumbs", "/web/action/bindings", "/web/action/report",
                 "/web/dataset/search_read",
                 "/web/dataset/call_kw", "/web/dataset/onchange", "/web/dataset/load_views",
                 "/web/dataset/read_group"
                    -> protocol.handle(method, path, query, body);
            default -> path != null && path.startsWith("/report/")
                    ? protocol.report(method, path, query)
                    : path != null && ("/web/content".equals(path)
                    || path.startsWith("/web/content/"))
                    ? content(method, path, query, body)
                    : path != null && path.startsWith(AssetPipeline.QWEB_ROUTE)
                        ? qwebTemplates(method, path)
                    : path != null && path.startsWith("/web/assets/")
                        ? assetBundle(method, path, query)
                        : path != null && path.startsWith("/web/sdk/")
                            ? manifestAsset(method, path, "/web/sdk/", "static/sdk/")
                        : path != null && path.startsWith("/web/runtime/")
                            ? manifestAsset(method, path, "/web/runtime/", "static/runtime/")
                        : path != null && path.startsWith("/web/esm/")
                            ? esmBundle(method, path) : addonAsset(method, path);
        };
        return withHeaders(response, path);
    }

    /** Applies shell, static asset and API headers consistently across all web routes. */
    private static Response withHeaders(Response response, String path) {
        if (response.status() >= 400)
            return new Response(response.status(), response.contentType(), response.body(),
                    response.raw(), ERROR_HEADERS);
        String p = path == null ? "" : path;
        Map<String, String> headers = ("/web".equals(p) || "/web/".equals(p))
                ? SHELL_HEADERS
                : p.startsWith("/web/sdk/") || p.startsWith("/web/runtime/")
                    || p.startsWith("/web/esm/")
                    || p.equals("/web/app.js") || p.equals("/web/app.css")
                    || p.equals("/web/wasm/domain.wasm") || p.startsWith("/web/addons/")
                        ? STATIC_HEADERS : API_HEADERS;
        if (p.startsWith("/web/content") || p.startsWith("/web/assets/") || p.startsWith("/web/esm/")
                || p.startsWith(AssetPipeline.QWEB_ROUTE) || p.startsWith("/report/")) {
            Map<String, String> merged = new java.util.LinkedHashMap<>(headers);
            merged.putAll(response.headers());
            headers = merged;
        }
        return new Response(response.status(), response.contentType(), response.body(),
                response.raw(), headers);
    }

    /** Serves Odoo-style QWeb asset bundles with content-addressed versions. */
    private Response assetBundle(String method, String path, String query) {
        String rest = path.substring("/web/assets/".length());
        String[] parts = rest.split("/");
        if (parts.length != 2 && parts.length != 3)
            return json(404, Map.of("error", "unknown asset bundle"));
        Map<String, String> q = parseQuery(query);
        boolean debugAssets = "assets".equals(q.get("debug"));
        try {
            List<AssetPipeline.Directive> records = assetRecords(parts[0]);
            AssetPipeline.Bundle bundle = AssetPipeline.resolve(modules, parts[0], records);
            if (parts.length == 2) {
                if (!"manifest.json".equals(parts[1]))
                    return json(404, Map.of("error", "unknown asset bundle"));
                Map<String, AssetAttachmentService.Ref> compiled = ensureCompiled(bundle, debugAssets);
                return readOnly(method, () -> {
                    Map<String, Object> descriptor = new java.util.LinkedHashMap<>(bundle.descriptor());
                    Map<String, Object> urls = new LinkedHashMap<>();
                    Map<String, Object> refs = new LinkedHashMap<>();
                    for (Map.Entry<String, AssetAttachmentService.Ref> e : compiled.entrySet()) {
                        urls.put(e.getKey(), e.getValue().url());
                        refs.put(e.getKey(), e.getValue().descriptor());
                    }
                    descriptor.put("compiled", urls);
                    descriptor.put("attachments", refs);
                    descriptor.put("directives", records.stream()
                            .map(AssetPipeline.Directive::descriptor).toList());
                    return json(200, descriptor);
                });
            }
            if (parts[2].startsWith("compiled.")) {
                String kind = parts[2].substring("compiled.".length());
                AssetAttachmentService.Ref ref = ensureCompiled(bundle, debugAssets).get(kind);
                if (ref == null) return json(404, Map.of("error", "unknown compiled asset"));
                String checksum = q.get("checksum");
                if (checksum != null && !checksum.equals(ref.checksum()))
                    return json(404, Map.of("error", "stale compiled asset checksum"));
                return readOnly(method, () -> {
                    AttachmentServing.Content attachment = AssetAttachmentService.content(
                            env(Env.SUPERUSER_ID), Env.SUPERUSER_ID, acl, ref.id(), filestore);
                    return new Response(200, "css".equals(kind) ? CSS : JS, "",
                            attachment.bytes(),
                            Map.of("ETag", "\"" + ref.checksum() + "\"",
                                    "X-Content-Type-Options", "nosniff",
                                    "Cache-Control", "public, max-age=31536000, immutable"));
                });
            }
            String[] file = parts[2].split("\\.");
            if (file.length != 2 || !file[0].matches("[0-9]+"))
                return json(404, Map.of("error", "invalid asset reference"));
            int index = Integer.parseInt(file[0]);
            String content = AssetPipeline.content(bundle, parts[1], index, file[1]);
            if (content == null)
                return json(404, Map.of("error", "unknown asset"));
            String contentType = "css".equals(file[1]) ? CSS
                    : "xml".equals(file[1]) ? XML : JS;
            return readOnly(method, () -> new Response(200, contentType, content, null,
                    Map.of("ETag", "\"" + bundle.version() + "\"",
                            "X-Content-Type-Options", "nosniff",
                            "Cache-Control", "public, max-age=31536000, immutable")));
        } catch (IllegalArgumentException e) {
            return json(400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(500, Map.of("error", "asset bundle unavailable"));
        }
    }

    /** Materializes compiled attachments only for routes that need them. */
    private Map<String, AssetAttachmentService.Ref> ensureCompiled(AssetPipeline.Bundle bundle,
                                                                   boolean debugAssets) throws Exception {
        return AssetAttachmentService.ensure(env(Env.SUPERUSER_ID), bundle, filestore, debugAssets);
    }

    /** Concatenates QWeb/OWL templates without minification for the client template library. */
    private Response qwebTemplates(String method, String path) {
        String version = path.substring(AssetPipeline.QWEB_ROUTE.length());
        if (version.contains("/") || !version.matches("[a-f0-9]{16}"))
            return json(404, Map.of("error", "unknown qweb bundle"));
        try {
            List<AssetPipeline.Directive> records = assetRecords(AssetPipeline.BACKEND);
            AssetPipeline.Bundle bundle = AssetPipeline.resolve(modules, AssetPipeline.BACKEND, records);
            if (!bundle.version().equals(version))
                return json(404, Map.of("error", "stale qweb bundle"));
            String templates = AssetBundleCompiler.qweb(bundle);
            return readOnly(method, () -> new Response(200, XML, templates, null,
                    Map.of("ETag", "\"" + version + "\"",
                            "X-Content-Type-Options", "nosniff",
                            "Cache-Control", "public, max-age=31536000, immutable")));
        } catch (IllegalArgumentException e) {
            return json(400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(500, Map.of("error", "qweb bundle unavailable"));
        }
    }

    /** Serves a declared JS asset of the web.assets_backend manifest bundle. */
    private Response manifestAsset(String method, String path, String prefix, String dir) {
        String file = path.substring(prefix.length());
        if (file.isEmpty() || file.contains("/") || file.contains(".."))
            return json(404, Map.of("error", "unknown asset"));
        List<AssetPipeline.Directive> records = assetRecords(AssetPipeline.BACKEND);
        AssetPipeline.Bundle bundle = AssetPipeline.resolve(modules, AssetPipeline.BACKEND, records);
        int index = bundle.indexOf(WebBackend.NAME, dir + file, "js");
        if (index < 0)
            return json(404, Map.of("error", "unknown asset"));
        String content = AssetPipeline.content(bundle, bundle.version(), index, "js");
        if (content == null)
            return json(404, Map.of("error", "unknown asset"));
        return readOnly(method, () -> new Response(200, JS, content));
    }

    /** Collects all active ir.asset records associated with a bundle request. */
    private List<AssetPipeline.Directive> assetRecords(String bundle) {
        try {
            List<Map<String, Object>> rows = env(Env.SUPERUSER_ID).searchRead(IrDefs.IR_ASSET,
                    List.of(List.of("bundle", "=", bundle), List.of("active", "=", true)),
                    List.of("name", "bundle", "directive", "path", "target", "sequence", "active"));
            List<AssetPipeline.Directive> out = new ArrayList<>();
            for (Map<String, Object> row : rows) {
                String directive = String.valueOf(row.getOrDefault("directive", "append"));
                if (!IrDefs.ASSET_DIRECTIVES.contains(directive)) continue;
                String path = String.valueOf(row.getOrDefault("path", ""));
                String target = String.valueOf(row.getOrDefault("target", ""));
                Object seq = row.get("sequence");
                int sequence = seq instanceof Number n ? n.intValue() : 10;
                out.add(new AssetPipeline.Directive(bundle, directive, path,
                        "null".equals(target) ? "" : target, sequence, true));
            }
            return out;
        } catch (Exception unavailable) {
            return List.of();
        }
    }

    /** Serves generated ES-module bundles and the AMD-to-ESM bridge from ir.attachment. */
    private Response esmBundle(String method, String path) {
        return readOnly(method, () -> {
            Map<String, EsModuleAttachmentService.Ref> refs = EsModuleAttachmentService.ensure(
                    env(Env.SUPERUSER_ID), modules, filestore);
            String key;
            String version;
            if (EsModuleBundler.BRIDGE_ROUTE.equals(path)) {
                key = "bridge";
                version = refs.get("bridge").version();
            } else {
                String rest = path.substring("/web/esm/".length());
                String[] parts = rest.split("/");
                if (parts.length != 2 || !parts[1].matches("[a-f0-9]{16}\\.js"))
                    return json(404, Map.of("error", "unknown ES module bundle"));
                key = parts[0];
                version = parts[1].substring(0, 16);
                if (!EsModuleBundler.BUNDLES.containsKey(key)
                        || !version.equals(refs.get(key).version()))
                    return json(404, Map.of("error", "unknown ES module bundle"));
            }
            int id = refs.get(key).id();
            AttachmentServing.Content content = EsModuleAttachmentService.content(
                    env(Env.SUPERUSER_ID), Env.SUPERUSER_ID, acl, id, filestore);
            return new Response(200, JS, "", content.bytes(),
                    Map.of("ETag", "\"" + version + "\"",
                            "X-Content-Type-Options", "nosniff",
                            "Cache-Control", "public, max-age=31536000, immutable"));
        });
    }

    /** Serves static assets belonging to installed addon packages under {@code addons/}. */
    private Response addonAsset(String method, String path) {
        if (path == null || !path.startsWith("/web/addons/"))
            return json(404, Map.of("error", "unknown route"));
        String rest = path.substring("/web/addons/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0) return json(404, Map.of("error", "unknown route"));
        String addon = rest.substring(0, slash);
        String relative = rest.substring(slash + 1);
        if (!relative.startsWith("static/") && !relative.equals("icons/icon.png"))
            return json(404, Map.of("error", "unknown route"));
        try {
            if (modules.info(addon).state() != ModuleState.INSTALLED
                    || !AddonPackage.exists(addon, relative))
                return json(404, Map.of("error", "unknown addon asset"));
        } catch (IllegalArgumentException e) {
            return json(404, Map.of("error", "unknown addon asset"));
        }
        String contentType = relative.endsWith(".css") ? CSS
                : relative.endsWith(".js") ? JS
                : relative.endsWith(".html") ? HTML
                : relative.endsWith(".png") ? "image/png"
                : "application/octet-stream; charset=utf-8";
        return readOnly(method, () -> relative.endsWith(".png")
                ? new Response(200, contentType, "", AddonPackage.bytes(addon, relative))
                : new Response(200, contentType, AddonPackage.text(addon, relative)));
    }

    private static Response readOnly(String method, Handler action) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                ? safe(action) : json(405, Map.of("error", "method not allowed"));
    }

    /** Serves or uploads ir.attachment content with public/token/ACL checks and optional filestore bytes. */
    private Response content(String method, String path, String query, String body) {
        if ("POST".equalsIgnoreCase(method)) {
            if (path != null && path.startsWith("/web/content/"))
                return json(405, Map.of("error", "method not allowed"));
            return safe(() -> {
                Map<String, Object> vals = jodoo.core.store.Json.object(body == null ? "" : body);
                String name = vals.get("name") == null ? null : String.valueOf(vals.get("name"));
                String datas = vals.get("datas") == null ? null : String.valueOf(vals.get("datas"));
                if (name == null || name.isBlank() || datas == null || datas.isBlank())
                    throw new IllegalArgumentException("name and base64 datas are required");
                String resModel = vals.get("res_model") == null ? null
                        : String.valueOf(vals.get("res_model"));
                Integer resId = vals.get("res_id") instanceof Number n ? n.intValue()
                        : (vals.get("res_id") instanceof String s && s.matches("[0-9]+")
                            ? Integer.parseInt(s) : null);
                String mimetype = vals.get("mimetype") == null ? null
                        : String.valueOf(vals.get("mimetype"));
                byte[] bytes;
                try {
                    bytes = java.util.Base64.getMimeDecoder().decode(datas);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("invalid base64 datas");
                }
                int id = jodoo.core.ir.AttachmentServing.upload(env(uid(query)), name,
                        resModel, resId, bytes, mimetype, filestore);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", id);
                out.put("name", name);
                out.put("url", "/web/content/" + id);
                out.put("file_size", bytes.length);
                return json(200, out);
            });
        }
        return readOnly(method, () -> {
            Map<String, String> q = parseQuery(query);
            int callerUid = "0".equals(q.get("uid")) ? 0 : uid(query);
            String rawId = path != null && path.startsWith("/web/content/")
                    ? path.substring("/web/content/".length()) : q.get("id");
            if (rawId == null || !rawId.matches("[0-9]+"))
                throw new IllegalArgumentException("invalid attachment id");
            int id = Integer.parseInt(rawId);
            AttachmentServing.Content content = AttachmentServing.resolve(
                    env(Env.SUPERUSER_ID), callerUid, acl, id, q.get("token"), filestore);
            String filename = content.filename() == null ? "attachment" : content.filename();
            filename = filename.replaceAll("[\\r\\n\"\\\\]", "_");
            boolean esm = filename.startsWith(EsModuleAttachmentService.PREFIX);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Disposition", (q.containsKey("download") ? "attachment" : "inline")
                    + "; filename=\"" + filename + "\"");
            headers.put("X-Content-Type-Options", "nosniff");
            headers.put("Cache-Control", esm
                    ? "public, max-age=31536000, immutable" : "no-store");
            if (esm) headers.put("ETag", "\"" + AttachmentService.checksum(content.bytes()) + "\"");
            return new Response(200, content.mimetype(), "", content.bytes(), headers);
        });
    }

    @FunctionalInterface
    private interface Handler { Response get() throws Exception; }

    private static Response safe(Handler action) {
        try {
            return action.get();
        } catch (AccessError e) {
            return json(403, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            return json(400, Map.of("error", e.getMessage()));
        } catch (Exception e) {
            return json(400, Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    public Env env(int uid) throws Exception {
        return Env.bootstrap(manager.current(), store, uid, acl, manager.bootstrapLedger());
    }

    Map<String, Object> apps(Env env) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uid", env.uid);
        out.put("generation", manager.generation());
        Set<String> visibleNames = null;
        if (env.reg.model(IrModuleDefs.IR_MODULE_MODULE) != null) {
            visibleNames = new java.util.LinkedHashSet<>();
            for (Map<String, Object> row : env.searchRead(IrModuleDefs.IR_MODULE_MODULE,
                    List.of(), List.of("name")))
                visibleNames.add(String.valueOf(row.get("name")));
        }
        Map<String, Object> menus = env.reg.model(IrDefs.IR_UI_MENU) != null
                ? MenuService.loadMenus(env) : null;
        List<Object> list = new ArrayList<>();
        for (ModuleInfoLike info : moduleEntries()) {
            ModuleManifest m = info.manifest();
            if (!m.application || !info.installed()) continue;
            if (visibleNames != null && !visibleNames.contains(m.name)) continue;
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", m.name);
            entry.put("summary", m.summary);
            entry.put("shortDesc", m.shortDesc);
            entry.put("category", m.category);
            entry.put("icon", AddonPackage.exists(m.name, "icons/icon.png")
                    ? "/web/addons/" + m.name + "/icons/icon.png"
                    : m.category.toLowerCase().replace(' ', '-'));
            entry.put("author", m.author);
            entry.put("license", m.license);
            entry.put("version", m.version);
            entry.put("menuId", launcherMenuId(env, menus, m.name));
            list.add(entry);
        }
        out.put("apps", list);
        return out;
    }

    /** Immutable snapshot of one installed module entry from the catalog. */
    private record ModuleInfoLike(ModuleManifest manifest, boolean installed) {}

    private List<ModuleInfoLike> moduleEntries() {
        List<ModuleInfoLike> out = new ArrayList<>();
        for (var info : modules.modules())
            out.add(new ModuleInfoLike(modules.manifest(info.name()),
                    info.state() == ModuleState.INSTALLED));
        return out;
    }

    private Object launcherMenuId(Env env, Map<String, Object> menus, String appName) throws Exception {
        if (env.reg.model(XmlIds.MODEL) != null) {
            var ref = XmlIds.find(env, WebBackend.XMLID_MENU);
            if (ref != null && WebBackend.NAME.equals(appName)) return ref.resId();
            var appMenu = XmlIds.find(env, appName + ".menu_" + appName);
            if (appMenu != null) return appMenu.resId();
        }
        if (menus == null) return null;
        @SuppressWarnings("unchecked")
        Map<String, Object> all = (Map<String, Object>) menus.get("menus");
        if (all == null) return null;
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) all.get("root");
        if (root == null) return null;
        @SuppressWarnings("unchecked")
        List<Object> children = (List<Object>) root.get("children");
        if (children == null || children.isEmpty()) return null;
        for (Object cid : children) {
            @SuppressWarnings("unchecked")
            Map<String, Object> node = (Map<String, Object>) all.get(String.valueOf(cid));
            if (node != null && appName.equalsIgnoreCase(String.valueOf(node.get("name"))))
                return node.get("id");
        }
        return children.get(0);
    }

    Map<String, Object> bootstrap(Env env) throws Exception {
        Map<String, Object> out = apps(env);
        out.put("menus", env.reg.model(IrDefs.IR_UI_MENU) != null ? MenuService.loadMenus(env) : Map.of());
        List<AssetPipeline.Directive> records = assetRecords(AssetPipeline.BACKEND);
        out.put("assets", AssetPipeline.addonAssetDescriptors(modules, records));
        AssetPipeline.Bundle backend = AssetPipeline.resolve(modules, AssetPipeline.BACKEND, records);
        out.put("qweb", backend.qwebUrl());
        Map<String, AssetAttachmentService.Ref> compiled = ensureCompiled(backend, false);
        Map<String, Object> compiledOut = new LinkedHashMap<>();
        for (Map.Entry<String, AssetAttachmentService.Ref> e : compiled.entrySet())
            compiledOut.put(e.getKey(), e.getValue().url());
        out.put("compiled", compiledOut);
        Map<String, EsModuleAttachmentService.Ref> esm = EsModuleAttachmentService.ensure(
                env(Env.SUPERUSER_ID), modules, filestore);
        Map<String, Object> esmOut = new LinkedHashMap<>();
        esmOut.put("bridge", esm.get("bridge").descriptor());
        Map<String, Object> bundles = new LinkedHashMap<>();
        for (Map.Entry<String, EsModuleAttachmentService.Ref> e : esm.entrySet())
            if (!"bridge".equals(e.getKey())) bundles.put(e.getKey(), e.getValue().descriptor());
        esmOut.put("bundles", bundles);
        out.put("esm", esmOut);
        return out;
    }

    private Response view(String query) throws Exception {
        Map<String, String> q = parseQuery(query);
        String model = q.get("model");
        if (model == null || model.isBlank() || manager.current().model(model) == null)
            throw new IllegalArgumentException("unknown model: " + model);
        String viewType = q.get("view_type");
        if (viewType == null || !IrDefs.VIEW_TYPES.contains(viewType))
            throw new IllegalArgumentException("unknown view type: " + viewType);
        Integer viewId = null;
        if (q.containsKey("view_id") && !q.get("view_id").isBlank())
            viewId = Integer.parseInt(q.get("view_id"));
        Env env = env(uid(query));
        if (acl != null && env.uid != Env.SUPERUSER_ID)
            acl.checkModel(env, model, "read");
        // System view descriptors are read as root; the caller's model/field/record
        // permissions are enforced explicitly above and on the returned field map.
        Env root = env(Env.SUPERUSER_ID);
        Map<String, Object> descriptor;
        if (root.reg.model(IrDefs.IR_UI_VIEW) != null) {
            try {
                descriptor = ViewService.getView(root, model, viewType, viewId);
            } catch (IllegalArgumentException noView) {
                descriptor = Map.of("model", model, "type", viewType, "arch", "");
            }
        } else {
            descriptor = Map.of("model", model, "type", viewType, "arch", "");
        }
        Map<String, Object> all = ModelIntrospector.fieldsGet(env.reg, model);
        Map<String, Object> fields = new LinkedHashMap<>();
        Set<String> visible = acl != null && env.uid != Env.SUPERUSER_ID
                ? acl.visibleFields(env, model) : all.keySet();
        for (String key : all.keySet()) if (visible.contains(key)) fields.put(key, all.get(key));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("uid", env.uid);
        out.put("generation", manager.generation());
        out.put("view", descriptor);
        out.put("fields", fields);
        return json(200, out);
    }

    static int uid(String query) {
        String raw = parseQuery(query).get("uid");
        if (raw == null || raw.isBlank()) return Env.SUPERUSER_ID;
        try {
            int v = Integer.parseInt(raw);
            return v > 0 ? v : Env.SUPERUSER_ID;
        } catch (NumberFormatException e) {
            return Env.SUPERUSER_ID;
        }
    }

    static Map<String, String> parseQuery(String query) {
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

    private static Response json(int status, Object value) {
        return new Response(status, JSON_TYPE, Json.stringify(value));
    }
}
