package jodoo.core.iiot;

import jodoo.core.integration.Neutralization;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R37 protocol adapter SPI. Concrete adapters are opt-in and never open a
 * socket until explicitly connected; all inbound and outbound traffic shares
 * the R34 neutralization choke point.
 */
public interface ProtocolAdapter {
    int MAX_PAYLOAD_BYTES = 64 * 1024;
    int MAX_SAMPLES = 1000;

    String id();

    String protocol();

    /** Connects to an endpoint; implementations are opt-in and bounded. */
    void connect(Env env, Map<String, Object> config) throws Exception;

    /** Decodes one raw device payload into bounded, normalized telemetry samples. */
    List<TelemetrySample> decode(Env env, byte[] payload) throws Exception;

    /** Drains up to {@code limit} buffered inbound samples; never opens a socket. */
    default List<TelemetrySample> subscribe(Env env, int limit) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.subscribe");
        return List.of();
    }

    /** Publishes one outbound command envelope; blocked by R34 neutralization. */
    DeliveryReceipt publish(Env env, MessageEnvelope command) throws Exception;

    Map<String, Object> health();

    default void close() {}

    /** One normalized measurement decoded from a device payload. */
    record TelemetrySample(String deviceCode, String measureCode, String ts,
                           double value, String unit, String quality,
                           Map<String, Object> attributes) {
        public TelemetrySample {
            if (deviceCode == null || deviceCode.isBlank() || deviceCode.length() > 128)
                throw new IllegalArgumentException("invalid device code");
            if (measureCode == null || measureCode.isBlank() || measureCode.length() > 128)
                throw new IllegalArgumentException("invalid measure code");
            if (!Double.isFinite(value))
                throw new IllegalArgumentException("non-finite telemetry value");
            ts = ts == null || ts.isBlank() ? Instant.now().toString() : ts;
            quality = quality == null || quality.isBlank() ? "good" : quality;
            if (!List.of("good", "bad", "aggregated").contains(quality))
                throw new IllegalArgumentException("invalid telemetry quality: " + quality);
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
    }

    /** In-memory scripted adapter for offline BDD and local replay; never opens a socket. */
    final class ScriptedProtocolAdapter implements ProtocolAdapter {
        private final String id;
        private final String protocol;
        private final Deque<TelemetrySample> inbound = new ArrayDeque<>();
        private final List<MessageEnvelope> commands = new ArrayList<>();
        private boolean connected;

        public ScriptedProtocolAdapter(String id, String protocol) {
            this.id = id;
            this.protocol = protocol;
        }

        public synchronized void enqueue(TelemetrySample sample) {
            if (sample == null) throw new IllegalArgumentException("sample is required");
            if (inbound.size() >= MAX_SAMPLES)
                throw new IllegalArgumentException("scripted adapter buffer is full");
            inbound.add(sample);
        }

        public synchronized List<MessageEnvelope> commands() { return List.copyOf(commands); }

        @Override public String id() { return id; }
        @Override public String protocol() { return protocol; }

        @Override public synchronized void connect(Env env, Map<String, Object> config) {
            Neutralization.assertEgressAllowed(env, "iiot.connect");
            connected = true;
        }

        /** Accepts JSON telemetry envelopes: {"device":..,"measure":..,"ts":..,"value":..}. */
        @Override public List<TelemetrySample> decode(Env env, byte[] payload) throws Exception {
            Neutralization.assertInboundAllowed(env, "iiot.decode");
            if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES)
                throw new IllegalArgumentException("invalid telemetry payload size");
            Object parsed = Json.parse(new String(payload, StandardCharsets.UTF_8));
            if (parsed instanceof List<?> l) {
                List<TelemetrySample> out = new ArrayList<>();
                for (Object item : l) out.add(one(item));
                return List.copyOf(out);
            }
            return List.of(one(parsed));
        }

        private static TelemetrySample one(Object item) {
            if (!(item instanceof Map<?, ?> m))
                throw new IllegalArgumentException("telemetry object required");
            Object dev = m.get("device"), meas = m.get("measure"), val = m.get("value");
            if (!(dev instanceof CharSequence) || !(meas instanceof CharSequence)
                    || !(val instanceof Number n))
                throw new IllegalArgumentException("telemetry requires device, measure and numeric value");
            Object ts = m.get("ts"), unit = m.get("unit"), quality = m.get("quality");
            Object attrs = m.get("attributes");
            Map<String, Object> safe = new LinkedHashMap<>();
            if (attrs instanceof Map<?, ?> am) {
                for (Map.Entry<?, ?> e : am.entrySet())
                    safe.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            }
            return new TelemetrySample(dev.toString(), meas.toString(),
                    ts == null ? null : ts.toString(), n.doubleValue(),
                    unit == null ? "" : unit.toString(),
                    quality == null ? "good" : quality.toString(), safe);
        }

        @Override public synchronized List<TelemetrySample> subscribe(Env env, int limit) throws Exception {
            Neutralization.assertInboundAllowed(env, "iiot.subscribe");
            if (limit <= 0 || limit > MAX_SAMPLES) throw new IllegalArgumentException("invalid limit");
            List<TelemetrySample> out = new ArrayList<>();
            while (!inbound.isEmpty() && out.size() < limit) out.add(inbound.poll());
            return List.copyOf(out);
        }

        @Override public synchronized DeliveryReceipt publish(Env env, MessageEnvelope command) {
            Neutralization.assertEgressAllowed(env, "iiot.command");
            commands.add(command);
            return new DeliveryReceipt(command.id(), id(), DeliveryReceipt.Status.SENT,
                    "scripted", command.idempotencyKey(), null);
        }

        @Override public synchronized Map<String, Object> health() {
            return Map.of("id", id(), "protocol", protocol, "connected", connected,
                    "buffered", inbound.size(), "commands", commands.size());
        }
    }

    /** Opt-in HTTP webhook ingest with HMAC-SHA256 or shared-token authentication. */
    final class HttpWebhookAdapter implements ProtocolAdapter {
        private final String id;
        private final String secret;
        private final String token;
        private volatile boolean connected;

        public HttpWebhookAdapter(String id, String secret, String token) {
            if (secret == null && token == null)
                throw new IllegalArgumentException("webhook requires an hmac secret or token");
            this.id = id;
            this.secret = secret;
            this.token = token;
        }

        @Override public String id() { return id; }
        @Override public String protocol() { return "http"; }

        @Override public void connect(Env env, Map<String, Object> config) {
            Neutralization.assertEgressAllowed(env, "iiot.connect");
            connected = true;
        }

        /** Verifies either a constant-time HMAC signature or a constant-time bearer token. */
        public List<TelemetrySample> acceptWebhook(Env env, String rawBody,
                                                   String signature, String bearer) throws Exception {
            Neutralization.assertInboundAllowed(env, "iiot.webhook");
            if (rawBody == null || rawBody.isEmpty()
                    || rawBody.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
                throw new IllegalArgumentException("invalid webhook body");
            boolean ok = false;
            if (secret != null && signature != null && !signature.isBlank()) {
                String expected = "sha256=" + hmacHex(rawBody.getBytes(StandardCharsets.UTF_8), secret);
                ok = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        signature.getBytes(StandardCharsets.UTF_8));
            }
            if (!ok && token != null && bearer != null && !bearer.isBlank()) {
                String expected = "Bearer " + token;
                ok = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        bearer.getBytes(StandardCharsets.UTF_8));
            }
            if (!ok) throw new IllegalArgumentException("invalid webhook authentication");
            return decode(env, rawBody.getBytes(StandardCharsets.UTF_8));
        }

        @Override public List<TelemetrySample> decode(Env env, byte[] payload) throws Exception {
            Neutralization.assertInboundAllowed(env, "iiot.decode");
            if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES)
                throw new IllegalArgumentException("invalid webhook body size");
            return new ScriptedProtocolAdapter(id, "http").decode(env, payload);
        }

        /** HTTP command publishing is delegated to a caller-supplied R33 channel. */
        @Override public DeliveryReceipt publish(Env env, MessageEnvelope command) throws Exception {
            Neutralization.assertEgressAllowed(env, "iiot.command");
            throw new IllegalStateException("HTTP webhook adapter is inbound-only; publish via a configured R33 channel");
        }

        public static String sign(String rawBody, String secret) {
            return "sha256=" + hmacHex(rawBody.getBytes(StandardCharsets.UTF_8), secret);
        }

        private static String hmacHex(byte[] data, String secret) {
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return HexFormat.of().formatHex(mac.doFinal(data));
            } catch (Exception e) {
                throw new IllegalStateException("HMAC-SHA256 unavailable", e);
            }
        }

        @Override public Map<String, Object> health() {
            return Map.of("id", id(), "protocol", "http", "connected", connected,
                    "auth", secret != null ? "hmac-sha256" : "token");
        }
    }
}
