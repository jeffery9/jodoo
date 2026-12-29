package jodoo.addons.ai.models;

import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Interaction Surface delivery paths, HTTP {@code Idempotency-Key} handling and
 * explicit delivery status reporting for Agent Handoff Pages per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-DELIV-001, JAH-DELIV-002,
 * JAH-GEN-002, JAH-CHAN-002). Every route authenticates the caller from either
 * the existing jodoo session cookie or a channel-agnostic Page Session
 * presented through the session header or the host cookie, resolves the
 * recipient from the verified interaction environment and rejects recipient
 * override attempts, never returns page tokens, Page Session secrets or
 * exchange codes in descriptors, and maps denials to generic RFC 9457 Problem
 * Details with secret-free audit.
 */
public final class HandoffSurfaceDelivery {
    public static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    public static final String RESPONSE_SCHEMA = "jodoo.handoff_page.surface.v1";
    public static final String ROUTE_PREFIX = "/web/ai/handoff/surface/";
    public static final String DELIVER_ROUTE = ROUTE_PREFIX + "<int:page_id>/deliver";
    public static final String REDEEM_ROUTE = ROUTE_PREFIX + "<int:page_id>/redeem";
    public static final String EMBED_ROUTE = ROUTE_PREFIX + "<int:page_id>/embed";
    public static final String STATUS_ROUTE = ROUTE_PREFIX + "<int:page_id>/delivery-status";
    public static final String EMBED_PATH = ROUTE_PREFIX + "%d/embed";

    private static final List<String> FORBIDDEN_OVERRIDE_ARGS = List.of(
            "recipient", "operator_user_id", "operator_identity_id", "subject",
            "target_subject", "identity_id", "email", "openid", "user_id");
    private static final int MAX_KEY_LENGTH = 256;
    private static final String GENERIC = "handoff page is not available";
    private static final String KEY_REQUIRED = "Idempotency-Key is required";
    private static final String HTML = "text/html; charset=utf-8";

    private static final class PayloadTooLarge extends RuntimeException {}
    private static final class BadRequest extends RuntimeException {
        BadRequest(String detail) { super(detail); }
    }

    /** Authenticated Interaction Surface caller: jodoo session or bound Page Session. */
    private record SurfaceAuth(int actorUid, String sessionChannel) {}

    private HandoffSurfaceDelivery() {}

