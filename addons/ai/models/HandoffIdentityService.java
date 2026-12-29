package jodoo.addons.ai.models;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.res.ResAdmin;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dynamic external identity resolution, least-privilege shadow operator
 * principals and identity auditing per {@code docs/AGENT-HANDOFF-PAGE-SPEC.md}
 * (JAH-IDENT-001, JAH-IDENT-002). External identities are resolved only from
 * assertions verified by a registered Handoff Channel adapter; shadow
 * {@code res.users} principals have no password, take their groups and company
 * exclusively from the explicit external-operator profile bound to the channel
 * and tenant, default to no access when no profile is configured, and are
 * deactivated rather than deleted once their identity is revoked and no active
 * page remains.
 */
public final class HandoffIdentityService {
    public static final String EVENT_SOURCE = "jodoo/addons/ai/identity";
    public static final String EVENT_TYPE_PREFIX = "jodoo.handoff.identity.";
    public static final String SHADOW_LOGIN_PREFIX = "external.";
    public static final String GENERIC_DENIAL = "identity verification failed";

    private HandoffIdentityService() {}

    /**
     * Verifies a channel assertion through the registered channel adapter and
     * resolves or provisions the unique external identity and its shadow
     * operator principal.
     */
    public static Map<String, Object> resolveOrProvision(Env env, String channel, String tenant,
                                                         Map<String, Object> assertion, Instant now)
            throws Exception {
        if (env == null) throw new IllegalArgumentException(GENERIC_DENIAL);
        Instant ts = now == null ? Instant.now() : now;
        String ch = trim(channel);
        String ten = tenant == null ? "" : tenant.trim();
        if (ch == null) {
            auditRejected(env, 0, null, "channel is required", env.uid, ts);
            throw new IllegalArgumentException(GENERIC_DENIAL);
        }
        Map<String, Object> request = new LinkedHashMap<>();
        if (assertion != null) request.putAll(assertion);
        request.put("channel", ch);
        request.put("tenant", ten);
        request.put("now_epoch", ts.getEpochSecond());
        Map<String, Object> verified;
        try {
            verified = HandoffChannels.verifyIdentity(env, ch, request);
            validateVerified(verified, ch, ten);
        } catch (Exception e) {
            auditRejected(env, 0, ch, safeReason(e), env.uid, ts);
            throw new IllegalArgumentException(GENERIC_DENIAL);
        }
        try {
            return env.inTransaction(() -> doResolve(env, ch, ten, verified, ts));
        } catch (Exception e) {
            auditRejected(env, 0, ch, safeReason(e), env.uid, ts);
            throw new IllegalArgumentException(GENERIC_DENIAL);
        }
    }

    /**
     * Resolves or provisions an identity from an assertion already verified by
     * the channel adapter (JAH-BIND-002 challenge verification).
     */
    public static Map<String, Object> resolveVerified(Env env, String channel, String tenant,
                                                      Map<String, Object> verified, Instant now)
            throws Exception {
        if (env == null) throw new IllegalArgumentException(GENERIC_DENIAL);
        Instant ts = now == null ? Instant.now() : now;
        String ch = trim(channel);
        String ten = tenant == null ? "" : tenant.trim();
        if (ch == null) throw new IllegalArgumentException(GENERIC_DENIAL);
        Map<String, Object> v = verified == null ? Map.of() : new LinkedHashMap<>(verified);
        validateVerified(v, ch, ten);
        try {
            return env.inTransaction(() -> doResolve(env, ch, ten, v, ts));
        } catch (Exception e) {
            auditRejected(env, 0, ch, safeReason(e), env.uid, ts);
            throw new IllegalArgumentException(GENERIC_DENIAL);
        }
    }

