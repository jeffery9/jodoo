package jodoo.core.iiot;

import jodoo.core.integration.Neutralization;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R37 minimal MQTT 3.1.1 protocol codec and adapter. Framing, CONNECT/CONNACK,
 * PUBLISH and bounded hostile-packet validation are implemented in pure JDK;
 * the adapter never opens a socket itself (a host supplies transport) and all
 * inbound/outbound operations go through the R34 neutralization choke point.
 */
public final class MqttProtocolAdapter implements ProtocolAdapter {
    private static final int MAX_REMAINING = MAX_PAYLOAD_BYTES + 1024;
    private static final int MAX_TOPIC_BYTES = 256;
    private static final int MAX_FRAMES = 100;
    private static final int MAX_KEEPALIVE = 3600;

    private final String id;
    private final Deque<TelemetrySample> inbound = new ArrayDeque<>();
    private volatile boolean connected;
    private volatile byte[] connectFrame;
    private volatile String commandTopic;
    private int frames;
    private int published;

    public MqttProtocolAdapter(String id) {
        if (id == null || id.isBlank() || id.length() > 128)
            throw new IllegalArgumentException("invalid mqtt adapter id");
        this.id = id;
    }

    @Override public String id() { return id; }
    @Override public String protocol() { return "mqtt-3.1.1"; }

    /** Encodes an MQTT 3.1.1 CONNECT packet (clean session, optional credentials). */
    public static byte[] connectFrame(String clientId, String username,
                                      String password, int keepAliveSeconds) {
        if (clientId == null || clientId.isBlank() || clientId.length() > 128)
            throw new IllegalArgumentException("invalid mqtt client id");
        if (keepAliveSeconds < 0 || keepAliveSeconds > MAX_KEEPALIVE)
            throw new IllegalArgumentException("invalid mqtt keepalive");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeString(body, "MQTT");
        body.write(4); // protocol level 3.1.1
        int flags = 0x02; // clean session
        if (username != null && !username.isBlank()) flags |= 0x80;
        if (password != null && !password.isBlank()) flags |= 0x40;
        body.write(flags);
        body.write(keepAliveSeconds >> 8);
        body.write(keepAliveSeconds & 0xFF);
        writeString(body, clientId);
        if ((flags & 0x80) != 0) writeString(body, username);
        if ((flags & 0x40) != 0) writeString(body, password);
        return frame(0x10, body.toByteArray());
    }

    /** Validates an MQTT CONNACK packet; rejects non-zero return codes. */
    public static void parseConnAck(byte[] packet) {
        if (packet == null || packet.length != 4 || (packet[0] & 0xFF) != 0x20
                || packet[1] != 2 || packet[2] != 0)
            throw new IllegalArgumentException("invalid mqtt CONNACK");
        if (packet[3] != 0)
            throw new IllegalArgumentException("mqtt connection refused: " + (packet[3] & 0xFF));
    }

