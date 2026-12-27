package jodoo.addons.mail.models;

import jodoo.core.integration.Neutralization;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent inbound message state machine for the {@code mail} addon.
 *
 * <p>Every inbound envelope is recorded once per idempotency key as
 * {@code received}, marked {@code verified}, then routed through
 * {@link MailInboundRouter} inside a transaction. Accepted routes store
 * {@code routed} with their model/record; rejected or failing routes store
 * {@code dead_letter} with a bounded reason and no partial business writes.
 * Replay reuses the stored envelope with a bounded retry count and exposes only
 * safe metadata in dead-letter listings.</p>
 */
public final class InboundMessageService {
    public static final int MAX_REPLAYS = 3;
    public static final int MAX_REASON_LENGTH = 200;
    public static final int MAX_SERIALIZED_LENGTH = 32 * 1024;

    private InboundMessageService() {}

    /** Persists and routes one inbound envelope, returning its stable row id. */
    public static int process(Env env, MessageEnvelope envelope, MailInboundRouter router)
            throws Exception {
        Neutralization.assertInboundAllowed(env, "mail.inbound");
        if (env == null) throw new IllegalArgumentException("env is required");
        if (envelope == null || !envelope.isInbound())
            throw new IllegalArgumentException("inbound envelope is required");
        if (router == null) throw new IllegalArgumentException("inbound router is required");
        if (env.reg.model(MailDefs.INBOUND) == null)
            throw new IllegalStateException("mail.inbound.message model is not installed");

        List<Integer> existing = env.search(MailDefs.INBOUND, Query.of()
                .domain(List.of(List.of("idempotency_key", "=", envelope.idempotencyKey())))
                .limit(1));
        if (!existing.isEmpty()) return existing.get(0);

        String recipients = serialize(envelope.recipients(), "[]");
        String metadata = serialize(envelope.metadata(), "{}");
        if (recipients.length() > MAX_SERIALIZED_LENGTH || metadata.length() > MAX_SERIALIZED_LENGTH)
            throw new IllegalArgumentException("inbound envelope metadata is too large");

        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("envelope_id", envelope.id());
        vals.put("idempotency_key", envelope.idempotencyKey());
        vals.put("channel", envelope.channel());
        vals.put("sender", envelope.sender());
        vals.put("recipients", recipients);
        vals.put("subject", envelope.subject());
        vals.put("body", envelope.body());
        vals.put("metadata", metadata);
        if (envelope.correlationId() != null) vals.put("correlation_id", envelope.correlationId());
        if (env.reg.model(MailDefs.INBOUND).fields.containsKey("owner_id"))
            vals.put("owner_id", env.uid);
        vals.put("state", "received");
        vals.put("retry_count", 0);
        int rowId = env.create(MailDefs.INBOUND, vals);
        env.write(MailDefs.INBOUND, List.of(rowId), Map.of("state", "verified"));
        route(env, rowId, envelope, router);
        return rowId;
    }

    /** Router adapter for the R33 {@link MessageService} inbound chain. */
    public static MessageService.InboundRouter asRouter(MailInboundRouter router) {
        if (router == null) throw new IllegalArgumentException("inbound router is required");
        return (env, envelope) -> { process(env, envelope, router); };
    }

    /** Replays a dead-letter row with its stored envelope; returns true when routed. */
    public static boolean replay(Env env, int rowId, MailInboundRouter router) throws Exception {
        Neutralization.assertInboundAllowed(env, "mail.inbound");
        if (env == null) throw new IllegalArgumentException("env is required");
        if (router == null) throw new IllegalArgumentException("inbound router is required");
        if (env.reg.model(MailDefs.INBOUND) == null)
            throw new IllegalStateException("mail.inbound.message model is not installed");
        Map<String, Object> row = row(env, rowId);
        if (!"dead_letter".equals(str(row.get("state"))))
            throw new IllegalStateException("only dead-letter inbound messages can be replayed");
        int retries = row.get("retry_count") instanceof Number n ? n.intValue() : 0;
        if (retries >= MAX_REPLAYS)
            throw new IllegalStateException("inbound message replay limit reached");
        MessageEnvelope envelope = envelopeOf(row);
        env.write(MailDefs.INBOUND, List.of(rowId), Map.of("retry_count", retries + 1));
        return route(env, rowId, envelope, router);
    }

