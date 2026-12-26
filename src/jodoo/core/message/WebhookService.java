package jodoo.core.message;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * R41 built-in webhook subsystem, first slice: declarative endpoint records,
 * event fan-out through the R33 message channels, per-endpoint delivery audit
 * and a bounded inbound timestamp/nonce replay window.
 *
 * <p>No new event bus or network client is introduced. Outbound delivery goes
 * through {@link MessageService#send} / {@link HttpGatewayChannel}; inbound
 * requests are normalized by {@link HttpGatewayChannel#ingestWebhook} and routed
 * by {@link MessageService#ingest}. Secrets stay masked in {@code Env} read
 * paths and never appear in descriptors, receipts or delivery rows.</p>
 */
public final class WebhookService {
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "localhost", "[::1]", "::1");
    private static final long REPLAY_WINDOW_SECONDS = 300;
    private static final int MAX_SEEN_NONCES = 4096;

    private final MessageService messages;
    private final WebhookSecretResolver secretsResolver;
    private final Map<String, HttpGatewayChannel> channels = new LinkedHashMap<>();
    private final Map<String, String> secrets = new LinkedHashMap<>();
    private final LinkedHashSet<String> seenNonces = new LinkedHashSet<>();

    public WebhookService(MessageService messages) {
        this(messages, new WebhookSecretResolver());
    }

    public WebhookService(MessageService messages, WebhookSecretResolver secretsResolver) {
        if (messages == null) throw new IllegalArgumentException("MessageService is required");
        if (secretsResolver == null) throw new IllegalArgumentException("secret resolver is required");
        this.messages = messages;
        this.secretsResolver = secretsResolver;
    }

    /** Creates one endpoint record and registers its signed channel. Returns the record id. */
    public synchronized int register(Env env, Map<String, Object> vals) throws Exception {
        if (env == null || vals == null) throw new IllegalArgumentException("env and values are required");
        String name = text(vals.get("name"));
        String url = text(vals.get("url"));
        String secret = secretsResolver.resolve(text(vals.get("secret")));
        String event = text(vals.get("event"));
        String model = text(vals.get("model_name"));
        String scope = text(vals.get("scope"));
        String signatureId = text(vals.get("signature_id"));
        if (name == null || name.length() > 128) throw new IllegalArgumentException("invalid webhook name");
        if (event == null || !SAFE_ID.matcher(event).matches())
            throw new IllegalArgumentException("invalid webhook event");
        if (model != null && !SAFE_ID.matcher(model).matches())
            throw new IllegalArgumentException("invalid webhook model filter");
        if (scope != null && !SAFE_ID.matcher(scope).matches())
            throw new IllegalArgumentException("invalid webhook scope");
        if (signatureId != null && !SAFE_ID.matcher(signatureId).matches())
            throw new IllegalArgumentException("invalid webhook signature id");
        if (secret == null || secret.isBlank() || secret.length() > 256)
            throw new IllegalArgumentException("webhook secret is required");
        validateEndpoint(url);
        int maxAttempts = number(vals.get("max_attempts"), 3, 1, 5);
        int backoff = number(vals.get("backoff_millis"), 0, 0, 1000);
        boolean active = vals.get("active") instanceof Boolean b ? b : false;

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", name);
        row.put("url", url);
        row.put("secret", secret);
        row.put("event", event);
        if (model != null) row.put("model_name", model);
        if (scope != null) row.put("scope", scope);
        if (signatureId != null) row.put("signature_id", signatureId);
        row.put("active", active);
        row.put("max_attempts", maxAttempts);
        row.put("backoff_millis", backoff);
        int id = env.create(WebhookDefs.ENDPOINT, row);
        String channelId = "webhook." + id;
        HttpGatewayChannel channel = new HttpGatewayChannel(channelId, "webhook", url, secret,
                null, signatureId == null ? Map.of()
                        : Map.of("X-Jodoo-Signature-Id", signatureId), 2_000);
        messages.register(channel);
        channels.put(channelId, channel);
        secrets.put(channelId, secret);
        return id;
    }

    /**
     * Host composition of persisted endpoint records: rebuilds the signed
     * channel registry from active rows, so a restarted host (or a newly
     * composed database view) needs no hard-coded registrations. The secret is
     * decrypted through {@link Env#readRaw} only to build the channel and is
     * never returned; the SSRF allowlist and identifier bounds are re-applied
     * to hostile persisted rows. Returns the number of composed channels.
     */
    public synchronized int restore(Env env) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        int composed = 0;
        for (Map<String, Object> row : env.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of())) {
            if (!(row.get("id") instanceof Number n) || !Boolean.TRUE.equals(row.get("active"))) continue;
            int id = n.intValue();
            String channelId = "webhook." + id;
            if (channels.containsKey(channelId)) continue;
            String url = text(row.get("url"));
            validateEndpoint(url);
            String event = text(row.get("event"));
            String signatureId = text(row.get("signature_id"));
            if (event == null || !SAFE_ID.matcher(event).matches()
                    || (signatureId != null && !SAFE_ID.matcher(signatureId).matches()))
                throw new IllegalArgumentException("persisted webhook declaration is invalid");
            String secret = text(env.readRaw(WebhookDefs.ENDPOINT, id, "secret"));
            if (secret == null || secret.isBlank() || secret.length() > 256)
                throw new IllegalArgumentException("persisted webhook secret is invalid");
            HttpGatewayChannel channel = new HttpGatewayChannel(channelId, "webhook", url, secret,
                    null, signatureId == null ? Map.of()
                            : Map.of("X-Jodoo-Signature-Id", signatureId), 2_000);
            messages.unregister(channelId);
            messages.register(channel);
            channels.put(channelId, channel);
            secrets.put(channelId, secret);
            composed++;
        }
        return composed;
    }

    /** Disables an endpoint and withdraws its channel; true only when it was active. */
    public synchronized boolean deactivate(Env env, int id) throws Exception {
        if (env == null || id <= 0) return false;
        Map<String, Object> row = first(env, WebhookDefs.ENDPOINT, id);
        if (row == null) return false;
        boolean wasActive = Boolean.TRUE.equals(row.get("active"))
                || "true".equalsIgnoreCase(String.valueOf(row.get("active")));
        env.write(WebhookDefs.ENDPOINT, List.of(id), Map.of("active", false));
        String channelId = "webhook." + id;
        messages.unregister(channelId);
        channels.remove(channelId);
        secrets.remove(channelId);
        return wasActive;
    }

    /** Fans one event out to the matching active endpoints with independent receipts and audit rows. */
    public synchronized List<DeliveryReceipt> fire(Env env, String event, String model,
                                                   String subject, String body,
                                                   String idempotencyKey) throws Exception {
        return fire(env, event, model, subject, body, idempotencyKey, null);
    }

    /** Scope-bound variant: an endpoint that declares a scope only fires on an exact match. */
    public synchronized List<DeliveryReceipt> fire(Env env, String event, String model,
                                                   String subject, String body,
                                                   String idempotencyKey,
                                                   String scope) throws Exception {
        if (env == null || event == null || !SAFE_ID.matcher(event).matches()
                || idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > 512
                || (scope != null && !SAFE_ID.matcher(scope).matches()))
            throw new IllegalArgumentException("invalid webhook event, scope or idempotency key");
        Neutralization.assertEgressAllowed(env, "message.webhook");
        List<DeliveryReceipt> out = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(WebhookDefs.ENDPOINT, List.of(), List.of())) {
            if (!(row.get("id") instanceof Number n) || !Boolean.TRUE.equals(row.get("active"))) continue;
            if (!event.equals(row.get("event"))) continue;
            String filter = text(row.get("model_name"));
            if (filter != null && !filter.equals(model)) continue;
            String endpointScope = text(row.get("scope"));
            if (endpointScope != null && !endpointScope.equals(scope)) continue;
            String channelId = "webhook." + n.intValue();
            if (!channels.containsKey(channelId)) continue;
            int maxAttempts = number(row.get("max_attempts"), 3, 1, 5);
            long backoff = number(row.get("backoff_millis"), 0, 0, 1000);
            MessageEnvelope envelope = MessageEnvelope.outbound(
                    "webhook-event-" + idempotencyKey, channelId,
                    List.of(text(row.get("url")) == null ? "unknown" : text(row.get("url"))),
                    subject, body, idempotencyKey);
            DeliveryReceipt last = null;
            for (int attempt = 1; attempt <= maxAttempts; attempt++) {
                for (DeliveryReceipt receipt : messages.send(env, envelope, List.of(channelId))) {
                    last = receipt;
                    Map<String, Object> audit = new LinkedHashMap<>();
                    audit.put("endpoint_id", n.intValue());
                    audit.put("event", event);
                    audit.put("status", receipt.status().name());
                    audit.put("attempt", attempt);
                    audit.put("response_code", receipt.status() == DeliveryReceipt.Status.SENT ? 200 : 0);
                    audit.put("idempotency_key", idempotencyKey);
                    Object sig = row.get("signature_id");
                    if (sig != null) audit.put("signature_id", String.valueOf(sig));
                    audit.put("timestamp", Instant.now().toString());
                    env.create(WebhookDefs.DELIVERY, audit);
                }
                if (last != null && last.status() == DeliveryReceipt.Status.SENT) break;
                if (attempt < maxAttempts && backoff > 0) Thread.sleep(backoff * attempt);
            }
            if (last != null) out.add(last);
        }
        return List.copyOf(out);
    }

    /** Replaces an endpoint's signing secret and its channel; false for an unknown endpoint. */
    public synchronized boolean rotate(Env env, int id, String newSecret) throws Exception {
        if (env == null || id <= 0) return false;
        String resolved = secretsResolver.resolve(newSecret);
        Map<String, Object> row = first(env, WebhookDefs.ENDPOINT, id);
        if (row == null) return false;
        String url = text(row.get("url"));
        validateEndpoint(url);
        String channelId = "webhook." + id;
        String signatureId = text(row.get("signature_id"));
        HttpGatewayChannel channel = new HttpGatewayChannel(channelId, "webhook", url,
                resolved, null, signatureId == null ? Map.of()
                        : Map.of("X-Jodoo-Signature-Id", signatureId), 2_000);
        env.write(WebhookDefs.ENDPOINT, List.of(id), Map.of("secret", resolved));
        messages.unregister(channelId);
        messages.register(channel);
        channels.put(channelId, channel);
        secrets.put(channelId, resolved);
        return true;
    }

    /** Verifies a replay-windowed, signed inbound webhook and routes it once. */
    public synchronized DeliveryReceipt ingest(Env env, int endpointId, String rawBody,
                                               String signature, long timestampSeconds,
                                               String nonce) throws Exception {
        Neutralization.assertInboundAllowed(env, "message.webhook");
        String channelId = "webhook." + endpointId;
        HttpGatewayChannel channel = channels.get(channelId);
        if (channel == null) throw new IllegalArgumentException("unknown webhook endpoint");
        if (nonce == null || !SAFE_ID.matcher(nonce).matches())
            throw new IllegalArgumentException("invalid webhook nonce");
        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - timestampSeconds) > REPLAY_WINDOW_SECONDS)
            throw new IllegalArgumentException("webhook timestamp outside replay window");
        Map<String, Object> parsed = Json.object(rawBody);
        if (!nonce.equals(text(parsed.get("idempotency_key"))))
            throw new IllegalArgumentException("webhook nonce must be the idempotency key");
        String key = channelId + ":" + timestampSeconds + ":" + nonce;
        if (seenNonces.contains(key)) throw new IllegalArgumentException("webhook nonce replay");
        DeliveryReceipt receipt = channel.ingestWebhook(env, messages, rawBody, signature,
                timestampSeconds + "." + nonce + ".");
        seenNonces.add(key);
        if (seenNonces.size() > MAX_SEEN_NONCES)
            seenNonces.remove(seenNonces.iterator().next());
        return receipt;
    }

    /** Credential-free descriptors of the registered webhook channels. */
    public synchronized List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : channels.keySet()) out.add(channels.get(id).describe());
        return List.copyOf(out);
    }

    private static void validateEndpoint(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://")))
            throw new IllegalArgumentException("webhook endpoint must be an http(s) URL");
        URI uri;
        try { uri = URI.create(url); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("invalid webhook endpoint", e); }
        if (uri.getHost() == null || !LOOPBACK.contains(uri.getHost()))
            throw new IllegalArgumentException("webhook endpoint host is not allowlisted");
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("webhook endpoint must not carry credentials or a query");
    }

    private static int number(Object raw, int fallback, int min, int max) {
        if (raw == null) return fallback;
        if (!(raw instanceof Number n)) throw new IllegalArgumentException("invalid numeric webhook value");
        int v = n.intValue();
        if (v < min || v > max) throw new IllegalArgumentException("webhook value out of range");
        return v;
    }

    private static Map<String, Object> first(Env env, String model, int id) {
        List<Map<String, Object>> rows = env.searchRead(model,
                List.of(List.of("id", "=", id)), List.of());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String text(Object o) { return o == null ? null : String.valueOf(o); }
}
