package jodoo.addons.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jodoo.addons.ai.models.AiDefs;
import jodoo.addons.ai.models.AiHandoffDefs;
import jodoo.addons.ai.models.HandoffChannels;
import jodoo.addons.ai.models.HandoffDeliveryService;
import jodoo.addons.ai.models.HandoffIdentityService;
import jodoo.addons.ai.models.HandoffJsonSchema;
import jodoo.addons.ai.models.HandoffLimits;
import jodoo.addons.ai.models.HandoffPageService;
import jodoo.addons.ai.models.HandoffPageService.PageInput;
import jodoo.addons.ai.models.HandoffVerificationService;
import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclDefs;
import jodoo.core.ir.AclService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/ai/tests/features/agent_handoff_page_protocols.feature. */
public class AgentHandoffPageProtocolsBddTest {
    private static final String APPROVAL_CONTRACT = "{\"type\":\"object\",\"required\":[\"decision\"],"
            + "\"properties\":{\"decision\":{\"enum\":[\"approve\",\"revise\",\"reject\"]}},"
            + "\"additionalProperties\":false}";
    private static final String READ_GRANT = "{\"authorization_details\":[{\"type\":\"jodoo.model\","
            + "\"model\":\"res.partner\",\"actions\":[\"search\",\"read\"]}]}";
    private static final String TENANT = "app-1";
    private static final String WEB_ISSUER = "https://issuer.example";
    private static final String WEB_CLIENT_ID = "jodoo-client";
    private static final String WEB_CLIENT_SECRET = "oidc-client-secret-1";
    private static final String WEB_REDIRECT_URI = "http://127.0.0.1:9999/callback";
    private static final String WEB_ACCESS_TOKEN = "oidc-access-token-1";
    private static final String WECHAT_APP_ID = "wx-app-id-1";
    private static final String WECHAT_APP_SECRET = "wx-app-secret-1";
    private static final String WECHAT_REDIRECT_URI = "http://127.0.0.1:9999/wx/callback";
    private static final String WECHAT_ACCESS_TOKEN = "wx-access-token-1";
    private static final String WECHAT_SESSION_KEY = "wx-session-key-1";
    private static final String WECHAT_DELIVERY_TOKEN = "wx-delivery-token-1";
    private static final Instant T0 = Instant.parse("2026-08-10T10:00:00Z");
    private static final String VERIFY_TOOLS = HandoffVerificationService.TOOL_START
            + ", " + HandoffVerificationService.TOOL_STATUS
            + ", " + HandoffVerificationService.TOOL_PRESENT
            + ", " + HandoffVerificationService.TOOL_RESUME
            + ", " + HandoffVerificationService.TOOL_ABORT;
    private static final List<String> CHALLENGE_FIELDS = List.of(
            "handle", "channel", "tenant", "target_kind", "target_model", "target_res_id",
            "target_subject", "target_display_name", "target_identity_id", "operator_user_id",
            "owner_session_id", "owner_run_id", "owner_objective_id", "creator_uid",
            "creator_role", "state", "presentation_json", "adapter_state_json", "expires_at",
            "verified_at", "denied_at", "cancelled_at", "consumed_at",
            "verified_identity_id", "verified_operator_user_id");

    private record Fixture(RegistryManager manager, Store memory, ModuleManager modules, Env env,
                           int companyUid, int adminUid, int operatorUid, int otherUid,
                           int internalGroup, int limitedGroup, int agentUid) {}

