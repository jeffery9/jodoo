package jodoo.core.bdd;

import com.sun.net.httpserver.HttpServer;
import jodoo.core.bus.BusDefs;
import jodoo.core.bus.BusService;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.ServerConfig;
import jodoo.host.WebhookComposition;
import jodoo.core.http.ApiTokenService;
import jodoo.core.http.JodooServer;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AutomationService;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.WebhookEventSource;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.message.WebhookDefs;
import jodoo.core.message.WebhookSecretResolver;
import jodoo.core.message.WebhookService;
import jodoo.core.meta.AutomationHook;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.AccessError;
import jodoo.core.security.MaskingService;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Before;
import jodoo.core.test.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/webhook.feature. */
public class WebhookBddTest {
    private static final String SECRET = "webhook-secret-a";
    private static final String KEY_ID = "webhook.secret";

    private static final class Runtime {
        final RegistryManager mgr;
        final Store store;
        final Env root;
        final MessageService messages;
        final WebhookService hooks;

        Runtime() {
            this(null, null);
        }

        /** Host composition over an existing store/registry, with a fresh channel registry. */
        Runtime(RegistryManager manager, Store backing) {
            List<ModelDef> defs = new ArrayList<>(Fixtures.baseModels());
            defs.addAll(WebhookDefs.defs());
            defs.addAll(BusDefs.defs());
            mgr = manager == null ? RegistryPresets.withResModels(defs) : manager;
            store = backing == null ? new MemoryStore() : backing;
            root = new Env(mgr.current(), store);
            messages = new MessageService(0, 0);
            hooks = new WebhookService(messages);
        }
    }

    private static final class Receiver implements AutoCloseable {
        final HttpServer http;
        final List<String> bodies = new ArrayList<>();
        final List<String> signatures = new ArrayList<>();
        final List<String> signedBodies = new ArrayList<>();
        final List<String> signatureIds = new ArrayList<>();
        final AtomicInteger retryCalls = new AtomicInteger();
        final AtomicInteger retryFailures = new AtomicInteger();

        Receiver() throws Exception {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            http.createContext("/a", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                bodies.add(body);
                signedBodies.add(body);
                signatures.add(String.valueOf(ex.getRequestHeaders().getFirst("X-Jodoo-Signature")));
                signatureIds.add(String.valueOf(ex.getRequestHeaders().getFirst("X-Jodoo-Signature-Id")));
                ex.sendResponseHeaders(200, -1);
                ex.close();
            });
            http.createContext("/b", ex -> {
                bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                ex.sendResponseHeaders(200, -1);
                ex.close();
            });
            http.createContext("/retry", ex -> {
                bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                int call = retryCalls.incrementAndGet();
                ex.sendResponseHeaders(call <= retryFailures.get() ? 500 : 200, -1);
                ex.close();
            });
            http.start();
        }

        int port() { return http.getAddress().getPort(); }
        String url(String path) { return "http://127.0.0.1:" + port() + path; }