    /** Encodes an MQTT PUBLISH packet for an outbound command. */
    public static byte[] publishFrame(String topic, int qos, byte[] payload, int packetId) {
        if (topic == null || topic.isBlank() || topic.length() > MAX_TOPIC_BYTES
                || topic.indexOf('+') >= 0 || topic.indexOf('#') >= 0)
            throw new IllegalArgumentException("invalid mqtt topic");
        if (qos < 0 || qos > 2 || payload == null || payload.length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("invalid mqtt publish");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeString(body, topic);
        if (qos > 0) {
            if (packetId <= 0 || packetId > 65535)
                throw new IllegalArgumentException("invalid mqtt packet id");
            body.write(packetId >> 8);
            body.write(packetId & 0xFF);
        }
        body.write(payload, 0, payload.length);
        return frame(0x30 | (qos << 1), body.toByteArray());
    }

    /** Configures the adapter without opening a socket. */
    @Override public synchronized void connect(Env env, Map<String, Object> config) throws Exception {
        Neutralization.assertEgressAllowed(env, "iiot.connect");
        if (config == null) throw new IllegalArgumentException("mqtt config is required");
        String clientId = String.valueOf(config.getOrDefault("client_id", id));
        int keepAlive = config.get("keep_alive") instanceof Number n ? n.intValue() : 60;
        String username = config.get("username") == null ? null : String.valueOf(config.get("username"));
        String password = config.get("password") == null ? null : String.valueOf(config.get("password"));
        String topic = config.get("command_topic") == null ? null
                : String.valueOf(config.get("command_topic"));
        if (topic != null && (topic.isBlank() || topic.length() > MAX_TOPIC_BYTES
                || topic.indexOf('+') >= 0 || topic.indexOf('#') >= 0))
            throw new IllegalArgumentException("invalid mqtt command topic");
        connectFrame = connectFrame(clientId, username, password, keepAlive);
        commandTopic = topic;
        connected = true;
    }

    /** Returns the prepared CONNECT frame for a host-provided transport. */
    public synchronized byte[] connectFrame() {
        return connectFrame == null ? null : connectFrame.clone();
    }

    /** Decodes one or more MQTT PUBLISH frames from a bounded stream chunk. */
    @Override public List<TelemetrySample> decode(Env env, byte[] payload) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.decode");
        if (payload == null || payload.length == 0 || payload.length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("invalid mqtt payload size");
        List<TelemetrySample> out = new ArrayList<>();
        int pos = 0;
        int count = 0;
        while (pos < payload.length) {
            if (++count > MAX_FRAMES) throw new IllegalArgumentException("mqtt frame limit exceeded");
            int start = pos;
            int fixed = payload[pos++] & 0xFF;
            if ((fixed & 0xF0) != 0x30) throw new IllegalArgumentException("expected mqtt PUBLISH");
            int qos = (fixed >> 1) & 0x03;
            if (qos == 3) throw new IllegalArgumentException("invalid mqtt QoS");
            int[] remaining = readRemaining(payload, pos);
            int length = remaining[0];
            pos = remaining[1];
            if (length < 2 || length > MAX_REMAINING || pos + length > payload.length)
                throw new IllegalArgumentException("truncated mqtt PUBLISH");
            int topicLen = ((payload[pos] & 0xFF) << 8) | (payload[pos + 1] & 0xFF);
            pos += 2;
            if (topicLen == 0 || topicLen > MAX_TOPIC_BYTES || topicLen > length - 2)
                throw new IllegalArgumentException("invalid mqtt topic length");
            String topic = new String(payload, pos, topicLen, StandardCharsets.UTF_8);
            if (topic.indexOf('+') >= 0 || topic.indexOf('#') >= 0)
                throw new IllegalArgumentException("wildcard mqtt topic");
            pos += topicLen;
            if (qos > 0) {
                if (length - 2 - topicLen < 2)
                    throw new IllegalArgumentException("missing mqtt packet id");
                pos += 2;
            }
            int payloadLen = length - 2 - topicLen - (qos > 0 ? 2 : 0);
            byte[] body = new byte[payloadLen];
            System.arraycopy(payload, pos, body, 0, payloadLen);
            pos += payloadLen;
            out.addAll(decodePublish(env, topic, body));
            if (out.size() > MAX_SAMPLES) throw new IllegalArgumentException("mqtt sample limit exceeded");
            frames++;
        }
        return List.copyOf(out);
    }

    /** Decodes one MQTT PUBLISH body (JSON telemetry envelope or topic-derived sample). */
    public static List<TelemetrySample> decodePublish(Env env, String topic, byte[] body) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.mqtt.publish");
        if (body == null || body.length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("invalid mqtt publish body");
        String text = new String(body, StandardCharsets.UTF_8);
        if (text.isBlank()) throw new IllegalArgumentException("empty mqtt publish body");
        Object parsed = Json.parse(text);
        String[] parts = topic == null ? new String[0] : topic.split("/");
        String topicDevice = parts.length >= 2 && !parts[1].isBlank() ? parts[1] : null;
        String topicMeasure = parts.length >= 3 && !parts[2].isBlank() ? parts[2] : null;
        if (parsed instanceof List<?> list) {
            List<TelemetrySample> out = new ArrayList<>();
            for (Object item : list) out.add(one(item, topicDevice, topicMeasure));
            return List.copyOf(out);
        }
        return List.of(one(parsed, topicDevice, topicMeasure));
    }

    private static TelemetrySample one(Object item, String topicDevice, String topicMeasure) {
        if (!(item instanceof Map<?, ?> m))
            throw new IllegalArgumentException("mqtt telemetry object required");
        Object dev = m.get("device"), meas = m.get("measure"), val = m.get("value");
        if (!(val instanceof Number n))
            throw new IllegalArgumentException("mqtt telemetry requires numeric value");
        String device = dev instanceof CharSequence cs ? cs.toString() : topicDevice;
        String measure = meas instanceof CharSequence cs ? cs.toString() : topicMeasure;
        Object ts = m.get("ts"), unit = m.get("unit"), quality = m.get("quality");
        Object attrs = m.get("attributes");
        Map<String, Object> safe = new LinkedHashMap<>();
        if (attrs instanceof Map<?, ?> am) {
            for (Map.Entry<?, ?> e : am.entrySet())
                safe.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        return new TelemetrySample(device, measure, ts == null ? null : ts.toString(),
                n.doubleValue(), unit == null ? "" : unit.toString(),
                quality == null ? "good" : quality.toString(), safe);
    }

    @Override public synchronized List<TelemetrySample> subscribe(Env env, int limit) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.subscribe");
        if (limit <= 0 || limit > MAX_SAMPLES) throw new IllegalArgumentException("invalid limit");
        List<TelemetrySample> out = new ArrayList<>();
        while (!inbound.isEmpty() && out.size() < limit) out.add(inbound.removeFirst());
        return List.copyOf(out);
    }

    /** Buffers decoded samples for {@link #subscribe}; checks neutralization first. */
    public synchronized void enqueue(Env env, List<TelemetrySample> samples) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.mqtt.enqueue");
        for (TelemetrySample s : samples) {
            if (s == null || inbound.size() >= MAX_SAMPLES)
                throw new IllegalArgumentException("mqtt inbound buffer is full");
            inbound.add(s);
        }
    }

