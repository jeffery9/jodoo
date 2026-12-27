package jodoo.core.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jodoo.core.bus.BusDefs;
import jodoo.core.bus.BusService;
import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.AgentService;
import jodoo.core.agent.AgentSkillService;
import jodoo.core.meta.FieldDef;
import jodoo.core.config.ServerConfig;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrModuleDefs;
import jodoo.core.integration.Neutralization;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.module.AddonRouter;
import jodoo.core.module.ModuleAdmin;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.expr.Values;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.Env;
import jodoo.core.orm.CsvService;
import jodoo.core.orm.I18nService;
import jodoo.core.orm.PrecisionService;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.orm.XlsxService;
import jodoo.core.res.CurrencyService;
import jodoo.core.res.ResAdmin;
import jodoo.core.meta.BootstrapLedger;
import jodoo.core.orm.CrudMethods;
import jodoo.core.store.Json;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.MemoryStore;
import jodoo.core.runtime.RegistrySync;
import jodoo.core.store.Store;
import jodoo.core.web.OnchangeService;
import jodoo.core.web.WebApp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Minimal Odoo-style JSON-RPC + online model administration over pure JDK HTTP. */
public final class RpcServer {
    /** Transport-independent HTTP reply produced by the JSON-RPC, admin, health and web handlers. */
    public record Reply(int status, String json, String contentType, byte[] raw,
                        Map<String, String> headers) {
        public Reply(int status, String json, String contentType, byte[] raw) {
            this(status, json, contentType, raw, Map.of());
        }

        public Reply(int status, String json, String contentType) {
            this(status, json, contentType, null);
        }

        public Reply(int status, String json) {
            this(status, json, "application/json; charset=utf-8");
        }

        public byte[] bytes() {
            return raw != null ? raw : json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private final RegistryManager manager;
    private final Store store;
    private final ModuleAdmin moduleAdmin;
    private final MetaAdmin metaAdmin;
    private final ModuleMetaAdmin moduleMetaAdmin;
    private final IrAdmin irAdmin;
    private final ResAdmin resAdmin;
    private final RegistrySync registrySync;
    private final AccessControl acl;
    private final WebApp webApp;
    private final AddonRouter addonRouter;
    private final OnchangeService onchange;
    private ServerConfig aiConfig = ServerConfig.defaults();
    private BusService bus;
    private int busPort;
    private long busLongPollTimeoutMillis = 30_000L;
    private SessionStore sessions;
    private String authMode = "none";
    private boolean apiTokens;
    private final TokenRateLimiter tokenLimiter = new TokenRateLimiter();
    private HttpServer server;

    public RpcServer(RegistryManager manager, Store store) {
        this(manager, store, new ModuleManager(manager, store), false);
    }

    public RpcServer(RegistryManager manager, Store store, ModuleManager modules) {
        this(manager, store, modules, false);
    }

    /** Enables ir.model meta-model introspection and record-driven schema evolution. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules, boolean metaModels) {
        this(manager, store, modules, metaModels, false);
    }

    /** Enables ir.model*, ir.ui.view, ir.ui.menu and ir.actions* infrastructure endpoints. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules,
                     boolean metaModels, boolean irModels) {
        this(manager, store, modules, metaModels, irModels, false);
    }

    /** Enables the Odoo base res.* family in addition to meta and IR infrastructure. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules,
                     boolean metaModels, boolean irModels, boolean resModels) {
        this(manager, store, modules, metaModels, irModels, resModels, null);
    }

    /** Like the full-infrastructure constructor, with an optional cross-worker registry sync. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules,
                     boolean metaModels, boolean irModels, boolean resModels,
                     RegistrySync registrySync) {
        this(manager, store, modules, metaModels, irModels, resModels, registrySync, null);
    }

    /** Full-infrastructure constructor with an optional access-control override. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules,
                     boolean metaModels, boolean irModels, boolean resModels,
                     RegistrySync registrySync, AccessControl acl) {
        this(manager, store, modules, metaModels, irModels, resModels, registrySync, acl, null);
    }

    /** Full-infrastructure constructor with an optional web application and access-control override. */
    public RpcServer(RegistryManager manager, Store store, ModuleManager modules,
                     boolean metaModels, boolean irModels, boolean resModels,
                     RegistrySync registrySync, AccessControl acl, WebApp webApp) {
        if (irModels && !metaModels)
            throw new IllegalArgumentException("IR models require meta models");
        if (resModels && !irModels)
            throw new IllegalArgumentException("res models require IR models");
        this.manager = manager;
        this.store = store;
        this.registrySync = registrySync;
        this.webApp = webApp;
        if (irModels)
            for (String name : IrModuleDefs.names())
                if (manager.current().model(name) == null)
                    throw new IllegalArgumentException("IR module model not registered: " + name);
        this.moduleAdmin = new ModuleAdmin(manager, modules);
        this.metaAdmin = metaModels ? new MetaAdmin(manager, store,
                jodoo.core.orm.EnvRecordOps.factory(manager, store)) : null;
        this.moduleMetaAdmin = irModels ? new ModuleMetaAdmin(manager, store, modules) : null;
        this.irAdmin = irModels ? new IrAdmin(manager, store) : null;
        this.resAdmin = resModels ? new ResAdmin(manager, store) : null;
        this.acl = acl != null ? acl
                : (resModels && manager.current().model(AclDefs.IR_MODEL_ACCESS) != null
                    ? new AclService() : null);
        this.addonRouter = new AddonRouter(manager, store, modules, this.acl);
        this.onchange = new OnchangeService(manager, store, this.acl);
        this.apiTokens = resModels && manager.current().model(ApiTokenService.MODEL) != null;
    }

    /** Enables Odoo-style session authentication ("user") or leaves routes open ("none"). */
    public RpcServer withAuth(SessionStore sessions, String authMode) {
        if (!"none".equals(authMode) && !"user".equals(authMode))
            throw new IllegalArgumentException("authMode must be none or user: " + authMode);
        if ("user".equals(authMode) && sessions == null)
            throw new IllegalArgumentException("SessionStore is required for authMode user");
        this.sessions = sessions;
        this.authMode = authMode;
        return this;
    }

    public RpcServer withAi(ServerConfig config) {
        if (config != null) aiConfig = config;
        return this;
    }

    /** Enables or disables bearer-token authentication; enabled by default with res models. */
    public RpcServer withApiTokens(boolean enabled) {
        apiTokens = enabled;
        return this;
    }

    public boolean apiTokensEnabled() { return apiTokens; }
    /** Read-only bounds plus failure counts for this server's hostile-input limiter. */
    public TokenRateLimiter tokenLimiter() { return tokenLimiter; }

    public String authMode() { return authMode; }
    public SessionStore sessions() { return sessions; }
    /** Returns the authenticated session uid, null when authMode is none, or -1 when unauthorized. */
    public Integer sessionUid(String cookie) { return authorize(null, cookie); }
    /** Returns the uid authenticated by a bearer token or session, null when auth is off, -1 when rejected. */
    public Integer authenticatedUid(String cookie, String authorization, String path) {
        return authorize(path, cookie, authorization);
    }
    public BusService bus() { return bus; }

    /** Enables the notification bus, registering {@code bus.bus} in the active registry. */
    public BusService enableBus() {
        if (bus == null) {
            for (ModelDef def : BusDefs.defs())
                if (manager.current().model(def.name) == null) manager.addModel(def);
            bus = new BusService(manager.current(), store);
            manager.busHook(bus);
            if (store instanceof JdbcStore jdbc) bus.withSignal(jdbc.busSignal());
        }
        return bus;
    }

    public RpcServer withBusLongPollTimeout(long millis) {
        if (millis < 0) throw new IllegalArgumentException("timeout must be >= 0");
        busLongPollTimeoutMillis = millis;
        return this;
    }

    public RpcServer withBusPort(int port) { busPort = port; return this; }
    public int busPort() { return busPort; }

    public int start(int port) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext("/jsonrpc", ex -> respond(ex,
                handleJsonRpc(body(ex), cookie(ex), ex.getRequestHeaders().getFirst("Authorization"))));
        server.createContext("/admin", ex -> respond(ex,
                handleAdmin(body(ex), cookie(ex), ex.getRequestHeaders().getFirst("Authorization"))));
        server.createContext("/health", ex -> respond(ex, handleHealth()));
        server.createContext("/longpolling", ex -> respond(ex, handleLongPoll(body(ex), cookie(ex))));
        server.createContext("/web", ex -> respond(ex, handleWeb(
                ex.getRequestMethod(), ex.getRequestURI().getPath(),
                ex.getRequestURI().getRawQuery(), body(ex), cookie(ex))));
        server.createContext("/", ex -> respond(ex, handleController(
                ex.getRequestMethod(), ex.getRequestURI().getPath(),
                ex.getRequestURI().getRawQuery(), body(ex), cookie(ex))));
        server.start();
        return server.getAddress().getPort();
    }

    public void stop() { if (server != null) server.stop(0); }

    private static String cookie(HttpExchange ex) {
        return ex.getRequestHeaders().getFirst("Cookie");
    }

    /** Serves the web application shell, assets and metadata endpoints. */
    public Reply handleWeb(String method, String path, String query) {
        return handleWeb(method, path, query, null, null);
    }

    /** Serves the web application shell, assets and protocol endpoints with an optional body. */
    public Reply handleWeb(String method, String path, String query, String body) {
        return handleWeb(method, path, query, body, null);
    }

    /** Serves web routes with session authentication when authMode is user. */
    public Reply handleWeb(String method, String path, String query, String body, String cookie) {
        if (sessions != null && path != null) {
            if ("/web/session/authenticate".equals(path))
                return authenticate(body);
            if ("/web/session/get_session_info".equals(path))
                return sessionInfo(cookie);
            if ("/web/session/destroy".equals(path))
                return destroySession(cookie);
        }
        boolean tokenLink = publicContentToken(path, query);
        Integer uid = null;
        if ("user".equals(authMode) && !tokenLink && !publicWebPath(path == null ? "" : path)) {
            uid = authorize(path, cookie);
            if (uid == null || uid < 0) return unauthorized();
        }
        if (tokenLink) query = (query == null || query.isBlank() ? "" : query + "&") + "uid=0";
        else if (uid != null)
            query = (query == null || query.isBlank() ? "" : query + "&") + "uid=" + uid;
        if (webApp == null)
            return new Reply(404, Json.stringify(Map.of("error", "web application not installed")));
        WebApp.Response r = webApp.handle(method, path, query, body);
        return new Reply(r.status(), r.body(), r.contentType(), r.raw(), r.headers());
    }

    /** Returns the authenticated uid, or null when authMode is none, or -1 when unauthorized. */
    private Integer authorize(String path, String cookie) {
        if (!"user".equals(authMode)) return null;
        SessionStore.Session s = sessions.get(SessionStore.sessionId(cookie));
        return s == null ? -1 : s.uid();
    }

    /** Resolves an R42 bearer token before falling back to session authentication. */
    private Integer authorize(String path, String cookie, String authorization) {
        if (apiTokens && authorization != null) {
            long now = System.currentTimeMillis();
            if (!tokenLimiter.allowed(authorization, now)) return -1;
            try {
                Integer uid = ApiTokenService.authenticate(new Env(manager.current(), store),
                        authorization, scopeFor(path), now);
                if (uid == null) tokenLimiter.recordFailure(authorization, now);
                else tokenLimiter.recordSuccess(authorization);
                return uid == null ? -1 : uid;
            } catch (Neutralization.NeutralizedException blocked) {
                return -1;
            }
        }
        return authorize(path, cookie);
    }

    private static String scopeFor(String path) {
        return path != null && path.startsWith("/admin")
                ? ApiTokenService.SCOPE_ADMIN : ApiTokenService.SCOPE_RPC;
    }

    private static Reply unauthorized() {
        return new Reply(401, Json.stringify(Map.of("error", "authentication required")));
    }

    /** Odoo-compatible {@code /longpolling/poll} with channel authorization and bounded wait. */
    public Reply handleLongPoll(String body, String cookie) {
        return handleLongPoll(body, cookie, busLongPollTimeoutMillis);
    }

    public Reply handleLongPoll(String body, String cookie, long maxTimeoutMillis) {
        if (bus == null) return new Reply(404, Json.stringify(Map.of("error", "bus not enabled")));
        try {
            Map<String, Object> req = Json.object(body == null ? "{}" : body);
            Map<String, Object> params = asMap(req.get("params"));
            if (params.isEmpty()) params = req;
            Integer authUid = authorize("/longpolling/poll", cookie);
            if (authUid != null) {
                if (authUid < 0) return unauthorized();
                if (params.get("uid") instanceof Number n && n.intValue() != authUid) return unauthorized();
            }
            int uid = authUid != null ? authUid : callerUid(params);
            Object rawChannels = params.get("channels");
            List<String> channels = rawChannels instanceof String s
                    ? List.of(s) : strings(rawChannels);
            long last = params.get("last") instanceof Number n ? n.longValue() : 0L;
            long timeout = params.get("timeout") instanceof Number n ? n.longValue() : 0L;
            long wait = Math.max(0L, Math.min(timeout, maxTimeoutMillis));
            Env env = new Env(manager.current(), store, uid, acl);
            CountDownLatch latch = new CountDownLatch(1);
            BusService.Subscriber waiter = new BusService.Subscriber() {
                @Override public int uid() { return uid; }
                @Override public void accept(BusService.BusMessage m) { latch.countDown(); }
            };
            bus.subscribe(waiter);
            List<BusService.BusMessage> messages;
            try {
                messages = bus.poll(env, channels, last, BusService.MAX_POLL_LIMIT);
                if (messages.isEmpty() && wait > 0) {
                    latch.await(wait, TimeUnit.MILLISECONDS);
                    messages = bus.poll(env, channels, last, BusService.MAX_POLL_LIMIT);
                }
            } finally {
                bus.unsubscribe(waiter);
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (BusService.BusMessage m : messages) out.add(m.toMap());
            return new Reply(200, Json.stringify(out));
        } catch (SecurityException e) {
            return new Reply(403, Json.stringify(Map.of("error", e.getMessage())));
        } catch (Exception e) {
            return new Reply(400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private static boolean publicContentToken(String path, String query) {
        if (path == null || !(path.equals("/web/content") || path.startsWith("/web/content/")))
            return false;
        if (query == null) return false;
        for (String part : query.split("&"))
            if (part.startsWith("token=") && part.length() > 6) return true;
        return false;
    }

    private static boolean publicWebPath(String path) {
        return path.startsWith("/web/sdk/") || path.startsWith("/web/runtime/")
                || path.startsWith("/web/wasm/") || path.startsWith("/web/addons/")
                || "/web".equals(path) || "/web/".equals(path)
                || "/web/app.css".equals(path) || "/web/app.js".equals(path)
                || "/web/view".equals(path)
                || "/web/session/authenticate".equals(path)
                || "/web/session/get_session_info".equals(path);
    }

    private Reply authenticate(String body) {
        try {
            Map<String, Object> params = asMap(Json.object(body == null ? "{}" : body).get("params"));
            String login = str(params.get("login"));
            String password = str(params.get("password"));
            if (login == null || password == null)
                return new Reply(401, Json.stringify(Map.of("error", "invalid login or password")));
            Env root = Env.bootstrap(manager.current(), store);
            int found = 0;
            if (root.store.ids("res.users") != null) {
                String needle = login.trim().toLowerCase(java.util.Locale.ROOT);
                for (int id : root.store.ids("res.users")) {
                    Object candidate = root.read("res.users", id, "login");
                    if (candidate != null && needle.equals(
                            String.valueOf(candidate).trim().toLowerCase(java.util.Locale.ROOT))) {
                        found = id;
                        break;
                    }
                }
            }
            Object encoded = found == 0 ? null : root.read("res.users", found, "password");
            if (found == 0 || !PasswordHasher.verify(password, encoded == null ? null : String.valueOf(encoded)))
                return new Reply(401, Json.stringify(Map.of("error", "invalid login or password")));
            Map<String, Object> ctx = new LinkedHashMap<>();
            ctx.put("uid", found);
            Object company = root.read("res.users", found, "company_id");
            if (company != null) ctx.put("company_id", company);
            List<Integer> companies = Values.idsOf(root.read("res.users", found, "company_ids"));
            if (!companies.isEmpty()) ctx.put("allowed_company_ids", companies);
            Object lang = params.get("lang");
            if (lang != null && !String.valueOf(lang).isBlank()) ctx.put("lang", String.valueOf(lang).trim());
            SessionStore.Session session = sessions.create(found, ctx);
            Map<String, Object> result = new LinkedHashMap<>(ctx);
            result.put("session_id", session.id());
            result.put("username", login);
            return new Reply(200, Json.stringify(Map.of("jsonrpc", "2.0", "result", result)),
                    "application/json; charset=utf-8", null,
                    Map.of("Set-Cookie", sessions.cookie(session.id())));
        } catch (Exception e) {
            return new Reply(400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private Reply sessionInfo(String cookie) {
        SessionStore.Session s = sessions.get(SessionStore.sessionId(cookie));
        if (s == null) return unauthorized();
        Map<String, Object> result = new LinkedHashMap<>(s.context());
        result.put("session_id", s.id());
        if (bus != null && busPort > 0) result.put("busPort", busPort);
        return new Reply(200, Json.stringify(Map.of("jsonrpc", "2.0", "result", result)));
    }

    private Reply destroySession(String cookie) {
        String sid = SessionStore.sessionId(cookie);
        if (sid == null || !sessions.destroy(sid)) return unauthorized();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("uid", null);
        return new Reply(200, Json.stringify(Map.of("jsonrpc", "2.0", "result", result)),
                "application/json; charset=utf-8", null, Map.of("Set-Cookie", sessions.clearCookie()));
    }

    /** Dispatches addon controller routes; returns 404 when no installed addon matches. */
    public Reply handleController(String method, String path, String query, String body) {
        return handleController(method, path, query, body, null);
    }

    /** Dispatches addon controller routes with session authentication when authMode is user. */
    public Reply handleController(String method, String path, String query, String body, String cookie) {
        Integer uid = authorize("/controller" + (path == null ? "" : path), cookie);
        if (uid != null && uid < 0) return unauthorized();
        AddonRouter.Result result = addonRouter.dispatch(method, path, query, body);
        if (result == null)
            return new Reply(404, Json.stringify(Map.of("error", "unknown route")));
        return new Reply(result.status(), result.body(), result.contentType());
    }

    public Reply handleHealth() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", manager.generation());
        out.put("models", manager.current().models.size());
        out.put("is_neutralized", Neutralization.isNeutralized(new Env(manager.current(), store)));
        return new Reply(200, Json.stringify(out));
    }

    public Reply handleJsonRpc(String body) { return handleJsonRpc(body, null, null); }

    public Reply handleJsonRpc(String body, String cookie) {
        return handleJsonRpc(body, cookie, null);
    }

    /** Handles JSON-RPC with bearer-token or session authentication and uid propagation. */
    public Reply handleJsonRpc(String body, String cookie, String authorization) {
        try {
            Map<String, Object> req = Json.object(body);
            Map<String, Object> params = asMap(req.get("params"));
            Integer authUid = authorize("/jsonrpc", cookie, authorization);
            if (authUid != null) {
                if (authUid < 0) return unauthorized();
                Map<String, Object> ctx = asMap(params.get("context"));
                if (ctx.get("uid") instanceof Number n && n.intValue() != authUid) return unauthorized();
                if (params.get("uid") instanceof Number n && n.intValue() != authUid) return unauthorized();
                Map<String, Object> context = new LinkedHashMap<>(ctx);
                context.put("uid", authUid);
                params = new LinkedHashMap<>(params);
                params.put("context", context);
                params.remove("uid");
            }
            String model = str(params.get("model"));
            String method = str(params.get("method"));
            List<?> args = params.get("args") instanceof List<?> l ? l : List.of();
            Env env = Env.bootstrap(manager.current(), store, callerUid(params), acl,
                    manager.bootstrapLedger()).withContext(asMap(params.get("context")));
            Map<String, Object> kw = new LinkedHashMap<>(asMap(params.get("kwargs")));
            if (!args.isEmpty() && args.get(args.size() - 1) instanceof Map<?, ?> m)
                kw.putAll(asMap(m));
            if (metaAdmin != null) {
                MetaAdmin.RpcOutcome outcome = metaAdmin.handleRpc(model, method, args, kw);
                if (outcome != MetaAdmin.PASSTHROUGH) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("jsonrpc", "2.0");
                    out.put("result", outcome.result());
                    out.put("generation", outcome.generation());
                    return new Reply(200, Json.stringify(out));
                }
            }
            if (irAdmin != null) {
                IrAdmin.RpcOutcome outcome = irAdmin.handleRpc(env, model, method, args);
                if (outcome.handled()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("jsonrpc", "2.0");
                    out.put("result", outcome.result());
                    out.put("generation", env.reg.generation);
                    return new Reply(200, Json.stringify(out));
                }
            }
            if (moduleMetaAdmin != null) {
                ModuleMetaAdmin.RpcOutcome outcome = moduleMetaAdmin.handleRpc(env, model, method, args);
                if (outcome.handled()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("jsonrpc", "2.0");
                    out.put("result", outcome.result());
                    out.put("generation", manager.generation());
                    return new Reply(200, Json.stringify(out));
                }
            }
            if (resAdmin != null) {
                ResAdmin.RpcOutcome outcome = resAdmin.handleRpc(env, model, method, args);
                if (outcome.handled()) {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("jsonrpc", "2.0");
                    out.put("result", outcome.result());
                    out.put("generation", env.reg.generation);
                    return new Reply(200, Json.stringify(out));
                }
            }
            Object result = dispatch(env, model, method, args, kw);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("jsonrpc", "2.0");
            out.put("result", result);
            out.put("generation", env.reg.generation);
            int capacity = result instanceof Collection<?> c
                    ? (int) Math.min(65536L, Math.max(1024L, (long) c.size() * 80L)) : 256;
            return new Reply(200, Json.stringify(out, capacity));
        } catch (Exception e) {
            return new Reply(400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    /** Odoo-style caller identity from params.context.uid (or params.uid), defaulting to superuser. */
    private static int callerUid(Map<String, Object> params) {
        Object ctx = params.get("context");
        if (ctx instanceof Map<?, ?> m && m.get("uid") instanceof Number n) return n.intValue();
        if (params.get("uid") instanceof Number n) return n.intValue();
        return Env.SUPERUSER_ID;
    }

    private Object dispatch(Env env, String model, String method, List<?> args,
                            Map<String, Object> kw) throws Exception {
        return switch (method) {
            case "search_read" -> {
                Query q = queryOf(kw, args);
                List<String> fields = kw.containsKey("fields") ? strings(kw.get("fields"))
                        : (args.size() > 1 ? strings(args.get(1)) : List.of());
                Object over = CrudMethods.invoke(env, model, method, List.of(), q.domain, fields, kw);
                yield over == CrudMethods.PASSTHROUGH ? env.searchRead(model, q, fields) : over;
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
                List<Integer> ids = ints(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                yield over == CrudMethods.PASSTHROUGH ? env.nameGet(model, ids) : over;
            }
            case "name_search" -> {
                String operator = args.size() > 3 && args.get(3) != null
                        ? str(args.get(3)) : str(kw.get("operator"));
                Object over = CrudMethods.invoke(env, model, method, List.of(),
                        str(args.get(0)), asList(args, 1),
                        args.size() > 2 ? ((Number) args.get(2)).intValue() : 0, operator);
                yield over == CrudMethods.PASSTHROUGH
                        ? env.nameSearch(model, str(args.get(0)), asList(args, 1),
                                args.size() > 2 ? ((Number) args.get(2)).intValue() : 0, operator) : over;
            }
            case "default_get" -> env.defaultGet(model, args.isEmpty() ? List.of() : strings(args.get(0)));
            case "name_create" -> env.nameCreate(model, str(args.get(0)));
            case "next_by_code" -> jodoo.core.ir.SequenceService.nextByCode(env,
                    args.isEmpty() ? str(kw.get("code")) : str(args.get(0)));
            case "next_by_id" -> jodoo.core.ir.SequenceService.nextById(env,
                    ((Number) (args.isEmpty() ? kw.get("id") : args.get(0))).intValue());
            case "precision_get", "get_precision" -> {
                Object name = kw.get("name");
                if (name == null && args.size() >= 2 && args.get(0) instanceof List<?> l && l.isEmpty())
                    name = args.get(1);
                else if (name == null && !args.isEmpty() && !(args.get(0) instanceof List<?>))
                    name = args.get(0);
                yield PrecisionService.getPrecision(env, name == null ? null : str(name));
            }
            case "onchange" -> onchange.evaluate(env, model,
                    args.isEmpty() ? Map.of() : asMap(args.get(0)),
                    args.size() > 1 ? str(args.get(1)) : null,
                    args.size() > 2 ? asMap(args.get(2)) : Map.of());
            case "send_notification" -> {
                if (bus == null || !BusDefs.BUS.equals(model))
                    throw new IllegalArgumentException("unknown method " + model + "." + method);
                List<Integer> targets = args.isEmpty() ? List.of() : ints(args.get(0));
                String notification = args.size() > 1 ? str(args.get(1)) : str(kw.get("notification"));
                yield bus.sendNotification(env, targets, notification).stream()
                        .map(BusService.BusMessage::toMap).toList();
            }
            case "browse" -> ints(args.get(0));
            case "read" -> {
                List<Integer> ids = ints(args.get(0));
                List<String> fields = args.size() > 1 ? strings(args.get(1))
                        : env.reg.model(model).fieldOrder();
                Object over = CrudMethods.invoke(env, model, method, ids, ids, fields);
                if (over != CrudMethods.PASSTHROUGH) yield over;
                yield env.read(model, ids, fields);
            }
            case "ref" -> XmlIds.ref(env, str(args.get(0))).toMap();
            case "xmlid_to_res_id" -> XmlIds.refId(env, str(args.get(0)));
            case "xmlid_to_res_model_res_id", "get_object_reference" ->
                    args.size() > 1
                            ? XmlIds.objectReference(env, str(args.get(0)) + "." + str(args.get(1)))
                            : XmlIds.objectReference(env, str(args.get(0)));
            case "get_xml_id" -> XmlIds.externalId(env, str(args.get(0)),
                    args.size() > 1 ? ((Number) args.get(1)).intValue() : 0);
            case "register_xmlid" -> XmlIds.register(env, str(args.get(0)), str(args.get(1)),
                    ((Number) args.get(2)).intValue(), args.size() > 3 && Values.bool(args.get(3))).toMap();
            case "unlink_xmlid" -> XmlIds.unlink(env, str(args.get(0)));
            case "create" -> {
                if (XmlIds.MODEL.equals(model)) yield createXmlId(env, asMap(args.get(0)));
                Object over = CrudMethods.invoke(env, model, method, List.of(), asMap(args.get(0)));
                yield over == CrudMethods.PASSTHROUGH ? env.create(model, asMap(args.get(0))) : over;
            }
            case "write" -> {
                if (XmlIds.MODEL.equals(model))
                    XmlIds.validateWrite(env, ints(args.get(0)), asMap(args.get(1)));
                List<Integer> ids = ints(args.get(0));
                Object over = XmlIds.MODEL.equals(model) ? CrudMethods.PASSTHROUGH
                        : CrudMethods.invoke(env, model, method, ids, ids, asMap(args.get(1)));
                if (over == CrudMethods.PASSTHROUGH)
                    env.write(model, ids, asMap(args.get(1)));
                yield true;
            }
            case "unlink" -> {
                List<Integer> ids = ints(args.get(0));
                Object over = CrudMethods.invoke(env, model, method, ids, ids);
                if (over == CrudMethods.PASSTHROUGH) env.unlink(model, ids);
                yield true;
            }
            case "fields_get" -> {
                Map<String, Object> all = ModelIntrospector.fieldsGet(env.reg, model, (scope, src) -> {
                    if (scope.startsWith("label:")) return I18nService.gettext(env, src);
                    String ref = scope.substring(scope.indexOf(':') + 1);
                    int dot = ref.lastIndexOf('.');
                    return dot > 0 ? I18nService.selectionLabel(env, ref.substring(0, dot),
                            ref.substring(dot + 1), src) : src;
                });
                if (acl == null || env.uid == Env.SUPERUSER_ID) yield all;
                Set<String> visible = acl.visibleFields(env, model);
                Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : all.entrySet())
                    if (visible.contains(e.getKey())) out.put(e.getKey(), e.getValue());
                yield out;
            }
            case "ai_agent_run" -> AgentService.start(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("prompt")), aiConfig).toMap();
            case "ai_agent_inspect" -> AgentLoop.inspect(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0);
            case "ai_agent_session_start" -> AgentService.startSession(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("prompt")), aiConfig,
                    str(kw.get("owner")), System.currentTimeMillis()).toMap();
            case "ai_agent_session_advance" -> AgentService.advance(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0, aiConfig,
                    str(kw.get("owner")), System.currentTimeMillis()).toMap();
            case "ai_agent_session_handoff" -> AgentService.handoff(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0, aiConfig,
                    args.size() > 1 ? str(args.get(1)) : str(kw.get("decision")),
                    args.size() > 2 ? str(args.get(2)) : str(kw.get("content")));
            case "ai_agent_session_inspect" -> AgentService.inspectSession(env,
                    args.size() > 0 ? ((Number) args.get(0)).intValue() : 0);
            case "ai_agent_skill_list" -> AgentSkillService.list(env);
            case "ai_agent_skill_describe" -> AgentSkillService.describe(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("name")));
            case "ai_agent_skill_run" -> AgentService.startSkill(env,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("skill")),
                    args.size() > 1 ? str(args.get(1)) : str(kw.get("prompt")),
                    aiConfig).toMap();
            case "csv_import" -> CsvService.importCsv(env, model,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("content")),
                    args.size() > 1 && args.get(1) != null && !str(args.get(1)).isEmpty()
                            ? str(args.get(1)).charAt(0) : ',',
                    args.size() > 2 && Values.bool(args.get(2))).toMap();
            case "csv_export" -> CsvService.exportCsv(env, model,
                    args.size() > 0 ? ints(args.get(0)) : List.of(),
                    args.size() > 1 && args.get(1) instanceof List<?> l ? strings(l) : List.of(),
                    args.size() > 2 && args.get(2) != null && !str(args.get(2)).isEmpty()
                            ? str(args.get(2)).charAt(0) : ',');
            case "xlsx_import" -> XlsxService.importXlsx(env, model,
                    args.size() > 0 ? str(args.get(0)) : str(kw.get("content")),
                    args.size() > 1 && args.get(1) != null
                            ? Values.bool(args.get(1)) : Values.bool(kw.get("dryRun"))).toMap();
            case "xlsx_export" -> XlsxService.exportXlsx(env, model,
                    args.size() > 0 ? ints(args.get(0)) : List.of(),
                    args.size() > 1 && args.get(1) instanceof List<?> l ? strings(l) : List.of());
            case "load_lang" -> I18nService.loadLang(env,
                    args.size() > 0 ? str(args.get(0)) : null,
                    args.size() > 1 ? str(args.get(1)) : null);
            case "export_terms" -> I18nService.exportTerms(env,
                    args.size() > 0 ? str(args.get(0)) : null);
            case "translate" -> I18nService.gettext(env,
                    args.size() > 0 ? str(args.get(0)) : "");
            case "currency_convert" -> CurrencyService.convert(env,
                    intArg(args, kw, 0, "from_currency", "from"),
                    intArg(args, kw, 1, "to_currency", "to"),
                    doubleArg(args, kw, 2, "amount"),
                    str(args.size() > 3 ? args.get(3) : kw.get("date")),
                    kw.containsKey("company_id") || args.size() > 4
                            ? intOrNull(args.size() > 4 ? args.get(4) : kw.get("company_id")) : null,
                    !Boolean.FALSE.equals(args.size() > 5 ? args.get(5) : kw.get("round")));
            default -> {
                jodoo.core.meta.Model target = env.reg.model(model);
                jodoo.core.meta.MethodKind kind = target == null
                        ? jodoo.core.meta.MethodKind.UNDECLARED : target.methodKind(method);
                // A declared model-level method consumes no id list: all args are method args.
                if (kind == jodoo.core.meta.MethodKind.MODEL)
                    yield env.invoke(model, List.of(), method, args.toArray());
                yield env.invoke(model, ints(args.get(0)), method,
                        args.size() > 1 ? args.subList(1, args.size()).toArray() : new Object[0]);
            }
        };
    }

    public Reply handleAdmin(String body) { return handleAdmin(body, null, null); }

    public Reply handleAdmin(String body, String cookie) {
        return handleAdmin(body, cookie, null);
    }

    /** Handles online administration; requires a superuser session or superuser admin token. */
    public Reply handleAdmin(String body, String cookie, String authorization) {
        if ("user".equals(authMode) || (apiTokens && authorization != null)) {
            Integer uid = authorize("/admin", cookie, authorization);
            if (uid == null || uid < 0 || uid != Env.SUPERUSER_ID) return unauthorized();
        }
        try {
            Map<String, Object> req = Json.object(body);
            String action = str(req.get("action"));
            if (registrySync != null) {
                Map<String, Object> syncResult = registrySync.handle(action, req);
                if (syncResult != null) return new Reply(200, Json.stringify(syncResult));
            }
            Map<String, Object> moduleResult = moduleAdmin.handle(action, req);
            if (moduleResult != null) return new Reply(200, Json.stringify(moduleResult));
            if (moduleMetaAdmin != null) {
                Map<String, Object> metaResult = moduleMetaAdmin.handle(action, req);
                if (metaResult != null) return new Reply(200, Json.stringify(metaResult));
            }
            if (metaAdmin != null) {
                Map<String, Object> metaResult = metaAdmin.handle(action, req);
                if (metaResult != null) return new Reply(200, Json.stringify(metaResult));
            }
            if (irAdmin != null) {
                Map<String, Object> irResult = irAdmin.handle(action, req);
                if (irResult != null) return new Reply(200, Json.stringify(irResult));
            }
            Map<String, Object> neutralizationResult = Neutralization.handleAdmin(
                    action, req, new Env(manager.current(), store, Env.SUPERUSER_ID));
            if (neutralizationResult != null)
                return new Reply(200, Json.stringify(neutralizationResult));
            if (resAdmin != null) {
                Map<String, Object> resResult = resAdmin.handle(action, req);
                if (resResult != null) return new Reply(200, Json.stringify(resResult));
            }
            if ("get_models".equals(action))
                return new Reply(200, Json.stringify(ModelIntrospector.models(manager)));
            if ("get_fields".equals(action)) {
                String name = str(req.get("model"));
                Model m = manager.current().model(name);
                if (m == null) throw new IllegalArgumentException("unknown model " + name);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("generation", manager.generation());
                out.put("model", name);
                out.put("abstract", m.abstractModel);
                out.put("mixins", m.mixins());
                out.put("fields", ModelIntrospector.fieldMeta(m));
                return new Reply(200, Json.stringify(out));
            }
            Registry reg = switch (action) {
                case "add_model" -> {
                    ModelDef.Builder b = ModelDef.define("dyn", str(req.get("model")));
                    if (req.containsKey("rec_name")) b.recName(str(req.get("rec_name")));
                    if (Boolean.TRUE.equals(req.get("abstract")) || Boolean.TRUE.equals(req.get("mixin")))
                        b.abstractModel(true);
                    if (req.containsKey("inherit"))
                        b.inherit(strings(req.get("inherit")).toArray(String[]::new));
                    for (Map.Entry<String, Object> ie : asMap(req.get("inherits")).entrySet())
                        b.inherits(ie.getKey(), str(ie.getValue()));
                    for (FieldDef f : fieldSpecs(req)) b.field(f);
                    yield manager.addModel(b.build());
                }
                case "add_mixin" -> manager.addMixin(str(req.get("model")), fieldSpecs(req));
                case "apply_mixin" -> manager.applyMixin(str(req.get("model")),
                        strings(req.get("mixins")).toArray(String[]::new));
                case "add_field" -> manager.addField(str(req.get("model")),
                        fieldFromMap(asMap(req.get("field"))));
                case "add_fields" -> manager.addFields(str(req.get("model")), fieldSpecs(req));
                case "set_compute" -> manager.setCompute(str(req.get("model")), str(req.get("field")),
                        str(req.get("expr")), strings(req.get("depends")).toArray(String[]::new));
                case "add_constraint" -> manager.addConstraint(str(req.get("model")),
                        strings(req.get("fields")), str(req.get("method")));
                case "add_inherits" -> manager.addInherits(str(req.get("model")),
                        str(req.get("delegate")), str(req.get("link")));
                default -> throw new IllegalArgumentException("unknown admin action: " + action);
            };
            return new Reply(200, Json.stringify(Map.of(
                    "generation", reg.generation, "models", reg.models.size())));
        } catch (Exception e) {
            return new Reply(400, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private static int createXmlId(Env env, Map<String, Object> vals) throws Exception {
        String module = vals.get("module") == null ? XmlIds.MAIN_MODULE : str(vals.get("module"));
        String name = str(vals.get("name"));
        String model = str(vals.get("model"));
        int resId = ((Number) vals.get("res_id")).intValue();
        if (XmlIds.find(env, module + "." + name) != null)
            throw new IllegalArgumentException("duplicate external ID: " + module + "." + name);
        XmlIds.Ref ref = XmlIds.register(env, module, name, model, resId, Values.bool(vals.get("noupdate")));
        if (vals.containsKey("date_init") || vals.containsKey("date_update")) {
            Map<String, Object> dates = new LinkedHashMap<>();
            if (vals.containsKey("date_init")) dates.put("date_init", vals.get("date_init"));
            if (vals.containsKey("date_update")) dates.put("date_update", vals.get("date_update"));
            env.write(XmlIds.MODEL, List.of(ref.rowId()), dates);
        }
        return ref.rowId();
    }

    private static Query queryOf(Map<String, Object> kw, List<?> args) {
        Query q = Query.of();
        if (!args.isEmpty()) q = q.domain(asList(args, 0));
        if (kw.containsKey("domain")) q = q.domain(asList(kw, "domain"));
        if (kw.containsKey("order")) q = q.order(str(kw.get("order")));
        if (kw.get("offset") instanceof Number n) q = q.offset(n.intValue());
        if (kw.get("limit") instanceof Number n) q = q.limit(n.intValue());
        if (kw.containsKey("active_test")) q = q.activeTest(Boolean.TRUE.equals(kw.get("active_test")));
        return q;
    }

    private List<FieldDef> fieldSpecs(Map<String, Object> req) {
        List<FieldDef> out = new ArrayList<>();
        for (Object o : asList(req, "fields")) out.add(fieldFromMap(asMap(o)));
        return out;
    }

    private FieldDef fieldFromMap(Map<String, Object> f) {
        return FieldDef.fromMap(f);
    }

    private static void respond(HttpExchange ex, Reply reply) throws IOException {
        respond(ex, reply.status(), reply.json(), reply.contentType(), reply.headers());
    }

    private static void respond(HttpExchange ex, int code, String json) throws IOException {
        respond(ex, code, json, "application/json; charset=utf-8", Map.of());
    }

    private static void respond(HttpExchange ex, int code, String json, String contentType)
            throws IOException {
        respond(ex, code, json, contentType, Map.of());
    }

    private static void respond(HttpExchange ex, int code, String json, String contentType,
                                Map<String, String> headers) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", contentType);
        for (Map.Entry<String, String> e : headers.entrySet())
            ex.getResponseHeaders().set(e.getKey(), e.getValue());
        ex.sendResponseHeaders(code, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }
    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    @SuppressWarnings("unchecked")
    private static List<Object> asList(Map<String, Object> m, String key) {
        return m.get(key) instanceof List<?> l ? (List<Object>) l : List.of();
    }
    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }
    private static List<Integer> ints(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<Integer> out = new ArrayList<>();
        for (Object x : l) out.add(((Number) x).intValue());
        return out;
    }
    private static int intArg(List<?> args, Map<String, Object> kw, int index,
                              String... keys) {
        Object raw = args.size() > index ? args.get(index) : kw.get(keys[0]);
        if (raw == null) raw = kw.get(keys[keys.length - 1]);
        if (!(raw instanceof Number n))
            throw new IllegalArgumentException("missing or invalid integer argument: " + keys[0]);
        return n.intValue();
    }
    private static double doubleArg(List<?> args, Map<String, Object> kw, int index,
                                    String key) {
        Object raw = args.size() > index ? args.get(index) : kw.get(key);
        if (!(raw instanceof Number n))
            throw new IllegalArgumentException("missing or invalid numeric argument: " + key);
        return n.doubleValue();
    }
    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
    @SuppressWarnings("unchecked")
    private static List<Object> asList(List<?> args, int i) {
        return args.size() > i && args.get(i) instanceof List<?> l ? (List<Object>) l : List.of();
    }
}
