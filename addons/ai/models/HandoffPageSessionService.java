package jodoo.addons.ai.models;

import jodoo.core.orm.Env;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Channel identity exchange codes, Page Sessions and CSRF validation per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-CHAN-002, JAH-LINK-001/002).
 * Exchange codes are opaque, hash-only, single-use and short-lived; Page
 * Session and CSRF tokens are stored only as hashes, bound to the page,
 * operator principal and channel identity, expire with the page and an idle
 * timeout, and are rotatable and revocable.
 */
public final class HandoffPageSessionService {
    public static final Duration MAX_EXCHANGE_TTL = Duration.ofSeconds(120);
    public static final Duration SESSION_TTL = Duration.ofHours(1);
    public static final Duration IDLE_TIMEOUT = Duration.ofMinutes(15);

    public record SessionGrant(int sessionId, int pageId, String channel,
                               String sessionToken, String csrfToken,
                               Instant expiresAt, Instant idleExpiresAt) {}

    /** Raised when a state-changing call fails CSRF, Origin or Fetch Metadata validation. */
    public static final class CsrfException extends IllegalArgumentException {
        public CsrfException() { super("request verification failed"); }
    }

    /**
     * Carries the non-secret identity rejection reason out of a rolled-back
     * transaction so the caller can audit it after the rollback.
     */
    static final class IdentityRejectedException extends IllegalArgumentException {
        private final String reason;

        IdentityRejectedException(String reason) {
            super("handoff page is not available");
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }

    private static void recordDenied(Env env, int pageId, String operation, String reason,
                                     Exception e, Instant ts) {
        Env root = env.sudo();
        HandoffPageService.denied(root, pageId, env.uid, operation, reason, ts);
        if (e instanceof IdentityRejectedException rejected)
            HandoffPageService.auditIdentityRejection(root, pageId, env.uid, operation, null,
                    rejected.reason(), ts);
    }

    private HandoffPageSessionService() {}

