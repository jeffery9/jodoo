package jodoo.addons.ai.models;

import jodoo.core.agent.AgentSessionService;
import jodoo.core.agent.ModelProvider;
import jodoo.core.ir.AgentDefs;
import jodoo.core.orm.Env;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Target-bound external identity verification challenges and agent
 * participation per {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-BIND-002).
 * An agent may start, present, observe, resume and abort a challenge for a
 * target resolved by the system from the current interaction identity or an
 * authorized business record, but may never supply, swap or select the target,
 * handle channel assertions or auto-approve human verification. Challenges are
 * single-use, short-lived, bound to the owning agent session/run/objective and
 * to the resolved channel target, and every resolution, challenge,
 * verification, mismatch, expiry, cancellation and rejection is audited
 * without secrets.
 */
public final class HandoffVerificationService {
    public static final String TOOL_START = "handoff_identity_verification_start";
    public static final String TOOL_STATUS = "handoff_identity_verification_status";
    public static final String TOOL_PRESENT = "handoff_identity_verification_present";
    public static final String TOOL_RESUME = "handoff_identity_verification_resume";
    public static final String TOOL_ABORT = "handoff_identity_verification_abort";

    public static final long CHALLENGE_TTL_SECONDS = 300;
    public static final List<String> STATES = List.of(
            "pending", "redirected", "verified", "denied", "expired", "cancelled");

    private static final Set<String> ACTIVE_STATES = Set.of("pending", "redirected");
    private static final Set<String> FORBIDDEN_TARGET_ARGS = Set.of(
            "target_subject", "target_address", "subject", "recipient", "operator_user_id",
            "operator_identity_id", "target_identity_id", "identity_id", "email", "openid",
            "phone", "login", "user_id");
    private static final Map<String, String> RECORD_TARGET_FIELDS =
            Map.of("res.partner", "email");
    private static final String GENERIC = "verification challenge is not available";
    private static final String NOT_ACTIVE = "verification challenge is not active";
    private static final String NOT_VERIFIED = "verification is not verified";
    private static final String IDENTITY_FAILED = "identity verification failed";
    private static final String VERIFICATION_STARTED = "verification_start";
    private static final List<String> CHALLENGE_FIELDS = List.of(
            "handle", "channel", "tenant", "target_kind", "target_model", "target_res_id",
            "target_subject", "target_display_name", "target_identity_id", "operator_user_id",
            "owner_session_id", "owner_run_id", "owner_objective_id", "creator_uid",
            "creator_role", "state", "presentation_json", "adapter_state_json", "expires_at",
            "created_at", "updated_at", "verified_at", "denied_at", "cancelled_at",
            "consumed_at", "verified_identity_id", "verified_operator_user_id");

    private record ResolvedTarget(String kind, String model, int resId, String subject,
                                  String displayName, int identityId, int operatorUid) {}

    private HandoffVerificationService() {}

