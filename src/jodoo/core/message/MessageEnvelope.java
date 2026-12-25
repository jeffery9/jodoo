package jodoo.core.message;

import java.util.List;
import java.util.Map;

/**
 * R33 channel-neutral message envelope for both outbound notifications and
 * inbound external messages. All text and metadata are untrusted data: no
 * dynamic evaluation, template compilation or class loading occurs here.
 */
public record MessageEnvelope(
        String id,
        Direction direction,
        String channel,
        List<String> recipients,
        String sender,
        String subject,
        String body,
        Map<String, Object> metadata,
        String idempotencyKey,
        String correlationId) {

    public enum Direction { OUTBOUND, INBOUND }

    public static final int MAX_BODY_BYTES = 64 * 1024;
    public static final int MAX_RECIPIENTS = 64;

    public MessageEnvelope {
        if (direction == null) throw new IllegalArgumentException("message direction is required");
        if (channel == null || channel.isBlank())
            throw new IllegalArgumentException("message channel is required");
        if (id == null || id.isBlank()) throw new IllegalArgumentException("message id is required");
        if (body == null || body.isBlank()) throw new IllegalArgumentException("message body is required");
        if (body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BODY_BYTES)
            throw new IllegalArgumentException("message body exceeds size limit");
        if (subject != null && subject.length() > 1024)
            throw new IllegalArgumentException("message subject exceeds size limit");
        if (recipients != null) {
            java.util.List<String> safe = new java.util.ArrayList<>();
            for (String r : recipients) {
                if (r == null || r.isBlank() || r.length() > 512)
                    throw new IllegalArgumentException("invalid message recipient");
                safe.add(r);
            }
            recipients = List.copyOf(safe);
        } else recipients = List.of();
        if (direction == Direction.OUTBOUND
                && (recipients.isEmpty() || recipients.size() > MAX_RECIPIENTS))
            throw new IllegalArgumentException(
                    "outbound envelope requires 1.." + MAX_RECIPIENTS + " recipients");
        Map<String, Object> safeMetadata = new java.util.LinkedHashMap<>();
        if (metadata != null) {
            for (Map.Entry<String, Object> e : metadata.entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank() || e.getKey().length() > 256
                        || e.getValue() == null)
                    throw new IllegalArgumentException("invalid message metadata");
                safeMetadata.put(e.getKey(), e.getValue());
            }
        }
        metadata = Map.copyOf(safeMetadata);
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 512)
            throw new IllegalArgumentException("idempotency key is required");
    }

    public static MessageEnvelope outbound(String id, String channel, List<String> recipients,
                                           String subject, String body, String idempotencyKey) {
        return new MessageEnvelope(id, Direction.OUTBOUND, channel, recipients, null,
                subject, body, Map.of(), idempotencyKey, null);
    }

    public static MessageEnvelope inbound(String id, String channel, String sender,
                                          String subject, String body, String idempotencyKey) {
        return new MessageEnvelope(id, Direction.INBOUND, channel, List.of(), sender,
                subject, body, Map.of(), idempotencyKey, null);
    }

    public boolean isOutbound() { return direction == Direction.OUTBOUND; }
    public boolean isInbound() { return direction == Direction.INBOUND; }
}
