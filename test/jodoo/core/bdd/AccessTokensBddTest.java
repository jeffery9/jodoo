package jodoo.core.bdd;

import jodoo.core.config.JodooConfig;
import jodoo.core.config.ServerConfig;
import jodoo.core.db.DatabaseCatalog;
import jodoo.core.http.ApiTokenService;
import jodoo.core.http.DatabaseManager;
import jodoo.core.http.JodooServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.http.TokenRateLimiter;
import jodoo.core.http.SessionStore;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/access_tokens.feature. */
public class AccessTokensBddTest {
    private static final Instant EXPIRY = Instant.parse("2030-01-01T00:00:00Z");
    private static final long NOW = 1_700_000_000_000L;

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;
        final int admin;
        final int plain;
        final int group;

        Runtime() throws Exception {
            mgr = RegistryPresets.withResModels(Fixtures.resCompatibleModels());
            store = new MemoryStore();
            new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
            root = new Env(mgr.current(), store);
            int currency = BddSupport.resCurrency(root, "USD", "$");
            int company = BddSupport.resCompany(root, "Alpha", currency);
            group = BddSupport.resGroup(root, "Internal User", null);
            admin = BddSupport.resUser(root, "admin", "Admin", company, List.of(group));
            plain = BddSupport.resUser(root, "plain", "Plain", company, List.of(group));
        }
    }

    private static RpcServer server(Runtime r, String authMode) {
        return new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true, true, true)
                .withAuth("user".equals(authMode) ? new SessionStore(60_000, false) : null, authMode);
    }

    private static String rpc(String model, String method, List<?> args) {
        return Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", Map.of("model", model, "method", method, "args", args)));
    }

    private static int firstTokenId(Runtime r) {
        List<Map<String, Object>> rows = r.root.searchRead(ApiTokenService.MODEL, List.of(), List.of("id"));
        return ((Number) rows.get(0).get("id")).intValue();
    }

    private static void grant(Runtime r, String model, boolean read) throws Exception {
        r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of("name", model + " read",
                "model_id", BddSupport.modelId(r.root, model), "perm_read", read, "active", true));
    }

    private static HttpResponse<String> post(HttpClient http, String url, String body,
                                             String authorization) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(new URI(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        if (authorization != null) b.header("Authorization", authorization);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test("Given a res-enabled runtime with a restricted user; when I issue a scoped token for that user; then the returned secret is an opaque 64-character hex string, the stored row carries a distinct SHA-256 hash and the expiry, and read and search_read never expose the hash or the secret")
    public void issuingStoresOnlyHash() throws Exception {
        Runtime r = new Runtime();
        grant(r, ApiTokenService.MODEL, true);
        String secret = ApiTokenService.issue(r.root, r.plain, "agent-read", "rpc", EXPIRY);
        eq(secret.length(), 64);
        isTrue(secret.matches("[0-9a-f]{64}"), secret);
        List<Map<String, Object>> rows = r.root.searchRead(ApiTokenService.MODEL, List.of(), List.of());
        size(rows, 1);
        int id = ((Number) rows.get(0).get("id")).intValue();
        eq(rows.get(0).get("name"), "agent-read");
        eq(rows.get(0).get("scope"), "rpc");
        eq(rows.get(0).get("expiration_date"), EXPIRY.toString());
        eq(rows.get(0).get("user_id"), r.plain);
        String hash = String.valueOf(r.root.readRaw(ApiTokenService.MODEL, id, "key_hash"));
        eq(hash, ApiTokenService.hash(secret));
        isFalse(hash.equals(secret), "only a hash may be persisted");
        isFalse(String.valueOf(rows).contains(secret), String.valueOf(rows));

        Env user = new Env(r.mgr.current(), r.store, r.plain, new AclService());
        eq(user.read(ApiTokenService.MODEL, List.of(id), List.of("key_hash")).get(0).get("key_hash"),
                "******");
        isFalse(String.valueOf(user.searchRead(ApiTokenService.MODEL, List.of(), List.of()))
                .contains(hash), "hash must stay out of ordinary reads");
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.issue(r.root, r.plain, "", "rpc", EXPIRY));
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.issue(r.root, 0, "bad", "rpc", EXPIRY));
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.issue(r.root, r.plain, "bad", "rpc", Instant.EPOCH));
    }

    @Test("Given an issued rpc-scoped token for a restricted user; when JSON-RPC uses the bearer token with and without a forged uid; then the token request returns 200 with only ACL-visible fields, the forged-uid request is rejected with 401, and an unknown or malformed bearer token is rejected with 401")
    public void bearerTokenAuthenticatesRpcWithCallerAcl() throws Exception {
        Runtime r = new Runtime();
        grant(r, "res.partner", true);
        String secret = ApiTokenService.issue(r.root, r.plain, "rpc-read", "rpc", EXPIRY);
        String bearer = ApiTokenService.bearer(secret);
        RpcServer srv = server(r, "none");
        String allowed = rpc("res.partner", "search", List.of());
        eq(srv.handleJsonRpc(allowed, null, bearer).status(), 200);
        RpcServer.Reply denied = srv.handleJsonRpc(rpc("res.company", "search", List.of()),
                null, bearer);
        eq(denied.status(), 400);
        isTrue(String.valueOf(Json.object(denied.json()).get("error")).contains("Access denied"),
                denied.json());
        String spoof = Json.stringify(Map.of("jsonrpc", "2.0", "method", "call_kw",
                "params", Map.of("model", "res.partner", "method", "search",
                        "args", List.of(), "context", Map.of("uid", 1))));
        eq(srv.handleJsonRpc(spoof, null, bearer).status(), 401);
        eq(srv.handleJsonRpc(allowed, null, "Bearer " + "0".repeat(64)).status(), 401);
        eq(srv.handleJsonRpc(allowed, null, "Bearer not-a-token").status(), 401);
        eq(srv.handleJsonRpc(allowed, null).status(), 200);
    }

    @Test("Given an issued rpc-scoped token for a restricted user; when the token is revoked or its expiry has passed; then bearer authentication returns no uid and JSON-RPC rejects the request with 401")
    public void revocationAndExpiryFailClosed() throws Exception {
        Runtime r = new Runtime();
        String secret = ApiTokenService.issue(r.root, r.plain, "short-lived", "rpc", EXPIRY);
        String bearer = ApiTokenService.bearer(secret);
        eq(ApiTokenService.authenticate(r.root, bearer, "rpc", NOW), r.plain);
        isNull(ApiTokenService.authenticate(r.root, bearer, "rpc", EXPIRY.toEpochMilli()));
        int tokenId = firstTokenId(r);
        isTrue(ApiTokenService.revoke(r.root, tokenId), "revoke must remove the row");
        isFalse(ApiTokenService.revoke(r.root, tokenId), "revoke is not repeatable");
        isNull(ApiTokenService.authenticate(r.root, bearer, "rpc", NOW));
        eq(server(r, "none").handleJsonRpc(rpc("res.partner", "search", List.of()),
                null, bearer).status(), 401);
    }

    @Test("Given an issued admin-scoped token and an issued rpc-scoped token; when I authenticate with a mismatched scope, a wrong scheme or injected header text; then every hostile or out-of-scope attempt returns no uid and a matching scope returns the token's user id")
    public void scopeAndHostileHeadersFailClosed() throws Exception {
        Runtime r = new Runtime();
        String adminSecret = ApiTokenService.issue(r.root, r.admin, "admin-token", "admin", EXPIRY);
        String rpcSecret = ApiTokenService.issue(r.root, r.plain, "rpc-token", "rpc", EXPIRY);
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(adminSecret), "admin", NOW),
                r.admin);
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(rpcSecret), "rpc", NOW),
                r.plain);
        isNull(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(adminSecret), "rpc", NOW));
        isNull(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(rpcSecret), "admin", NOW));
        for (String hostile : List.of("Basic " + adminSecret, "bearer " + adminSecret, "Bearer",
                "", "Bearer " + "0".repeat(64), "Bearer " + adminSecret + " extra",
                "Bearer " + adminSecret + "; scope=admin", "Bearer " + adminSecret + "\r\nX-Evil: 1"))
            isNull(hostile, ApiTokenService.authenticate(r.root, hostile, "admin", NOW));
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.issue(r.root, r.plain, "hostile", "rpc; DROP TABLE", EXPIRY));
    }

    @Test("Given an issued rpc-scoped token for a restricted user; when I rotate it and then attempt a rotation with a hostile scope; then the old token is revoked and the new one authenticates the same user, and the failed rotation leaves the new token valid")
    public void rotationReplacesTokenAtomically() throws Exception {
        Runtime r = new Runtime();
        String oldSecret = ApiTokenService.issue(r.root, r.plain, "rotate-me", "rpc", EXPIRY);
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(oldSecret), "rpc", NOW),
                r.plain);
        String newSecret = ApiTokenService.rotate(r.root, oldSecret, "rpc", EXPIRY);
        isFalse(newSecret.equals(oldSecret), "rotation must mint a new secret");
        isNull(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(oldSecret), "rpc", NOW));
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(newSecret), "rpc", NOW),
                r.plain);
        eq(r.root.searchRead(ApiTokenService.MODEL, List.of(), List.of("name")).size(), 1);
        eq(r.root.searchRead(ApiTokenService.MODEL, List.of(), List.of("name"))
                .get(0).get("name"), "rotate-me");

        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.rotate(r.root, newSecret, "rpc; DROP TABLE", EXPIRY));
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(newSecret), "rpc", NOW),
                r.plain);
        eq(r.root.searchRead(ApiTokenService.MODEL, List.of(), List.of("name")).size(), 1);
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.rotate(r.root, oldSecret, "rpc", EXPIRY));
    }

    @Test("Given a running JodooServer with authMode user and a superuser admin token; when I post JSON-RPC and admin requests with the bearer token only; then both requests return 200 without any cookie, a non-superuser token cannot reach /admin and /jsonrpc still rejects a revoked token with 401")
    public void realServerAcceptsBearerTokens() throws Exception {
        Runtime r = new Runtime();
        String adminSecret = ApiTokenService.issue(r.root, r.admin, "admin-token", "admin", EXPIRY);
        String rpcAdminSecret = ApiTokenService.issue(r.root, r.admin, "rpc-admin", "rpc", EXPIRY);
        String plainSecret = ApiTokenService.issue(r.root, r.plain, "agent", "rpc", EXPIRY);
        JodooServer srv = new JodooServer(
                new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true, true, true),
                ServerConfig.builder().authMode("user").apiTokensEnabled(true).build());
        int port = srv.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;
            String body = rpc("res.partner", "search", List.of());
            eq(post(http, base + "/jsonrpc", body, null).statusCode(), 401);
            eq(post(http, base + "/jsonrpc", body, ApiTokenService.bearer(rpcAdminSecret))
                    .statusCode(), 200);
            eq(post(http, base + "/admin", "{\"action\":\"worker_roles\"}",
                    ApiTokenService.bearer(adminSecret)).statusCode(), 200);
            eq(post(http, base + "/admin", "{\"action\":\"worker_roles\"}",
                    ApiTokenService.bearer(plainSecret)).statusCode(), 401);

            List<Map<String, Object>> rows = r.root.searchRead(ApiTokenService.MODEL,
                    List.of(List.of("name", "=", "agent")), List.of("id"));
            isTrue(ApiTokenService.revoke(r.root,
                    ((Number) rows.get(0).get("id")).intValue()), "revoked");
            eq(post(http, base + "/jsonrpc", body, ApiTokenService.bearer(plainSecret))
                    .statusCode(), 401);
            eq(post(http, base + "/jsonrpc", body, ApiTokenService.bearer(rpcAdminSecret))
                    .statusCode(), 200);
        } finally {
            srv.stop();
        }
    }

    @Test("Given the strict startup configuration schema and a res-enabled runtime; when I resolve defaults, an explicit opt-in, an environment variable name and an unknown key; then tokens are disabled by default, the opt-in is validated, and the unknown key is rejected")
    public void strictConfigKeyKeepsTokensDisabledByDefault() {
        isFalse(JodooConfig.defaults().server().apiTokensEnabled(),
                "tokens must be disabled by default");
        eq(JodooConfig.envKey("server.apiTokensEnabled"), "JODOO_SERVER_APITOKENSENABLED");
        Properties props = new Properties();
        props.setProperty("server.apiTokensEnabled", "true");
        isTrue(JodooConfig.plain(props).server().apiTokensEnabled(), "opt-in must resolve");
        props.setProperty("server.apiTokensEnabled", "yes-please");
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.plain(props));
        props.setProperty("server.apiTokensEnabled", "true");
        props.setProperty("server.apiTokens.enabled", "true");
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.plain(props));
        isTrue(JodooConfig.defaults().toProperties().getProperty("server.apiTokensEnabled") != null,
                "key must round-trip");
        isFalse(ServerConfig.builder().apiTokensEnabled(true).build().toBuilder()
                .apiTokensEnabled(false).build().apiTokensEnabled(),
                "builder copy-with must preserve the key");
    }

    @Test("Given a running JodooServer with authMode user and an issued rpc token; when I post JSON-RPC with the bearer token before and after enabling the key; then the default configuration rejects it with 401 and the opt-in returns 200")
    public void realServerRequiresExplicitApiTokenOptIn() throws Exception {
        Runtime r = new Runtime();
        String secret = ApiTokenService.issue(r.root, r.admin, "opt-in-token", "rpc", EXPIRY);
        String body = rpc("res.partner", "search", List.of());
        JodooServer off = new JodooServer(
                new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true, true, true),
                ServerConfig.builder().authMode("user").build());
        int offPort = off.start();
        try {
            eq(post(HttpClient.newHttpClient(), "http://127.0.0.1:" + offPort + "/jsonrpc",
                    body, ApiTokenService.bearer(secret)).statusCode(), 401);
        } finally {
            off.stop();
        }
        JodooServer on = new JodooServer(
                new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true, true, true),
                ServerConfig.builder().authMode("user").apiTokensEnabled(true).build());
        int onPort = on.start();
        try {
            eq(post(HttpClient.newHttpClient(), "http://127.0.0.1:" + onPort + "/jsonrpc",
                    body, ApiTokenService.bearer(secret)).statusCode(), 200);
        } finally {
            on.stop();
        }
    }

    @Test("Given an issued rpc token that is used, rotated and revoked; when I authenticate twice and inspect the recorded audit rows; then last-used advances, every lifecycle action is recorded and no secret or hash appears in the audit")
    public void tokenLifecycleWritesAuditAndLastUsed() throws Exception {
        Runtime r = new Runtime();
        String secret = ApiTokenService.issue(r.root, r.plain, "audit-me", "rpc", EXPIRY);
        int id = firstTokenId(r);
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(secret), "rpc", NOW),
                r.plain);
        String firstUse = String.valueOf(r.root.read(ApiTokenService.MODEL, id, "last_used"));
        isTrue(firstUse.startsWith("2023-11-14"), firstUse);
        eq(ApiTokenService.authenticate(r.root, ApiTokenService.bearer(secret), "rpc",
                NOW + 60_000L), r.plain);
        String secondUse = String.valueOf(r.root.read(ApiTokenService.MODEL, id, "last_used"));
        isFalse(secondUse.equals(firstUse), "last_used must advance");

        String rotated = ApiTokenService.rotate(r.root, secret, "rpc", EXPIRY);
        int rotatedId = firstTokenId(r);
        isTrue(ApiTokenService.revoke(r.root, rotatedId), "revoked");
        List<Map<String, Object>> logs = r.root.searchRead(ApiTokenService.LOG_MODEL,
                List.of(), List.of());
        size(logs, 4);
        List<String> actions = logs.stream().map(row -> String.valueOf(row.get("action"))).toList();
        isFalse(actions.contains("use"), "per-request use must not grow the audit log");
        isTrue(actions.contains("issue"), String.valueOf(actions));
        isTrue(actions.contains("rotate"), String.valueOf(actions));
        isTrue(actions.contains("revoke"), String.valueOf(actions));
        String rendered = String.valueOf(logs);
        isFalse(rendered.contains(secret), "plaintext secret leaked into audit");
        isFalse(rendered.contains(ApiTokenService.hash(secret)), "hash leaked into audit");
        for (Map<String, Object> row : logs) {
            eq(row.get("user_id"), r.plain);
            isTrue(String.valueOf(row.get("timestamp")).length() > 8,
                    String.valueOf(row.get("timestamp")));
        }
        throwsOf(IllegalArgumentException.class,
                () -> ApiTokenService.rotate(r.root, rotated, "rpc; DROP TABLE", EXPIRY));
    }

    @Test("Given an rpc token and a server with a bounded hostile-input failure window; when the same forged bearer credential is retried past its budget; then authentication short-circuits for that credential, valid tokens still authenticate and limiter state stays bounded and credential-free")
    public void hostileBearerInputIsRateLimited() throws Exception {
        Runtime r = new Runtime();
        String secret = ApiTokenService.issue(r.root, r.admin, "limiter-token", "rpc", EXPIRY);
        RpcServer srv = server(r, "none").withApiTokens(true);
        TokenRateLimiter limiter = srv.tokenLimiter();
        String forged = ApiTokenService.bearer("a".repeat(64));
        for (int i = 0; i < 5; i++) {
            eq(srv.authenticatedUid(null, forged, "/jsonrpc"), Integer.valueOf(-1));
        }
        eq(limiter.failures(forged), 5);
        isFalse(limiter.allowed(forged, System.currentTimeMillis()),
                "repeated hostile credential must be blocked early");
        eq(srv.authenticatedUid(null, forged, "/jsonrpc"), Integer.valueOf(-1));
        eq(srv.authenticatedUid(null, ApiTokenService.bearer(secret), "/jsonrpc"), r.admin);
        eq(limiter.failures(ApiTokenService.bearer(secret)), 0);
        isFalse(String.valueOf(limiter.describe()).contains("a".repeat(64)),
                String.valueOf(limiter.describe()));

        for (int i = 0; i < 20; i++) {
            eq(srv.authenticatedUid(null, ApiTokenService.bearer(String.format("%064x", i + 1)),
                    "/jsonrpc"), Integer.valueOf(-1));
        }
        isTrue(limiter.tracked() <= TokenRateLimiter.DEFAULT_MAX_BUCKETS,
                String.valueOf(limiter.tracked()));

        TokenRateLimiter small = new TokenRateLimiter(2, 1_000, 4);
        for (int i = 0; i < 6; i++)
            small.recordFailure(ApiTokenService.bearer(String.format("%064x", i)), 10_000);
        isTrue(small.tracked() <= 4, String.valueOf(small.tracked()));
        small.recordFailure(forged, 10_000);
        small.recordFailure(forged, 10_100);
        isFalse(small.allowed(forged, 10_200), "within the window");
        isTrue(small.allowed(forged, 12_000), "window must expire");
        small.recordSuccess(forged);
        eq(small.failures(forged), 0);
    }

    @Test("Given a DatabaseManager with alpha and beta databases and a token issued only in alpha; when the same bearer token is presented to alpha and beta through database dispatch; then alpha accepts it, beta rejects it with 401 and neither token nor audit rows cross the boundary")
    public void tokensAreIsolatedPerDatabase() throws Exception {
        Map<String, Runtime> runtimes = new HashMap<>();
        DatabaseManager dbs = new DatabaseManager(new DatabaseCatalog.Memory("alpha", "beta"),
                "^.*$", "", "", 8, name -> {
                    try {
                        Runtime r = new Runtime();
                        runtimes.put(name, r);
                        return new DatabaseManager.Holder(name, r.store, r.mgr,
                                new ModuleManager(r.mgr, r.store), null,
                                new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store),
                                        true, true, true).withApiTokens(true));
                    } catch (Exception e) {
                        throw new IllegalStateException("cannot compose database " + name, e);
                    }
                }, c -> null, c -> null);
        DatabaseManager.Holder a = dbs.resolve("alpha");
        DatabaseManager.Holder b = dbs.resolve("beta");
        isTrue(a.store() != b.store(), "stores must be isolated");
        Runtime ra = runtimes.get("alpha");
        String secret = ApiTokenService.issue(ra.root, ra.admin, "alpha-only", "rpc", EXPIRY);
        String bearer = ApiTokenService.bearer(secret);
        eq(ApiTokenService.authenticate(new Env(a.manager().current(), a.store()),
                bearer, "rpc", NOW), ra.admin);
        isNull(ApiTokenService.authenticate(new Env(b.manager().current(), b.store()),
                bearer, "rpc", NOW));
        eq(b.store().ids(ApiTokenService.MODEL).size(), 0);
        eq(b.store().ids(ApiTokenService.LOG_MODEL).size(), 0);

        String body = rpc("res.partner", "search", List.of());
        eq(dbs.dispatch("POST", "/jsonrpc", "db=beta", body, null,
                target -> target.handleJsonRpc(body, null, bearer)).status(), 401);
        eq(dbs.dispatch("POST", "/jsonrpc", "db=alpha", body, null,
                target -> target.handleJsonRpc(body, null, bearer)).status(), 200);
        eq(b.store().ids(ApiTokenService.LOG_MODEL).size(), 0);
    }

    @Test("Given an issued rpc token and a neutralized database; when token authentication is attempted directly and through the real server; then both paths fail closed before resolving any uid and succeed again after neutralization is cleared")
    public void neutralizedDatabaseRejectsBearerTokens() throws Exception {
        Runtime r = new Runtime();
        String secret = ApiTokenService.issue(r.root, r.admin, "neutralized-token", "rpc", EXPIRY);
        String bearer = ApiTokenService.bearer(secret);
        JodooServer srv = new JodooServer(
                new RpcServer(r.mgr, r.store, new ModuleManager(r.mgr, r.store), true, true, true),
                ServerConfig.builder().authMode("user").apiTokensEnabled(true).build());
        int port = srv.start();
        try {
            Neutralization.setConfigOverride(true);
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> ApiTokenService.authenticate(r.root, bearer, "rpc", NOW));
            eq(post(HttpClient.newHttpClient(), "http://127.0.0.1:" + port + "/jsonrpc",
                    rpc("res.partner", "search", List.of()), bearer).statusCode(), 401);
            eq(post(HttpClient.newHttpClient(), "http://127.0.0.1:" + port + "/admin",
                    "{\"action\":\"worker_roles\"}", bearer).statusCode(), 401);
            Neutralization.setConfigOverride(null);
            eq(ApiTokenService.authenticate(r.root, bearer, "rpc", NOW), r.admin);
            eq(post(HttpClient.newHttpClient(), "http://127.0.0.1:" + port + "/jsonrpc",
                    rpc("res.partner", "search", List.of()), bearer).statusCode(), 200);
        } finally {
            Neutralization.setConfigOverride(null);
            srv.stop();
        }
    }
}
