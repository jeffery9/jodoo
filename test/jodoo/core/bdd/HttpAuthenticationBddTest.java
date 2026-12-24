package jodoo.core.bdd;

import jodoo.core.config.ServerConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.http.PasswordHasher;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.SessionStore;
import jodoo.core.ir.AclDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R22 HTTP authentication, sessions and password hashing. */
public class HttpAuthenticationBddTest {
    private static final String SECRET = "s3cr3t-pass";

    private static String rpcBody(String model, String method, List<?> args) {
        return Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", Map.of("model", model, "method", method, "args", args)));
    }

    private static String cookieOf(RpcServer.Reply reply) {
        return reply.headers().get("Set-Cookie").split(";", 2)[0];
    }

    private static Fixtures.Runtime resRuntime() throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    @Test("Given PBKDF2-HMAC-SHA256; when a password is hashed and verified; then salts differ and wrong values fail")
    public void passwordHashing() {
        String a = PasswordHasher.hash(SECRET);
        String b = PasswordHasher.hash(SECRET);
        isTrue(a.startsWith("pbkdf2_sha256$120000$"), a);
        isTrue(!a.equals(b), "per-user salt required");
        isTrue(PasswordHasher.verify(SECRET, a));
        isTrue(PasswordHasher.verify(SECRET, b));
        isFalse(PasswordHasher.verify("wrong", a));
        isFalse(PasswordHasher.verify(SECRET, SECRET));
        isFalse(PasswordHasher.verify(SECRET, "pbkdf2_sha256$0$deadbeef$abcd"));
    }

    @Test("Given an authenticated user; when login, session info and destroy are called; then opaque cookies and expiry are enforced")
    public void sessionLifecycle() throws Exception {
        Fixtures.Runtime r = resRuntime();
        int currency = BddSupport.resCurrency(r.env(), "USD", "$");
        int company = BddSupport.resCompany(r.env(), "Alpha", currency);
        int group = BddSupport.resGroup(r.env(), "Internal User", null);
        int uid = BddSupport.resUser(r.env(), "alice", "Alice", company, List.of(group));
        r.env().write(ResDefs.RES_USERS, List.of(uid), Map.of("password", PasswordHasher.hash(SECRET)));

        SessionStore sessions = new SessionStore(1_000, false);
        RpcServer srv = new RpcServer(r.mgr(), r.store(), new ModuleManager(r.mgr(), r.store()),
                true, true, true).withAuth(sessions, "user");
        String auth = Json.stringify(Map.of("params", Map.of("login", "alice", "password", SECRET)));
        RpcServer.Reply login = srv.handleWeb("POST", "/web/session/authenticate", null, auth, null);
        eq(login.status(), 200);
        String cookie = cookieOf(login);
        SessionStore.Session session = sessions.get(SessionStore.sessionId(cookie));
        notNull(session);
        eq(session.uid(), uid);
        isTrue(login.headers().get("Set-Cookie").contains("HttpOnly"));
        isTrue(login.headers().get("Set-Cookie").contains("SameSite=Lax"));
        eq(srv.handleWeb("GET", "/web/session/get_session_info", null, null, cookie).status(), 200);
        eq(srv.handleWeb("GET", "/web/session/get_session_info", null, null,
                "session_id=" + "a".repeat(64)).status(), 401);

        isFalse(PasswordHasher.verify("wrong", String.valueOf(
                r.env().read(ResDefs.RES_USERS, uid, "password"))));
        eq(srv.handleWeb("POST", "/web/session/authenticate", null,
                Json.stringify(Map.of("params", Map.of("login", "alice", "password", "wrong"))), null)
                .status(), 401);
        eq(srv.handleWeb("POST", "/web/session/destroy", null, null, cookie).status(), 200);
        eq(srv.handleWeb("GET", "/web/session/get_session_info", null, null, cookie).status(), 401);
        SessionStore.Session other = sessions.create(uid, Map.of("uid", uid));
        isNull(sessions.get(other.id(), other.expiresAt() + 1));
    }