    /** Starts a target-bound verification challenge for the owning agent session. */
    public static Map<String, Object> start(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        HandoffAgentService.AgentContext ctx;
        try {
            ctx = HandoffAgentService.resolveContext(env, a, TOOL_START);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, str(a.get("channel")),
                    "agent authorization denied", handleExtra(a), ts);
            throw e;
        }
        return doStart(env, a, ctx, ts);
    }

    private static Map<String, Object> doStart(Env env, Map<String, Object> args,
                                               HandoffAgentService.AgentContext ctx,
                                               Instant ts) throws Exception {
        String idempotencyKey;
        try {
            idempotencyKey = requireIdempotencyKey(args);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, str(args.get("channel")), e.getMessage(),
                    handleExtra(args), ts);
            throw e;
        }
        for (String key : FORBIDDEN_TARGET_ARGS)
            if (args.containsKey(key) && args.get(key) != null) {
                reject(env, null, env.uid, str(args.get("channel")),
                        "agent target selection denied", handleExtra(args), ts);
                throw new IllegalArgumentException(HandoffAgentService.NOT_PERMITTED);
            }
        String channel = blankToNull(str(args.get("channel")));
        if (channel == null) {
            reject(env, null, env.uid, null, "verification channel is required",
                    handleExtra(args), ts);
            throw new IllegalArgumentException("verification channel is required");
        }
        Env root = env.sudo();
        String scopeHash = scopeHash(ctx, env);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        List<Integer> existing = root.search(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(
                List.of("scope_hash", "=", scopeHash),
                List.of("operation", "=", VERIFICATION_STARTED),
                List.of("idempotency_key_hash", "=", keyHash)));
        if (!existing.isEmpty()) {
            Map<String, Object> row = root.read(AiHandoffDefs.VERIFICATION_CHALLENGE,
                    List.of(existing.get(0)), CHALLENGE_FIELDS).get(0);
            return startResponse(row);
        }
        String tenant = str(args.get("tenant"));
        tenant = tenant == null ? "" : tenant.trim();
        if (tenant.length() > 128) {
            reject(env, null, env.uid, channel, "verification tenant is invalid",
                    handleExtra(args), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        try {
            HandoffChannels.requireCapability(HandoffChannels.require(env, channel),
                    "external_identity_verification");
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, channel, e.getMessage(), handleExtra(args), ts);
            throw new IllegalArgumentException("verification channel is not available");
        }
        ResolvedTarget target = resolveTarget(env, args, ctx, channel, tenant, ts);
        String handle = newHandle(root);
        String expiresAt = ts.plusSeconds(CHALLENGE_TTL_SECONDS).toString();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("channel", channel);
        request.put("tenant", tenant);
        request.put("subject", target.subject());
        if (target.displayName() != null) request.put("display_name", target.displayName());
        request.put("target_kind", target.kind());
        if (target.model() != null) request.put("target_model", target.model());
        if (target.resId() > 0) request.put("target_res_id", target.resId());
        request.put("handle", handle);
        request.put("expires_at", expiresAt);
        request.put("now_epoch", ts.getEpochSecond());
        Map<String, Object> started;
        try {
            started = HandoffChannels.startVerification(env, channel, request);
        } catch (Exception e) {
            reject(env, null, env.uid, channel, safeReason(e), handleExtra(args), ts);
            throw new IllegalArgumentException("verification channel is not available");
        }
        String state = str(started.get("state"));
        Map<String, Object> presentation = new LinkedHashMap<>();
        if (started.get("presentation") instanceof Map<?, ?> map)
            for (Map.Entry<?, ?> entry : map.entrySet())
                if (entry.getKey() != null) presentation.put(String.valueOf(entry.getKey()),
                        entry.getValue());
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("handle", handle);
        vals.put("channel", channel);
        vals.put("tenant", tenant);
        vals.put("target_kind", target.kind());
        vals.put("target_model", target.model());
        vals.put("target_res_id", Math.max(0, target.resId()));
        vals.put("target_subject", target.subject());
        vals.put("target_display_name", target.displayName());
        vals.put("target_identity_id", target.identityId() > 0 ? target.identityId() : null);
        vals.put("operator_user_id", target.operatorUid() > 0 ? target.operatorUid() : null);
        vals.put("owner_session_id", ctx.sessionId());
        vals.put("owner_run_id", ctx.sessionRunId());
        vals.put("owner_objective_id", ctx.sessionObjectiveId());
        vals.put("creator_uid", ctx.sessionUid() > 0 ? ctx.sessionUid() : env.uid);
        vals.put("creator_role", ctx.sessionRole());
        vals.put("state", state);
        vals.put("presentation_json", Json.stringify(presentation));
        Object adapterState = started.get("adapter_state");
        vals.put("adapter_state_json", adapterState == null ? null
                : Json.stringify(adapterState));
        vals.put("expires_at", expiresAt);
        vals.put("created_at", ts.toString());
        vals.put("updated_at", ts.toString());
        vals.put("scope_hash", scopeHash);
        vals.put("operation", VERIFICATION_STARTED);
        vals.put("idempotency_key_hash", keyHash);
        int challengeId = env.create(AiHandoffDefs.VERIFICATION_CHALLENGE, vals);
        Map<String, Object> row = root.read(AiHandoffDefs.VERIFICATION_CHALLENGE,
                List.of(challengeId), CHALLENGE_FIELDS).get(0);
        audit(env, row, "verification.challenge_started", "success", env.uid,
                target.operatorUid(), channel, null, Map.of(), ts);
        return startResponse(row);
    }

    /** Observes non-secret challenge state and, after success, the verified principal reference. */
    public static Map<String, Object> status(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        HandoffAgentService.AgentContext ctx;
        try {
            ctx = HandoffAgentService.resolveContext(env, a, TOOL_STATUS);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, null, "agent authorization denied", handleExtra(a), ts);
            throw e;
        }
        String handle = requireHandle(a);
        Env root = env.sudo();
        Map<String, Object> row = loadByHandle(root, handle);
        if (row == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    handleExtra(a), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        if (!owned(ctx, row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge owner mismatch", Map.of(), ts);
            throw new IllegalArgumentException(HandoffAgentService.NOT_PERMITTED);
        }
        if (isConsumed(row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification handle was already consumed", Map.of(), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        String state = refreshExpiry(env, root, row, env.uid, ts);
        if (ACTIVE_STATES.contains(state) || "verified".equals(state)) {
            try {
                Map<String, Object> adapterStatus = HandoffChannels.verificationStatus(
                        env, str(row.get("channel")), statusRequest(row, state));
                if (!state.equals(str(adapterStatus.get("state"))))
                    throw new IllegalArgumentException("verification status mismatch");
            } catch (Exception e) {
                reject(env, row, env.uid, str(row.get("channel")),
                        "verification channel is not available", Map.of(), ts);
                throw new IllegalArgumentException(GENERIC);
            }
        }
        audit(env, row, "verification.observed", "success", env.uid,
                intOf(row.get("verified_operator_user_id")), str(row.get("channel")), null,
                Map.of(), ts);
        return statusResponse(row);
    }

    /** Returns the non-secret presentation prompt for the bound target. */
    public static Map<String, Object> present(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        HandoffAgentService.AgentContext ctx;
        try {
            ctx = HandoffAgentService.resolveContext(env, a, TOOL_PRESENT);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, null, "agent authorization denied", handleExtra(a), ts);
            throw e;
        }
        String handle = requireHandle(a);
        Env root = env.sudo();
        Map<String, Object> row = loadByHandle(root, handle);
        if (row == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    handleExtra(a), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        if (!owned(ctx, row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge owner mismatch", Map.of(), ts);
            throw new IllegalArgumentException(HandoffAgentService.NOT_PERMITTED);
        }
        if (isConsumed(row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification handle was already consumed", Map.of(), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        String state = refreshExpiry(env, root, row, env.uid, ts);
        if (!ACTIVE_STATES.contains(state)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge is not active", Map.of(), ts);
            throw new IllegalArgumentException(NOT_ACTIVE);
        }
        try {
            HandoffChannels.requireCapability(HandoffChannels.require(env,
                    str(row.get("channel"))), "external_identity_verification");
        } catch (IllegalArgumentException e) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification channel is not available", Map.of(), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        Object presentation = parseJsonOrNull(str(row.get("presentation_json")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("handle", str(row.get("handle")));
        out.put("state", state);
        out.put("expires_at", str(row.get("expires_at")));
        out.put("channel", str(row.get("channel")));
        out.put("presentation", presentation == null ? Map.of() : presentation);
        audit(env, row, "verification.presented", "success", env.uid,
                intOf(row.get("operator_user_id")), str(row.get("channel")), null, Map.of(), ts);
        return out;
    }

    /** Resumes the owning session with the verified principal and consumes the handle. */
    public static Map<String, Object> resume(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        HandoffAgentService.AgentContext ctx;
        try {
            ctx = HandoffAgentService.resolveContext(env, a, TOOL_RESUME);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, null, "agent authorization denied", handleExtra(a), ts);
            throw e;
        }
        requireIdempotencyKey(a);
        String handle = requireHandle(a);
        Env root = env.sudo();
        Map<String, Object> row = loadByHandle(root, handle);
        if (row == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    handleExtra(a), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        if (!owned(ctx, row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge owner mismatch", Map.of(), ts);
            throw new IllegalArgumentException(HandoffAgentService.NOT_PERMITTED);
        }
        if (isConsumed(row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification handle was already consumed", Map.of(), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        String state = refreshExpiry(env, root, row, env.uid, ts);
        if (!"verified".equals(state)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification is not verified", Map.of(), ts);
            throw new IllegalArgumentException(NOT_VERIFIED);
        }
        int operatorUid = intOf(row.get("verified_operator_user_id"));
        int identityId = intOf(row.get("verified_identity_id"));
        try {
            HandoffPageService.validateOperator(root, operatorUid, identityId);
        } catch (IllegalArgumentException e) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verified operator binding is unavailable", Map.of(), ts);
            throw new IllegalArgumentException(NOT_VERIFIED);
        }
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("consumed_at", ts.toString());
        upd.put("updated_at", ts.toString());
        root.write(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(intOf(row.get("id"))), upd);
        row.put("consumed_at", ts.toString());
        row.put("updated_at", ts.toString());
        boolean resumed = resumeSession(env, root, intOf(row.get("owner_session_id")));
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("session_resumed", resumed);
        audit(env, row, "verification.resumed", "success", env.uid, operatorUid,
                str(row.get("channel")), null, extra, ts);
        Map<String, Object> out = statusResponse(row);
        out.put("session_resumed", resumed);
        return out;
    }

    /** Aborts an active challenge and consumes the handle. */
    public static Map<String, Object> abort(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        HandoffAgentService.AgentContext ctx;
        try {
            ctx = HandoffAgentService.resolveContext(env, a, TOOL_ABORT);
        } catch (IllegalArgumentException e) {
            reject(env, null, env.uid, null, "agent authorization denied", handleExtra(a), ts);
            throw e;
        }
        requireIdempotencyKey(a);
        String handle = requireHandle(a);
        Env root = env.sudo();
        Map<String, Object> row = loadByHandle(root, handle);
        if (row == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    handleExtra(a), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        if (!owned(ctx, row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge owner mismatch", Map.of(), ts);
            throw new IllegalArgumentException(HandoffAgentService.NOT_PERMITTED);
        }
        if (isConsumed(row)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification handle was already consumed", Map.of(), ts);
            throw new IllegalArgumentException(GENERIC);
        }
        String state = refreshExpiry(env, root, row, env.uid, ts);
        if (!ACTIVE_STATES.contains(state)) {
            reject(env, row, env.uid, str(row.get("channel")),
                    "verification challenge is not active", Map.of(), ts);
            throw new IllegalArgumentException(NOT_ACTIVE);
        }
        String reason = blankToNull(str(a.get("reason")));
        if (reason != null && reason.length() > 200) reason = reason.substring(0, 200);
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "cancelled");
        upd.put("cancelled_at", ts.toString());
        upd.put("updated_at", ts.toString());
        upd.put("adapter_state_json", null);
        root.write(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(intOf(row.get("id"))), upd);
        row.put("state", "cancelled");
        row.put("cancelled_at", ts.toString());
        row.put("updated_at", ts.toString());
        audit(env, row, "verification.cancelled", "success", env.uid,
                intOf(row.get("operator_user_id")), str(row.get("channel")), reason,
                Map.of(), ts);
        return startResponse(row);
    }

    /**
     * Completes a challenge from the bound target's channel environment. The
     * channel adapter must verify the assertion and the verified subject must
     * match the system-resolved target before any identity or operator is
     * created or bound.
     */
    public static Map<String, Object> verifyChallenge(Env env, String handle,
                                                      Map<String, Object> assertion, Instant now)
            throws Exception {
        if (env == null) throw new IllegalArgumentException(IDENTITY_FAILED);
        Instant ts = now == null ? Instant.now() : now;
        String h = blankToNull(handle);
        if (h == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    Map.of(), ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        return doVerifyChallenge(env, h, assertion, ts);
    }

    private static Map<String, Object> doVerifyChallenge(Env env, String handle,
                                                         Map<String, Object> assertion,
                                                         Instant ts) throws Exception {
        Env root = env.sudo();
        Map<String, Object> row = loadByHandle(root, handle);
        if (row == null) {
            reject(env, null, env.uid, null, "verification challenge not found",
                    Map.of("handle", handle), ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        String channel = str(row.get("channel"));
        if (isConsumed(row)) {
            reject(env, row, env.uid, channel, "verification handle was already consumed",
                    Map.of(), ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        String state = refreshExpiry(env, root, row, env.uid, ts);
        if (!ACTIVE_STATES.contains(state)) {
            reject(env, row, env.uid, channel, "verification challenge is not active",
                    Map.of(), ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        try {
            HandoffChannels.requireCapability(HandoffChannels.require(env, channel),
                    "external_identity_verification");
        } catch (IllegalArgumentException e) {
            deny(env, root, row, "verification channel is not available", ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        String tenant = row.get("tenant") == null ? "" : str(row.get("tenant"));
        Map<String, Object> request = new LinkedHashMap<>();
        if (assertion != null) request.putAll(assertion);
        request.put("channel", channel);
        request.put("tenant", tenant);
        request.put("now_epoch", ts.getEpochSecond());
        request.put("handle", handle);
        if (row.get("target_subject") != null)
            request.put("target_subject", str(row.get("target_subject")));
        Object adapterState = parseJsonOrNull(str(row.get("adapter_state_json")));
        if (adapterState instanceof Map<?, ?>) request.put("adapter_state", adapterState);
        Map<String, Object> verified;
        try {
            verified = HandoffChannels.verifyIdentity(env, channel, request);
        } catch (Exception e) {
            deny(env, root, row, safeReason(e), ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        String verifiedChannel = str(verified.get("channel"));
        String verifiedTenant = verified.get("tenant") == null ? ""
                : str(verified.get("tenant"));
        String verifiedSubject = str(verified.get("subject"));
        String verifiedTarget = str(verified.get("target_subject"));
        String targetSubject = str(row.get("target_subject"));
        boolean targetMatched = verifiedSubject != null && targetSubject != null
                && verifiedSubject.equals(targetSubject);
        if (!targetMatched && verifiedTarget != null && targetSubject != null)
            targetMatched = verifiedTarget.equals(targetSubject);
        if (verifiedChannel == null || !verifiedChannel.equals(channel)
                || !tenant.equals(verifiedTenant == null ? "" : verifiedTenant)
                || verifiedSubject == null || targetSubject == null || !targetMatched) {
            deny(env, root, row, "verification target mismatch", ts);
            throw new IllegalArgumentException(IDENTITY_FAILED);
        }
        int targetIdentityId = intOf(row.get("target_identity_id"));
        int targetOperatorUid = intOf(row.get("operator_user_id"));
        int verifiedOperatorUid;
        int verifiedIdentityId;
        String displayName = str(verified.get("display_name"));
        if (targetOperatorUid > 0 && targetIdentityId <= 0) {
            try {
                HandoffPageService.validateOperator(root, targetOperatorUid, 0);
            } catch (IllegalArgumentException e) {
                deny(env, root, row, "verified operator binding is unavailable", ts);
                throw new IllegalArgumentException(IDENTITY_FAILED);
            }
            verifiedOperatorUid = targetOperatorUid;
            verifiedIdentityId = 0;
            if (displayName == null) displayName = str(row.get("target_display_name"));
        } else {
            if (targetIdentityId > 0) {
                try {
                    Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                            List.of(targetIdentityId),
                            List.of("operator_user_id", "active", "verified_at")).get(0);
                    if (Boolean.FALSE.equals(identity.get("active"))
                            || intOf(identity.get("operator_user_id")) != targetOperatorUid) {
                        deny(env, root, row, "verification target mismatch", ts);
                        throw new IllegalArgumentException(IDENTITY_FAILED);
                    }
                } catch (IllegalArgumentException e) {
                    throw e;
                } catch (Exception e) {
                    deny(env, root, row, "verification target mismatch", ts);
                    throw new IllegalArgumentException(IDENTITY_FAILED);
                }
            }
            Map<String, Object> resolved;
            try {
                resolved = HandoffIdentityService.resolveVerified(env, channel, tenant, verified, ts);
            } catch (Exception e) {
                deny(env, root, row, safeReason(e), ts);
                throw new IllegalArgumentException(IDENTITY_FAILED);
            }
            verifiedOperatorUid = intOf(resolved.get("operator_user_id"));
            verifiedIdentityId = intOf(resolved.get("identity_id"));
            if (targetOperatorUid > 0 && verifiedOperatorUid != targetOperatorUid) {
                deny(env, root, row, "verification target mismatch", ts);
                throw new IllegalArgumentException(IDENTITY_FAILED);
            }
            if (displayName == null) displayName = str(resolved.get("display_name"));
        }
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "verified");
        upd.put("verified_at", ts.toString());
        upd.put("updated_at", ts.toString());
        upd.put("verified_operator_user_id", verifiedOperatorUid);
        upd.put("verified_identity_id", verifiedIdentityId > 0 ? verifiedIdentityId : null);
        upd.put("adapter_state_json", null);
        if (displayName != null) upd.put("target_display_name", displayName);
        root.write(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(intOf(row.get("id"))), upd);
        row.put("state", "verified");
        row.put("verified_at", ts.toString());
        row.put("updated_at", ts.toString());
        row.put("verified_operator_user_id", verifiedOperatorUid);
        row.put("verified_identity_id", verifiedIdentityId > 0 ? verifiedIdentityId : null);
        if (displayName != null) row.put("target_display_name", displayName);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("identity_id", verifiedIdentityId);
        extra.put("operator_user_id", verifiedOperatorUid);
        String method = str(verified.get("method"));
        if (method != null) extra.put("verification_method", method);
        audit(env, row, "verification.verified", "success", env.uid, verifiedOperatorUid,
                channel, null, extra, ts);
        return statusResponse(row);
    }

    private static ResolvedTarget resolveTarget(Env env, Map<String, Object> args,
                                                HandoffAgentService.AgentContext ctx,
                                                String channel, String tenant, Instant ts)
            throws Exception {
        boolean record = args.containsKey("target_model") || args.containsKey("target_res_id");
        if (record) {
            String model = blankToNull(str(args.get("target_model")));
            int resId = intOf(args.get("target_res_id"));
            if (model == null || resId <= 0) {
                reject(env, null, env.uid, channel, "verification target record is required",
                        handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            String field = RECORD_TARGET_FIELDS.get(model);
            if (field == null) {
                reject(env, null, env.uid, channel,
                        "verification target model is not supported", handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            Map<String, Object> row;
            try {
                if (!env.recordExists(model, resId))
                    throw new IllegalArgumentException("record is missing");
                row = env.read(model, List.of(resId), List.of(field, "name")).get(0);
            } catch (Exception e) {
                reject(env, null, env.uid, channel,
                        "verification target record is not accessible", handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            String subject = str(row.get(field));
            if (!validSubject(subject)) {
                reject(env, null, env.uid, channel,
                        "verification target address is invalid", handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            String displayName = blankToNull(str(row.get("name")));
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("target_kind", "record");
            extra.put("target_model", model);
            extra.put("target_res_id", resId);
            extra.put("owner_session_id", ctx.sessionId());
            extra.put("owner_run_id", ctx.sessionRunId());
            extra.put("owner_objective_id", ctx.sessionObjectiveId());
            extra.put("creator_uid", ctx.sessionUid() > 0 ? ctx.sessionUid() : env.uid);
            if (ctx.sessionRole() != null) extra.put("creator_role", ctx.sessionRole());
            audit(env, null, "verification.target_resolved", "success", env.uid, 0, channel,
                    null, extra, ts);
            return new ResolvedTarget("record", model, resId, subject, displayName, 0, 0);
        }
        if (ctx.verifiedHumanUid() <= 0) {
            reject(env, null, env.uid, channel, "verification target cannot be resolved",
                    handleExtra(args), ts);
            throw new IllegalArgumentException("verification target cannot be resolved");
        }
        Env root = env.sudo();
        int uid = ctx.verifiedHumanUid();
        Map<String, Object> user;
        try {
            if (root.reg.model(ResDefs.RES_USERS) == null || !root.recordExists(ResDefs.RES_USERS, uid))
                throw new IllegalArgumentException("verified human is missing");
            user = root.read(ResDefs.RES_USERS, List.of(uid),
                    List.of("login", "name", "active")).get(0);
        } catch (Exception e) {
            reject(env, null, env.uid, channel, "verification target cannot be resolved",
                    handleExtra(args), ts);
            throw new IllegalArgumentException("verification target cannot be resolved");
        }
        String login = str(user.get("login"));
        String displayName = blankToNull(str(user.get("name")));
        if (login == null || login.startsWith("agent.")
                || Boolean.FALSE.equals(user.get("active"))) {
            reject(env, null, env.uid, channel, "verified human is not a valid target",
                    handleExtra(args), ts);
            throw new IllegalArgumentException("verification target cannot be resolved");
        }
        int identityId = 0;
        String subject = login;
        if (login.startsWith(HandoffIdentityService.SHADOW_LOGIN_PREFIX)) {
            if (root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null) {
                reject(env, null, env.uid, channel, "interaction target identity is not available",
                        handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            List<Integer> ids = root.search(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(
                    List.of("operator_user_id", "=", uid),
                    List.of("channel", "=", channel),
                    List.of("tenant", "=", tenant),
                    List.of("active", "=", true)));
            if (ids.size() != 1) {
                reject(env, null, env.uid, channel, "interaction target identity is not available",
                        handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(ids.get(0)), List.of("subject", "display_name", "verified_at",
                            "active")).get(0);
            Object verifiedAt = identity.get("verified_at");
            if (Boolean.FALSE.equals(identity.get("active")) || verifiedAt == null
                    || String.valueOf(verifiedAt).isBlank()) {
                reject(env, null, env.uid, channel, "interaction target identity is not verified",
                        handleExtra(args), ts);
                throw new IllegalArgumentException("verification target cannot be resolved");
            }
            identityId = ids.get(0);
            subject = str(identity.get("subject"));
            String dn = blankToNull(str(identity.get("display_name")));
            if (dn != null) displayName = dn;
        }
        if (!validSubject(subject)) {
            reject(env, null, env.uid, channel, "verification target address is invalid",
                    handleExtra(args), ts);
            throw new IllegalArgumentException("verification target cannot be resolved");
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("target_kind", "interaction");
        extra.put("operator_user_id", uid);
        if (identityId > 0) extra.put("target_identity_id", identityId);
        extra.put("owner_session_id", ctx.sessionId());
        extra.put("owner_run_id", ctx.sessionRunId());
        extra.put("owner_objective_id", ctx.sessionObjectiveId());
        extra.put("creator_uid", ctx.sessionUid() > 0 ? ctx.sessionUid() : env.uid);
        if (ctx.sessionRole() != null) extra.put("creator_role", ctx.sessionRole());
        audit(env, null, "verification.target_resolved", "success", env.uid, uid, channel,
                null, extra, ts);
        return new ResolvedTarget("interaction", null, 0, subject, displayName, identityId, uid);
    }

    private static boolean resumeSession(Env env, Env root, int sessionId) throws Exception {
        if (sessionId <= 0 || root.reg.model(AgentDefs.SESSION) == null
                || !root.recordExists(AgentDefs.SESSION, sessionId))
            return false;
        Map<String, Object> session = root.read(AgentDefs.SESSION, List.of(sessionId),
                List.of("state", "pending_tool_call")).get(0);
        String state = str(session.get("state"));
        String pending = str(session.get("pending_tool_call"));
        if (!("paused".equals(state) || "awaiting_human".equals(state))
                || (pending != null && !pending.isBlank()))
            return false;
        AgentSessionService sessions = new AgentSessionService(
                (env2, s) -> (system, messages, tools) -> ModelProvider.text("ok"));
        sessions.resumeFromHandoff(root, sessionId, "identity verification verified");
        return true;
    }

    private static void deny(Env env, Env root, Map<String, Object> row, String reason,
                             Instant ts) throws Exception {
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "denied");
        upd.put("denied_at", ts.toString());
        upd.put("updated_at", ts.toString());
        upd.put("adapter_state_json", null);
        root.write(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(intOf(row.get("id"))), upd);
        row.put("state", "denied");
        row.put("denied_at", ts.toString());
        row.put("updated_at", ts.toString());
        String eventType = "verification target mismatch".equals(reason)
                ? "verification.mismatch" : "verification.rejected";
        audit(env, row, eventType, "denied", env.uid, 0, str(row.get("channel")), reason,
                Map.of(), ts);
    }

    private static String refreshExpiry(Env env, Env root, Map<String, Object> row,
                                        int actorUid, Instant now) throws Exception {
        String state = str(row.get("state"));
        if (!ACTIVE_STATES.contains(state)) return state;
        Instant expires = parseInstant(str(row.get("expires_at")));
        if (expires != null && now.isBefore(expires)) return state;
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "expired");
        upd.put("updated_at", now.toString());
        upd.put("adapter_state_json", null);
        root.write(AiHandoffDefs.VERIFICATION_CHALLENGE, List.of(intOf(row.get("id"))), upd);
        row.put("state", "expired");
        row.put("updated_at", now.toString());
        audit(env, row, "verification.expired", "denied", actorUid, 0,
                str(row.get("channel")), "verification challenge expired", Map.of(), now);
        return "expired";
    }

    private static Map<String, Object> loadByHandle(Env root, String handle) throws Exception {
        if (handle == null || handle.isBlank() || handle.length() > 128) return null;
        if (root.reg.model(AiHandoffDefs.VERIFICATION_CHALLENGE) == null) return null;
        List<Integer> ids = root.search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                List.of(List.of("handle", "=", handle)));
        if (ids.isEmpty()) return null;
        List<Map<String, Object>> rows = root.read(AiHandoffDefs.VERIFICATION_CHALLENGE,
                List.of(ids.get(0)), CHALLENGE_FIELDS);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Map<String, Object> startResponse(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("handle", str(row.get("handle")));
        out.put("state", str(row.get("state")));
        out.put("expires_at", str(row.get("expires_at")));
        out.put("channel", str(row.get("channel")));
        return out;
    }

    private static Map<String, Object> statusResponse(Map<String, Object> row) {
        Map<String, Object> out = startResponse(row);
        if ("verified".equals(str(row.get("state")))) {
            int operator = intOf(row.get("verified_operator_user_id"));
            if (operator > 0) out.put("operator_user_id", operator);
            int identity = intOf(row.get("verified_identity_id"));
            if (identity > 0) out.put("identity_id", identity);
            String displayName = str(row.get("target_display_name"));
            if (displayName != null) out.put("display_name", displayName);
        }
        return out;
    }

    private static Map<String, Object> statusRequest(Map<String, Object> row, String state) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("channel", str(row.get("channel")));
        request.put("tenant", row.get("tenant") == null ? "" : str(row.get("tenant")));
        request.put("handle", str(row.get("handle")));
        request.put("state", state);
        return request;
    }

    private static boolean owned(HandoffAgentService.AgentContext ctx, Map<String, Object> row) {
        if (ctx.systemPath()) return true;
        return ctx.sessionId() > 0 && intOf(row.get("owner_session_id")) == ctx.sessionId();
    }

    private static boolean isConsumed(Map<String, Object> row) {
        String consumed = str(row.get("consumed_at"));
        return consumed != null && !consumed.isBlank();
    }

    private static String newHandle(Env root) throws Exception {
        for (int i = 0; i < 3; i++) {
            String handle = "vc_" + HandoffSecrets.token(24);
            List<Integer> ids = root.search(AiHandoffDefs.VERIFICATION_CHALLENGE,
                    List.of(List.of("handle", "=", handle)));
            if (ids.isEmpty()) return handle;
        }
        throw new IllegalArgumentException("verification challenge cannot be created");
    }

    private static String scopeHash(HandoffAgentService.AgentContext ctx, Env env) {
        String scope = ctx.sessionId() > 0 ? "session:" + ctx.sessionId()
                : "system:" + env.uid;
        return HandoffSecrets.hash(scope);
    }

    private static String requireIdempotencyKey(Map<String, Object> args) {
        String key = str(args.get("idempotency_key"));
        if (key == null || key.isBlank() || key.length() > 256)
            throw new IllegalArgumentException("Idempotency-Key is required");
        return key.trim();
    }

    private static String requireHandle(Map<String, Object> args) {
        String handle = blankToNull(str(args.get("handle")));
        if (handle == null) throw new IllegalArgumentException(GENERIC);
        return handle;
    }

    private static Map<String, Object> handleExtra(Map<String, Object> args) {
        Map<String, Object> extra = new LinkedHashMap<>();
        String handle = blankToNull(str(args.get("handle")));
        if (handle != null && handle.length() <= 128) extra.put("handle", handle);
        return extra;
    }

    private static void reject(Env env, Map<String, Object> row, int actorUid, String channel,
                               String reason, Map<String, Object> extra, Instant now) {
        audit(env, row, "verification.rejected", "denied", actorUid, 0, channel, reason,
                extra, now);
    }

    private static void audit(Env env, Map<String, Object> row, String eventType,
                              String outcome, int actorUid, int operatorUid, String channel,
                              String reason, Map<String, Object> extra, Instant now) {
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            if (row != null) {
                int id = intOf(row.get("id"));
                if (id > 0) data.put("challenge_id", id);
                String handle = str(row.get("handle"));
                if (handle != null) data.put("handle", handle);
                String kind = str(row.get("target_kind"));
                if (kind != null) data.put("target_kind", kind);
                String model = str(row.get("target_model"));
                if (model != null) data.put("target_model", model);
                int resId = intOf(row.get("target_res_id"));
                if (resId > 0) data.put("target_res_id", resId);
                int ownerSession = intOf(row.get("owner_session_id"));
                if (ownerSession > 0) data.put("owner_session_id", ownerSession);
                int ownerRun = intOf(row.get("owner_run_id"));
                if (ownerRun > 0) data.put("owner_run_id", ownerRun);
                int ownerObjective = intOf(row.get("owner_objective_id"));
                if (ownerObjective > 0) data.put("owner_objective_id", ownerObjective);
                int creatorUid = intOf(row.get("creator_uid"));
                if (creatorUid > 0) data.put("creator_uid", creatorUid);
                String creatorRole = str(row.get("creator_role"));
                if (creatorRole != null) data.put("creator_role", creatorRole);
                String state = str(row.get("state"));
                if (state != null) data.put("state", state);
            }
            if (extra != null)
                for (Map.Entry<String, Object> entry : extra.entrySet())
                    if (entry.getKey() != null && entry.getValue() != null)
                        data.put(entry.getKey(), entry.getValue());
            int identityId = row == null ? 0 : intOf(row.get("verified_identity_id"));
            if (identityId <= 0 && row != null) identityId = intOf(row.get("target_identity_id"));
            HandoffIdentityService.appendAudit(env, identityId, eventType, outcome, actorUid,
                    operatorUid, channel, reason, data, now);
            if ("verification.verified".equals(eventType)
                    || "verification.rejected".equals(eventType)
                    || "verification.mismatch".equals(eventType)) {
                boolean verified = "verification.verified".equals(eventType);
                int pageOperator = operatorUid > 0 ? operatorUid
                        : (row == null ? 0 : intOf(row.get("operator_user_id")));
                int pageIdentity = identityId > 0 ? identityId
                        : (row == null ? 0 : intOf(row.get("target_identity_id")));
                Map<String, Object> pageExtra = new LinkedHashMap<>();
                int challengeId = row == null ? 0 : intOf(row.get("id"));
                if (challengeId > 0) pageExtra.put("challenge_id", challengeId);
                if (data.get("verification_method") != null)
                    pageExtra.put("verification_method", data.get("verification_method"));
                HandoffPageService.auditIdentityOutcome(env, pageIdentity, pageOperator, verified,
                        channel, actorUid, verified ? null : reason, pageExtra, now);
            }
        } catch (Exception ignored) {
            // Audit failures must not mask the verification decision.
        }
    }

    private static boolean validSubject(String value) {
        if (value == null) return false;
        String text = value.trim();
        if (text.isEmpty() || text.length() > 256) return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7f) return false;
        }
        return true;
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static Object parseJsonOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Json.parse(raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String safeReason(Exception e) {
        String message = e == null ? null : e.getMessage();
        if (message == null || message.isBlank()) return GENERIC;
        return message.length() > 200 ? message.substring(0, 200) : message;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof List<?> list)
            for (Object item : list)
                if (item instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