    /** Delivers a published page descriptor to the authenticated bound operator. */
    public static HandoffPageRuntime.Response deliver(Env env, AddonController.Request req) {
        String path = HandoffPageRuntime.uri(req);
        if (!"POST".equalsIgnoreCase(req.httpMethod()))
            return HandoffPageRuntime.methodNotAllowed(path, "POST");
        Instant now = Instant.now();
        int pageId = HandoffPageRuntime.pageId(req);
        if (env == null) return HandoffPageRuntime.internal(path);
        try {
            Map<String, Object> body = parseBody(req);
            Env root = env.sudo();
            Map<String, Object> page = loadOrNull(root, pageId);
            if (page == null) return HandoffPageRuntime.notFound(path);
            SurfaceAuth auth = authenticate(root, req, pageId, page, "deliver", true, now);
            if (auth == null) return HandoffPageRuntime.notFound(path);
            int actorUid = auth.actorUid();
            if (overrideArg(body) != null) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        "recipient override rejected", now);
                return HandoffPageRuntime.notFound(path);
            }
            String key;
            try {
                key = idempotencyKey(req, body);
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        KEY_REQUIRED, now);
                return HandoffPageRuntime.badRequest(path, KEY_REQUIRED);
            }
            int operatorUid = HandoffPageRuntime.intOf(page.get("operator_user_id"));
            int identityId = HandoffPageRuntime.intOf(page.get("operator_identity_id"));
            try {
                HandoffPageService.validateOperator(root, operatorUid, identityId);
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        "operator binding is unavailable", now);
                return HandoffPageRuntime.notFound(path);
            }
            String channel = HandoffPageService.blankToNull(
                    HandoffPageRuntime.str(body.get("channel")));
            if (channel == null) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        "delivery channel is required", now);
                return HandoffPageRuntime.badRequest(path, "delivery channel is required");
            }
            if (auth.sessionChannel() != null && !auth.sessionChannel().equals(channel)) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        "delivery channel mismatch", now);
                return HandoffPageRuntime.notFound(path);
            }
            List<String> modes;
            try {
                modes = HandoffAgentService.modesArg(body, true);
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, actorUid, "deliver",
                        "unsupported delivery modes", now);
                return HandoffPageRuntime.badRequest(path, "unsupported delivery modes");
            }
            Env operator = env.withUser(operatorUid);
            Map<String, Object> descriptor;
            try {
                descriptor = HandoffDeliveryService.deliverToBoundOperator(operator, pageId,
                        channel, modes, key, now);
            } catch (IllegalArgumentException e) {
                if (GENERIC.equals(e.getMessage())) return HandoffPageRuntime.notFound(path);
                return HandoffPageRuntime.badRequest(path,
                        HandoffPageRuntime.safeDetail(e.getMessage(), "delivery failed"));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("schema_version", RESPONSE_SCHEMA);
            out.put("handoff_page", descriptor);
            out.put("delivery_status", "delivered");
            return HandoffPageRuntime.json(200, out);
        } catch (HandoffPageSessionService.CsrfException e) {
            return HandoffPageRuntime.forbidden(path);
        } catch (PayloadTooLarge e) {
            return HandoffPageRuntime.payloadTooLarge(path);
        } catch (BadRequest e) {
            HandoffPageService.denied(env.sudo(), pageId, req.sessionUid(), "deliver",
                    e.getMessage(), now);
            return HandoffPageRuntime.badRequest(path, e.getMessage());
        } catch (Exception e) {
            return HandoffPageRuntime.internal(path);
        }
    }

    /** Redeems a delivery reference for the authenticated bound operator. */
    public static HandoffPageRuntime.Response redeem(Env env, AddonController.Request req) {
        String path = HandoffPageRuntime.uri(req);
        if (!"POST".equalsIgnoreCase(req.httpMethod()))
            return HandoffPageRuntime.methodNotAllowed(path, "POST");
        Instant now = Instant.now();
        int pageId = HandoffPageRuntime.pageId(req);
        if (env == null) return HandoffPageRuntime.internal(path);
        try {
            Map<String, Object> body = parseBody(req);
            Env root = env.sudo();
            Map<String, Object> page = loadOrNull(root, pageId);
            if (page == null) return HandoffPageRuntime.notFound(path);
            SurfaceAuth auth = authenticate(root, req, pageId, page, "delivery.redeem",
                    true, now);
            if (auth == null) return HandoffPageRuntime.notFound(path);
            int actorUid = auth.actorUid();
            if (overrideArg(body) != null) {
                HandoffPageService.denied(root, pageId, actorUid, "delivery.redeem",
                        "recipient override rejected", now);
                return HandoffPageRuntime.notFound(path);
            }
            int operatorUid = HandoffPageRuntime.intOf(page.get("operator_user_id"));
            int identityId = HandoffPageRuntime.intOf(page.get("operator_identity_id"));
            try {
                HandoffPageService.validateOperator(root, operatorUid, identityId);
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, actorUid, "delivery.redeem",
                        "operator binding is unavailable", now);
                return HandoffPageRuntime.notFound(path);
            }
            String ref = HandoffPageService.blankToNull(
                    HandoffPageRuntime.str(body.get("delivery_ref")));
            String mode = HandoffPageService.blankToNull(
                    HandoffPageRuntime.str(body.get("mode")));
            String channel = HandoffPageService.blankToNull(
                    HandoffPageRuntime.str(body.get("channel")));
            if (ref == null || ref.length() > MAX_KEY_LENGTH || mode == null || channel == null) {
                HandoffPageService.denied(root, pageId, actorUid, "delivery.redeem",
                        "delivery reference is required", now);
                return HandoffPageRuntime.badRequest(path, "delivery reference is required");
            }
            if (auth.sessionChannel() != null && !auth.sessionChannel().equals(channel)) {
                HandoffPageService.denied(root, pageId, actorUid, "delivery.redeem",
                        "delivery channel mismatch", now);
                return HandoffPageRuntime.notFound(path);
            }
            Env operator = env.withUser(operatorUid);
            HandoffDeliveryService.Redemption redemption;
            try {
                redemption = HandoffDeliveryService.redeemDelivery(operator, pageId, ref, mode,
                        channel, now);
            } catch (IllegalArgumentException e) {
                if (GENERIC.equals(e.getMessage())) return HandoffPageRuntime.notFound(path);
                return HandoffPageRuntime.badRequest(path,
                        HandoffPageRuntime.safeDetail(e.getMessage(), "redemption failed"));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("schema_version", RESPONSE_SCHEMA);
            out.put("page_id", redemption.pageId());
            out.put("version", redemption.version());
            out.put("mode", redemption.mode());
            if ("url".equals(redemption.mode())) {
                out.put("page_link", redemption.pageLink());
                out.put("token_expires_at", redemption.tokenExpiresAt().toString());
            } else {
                out.put("exchange_code", redemption.exchangeCode());
                out.put("embed_url", String.format(EMBED_PATH, pageId));
            }
            return HandoffPageRuntime.json(200, out);
        } catch (HandoffPageSessionService.CsrfException e) {
            return HandoffPageRuntime.forbidden(path);
        } catch (PayloadTooLarge e) {
            return HandoffPageRuntime.payloadTooLarge(path);
        } catch (BadRequest e) {
            return HandoffPageRuntime.badRequest(path, e.getMessage());
        } catch (Exception e) {
            return HandoffPageRuntime.internal(path);
        }
    }

    /**
     * Embedded Interaction Surface rendering: exchanges a one-time code for a
     * Page Session and serves the isolated runtime shell with a fresh page
     * token base path in the boot data.
     */
    public static HandoffPageRuntime.Response embed(Env env, AddonController.Request req) {
        String path = HandoffPageRuntime.uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod()))
            return HandoffPageRuntime.methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = HandoffPageRuntime.pageId(req);
        if (env == null) return HandoffPageRuntime.internal(path);
        try {
            Env root = env.sudo();
            Map<String, Object> page = loadOrNull(root, pageId);
            if (page == null) return HandoffPageRuntime.notFound(path);
            String code = req.query() == null ? null : req.query().get("code");
            if (code != null) code = code.trim();
            int operatorUid = HandoffPageRuntime.intOf(page.get("operator_user_id"));
            int identityId = HandoffPageRuntime.intOf(page.get("operator_identity_id"));
            if (code == null || code.isEmpty() || code.length() > MAX_KEY_LENGTH) {
                HandoffPageService.denied(root, pageId, 0, "page.embed",
                        "exchange code is required", now);
                return HandoffPageRuntime.notFound(path);
            }
            if (identityId <= 0) {
                HandoffPageService.denied(root, pageId, 0, "page.embed",
                        "page session is required", now);
                return HandoffPageRuntime.notFound(path);
            }
            try {
                HandoffPageService.validateOperator(root, operatorUid, identityId);
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, 0, "page.embed",
                        "operator binding is unavailable", now);
                return HandoffPageRuntime.notFound(path);
            }
            Env operator = env.withUser(operatorUid);
            HandoffPageSessionService.SessionGrant grant;
            String token;
            try {
                grant = HandoffPageSessionService.redeemExchange(operator, pageId, code, now);
                token = HandoffDeliveryService.rotatePageToken(operator, pageId, now);
            } catch (Exception e) {
                HandoffPageService.denied(root, pageId, 0, "page.embed",
                        "exchange redemption denied", now);
                return HandoffPageRuntime.notFound(path);
            }
            Map<String, Object> current = HandoffPageService.loadPage(root, pageId);
            String basePath = "/web/ai/handoff/" + pageId + "/" + token;
            String html = HandoffPageRuntime.shellHtml(pageId, current, grant, basePath);
            return new HandoffPageRuntime.Response(200, HTML, html,
                    HandoffPageRuntime.headers(HandoffPageRuntime.HOST_CSP));
        } catch (Exception e) {
            return HandoffPageRuntime.internal(path);
        }
    }

    /** Reports the explicit delivery status to the bound operator or Creator session. */
    public static HandoffPageRuntime.Response status(Env env, AddonController.Request req) {
        String path = HandoffPageRuntime.uri(req);
        if (!"GET".equalsIgnoreCase(req.httpMethod()))
            return HandoffPageRuntime.methodNotAllowed(path, "GET");
        Instant now = Instant.now();
        int pageId = HandoffPageRuntime.pageId(req);
        if (env == null) return HandoffPageRuntime.internal(path);
        try {
            Env root = env.sudo();
            Map<String, Object> page = loadOrNull(root, pageId);
            if (page == null) return HandoffPageRuntime.notFound(path);
            int uid = req.sessionUid();
            int operatorUid = HandoffPageRuntime.intOf(page.get("operator_user_id"));
            int creatorUid = HandoffPageRuntime.intOf(page.get("creator_uid"));
            if (uid > 0) {
                if (uid != operatorUid && uid != creatorUid) {
                    HandoffPageService.denied(root, pageId, uid, "delivery.status",
                            "operator mismatch", now);
                    return HandoffPageRuntime.notFound(path);
                }
            } else {
                SurfaceAuth auth = authenticate(root, req, pageId, page, "delivery.status",
                        false, now);
                if (auth == null) return HandoffPageRuntime.notFound(path);
            }
            try {
                HandoffPageService.validateOperator(root, operatorUid,
                        HandoffPageRuntime.intOf(page.get("operator_identity_id")));
            } catch (IllegalArgumentException e) {
                HandoffPageService.denied(root, pageId, uid, "delivery.status",
                        "operator binding is unavailable", now);
                return HandoffPageRuntime.notFound(path);
            }
            return HandoffPageRuntime.json(200,
                    HandoffDeliveryService.deliveryStatus(root, pageId, now));
        } catch (HandoffPageSessionService.CsrfException e) {
            return HandoffPageRuntime.forbidden(path);
        } catch (Exception e) {
            return HandoffPageRuntime.internal(path);
        }
    }

    /**
     * Authenticates an Interaction Surface caller from the existing jodoo
     * session cookie or from a channel-agnostic Page Session presented through
     * the session header or the host cookie. Returns {@code null} after
     * auditing a denial; CSRF failures propagate so the route returns 403.
     */
    private static SurfaceAuth authenticate(Env root, AddonController.Request req, int pageId,
                                            Map<String, Object> page, String operation,
                                            boolean stateChanging, Instant now) {
        int operatorUid = HandoffPageRuntime.intOf(page.get("operator_user_id"));
        int actorUid = req.sessionUid();
        if (actorUid > 0) {
            if (actorUid == operatorUid) return new SurfaceAuth(actorUid, null);
            HandoffPageService.denied(root, pageId, actorUid, operation,
                    "operator mismatch", now);
            return null;
        }
        String incoming = HandoffPageRuntime.sessionToken(req);
        if (incoming == null || incoming.isBlank()) {
            HandoffPageService.denied(root, pageId, actorUid, operation,
                    "page session is required", now);
            return null;
        }
        Map<String, Object> validated;
        try {
            validated = HandoffPageSessionService.validateSession(root, pageId, incoming,
                    req.header(HandoffPageRuntime.CSRF_HEADER), stateChanging,
                    req.header("Origin"), HandoffPageRuntime.expectedOrigin(req),
                    req.header("Sec-Fetch-Site"), now);
        } catch (HandoffPageSessionService.CsrfException e) {
            throw e;
        } catch (Exception e) {
            HandoffPageService.denied(root, pageId, actorUid, operation,
                    "page session denied", now);
            return null;
        }
        if (HandoffPageRuntime.intOf(validated.get("operator_user_id")) != operatorUid) {
            HandoffPageService.denied(root, pageId, actorUid, operation,
                    "operator mismatch", now);
            return null;
        }
        return new SurfaceAuth(operatorUid, HandoffPageRuntime.str(validated.get("channel")));
    }

    private static String idempotencyKey(AddonController.Request req, Map<String, Object> body) {
        String header = req.header(IDEMPOTENCY_HEADER);
        if (header != null) header = header.trim();
        if (header != null && header.isEmpty()) header = null;
        String bodyKey = HandoffPageService.blankToNull(
                HandoffPageRuntime.str(body.get("idempotency_key")));
        if (header != null && bodyKey != null && !header.equals(bodyKey))
            throw new IllegalArgumentException(KEY_REQUIRED);
        String key = header != null ? header : bodyKey;
        if (key == null || key.length() > MAX_KEY_LENGTH || hasControl(key))
            throw new IllegalArgumentException(KEY_REQUIRED);
        return key;
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }

    private static String overrideArg(Map<String, Object> body) {
        for (String key : FORBIDDEN_OVERRIDE_ARGS)
            if (body.containsKey(key) && body.get(key) != null) return key;
        return null;
    }

    private static Map<String, Object> parseBody(AddonController.Request req) {
        String raw = req.rawBody();
        if (raw == null || raw.isBlank()) return Map.of();
        if (raw.getBytes(StandardCharsets.UTF_8).length > HandoffPageRuntime.MAX_API_BODY_BYTES)
            throw new PayloadTooLarge();
        Object parsed;
        try {
            parsed = Json.parse(raw);
        } catch (RuntimeException e) {
            throw new BadRequest("request payload is not valid JSON");
        }
        if (!(parsed instanceof Map<?, ?>))
            throw new BadRequest("request payload must be a JSON object");
        return Json.object(raw);
    }

    private static Map<String, Object> loadOrNull(Env root, int pageId) {
        try {
            return HandoffPageService.loadPage(root, pageId);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