        @Override public void close() { http.stop(0); }
    }

    private Runtime rt;
    private Receiver receiver;
    private int endpointA;
    private int endpointB;

    @Before
    public void setup() throws Exception {
        Neutralization.setConfigOverride(null);
        MaskingService.setKey(KEY_ID, "webhook-test-key-material");
        rt = new Runtime();
        receiver = new Receiver();
        endpointA = rt.hooks.register(rt.root, endpoint("/a", SECRET, "order.confirmed",
                "sale.order", "sig-a", true));
        endpointB = rt.hooks.register(rt.root, endpoint("/b", "webhook-secret-b",
                "order.confirmed", null, null, true));
    }

    @After
    public void teardown() {
        receiver.close();
        Neutralization.setConfigOverride(null);
        MaskingService.removeKey(KEY_ID);
    }

    private Map<String, Object> endpoint(String path, String secret, String event,
                                         String model, String signatureId, boolean active) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", "endpoint" + path.replace('/', '-'));
        vals.put("url", receiver.url(path));
        vals.put("secret", secret);
        vals.put("event", event);
        if (model != null) vals.put("model_name", model);
        if (signatureId != null) vals.put("signature_id", signatureId);
        vals.put("active", active);
        return vals;
    }

    private static String sign(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("cannot sign webhook payload", e);
        }
    }

    private static List<Map<String, Object>> deliveries(Runtime r) {
        return r.root.searchRead(WebhookDefs.DELIVERY, List.of(), List.of());
    }

    private static HttpResponse<String> postWebhook(HttpClient http, String url, String body,
                                                     String signature, String timestamp,
                                                     String nonce) throws Exception {
        return postWebhook(http, url, body, signature, timestamp, nonce, null);
    }

    private static HttpResponse<String> postWebhook(HttpClient http, String url, String body,
                                                     String signature, String timestamp,
                                                     String nonce,
                                                     String authorization) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(new URI(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) b.header("X-Jodoo-Signature", signature);
        if (timestamp != null) b.header("X-Jodoo-Timestamp", timestamp);
        if (nonce != null) b.header("X-Jodoo-Nonce", nonce);
        if (authorization != null) b.header("Authorization", authorization);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test("Given an Env-backed webhook registry and a loopback HTTP receiver; when I register a signed endpoint and hostile endpoint declarations; then only the loopback allowlisted endpoint is registered and descriptors and ordinary reads never expose the signing secret")
    public void endpointRegistrationIsAllowlistedAndSecretFree() throws Exception {
        eq(rt.hooks.describe().size(), 2);
        String descriptors = String.valueOf(rt.hooks.describe());
        isFalse(descriptors.contains(SECRET), descriptors);
        isFalse(descriptors.contains("sig-a"), descriptors);
        Env restricted = new Env(rt.mgr.current(), rt.store, 9);
        eq(restricted.read(WebhookDefs.ENDPOINT, List.of(endpointA),
                List.of("secret")).get(0).get("secret"), "******");

        Map<String, Object> hostile = endpoint("/a", SECRET, "order.confirmed", null, null, true);
        for (String url : List.of("http://169.254.169.254/latest/meta-data",
                "http://127.0.0.1:" + receiver.port() + "/a?token=" + SECRET,
                "http://user:pass@127.0.0.1/a", "ftp://127.0.0.1/a",
                "http://127.0.0.1:" + receiver.port() + "/a#frag")) {
            hostile.put("url", url);
            throwsOf(IllegalArgumentException.class, () -> rt.hooks.register(rt.root, hostile));
        }
        hostile.put("url", receiver.url("/a"));
        hostile.put("event", "order.confirmed; DROP TABLE");
        throwsOf(IllegalArgumentException.class, () -> rt.hooks.register(rt.root, hostile));
        hostile.put("event", "order.confirmed");
        hostile.put("secret", "");
        throwsOf(IllegalArgumentException.class, () -> rt.hooks.register(rt.root, hostile));
        eq(rt.root.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of("id")).size(), 2);
    }

    @Test("Given two active endpoints for the same event plus a filtered and an inactive one; when the event fires against the loopback receiver; then each active matching endpoint receives one signed request, one delivery audit row per endpoint records status, signature id and idempotency key, and deactivating an endpoint withdraws its channel from further fan-out")
    public void eventFanOutProducesIndependentReceiptsAndAudit() throws Exception {
        int filtered = rt.hooks.register(rt.root, endpoint("/b", "webhook-secret-c",
                "order.confirmed", "res.partner", null, true));
        int inactive = rt.hooks.register(rt.root, endpoint("/b", "webhook-secret-d",
                "order.confirmed", null, null, false));
        List<DeliveryReceipt> receipts = rt.hooks.fire(rt.root, "order.confirmed",
                "sale.order", "Order confirmed", "SO-1", "evt-1");
        size(receipts, 2);
        eq(receipts.get(0).status(), DeliveryReceipt.Status.SENT);
        eq(receipts.get(1).status(), DeliveryReceipt.Status.SENT);
        eq(receiver.bodies.size(), 2);
        eq(receiver.signatures.size(), 1);
        eq(receiver.signatures.get(0), sign(receiver.bodies.get(0), SECRET));
        eq(receiver.signatureIds.get(0), "sig-a");
        isTrue(receiver.bodies.get(0).contains("SO-1"), receiver.bodies.get(0));

        List<Map<String, Object>> rows = deliveries(rt);
        size(rows, 2);
        eq(rows.get(0).get("status"), "SENT");
        eq(rows.get(0).get("response_code"), 200);
        eq(rows.get(0).get("idempotency_key"), "evt-1");
        eq(rows.get(0).get("signature_id"), "sig-a");
        isFalse(String.valueOf(rows).contains(SECRET), String.valueOf(rows));
        isFalse(String.valueOf(rt.messages.receipts()).contains(SECRET));

        isTrue(rt.hooks.deactivate(rt.root, endpointA), "endpoint A was active");
        eq(rt.hooks.describe().size(), 3);
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order",
                "Order confirmed", "SO-2", "evt-2"), 1);
        eq(deliveries(rt).size(), 3);
        size(rt.hooks.fire(rt.root, "other.event", "sale.order",
                "Unknown", "SO-3", "evt-3"), 0);
        eq(deliveries(rt).size(), 3);
        eq(rt.root.read(WebhookDefs.ENDPOINT, filtered, "active"), Boolean.TRUE);
        eq(rt.root.read(WebhookDefs.ENDPOINT, inactive, "active"), Boolean.FALSE);
    }

    @Test("Given a signed endpoint and an inbound router; when a timestamped and nonced webhook is ingested and then replayed; then the first request is routed once and every replay or stale timestamp is rejected, and a wrong signature is rejected without reaching the router or consuming the nonce")
    public void inboundReplayWindowAndSignatureFailClosed() throws Exception {
        List<MessageEnvelope> routed = new ArrayList<>();
        rt.messages.addRouter((env, envelope) -> routed.add(envelope));
        long now = Instant.now().getEpochSecond();
        String first = Json.stringify(Map.of("id", "in-1", "from", "agent-1",
                "body", "Sensor alert", "idempotency_key", "nonce-1"));
        String signature = sign(now + ".nonce-1." + first, SECRET);
        eq(rt.hooks.ingest(rt.root, endpointA, first, signature, now, "nonce-1").status(),
                DeliveryReceipt.Status.RECEIVED);
        size(routed, 1);
        eq(routed.get(0).body(), "Sensor alert");
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, first, signature, now, "nonce-1"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, first,
                        sign((now - 301) + ".nonce-3." + first, SECRET), now - 301, "nonce-3"));
        String forged = Json.stringify(Map.of("id", "in-2", "from", "agent-2",
                "body", "Forged", "idempotency_key", "nonce-2"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, forged, "bad-signature", now, "nonce-2"));
        eq(rt.hooks.ingest(rt.root, endpointA, forged,
                sign(now + ".nonce-2." + forged, SECRET), now, "nonce-2").status(),
                DeliveryReceipt.Status.RECEIVED);
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, forged,
                        sign(now + ".nonce-2." + forged, SECRET), now, "nonce-2"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, 999, first, signature, now, "nonce-4"));
        size(routed, 2);
        isFalse(String.valueOf(rt.messages.receipts()).contains(SECRET));
    }

    @Test("Given an active signed endpoint on a neutralized database; when I fire an event or ingest a webhook and then clear neutralization; then both directions are blocked before the loopback receiver is touched, and oversized payloads and forged event identifiers are rejected")
    public void neutralizationAndHostileInputsFailClosed() throws Exception {
        Neutralization.setConfigOverride(true);
        int before = receiver.bodies.size();
        throwsOf(Neutralization.NeutralizedException.class,
                () -> rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B", "evt-n"));
        throwsOf(Neutralization.NeutralizedException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, "{}", "sig",
                        Instant.now().getEpochSecond(), "nonce-n"));
        eq(receiver.bodies.size(), before);
        eq(deliveries(rt).size(), 0);
        Neutralization.setConfigOverride(null);

        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.fire(rt.root, "order.confirmed", "sale.order",
                        "Oversized", "x".repeat(70 * 1024), "evt-big"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.fire(rt.root, "order.confirmed; DROP TABLE", "sale.order",
                        "Forged", "B", "evt-bad"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "B", "B", ""));
        eq(receiver.bodies.size(), before);
        eq(deliveries(rt).size(), 0);
    }

    @Test("Given endpoints with declared retry policies and a receiver failing its first attempts; when the event fires with hostile retry declarations and then with valid ones; then hostile policies are rejected and each bounded attempt produces its own audit row")
    public void endpointRetryPolicyIsBoundedAndAudited() throws Exception {
        Map<String, Object> hostile = endpoint("/retry", "webhook-secret-r", "invoice.retry",
                null, null, true);
        for (Object attempts : List.of(9, -1, "three")) {
            hostile.put("max_attempts", attempts);
            throwsOf(IllegalArgumentException.class, () -> rt.hooks.register(rt.root, hostile));
        }
        hostile.put("max_attempts", 3);
        hostile.put("backoff_millis", 1001);
        throwsOf(IllegalArgumentException.class, () -> rt.hooks.register(rt.root, hostile));
        eq(rt.root.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of("id")).size(), 2);

        hostile.put("backoff_millis", 1);
        int retryId = rt.hooks.register(rt.root, hostile);
        receiver.retryFailures.set(2);
        List<DeliveryReceipt> receipts = rt.hooks.fire(rt.root, "invoice.retry", "sale.order",
                "Retry", "R-1", "evt-retry");
        size(receipts, 1);
        eq(receipts.get(0).status(), DeliveryReceipt.Status.SENT);
        eq(receiver.retryCalls.get(), 3);
        List<Map<String, Object>> rows = deliveries(rt);
        size(rows, 3);
        eq(rows.get(0).get("status"), "FAILED");
        eq(rows.get(1).get("status"), "FAILED");
        eq(rows.get(2).get("status"), "SENT");
        eq(rows.get(0).get("attempt"), 1);
        eq(rows.get(1).get("attempt"), 2);
        eq(rows.get(2).get("attempt"), 3);
        for (Map<String, Object> row : rows) {
            eq(row.get("endpoint_id"), retryId);
            eq(row.get("idempotency_key"), "evt-retry");
        }
        isFalse(String.valueOf(rows).contains("webhook-secret-r"), String.valueOf(rows));

        Map<String, Object> bounded = endpoint("/retry", "webhook-secret-s", "invoice.fail",
                null, null, true);
        bounded.put("max_attempts", 2);
        rt.hooks.register(rt.root, bounded);
        receiver.retryFailures.set(99);
        int before = receiver.retryCalls.get();
        List<DeliveryReceipt> failed = rt.hooks.fire(rt.root, "invoice.fail", "sale.order",
                "Retry", "R-2", "evt-fail");
        size(failed, 1);
        eq(failed.get(0).status(), DeliveryReceipt.Status.FAILED);
        eq(receiver.retryCalls.get() - before, 2);
        eq(deliveries(rt).size(), 5);
    }

    @Test("Given a real JodooServer with an opt-in webhook ingestor and a signed endpoint; when signed, replayed, forged and hostile HTTP requests are posted to the webhook route; then only the first valid request routes, every rejection is a bounded JSON error and the disabled route stays closed")
    public void httpWebhookRouteVerifiesSignaturesAndReplay() throws Exception {
        List<MessageEnvelope> routed = new ArrayList<>();
        rt.messages.addRouter((env, envelope) -> routed.add(envelope));
        RpcServer rpc = new RpcServer(rt.mgr, rt.store,
                new ModuleManager(rt.mgr, rt.store), true, true, true);
        JodooServer srv = new JodooServer(rpc,
                ServerConfig.builder().webhooksEnabled(true).build())
                .withWebhookIngestor((id, body, signature, timestamp, nonce, authorization) -> {
                    DeliveryReceipt receipt = rt.hooks.ingest(rt.root, id, body,
                            signature, timestamp, nonce);
                    return new RpcServer.Reply(200, Json.stringify(Map.of(
                            "status", receipt.status().name(), "channel", receipt.channel())));
                });
        int port = srv.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port + "/webhook/" + endpointA;
            long now = Instant.now().getEpochSecond();
            String body = Json.stringify(Map.of("id", "http-1", "from", "agent-http",
                    "body", "HTTP alert", "idempotency_key", "http-nonce"));
            String signature = sign(now + ".http-nonce." + body, SECRET);
            HttpResponse<String> ok = postWebhook(http, base, body, signature,
                    String.valueOf(now), "http-nonce");
            eq(ok.statusCode(), 200);
            isTrue(ok.body().contains("RECEIVED"), ok.body());
            size(routed, 1);
            eq(routed.get(0).body(), "HTTP alert");

            HttpResponse<String> replay = postWebhook(http, base, body, signature,
                    String.valueOf(now), "http-nonce");
            eq(replay.statusCode(), 400);
            isFalse(replay.body().contains(SECRET), replay.body());
            eq(postWebhook(http, base, body, "bad-signature",
                    String.valueOf(now), "http-nonce-2").statusCode(), 400);
            eq(postWebhook(http, base, body, signature,
                    String.valueOf(now - 301), "http-nonce-3").statusCode(), 400);
            eq(postWebhook(http, base, body, signature, null, "http-nonce-4").statusCode(), 400);
            eq(postWebhook(http, "http://127.0.0.1:" + port + "/webhook/not-a-number",
                    body, signature, String.valueOf(now), "http-nonce-5").statusCode(), 400);
            eq(postWebhook(http, "http://127.0.0.1:" + port + "/webhook/999",
                    body, signature, String.valueOf(now), "http-nonce-6").statusCode(), 400);
            size(routed, 1);

            Neutralization.setConfigOverride(true);
            eq(postWebhook(http, base, body, signature,
                    String.valueOf(now), "http-nonce-7").statusCode(), 403);
            Neutralization.setConfigOverride(null);
            size(routed, 1);

            JodooServer disabled = new JodooServer(rpc, ServerConfig.defaults());
            int disabledPort = disabled.start();
            try {
                eq(postWebhook(http, "http://127.0.0.1:" + disabledPort + "/webhook/"
                        + endpointA, body, signature, String.valueOf(now), "http-nonce-8")
                        .statusCode(), 404);
            } finally {
                disabled.stop();
            }
        } finally {
            srv.stop();
        }
    }

    @Test("Given a signed endpoint and a JodooServer with the token opt-in enabled; when the same signed request is posted without, with a forged and with a valid bearer token; then only the valid token reaches the ingestor and neutralization still blocks it beforehand")
    public void webhookRouteRequiresTokenIdentityWhenOptedIn() throws Exception {
        jodoo.core.res.GroupService.sync(rt.root);
        int group = BddSupport.resGroup(rt.root, "User", null);
        int company = BddSupport.resCompany(rt.root, "Alpha",
                BddSupport.resCurrency(rt.root, "USD", "$"));
        int plain = BddSupport.resUser(rt.root, "plain", "Plain", company, List.of(group));
        String secret = ApiTokenService.issue(rt.root, plain, "webhook-caller", "rpc",
                Instant.parse("2030-01-01T00:00:00Z"));
        List<MessageEnvelope> routed = new ArrayList<>();
        rt.messages.addRouter((env, envelope) -> routed.add(envelope));
        RpcServer rpc = new RpcServer(rt.mgr, rt.store,
                new ModuleManager(rt.mgr, rt.store), true, true, true);
        JodooServer srv = new JodooServer(rpc,
                ServerConfig.builder().apiTokensEnabled(true).webhooksEnabled(true).build())
                .withWebhookIngestor((id, body, signature, timestamp, nonce, authorization) -> {
                    DeliveryReceipt receipt = rt.hooks.ingest(rt.root, id, body,
                            signature, timestamp, nonce);
                    return new RpcServer.Reply(200, Json.stringify(Map.of(
                            "status", receipt.status().name(), "channel", receipt.channel())));
                });
        int port = srv.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            String url = "http://127.0.0.1:" + port + "/webhook/" + endpointA;
            long now = Instant.now().getEpochSecond();
            String body = Json.stringify(Map.of("id", "token-http-1", "from", "agent-token",
                    "body", "Token alert", "idempotency_key", "token-nonce"));
            String signature = sign(now + ".token-nonce." + body, SECRET);
            String ts = String.valueOf(now);
            eq(postWebhook(http, url, body, signature, ts, "token-nonce").statusCode(), 401);
            eq(postWebhook(http, url, body, signature, ts, "token-nonce",
                    ApiTokenService.bearer("f".repeat(64))).statusCode(), 401);
            size(routed, 0);
            eq(postWebhook(http, url, body, signature, ts, "token-nonce",
                    ApiTokenService.bearer(secret)).statusCode(), 200);
            size(routed, 1);
            Neutralization.setConfigOverride(true);
            eq(postWebhook(http, url, body, signature, ts, "token-nonce-2",
                    ApiTokenService.bearer(secret)).statusCode(), 403);
            Neutralization.setConfigOverride(null);
            size(routed, 1);
        } finally {
            Neutralization.setConfigOverride(null);
            srv.stop();
        }
    }

    @Test("Given a signed endpoint with a declared scope; when its secret is rotated and events fire with matching and mismatching scopes; then only the new secret signs deliveries and verifies ingress, and only the matching scope fans out")
    public void endpointSecretRotationAndScopeConstrainFanOut() throws Exception {
        Map<String, Object> scoped = endpoint("/b", "webhook-secret-scope",
                "order.confirmed", null, null, true);
        scoped.put("scope", "orders");
        rt.hooks.register(rt.root, scoped);
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                "evt-scope-1", "orders"), 3);
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                "evt-scope-2", null), 2);
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                "evt-scope-3", "billing"), 2);
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                        "evt-scope-4", "orders; DROP TABLE"));

        String rotated = "webhook-secret-rotated";
        isTrue(rt.hooks.rotate(rt.root, endpointA, rotated), "endpoint A was registered");
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.rotate(rt.root, endpointA, ""));
        eq(rt.root.readRaw(WebhookDefs.ENDPOINT, endpointA, "secret"), rotated);
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                "evt-rotated", null), 2);
        String lastSignature = receiver.signatures.get(receiver.signatures.size() - 1);
        eq(lastSignature, sign(receiver.signedBodies.get(receiver.signedBodies.size() - 1), rotated));
        isFalse(String.valueOf(rt.hooks.describe()).contains(rotated),
                String.valueOf(rt.hooks.describe()));

        long now = Instant.now().getEpochSecond();
        String body = Json.stringify(Map.of("id", "rot-1", "from", "agent",
                "body", "Rotated", "idempotency_key", "rot-nonce"));
        throwsOf(IllegalArgumentException.class,
                () -> rt.hooks.ingest(rt.root, endpointA, body,
                        sign(now + ".rot-nonce." + body, SECRET), now, "rot-nonce"));
        eq(rt.hooks.ingest(rt.root, endpointA, body,
                sign(now + ".rot-nonce." + body, rotated), now, "rot-nonce").status(),
                DeliveryReceipt.Status.RECEIVED);
        eq(rt.hooks.rotate(rt.root, 999, "another-secret"), Boolean.FALSE);
    }

    @Test("Given an endpoint declared with an env secret reference and an injectable lookup; when the secret is resolved, rotated and hostile references are rejected; then signing uses only resolved values and descriptors and diagnostics stay credential-free")
    public void webhookSecretsResolveFromConfigSources() throws Exception {
        String resolved = "webhook-secret-env";
        WebhookService hooks = new WebhookService(rt.messages,
                new WebhookSecretResolver(name -> "JODOO_WEBHOOK_TEST".equals(name)
                        ? resolved : null));
        Map<String, Object> vals = endpoint("/a", "env:JODOO_WEBHOOK_TEST",
                "config.secret", null, null, true);
        int id = hooks.register(rt.root, vals);
        eq(rt.root.readRaw(WebhookDefs.ENDPOINT, id, "secret"), resolved);
        size(hooks.fire(rt.root, "config.secret", "sale.order", "A", "B", "evt-env"), 1);
        eq(receiver.signatures.get(receiver.signatures.size() - 1),
                sign(receiver.signedBodies.get(receiver.signedBodies.size() - 1), resolved));
        isFalse(String.valueOf(hooks.describe()).contains(resolved),
                String.valueOf(hooks.describe()));
        isFalse(String.valueOf(deliveries(rt)).contains(resolved),
                String.valueOf(deliveries(rt)));

        for (String hostile : List.of("env:", "env:unset", "env:BAD;RM", "env:JODOO_UNSET",
                "file:/etc/passwd", " ", "x".repeat(257))) {
            Map<String, Object> bad = endpoint("/a", hostile, "config.secret",
                    null, null, true);
            throwsOf(IllegalArgumentException.class, () -> hooks.register(rt.root, bad));
        }
        eq(rt.root.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of("id")).size(), 3);

        String rotated = "webhook-secret-inline";
        isTrue(hooks.rotate(rt.root, id, rotated), "endpoint was registered");
        size(hooks.fire(rt.root, "config.secret", "sale.order", "A", "B", "evt-env-2"), 1);
        eq(receiver.signatures.get(receiver.signatures.size() - 1),
                sign(receiver.signedBodies.get(receiver.signedBodies.size() - 1), rotated));
        throwsOf(IllegalArgumentException.class,
                () -> hooks.rotate(rt.root, id, "env:JODOO_UNSET"));
        eq(rt.root.readRaw(WebhookDefs.ENDPOINT, id, "secret"), rotated);
    }

    @Test("Given a registered masking key and a signed endpoint; when the stored row, the decrypted raw value and ordinary reads are inspected; then the store holds an AES-GCM envelope and no descriptor, audit row or restricted read exposes plaintext")
    public void endpointSecretsAreProtectedAtRest() throws Exception {
        Object stored = rt.store.getField(WebhookDefs.ENDPOINT, endpointA, "secret");
        isTrue(String.valueOf(stored).startsWith("v1:" + KEY_ID + ":"),
                String.valueOf(stored));
        isFalse(String.valueOf(stored).contains(SECRET), String.valueOf(stored));
        eq(rt.root.readRaw(WebhookDefs.ENDPOINT, endpointA, "secret"), SECRET);
        Env restricted = new Env(rt.mgr.current(), rt.store, 9);
        eq(restricted.read(WebhookDefs.ENDPOINT, List.of(endpointA),
                List.of("secret")).get(0).get("secret"), "******");
        size(rt.hooks.fire(rt.root, "order.confirmed", "sale.order", "A", "B",
                "evt-at-rest"), 2);
        isFalse(String.valueOf(rt.hooks.describe()).contains(SECRET),
                String.valueOf(rt.hooks.describe()));
        isFalse(String.valueOf(deliveries(rt)).contains(SECRET),
                String.valueOf(deliveries(rt)));
        isFalse(String.valueOf(rt.messages.receipts()).contains(SECRET),
                String.valueOf(rt.messages.receipts()));
        isTrue(MaskingService.hasKey(KEY_ID), "key must be registered");
    }

    @Test("Given an endpoint registry with access control attached; when a restricted user registers an endpoint or fires an event; then both operations are denied without creating endpoint or delivery rows")
    public void webhookWritesFollowCallerAcl() throws Exception {
        Env restricted = new Env(rt.mgr.current(), rt.store, 9, new AclService());
        Map<String, Object> vals = endpoint("/a", SECRET, "order.confirmed", null, null, true);
        throwsOf(AccessError.class, () -> rt.hooks.register(restricted, vals));
        throwsOf(AccessError.class,
                () -> rt.hooks.fire(restricted, "order.confirmed", "sale.order", "A", "B", "evt-acl"));
        eq(rt.root.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of("id")).size(), 2);
        eq(deliveries(rt).size(), 0);
        eq(receiver.bodies.size(), 0);
    }

    @Test("Given persisted active endpoint records and a fresh host-composed webhook event source; when a business record is created, written and unlinked through Env; then each ORM trigger produces one signed delivery with bounded ids and fields, the base.automation delegate still runs and webhook internal writes never recurse")
    public void ormWritesFanOutThroughHostComposedEventSource() throws Exception {
        rt.hooks.register(rt.root, endpoint("/a", SECRET, "orm.on_create", "res.partner", "sig-a", true));
        rt.hooks.register(rt.root, endpoint("/b", "webhook-secret-b", "orm.on_write", null, null, true));
        rt.hooks.register(rt.root, endpoint("/b", "webhook-secret-b", "orm.on_unlink", null, null, true));

        Runtime host = new Runtime(rt.mgr, rt.store);
        eq(host.hooks.describe().size(), 0);
        eq(host.hooks.restore(host.root), 5);
        eq(host.hooks.describe().size(), 5);
        eq(host.hooks.restore(host.root), 0);
        isFalse(String.valueOf(host.hooks.describe()).contains(SECRET),
                String.valueOf(host.hooks.describe()));

        AtomicInteger automationRuns = new AtomicInteger();
        AutomationHook automation = (ctx, trigger, model, ids, fields) -> {
            automationRuns.incrementAndGet();
            AutomationService.run(ctx, trigger, model, ids, fields);
        };
        WebhookEventSource source = new WebhookEventSource(host.hooks, automation);
        host.mgr.automationHook(source);

        int partner = host.root.create("res.partner", Map.of("name", "Ada"));
        host.root.write("res.partner", List.of(partner), Map.of("email", "ada@example.test"));
        host.root.unlink("res.partner", List.of(partner));

        size(receiver.bodies, 3);
        isTrue(receiver.bodies.get(0).contains("orm.on_create"), receiver.bodies.get(0));
        isTrue(receiver.bodies.get(1).contains("orm.on_write"), receiver.bodies.get(1));
        isTrue(receiver.bodies.get(2).contains("orm.on_unlink"), receiver.bodies.get(2));
        isTrue(receiver.bodies.get(1).contains("email"), receiver.bodies.get(1));
        isTrue(receiver.bodies.get(1).contains(String.valueOf(partner)), receiver.bodies.get(1));
        eq(receiver.signatures.get(0), sign(receiver.bodies.get(0), SECRET));
        eq(receiver.signatureIds.get(0), "sig-a");

        List<Map<String, Object>> rows = deliveries(host);
        size(rows, 3);
        for (Map<String, Object> row : rows) {
            eq(row.get("status"), "SENT");
            isTrue(String.valueOf(row.get("event")).startsWith("orm."), String.valueOf(row));
            isFalse(String.valueOf(row).contains(SECRET), String.valueOf(row));
        }
        isTrue(automationRuns.get() >= 3, "the base.automation delegate must still run");
        isFalse(String.valueOf(host.messages.receipts()).contains(SECRET),
                String.valueOf(host.messages.receipts()));
    }

    @Test("Given a bus-backed webhook event source with a bus.notification endpoint; when a write emits a bus notification and neutralization or skip_automation is set; then only the authorized, non-neutralized write fans out and no secret or chatter body leaks")
    public void busNotificationsDriveWebhookFanOut() throws Exception {
        rt.hooks.register(rt.root,
                endpoint("/a", SECRET, "bus.notification", "res.partner", "sig-a", true));
        Runtime host = new Runtime(rt.mgr, rt.store);
        eq(host.hooks.restore(host.root), 3);
        BusService bus = new BusService(host.mgr.current(), host.store);
        WebhookEventSource source = new WebhookEventSource(host.hooks);
        host.mgr.automationHook(source);
        host.mgr.busHook(source.busHook(bus));

        int partner = host.root.create("res.partner", Map.of("name", "Ada"));
        eq(receiver.bodies.size(), 0);
        host.root.write("res.partner", List.of(partner), Map.of("email", "ada@example.test"));
        size(receiver.bodies, 1);
        String body = receiver.bodies.get(0);
        isTrue(body.contains("bus.notification"), body);
        isTrue(body.contains("res.partner"), body);
        isTrue(body.contains("email"), body);
        isTrue(body.contains(String.valueOf(partner)), body);
        eq(receiver.signatures.get(0), sign(body, SECRET));
        isFalse(body.contains(SECRET), body);
        size(deliveries(host), 1);
        eq(deliveries(host).get(0).get("event"), "bus.notification");
        size(host.store.ids(BusDefs.BUS), 1);

        int before = receiver.bodies.size();
        Neutralization.setConfigOverride(true);
        host.root.write("res.partner", List.of(partner), Map.of("name", "Grace"));
        eq(receiver.bodies.size(), before);
        eq(host.root.read("res.partner", partner, "name"), "Grace");
        Neutralization.setConfigOverride(null);

        Env skipped = host.root.withContext(Map.of("skip_automation", true));
        skipped.write("res.partner", List.of(partner), Map.of("email", "grace@example.test"));
        eq(receiver.bodies.size(), before);
        eq(host.root.read("res.partner", partner, "email"), "grace@example.test");
        isFalse(String.valueOf(host.hooks.describe()).contains(SECRET),
                String.valueOf(host.hooks.describe()));
        isFalse(String.valueOf(host.messages.receipts()).contains(SECRET),
                String.valueOf(host.messages.receipts()));
    }

    @Test("Given a strict server.webhooksEnabled key and persisted signed endpoint records; when the host composition opt-in is applied and an ORM write and signed ingress occur; then persisted channels, event fan-out, replay-window ingress and default-off behavior are verified")
    public void strictHostOptInComposesPersistedWebhooks() throws Exception {
        isFalse(JodooConfig.defaults().server().webhooksEnabled(),
                "webhooks must be disabled by default");
        eq(JodooConfig.envKey("server.webhooksEnabled"), "JODOO_SERVER_WEBHOOKSENABLED");
        eq(JodooConfig.KEYS.size(), 53);
        eq(JodooConfig.defaults().toProperties().size(), 53);

        rt.hooks.register(rt.root, endpoint("/a", SECRET, "orm.on_write", "res.partner", "sig-a", true));
        Runtime host = new Runtime(rt.mgr, rt.store);
        eq(host.hooks.describe().size(), 0);
        WebhookComposition.Composition composed =
                WebhookComposition.compose(host.mgr, host.store, "host-webhook-key");
        eq(composed.hooks().describe().size(), 3);
        isTrue(host.mgr.current().automationHook instanceof WebhookEventSource,
                "the host must install the ORM event source");
        isFalse(String.valueOf(composed.hooks().describe()).contains(SECRET),
                String.valueOf(composed.hooks().describe()));

        RpcServer rpc = new RpcServer(host.mgr, host.store,
                new ModuleManager(host.mgr, host.store), true, true, true);
        JodooServer off = new JodooServer(rpc, ServerConfig.defaults())
                .withWebhookIngestor(composed.ingestor());
        int offPort = off.start();
        try {
            HttpClient http = HttpClient.newHttpClient();
            long now = Instant.now().getEpochSecond();
            String body = Json.stringify(Map.of("id", "host-1", "body", "Host alert",
                    "idempotency_key", "host-nonce"));
            String signature = sign(now + ".host-nonce." + body, SECRET);
            eq(postWebhook(http, "http://127.0.0.1:" + offPort + "/webhook/" + endpointA,
                    body, signature, String.valueOf(now), "host-nonce").statusCode(), 404);

            JodooServer on = new JodooServer(rpc,
                    ServerConfig.builder().webhooksEnabled(true).build())
                    .withWebhookIngestor(composed.ingestor());
            int onPort = on.start();
            try {
                String url = "http://127.0.0.1:" + onPort + "/webhook/" + endpointA;
                HttpResponse<String> ok = postWebhook(http, url, body, signature,
                        String.valueOf(now), "host-nonce");
                eq(ok.statusCode(), 200);
                isTrue(ok.body().contains("RECEIVED"), ok.body());
                eq(postWebhook(http, url, body, signature,
                        String.valueOf(now), "host-nonce").statusCode(), 400);
                isFalse(ok.body().contains(SECRET), ok.body());
            } finally {
                on.stop();
            }
        } finally {
            off.stop();
        }

        int partner = host.root.create("res.partner", Map.of("name", "Ada"));
        host.root.write("res.partner", List.of(partner), Map.of("email", "ada@host.test"));
        size(receiver.bodies, 1);
        isTrue(receiver.bodies.get(0).contains("orm.on_write"), receiver.bodies.get(0));
        eq(receiver.signatures.get(0), sign(receiver.bodies.get(0), SECRET));
        size(composed.hooks().describe(), 3);
        isFalse(String.valueOf(composed.messages().receipts()).contains(SECRET),
                String.valueOf(composed.messages().receipts()));
    }
}
