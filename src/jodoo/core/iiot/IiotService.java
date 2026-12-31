package jodoo.core.iiot;

import jodoo.core.bus.BusService;
import jodoo.core.expr.Values;
import jodoo.core.integration.Neutralization;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * R37 ingest/command pipeline. Inbound device traffic reuses R33 envelope
 * normalization and idempotency, telemetry is written through the
 * {@link TimeSeriesStore} on the caller's Env, and alert fan-out composes R29
 * automation triggers, R33 channels and the R30 realtime bus.
 */
public final class IiotService {
    private static final int MAX_KEYS = 20_000;
    private static final int MAX_BUFFER = 1000;
    private static final int MAX_ALERTS_PER_SAMPLE = 16;

    public record IngestResult(DeliveryReceipt receipt, List<Integer> telemetryIds,
                               List<DeliveryReceipt> alerts, boolean duplicate) {}

    private final MessageService messages;
    private final BusService bus;
    private final TimeSeriesStore series;
    private final Set<String> inboundKeys = new HashSet<>();
    private final Deque<BufferedSample> buffer = new ArrayDeque<>();

    private record BufferedSample(int deviceId, int measureId, String ts,
                                  double value, String quality) {}

    public IiotService(MessageService messages, BusService bus) {
        this(messages, bus, new TimeSeriesStore.EnvTimeSeriesStore());
    }

    public IiotService(MessageService messages, BusService bus, TimeSeriesStore series) {
        if (messages == null || series == null)
            throw new IllegalArgumentException("message service and time series store are required");
        this.messages = messages;
        this.bus = bus;
        this.series = series;
    }

    public TimeSeriesStore series() { return series; }
    public synchronized int buffered() { return buffer.size(); }

