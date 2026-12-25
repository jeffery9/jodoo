package jodoo.core.message;

import jodoo.core.integration.Neutralization;
import jodoo.core.ir.IrDefs;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * R33 message channel registry and shared egress/ingress choke point.
 *
 * <p>Outbound sends fan out to several channels with independent receipts and
 * bounded retries. Inbound messages are normalized into {@link MessageEnvelope},
 * deduplicated by idempotency key and routed to registered handlers. Every
 * outbound send and inbound ingest is gated by {@link Neutralization} and
 * audited through a root {@link Env}; caller ACLs are never bypassed for
 * routing handlers.</p>
 */
public final class MessageService {
    /** Handles a normalized inbound envelope inside the caller's Env. */
    @FunctionalInterface
    public interface InboundRouter {
        void route(Env env, MessageEnvelope envelope) throws Exception;
    }

    private static final int MAX_CHANNELS = 64;
    private static final int MAX_TARGETS = 16;
    private static final int MAX_RECEIPTS = 20_000;

    private final Map<String, MessageChannel> channels = new LinkedHashMap<>();
    private final List<InboundRouter> routers = new ArrayList<>();
    private final List<DeliveryReceipt> receipts = new ArrayList<>();
    private final int maxRetries;
    private final long backoffMillis;

    public MessageService() { this(2, 0); }

    public MessageService(int maxRetries, long backoffMillis) {
        if (maxRetries < 0 || maxRetries > 5)
            throw new IllegalArgumentException("maxRetries must be 0..5");
        if (backoffMillis < 0 || backoffMillis > 1000)
            throw new IllegalArgumentException("backoffMillis must be 0..1000");
        this.maxRetries = maxRetries;
        this.backoffMillis = backoffMillis;
    }

    public synchronized void register(MessageChannel channel) {
        if (channel == null || channel.id() == null || channel.id().isBlank()
                || channel.kind() == null || channel.kind().isBlank())
            throw new IllegalArgumentException("channel id and kind are required");
        if (channels.containsKey(channel.id()))
            throw new IllegalArgumentException("duplicate channel: " + channel.id());
        if (channels.size() >= MAX_CHANNELS)
            throw new IllegalArgumentException("channel registry is full");
        channels.put(channel.id(), channel);
    }

    public synchronized void unregister(String id) { channels.remove(id); }

    public synchronized void addRouter(InboundRouter router) {
        if (router == null) throw new IllegalArgumentException("router is required");
        routers.add(router);
    }

