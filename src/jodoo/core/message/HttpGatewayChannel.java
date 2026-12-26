package jodoo.core.message;

import jodoo.core.integration.Neutralization;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * R33 opt-in pure-JDK HTTP gateway channel for SMS, webhook, push and chat
 * providers. Supports HMAC-SHA256 webhook signatures and bounded template
 * substitution without dynamic code evaluation; secrets are never serialized
 * in {@link #describe()}.
 */
public final class HttpGatewayChannel implements MessageChannel {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(to|subject|body)\\}");
    private static final int MAX_WEBHOOK_BYTES = 64 * 1024;

    private final String id, kind, endpoint, secret, template;
    private final Map<String, String> headers;
    private final HttpClient client;
    private final int timeoutMillis;

    public HttpGatewayChannel(String id, String kind, String endpoint, String secret,
                              String template, Map<String, String> headers, int timeoutMillis) {
        if (id == null || id.isBlank())
            throw new IllegalArgumentException("channel id is required");
        if (!List.of("sms", "webhook", "push", "chat").contains(kind))
            throw new IllegalArgumentException("unsupported gateway kind: " + kind);
        if (endpoint == null || !(endpoint.startsWith("http://") || endpoint.startsWith("https://")))
            throw new IllegalArgumentException("endpoint must be an http(s) URL");
        try { URI.create(endpoint); }
        catch (Exception e) { throw new IllegalArgumentException("invalid gateway endpoint", e); }
        if (template != null && template.length() > 4096)
            throw new IllegalArgumentException("template too long");
        if (template != null) {
            Matcher t = Pattern.compile("\\{([^}]*)\\}").matcher(template);
            while (t.find())
                if (!List.of("to", "subject", "body").contains(t.group(1)))
                    throw new IllegalArgumentException("unsupported template placeholder: " + t.group(1));
        }
        this.id = id;
        this.kind = kind;
        this.endpoint = endpoint;
        this.secret = secret;
        this.template = template;
        this.headers = headers == null ? Map.of() : Map.copyOf(headers);
        this.timeoutMillis = Math.max(100, Math.min(10_000, timeoutMillis));
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(this.timeoutMillis)).build();
    }

    @Override public String id() { return id; }
    @Override public String kind() { return kind; }

    @Override
    public DeliveryReceipt send(Env env, MessageEnvelope envelope) throws Exception {
        Neutralization.assertEgressAllowed(env, "message." + kind);
        Neutralization.assertEgressAllowedConfig("message." + kind);
        String payload = template == null
                ? Json.stringify(Map.of("to", envelope.recipients(),
                        "subject", envelope.subject() == null ? "" : envelope.subject(),
                        "body", envelope.body(),
                        "idempotency_key", envelope.idempotencyKey()))
                : renderTemplate(envelope);
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Content-Type", template == null ? "application/json" : "text/plain; charset=utf-8");
        for (Map.Entry<String, String> h : headers.entrySet()) req.header(h.getKey(), h.getValue());
        if (secret != null && !secret.isEmpty())
            req.header("X-Jodoo-Signature", sign(payload, secret));
        req.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        HttpResponse<String> response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException("gateway returned HTTP " + response.statusCode());
        return new DeliveryReceipt(envelope.id(), id, DeliveryReceipt.Status.SENT, "",
                envelope.idempotencyKey(), null);
    }

    /**
     * Normalizes a signed inbound webhook and routes it through {@link MessageService}.
     * The signature is compared in constant time and the JSON body is bounded.
     */
    public DeliveryReceipt ingestWebhook(Env env, MessageService messages,
                                         String rawBody, String signature) throws Exception {
        return ingestWebhook(env, messages, rawBody, signature, "");
    }

    /**
     * R41 replay-window variant: the signature covers {@code signedPrefix + rawBody},
     * where the caller supplies a bounded {@code timestamp.nonce.} prefix.
     */
    public DeliveryReceipt ingestWebhook(Env env, MessageService messages, String rawBody,
                                         String signature, String signedPrefix) throws Exception {
        Neutralization.assertInboundAllowed(env, "message.webhook");
        Neutralization.assertInboundAllowedConfig("message.webhook");
        if (rawBody == null || rawBody.isBlank()
                || rawBody.getBytes(StandardCharsets.UTF_8).length > MAX_WEBHOOK_BYTES)
            throw new IllegalArgumentException("invalid webhook body");
        if (signedPrefix == null || signedPrefix.length() > 256)
            throw new IllegalArgumentException("invalid webhook signature prefix");
        if (secret != null && !secret.isEmpty()) {
            String actual = signature == null ? "" : signature;
            if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.UTF_8),
                    sign(signedPrefix + rawBody, secret).getBytes(StandardCharsets.UTF_8)))
                throw new IllegalArgumentException("invalid webhook signature");
        }
        Map<String, Object> parsed = Json.object(rawBody);
        String sender = text(parsed.get("from"));
        String subject = text(parsed.get("subject"));
        String body = text(parsed.get("body"));
        String key = text(parsed.get("idempotency_key"));
        String envelopeId = text(parsed.get("id"));
        if (key == null || key.isBlank()) key = sign(rawBody, "idempotency");
        if (envelopeId == null || envelopeId.isBlank()) envelopeId = key;
        Map<String, Object> safeMetadata = new LinkedHashMap<>();
        for (String criteriaKey : List.of("message_kind", "domain", "model", "xmlid")) {
            String value = text(parsed.get(criteriaKey));
            if (value != null && !value.isBlank() && value.length() <= 128)
                safeMetadata.put(criteriaKey, value);
        }
        MessageEnvelope envelope = new MessageEnvelope(envelopeId, MessageEnvelope.Direction.INBOUND,
                id, List.of(), sender == null ? "unknown" : sender, subject, body, safeMetadata,
                key, null);
        return messages.ingest(env, envelope);
    }

    /** Descriptor without endpoint query, headers or signing secret. */
    @Override
    public Map<String, Object> describe() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("kind", kind);
        out.put("healthy", true);
        out.put("endpoint", endpoint.split("\\?", 2)[0]);
        return out;
    }

    private String renderTemplate(MessageEnvelope envelope) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            out.append(template, last, m.start());
            out.append(switch (m.group(1)) {
                case "to" -> String.join(",", envelope.recipients());
                case "subject" -> envelope.subject() == null ? "" : envelope.subject();
                default -> envelope.body();
            });
            last = m.end();
        }
        out.append(template.substring(last));
        return out.toString();
    }

    private static String text(Object o) { return o == null ? null : String.valueOf(o); }

    /** HMAC-SHA256 signature over {@code signedPrefix + rawBody}; also usable by ingress tests. */
    public static String sign(String payload, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(
                    mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("cannot sign webhook", e);
        }
    }
}
