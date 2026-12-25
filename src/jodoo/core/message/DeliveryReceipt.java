package jodoo.core.message;

import java.time.Instant;
import java.util.Map;

/** Per-channel delivery or inbound receipt with a bounded status vocabulary. */
public record DeliveryReceipt(
        String envelopeId,
        String channel,
        Status status,
        String detail,
        String idempotencyKey,
        Instant timestamp) {

    public enum Status { QUEUED, SENT, DELIVERED, FAILED, RECEIVED }

    public DeliveryReceipt {
        if (envelopeId == null || channel == null || status == null)
            throw new IllegalArgumentException("receipt id, channel and status are required");
        timestamp = timestamp == null ? Instant.now() : timestamp;
        detail = detail == null ? "" : detail.replaceAll("[\\r\\n]", " ");
    }

    public Map<String, Object> toMap() {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("envelope_id", envelopeId);
        out.put("channel", channel);
        out.put("status", status.name());
        out.put("detail", detail);
        out.put("idempotency_key", idempotencyKey);
        out.put("timestamp", timestamp.toString());
        return out;
    }
}
