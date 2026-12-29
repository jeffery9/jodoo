package jodoo.addons.ai.models;

import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * System-mediated Handoff Page delivery and Page Link access per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-DELIV-001/002, JAH-LINK-001/002).
 * Delivery descriptors are schema-validated and never carry a page token,
 * Page Session secret or exchange code; delivery references and page tokens
 * are opaque, hash-only, short-lived and single-use, bound to the page,
 * operator, verified identity and channel.
 */
public final class HandoffDeliveryService {
    public static final Duration DELIVERY_TTL = Duration.ofMinutes(30);
    public static final Duration TOKEN_TTL = Duration.ofMinutes(30);
    public static final List<String> MODES = List.of("embed", "url");
    public static final String PAGE_LINK_PATH = "/handoff/page/";

    /** Recipient resolved by a channel adapter from the verified interaction environment. */
    public record Recipient(int operatorUserId, int identityId, String channel) {}

    /** Result of redeeming a delivery reference for the bound operator. */
    public record Redemption(int pageId, int version, String mode, String pageToken,
                             String pageLink, String exchangeCode, Instant tokenExpiresAt) {}

    private HandoffDeliveryService() {}

    /**
     * Resolves the recipient from the page's bound operator and verified identity
     * (never from an agent-supplied recipient), validates the channel and modes,
     * records an idempotent delivery attempt and returns the descriptor.
     */
    public static Map<String, Object> deliverToBoundOperator(Env env, int pageId, String channel,
                                                             List<String> modes,
                                                             String idempotencyKey, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        Env root = env.sudo();
        Recipient recipient;
        try {
            Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
            int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
            int identityId = HandoffPageService.intOf(page.get("operator_identity_id"));
            if (identityId > 0) {
                if (root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null
                        || !root.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, identityId))
                    throw generic();
                Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                        List.of(identityId), List.of("channel")).get(0);
                String identityChannel = HandoffPageService.str(identity.get("channel"));
                if (channel != null && !channel.isBlank()
                        && !channel.trim().equals(identityChannel))
                    throw generic();
                recipient = new Recipient(operatorUid, identityId, identityChannel);
            } else {
                recipient = new Recipient(operatorUid, 0, channel);
            }
        } catch (Exception e) {
            auditDenied(env, pageId, env.uid, "deliver", safeReason(e), ts);
            throw generic();
        }
        return deliver(env, pageId, recipient, modes, idempotencyKey, ts);
    }

    /**
     * Reports the explicit delivery status to the Creator without secrets:
     * {@code delivered}, {@code pending}, {@code undelivered}, {@code denied} or
     * {@code expired} (JAH-DELIV-002).
     */
    public static Map<String, Object> deliveryStatus(Env env, int pageId, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        String state = HandoffPageService.str(page.get("state"));
        String stored = HandoffPageService.str(page.get("delivery_status"));
        List<Map<String, Object>> deliveries = root.searchRead(AiHandoffDefs.DELIVERY,
                Query.of().domain(List.of(List.of("page_id", "=", pageId)))
                        .order("id desc").limit(1),
                List.of("state", "channel", "modes", "expires_at", "version"));
        Map<String, Object> latestDelivery = deliveries.isEmpty() ? null : deliveries.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page_id", pageId);
        out.put("state", state);
        out.put("version", HandoffPageService.intOf(page.get("version")));
        out.put("delivery_status",
                computeDeliveryStatus(root, pageId, page, state, stored, latestDelivery, ts));
        out.put("delivered_version",
                HandoffPageService.intOf(page.get("delivered_version")));
        out.put("delivered_at", page.get("delivered_at"));
        if (latestDelivery != null) {
            out.put("channel", latestDelivery.get("channel"));
            out.put("modes", parseModes(HandoffPageService.str(latestDelivery.get("modes"))));
            out.put("expires_at", latestDelivery.get("expires_at"));
        } else {
            out.put("expires_at", page.get("expires_at"));
        }
        return out;
    }

    private static String computeDeliveryStatus(Env root, int pageId, Map<String, Object> page,
                                                String state, String stored,
                                                Map<String, Object> latestDelivery,
                                                Instant ts) throws Exception {
        if ("expired".equals(state)) return "expired";
        Instant pageExpiry = HandoffPageSessionService.parseInstant(
                HandoffPageService.str(page.get("expires_at")));
        if ("published".equals(state) && pageExpiry != null && !pageExpiry.isAfter(ts))
            return "expired";
        if ("undelivered".equals(stored)) return "undelivered";
        if ("denied".equals(stored)) return "denied";
        if ("expired".equals(stored)) return "expired";
        if ("delivered".equals(stored)) {
            if (latestDelivery != null) {
                String deliveryState = HandoffPageService.str(latestDelivery.get("state"));
                Instant deliveryExpiry = HandoffPageSessionService.parseInstant(
                        HandoffPageService.str(latestDelivery.get("expires_at")));
                if ("expired".equals(deliveryState)
                        || ("active".equals(deliveryState) && deliveryExpiry != null
                                && !deliveryExpiry.isAfter(ts)))
                    return "expired";
            }
            return "delivered";
        }
        String latest = latestDeliveryEvent(root, pageId);
        return latest == null ? "pending" : latest;
    }

    private static String latestDeliveryEvent(Env root, int pageId) throws Exception {
        if (root.reg.model(AiHandoffDefs.AUDIT) == null) return null;
        List<Integer> ids = root.search(AiHandoffDefs.AUDIT,
                Query.of().domain(List.of(List.of("page_id", "=", pageId)))
                        .order("id desc").limit(200));
        if (ids.isEmpty()) return null;
        List<Map<String, Object>> rows = root.read(AiHandoffDefs.AUDIT, ids,
                List.of("id", "event_type", "outcome", "data_json"));
        rows.sort((a, b) -> Integer.compare(HandoffPageService.intOf(b.get("id")),
                HandoffPageService.intOf(a.get("id"))));
        for (Map<String, Object> row : rows) {
            String type = HandoffPageService.str(row.get("event_type"));
            String outcome = HandoffPageService.str(row.get("outcome"));
            if ("delivered".equals(type) && "success".equals(outcome)) return "delivered";
            if ("delivery.undelivered".equals(type)) return "undelivered";
            if ("access.denied".equals(type) && "denied".equals(outcome)
                    && "deliver".equals(auditOperation(row))) return "denied";
        }
        return null;
    }

    private static String auditOperation(Map<String, Object> row) {
        try {
            Map<String, Object> data = Json.object(
                    HandoffPageService.str(row.get("data_json")));
            return HandoffPageService.str(data.get("operation"));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Explicit delivery operation: rejects any recipient that does not resolve
     * to the bound operator and returns no descriptor on failure.
     */
    public static Map<String, Object> deliver(Env env, int pageId, Recipient recipient,
                                              List<String> modes, String idempotencyKey,
                                              Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> doDeliver(env, pageId, recipient, modes,
                    idempotencyKey, ts));
        } catch (Exception e) {
            auditDenied(env, pageId, env.uid, "deliver", safeReason(e), ts);
            throw generic();
        }
    }

    private static Map<String, Object> doDeliver(Env env, int pageId, Recipient recipient,
                                                 List<String> modes, String idempotencyKey,
                                                 Instant ts) throws Exception {
        Env root = env.sudo();
        root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        if (!"published".equals(HandoffPageService.str(page.get("state"))))
            throw denied("page is not published");
        int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
        int identityId = HandoffPageService.intOf(page.get("operator_identity_id"));
        HandoffPageService.validateOperator(root, operatorUid, identityId);
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > 256)
            throw denied("idempotency key is required");
        List<String> effectiveModes = normalizeModes(modes);
        if (recipient == null) throw denied("recipient is required");
        if (recipient.operatorUserId() != operatorUid)
            throw denied("recipient does not match the bound operator");
        if (recipient.identityId() != identityId)
            throw denied("recipient does not match the bound identity");
        String channel = HandoffPageService.blankToNull(recipient.channel());
        if (channel == null) throw denied("recipient channel is required");
        jodoo.core.meta.HandoffChannelSpec channelSpec = HandoffChannels.spec(root, channel);
        if (channelSpec == null) throw denied("channel is not registered");
        HandoffChannels.requireCapability(channelSpec, "recipient_resolution");
        HandoffChannels.requireCapability(channelSpec, "delivery");
        HandoffChannels.requireModes(channelSpec, effectiveModes);
        if (identityId > 0) {
            HandoffPageSessionService.validateIdentity(root, pageId, page, channel, identityId,
                    env.uid, ts);
            HandoffPageService.auditIdentityVerified(root, pageId, env.uid, "deliver", channel,
                    Map.of(), ts);
        }
        Instant pageExpiry = HandoffPageSessionService.parseInstant(
                HandoffPageService.str(page.get("expires_at")));
        if (pageExpiry != null && !pageExpiry.isAfter(ts))
            throw denied("page is expired");
        Instant max = ts.plus(DELIVERY_TTL);
        Instant expires = pageExpiry == null || max.isBefore(pageExpiry) ? max : pageExpiry;
        String keyHash = HandoffSecrets.hash(idempotencyKey.trim());
        List<Integer> existing = root.search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId),
                        List.of("idempotency_key_hash", "=", keyHash)));
        String deliveryRef = HandoffSecrets.token(32);
        String modesJson = Json.stringify(effectiveModes);
        int version = HandoffPageService.intOf(page.get("version"));
        int deliveryId;
        if (!existing.isEmpty()) {
            deliveryId = existing.get(0);
            root.lockRows(AiHandoffDefs.DELIVERY, List.of(deliveryId));
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("delivery_ref_hash", HandoffSecrets.hash(deliveryRef));
            upd.put("state", "active");
            upd.put("consumed_at", null);
            upd.put("channel", channel);
            upd.put("modes", modesJson);
            upd.put("version", version);
            upd.put("expires_at", expires.toString());
            root.write(AiHandoffDefs.DELIVERY, List.of(deliveryId), upd);
        } else {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("page_id", pageId);
            vals.put("operator_user_id", operatorUid);
            vals.put("operator_identity_id", identityId > 0 ? identityId : null);
            vals.put("channel", channel);
            vals.put("modes", modesJson);
            vals.put("delivery_ref_hash", HandoffSecrets.hash(deliveryRef));
            vals.put("idempotency_key_hash", keyHash);
            vals.put("state", "active");
            vals.put("version", version);
            vals.put("expires_at", expires.toString());
            vals.put("consumed_at", null);
            vals.put("created_at", ts.toString());
            deliveryId = root.create(AiHandoffDefs.DELIVERY, vals);
        }
        revokeOtherDeliveries(root, pageId, deliveryId, ts);
        Map<String, Object> pageUpd = new LinkedHashMap<>();
        pageUpd.put("delivery_ref_hash", HandoffSecrets.hash(deliveryRef));
        pageUpd.put("delivery_status", "delivered");
        pageUpd.put("delivered_at", ts.toString());
        pageUpd.put("delivered_version", version);
        pageUpd.put("updated_at", ts.toString());
        root.write(AiHandoffDefs.PAGE, List.of(pageId), pageUpd);
        Map<String, Object> descriptor = new LinkedHashMap<>();
        descriptor.put("page_id", pageId);
        descriptor.put("version", version);
        descriptor.put("delivery_ref", deliveryRef);
        descriptor.put("modes", effectiveModes);
        descriptor.put("expires_at", expires.toString());
        descriptor.put("channel", channel);
        HandoffJsonSchema.validateDescriptor(descriptor);
        Map<String, Object> recipientInfo = new LinkedHashMap<>();
        recipientInfo.put("operator_user_id", operatorUid);
        recipientInfo.put("identity_id", identityId);
        recipientInfo.put("channel", channel);
        if (identityId > 0) {
            Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("subject", "display_name")).get(0);
            if (identity.get("subject") != null)
                recipientInfo.put("subject", identity.get("subject"));
            if (identity.get("display_name") != null)
                recipientInfo.put("display_name", identity.get("display_name"));
        }
        HandoffChannels.deliver(root, channelSpec, descriptor, recipientInfo);
        HandoffPageService.appendAudit(root, pageId, version, "delivered", "success", env.uid,
                operatorUid, channel, effectiveModes.get(0), null,
                HandoffPageService.auditExtra(page,
                        Map.of("delivery_id", deliveryId, "modes", effectiveModes)), ts);
        HandoffResultOutboxService.pauseOwningExecution(root, page, pageId, ts);
        return descriptor;
    }

    /**
     * Redeems a one-time delivery reference as the bound operator: consumes the
     * reference, rotates the hashed page token and returns either a Page Link
     * for URL mode or a one-time exchange code for embed mode.
     */
    public static Redemption redeemDelivery(Env env, int pageId, String deliveryRef, String mode,
                                            String channel, Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        Redemption out;
        try {
            out = env.inTransaction(() -> {
                Env root = env.sudo();
                root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                if (!"published".equals(HandoffPageService.str(page.get("state"))))
                    throw denied("page is not published");
                int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
                if (env.uid != operatorUid) throw denied("operator mismatch");
                int identityId = HandoffPageService.intOf(page.get("operator_identity_id"));
                HandoffPageService.validateOperator(root, operatorUid, identityId);
                if (deliveryRef == null || deliveryRef.isBlank())
                    throw denied("delivery reference is required");
                List<Integer> ids = root.search(AiHandoffDefs.DELIVERY,
                        List.of(List.of("delivery_ref_hash", "=",
                                HandoffSecrets.hash(deliveryRef))));
                if (ids.size() != 1) throw denied("delivery reference is not active");
                int deliveryId = ids.get(0);
                root.lockRows(AiHandoffDefs.DELIVERY, List.of(deliveryId));
                Map<String, Object> delivery = root.read(AiHandoffDefs.DELIVERY,
                        List.of(deliveryId), List.of("page_id", "operator_user_id",
                                "operator_identity_id", "channel", "modes", "state",
                                "expires_at")).get(0);
                if (HandoffPageService.intOf(delivery.get("page_id")) != pageId)
                    throw denied("delivery reference does not match the page");
                if (!"active".equals(HandoffPageService.str(delivery.get("state"))))
                    throw denied("delivery reference is not active");
                Instant expires = HandoffPageSessionService.parseInstant(
                        HandoffPageService.str(delivery.get("expires_at")));
                if (expires == null || !expires.isAfter(ts)) {
                    root.write(AiHandoffDefs.DELIVERY, List.of(deliveryId),
                            Map.of("state", "expired"));
                    return null;
                }
                String deliveryChannel = HandoffPageService.str(delivery.get("channel"));
                if (channel == null || channel.isBlank()
                        || !channel.trim().equals(deliveryChannel))
                    throw denied("channel mismatch");
                jodoo.core.meta.HandoffChannelSpec channelSpec =
                        HandoffChannels.spec(root, deliveryChannel);
                if (channelSpec == null) throw denied("channel is not registered");
                HandoffChannels.requireCapability(channelSpec, "delivery_redemption");
                if (identityId > 0)
                    HandoffPageSessionService.validateIdentity(root, pageId, page,
                            deliveryChannel, identityId, env.uid, ts);
                List<String> modes = parseModes(HandoffPageService.str(delivery.get("modes")));
                String requested = mode == null ? null : mode.trim();
                if (requested == null || !modes.contains(requested)
                        || !HandoffChannels.supportsModes(channelSpec, List.of(requested)))
                    throw denied("delivery mode is not permitted");
                if ("embed".equals(requested) && identityId <= 0)
                    throw denied("embed mode requires a verified external identity");
                String token = HandoffSecrets.token(32);
                Instant tokenExpires = tokenExpiry(root, page, ts);
                Map<String, Object> pageUpd = new LinkedHashMap<>();
                pageUpd.put("token_hash", HandoffSecrets.hash(token));
                pageUpd.put("token_expires_at", tokenExpires.toString());
                pageUpd.put("delivery_ref_hash", null);
                pageUpd.put("updated_at", ts.toString());
                root.write(AiHandoffDefs.PAGE, List.of(pageId), pageUpd);
                Map<String, Object> deliveryUpd = new LinkedHashMap<>();
                deliveryUpd.put("state", "consumed");
                deliveryUpd.put("consumed_at", ts.toString());
                root.write(AiHandoffDefs.DELIVERY, List.of(deliveryId), deliveryUpd);
                String link = null;
                String exchange = null;
                if ("url".equals(requested))
                    link = PAGE_LINK_PATH + pageId + "?token=" + token;
                else
                    exchange = HandoffPageSessionService.createExchange(root, env.uid, pageId,
                            page, deliveryChannel, identityId, ts);
                int version = HandoffPageService.intOf(page.get("version"));
                HandoffPageService.appendAudit(root, pageId, version, "delivery.redeemed",
                        "success", env.uid, operatorUid, deliveryChannel, requested, null,
                        Map.of("delivery_id", deliveryId, "mode", requested), ts);
                return new Redemption(pageId, version, requested, token, link, exchange,
                        tokenExpires);
            });
        } catch (Exception e) {
            auditDenied(env, pageId, env.uid, "delivery.redeem", safeReason(e), ts);
            throw generic();
        }
        if (out == null) {
            auditDenied(env, pageId, env.uid, "delivery.redeem", "delivery reference expired",
                    ts);
            throw generic();
        }
        return out;
    }

    /**
     * Opens a page through a Page Link: both a valid hashed page token and an
     * authenticated human session whose identity resolves to the bound operator
     * are required; the link alone never authenticates and a forwarded link is
     * denied and audited.
     */
    public static Map<String, Object> openPage(Env env, int pageId, String pageToken,
                                               int sessionOperatorUid, int sessionIdentityId,
                                               Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                String state = HandoffPageService.str(page.get("state"));
                if (!"published".equals(state) && !"completed".equals(state))
                    throw denied("page is not available");
                int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
                int identityId = HandoffPageService.intOf(page.get("operator_identity_id"));
                HandoffPageService.validateOperator(root, operatorUid, identityId);
                if (sessionOperatorUid <= 0 || sessionOperatorUid != operatorUid)
                    throw denied("operator mismatch");
                if (identityId > 0 && sessionIdentityId != identityId)
                    throw denied("identity mismatch");
                if (identityId <= 0 && sessionIdentityId > 0)
                    throw denied("identity mismatch");
                if (pageToken == null || pageToken.isBlank())
                    throw denied("page token is required");
                String storedHash = HandoffPageService.str(page.get("token_hash"));
                if (!HandoffSecrets.matches(pageToken, storedHash))
                    throw denied("page token is invalid");
                Instant tokenExpires = HandoffPageSessionService.parseInstant(
                        HandoffPageService.str(page.get("token_expires_at")));
                if (tokenExpires == null || !tokenExpires.isAfter(ts))
                    throw denied("page token is expired");
                Map<String, Object> resolved = HandoffPageService.resolveVersion(root, page,
                        pageId);
                int version = HandoffPageService.intOf(resolved.get("version"));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("page_id", pageId);
                out.put("name", page.get("name"));
                out.put("state", state);
                out.put("version", version);
                out.put("document", resolved.get("document"));
                out.put("document_format", resolved.get("document_format"));
                out.put("content_hash", resolved.get("content_hash"));
                out.put("operator_user_id", operatorUid);
                out.put("operator_identity_id", page.get("operator_identity_id"));
                out.put("checkpoint_kind", page.get("checkpoint_kind"));
                out.put("target_model", page.get("target_model"));
                out.put("target_res_id", HandoffPageService.intOf(page.get("target_res_id")));
                out.put("completed_at", page.get("completed_at"));
                out.put("result_decision", page.get("result_decision"));
                out.put("result", parseJsonOrNull(HandoffPageService.str(
                        page.get("result_json"))));
                HandoffPageService.appendAudit(root, pageId, version, "page.opened", "success",
                        sessionOperatorUid, operatorUid, null, null, null,
                        Map.of("version", version), ts);
                return out;
            });
        } catch (Exception e) {
            auditDenied(env, pageId, sessionOperatorUid > 0 ? sessionOperatorUid : env.uid,
                    "page_link.open", safeReason(e), ts);
            throw generic();
        }
    }

    /** Rotates the hashed page token for the bound operator or a system caller. */
    public static String rotatePageToken(Env env, int pageId, Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                String state = HandoffPageService.str(page.get("state"));
                if (!"published".equals(state) && !"completed".equals(state))
                    throw denied("page is not available");
                int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
                if (env.uid != Env.SUPERUSER_ID && env.uid != operatorUid)
                    throw denied("operator mismatch");
                HandoffPageService.validateOperator(root, operatorUid,
                        HandoffPageService.intOf(page.get("operator_identity_id")));
                String token = HandoffSecrets.token(32);
                Instant tokenExpires = tokenExpiry(root, page, ts);
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("token_hash", HandoffSecrets.hash(token));
                upd.put("token_expires_at", tokenExpires.toString());
                upd.put("updated_at", ts.toString());
                root.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "token.rotated",
                        "success", env.uid, operatorUid, null, null, null, Map.of(), ts);
                return token;
            });
        } catch (Exception e) {
            auditDenied(env, pageId, env.uid, "token.rotate", safeReason(e), ts);
            throw generic();
        }
    }

    /** Revokes the hashed page token for the bound operator or a system caller. */
    public static void revokePageToken(Env env, int pageId, Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            env.inTransaction(() -> {
                Env root = env.sudo();
                root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
                if (env.uid != Env.SUPERUSER_ID && env.uid != operatorUid)
                    throw denied("operator mismatch");
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("token_hash", null);
                upd.put("token_expires_at", null);
                upd.put("updated_at", ts.toString());
                root.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "token.revoked",
                        "success", env.uid, operatorUid, null, null, null, Map.of(), ts);
                return null;
            });
        } catch (Exception e) {
            auditDenied(env, pageId, env.uid, "token.revoke", safeReason(e), ts);
            throw generic();
        }
    }

    /** Invalidates active delivery references when a page is completed, revoked or expired. */
    static int revokeDeliveriesForPage(Env env, int pageId, Instant now) {
        try {
            if (env.reg.model(AiHandoffDefs.DELIVERY) == null) return 0;
            Env root = env.sudo();
            List<Integer> ids = root.search(AiHandoffDefs.DELIVERY,
                    List.of(List.of("page_id", "=", pageId),
                            List.of("state", "=", "active")));
            if (ids.isEmpty()) return 0;
            root.write(AiHandoffDefs.DELIVERY, ids, Map.of("state", "revoked"));
            return ids.size();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static void revokeOtherDeliveries(Env root, int pageId, int keepId, Instant now)
            throws Exception {
        List<Integer> active = root.search(AiHandoffDefs.DELIVERY,
                List.of(List.of("page_id", "=", pageId),
                        List.of("state", "=", "active")));
        List<Integer> others = new ArrayList<>();
        for (int id : active)
            if (id != keepId) others.add(id);
        if (!others.isEmpty())
            root.write(AiHandoffDefs.DELIVERY, others, Map.of("state", "revoked"));
    }

    private static Instant tokenExpiry(Env root, Map<String, Object> page, Instant now) {
        Instant max = now.plus(TOKEN_TTL);
        if ("published".equals(HandoffPageService.str(page.get("state")))) {
            Instant pageExpiry = HandoffPageSessionService.parseInstant(
                    HandoffPageService.str(page.get("expires_at")));
            if (pageExpiry != null && pageExpiry.isBefore(max)) return pageExpiry;
        }
        return max;
    }

    private static List<String> normalizeModes(List<String> modes) {
        if (modes == null || modes.isEmpty())
            throw denied("delivery modes are required");
        List<String> out = new ArrayList<>();
        for (String raw : modes) {
            String mode = raw == null ? null : raw.trim();
            if (mode == null || !MODES.contains(mode))
                throw denied("unsupported delivery mode");
            if (out.contains(mode))
                throw denied("duplicate delivery mode");
            out.add(mode);
        }
        return List.copyOf(out);
    }

    static List<String> parseModes(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            Object parsed = Json.parse(raw);
            if (!(parsed instanceof List<?> list)) return List.of();
            List<String> out = new ArrayList<>();
            for (Object item : list)
                if (item instanceof String s && MODES.contains(s)) out.add(s);
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static Object parseJsonOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Json.parse(raw);
        } catch (RuntimeException e) {
            return raw;
        }
    }

    private static void auditDenied(Env env, int pageId, int actorUid, String operation,
                                    String reason, Instant now) {
        try {
            Env root = env.sudo();
            if (pageId <= 0 || root.reg.model(AiHandoffDefs.PAGE) == null
                    || !root.recordExists(AiHandoffDefs.PAGE, pageId)) return;
            Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
            HandoffPageService.appendAudit(root, pageId,
                    HandoffPageService.intOf(page.get("version")), "access.denied", "denied",
                    actorUid, HandoffPageService.intOf(page.get("operator_user_id")), null,
                    null, reason, Map.of("operation", operation), now);
            HandoffPageService.auditIdentityRejection(root, pageId, actorUid, operation, null,
                    reason, now);
        } catch (Exception ignored) {
            // Denied auditing must not mask the original failure.
        }
    }

    private static String safeReason(Exception e) {
        if (e instanceof HandoffPageSessionService.IdentityRejectedException rejected)
            return rejected.reason();
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) return "delivery denied";
        return msg.length() > 200 ? msg.substring(0, 200) : msg;
    }

    private static IllegalArgumentException denied(String reason) {
        return new IllegalArgumentException(reason);
    }

    private static IllegalArgumentException generic() {
        return new IllegalArgumentException("handoff page is not available");
    }
}