    /** Safe dead-letter listing: envelope id, channel, sender, reason and retry count only. */
    public static List<Map<String, Object>> deadLetters(Env env) throws Exception {
        if (env.reg.model(MailDefs.INBOUND) == null) return List.of();
        List<Integer> ids = env.search(MailDefs.INBOUND, Query.of()
                .domain(List.of(List.of("state", "=", "dead_letter"))));
        Collections.sort(ids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> safe = new LinkedHashMap<>();
            safe.put("id", id);
            for (String field : List.of("envelope_id", "channel", "sender", "reason", "retry_count"))
                safe.put(field, env.read(MailDefs.INBOUND, id, field));
            out.add(safe);
        }
        return List.copyOf(out);
    }

    private static boolean route(Env env, int rowId, MessageEnvelope envelope,
                                 MailInboundRouter router) throws Exception {
        MailInboundRouter.Route result;
        try {
            result = env.inTransaction(() -> router.route(env, envelope));
        } catch (Exception e) {
            env.write(MailDefs.INBOUND, List.of(rowId),
                    Map.of("state", "dead_letter", "reason", safeReason(e)));
            return false;
        }
        if (result != null && result.accepted()) {
            Map<String, Object> patch = new LinkedHashMap<>();
            patch.put("state", "routed");
            if (result.model() != null) patch.put("route_model", result.model());
            if (result.resId() > 0) patch.put("route_res_id", result.resId());
            patch.put("reason", null);
            env.write(MailDefs.INBOUND, List.of(rowId), patch);
            return true;
        }
        env.write(MailDefs.INBOUND, List.of(rowId),
                Map.of("state", "dead_letter", "reason", "rejected"));
        return false;
    }

    private static MessageEnvelope envelopeOf(Map<String, Object> row) {
        String body = str(row.get("body"));
        if (body == null || body.isBlank()) body = "(empty)";
        return new MessageEnvelope(
                str(row.get("envelope_id")),
                MessageEnvelope.Direction.INBOUND,
                str(row.get("channel")),
                parseStrings(row.get("recipients")),
                str(row.get("sender")),
                str(row.get("subject")),
                body,
                parseMap(row.get("metadata")),
                str(row.get("idempotency_key")),
                str(row.get("correlation_id")));
    }

    private static Map<String, Object> row(Env env, int id) throws Exception {
        List<Map<String, Object>> rows = env.searchRead(MailDefs.INBOUND,
                Query.of().domain(List.of(List.of("id", "=", id))).limit(1), List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown inbound message: #" + id);
        return rows.get(0);
    }

    private static String serialize(Object value, String fallback) {
        Object safe = value == null ? (fallback.equals("[]") ? List.of() : Map.of()) : value;
        try {
            String json = Json.stringify(safe);
            return json == null ? fallback : json;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("inbound envelope data is not serializable");
        }
    }

    private static List<String> parseStrings(Object raw) {
        if (raw == null) return List.of();
        try {
            if (!(Json.parse(String.valueOf(raw)) instanceof List<?> list)) return List.of();
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item == null) continue;
                if (out.size() >= MessageEnvelope.MAX_RECIPIENTS) break;
                out.add(String.valueOf(item));
            }
            return List.copyOf(out);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static Map<String, Object> parseMap(Object raw) {
        if (raw == null) return Map.of();
        try {
            if (!(Json.parse(String.valueOf(raw)) instanceof Map<?, ?> parsed)) return Map.of();
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : parsed.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static String safeReason(Exception e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) message = e.getClass().getSimpleName();
        StringBuilder clean = new StringBuilder(Math.min(message.length(), MAX_REASON_LENGTH));
        for (int i = 0; i < message.length() && clean.length() < MAX_REASON_LENGTH; i++) {
            char c = message.charAt(i);
            clean.append(c < 32 ? ' ' : c);
        }
        return clean.toString().trim();
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