    private static Fixture setup() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("ai");
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        Env env = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int internalGroup = BddSupport.resGroup(env, "Internal User", null);
        int limitedGroup = BddSupport.resGroup(env, "External Limited", null);
        int admin = BddSupport.resUser(env, "admin", "Admin", company, List.of(internalGroup));
        int operator = BddSupport.resUser(env, "operator", "Operator", company,
                List.of(internalGroup));
        int other = BddSupport.resUser(env, "other", "Other", company, List.of(internalGroup));
        env.create(AiDefs.AGENT, Map.of(
                "name", "verification_agent", "description", "Managed verification_agent",
                "message_kind", "task", "allowed_tools", VERIFY_TOOLS,
                "provider_name", "scripted", "handoff_policy", "human", "active", true));
        int agent = BddSupport.resUser(env, "agent.verification_agent", "Verification Agent",
                company, List.of(internalGroup));
        for (String model : List.of("res.partner", "res.users", AiDefs.AGENT,
                AiHandoffDefs.PAGE, AiHandoffDefs.VERSION, AiHandoffDefs.AUDIT,
                AiHandoffDefs.EXTERNAL_IDENTITY, AiHandoffDefs.SESSION, AiHandoffDefs.EXCHANGE,
                AiHandoffDefs.DELIVERY, AiHandoffDefs.IDEMPOTENCY, AiHandoffDefs.OUTBOX,
                AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, AiHandoffDefs.IDENTITY_AUDIT,
                AiHandoffDefs.VERIFICATION_CHALLENGE)) {
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "internal " + model, "model_id", modelId(env, model),
                    "group_id", internalGroup, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
            env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "limited handoff " + model, "model_id", modelId(env, model),
                    "group_id", limitedGroup, "perm_read", true, "perm_write", true,
                    "perm_create", true, "perm_unlink", true, "active", true));
        }
        env.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                "name", "agent session read", "model_id", modelId(env, "ai.agent.session"),
                "group_id", internalGroup, "perm_read", true, "perm_write", false,
                "perm_create", false, "perm_unlink", false, "active", true));
        for (String channel : List.of("web", "wechat")) {
            env.create(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, Map.of(
                    "name", channel + " external profile", "channel", channel, "tenant", TENANT,
                    "group_ids", List.of(limitedGroup), "company_id", company, "active", true));
        }
        return new Fixture(manager, memory, modules, env, company, admin, operator, other,
                internalGroup, limitedGroup, agent);
    }

    private static int modelId(Env env, String model) {
        for (Map<String, Object> row : env.searchRead("ir.model",
                List.of(List.of("model", "=", model)), List.of("id")))
            return intOf(row.get("id"));
        throw new IllegalArgumentException("missing ir.model row: " + model);
    }

    private static Env userEnv(Fixture f, int uid) {
        return new Env(f.manager().current(), f.memory(), uid, new AclService());
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) return Integer.parseInt(s.trim());
        return 0;
    }

    private static int session(Fixture f, int agentUid, String role, int onBehalfUid,
                               long now) throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<>();
        if (role != null) attrs.put("role", role);
        if (onBehalfUid > 0) attrs.put("on_behalf_of_uid", onBehalfUid);
        AgentSessionService svc = new AgentSessionService(
                (env, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        return svc.create(userEnv(f, agentUid), "protocol verification", 4, 5_000,
                "test", now, attrs).id();
    }

    private static Map<String, Object> startArgs(int sessionId, String key, String channel,
                                                 String tenant, String model, int resId) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("idempotency_key", key);
        args.put("channel", channel);
        args.put("tenant", tenant);
        if (model != null) args.put("target_model", model);
        if (resId > 0) args.put("target_res_id", resId);
        return args;
    }

    private static Map<String, Object> handleArgs(int sessionId, String handle) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (sessionId > 0) args.put("session_id", sessionId);
        args.put("handle", handle);
        return args;
    }

    private static List<Map<String, Object>> challenges(Env env) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of());
        return env.read(AiHandoffDefs.VERIFICATION_CHALLENGE, ids, CHALLENGE_FIELDS);
    }

    private static Map<String, Object> challengeRow(Env env, String handle) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                List.of(List.of("handle", "=", handle)));
        eq(ids.size(), 1);
        return env.read(AiHandoffDefs.VERIFICATION_CHALLENGE, ids, CHALLENGE_FIELDS).get(0);
    }

    private static Map<String, Object> adapterState(Env env, String handle) throws Exception {
        Object raw = challengeRow(env, handle).get("adapter_state_json");
        isTrue(raw != null && !String.valueOf(raw).isBlank(), "adapter state recorded");
        return Json.object(String.valueOf(raw));
    }

    private static List<Map<String, Object>> identityAudits(Env env) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.IDENTITY_AUDIT, List.of());
        return env.read(AiHandoffDefs.IDENTITY_AUDIT, ids, List.of("event_type", "outcome",
                "data_json", "actor_uid", "operator_uid", "channel", "reason", "identity_id",
                "specversion", "source", "type", "subject", "event_time"));
    }

    private static long auditCount(Env env, String eventType, String outcome) throws Exception {
        long count = 0;
        for (Map<String, Object> row : identityAudits(env))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> lastAudit(Env env, String eventType, String outcome)
            throws Exception {
        Map<String, Object> last = null;
        for (Map<String, Object> row : identityAudits(env))
            if (eventType.equals(row.get("event_type"))
                    && (outcome == null || outcome.equals(row.get("outcome"))))
                last = row;
        isTrue(last != null, "missing audit event " + eventType + "/" + outcome);
        return last;
    }

    private static Map<String, Object> auditData(Map<String, Object> audit) {
        return Json.object(String.valueOf(audit.get("data_json")));
    }

    private static List<Map<String, Object>> pageAudits(Env env, int pageId) throws Exception {
        List<Integer> ids = env.search(AiHandoffDefs.AUDIT,
                List.of(List.of("page_id", "=", pageId)));
        return env.read(AiHandoffDefs.AUDIT, ids, List.of("event_type", "outcome",
                "actor_uid", "operator_uid", "reason", "data_json", "channel"));
    }

    private static long pageAuditCount(Env env, int pageId, String eventType, String outcome)
            throws Exception {
        long count = 0;
        for (Map<String, Object> row : pageAudits(env, pageId))
            if (eventType.equals(row.get("event_type")) && outcome.equals(row.get("outcome")))
                count++;
        return count;
    }

    private static Map<String, Object> lastPageAudit(Env env, int pageId, String eventType,
                                                     String outcome) throws Exception {
        Map<String, Object> last = null;
        for (Map<String, Object> row : pageAudits(env, pageId))
            if (eventType.equals(row.get("event_type"))
                    && (outcome == null || outcome.equals(row.get("outcome"))))
                last = row;
        isTrue(last != null, "missing page audit " + eventType + "/" + outcome);
        return last;
    }

    private static void assertNoSecretsInAudits(Env env, List<String> secrets) throws Exception {
        for (Map<String, Object> row : identityAudits(env)) {
            eq("1.0", row.get("specversion"));
            eq("jodoo/addons/ai/identity", row.get("source"));
            String wire = String.valueOf(row.get("data_json")) + "\n"
                    + String.valueOf(row.get("reason"));
            for (String secret : secrets)
                isFalse(wire.contains(secret), "identity audit must not contain secret: " + secret);
        }
    }

    private static void assertNoSecretsInPageAudits(Env env, int pageId, List<String> secrets)
            throws Exception {
        for (Map<String, Object> row : pageAudits(env, pageId)) {
            String wire = String.valueOf(row.get("data_json")) + "\n"
                    + String.valueOf(row.get("reason"));
            for (String secret : secrets)
                isFalse(wire.contains(secret), "page audit must not contain secret: " + secret);
        }
    }

    private static void assertNoLeak(Object value, List<String> secrets) {
        String wire = Json.stringify(value);
        for (String secret : secrets)
            isFalse(wire.contains(secret), "response must not contain secret: " + secret);
    }

    private static void expectDenied(Fixture f, String handle, Map<String, Object> assertion,
                                     Instant now) throws Exception {
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> HandoffVerificationService.verifyChallenge(f.env(), handle, assertion, now));
        eq("identity verification failed", err.getMessage());
        Map<String, Object> row = challengeRow(f.env(), handle);
        eq("denied", row.get("state"));
        isNull(row.get("adapter_state_json"));
        Map<String, Object> rejected = lastAudit(f.env(), "verification.rejected", "denied");
        eq("identity verification failed", rejected.get("reason"));
    }

    private static String queryParam(String url, String name) {
        int q = url.indexOf('?');
        if (q < 0) return null;
        for (String pair : url.substring(q + 1).split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            if (name.equals(URLDecoder.decode(key, StandardCharsets.UTF_8))) {
                String value = eq < 0 ? "" : pair.substring(eq + 1);
                return URLDecoder.decode(value, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) return out;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(key, StandardCharsets.UTF_8),
                    URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String pkceChallenge(String verifier) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return b64(digest);
    }

    private static Map<String, Object> oidcClaims(String sub, String email, boolean emailVerified,
                                                  String name, String issuer, String audience,
                                                  String nonce, long exp, long iat) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("aud", audience);
        claims.put("sub", sub);
        if (email != null) claims.put("email", email);
        claims.put("email_verified", emailVerified);
        if (name != null) claims.put("name", name);
        claims.put("nonce", nonce);
        claims.put("exp", exp);
        claims.put("iat", iat);
        return claims;
    }

    private static String unsigned(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
        return b64(bytes);
    }

    private static int createPage(Fixture f, String name, int operatorUid, int identityId,
                                  Instant now) throws Exception {
        PageInput input = new PageInput(name, operatorUid, identityId, "user", f.adminUid(),
                null, 0, 0, 0, 0, 0, "approval", null, 0,
                "<!DOCTYPE html><html><head><style>body{font-family:sans-serif}</style></head>"
                        + "<body><h1>" + name + "</h1></body></html>", null, READ_GRANT,
                APPROVAL_CONTRACT, null);
        int id = HandoffPageService.createDraft(f.env(), input, HandoffLimits.defaults(), now);
        HandoffPageService.publish(f.env(), id, HandoffLimits.defaults(), now.plusSeconds(1));
        return id;
    }

    private static void clearProperties() {
        for (String key : List.of(
                "jodoo.ai.handoff.channel.web.issuer",
                "jodoo.ai.handoff.channel.web.client_id",
                "jodoo.ai.handoff.channel.web.authorization_endpoint",
                "jodoo.ai.handoff.channel.web.token_endpoint",
                "jodoo.ai.handoff.channel.web.jwks_uri",
                "jodoo.ai.handoff.channel.web.redirect_uri",
                "jodoo.ai.handoff.channel.web.scope",
                "jodoo.ai.handoff.channel.web.client_secret",
                "jodoo.ai.handoff.channel.wechat.app_id",
                "jodoo.ai.handoff.channel.wechat.app_secret",
                "jodoo.ai.handoff.channel.wechat.login_mode",
                "jodoo.ai.handoff.channel.wechat.oauth_authorize_url",
                "jodoo.ai.handoff.channel.wechat.redirect_uri",
                "jodoo.ai.handoff.channel.wechat.scope",
                "jodoo.ai.handoff.channel.wechat.oauth_token_url",
                "jodoo.ai.handoff.channel.wechat.oauth_userinfo_url",
                "jodoo.ai.handoff.channel.wechat.miniprogram_login_url",
                "jodoo.ai.handoff.channel.wechat.delivery_url",
                "jodoo.ai.handoff.channel.wechat.delivery_token_url"))
            System.clearProperty(key);
    }

    private static final class ProtocolServer implements AutoCloseable {
        final HttpServer server;
        final String base;
        final KeyPair keys;
        final KeyPair otherKeys;
        volatile Map<String, Object> claims = Map.of();
        volatile String alg = "RS256";
        volatile String kid = "kid-1";
        volatile boolean signWithOther;
        volatile String expectedChallenge;
        volatile String oauthTokenError;
        volatile String oauthTokenOpenid = "openid-1";
        volatile String oauthUserinfoOpenid = "openid-1";
        volatile String oauthNickname = "WeChat Bound";
        volatile String miniprogramOpenid = "openid-1";
        volatile String miniprogramError;
        volatile boolean deliveryFail;
        final List<Map<String, String>> tokenForms =
                Collections.synchronizedList(new ArrayList<>());
        final List<String> issuedTokens = Collections.synchronizedList(new ArrayList<>());
        final List<Map<String, String>> wechatGets =
                Collections.synchronizedList(new ArrayList<>());
        final List<Map<String, String>> deliveryPosts =
                Collections.synchronizedList(new ArrayList<>());

        ProtocolServer() throws Exception {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            keys = generator.generateKeyPair();
            otherKeys = generator.generateKeyPair();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            base = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/jwks", ex -> {
                RSAPublicKey pub = (RSAPublicKey) keys.getPublic();
                Map<String, Object> jwk = new LinkedHashMap<>();
                jwk.put("kty", "RSA");
                jwk.put("kid", "kid-1");
                jwk.put("use", "sig");
                jwk.put("alg", "RS256");
                jwk.put("n", unsigned(pub.getModulus()));
                jwk.put("e", unsigned(pub.getPublicExponent()));
                respond(ex, 200, Json.stringify(Map.of("keys", List.of(jwk))));
            });
            server.createContext("/token", ex -> {
                try {
                    Map<String, String> form = parseQuery(new String(
                            ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                    tokenForms.add(form);
                    String verifier = form.get("code_verifier");
                    String challenge = expectedChallenge;
                    boolean valid = "authorization_code".equals(form.get("grant_type"))
                            && WEB_CLIENT_ID.equals(form.get("client_id"))
                            && WEB_CLIENT_SECRET.equals(form.get("client_secret"))
                            && WEB_REDIRECT_URI.equals(form.get("redirect_uri"))
                            && verifier != null && !verifier.isEmpty()
                            && challenge != null && challenge.equals(pkceChallenge(verifier));
                    if (!valid) {
                        respond(ex, 400, "{\"error\":\"invalid_grant\"}");
                        return;
                    }
                    String token = signIdToken(claims, alg, kid, signWithOther);
                    issuedTokens.add(token);
                    Map<String, Object> body = new LinkedHashMap<>();
                    body.put("id_token", token);
                    body.put("access_token", WEB_ACCESS_TOKEN);
                    body.put("token_type", "Bearer");
                    respond(ex, 200, Json.stringify(body));
                } catch (Exception e) {
                    respond(ex, 500, "{\"error\":\"server_error\"}");
                }
            });
            server.createContext("/oauth/token", ex -> {
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                wechatGets.add(q);
                if (oauthTokenError != null) {
                    respond(ex, 200, Json.stringify(Map.of("errcode", 40029,
                            "errmsg", oauthTokenError)));
                    return;
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("access_token", WECHAT_ACCESS_TOKEN);
                body.put("openid", oauthTokenOpenid);
                body.put("expires_in", 7200);
                respond(ex, 200, Json.stringify(body));
            });
            server.createContext("/oauth/userinfo", ex -> {
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                wechatGets.add(q);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("openid", oauthUserinfoOpenid);
                body.put("nickname", oauthNickname);
                body.put("unionid", "union-1");
                respond(ex, 200, Json.stringify(body));
            });
            server.createContext("/miniprogram/login", ex -> {
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                wechatGets.add(q);
                if (miniprogramError != null) {
                    respond(ex, 200, Json.stringify(Map.of("errcode", 40029,
                            "errmsg", miniprogramError)));
                    return;
                }
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("openid", miniprogramOpenid);
                body.put("session_key", WECHAT_SESSION_KEY);
                respond(ex, 200, Json.stringify(body));
            });
            server.createContext("/cgi-bin/token", ex -> {
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                wechatGets.add(q);
                respond(ex, 200, Json.stringify(Map.of("access_token", WECHAT_DELIVERY_TOKEN,
                        "expires_in", 7200)));
            });
            server.createContext("/cgi-bin/message/custom/send", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(),
                        StandardCharsets.UTF_8);
                Map<String, String> rec = new LinkedHashMap<>();
                rec.put("query", String.valueOf(ex.getRequestURI().getRawQuery()));
                rec.put("body", body);
                deliveryPosts.add(rec);
                if (deliveryFail) {
                    respond(ex, 200, "{\"errcode\":40001,\"errmsg\":\"invalid credential\"}");
                    return;
                }
                respond(ex, 200, "{\"errcode\":0,\"errmsg\":\"ok\"}");
            });
            server.start();
        }

        String signIdToken(Map<String, Object> payload, String algorithm, String keyId,
                           boolean other) throws Exception {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", algorithm);
            header.put("typ", "JWT");
            if (keyId != null) header.put("kid", keyId);
            String head = b64(Json.stringify(header).getBytes(StandardCharsets.UTF_8));
            String body = b64(Json.stringify(payload).getBytes(StandardCharsets.UTF_8));
            byte[] signature;
            if ("RS256".equals(algorithm)) {
                Signature signer = Signature.getInstance("SHA256withRSA");
                signer.initSign(other ? otherKeys.getPrivate() : keys.getPrivate());
                signer.update((head + "." + body).getBytes(StandardCharsets.US_ASCII));
                signature = signer.sign();
            } else {
                signature = MessageDigest.getInstance("SHA-256")
                        .digest((head + "." + body).getBytes(StandardCharsets.US_ASCII));
            }
            return head + "." + body + "." + b64(signature);
        }

        private static void respond(HttpExchange ex, int status, String json) {
            try {
                byte[] out = json.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(status, out.length);
                ex.getResponseBody().write(out);
            } catch (Exception ignored) {
                // Test server response failures surface through the client.
            } finally {
                ex.close();
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    @Test("Given the ai addon installed with a web channel configured for OIDC/OAuth 2.0 PKCE against a loopback identity provider and an external-operator profile for the web channel and tenant; when a verification challenge starts for a partner email target, the target authorizes at the loopback token endpoint with the PKCE verifier, and tokens with mismatched state, nonce, audience, issuer, expiry, signature, algorithm or PKCE verifier are presented; then the authorization URL carries response_type code, client_id, redirect_uri, scope, state, nonce and S256 code_challenge without exposing the verifier or client secret, the loopback ID token verifies through JWKS and binds exactly one external identity for the OIDC subject, and every invalid token, state, signature, algorithm or PKCE failure is denied and audited without creating identities or leaking tokens, codes, verifiers or secrets")
    public void oidcPkceAdapterStartsAuthorizationAndVerifiesLoopbackIdToken() throws Exception {
        Fixture f = setup();
        try (ProtocolServer s = new ProtocolServer()) {
            System.setProperty("jodoo.ai.handoff.channel.web.issuer", WEB_ISSUER);
            System.setProperty("jodoo.ai.handoff.channel.web.client_id", WEB_CLIENT_ID);
            System.setProperty("jodoo.ai.handoff.channel.web.authorization_endpoint",
                    s.base + "/authorize");
            System.setProperty("jodoo.ai.handoff.channel.web.token_endpoint", s.base + "/token");
            System.setProperty("jodoo.ai.handoff.channel.web.jwks_uri", s.base + "/jwks");
            System.setProperty("jodoo.ai.handoff.channel.web.redirect_uri", WEB_REDIRECT_URI);
            System.setProperty("jodoo.ai.handoff.channel.web.scope", "openid profile email");
            System.setProperty("jodoo.ai.handoff.channel.web.client_secret", WEB_CLIENT_SECRET);

            int sessionId = session(f, f.agentUid(), "verification_agent", 0, T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());
            int partnerId = f.env().create("res.partner",
                    Map.of("name", "OIDC Partner", "email", "bound@example.com"));
            int identitiesBefore = f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size();
            int usersBefore = f.env().search("res.users", List.of()).size();
            List<String> secrets = new ArrayList<>(List.of(WEB_CLIENT_SECRET, WEB_ACCESS_TOKEN,
                    "bound@example.com", "oidc-sub-1"));

            Map<String, Object> start = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "oidc-ok", "web", TENANT, "res.partner", partnerId), T0);
            String handle = str(start.get("handle"));
            eq("redirected", start.get("state"));
            eq("web", start.get("channel"));
            assertNoLeak(start, List.of("bound@example.com", WEB_CLIENT_SECRET));
            Map<String, Object> state = adapterState(f.env(), handle);
            String authState = str(state.get("state"));
            String nonce = str(state.get("nonce"));
            String verifier = str(state.get("code_verifier"));
            isTrue(authState != null && nonce != null && verifier != null,
                    "adapter state carries state, nonce and verifier");
            secrets.add(verifier);

            Map<String, Object> presented = HandoffVerificationService.present(agentEnv,
                    handleArgs(sessionId, handle), T0.plusSeconds(1));
            eq("redirected", presented.get("state"));
            isTrue(presented.get("presentation") instanceof Map<?, ?>, "presentation returned");
            Map<?, ?> presentation = (Map<?, ?>) presented.get("presentation");
            eq("oidc_pkce", presentation.get("method"));
            String url = str(presentation.get("authorization_url"));
            isTrue(url != null && url.startsWith(s.base + "/authorize?"), "authorization URL");
            eq("code", queryParam(url, "response_type"));
            eq(WEB_CLIENT_ID, queryParam(url, "client_id"));
            eq(WEB_REDIRECT_URI, queryParam(url, "redirect_uri"));
            eq("openid profile email", queryParam(url, "scope"));
            eq(authState, queryParam(url, "state"));
            eq(nonce, queryParam(url, "nonce"));
            eq("S256", queryParam(url, "code_challenge_method"));
            eq(pkceChallenge(verifier), queryParam(url, "code_challenge"));
            assertNoLeak(presented, List.of(verifier, WEB_CLIENT_SECRET));

            s.expectedChallenge = queryParam(url, "code_challenge");
            Instant verifyAt = T0.plusSeconds(5);
            s.claims = oidcClaims("oidc-sub-1", "bound@example.com", true, "OIDC Bound",
                    WEB_ISSUER, WEB_CLIENT_ID, nonce, verifyAt.getEpochSecond() + 600,
                    verifyAt.getEpochSecond());
            Map<String, Object> verified = HandoffVerificationService.verifyChallenge(f.env(),
                    handle, Map.of("state", authState, "code", "oidc-code-1"), verifyAt);
            eq("verified", verified.get("state"));
            eq("web", verified.get("channel"));
            int operatorUid = intOf(verified.get("operator_user_id"));
            int identityId = intOf(verified.get("identity_id"));
            isTrue(operatorUid > 0 && identityId > 0, "verified principal returned");
            eq("OIDC Bound", verified.get("display_name"));
            assertNoLeak(verified, List.of("bound@example.com", "oidc-sub-1", verifier,
                    WEB_CLIENT_SECRET, WEB_ACCESS_TOKEN));
            Map<String, Object> row = challengeRow(f.env(), handle);
            eq("verified", row.get("state"));
            eq(operatorUid, intOf(row.get("verified_operator_user_id")));
            eq(identityId, intOf(row.get("verified_identity_id")));
            isNull(row.get("adapter_state_json"));
            eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(),
                    identitiesBefore + 1);
            eq(f.env().search("res.users", List.of()).size(), usersBefore + 1);
            Map<String, Object> identity = f.env().read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("channel", "tenant", "subject",
                            "display_name", "operator_user_id", "verification_method")).get(0);
            eq("web", identity.get("channel"));
            eq(TENANT, identity.get("tenant"));
            eq("oidc-sub-1", identity.get("subject"));
            eq("OIDC Bound", identity.get("display_name"));
            eq(operatorUid, intOf(identity.get("operator_user_id")));
            eq("oidc_pkce", identity.get("verification_method"));
            Map<String, Object> shadow = f.env().read("res.users", List.of(operatorUid),
                    List.of("login", "password")).get(0);
            isTrue(String.valueOf(shadow.get("login"))
                    .startsWith(HandoffIdentityService.SHADOW_LOGIN_PREFIX), "shadow login");
            Object password = shadow.get("password");
            isTrue(password == null || String.valueOf(password).isBlank(),
                    "shadow principal has no password");
            Map<String, Object> verifiedAudit = auditData(lastAudit(f.env(),
                    "verification.verified", "success"));
            eq("oidc_pkce", verifiedAudit.get("verification_method"));
            eq(identityId, intOf(verifiedAudit.get("identity_id")));
            eq(operatorUid, intOf(verifiedAudit.get("operator_user_id")));
            Map<String, Object> provisionAudit = auditData(lastAudit(f.env(),
                    "identity.provisioned", "success"));
            eq("oidc_pkce", provisionAudit.get("verification_method"));
            eq(1, s.tokenForms.size());
            Map<String, String> form = s.tokenForms.get(0);
            eq("authorization_code", form.get("grant_type"));
            eq("oidc-code-1", form.get("code"));
            eq(WEB_REDIRECT_URI, form.get("redirect_uri"));
            eq(WEB_CLIENT_ID, form.get("client_id"));
            eq(verifier, form.get("code_verifier"));
            eq(WEB_CLIENT_SECRET, form.get("client_secret"));
            for (String token : s.issuedTokens) secrets.add(token);
            secrets.add("oidc-code-1");

            Instant base = T0.plusSeconds(30);
            String[] keys = {"wrong-state", "wrong-nonce", "wrong-aud", "wrong-iss", "expired",
                    "bad-signature", "bad-alg", "bad-pkce"};
            for (int i = 0; i < keys.length; i++) {
                Instant startAt = base.plusSeconds(i * 10L);
                Map<String, Object> negStart = HandoffVerificationService.start(agentEnv,
                        startArgs(sessionId, "oidc-neg-" + keys[i], "web", TENANT,
                                "res.partner", partnerId), startAt);
                String negHandle = str(negStart.get("handle"));
                eq("redirected", negStart.get("state"));
                Map<String, Object> negState = adapterState(f.env(), negHandle);
                String negAuthState = str(negState.get("state"));
                String negNonce = str(negState.get("nonce"));
                String negVerifier = str(negState.get("code_verifier"));
                secrets.add(negVerifier);
                String code = "oidc-code-" + i;
                secrets.add(code);
                Instant negNow = startAt.plusSeconds(5);
                long epoch = negNow.getEpochSecond();
                s.expectedChallenge = pkceChallenge(negVerifier);
                s.alg = "RS256";
                s.kid = "kid-1";
                s.signWithOther = false;
                s.claims = oidcClaims("oidc-sub-1", "bound@example.com", true, "OIDC Bound",
                        WEB_ISSUER, WEB_CLIENT_ID, negNonce, epoch + 600, epoch);
                Map<String, Object> assertion = new LinkedHashMap<>();
                assertion.put("state", negAuthState);
                assertion.put("code", code);
                switch (keys[i]) {
                    case "wrong-state" -> assertion.put("state", "wrong-state");
                    case "wrong-nonce" -> s.claims = oidcClaims("oidc-sub-1", "bound@example.com",
                            true, "OIDC Bound", WEB_ISSUER, WEB_CLIENT_ID, "wrong-nonce",
                            epoch + 600, epoch);
                    case "wrong-aud" -> s.claims = oidcClaims("oidc-sub-1", "bound@example.com",
                            true, "OIDC Bound", WEB_ISSUER, "other-client", negNonce,
                            epoch + 600, epoch);
                    case "wrong-iss" -> s.claims = oidcClaims("oidc-sub-1", "bound@example.com",
                            true, "OIDC Bound", "https://evil.example", WEB_CLIENT_ID,
                            negNonce, epoch + 600, epoch);
                    case "expired" -> s.claims = oidcClaims("oidc-sub-1", "bound@example.com",
                            true, "OIDC Bound", WEB_ISSUER, WEB_CLIENT_ID, negNonce,
                            epoch - 10, epoch - 600);
                    case "bad-signature" -> s.signWithOther = true;
                    case "bad-alg" -> s.alg = "HS256";
                    case "bad-pkce" -> {
                        Map<String, Object> mutated = new LinkedHashMap<>(negState);
                        mutated.put("code_verifier", "wrong-verifier-" + i);
                        f.env().write(AiHandoffDefs.VERIFICATION_CHALLENGE,
                                List.of(f.env().search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                                        List.of(List.of("handle", "=", negHandle))).get(0)),
                                Map.of("adapter_state_json", Json.stringify(mutated)));
                    }
                    default -> throw new IllegalStateException(keys[i]);
                }
                int formsBefore = s.tokenForms.size();
                expectDenied(f, negHandle, assertion, negNow);
                if ("wrong-state".equals(keys[i])) eq(formsBefore, s.tokenForms.size());
                eq(f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size(),
                        identitiesBefore + 1);
                eq(f.env().search("res.users", List.of()).size(), usersBefore + 1);
                eq(1L, auditCount(f.env(), "identity.provisioned", "success"));
                eq(0L, auditCount(f.env(), "identity.matched", "success"));
            }
            for (String token : s.issuedTokens) secrets.add(token);
            assertNoSecretsInAudits(f.env(), secrets);
        } finally {
            clearProperties();
        }
    }

    @Test("Given the ai addon installed with a wechat channel configured against loopback WeChat OAuth 2.0 and Mini Program endpoints and an external-operator profile for the wechat channel and tenant; when an interaction-target challenge verifies through WeChat OAuth 2.0, then through WeChat Mini Program, and mismatched state, provider errors and mismatched openid responses are presented; then the WeChat OAuth 2.0 authorization URL carries appid, redirect_uri, response_type code, scope and state, the code exchanges server-side for openid and nickname and the Mini Program code exchanges for openid only, the bound external identity is matched without exposing access tokens, session keys or app secrets in responses, status or audits, and invalid state, provider errors and mismatched openid fail closed with audit and no new identities")
    public void wechatOAuthAndMiniProgramExchangeCodesAndRejectMismatches() throws Exception {
        Fixture f = setup();
        try (ProtocolServer s = new ProtocolServer()) {
            System.setProperty("jodoo.ai.handoff.channel.wechat.app_id", WECHAT_APP_ID);
            System.setProperty("jodoo.ai.handoff.channel.wechat.app_secret", WECHAT_APP_SECRET);
            System.setProperty("jodoo.ai.handoff.channel.wechat.login_mode", "oauth");
            System.setProperty("jodoo.ai.handoff.channel.wechat.oauth_authorize_url",
                    s.base + "/oauth/authorize");
            System.setProperty("jodoo.ai.handoff.channel.wechat.redirect_uri", WECHAT_REDIRECT_URI);
            System.setProperty("jodoo.ai.handoff.channel.wechat.scope", "snsapi_login");
            System.setProperty("jodoo.ai.handoff.channel.wechat.oauth_token_url",
                    s.base + "/oauth/token");
            System.setProperty("jodoo.ai.handoff.channel.wechat.oauth_userinfo_url",
                    s.base + "/oauth/userinfo");
            System.setProperty("jodoo.ai.handoff.channel.wechat.miniprogram_login_url",
                    s.base + "/miniprogram/login");

            Map<String, Object> seeded = HandoffIdentityService.resolveVerified(f.env(), "wechat",
                    TENANT, Map.of("channel", "wechat", "tenant", TENANT, "subject", "openid-1",
                            "target_subject", "openid-1", "display_name", "WeChat Bound",
                            "method", "wechat_oauth"), T0);
            int identityId = intOf(seeded.get("identity_id"));
            int shadowUid = intOf(seeded.get("operator_user_id"));
            isTrue(identityId > 0 && shadowUid > 0, "verified wechat identity seeded");
            int identitiesBefore = f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size();
            int usersBefore = f.env().search("res.users", List.of()).size();
            List<String> secrets = new ArrayList<>(List.of(WECHAT_APP_SECRET,
                    WECHAT_ACCESS_TOKEN, WECHAT_SESSION_KEY, "openid-1", "wx-code-1",
                    "wx-code-mini-1"));

            int sessionId = session(f, f.agentUid(), "verification_agent", shadowUid,
                    T0.toEpochMilli());
            Env agentEnv = userEnv(f, f.agentUid());

            Instant oauthAt = T0.plusSeconds(10);
            Map<String, Object> start1 = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "wx-oauth-1", "wechat", TENANT, null, 0), oauthAt);
            String handle1 = str(start1.get("handle"));
            eq("redirected", start1.get("state"));
            eq("wechat", start1.get("channel"));
            assertNoLeak(start1, List.of("openid-1", WECHAT_APP_SECRET));
            Map<String, Object> row1 = challengeRow(f.env(), handle1);
            eq("interaction", row1.get("target_kind"));
            eq("openid-1", row1.get("target_subject"));
            eq(identityId, intOf(row1.get("target_identity_id")));
            eq(shadowUid, intOf(row1.get("operator_user_id")));
            Map<String, Object> state1 = adapterState(f.env(), handle1);
            String authState1 = str(state1.get("state"));
            Map<String, Object> presented1 = HandoffVerificationService.present(agentEnv,
                    handleArgs(sessionId, handle1), oauthAt.plusSeconds(1));
            Map<?, ?> presentation1 = (Map<?, ?>) presented1.get("presentation");
            eq("wechat_oauth", presentation1.get("method"));
            String url = str(presentation1.get("authorization_url"));
            isTrue(url != null && url.startsWith(s.base + "/oauth/authorize?"),
                    "wechat oauth authorization URL");
            eq(WECHAT_APP_ID, queryParam(url, "appid"));
            eq(WECHAT_REDIRECT_URI, queryParam(url, "redirect_uri"));
            eq("code", queryParam(url, "response_type"));
            eq("snsapi_login", queryParam(url, "scope"));
            eq(authState1, queryParam(url, "state"));
            assertNoLeak(presented1, List.of(WECHAT_APP_SECRET, WECHAT_ACCESS_TOKEN, "openid-1"));

            Instant oauthVerifyAt = oauthAt.plusSeconds(5);
            Map<String, Object> verified1 = HandoffVerificationService.verifyChallenge(f.env(),
                    handle1, Map.of("state", authState1, "code", "wx-code-1"), oauthVerifyAt);
            eq("verified", verified1.get("state"));
            eq("wechat", verified1.get("channel"));
            eq(shadowUid, intOf(verified1.get("operator_user_id")));
            eq(identityId, intOf(verified1.get("identity_id")));
            eq("WeChat Bound", verified1.get("display_name"));
            assertNoLeak(verified1, secrets);
            Map<String, Object> row1After = challengeRow(f.env(), handle1);
            eq("verified", row1After.get("state"));
            eq(identityId, intOf(row1After.get("verified_identity_id")));
            eq(shadowUid, intOf(row1After.get("verified_operator_user_id")));
            isNull(row1After.get("adapter_state_json"));
            Map<String, Object> verifiedAudit1 = auditData(lastAudit(f.env(),
                    "verification.verified", "success"));
            eq("wechat_oauth", verifiedAudit1.get("verification_method"));
            eq(1L, auditCount(f.env(), "identity.matched", "success"));
            eq(1L, auditCount(f.env(), "identity.provisioned", "success"));
            eq(identitiesBefore, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());
            eq(usersBefore, f.env().search("res.users", List.of()).size());
            boolean tokenCall = false;
            boolean userinfoCall = false;
            for (Map<String, String> q : s.wechatGets) {
                if (WECHAT_APP_ID.equals(q.get("appid"))
                        && WECHAT_APP_SECRET.equals(q.get("secret"))
                        && "wx-code-1".equals(q.get("code"))
                        && "authorization_code".equals(q.get("grant_type")))
                    tokenCall = true;
                if (WECHAT_ACCESS_TOKEN.equals(q.get("access_token"))
                        && "openid-1".equals(q.get("openid")))
                    userinfoCall = true;
            }
            isTrue(tokenCall, "server-side oauth code exchange");
            isTrue(userinfoCall, "server-side oauth userinfo lookup");
            Map<String, Object> status1 = HandoffVerificationService.status(agentEnv,
                    handleArgs(sessionId, handle1), oauthAt.plusSeconds(6));
            eq("verified", status1.get("state"));
            eq(shadowUid, intOf(status1.get("operator_user_id")));
            eq(identityId, intOf(status1.get("identity_id")));
            assertNoLeak(status1, secrets);

            System.setProperty("jodoo.ai.handoff.channel.wechat.login_mode", "miniprogram");
            Instant miniAt = T0.plusSeconds(30);
            Map<String, Object> start2 = HandoffVerificationService.start(agentEnv,
                    startArgs(sessionId, "wx-mini-1", "wechat", TENANT, null, 0), miniAt);
            String handle2 = str(start2.get("handle"));
            eq("pending", start2.get("state"));
            Map<String, Object> row2 = challengeRow(f.env(), handle2);
            eq("openid-1", row2.get("target_subject"));
            eq(identityId, intOf(row2.get("target_identity_id")));
            Map<String, Object> state2 = adapterState(f.env(), handle2);
            String authState2 = str(state2.get("state"));
            Map<String, Object> presented2 = HandoffVerificationService.present(agentEnv,
                    handleArgs(sessionId, handle2), miniAt.plusSeconds(1));
            Map<?, ?> presentation2 = (Map<?, ?>) presented2.get("presentation");
            eq("wechat_miniprogram", presentation2.get("method"));
            eq(WECHAT_APP_ID, presentation2.get("app_id"));
            eq("Complete WeChat Mini Program login", presentation2.get("prompt"));
            assertNoLeak(presented2, List.of(WECHAT_APP_SECRET, WECHAT_SESSION_KEY, "openid-1"));
            Instant miniVerifyAt = miniAt.plusSeconds(5);
            Map<String, Object> verified2 = HandoffVerificationService.verifyChallenge(f.env(),
                    handle2, Map.of("state", authState2, "code", "wx-code-mini-1"),
                    miniVerifyAt);
            eq("verified", verified2.get("state"));
            eq(identityId, intOf(verified2.get("identity_id")));
            eq(shadowUid, intOf(verified2.get("operator_user_id")));
            eq("WeChat Bound", verified2.get("display_name"));
            assertNoLeak(verified2, secrets);
            Map<String, Object> verifiedAudit2 = auditData(lastAudit(f.env(),
                    "verification.verified", "success"));
            eq("wechat_miniprogram", verifiedAudit2.get("verification_method"));
            eq(2L, auditCount(f.env(), "identity.matched", "success"));
            eq(1L, auditCount(f.env(), "identity.provisioned", "success"));
            boolean miniCall = false;
            for (Map<String, String> q : s.wechatGets)
                if (WECHAT_APP_ID.equals(q.get("appid"))
                        && WECHAT_APP_SECRET.equals(q.get("secret"))
                        && "wx-code-mini-1".equals(q.get("js_code"))
                        && "authorization_code".equals(q.get("grant_type")))
                    miniCall = true;
            isTrue(miniCall, "server-side miniprogram code exchange");
            isNull(challengeRow(f.env(), handle2).get("adapter_state_json"));
            eq(identitiesBefore, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());
            eq(usersBefore, f.env().search("res.users", List.of()).size());

            Instant negBase = T0.plusSeconds(60);
            String[] keys = {"wrong-state", "provider-error", "openid-mismatch", "mini-mismatch"};
            for (int i = 0; i < keys.length; i++) {
                String mode = "mini-mismatch".equals(keys[i]) ? "miniprogram" : "oauth";
                System.setProperty("jodoo.ai.handoff.channel.wechat.login_mode", mode);
                s.oauthTokenError = null;
                s.oauthUserinfoOpenid = "openid-1";
                s.miniprogramError = null;
                s.miniprogramOpenid = "openid-1";
                Instant startAt = negBase.plusSeconds(i * 10L);
                Map<String, Object> negStart = HandoffVerificationService.start(agentEnv,
                        startArgs(sessionId, "wx-neg-" + keys[i], "wechat", TENANT, null, 0),
                        startAt);
                String negHandle = str(negStart.get("handle"));
                Map<String, Object> negState = adapterState(f.env(), negHandle);
                String negAuthState = str(negState.get("state"));
                String code = "wx-code-neg-" + i;
                secrets.add(code);
                Map<String, Object> assertion = new LinkedHashMap<>();
                assertion.put("state", negAuthState);
                assertion.put("code", code);
                switch (keys[i]) {
                    case "wrong-state" -> assertion.put("state", "wrong-state");
                    case "provider-error" -> s.oauthTokenError = "invalid code";
                    case "openid-mismatch" -> s.oauthUserinfoOpenid = "other-openid";
                    case "mini-mismatch" -> s.miniprogramOpenid = "other-openid";
                    default -> throw new IllegalStateException(keys[i]);
                }
                expectDenied(f, negHandle, assertion, startAt.plusSeconds(5));
                eq(identitiesBefore, f.env().search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of()).size());
                eq(usersBefore, f.env().search("res.users", List.of()).size());
                eq(2L, auditCount(f.env(), "identity.matched", "success"));
                eq(1L, auditCount(f.env(), "identity.provisioned", "success"));
            }
            assertNoSecretsInAudits(f.env(), secrets);
        } finally {
            clearProperties();
        }
    }

    @Test("Given a published handoff page bound to a shadow operator with a verified WeChat external identity and a loopback WeChat delivery endpoint; when delivery uses the wechat channel with a system-resolved recipient subject and then a provider error occurs, and the ai addon is uninstalled; then the WeChat delivery request is sent only to the bound identity subject with the schema-validated descriptor and no page token or session secret, successful delivery is audited, provider failure rolls back delivery and fails closed with audited denial, and uninstalling the ai addon withdraws the OIDC and WeChat channel adapters with its generation")
    public void channelDeliverySendsToResolvedRecipientAndFailsClosed() throws Exception {
        Fixture f = setup();
        try (ProtocolServer s = new ProtocolServer()) {
            System.setProperty("jodoo.ai.handoff.channel.wechat.app_id", WECHAT_APP_ID);
            System.setProperty("jodoo.ai.handoff.channel.wechat.app_secret", WECHAT_APP_SECRET);
            System.setProperty("jodoo.ai.handoff.channel.wechat.login_mode", "oauth");
            System.setProperty("jodoo.ai.handoff.channel.wechat.delivery_url",
                    s.base + "/cgi-bin/message/custom/send");
            System.setProperty("jodoo.ai.handoff.channel.wechat.delivery_token_url",
                    s.base + "/cgi-bin/token");

            Map<String, Object> seeded = HandoffIdentityService.resolveVerified(f.env(), "wechat",
                    TENANT, Map.of("channel", "wechat", "tenant", TENANT,
                            "subject", "openid-deliver-1", "target_subject", "openid-deliver-1",
                            "display_name", "Delivery Bound", "method", "wechat_oauth"), T0);
            int identityId = intOf(seeded.get("identity_id"));
            int shadowUid = intOf(seeded.get("operator_user_id"));
            isTrue(identityId > 0 && shadowUid > 0, "verified wechat identity seeded");
            int pageId = createPage(f, "WeChat delivery", shadowUid, identityId, T0.plusSeconds(5));
            Instant now = T0.plusSeconds(10);

            Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(f.env(),
                    pageId, "wechat", List.of("url"), "idem-wx-deliver-1", now);
            String validated = HandoffJsonSchema.validateDescriptor(descriptor);
            Map<String, Object> parsed = Json.object(validated);
            eq(pageId, intOf(parsed.get("page_id")));
            eq("wechat", parsed.get("channel"));
            eq(List.of("url"), parsed.get("modes"));
            isTrue(parsed.get("delivery_ref") != null, "delivery reference present");
            eq(1, s.deliveryPosts.size());
            Map<String, String> sent = s.deliveryPosts.get(0);
            isTrue(String.valueOf(sent.get("query")).contains(
                    "access_token=" + WECHAT_DELIVERY_TOKEN), "delivery access token");
            Map<String, Object> body = Json.object(sent.get("body"));
            eq("openid-deliver-1", body.get("touser"));
            eq("text", body.get("msgtype"));
            Object textRaw = body.get("text");
            isTrue(textRaw instanceof Map<?, ?>, "text payload");
            String content = str(((Map<?, ?>) textRaw).get("content"));
            Map<String, Object> contentMap = Json.object(content);
            eq(contentMap.keySet(), java.util.Set.of("page_id", "version", "delivery_ref",
                    "modes", "expires_at", "channel"));
            eq(pageId, intOf(contentMap.get("page_id")));
            eq("wechat", contentMap.get("channel"));
            isFalse(content.contains("page_token"), "no page token in delivery");
            isFalse(content.contains("session_token"), "no session token in delivery");
            isFalse(content.contains("exchange_code"), "no exchange code in delivery");
            isFalse(content.contains("csrf"), "no csrf secret in delivery");
            boolean tokenFetch = false;
            for (Map<String, String> q : s.wechatGets)
                if ("client_credential".equals(q.get("grant_type"))
                        && WECHAT_APP_ID.equals(q.get("appid"))
                        && WECHAT_APP_SECRET.equals(q.get("secret")))
                    tokenFetch = true;
            isTrue(tokenFetch, "server-side delivery token fetch");
            eq(1L, pageAuditCount(f.env(), pageId, "delivered", "success"));
            List<Integer> deliveries = f.env().search(AiHandoffDefs.DELIVERY,
                    List.of(List.of("page_id", "=", pageId)));
            eq(1, deliveries.size());
            eq("active", f.env().read(AiHandoffDefs.DELIVERY, deliveries, List.of("state"))
                    .get(0).get("state"));

            s.deliveryFail = true;
            long deniedBefore = pageAuditCount(f.env(), pageId, "access.denied", "denied");
            Throwable failed = throwsOf(IllegalArgumentException.class,
                    () -> HandoffDeliveryService.deliverToBoundOperator(f.env(), pageId, "wechat",
                            List.of("url"), "idem-wx-deliver-2", now.plusSeconds(2)));
            eq("handoff page is not available", failed.getMessage());
            eq(2, s.deliveryPosts.size());
            eq(1, f.env().search(AiHandoffDefs.DELIVERY,
                    List.of(List.of("page_id", "=", pageId))).size());
            eq("active", f.env().read(AiHandoffDefs.DELIVERY, deliveries, List.of("state"))
                    .get(0).get("state"));
            eq("delivered", f.env().read(AiHandoffDefs.PAGE, pageId, "delivery_status"));
            isTrue(pageAuditCount(f.env(), pageId, "access.denied", "denied") >= deniedBefore + 1,
                    "provider failure audited as denied");
            Map<String, Object> deniedAudit = lastPageAudit(f.env(), pageId, "access.denied",
                    "denied");
            eq("channel delivery failed", deniedAudit.get("reason"));
            assertNoSecretsInPageAudits(f.env(), pageId, List.of(WECHAT_APP_SECRET,
                    WECHAT_DELIVERY_TOKEN, "openid-deliver-1"));

            f.modules().uninstall("ai");
            Env after = new Env(f.manager().current(), f.memory());
            isTrue(HandoffChannels.describe(after).isEmpty(),
                    "uninstall must withdraw channel adapters with the generation");
            isTrue(HandoffChannels.spec(after, "web") == null,
                    "OIDC web adapter withdrawn with the ai generation");
            isTrue(HandoffChannels.spec(after, "wechat") == null,
                    "WeChat adapter withdrawn with the ai generation");
        } finally {
            clearProperties();
        }
    }
}