    /** Issues a short-lived single-use exchange code bound to a verified external identity. */
    public static String issueExchange(Env env, int pageId, String channel, int identityId,
                                       Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = publishedPage(root, pageId, env.uid,
                        "exchange.issue", ts);
                return createExchange(root, env.uid, pageId, page, channel, identityId, ts);
            });
        } catch (Exception e) {
            recordDenied(env, pageId, "exchange.issue", "exchange issuance denied", e, ts);
            throw generic();
        }
    }

    /** Redeems a one-time exchange code atomically and creates a Page Session. */
    public static SessionGrant redeemExchange(Env env, int pageId, String code, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        SessionGrant grant;
        try {
            grant = env.inTransaction(() -> {
                Env root = env.sudo();
                root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> page = publishedPage(root, pageId, env.uid,
                        "exchange.redeem", ts);
                if (code == null || code.isBlank()) throw generic();
                String hash = HandoffSecrets.hash(code);
                List<Integer> ids = root.search(AiHandoffDefs.EXCHANGE,
                        List.of(List.of("code_hash", "=", hash)));
                if (ids.size() != 1) throw generic();
                int exchangeId = ids.get(0);
                root.lockRows(AiHandoffDefs.EXCHANGE, List.of(exchangeId));
                Map<String, Object> exchange = root.read(AiHandoffDefs.EXCHANGE,
                        List.of(exchangeId), List.of("page_id", "operator_user_id",
                                "operator_identity_id", "channel", "state", "expires_at",
                                "consumed_at")).get(0);
                if (HandoffPageService.intOf(exchange.get("page_id")) != pageId)
                    throw generic();
                if (!"active".equals(HandoffPageService.str(exchange.get("state")))
                        || exchange.get("consumed_at") != null)
                    throw generic();
                Instant expires = parseInstant(HandoffPageService.str(exchange.get("expires_at")));
                if (expires == null || !expires.isAfter(ts)) {
                    root.write(AiHandoffDefs.EXCHANGE, List.of(exchangeId),
                            Map.of("state", "expired"));
                    return null;
                }
                int identityId = HandoffPageService.intOf(exchange.get("operator_identity_id"));
                String channel = HandoffPageService.str(exchange.get("channel"));
                validateIdentity(root, pageId, page, channel, identityId, env.uid, ts);
                root.write(AiHandoffDefs.EXCHANGE, List.of(exchangeId),
                        Map.of("state", "consumed", "consumed_at", ts.toString()));
                SessionGrant created = createSessionRow(root, pageId, page, channel, identityId,
                        ts, 0);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "exchange.redeemed",
                        "success", env.uid, HandoffPageService.intOf(page.get("operator_user_id")),
                        channel, null, null, Map.of(), ts);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "session.created",
                        "success", env.uid, HandoffPageService.intOf(page.get("operator_user_id")),
                        channel, null, null, Map.of("session_id", created.sessionId()), ts);
                return created;
            });
        } catch (Exception e) {
            recordDenied(env, pageId, "exchange.redeem", "exchange redemption denied", e, ts);
            throw generic();
        }
        if (grant == null) {
            HandoffPageService.denied(env.sudo(), pageId, env.uid, "exchange.redeem",
                    "exchange redemption denied", ts);
            throw generic();
        }
        return grant;
    }

    /** Creates a browser Page Session for an internal bound operator (channel "web", no external identity). */
    public static SessionGrant createBrowserSession(Env env, int pageId, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = publishedPage(root, pageId, env.uid,
                        "session.create", ts);
                if (HandoffPageService.intOf(page.get("operator_identity_id")) > 0)
                    throw generic();
                SessionGrant grant = createSessionRow(root, pageId, page, "web", 0, ts, 0);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "session.created",
                        "success", env.uid, HandoffPageService.intOf(page.get("operator_user_id")),
                        "web", null, null, Map.of("session_id", grant.sessionId()), ts);
                return grant;
            });
        } catch (Exception e) {
            recordDenied(env, pageId, "session.create", "session creation denied", e, ts);
            throw generic();
        }
    }

    /** Creates a Page Session for a channel adapter that verified the external identity. */
    public static SessionGrant createSession(Env env, int pageId, String channel, int identityId,
                                             Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = publishedPage(root, pageId, env.uid,
                        "session.create", ts);
                validateIdentity(root, pageId, page, channel, identityId, env.uid, ts);
                SessionGrant grant = createSessionRow(root, pageId, page, channel, identityId,
                        ts, 0);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "session.created",
                        "success", env.uid, HandoffPageService.intOf(page.get("operator_user_id")),
                        channel, null, null, Map.of("session_id", grant.sessionId()), ts);
                return grant;
            });
        } catch (Exception e) {
            recordDenied(env, pageId, "session.create", "session creation denied", e, ts);
            throw generic();
        }
    }

    /**
     * Validates a Page Session and, for state-changing calls, the synchronizer
     * CSRF token together with the Origin and Sec-Fetch-Site checks. Completed
     * pages admit read-only validation for the receipt and deny state changes.
     */
    public static Map<String, Object> validateSession(Env env, int pageId, String sessionToken,
                                                      String csrfToken, boolean stateChanging,
                                                      String origin, String expectedOrigin,
                                                      String secFetchSite, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        Map<String, Object> out;
        try {
            out = env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                String state = HandoffPageService.str(page.get("state"));
                if (stateChanging) {
                    if (!"published".equals(state)) throw generic();
                } else if (!"published".equals(state) && !"completed".equals(state)) {
                    throw generic();
                }
                try {
                    HandoffPageService.validateOperator(root, HandoffPageService.intOf(
                            page.get("operator_user_id")), HandoffPageService.intOf(
                            page.get("operator_identity_id")));
                } catch (IllegalArgumentException e) {
                    throw new IdentityRejectedException(e.getMessage());
                }
                if (sessionToken == null || sessionToken.isBlank()) throw generic();
                List<Integer> ids = root.search(AiHandoffDefs.SESSION,
                        List.of(List.of("session_hash", "=", HandoffSecrets.hash(sessionToken)),
                                List.of("page_id", "=", pageId)));
                if (ids.size() != 1) throw generic();
                int sessionId = ids.get(0);
                root.lockRows(AiHandoffDefs.SESSION, List.of(sessionId));
                Map<String, Object> session = root.read(AiHandoffDefs.SESSION, List.of(sessionId),
                        List.of("page_id", "operator_user_id", "operator_identity_id", "channel",
                                "csrf_hash", "state", "expires_at", "idle_expires_at"))
                        .get(0);
                if (!"active".equals(HandoffPageService.str(session.get("state"))))
                    throw generic();
                Instant expires = parseInstant(HandoffPageService.str(session.get("expires_at")));
                Instant idle = parseInstant(
                        HandoffPageService.str(session.get("idle_expires_at")));
                if (expires == null || idle == null || !expires.isAfter(ts)
                        || !idle.isAfter(ts)) {
                    root.write(AiHandoffDefs.SESSION, List.of(sessionId),
                            Map.of("state", "expired"));
                    return null;
                }
                if (HandoffPageService.intOf(session.get("operator_user_id"))
                        != HandoffPageService.intOf(page.get("operator_user_id")))
                    throw generic();
                int identityId = HandoffPageService.intOf(page.get("operator_identity_id"));
                if (identityId > 0 && HandoffPageService.intOf(
                        session.get("operator_identity_id")) != identityId)
                    throw generic();
                String channel = HandoffPageService.str(session.get("channel"));
                if (identityId > 0)
                    validateIdentity(root, pageId, page, channel, identityId, env.uid, ts);
                if (stateChanging) {
                    if (csrfToken == null || csrfToken.isBlank()
                            || !HandoffSecrets.matches(csrfToken,
                                    HandoffPageService.str(session.get("csrf_hash"))))
                        throw new CsrfException();
                    if (origin == null || origin.isBlank() || expectedOrigin == null
                            || expectedOrigin.isBlank() || !origin.equalsIgnoreCase(expectedOrigin))
                        throw new CsrfException();
                    if (secFetchSite == null || secFetchSite.isBlank()
                            || !"same-origin".equalsIgnoreCase(secFetchSite))
                        throw new CsrfException();
                }
                Instant nextIdle = ts.plus(IDLE_TIMEOUT);
                if (nextIdle.isAfter(expires)) nextIdle = expires;
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("last_seen_at", ts.toString());
                upd.put("idle_expires_at", nextIdle.toString());
                root.write(AiHandoffDefs.SESSION, List.of(sessionId), upd);
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("session_id", sessionId);
                result.put("page_id", pageId);
                result.put("operator_user_id", HandoffPageService.intOf(
                        page.get("operator_user_id")));
                result.put("operator_identity_id", page.get("operator_identity_id"));
                result.put("channel", channel);
                result.put("expires_at", expires.toString());
                result.put("idle_expires_at", nextIdle.toString());
                result.put("state", state);
                return result;
            });
        } catch (CsrfException e) {
            HandoffPageService.denied(env.sudo(), pageId, env.uid, "session.validate",
                    "request verification failed", ts);
            throw e;
        } catch (Exception e) {
            recordDenied(env, pageId, "session.validate", "session validation denied", e, ts);
            throw generic();
        }
        if (out == null) {
            HandoffPageService.denied(env.sudo(), pageId, env.uid, "session.validate",
                    "session validation denied", ts);
            throw generic();
        }
        return out;
    }

    /** Rotates a valid Page Session, revoking the previous token and issuing a new CSRF token. */
    public static SessionGrant rotateSession(Env env, int pageId, String sessionToken,
                                             String csrfToken, String origin,
                                             String expectedOrigin, String secFetchSite,
                                             Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        validateSession(env, pageId, sessionToken, csrfToken, true, origin, expectedOrigin,
                secFetchSite, ts);
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = publishedPage(root, pageId, env.uid,
                        "session.rotate", ts);
                List<Integer> ids = root.search(AiHandoffDefs.SESSION,
                        List.of(List.of("session_hash", "=", HandoffSecrets.hash(sessionToken)),
                                List.of("page_id", "=", pageId)));
                if (ids.size() != 1) throw generic();
                int oldId = ids.get(0);
                root.lockRows(AiHandoffDefs.SESSION, List.of(oldId));
                Map<String, Object> old = root.read(AiHandoffDefs.SESSION, List.of(oldId),
                        List.of("channel", "operator_identity_id", "state")).get(0);
                if (!"active".equals(HandoffPageService.str(old.get("state")))) throw generic();
                String channel = HandoffPageService.str(old.get("channel"));
                int identityId = HandoffPageService.intOf(old.get("operator_identity_id"));
                SessionGrant grant = createSessionRow(root, pageId, page, channel, identityId,
                        ts, oldId);
                root.write(AiHandoffDefs.SESSION, List.of(oldId), Map.of(
                        "state", "revoked", "revoked_at", ts.toString(),
                        "revoke_reason", "rotated"));
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "session.rotated",
                        "success", env.uid, HandoffPageService.intOf(page.get("operator_user_id")),
                        channel, null, null, Map.of("session_id", grant.sessionId()), ts);
                return grant;
            });
        } catch (Exception e) {
            recordDenied(env, pageId, "session.rotate", "session rotation denied", e, ts);
            throw generic();
        }
    }

    /** Revokes one Page Session as the bound operator or an authorized system caller. */
    public static boolean revokeSession(Env env, int pageId, int sessionId, String reason,
                                        Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                Env root = env.sudo();
                Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
                int operatorUid = HandoffPageService.intOf(page.get("operator_user_id"));
                if (env.uid != Env.SUPERUSER_ID && env.uid != operatorUid)
                    throw generic();
                root.lockRows(AiHandoffDefs.SESSION, List.of(sessionId));
                Map<String, Object> session = root.read(AiHandoffDefs.SESSION, List.of(sessionId),
                        List.of("page_id", "state")).get(0);
                if (HandoffPageService.intOf(session.get("page_id")) != pageId)
                    throw generic();
                if (!"active".equals(HandoffPageService.str(session.get("state"))))
                    return false;
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("state", "revoked");
                upd.put("revoked_at", ts.toString());
                upd.put("revoke_reason", reason);
                root.write(AiHandoffDefs.SESSION, List.of(sessionId), upd);
                HandoffPageService.appendAudit(root, pageId,
                        HandoffPageService.intOf(page.get("version")), "session.revoked",
                        "success", env.uid, operatorUid, null, null, reason,
                        Map.of("session_id", sessionId), ts);
                return true;
            });
        } catch (Exception e) {
            HandoffPageService.denied(env.sudo(), pageId, env.uid, "session.revoke",
                    "session revocation denied", ts);
            throw generic();
        }
    }

    /**
     * Invalidates every active Page Session of a page on revocation or expiry.
     * Completion keeps sessions for read-only receipt access while denying
     * state-changing calls by page state.
     */
    static int revokeSessionsForPage(Env env, int pageId, String reason, Instant now) {
        try {
            if (env.reg.model(AiHandoffDefs.SESSION) == null) return 0;
            Env root = env.sudo();
            List<Integer> ids = root.search(AiHandoffDefs.SESSION,
                    List.of(List.of("page_id", "=", pageId),
                            List.of("state", "=", "active")));
            if (ids.isEmpty()) return 0;
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("state", "revoked");
            upd.put("revoked_at", now.toString());
            upd.put("revoke_reason", reason);
            root.write(AiHandoffDefs.SESSION, ids, upd);
            return ids.size();
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** Invalidates outstanding one-time exchange codes when a page is completed or withdrawn. */
    static int revokeExchangesForPage(Env env, int pageId, Instant now) {
        try {
            if (env.reg.model(AiHandoffDefs.EXCHANGE) == null) return 0;
            Env root = env.sudo();
            List<Integer> ids = root.search(AiHandoffDefs.EXCHANGE,
                    List.of(List.of("page_id", "=", pageId),
                            List.of("state", "=", "active")));
            if (ids.isEmpty()) return 0;
            root.write(AiHandoffDefs.EXCHANGE, ids, Map.of("state", "revoked"));
            return ids.size();
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static Map<String, Object> publishedPage(Env root, int pageId, int actorUid,
                                                     String operation, Instant now) {
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        if (!"published".equals(HandoffPageService.str(page.get("state")))) throw generic();
        try {
            HandoffPageService.validateOperator(root, HandoffPageService.intOf(
                    page.get("operator_user_id")), HandoffPageService.intOf(
                    page.get("operator_identity_id")));
        } catch (IllegalArgumentException e) {
            throw new IdentityRejectedException(e.getMessage());
        }
        return page;
    }

    static String createExchange(Env root, int actorUid, int pageId,
                                 Map<String, Object> page, String channel,
                                 int identityId, Instant now) throws Exception {
        String ch = channel == null || channel.isBlank() ? null : channel.trim();
        if (ch == null) throw generic();
        validateIdentity(root, pageId, page, ch, identityId, actorUid, now);
        Instant expiry = pageExpiry(page);
        if (expiry != null && !expiry.isAfter(now)) throw generic();
        Instant max = now.plus(MAX_EXCHANGE_TTL);
        Instant codeExpiry = expiry == null || max.isBefore(expiry) ? max : expiry;
        String code = HandoffSecrets.token(32);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("page_id", pageId);
        vals.put("operator_user_id", HandoffPageService.intOf(page.get("operator_user_id")));
        vals.put("operator_identity_id", identityId);
        vals.put("channel", ch);
        vals.put("code_hash", HandoffSecrets.hash(code));
        vals.put("state", "active");
        vals.put("expires_at", codeExpiry.toString());
        vals.put("created_at", now.toString());
        root.create(AiHandoffDefs.EXCHANGE, vals);
        HandoffPageService.appendAudit(root, pageId,
                HandoffPageService.intOf(page.get("version")), "exchange.issued", "success",
                actorUid, HandoffPageService.intOf(page.get("operator_user_id")), ch, null,
                null, Map.of(), now);
        return code;
    }

    private static SessionGrant createSessionRow(Env root, int pageId, Map<String, Object> page,
                                                 String channel, int identityId, Instant now,
                                                 int rotatedFrom) throws Exception {
        Instant expiry = pageExpiry(page);
        if (expiry != null && !expiry.isAfter(now)) throw generic();
        Instant max = now.plus(SESSION_TTL);
        Instant expires = expiry == null || max.isBefore(expiry) ? max : expiry;
        Instant idle = now.plus(IDLE_TIMEOUT);
        if (idle.isAfter(expires)) idle = expires;
        String sessionToken = HandoffSecrets.token(32);
        String csrfToken = HandoffSecrets.token(32);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("page_id", pageId);
        vals.put("operator_user_id", HandoffPageService.intOf(page.get("operator_user_id")));
        vals.put("operator_identity_id", identityId > 0 ? identityId : null);
        vals.put("channel", channel);
        vals.put("session_hash", HandoffSecrets.hash(sessionToken));
        vals.put("csrf_hash", HandoffSecrets.hash(csrfToken));
        vals.put("state", "active");
        vals.put("expires_at", expires.toString());
        vals.put("idle_expires_at", idle.toString());
        vals.put("last_seen_at", now.toString());
        vals.put("created_at", now.toString());
        vals.put("rotated_from_id", rotatedFrom);
        int sessionId = root.create(AiHandoffDefs.SESSION, vals);
        return new SessionGrant(sessionId, pageId, channel, sessionToken, csrfToken,
                expires, idle);
    }

    static void validateIdentity(Env root, int pageId, Map<String, Object> page, String channel,
                                 int identityId, int actorUid, Instant now) {
        if (channel == null || channel.isBlank() || identityId <= 0)
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity is unavailable");
        if (HandoffPageService.intOf(page.get("operator_identity_id")) != identityId)
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity does not match the page");
        if (root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null
                || !root.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, identityId))
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity is missing or unverified");
        Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                List.of(identityId), List.of("channel", "active", "verified_at",
                        "operator_user_id")).get(0);
        if (!channel.equals(HandoffPageService.str(identity.get("channel"))))
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity does not match the channel");
        if (Boolean.FALSE.equals(identity.get("active")))
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity is inactive or revoked");
        Object verified = identity.get("verified_at");
        if (verified == null || String.valueOf(verified).isBlank())
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity is not verified");
        if (HandoffPageService.intOf(identity.get("operator_user_id"))
                != HandoffPageService.intOf(page.get("operator_user_id")))
            throw identityRejected(root, pageId, channel, identityId, actorUid, now,
                    "bound external identity does not map to the bound operator");
    }

    private static IllegalArgumentException identityRejected(Env root, int pageId, String channel,
                                                             int identityId, int actorUid,
                                                             Instant now, String reason) {
        return new IdentityRejectedException(reason);
    }

    private static Instant pageExpiry(Map<String, Object> page) {
        return parseInstant(HandoffPageService.str(page.get("expires_at")));
    }

    static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Instant.parse(raw);
        } catch (DateTimeException e) {
            return null;
        }
    }

    static IllegalArgumentException generic() {
        return new IllegalArgumentException("handoff page is not available");
    }
}