    private static Map<String, Object> doResolve(Env env, String channel, String tenant,
                                                 Map<String, Object> verified, Instant ts)
            throws Exception {
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null)
            throw new IllegalArgumentException("external identity model is unavailable");
        String subject = str(verified.get("subject"));
        String displayName = str(verified.get("display_name"));
        String method = str(verified.get("method"));
        List<Integer> existing = root.search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(
                List.of("channel", "=", channel),
                List.of("tenant", "=", tenant),
                List.of("subject", "=", subject)));
        if (existing.size() > 1)
            throw new IllegalArgumentException("external identity is ambiguous");
        if (!existing.isEmpty()) {
            int identityId = existing.get(0);
            root.lockRows(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identityId));
            Map<String, Object> row = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("channel", "tenant", "subject", "display_name",
                            "operator_user_id", "verification_method", "verified_at",
                            "active", "revoked_at")).get(0);
            if (Boolean.FALSE.equals(row.get("active")))
                throw new IllegalArgumentException("external identity is inactive or revoked");
            if (row.get("verified_at") == null || String.valueOf(row.get("verified_at")).isBlank())
                throw new IllegalArgumentException("external identity is not verified");
            int uid = HandoffPageService.intOf(row.get("operator_user_id"));
            validateOperatorPrincipal(root, uid, true);
            Map<String, Object> upd = new LinkedHashMap<>();
            if (displayName != null) upd.put("display_name", displayName);
            upd.put("verification_method", method);
            upd.put("verified_at", ts.toString());
            root.write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identityId), upd);
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("tenant", tenant);
            extra.put("verification_method", method);
            extra.put("operator_principal", uid);
            appendAudit(root, identityId, "identity.matched", "success", env.uid, uid,
                    channel, null, extra, ts);
            Map<String, Object> pageExtra = new LinkedHashMap<>();
            pageExtra.put("verification_method", method);
            HandoffPageService.auditIdentityOutcome(root, identityId, uid, true, channel,
                    env.uid, null, pageExtra, ts);
            return resolved(identityId, uid, channel, tenant, subject,
                    displayName != null ? displayName : str(row.get("display_name")), method,
                    false, 0);
        }
        Map<String, Object> profile = findProfile(root, channel, tenant);
        if (profile == null)
            throw new IllegalArgumentException("external operator profile is not configured");
        int profileId = HandoffPageService.intOf(profile.get("id"));
        int companyId = HandoffPageService.intOf(profile.get("company_id"));
        if (companyId <= 0 || root.reg.model(ResDefs.RES_COMPANY) == null
                || !root.recordExists(ResDefs.RES_COMPANY, companyId)
                || Boolean.FALSE.equals(root.read(ResDefs.RES_COMPANY, companyId, "active")))
            throw new IllegalArgumentException("external operator profile company is unavailable");
        List<Integer> groups = Values.idsOf(profile.get("group_ids"));
        if (groups.size() > 64)
            throw new IllegalArgumentException("external operator profile has too many groups");
        for (int groupId : groups)
            if (!root.recordExists(ResDefs.RES_GROUPS, groupId))
                throw new IllegalArgumentException("external operator profile group is missing");
        String login = shadowLogin(channel, tenant, subject);
        int uid = findUserIdByLogin(root, login);
        boolean createdPrincipal = false;
        if (uid > 0) {
            validateOperatorPrincipal(root, uid, true);
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("company_id", companyId);
            upd.put("company_ids", List.of(companyId));
            upd.put("group_ids", groups);
            ResAdmin.validateAndWrite(root, ResDefs.RES_USERS, List.of(uid), upd);
        } else {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("login", login);
            vals.put("name", displayName == null || displayName.isBlank() ? subject : displayName);
            vals.put("company_id", companyId);
            vals.put("company_ids", List.of(companyId));
            vals.put("group_ids", groups);
            vals.put("active", true);
            uid = ResAdmin.validateAndCreate(root, ResDefs.RES_USERS, vals);
            createdPrincipal = true;
        }
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("channel", channel);
        vals.put("tenant", tenant);
        vals.put("subject", subject);
        vals.put("display_name", displayName == null ? subject : displayName);
        vals.put("operator_user_id", uid);
        vals.put("verification_method", method);
        vals.put("verified_at", ts.toString());
        vals.put("active", true);
        int identityId = root.create(AiHandoffDefs.EXTERNAL_IDENTITY, vals);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("tenant", tenant);
        extra.put("verification_method", method);
        extra.put("profile_id", profileId);
        extra.put("operator_principal", uid);
        extra.put("principal_created", createdPrincipal);
        appendAudit(root, identityId, "identity.provisioned", "success", env.uid, uid,
                channel, null, extra, ts);
        Map<String, Object> pageExtra = new LinkedHashMap<>();
        pageExtra.put("verification_method", method);
        HandoffPageService.auditIdentityOutcome(root, identityId, uid, true, channel,
                env.uid, null, pageExtra, ts);
        return resolved(identityId, uid, channel, tenant, subject,
                displayName == null ? subject : displayName, method, true, profileId);
    }

    private static Map<String, Object> resolved(int identityId, int operatorUid, String channel,
                                                String tenant, String subject,
                                                String displayName, String method,
                                                boolean created, int profileId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("identity_id", identityId);
        out.put("operator_user_id", operatorUid);
        out.put("channel", channel);
        out.put("tenant", tenant);
        out.put("subject", subject);
        out.put("display_name", displayName);
        out.put("verification_method", method);
        out.put("created", created);
        if (profileId > 0) out.put("profile_id", profileId);
        return out;
    }

    /**
     * Revokes an external identity, deactivates its shadow principal when no
     * active page remains and revokes active Page Sessions of the identity.
     */
    public static Map<String, Object> revokeIdentity(Env env, int identityId, Instant now)
            throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        return env.inTransaction(() -> {
            Env root = env.sudo();
            if (identityId <= 0 || root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null
                    || !root.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, identityId))
                throw new IllegalArgumentException("external identity is not available");
            root.lockRows(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identityId));
            Map<String, Object> row = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(identityId), List.of("channel", "tenant", "subject",
                            "operator_user_id", "active")).get(0);
            int uid = HandoffPageService.intOf(row.get("operator_user_id"));
            String channel = HandoffPageService.str(row.get("channel"));
            boolean wasActive = !Boolean.FALSE.equals(row.get("active"));
            if (wasActive) {
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("active", false);
                upd.put("revoked_at", ts.toString());
                root.write(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identityId), upd);
                appendAudit(root, identityId, "identity.revoked", "success", env.uid, uid,
                        channel, "identity revoked", Map.of(), ts);
                if (root.reg.model(AiHandoffDefs.SESSION) != null) {
                    List<Integer> sessions = root.search(AiHandoffDefs.SESSION, List.of(
                            List.of("operator_identity_id", "=", identityId),
                            List.of("state", "=", "active")));
                    for (int sessionId : sessions) {
                        Map<String, Object> supd = new LinkedHashMap<>();
                        supd.put("state", "revoked");
                        supd.put("revoked_at", ts.toString());
                        supd.put("revoke_reason", "identity revoked");
                        root.write(AiHandoffDefs.SESSION, List.of(sessionId), supd);
                    }
                }
            }
            List<Integer> activePages = root.reg.model(AiHandoffDefs.PAGE) == null
                    ? List.of()
                    : root.search(AiHandoffDefs.PAGE, List.of(
                            List.of("operator_identity_id", "=", identityId),
                            List.of("state", "in", List.of("draft", "published"))));
            boolean deactivated = false;
            if (activePages.isEmpty() && uid > 0 && isShadowPrincipal(root, uid)) {
                if (!Boolean.FALSE.equals(root.read(ResDefs.RES_USERS, uid, "active"))) {
                    ResAdmin.validateAndWrite(root, ResDefs.RES_USERS, List.of(uid),
                            Map.of("active", false));
                    deactivated = true;
                    Map<String, Object> extra = new LinkedHashMap<>();
                    extra.put("operator_principal", uid);
                    extra.put("active_pages", 0);
                    appendAudit(root, identityId, "principal.deactivated", "success", env.uid,
                            uid, channel, "no active handoff page remains", extra, ts);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("identity_id", identityId);
            out.put("changed", wasActive);
            out.put("deactivated", deactivated);
            out.put("active_pages", activePages.size());
            return out;
        });
    }

    /** True when the user is a dedicated non-interactive shadow operator principal. */
    public static boolean isShadowPrincipal(Env env, int uid) {
        if (uid <= 0 || env.reg.model(ResDefs.RES_USERS) == null
                || !env.recordExists(ResDefs.RES_USERS, uid))
            return false;
        Object login = env.read(ResDefs.RES_USERS, uid, "login");
        return login != null && String.valueOf(login).startsWith(SHADOW_LOGIN_PREFIX);
    }

    /** Deterministic non-interactive login for a verified external identity. */
    public static String shadowLogin(String channel, String tenant, String subject) {
        String digest = HandoffSecrets.hash(channel + "\n"
                + (tenant == null ? "" : tenant) + "\n" + subject);
        return SHADOW_LOGIN_PREFIX + digest.substring(0, 32);
    }

    /** Appends one append-only identity audit event without secrets. */
    public static int appendAudit(Env env, int identityId, String eventType, String outcome,
                                  int actorUid, int operatorUid, String channel, String reason,
                                  Map<String, Object> extra, Instant now) throws Exception {
        Env root = env.sudo();
        if (root.reg.model(AiHandoffDefs.IDENTITY_AUDIT) == null) return 0;
        Instant ts = now == null ? Instant.now() : now;
        Map<String, Object> data = new LinkedHashMap<>();
        if (identityId > 0) data.put("identity_id", identityId);
        data.put("event_type", eventType);
        data.put("actor_uid", actorUid);
        data.put("operator_uid", operatorUid);
        data.put("outcome", outcome);
        if (channel != null) data.put("channel", channel);
        if (reason != null) data.put("reason", reason);
        if (extra != null)
            for (Map.Entry<String, Object> entry : extra.entrySet())
                if (entry.getKey() != null && entry.getValue() != null)
                    data.put(entry.getKey(), entry.getValue());
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("event_id", eventId);
        vals.put("identity_id", identityId > 0 ? identityId : null);
        vals.put("event_type", eventType);
        vals.put("specversion", "1.0");
        vals.put("source", EVENT_SOURCE);
        vals.put("type", EVENT_TYPE_PREFIX + eventType);
        vals.put("subject", identityId > 0 ? "identity:" + identityId : "identity:pending");
        vals.put("event_time", ts.toString());
        vals.put("data_json", Json.stringify(data));
        vals.put("actor_uid", actorUid);
        vals.put("operator_uid", operatorUid);
        vals.put("channel", channel);
        vals.put("outcome", outcome);
        vals.put("reason", reason);
        return root.create(AiHandoffDefs.IDENTITY_AUDIT, vals);
    }

    /** Audits an identity rejection without masking the original failure. */
    public static void auditRejected(Env env, int identityId, String channel, String reason,
                                     int actorUid, Instant now) {
        try {
            appendAudit(env, identityId, "identity.rejected", "denied", actorUid, 0,
                    channel, reason, Map.of(), now);
            if (identityId > 0)
                HandoffPageService.auditIdentityOutcome(env, identityId, 0, false, channel,
                        actorUid, reason, Map.of(), now);
        } catch (Exception ignored) {
            // Rejection auditing must never mask the original failure.
        }
    }

    private static Map<String, Object> findProfile(Env root, String channel, String tenant)
            throws Exception {
        if (root.reg.model(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE) == null) return null;
        List<Integer> ids = root.search(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, List.of(
                List.of("channel", "=", channel),
                List.of("tenant", "=", tenant),
                List.of("active", "=", true)));
        if (ids.size() != 1) return null;
        return root.read(AiHandoffDefs.EXTERNAL_OPERATOR_PROFILE, List.of(ids.get(0)),
                List.of("channel", "tenant", "group_ids", "company_id", "active")).get(0);
    }

    private static int findUserIdByLogin(Env root, String login) {
        if (root.reg.model(ResDefs.RES_USERS) == null) return 0;
        List<Integer> ids = root.search(ResDefs.RES_USERS,
                List.of(List.of("login", "=", login)));
        return ids.isEmpty() ? 0 : ids.get(0);
    }

    private static void validateOperatorPrincipal(Env root, int uid, boolean requireShadow)
            throws Exception {
        if (uid <= 0 || root.reg.model(ResDefs.RES_USERS) == null
                || !root.recordExists(ResDefs.RES_USERS, uid))
            throw new IllegalArgumentException("operator principal is missing");
        Map<String, Object> user = root.read(ResDefs.RES_USERS, List.of(uid),
                List.of("login", "password", "active")).get(0);
        String login = str(user.get("login"));
        if (login == null || login.startsWith("agent."))
            throw new IllegalArgumentException("operator principal must not be an agent");
        if (Boolean.FALSE.equals(user.get("active")))
            throw new IllegalArgumentException("operator principal is inactive");
        if (requireShadow) {
            if (!login.startsWith(SHADOW_LOGIN_PREFIX))
                throw new IllegalArgumentException("operator principal is not a shadow principal");
            String password = str(user.get("password"));
            if (password != null && !password.isBlank())
                throw new IllegalArgumentException(
                        "shadow operator principal must not allow interactive login");
        }
    }

    private static void validateVerified(Map<String, Object> verified, String channel,
                                         String tenant) {
        if (verified == null) throw new IllegalArgumentException(GENERIC_DENIAL);
        String ch = str(verified.get("channel"));
        String ten = verified.get("tenant") == null ? "" : str(verified.get("tenant"));
        if (ten == null) ten = "";
        String subject = str(verified.get("subject"));
        String method = str(verified.get("method"));
        String displayName = str(verified.get("display_name"));
        if (ch == null || !ch.equals(channel))
            throw new IllegalArgumentException("channel mismatch");
        if (!ten.equals(tenant))
            throw new IllegalArgumentException("tenant mismatch");
        if (subject == null || subject.isBlank() || subject.length() > 256)
            throw new IllegalArgumentException("subject is invalid");
        if (method == null || method.isBlank() || method.length() > 64)
            throw new IllegalArgumentException("verification method is invalid");
        if (displayName != null && displayName.length() > 256)
            throw new IllegalArgumentException("display name is too long");
    }

    private static String safeReason(Exception e) {
        String message = e == null ? null : e.getMessage();
        if (message == null || message.isBlank()) return GENERIC_DENIAL;
        return message.length() > 200 ? message.substring(0, 200) : message;
    }

    private static String trim(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String str(Object raw) {
        if (raw == null) return null;
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }
}