    /** Normalizes, deduplicates, decodes and stores one raw inbound device payload. */
    public synchronized IngestResult ingest(Env env, ProtocolAdapter adapter,
                                            String rawPayload, String idempotencyKey) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.ingest");
        if (adapter == null || rawPayload == null || rawPayload.isEmpty()
                || rawPayload.getBytes(StandardCharsets.UTF_8).length > ProtocolAdapter.MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("invalid device payload");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 512)
            throw new IllegalArgumentException("invalid idempotency key");
        if (inboundKeys.contains(idempotencyKey))
            return new IngestResult(null, List.of(), List.of(), true);
        List<ProtocolAdapter.TelemetrySample> samples = adapter.decode(
                env, rawPayload.getBytes(StandardCharsets.UTF_8));
        return ingestDecoded(env, adapter.id(), rawPayload, samples, idempotencyKey);
    }

    /** Stores already-authenticated and decoded samples with the same R33 audit/replay semantics. */
    public synchronized IngestResult ingestDecoded(Env env, String channelId, String rawBody,
                                                   List<ProtocolAdapter.TelemetrySample> samples,
                                                   String idempotencyKey) throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.ingest");
        if (samples == null || samples.isEmpty())
            throw new IllegalArgumentException("empty telemetry payload");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 512)
            throw new IllegalArgumentException("invalid idempotency key");
        if (inboundKeys.contains(idempotencyKey))
            return new IngestResult(null, List.of(), List.of(), true);
        String body = rawBody == null || rawBody.isBlank() ? Json.stringify(samples) : rawBody;
        MessageEnvelope envelope = MessageEnvelope.inbound("iiot-" + UUID.randomUUID(),
                channelId == null ? "iiot" : channelId, "iiot", "telemetry", body, idempotencyKey);
        DeliveryReceipt receipt = messages.ingestInternal(env, envelope);
        List<Integer> ids = new ArrayList<>();
        List<DeliveryReceipt> alerts = new ArrayList<>();
        for (ProtocolAdapter.TelemetrySample sample : samples) {
            int deviceId = requireByCode(env, IiotDefs.DEVICE, sample.deviceCode());
            int measureId = requireByCode(env, IiotDefs.MEASURE, sample.measureCode());
            double scale = Values.num(env.read(IiotDefs.MEASURE, measureId, "scale"));
            double scaled = jodoo.core.expr.DecimalMath.multiply(sample.value(), scale);
            int digits = ((Number) env.read(IiotDefs.MEASURE, measureId, "decimal_places")).intValue();
            double value = Values.round(scaled, Math.max(0, Math.min(18, digits)));
            String ts = TimeSeriesStore.parseTs(sample.ts()).toString();
            ids.add(series.append(env, deviceId, measureId, ts, value, sample.quality()));
            updateShadow(env, deviceId, sample.measureCode(), sample.unit(), ts, value, sample.quality());
            alerts.addAll(evaluateAlerts(env, deviceId, measureId, value, ts));
        }
        markKey(idempotencyKey);
        return new IngestResult(receipt, List.copyOf(ids), List.copyOf(alerts), false);
    }

    /** Drains a scripted adapter's inbound queue with deterministic replay keys. */
    public synchronized List<IngestResult> poll(Env env, ProtocolAdapter adapter, int limit)
            throws Exception {
        Neutralization.assertInboundAllowed(env, "iiot.subscribe");
        List<ProtocolAdapter.TelemetrySample> samples = adapter.subscribe(env, limit);
        List<IngestResult> out = new ArrayList<>();
        for (ProtocolAdapter.TelemetrySample s : samples) {
            String key = "poll:" + s.deviceCode() + ":" + s.measureCode() + ":"
                    + s.ts() + ":" + s.value();
            out.add(ingest(env, adapter, Json.stringify(Map.of(
                    "device", s.deviceCode(), "measure", s.measureCode(),
                    "ts", s.ts(), "value", s.value(), "unit", s.unit(),
                    "quality", s.quality())), key));
        }
        return List.copyOf(out);
    }

    /** Sends one outbound device command through the shared R34 egress choke point. */
    public DeliveryReceipt sendCommand(Env env, ProtocolAdapter adapter, String deviceCode,
                                       String command, Map<String, Object> params) throws Exception {
        Neutralization.assertEgressAllowed(env, "iiot.command");
        if (adapter == null || command == null || command.isBlank() || command.length() > 256)
            throw new IllegalArgumentException("invalid device command");
        int deviceId = requireByCode(env, IiotDefs.DEVICE, deviceCode);
        Map<String, Object> safeParams = new LinkedHashMap<>();
        if (params != null)
            for (Map.Entry<String, Object> e : params.entrySet())
                safeParams.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        MessageEnvelope envelope = MessageEnvelope.outbound("iiot-cmd-" + UUID.randomUUID(),
                adapter.id(), List.of(deviceCode), command,
                Json.stringify(safeParams), "cmd:" + UUID.randomUUID());
        DeliveryReceipt receipt = adapter.publish(env, envelope);
        // Touch the device row through the caller's Env so ACL/rules apply to command targeting.
        env.read(IiotDefs.DEVICE, deviceId, "id");
        return receipt;
    }

    /** Buffers a failed local sample for bounded offline replay; never opens a socket. */
    public synchronized void bufferFailed(int deviceId, int measureId, String ts,
                                          double value, String quality) {
        if (buffer.size() >= MAX_BUFFER) buffer.poll();
        buffer.add(new BufferedSample(deviceId, measureId, ts, value, quality));
    }

    public synchronized int replay(Env env) throws Exception {
        int count = 0;
        while (!buffer.isEmpty()) {
            BufferedSample b = buffer.peek();
            series.append(env, b.deviceId(), b.measureId(), b.ts(), b.value(), b.quality());
            buffer.poll();
            count++;
        }
        return count;
    }

    /** Evaluates active iiot.alert.rule rows and fans out through R33 and R30. */
    public List<DeliveryReceipt> evaluateAlerts(Env env, int deviceId, int measureId,
                                                double value, String ts) throws Exception {
        if (Boolean.TRUE.equals(env.context().get("skip_automation"))) return List.of();
        List<Integer> ruleIds = env.search(IiotDefs.ALERT_RULE,
                List.of(List.of("active", "=", true)));
        if (ruleIds.isEmpty()) return List.of();
        List<Map<String, Object>> rules = env.read(IiotDefs.ALERT_RULE, ruleIds,
                List.of("name", "device_id", "measure_id", "operator", "threshold",
                        "channel_ids", "user_ids"));
        List<DeliveryReceipt> out = new ArrayList<>();
        for (Map<String, Object> rule : rules) {
            Object d = rule.get("device_id");
            if (d != null && Values.idsOf(d).stream().noneMatch(id -> id == deviceId)) continue;
            Object m = rule.get("measure_id");
            if (m != null && Values.idsOf(m).stream().noneMatch(id -> id == measureId)) continue;
            if (!triggers(String.valueOf(rule.get("operator")), value,
                    Values.num(rule.get("threshold")))) continue;
            out.addAll(fireAlert(env, rule, deviceId, measureId, value, ts));
            if (out.size() >= MAX_ALERTS_PER_SAMPLE) break;
        }
        return List.copyOf(out);
    }

    private List<DeliveryReceipt> fireAlert(Env env, Map<String, Object> rule, int deviceId,
                                            int measureId, double value, String ts) throws Exception {
        String body = rule.get("name") + ": " + value + " at " + ts
                + " (device=" + deviceId + ", measure=" + measureId + ")";
        List<String> channels = csv(String.valueOf(rule.get("channel_ids") == null
                ? "" : rule.get("channel_ids")));
        List<DeliveryReceipt> receipts = new ArrayList<>();
        if (!channels.isEmpty()) {
            MessageEnvelope out = MessageEnvelope.outbound("iiot-alert-" + UUID.randomUUID(),
                    channels.get(0), channels, "iiot.alert", body, "alert:" + UUID.randomUUID());
            receipts.addAll(messages.send(env, out, channels));
        }
        if (bus != null) {
            List<Integer> userIds = new ArrayList<>();
            for (String u : csv(String.valueOf(rule.get("user_ids") == null
                    ? "" : rule.get("user_ids")))) {
                try { userIds.add(Integer.parseInt(u)); }
                catch (NumberFormatException ignored) { /* skip invalid user id */ }
            }
            if (!userIds.isEmpty())
                bus.sendNotification(env, userIds, Json.stringify(Map.of("type", "iiot.alert",
                        "message", body, "device_id", deviceId, "measure_id", measureId)));
        }
        return receipts;
    }

    private static boolean triggers(String op, double value, double threshold) {
        int c = jodoo.core.expr.DecimalMath.compare(value, threshold);
        return switch (op) {
            case "gt" -> c > 0;
            case "ge" -> c >= 0;
            case "lt" -> c < 0;
            case "le" -> c <= 0;
            default -> false;
        };
    }

    private static List<String> csv(String raw) {
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private static int requireByCode(Env env, String model, String code) throws Exception {
        List<Integer> ids = env.search(model, List.of(List.of("code", "=", code),
                List.of("active", "=", true)));
        if (ids.isEmpty()) throw new IllegalArgumentException("unknown " + model + " code: " + code);
        return ids.get(0);
    }

    @SuppressWarnings("unchecked")
    private static void updateShadow(Env env, int deviceId, String measureCode, String unit,
                                     String ts, double value, String quality) throws Exception {
        Object raw = env.read(IiotDefs.DEVICE, deviceId, "shadow");
        Map<String, Object> shadow = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> m)
            for (Map.Entry<?, ?> e : m.entrySet())
                shadow.put(String.valueOf(e.getKey()), e.getValue());
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("value", value);
        last.put("ts", ts);
        last.put("unit", unit == null ? "" : unit);
        last.put("quality", quality);
        shadow.put(measureCode, last);
        Object lastSeen = env.read(IiotDefs.DEVICE, deviceId, "last_seen");
        String current = lastSeen == null ? "" : String.valueOf(lastSeen);
        String seen = current.isEmpty() || ts.compareTo(current) > 0 ? ts : current;
        env.write(IiotDefs.DEVICE, List.of(deviceId), Map.of("shadow", shadow, "last_seen", seen));
    }

    private synchronized void markKey(String key) {
        if (inboundKeys.size() >= MAX_KEYS) inboundKeys.clear();
        inboundKeys.add(key);
    }
}
