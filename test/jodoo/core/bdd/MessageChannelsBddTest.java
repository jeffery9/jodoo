package jodoo.core.bdd;

import jodoo.core.integration.Neutralization;
import jodoo.core.ir.IrDefs;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/message_channels.feature. */
public class MessageChannelsBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env root;
    private MessageService messages;

    @Before
    public void setup() {
        Neutralization.setConfigOverride(null);
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        root = new Env(mgr.current(), store);
        messages = new MessageService(2, 0);
    }

    @After
    public void teardown() { Neutralization.setConfigOverride(null); }

    private static final class ScriptedChannel implements MessageChannel {
        private final String id, kind;
        private final int failTimes;
        private final List<MessageEnvelope> sent = new ArrayList<>();
        private final List<MessageEnvelope> inbound = new ArrayList<>();
        private int attempts = 0;
        private final String secret = "channel-api-secret";

        ScriptedChannel(String id, String kind, int failTimes) {
            this.id = id; this.kind = kind; this.failTimes = failTimes;
        }

        @Override public String id() { return id; }
        @Override public String kind() { return kind; }

        @Override
        public DeliveryReceipt send(Env env, MessageEnvelope envelope) {
            attempts++;
            if (attempts <= failTimes)
                throw new IllegalStateException(kind + " temporary gateway failure");
            sent.add(envelope);
            return new DeliveryReceipt(envelope.id(), id,
                    DeliveryReceipt.Status.SENT, "", envelope.idempotencyKey(), null);
        }

        @Override
        public List<MessageEnvelope> receive(Env env, int limit) {
            return List.copyOf(inbound.subList(0, Math.min(limit, inbound.size())));
        }

        @Override
        public Map<String, Object> describe() {
            return Map.of("id", id, "kind", kind, "healthy", true, "transport", kind);
        }
    }

    @Test("Given a message registry with email and sms scripted channels; when I send one envelope to both channels and the sms channel fails once before succeeding; then each channel has its own delivery receipt and the retry is bounded and no secret is exposed by channel descriptors")
    public void multiChannelFanOutWithIndependentReceipts() throws Exception {
        ScriptedChannel email = new ScriptedChannel("mail_primary", "email", 0);
        ScriptedChannel sms = new ScriptedChannel("sms_gateway", "sms", 1);
        messages.register(email);
        messages.register(sms);

        MessageEnvelope envelope = MessageEnvelope.outbound("n-1", "mail_primary",
                List.of("ops@example.com"), "Alert", "Disk almost full", "idem-1");
        List<DeliveryReceipt> sent = messages.send(root, envelope,
                List.of("mail_primary", "sms_gateway"));
        eq(sent.size(), 2);
        eq(sent.get(0).status(), DeliveryReceipt.Status.SENT);
        eq(sent.get(1).status(), DeliveryReceipt.Status.SENT);
        eq(email.attempts, 1);
        eq(sms.attempts, 2);
        eq(email.sent.size(), 1);
        eq(sms.sent.size(), 1);
        eq(sms.sent.get(0).channel(), "sms_gateway");

        // Replay of the same idempotency key must not re-send.
        messages.send(root, envelope, List.of("mail_primary", "sms_gateway"));
        eq(email.attempts, 1);
        eq(sms.attempts, 2);
        eq(messages.receipts().size(), 2);
        eq(root.searchCount(IrDefs.IR_MESSAGE_DELIVERY, jodoo.core.orm.Query.of()), 2);

        List<Map<String, Object>> descriptors = messages.describe();
        eq(descriptors.size(), 2);
        eq(descriptors.get(0).get("id"), "mail_primary");
        eq(descriptors.get(1).get("id"), "sms_gateway");
        isFalse(String.valueOf(descriptors).contains("channel-api-secret"));
    }

    @Test("Given a message registry with email and sms scripted channels; when I ingest two inbound envelopes with the same idempotency key; then only one delivery receipt is created and the router sees one message and hostile oversized or blank payloads are rejected")
    public void inboundNormalizationAndIdempotentReplay() throws Exception {
        ScriptedChannel email = new ScriptedChannel("mail_primary", "email", 0);
        ScriptedChannel sms = new ScriptedChannel("sms_gateway", "sms", 0);
        messages.register(email);
        messages.register(sms);
        List<MessageEnvelope> routed = new ArrayList<>();
        messages.addRouter((env, envelope) -> routed.add(envelope));

        MessageEnvelope fromEmail = MessageEnvelope.inbound("in-1", "mail_primary",
                "customer@example.com", "Re: Order", "Please confirm", "idem-in-1");
        MessageEnvelope fromSms = MessageEnvelope.inbound("in-2", "sms_gateway",
                "+15550100", null, "Please confirm", "idem-in-1");
        DeliveryReceipt first = messages.ingest(root, fromEmail);
        DeliveryReceipt replay = messages.ingest(root, fromSms);
        eq(first.status(), DeliveryReceipt.Status.RECEIVED);
        eq(replay.status(), DeliveryReceipt.Status.RECEIVED);
        eq(routed.size(), 1);
        eq(messages.receipts().size(), 1);
        eq(root.searchCount(IrDefs.IR_MESSAGE_DELIVERY, jodoo.core.orm.Query.of()), 1);

        throwsOf(IllegalArgumentException.class, () -> messages.ingest(root, null));
        throwsOf(IllegalArgumentException.class, () -> MessageEnvelope.inbound(
                "bad", "mail_primary", "a@b", "subj", "   ", "idem-blank"));
        throwsOf(IllegalArgumentException.class, () -> MessageEnvelope.inbound(
                "bad", "mail_primary", "a@b", "subj", "x".repeat(70_000), "idem-large"));
        throwsOf(IllegalArgumentException.class, () -> messages.ingest(root,
                MessageEnvelope.inbound(
                        "bad", "unknown_channel", "a@b", "subj", "body", "idem-unknown")));
        throwsOf(IllegalArgumentException.class, () -> MessageEnvelope.outbound(
                "bad", "mail_primary", List.of(), "subj", "body", "idem-no-recipients"));
        throwsOf(IllegalArgumentException.class, () -> new MessageEnvelope(
                "bad", MessageEnvelope.Direction.INBOUND, "mail_primary", List.of(), "a@b",
                "subj", "body", java.util.Collections.singletonMap(null, "v"), "idem-null-meta", null));

        email.inbound.add(MessageEnvelope.inbound("poll-1", "mail_primary",
                "a@b", null, "polled", "idem-poll"));
        eq(messages.receive(root, "mail_primary", 10).size(), 1);
        eq(routed.size(), 2);
    }

    @Test("Given a message registry with scripted channels on a neutralized database; when a superuser sends an envelope or ingests an inbound callback; then both are blocked by the shared neutralization choke point and local ORM reads and writes remain available")
    public void neutralizationBlocksAllChannelTraffic() throws Exception {
        ScriptedChannel email = new ScriptedChannel("mail_primary", "email", 0);
        messages.register(email);
        Neutralization.setNeutralized(root, true, "admin");
        Env sudo = root.sudo();
        MessageEnvelope out = MessageEnvelope.outbound("n-1", "mail_primary",
                List.of("ops@example.com"), "Alert", "Body", "idem-n");
        MessageEnvelope in = MessageEnvelope.inbound("in-1", "mail_primary",
                "a@b", null, "Body", "idem-i");
        throwsOf(Neutralization.NeutralizedException.class,
                () -> messages.send(sudo, out, List.of("mail_primary")));
        throwsOf(Neutralization.NeutralizedException.class,
                () -> messages.ingest(sudo, in));
        throwsOf(Neutralization.NeutralizedException.class,
                () -> messages.receive(sudo, "mail_primary", 10));
        eq(email.attempts, 0);
        eq(messages.receipts().size(), 0);
        int partner = root.create("res.partner", Map.of("name", "Local"));
        eq(root.read("res.partner", partner, "name"), "Local");

        Neutralization.setNeutralized(root, false, "admin");
        eq(messages.send(sudo, out, List.of("mail_primary")).size(), 1);
        eq(email.attempts, 1);
    }
}