    /** Credential-free descriptors for diagnostics. */
    public synchronized List<Map<String, Object>> describe() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> ids = new ArrayList<>(channels.keySet());
        java.util.Collections.sort(ids, Comparator.naturalOrder());
        for (String id : ids) out.add(channels.get(id).describe());
        return List.copyOf(out);
    }

    public synchronized List<DeliveryReceipt> receipts() { return List.copyOf(receipts); }

    /** Sends one logical notification to the requested channels with independent receipts. */
    public synchronized List<DeliveryReceipt> send(Env env, MessageEnvelope envelope,
                                                   List<String> channelIds) throws Exception {
        Neutralization.assertEgressAllowed(env, "message.channel");
        validateOutbound(envelope);
        List<String> targets = channelIds == null || channelIds.isEmpty()
                ? List.of(envelope.channel()) : List.copyOf(channelIds);
        if (targets.isEmpty() || targets.size() > MAX_TARGETS)
            throw new IllegalArgumentException("invalid channel target count");
        List<DeliveryReceipt> out = new ArrayList<>();
        for (String target : targets) {
            if (target == null || target.isBlank())
                throw new IllegalArgumentException("invalid channel target");
            MessageChannel channel = channels.get(target);
            if (channel == null) throw new IllegalArgumentException("unknown message channel: " + target);
            MessageEnvelope scoped = withChannel(envelope, target);
            DeliveryReceipt existing = findReceipt(target, envelope.idempotencyKey());
            if (existing != null && existing.status() != DeliveryReceipt.Status.FAILED) {
                out.add(existing);
                continue;
            }
            out.add(sendOne(env, channel, scoped));
        }
        return List.copyOf(out);
    }

    private DeliveryReceipt sendOne(Env env, MessageChannel channel, MessageEnvelope envelope)
            throws Exception {
        DeliveryReceipt last = null;
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                DeliveryReceipt receipt = channel.send(env, envelope);
                DeliveryReceipt finalReceipt = receipt == null
                        ? new DeliveryReceipt(envelope.id(), channel.id(),
                                DeliveryReceipt.Status.SENT, "", envelope.idempotencyKey(), null)
                        : new DeliveryReceipt(envelope.id(), channel.id(), receipt.status(),
                                receipt.detail(), envelope.idempotencyKey(), receipt.timestamp());
                record(env, finalReceipt, envelope, true);
                return finalReceipt;
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                last = new DeliveryReceipt(envelope.id(), channel.id(),
                        DeliveryReceipt.Status.FAILED, message, envelope.idempotencyKey(), null);
                if (attempt < maxRetries && backoffMillis > 0)
                    Thread.sleep(backoffMillis * (attempt + 1L));
            }
        }
        record(env, last, envelope, true);
        return last;
    }

    /** Normalizes and routes one inbound message from a registered channel. */
    public synchronized DeliveryReceipt ingest(Env env, MessageEnvelope envelope) throws Exception {
        Neutralization.assertInboundAllowed(env, "message.inbound");
        if (envelope == null || !envelope.isInbound())
            throw new IllegalArgumentException("inbound envelope is required");
        MessageChannel channel = channels.get(envelope.channel());
        if (channel == null)
            throw new IllegalArgumentException("unknown message channel: " + envelope.channel());
        return ingestInternal(env, envelope);
    }

    /**
     * Records and routes a normalized inbound envelope from an internal
     * (non-registry) source such as an IIoT protocol adapter. Keeps the same
     * neutralization, idempotency, router and audit guarantees as {@link #ingest}.
     */
    public synchronized DeliveryReceipt ingestInternal(Env env, MessageEnvelope envelope)
            throws Exception {
        Neutralization.assertInboundAllowed(env, "message.inbound");
        if (envelope == null || !envelope.isInbound())
            throw new IllegalArgumentException("inbound envelope is required");
        DeliveryReceipt existing = findInboundReceipt(envelope.idempotencyKey());
        if (existing != null) return existing;
        for (InboundRouter router : routers) router.route(env, envelope);
        DeliveryReceipt receipt = new DeliveryReceipt(envelope.id(), envelope.channel(),
                DeliveryReceipt.Status.RECEIVED, "", envelope.idempotencyKey(), null);
        record(env, receipt, envelope, false);
        return receipt;
    }

    /** Polls a channel and ingests the returned envelopes. */
    public synchronized List<DeliveryReceipt> receive(Env env, String channelId, int limit)
            throws Exception {
        Neutralization.assertInboundAllowed(env, "message.inbound");
        MessageChannel channel = channels.get(channelId);
        if (channel == null) throw new IllegalArgumentException("unknown message channel: " + channelId);
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("invalid receive limit");
        List<DeliveryReceipt> out = new ArrayList<>();
        for (MessageEnvelope envelope : channel.receive(env, limit)) out.add(ingest(env, envelope));
        return List.copyOf(out);
    }

    private void validateOutbound(MessageEnvelope envelope) {
        if (envelope == null || !envelope.isOutbound())
            throw new IllegalArgumentException("outbound envelope is required");
    }

    private static MessageEnvelope withChannel(MessageEnvelope e, String channel) {
        if (channel.equals(e.channel())) return e;
        return new MessageEnvelope(e.id(), e.direction(), channel, e.recipients(), e.sender(),
                e.subject(), e.body(), e.metadata(), e.idempotencyKey(), e.correlationId());
    }

    /** Inbound keys are global across channels so one logical message is routed once. */
    private DeliveryReceipt findInboundReceipt(String key) {
        for (int i = receipts.size() - 1; i >= 0; i--) {
            DeliveryReceipt r = receipts.get(i);
            if (r.status() == DeliveryReceipt.Status.RECEIVED && key.equals(r.idempotencyKey()))
                return r;
        }
        return null;
    }

    private DeliveryReceipt findReceipt(String channel, String key) {
        for (int i = receipts.size() - 1; i >= 0; i--) {
            DeliveryReceipt r = receipts.get(i);
            if (channel.equals(r.channel()) && key.equals(r.idempotencyKey())) return r;
        }
        return null;
    }

    private void record(Env env, DeliveryReceipt receipt, MessageEnvelope envelope,
                        boolean outbound) throws Exception {
        receipts.add(receipt);
        if (receipts.size() > MAX_RECEIPTS) receipts.remove(0);
        if (env != null && env.reg.model(IrDefs.IR_MESSAGE_DELIVERY) != null) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("envelope_id", envelope.id());
            vals.put("channel", receipt.channel());
            vals.put("direction", outbound ? "outbound" : "inbound");
            vals.put("status", receipt.status().name().toLowerCase(java.util.Locale.ROOT));
            vals.put("detail", receipt.detail());
            vals.put("idempotency_key", receipt.idempotencyKey());
            vals.put("correlation_id", envelope.correlationId());
            vals.put("timestamp", receipt.timestamp().toString());
            env.sudo().create(IrDefs.IR_MESSAGE_DELIVERY, vals);
        }
    }
}