    /** Encodes an outbound command as an MQTT PUBLISH frame; R34 neutralization applies. */
    @Override public synchronized DeliveryReceipt publish(Env env, MessageEnvelope command) throws Exception {
        Neutralization.assertEgressAllowed(env, "iiot.command");
        if (command == null || command.direction() != MessageEnvelope.Direction.OUTBOUND)
            throw new IllegalArgumentException("outbound command required");
        if (commandTopic == null)
            throw new IllegalStateException("mqtt command_topic is not configured");
        byte[] frame = publishFrame(commandTopic, 0,
                command.body().getBytes(StandardCharsets.UTF_8), 0);
        if (frame.length > MAX_PAYLOAD_BYTES + 512)
            throw new IllegalArgumentException("mqtt command frame exceeds size limit");
        published++;
        return new DeliveryReceipt(command.id(), id(), DeliveryReceipt.Status.QUEUED,
                "mqtt frame encoded for " + commandTopic, command.idempotencyKey(), Instant.now());
    }

    @Override public synchronized Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id());
        out.put("protocol", protocol());
        out.put("connected", connected);
        out.put("frames", frames);
        out.put("published", published);
        out.put("buffered", inbound.size());
        return Map.copyOf(out);
    }

    private static byte[] frame(int fixedHeader, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(fixedHeader);
        writeRemaining(out, body.length);
        out.write(body, 0, body.length);
        return out.toByteArray();
    }

    private static void writeString(ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 65535) throw new IllegalArgumentException("mqtt string too long");
        out.write(bytes.length >> 8);
        out.write(bytes.length & 0xFF);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeRemaining(ByteArrayOutputStream out, int length) {
        do {
            int digit = length % 128;
            length /= 128;
            if (length > 0) digit |= 0x80;
            out.write(digit);
        } while (length > 0);
    }

    private static int[] readRemaining(byte[] data, int pos) {
        int multiplier = 1;
        int length = 0;
        int count = 0;
        while (true) {
            if (pos >= data.length || count++ >= 4)
                throw new IllegalArgumentException("invalid mqtt remaining length");
            int digit = data[pos++] & 0xFF;
            length += (digit & 0x7F) * multiplier;
            if ((digit & 0x80) == 0) break;
            multiplier *= 128;
        }
        return new int[] { length, pos };
    }
}
