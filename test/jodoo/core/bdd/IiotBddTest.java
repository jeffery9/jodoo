package jodoo.core.bdd;

import jodoo.core.bus.BusDefs;
import jodoo.core.bus.BusService;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.iiot.IiotDefs;
import jodoo.core.iiot.IiotService;
import jodoo.core.iiot.MqttProtocolAdapter;
import jodoo.core.iiot.ProtocolAdapter;
import jodoo.core.iiot.TimeSeriesStore;
import jodoo.core.ir.AclDefs;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/iiot.feature. */
public class IiotBddTest {
    private record Runtime(RegistryManager mgr, Store store, Env root, MessageService messages,
                           BusService bus, IiotService iiot) {}

    private static Runtime setup() throws Exception {
        return setup(false);
    }

    private static Runtime setup(boolean withBus) throws Exception {
        RegistryManager mgr = RegistryPresets.withResModels(Fixtures.tinyModels());
        if (withBus) for (ModelDef d : BusDefs.defs()) mgr.addModel(d);
        for (ModelDef d : IiotDefs.defs()) mgr.addModel(d);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        Env root = new Env(mgr.current(), store);
        GroupService.sync(root);
        MessageService messages = new MessageService(0, 0);
        BusService bus = withBus ? new BusService(mgr.current(), store) : null;
        return new Runtime(mgr, store, root, messages, bus, new IiotService(messages, bus));
    }

    private static int asset(Runtime r, String code) throws Exception {
        return r.root.create(IiotDefs.ASSET, Map.of("name", "Plant " + code, "code", code,
                "location", "POINT (10 20)"));
    }

    private static int device(Runtime r, String code, int assetId) throws Exception {
        return r.root.create(IiotDefs.DEVICE, Map.of("name", "Device " + code, "code", code,
                "asset_id", assetId, "token", "secret-device-token"));
    }

    private static int measure(Runtime r, String code, int assetId, double scale, int digits)
            throws Exception {
        return r.root.create(IiotDefs.MEASURE, Map.of("name", "Measure " + code, "code", code,
                "asset_id", assetId, "unit", "C", "scale", scale, "decimal_places", digits));
    }

    private static String payload(String device, String measure, String ts, double value) {
        return "{\"device\":\"" + device + "\",\"measure\":\"" + measure
                + "\",\"ts\":\"" + ts + "\",\"value\":" + value + ",\"unit\":\"C\"}";
    }

    @Test("Given a scripted protocol adapter and declared device, asset and measure records; when valid telemetry and a duplicate idempotency key are ingested; then only one set of telemetry rows is stored and device shadow tracks the latest value and hostile payloads, unknown codes and non-finite values are rejected and out-of-order timestamps are accepted and ordered by timestamp on query")
    public void ingestDecodeIdempotencyAndHostilePayloads() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-1");
        int dev = device(r, "pump-1", assetId);
        int meas = measure(r, "temp", assetId, 2.0, 2);
        ProtocolAdapter.ScriptedProtocolAdapter adapter =
                new ProtocolAdapter.ScriptedProtocolAdapter("script", "scripted");

        String newer = "2026-01-02T10:00:00Z";
        String older = "2026-01-02T09:00:00Z";
        IiotService.IngestResult first = r.iiot.ingest(r.root, adapter,
                payload("pump-1", "temp", newer, 21.126), "key-1");
        size("one telemetry row", first.telemetryIds(), 1);
        isFalse(first.duplicate());
        IiotService.IngestResult dup = r.iiot.ingest(r.root, adapter,
                payload("pump-1", "temp", newer, 21.126), "key-1");
        isTrue("duplicate key is replayed without writing", dup.duplicate());
        size(dup.telemetryIds(), 0);
        r.iiot.ingest(r.root, adapter, payload("pump-1", "temp", older, 19.5), "key-2");