    @Test("Given auth=user; when protected routes are called without a session or with a spoofed uid; then access is denied")
    public void routeAuthAndNoElevation() throws Exception {
        Fixtures.Runtime r = resRuntime();
        Env root = r.env();
        int currency = BddSupport.resCurrency(root, "USD", "$");
        int company = BddSupport.resCompany(root, "Alpha", currency);
        int group = BddSupport.resGroup(root, "Internal User", null);
        jodoo.core.orm.XmlIds.register(root, "base", "group_user", ResDefs.RES_GROUPS, group, true);
        BddSupport.resUser(root, "admin", "Admin", company, List.of(group));
        int uid = BddSupport.resUser(root, "bob", "Bob", company, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(uid), Map.of("password", PasswordHasher.hash(SECRET)));
        Map<String, Object> access = new LinkedHashMap<>();
        access.put("name", "partner read");
        access.put("model_id", BddSupport.modelId(root, ResDefs.RES_PARTNER));
        access.put("group_id", group);
        access.put("perm_read", true);
        root.create(AclDefs.IR_MODEL_ACCESS, access);
        int partner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Acme"));

        RpcServer srv = new RpcServer(r.mgr(), r.store(), new ModuleManager(r.mgr(), r.store()),
                true, true, true).withAuth(new SessionStore(60_000, false), "user");
        String auth = Json.stringify(Map.of("params", Map.of("login", "bob", "password", SECRET)));
        String cookie = cookieOf(srv.handleWeb("POST", "/web/session/authenticate", null, auth, null));
        eq(srv.handleWeb("GET", "/web/bootstrap", "uid=1", null, null).status(), 401);
        eq(srv.handleWeb("GET", "/web/app.js", null, null, null).status(), 404);
        eq(srv.handleAdmin(rpcBody("res.partner", "search", List.of()), null).status(), 401);
        eq(srv.handleController("GET", "/custom", null, null, null).status(), 401);
        eq(srv.handleJsonRpc(rpcBody("res.partner", "search", List.of()), null).status(), 401);

        RpcServer.Reply read = srv.handleJsonRpc(rpcBody("res.partner", "read",
                List.of(List.of(partner), List.of("name"))), cookie);
        eq(read.status(), 200);
        isTrue(String.valueOf(Json.object(read.json()).get("result")).contains("Acme"));
        String spoof = Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", Map.of("model", "res.partner", "method", "search",
                        "args", List.of(), "context", Map.of("uid", 1))));
        eq(srv.handleJsonRpc(spoof, cookie).status(), 401);
        eq(srv.handleAdmin(rpcBody("res.partner", "search", List.of()), cookie).status(), 401);
    }

    @Test("Given a JodooServer with auth=user; when HTTP requests carry or omit cookies; then no route bypasses authentication")
    public void serverCookiePropagation() throws Exception {
        Fixtures.Runtime r = resRuntime();
        Env root = r.env();
        int currency = BddSupport.resCurrency(root, "USD", "$");
        int company = BddSupport.resCompany(root, "Alpha", currency);
        int uid = BddSupport.resUser(root, "rootadmin", "Root", company, List.of());
        root.write(ResDefs.RES_USERS, List.of(uid), Map.of("password", PasswordHasher.hash(SECRET)));

        RpcServer srv = new RpcServer(r.mgr(), r.store(), new ModuleManager(r.mgr(), r.store()),
                true, true, true);
        JodooServer server = new JodooServer(srv, ServerConfig.builder().authMode("user").build());
        int port = server.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;
            HttpResponse<String> denied = post(http, base + "/jsonrpc",
                    rpcBody("res.partner", "search", List.of()), null);
            eq(denied.statusCode(), 401);
            eq(post(http, base + "/admin", "{\"action\":\"worker_roles\"}", null).statusCode(), 401);
            eq(http.send(HttpRequest.newBuilder(new URI(base + "/web/bootstrap")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode(), 401);

            HttpResponse<String> login = post(http, base + "/web/session/authenticate",
                    Json.stringify(Map.of("params", Map.of("login", "rootadmin", "password", SECRET))), null);
            eq(login.statusCode(), 200);
            String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
            eq(post(http, base + "/jsonrpc", rpcBody("res.partner", "search", List.of()), cookie)
                    .statusCode(), 200);
            eq(post(http, base + "/admin", "{\"action\":\"worker_roles\"}", cookie).statusCode(), 200);
            eq(http.send(HttpRequest.newBuilder(new URI(base + "/web/bootstrap"))
                    .header("Cookie", cookie).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).statusCode() >= 400, true);
            eq(post(http, base + "/web/session/destroy", null, cookie).statusCode(), 200);
            eq(post(http, base + "/jsonrpc", rpcBody("res.partner", "search", List.of()), cookie)
                    .statusCode(), 401);
        } finally {
            server.stop();
        }
    }

    @Test("Given TLS settings; when keystore configuration is invalid; then startup fails fast")
    public void tlsConfigurationGuard() {
        throwsOf(IllegalArgumentException.class, () ->
                ServerConfig.builder().tlsEnabled(true).build());
        ServerConfig cfg = ServerConfig.builder().tlsEnabled(true).tlsKeystore("missing.p12")
                .tlsKeystorePassword("changeit").build();
        isTrue(cfg.tlsEnabled());
        eq(cfg.tlsKeystore(), "missing.p12");
        eq(ServerConfig.builder().authMode("user").build().authMode(), "user");
        throwsOf(IllegalArgumentException.class, () -> ServerConfig.builder().authMode("admin").build());
    }

    private static HttpResponse<String> post(HttpClient http, String url, String body, String cookie)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(new URI(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        if (cookie != null) b.header("Cookie", cookie);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