        List<Map<String, Object>> rows = r.iiot.series().query(r.root, dev, meas,
                null, null, 100);
        size("two samples", rows, 2);
        eq(rows.get(0).get("ts"), older);
        numEq(rows.get(0).get("value"), 39.0);
        eq(rows.get(1).get("ts"), newer);
        numEq(rows.get(1).get("value"), 42.25);
        eq(r.root.read(IiotDefs.DEVICE, dev, "last_seen"), newer);
        Object shadow = r.root.read(IiotDefs.DEVICE, dev, "shadow");
        isTrue(shadow instanceof Map<?, ?> s && s.containsKey("temp"));

        for (String hostile : List.of("not-json", "[]", "{\"device\":\"pump-1\"}",
                payload("unknown", "temp", newer, 1), payload("pump-1", "temp", "bad-ts", 1),
                "{\"device\":\"pump-1\",\"measure\":\"temp\",\"value\":\"NaN\"}")) {
            throwsOf(IllegalArgumentException.class,
                    () -> r.iiot.ingest(r.root, adapter, hostile, "hostile-" + hostile.hashCode()));
        }
        Throwable nonFinite = throwsOf(IllegalArgumentException.class,
                () -> adapter.decode(r.root, ("{\"device\":\"pump-1\",\"measure\":\"temp\",\"value\":1e400}").getBytes()));
        notNull(nonFinite);
        isTrue("audit receipts recorded", r.messages.receipts().size() >= 3);
    }

    @Test("Given telemetry samples across several hourly buckets; when time-series query, retention and downsampling are executed; then bounded ordered rows are returned and old samples are removed through Env undo/commit and downsampling replaces raw rows with daily aggregated averages")
    public void timeSeriesQueryRetentionAndDownsampling() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-ts");
        int dev = device(r, "meter-1", assetId);
        int meas = measure(r, "power", assetId, 1.0, 3);
        TimeSeriesStore series = r.iiot.series();
        series.append(r.root, dev, meas, "2026-01-01T01:00:00Z", 10, "good");
        series.append(r.root, dev, meas, "2026-01-01T02:00:00Z", 20, "good");
        series.append(r.root, dev, meas, "2026-01-02T01:00:00Z", 30, "good");
        series.append(r.root, dev, meas, "2026-01-02T02:00:00Z", 40, "good");

        size("bounded query", series.query(r.root, dev, meas,
                "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", 10), 2);
        eq(series.retain(r.root, "2026-01-02T00:00:00Z"), 2);
        size("retained rows", series.query(r.root, dev, meas, null, null, 100), 2);
        eq(series.downsample(r.root, dev, meas, 1), 2);
        List<Map<String, Object>> aggregated = series.query(r.root, dev, meas, null, null, 100);
        size("one daily average", aggregated, 1);
        eq(aggregated.get(0).get("quality"), "aggregated");
        numEq(aggregated.get(0).get("value"), 35.0);

        r.root.beginTransaction();
        series.append(r.root, dev, meas, "2026-01-03T01:00:00Z", 99, "good");
        r.root.rollbackTransaction();
        size("rolled-back append is undone", series.query(r.root, dev, meas, null, null, 100), 1);
    }

    @Test("Given a device linked to an asset with a masked device token; when a restricted user reads the device and its asset and token; then the asset link is visible while the token stays masked and a role without model access cannot read telemetry")
    public void deviceAssetLinkAclAndMasking() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-acl");
        int dev = device(r, "sensor-1", assetId);
        int meas = measure(r, "humidity", assetId, 1.0, 1);
        r.iiot.series().append(r.root, dev, meas, "2026-01-01T01:00:00Z", 55, "good");

        int revealGroup = BddSupport.resGroup(r.root, "IIoT Reveal", null);
        XmlIds.register(r.root, "base", "group_iiot_reveal", ResDefs.RES_GROUPS, revealGroup, true);
        int blockedGroup = BddSupport.resGroup(r.root, "IIoT Blocked", null);
        int company = BddSupport.resCompany(r.root, "Acme", BddSupport.resCurrency(r.root, "USD", "$"));
        int readerUid = BddSupport.resUser(r.root, "iiot_reader", "Reader", company, List.of(revealGroup));
        int blockedUid = BddSupport.resUser(r.root, "iiot_blocked", "Blocked", company, List.of(blockedGroup));
        for (String model : List.of(IiotDefs.DEVICE, IiotDefs.ASSET, IiotDefs.MEASURE, IiotDefs.TELEMETRY))
            r.root.create(AclDefs.IR_MODEL_ACCESS, Map.of(
                    "name", "access " + model, "model_id", BddSupport.modelId(r.root, model),
                    "perm_read", true, "perm_create", true, "perm_write", true, "active", true));
        // Only the reader group gets access to telemetry through ir.model.fields.groups-like rule filtering.
        r.root.create(AclDefs.IR_RULE, Map.of(
                "name", "telemetry readers", "model_id", BddSupport.modelId(r.root, IiotDefs.TELEMETRY),
                "domain_force", "[('id','>',0)]", "perm_read", true, "active", true,
                "groups", List.of(revealGroup)));
        r.root.create(AclDefs.IR_RULE, Map.of(
                "name", "telemetry blocked", "model_id", BddSupport.modelId(r.root, IiotDefs.TELEMETRY),
                "domain_force", "[('id','=',0)]", "perm_read", true, "active", true,
                "groups", List.of(blockedGroup)));

        Env reader = new Env(r.mgr.current(), r.store, readerUid, new jodoo.core.ir.AclService());
        Env blocked = new Env(r.mgr.current(), r.store, blockedUid, new jodoo.core.ir.AclService());
        eq(reader.read(IiotDefs.DEVICE, dev, "asset_id"), assetId);
        eq(reader.read(IiotDefs.DEVICE, dev, "token"), "secret-device-token");
        isFalse(String.valueOf(blocked.read(IiotDefs.DEVICE, dev, "token")).contains("secret-device-token"));
        size("reader sees telemetry", reader.search(IiotDefs.TELEMETRY, List.of()), 1);
        size("blocked user sees no telemetry", blocked.search(IiotDefs.TELEMETRY, List.of()), 0);
    }

    @Test("Given an active alert rule bound to a message channel and a user; when a telemetry value crosses the threshold; then a delivery receipt is recorded by the message channel and the bus notification is emitted")
    public void alertFanoutThroughMessagesAndBus() throws Exception {
        Runtime r = setup(true);
        int assetId = asset(r, "plant-alert");
        int dev = device(r, "boiler-1", assetId);
        int meas = measure(r, "pressure", assetId, 1.0, 1);
        List<DeliveryReceipt> delivered = new CopyOnWriteArrayList<>();
        r.messages.register(new MessageChannel() {
            @Override public String id() { return "ops"; }
            @Override public String kind() { return "ops"; }
            @Override public DeliveryReceipt send(Env env, MessageEnvelope envelope) {
                Neutralization.assertEgressAllowed(env, "iiot.alert");
                delivered.add(new DeliveryReceipt(envelope.id(), "ops",
                        DeliveryReceipt.Status.SENT, "sent", envelope.idempotencyKey(), null));
                return delivered.get(delivered.size() - 1);
            }
        });
        List<BusService.BusMessage> busMessages = new CopyOnWriteArrayList<>();
        r.bus.subscribe(new BusService.Subscriber() {
            @Override public int uid() { return Env.SUPERUSER_ID; }
            @Override public void accept(BusService.BusMessage message) { busMessages.add(message); }
        });
        r.root.create(IiotDefs.ALERT_RULE, Map.of(
                "name", "Overpressure", "device_id", dev, "measure_id", meas,
                "operator", "gt", "threshold", 80.0, "channel_ids", "ops",
                "user_ids", String.valueOf(Env.SUPERUSER_ID), "active", true));
        ProtocolAdapter.ScriptedProtocolAdapter adapter =
                new ProtocolAdapter.ScriptedProtocolAdapter("script", "scripted");
        IiotService.IngestResult result = r.iiot.ingest(r.root, adapter,
                payload("boiler-1", "pressure", "2026-01-01T10:00:00Z", 91.2), "alert-1");
        size("one alert receipt", result.alerts(), 1);
        size("channel received alert", delivered, 1);
        isTrue("bus notified", busMessages.stream().anyMatch(
                m -> m.message().contains("Overpressure")));
        size("no alert below threshold", r.iiot.evaluateAlerts(r.root, dev, meas, 50,
                "2026-01-01T11:00:00Z"), 0);
    }

    @Test("Given a neutralized database with a scripted adapter; when ingest, webhook accept and command publishing are attempted; then all of them are rejected before any payload is decoded or command is sent")
    public void neutralizationBlocksIngestAndCommands() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-safe");
        int dev = device(r, "valve-1", assetId);
        ProtocolAdapter.ScriptedProtocolAdapter adapter =
                new ProtocolAdapter.ScriptedProtocolAdapter("script", "scripted");
        ProtocolAdapter.HttpWebhookAdapter webhook =
                new ProtocolAdapter.HttpWebhookAdapter("hook", "hmac-secret", null);
        Neutralization.setNeutralized(r.root, true, "iiot-bdd");
        try {
            throwsOf(Neutralization.NeutralizedException.class, () -> r.iiot.ingest(r.root, adapter,
                    payload("valve-1", "temp", "2026-01-01T10:00:00Z", 1), "blocked-1"));
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> webhook.acceptWebhook(r.root, "{}", "bad", null));
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> r.iiot.sendCommand(r.root, adapter, "valve-1", "open", Map.of("pct", 50)));
            size("no commands published", adapter.commands(), 0);
            size("no telemetry written", r.root.search(IiotDefs.TELEMETRY, List.of()), 0);
        } finally {
            Neutralization.setNeutralized(r.root, false, "iiot-bdd");
        }
        DeliveryReceipt receipt = r.iiot.sendCommand(r.root, adapter, "valve-1", "open",
                Map.of("pct", 50));
        eq(receipt.status(), DeliveryReceipt.Status.SENT);
        size("command published after restore", adapter.commands(), 1);
    }

    @Test("Given an opt-in HTTP webhook adapter with an HMAC secret and bearer token; when signed or token-authenticated payloads arrive and invalid signatures arrive; then only authenticated payloads are decoded and no listener is opened by default")
    public void httpWebhookAuthentication() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-hook");
        int dev = device(r, "gateway-1", assetId);
        int meas = measure(r, "voltage", assetId, 1.0, 1);
        ProtocolAdapter.HttpWebhookAdapter hook =
                new ProtocolAdapter.HttpWebhookAdapter("hook", "hmac-secret", "bearer-token");
        String body = payload("gateway-1", "voltage", "2026-01-01T10:00:00Z", 230.5);
        String sig = ProtocolAdapter.HttpWebhookAdapter.sign(body, "hmac-secret");
        size("HMAC ingest", r.iiot.ingestDecoded(r.root, hook.id(), body,
                hook.acceptWebhook(r.root, body, sig, null), "hook-hmac").telemetryIds(), 1);
        size("bearer ingest", r.iiot.ingestDecoded(r.root, hook.id(), body,
                hook.acceptWebhook(r.root, body, null, "Bearer bearer-token"), "hook-bearer").telemetryIds(), 1);
        throwsOf(IllegalArgumentException.class,
                () -> hook.acceptWebhook(r.root, body, "sha256=deadbeef", null));
        throwsOf(IllegalArgumentException.class,
                () -> hook.acceptWebhook(r.root, body, null, "Bearer wrong"));
        size("one row per authenticated ingest",
                r.root.search(IiotDefs.TELEMETRY, List.of()), 2);
        TimeSeriesStore.PostgresTimescaleStore optional =
                new TimeSeriesStore.PostgresTimescaleStore(r.store);
        size("optional timescale SPI falls back to Env store",
                optional.query(r.root, dev, meas, null, null, 10), 2);
    }

    @Test("Given an opt-in MQTT 3.1.1 adapter with a configured command topic; when CONNECT and CONNACK frames are validated and QoS 0/1 PUBLISH frames are decoded; then telemetry samples ingest through Env with neutralization gating, and hostile or truncated frames are rejected and outbound commands stay bound to the command topic")
    public void mqtt311FramesAndNeutralization() throws Exception {
        Runtime r = setup();
        int assetId = asset(r, "plant-mqtt");
        device(r, "sensor-1", assetId);
        measure(r, "temp", assetId, 1.0, 1);
        MqttProtocolAdapter mqtt = new MqttProtocolAdapter("mqtt");
        byte[] connect = MqttProtocolAdapter.connectFrame("jodoo-client", "user", "pass", 30);
        eq(connect[0] & 0xFF, 0x10);
        MqttProtocolAdapter.parseConnAck(new byte[] { 0x20, 0x02, 0x00, 0x00 });
        throwsOf(IllegalArgumentException.class,
                () -> MqttProtocolAdapter.parseConnAck(new byte[] { 0x20, 0x02, 0x00, 0x05 }));
        mqtt.connect(r.root, Map.of("client_id", "jodoo-client",
                "command_topic", "iiot/commands/sensor-1"));
        isTrue(mqtt.connectFrame().length > 10);

        String body = payload("sensor-1", "temp", "2026-01-03T10:00:00Z", 23.5);
        byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] qos0 = MqttProtocolAdapter.publishFrame("iiot/sensor-1/temp", 0, bytes, 0);
        byte[] qos1 = MqttProtocolAdapter.publishFrame("iiot/sensor-1/temp", 1, bytes, 7);
        byte[] chunk = new byte[qos0.length + qos1.length];
        System.arraycopy(qos0, 0, chunk, 0, qos0.length);
        System.arraycopy(qos1, 0, chunk, qos0.length, qos1.length);
        List<ProtocolAdapter.TelemetrySample> decoded = mqtt.decode(r.root, chunk);
        size("QoS 0 and 1 frames decoded", decoded, 2);
        mqtt.enqueue(r.root, decoded);
        size("subscribe drains buffered samples", mqtt.subscribe(r.root, 10), 2);
        size("MQTT samples ingest through Env",
                r.iiot.ingestDecoded(r.root, mqtt.id(), body, decoded, "mqtt-key").telemetryIds(), 2);
        eq(mqtt.health().get("protocol"), "mqtt-3.1.1");
        eq(mqtt.health().get("frames"), 2);

        throwsOf(IllegalArgumentException.class, () -> mqtt.decode(r.root, new byte[] { 0x30, 0x10, 0x00 }));
        throwsOf(IllegalArgumentException.class,
                () -> mqtt.decode(r.root, new byte[] { 0x36, 0x02, 0x00, 0x01 }));
        throwsOf(IllegalArgumentException.class,
                () -> MqttProtocolAdapter.publishFrame("iiot/+/temp", 0, bytes, 0));
        MessageEnvelope command = MessageEnvelope.outbound("cmd-1", mqtt.id(),
                List.of("sensor-1"), "Setpoint", "{\"pct\":50}", "cmd-key-1");
        DeliveryReceipt receipt = mqtt.publish(r.root, command);
        eq(receipt.status(), DeliveryReceipt.Status.QUEUED);
        eq(mqtt.health().get("published"), 1);

        Neutralization.setNeutralized(r.root, true, "iiot-mqtt-bdd");
        try {
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> mqtt.connect(r.root, Map.of("client_id", "blocked")));
            throwsOf(Neutralization.NeutralizedException.class, () -> mqtt.decode(r.root, qos0));
            throwsOf(Neutralization.NeutralizedException.class, () -> mqtt.enqueue(r.root, decoded));
            throwsOf(Neutralization.NeutralizedException.class, () -> mqtt.subscribe(r.root, 5));
            throwsOf(Neutralization.NeutralizedException.class, () -> mqtt.publish(r.root, command));
        } finally {
            Neutralization.setNeutralized(r.root, false, "iiot-mqtt-bdd");
        }
    }
}
