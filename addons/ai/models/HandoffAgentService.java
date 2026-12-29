package jodoo.addons.ai.models;

import jodoo.core.agent.AgentRoleService;
import jodoo.core.ir.AgentDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic agent-facing Handoff Page operations per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md} (JAH-GEN-001, JAH-GEN-002): creation,
 * versioned update, publication, revocation and bound delivery through the
 * existing agent tool authorization model. Every mutation requires an
 * {@code Idempotency-Key}, resolves the Operator from the interaction
 * environment's verified human identity by default, enforces Creator/Operator/
 * system authorization, audits Creator identity, Operator, page id and version,
 * and creates with publication atomically with bound delivery.
 */
public final class HandoffAgentService {
    public static final String TOOL_CREATE = "handoff_page_create";
    public static final String TOOL_UPDATE = "handoff_page_update";
    public static final String TOOL_PUBLISH = "handoff_page_publish";
    public static final String TOOL_REVOKE = "handoff_page_revoke";
    public static final String TOOL_DELIVER = "handoff_page_deliver";
    public static final String TOOL_REPLACE = "handoff_page_replace";
    public static final String TOOL_DELIVERY_STATUS = "handoff_page_delivery_status";

    private static final Set<String> TERMINAL_SESSION_STATES = Set.of(
            "done", "error", "timeout", "max_iterations", "rejected");
    static final String NOT_PERMITTED = "handoff page operation is not permitted";
    private static final String UNDELIVERED = "handoff page delivery failed: undelivered";
    private static final String RECIPIENT_OVERRIDE_BLOCKED =
            "agent recipient override is not permitted";
    private static final List<String> FORBIDDEN_RECIPIENT_FIELDS = List.of(
            "recipient", "recipients", "operator_user_id", "operator_identity_id",
            "user_id", "partner_id", "email", "phone", "address", "to",
            "conversation", "conversation_id", "openid", "external_address",
            "target_address", "subject");

    record AgentContext(int sessionId, int sessionUid, int sessionRunId,
                        int sessionObjectiveId, String sessionRole, int verifiedHumanUid,
                        boolean systemPath, String toolName) {}

    private record OperatorBinding(int operatorUid, int identityId) {}

    private record IdempotentEntry(int id, int pageId, Map<String, Object> response) {}

    private HandoffAgentService() {}

    /** Creates a draft or immediately published and delivered page for the bound operator. */
    public static Map<String, Object> create(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_CREATE);
        return env.inTransaction(() -> doCreate(env, a, ctx, ts));
    }

    private static Map<String, Object> doCreate(Env env, Map<String, Object> args,
                                                AgentContext ctx, Instant ts) throws Exception {
        String idempotencyKey = requireIdempotencyKey(env, args);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        String scopeHash = scopeHash(ctx, env);
        IdempotentEntry existing = findIdempotent(env, scopeHash, "create", keyHash);
        if (existing != null) return replayCreate(env, existing, args, idempotencyKey, ts);

        boolean publish = boolArg(args.get("publish"));
        final String deliveryChannel;
        final List<String> deliveryModes;
        if (publish) {
            deliveryChannel = requireChannel(args);
            deliveryModes = modesArg(args, true);
        } else {
            deliveryChannel = null;
            deliveryModes = List.of();
        }
        OperatorBinding binding = resolveOperator(env, args, ctx);
        Map<String, Object> creator = creatorFor(ctx, env);
        int owningSession = intArg(args, "owning_session_id");
        if (owningSession <= 0) owningSession = ctx.sessionId();
        int owningRun = intArg(args, "owning_run_id");
        if (owningRun <= 0) owningRun = ctx.sessionRunId();
        int owningObjective = intArg(args, "owning_objective_id");
        if (owningObjective <= 0) owningObjective = ctx.sessionObjectiveId();
        HandoffPageService.PageInput input = new HandoffPageService.PageInput(
                str(args.get("name")), binding.operatorUid(), binding.identityId(),
                str(creator.get("creator_kind")), intOf(creator.get("creator_uid")),
                str(creator.get("creator_role")), intOf(creator.get("creator_session_id")),
                intOf(creator.get("creator_run_id")), owningSession, owningRun, owningObjective,
                str(args.get("checkpoint_kind")), str(args.get("target_model")),
                intArg(args, "target_res_id"), str(args.get("document")),
                str(args.get("document_format")), jsonText(args.get("grant_json")),
                jsonText(args.get("result_contract_json")), str(args.get("expires_at")));
        int pageId = HandoffPageService.createDraft(env, input, HandoffLimits.defaults(), ts);
        Map<String, Object> response;
        if (publish) {
            response = publishAndDeliver(env, pageId, deliveryChannel, deliveryModes,
                    idempotencyKey, ts);
        } else {
            Map<String, Object> page = HandoffPageService.loadPage(env.sudo(), pageId);
            response = responseFor(pageId, str(page.get("state")),
                    intOf(page.get("version")), str(page.get("delivery_status")), null);
        }
        storeIdempotency(env, scopeHash, "create", keyHash, pageId, response, ts);
        return response;
    }

    private static Map<String, Object> replayCreate(Env env, IdempotentEntry entry,
                                                    Map<String, Object> args,
                                                    String idempotencyKey, Instant ts)
            throws Exception {
        Map<String, Object> stored = new LinkedHashMap<>(entry.response());
        int pageId = intOf(stored.get("page_id"));
        boolean publish = boolArg(args.get("publish"));
        if (publish && "published".equals(str(stored.get("state")))) {
            String channel = requireChannel(args);
            List<String> modes = modesArg(args, true);
            try {
                Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                        env, pageId, channel, modes, idempotencyKey, ts);
                stored.put("delivery_ref", str(descriptor.get("delivery_ref")));
                stored.put("delivery_status", "delivered");
            } catch (Exception e) {
                throw new IllegalArgumentException(UNDELIVERED);
            }
            return stored;
        }
        if (publish && "undelivered".equals(str(stored.get("delivery_status")))) {
            String channel = requireChannel(args);
            List<String> modes = modesArg(args, true);
            Map<String, Object> fresh = publishAndDeliver(env, pageId, channel, modes,
                    idempotencyKey, ts);
            updateIdempotencyResponse(env, entry.id(), fresh);
            return fresh;
        }
        return stored;
    }

    /** Appends a new immutable version when the caller is the Creator session/run or system. */
    public static Map<String, Object> update(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_UPDATE);
        String idempotencyKey = requireIdempotencyKey(env, a);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        String scopeHash = scopeHash(ctx, env);
        IdempotentEntry existing = findIdempotent(env, scopeHash, "update", keyHash);
        if (existing != null) return new LinkedHashMap<>(existing.response());
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        authorizeCreator(env, ctx, page, pageId, "update", ts);
        HandoffPageService.UpdateInput input = new HandoffPageService.UpdateInput(
                str(a.get("name")), str(a.get("document")), str(a.get("document_format")),
                jsonText(a.get("grant_json")), jsonText(a.get("result_contract_json")));
        HandoffPageService.update(env, pageId, input, HandoffLimits.defaults(), ts);
        Map<String, Object> after = HandoffPageService.loadPage(root, pageId);
        Map<String, Object> response = responseFor(pageId, str(after.get("state")),
                intOf(after.get("version")), str(after.get("delivery_status")), null);
        storeIdempotency(env, scopeHash, "update", keyHash, pageId, response, ts);
        return response;
    }

    /** Publishes a draft page when the caller is the Creator session/run or system. */
    public static Map<String, Object> publish(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_PUBLISH);
        String idempotencyKey = requireIdempotencyKey(env, a);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        String scopeHash = scopeHash(ctx, env);
        IdempotentEntry existing = findIdempotent(env, scopeHash, "publish", keyHash);
        if (existing != null) return new LinkedHashMap<>(existing.response());
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        authorizeCreator(env, ctx, page, pageId, "publish", ts);
        HandoffPageService.publish(env, pageId, HandoffLimits.defaults(), ts);
        Map<String, Object> after = HandoffPageService.loadPage(root, pageId);
        Map<String, Object> response = responseFor(pageId, str(after.get("state")),
                intOf(after.get("version")), str(after.get("delivery_status")), null);
        storeIdempotency(env, scopeHash, "publish", keyHash, pageId, response, ts);
        return response;
    }

    /** Revokes a page when the caller is the Creator, the bound Operator or system. */
    public static Map<String, Object> revoke(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_REVOKE);
        String idempotencyKey = requireIdempotencyKey(env, a);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        String scopeHash = scopeHash(ctx, env);
        IdempotentEntry existing = findIdempotent(env, scopeHash, "revoke", keyHash);
        if (existing != null) return new LinkedHashMap<>(existing.response());
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        authorizeRevoke(env, ctx, page, pageId, ts);
        HandoffPageService.revoke(env, pageId, str(a.get("reason")), ts);
        Map<String, Object> after = HandoffPageService.loadPage(root, pageId);
        Map<String, Object> response = responseFor(pageId, str(after.get("state")),
                intOf(after.get("version")), str(after.get("delivery_status")), null);
        storeIdempotency(env, scopeHash, "revoke", keyHash, pageId, response, ts);
        return response;
    }

    /** Delivers a published page descriptor to the bound operator (never an agent recipient). */
    public static Map<String, Object> deliver(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        List<String> blockedFields = new ArrayList<>();
        for (String field : FORBIDDEN_RECIPIENT_FIELDS)
            if (a.containsKey(field)) blockedFields.add(field);
        if (!blockedFields.isEmpty()) {
            auditBlockedRecipient(env, intArg(a, "page_id"), blockedFields, ts);
            throw new IllegalArgumentException(NOT_PERMITTED);
        }
        AgentContext ctx = resolveContext(env, a, TOOL_DELIVER);
        String idempotencyKey = requireIdempotencyKey(env, a);
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        authorizeCreator(env, ctx, page, pageId, "deliver", ts);
        String channel = requireChannel(a);
        List<String> modes = modesArg(a, true);
        Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                env, pageId, channel, modes, idempotencyKey, ts);
        Map<String, Object> after = HandoffPageService.loadPage(root, pageId);
        return responseFor(pageId, str(after.get("state")), intOf(after.get("version")),
                "delivered", str(descriptor.get("delivery_ref")));
    }

    /**
     * Audits an agent attempt to select or override a delivery recipient,
     * operator, conversation or external address (JAH-DELIV-001). Only the
     * blocked field keys are recorded, never their values.
     */
    private static void auditBlockedRecipient(Env env, int pageId, List<String> fields,
                                              Instant now) {
        if (pageId <= 0) return;
        try {
            Env root = env.sudo();
            if (root.reg.model(AiHandoffDefs.PAGE) == null
                    || root.reg.model(AiHandoffDefs.AUDIT) == null
                    || !root.recordExists(AiHandoffDefs.PAGE, pageId)) return;
            Map<String, Object> row = HandoffPageService.loadPage(root, pageId);
            List<String> sorted = new ArrayList<>(fields);
            sorted.sort(String::compareTo);
            Map<String, Object> extra = HandoffPageService.auditExtra(row, Map.of(
                    "operation", "deliver", "blocked_fields", List.copyOf(sorted)));
            HandoffPageService.appendAudit(root, pageId,
                    HandoffPageService.intOf(row.get("version")), "delivery.blocked",
                    "denied", env.uid, HandoffPageService.intOf(row.get("operator_user_id")),
                    null, null, RECIPIENT_OVERRIDE_BLOCKED, extra, now);
        } catch (Exception ignored) {
            // Blocked-delivery auditing must not mask the refusal.
        }
    }

    /** Replaces a delivered page with a new page instance and re-delivers it to the bound operator. */
    public static Map<String, Object> replace(Env env, Map<String, Object> args, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_REPLACE);
        String idempotencyKey = requireIdempotencyKey(env, a);
        String keyHash = HandoffSecrets.hash(idempotencyKey);
        String scopeHash = scopeHash(ctx, env);
        IdempotentEntry existing = findIdempotent(env, scopeHash, "replace", keyHash);
        if (existing != null) return new LinkedHashMap<>(existing.response());
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        authorizeCreator(env, ctx, page, pageId, "replace", ts);
        HandoffPageService.UpdateInput input = new HandoffPageService.UpdateInput(
                str(a.get("name")), str(a.get("document")), str(a.get("document_format")),
                jsonText(a.get("grant_json")), jsonText(a.get("result_contract_json")));
        String channel = blankToNull(str(a.get("channel")));
        List<String> modes = modesArg(a, false);
        Map<String, Object> result = HandoffPageService.replace(env, pageId, input, channel,
                modes.isEmpty() ? null : modes, idempotencyKey, ts);
        storeIdempotency(env, scopeHash, "replace", keyHash, intOf(result.get("page_id")),
                result, ts);
        return result;
    }

    /** Reports the explicit delivery status to the Creator, bound operator or system path. */
    public static Map<String, Object> deliveryStatus(Env env, Map<String, Object> args,
                                                     Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        Map<String, Object> a = args == null ? Map.of() : args;
        Instant ts = now == null ? Instant.now() : now;
        AgentContext ctx = resolveContext(env, a, TOOL_DELIVERY_STATUS);
        int pageId = requirePageId(a);
        Env root = env.sudo();
        Map<String, Object> page = HandoffPageService.loadPage(root, pageId);
        boolean creator = isCreator(env, ctx, page);
        boolean operator = env.uid == intOf(page.get("operator_user_id"));
        if (!ctx.systemPath() && !creator && !operator) {
            HandoffPageService.denied(env, pageId, env.uid, "delivery.status",
                    "not authorized", ts);
            throw new IllegalArgumentException(NOT_PERMITTED);
        }
        return HandoffDeliveryService.deliveryStatus(root, pageId, ts);
    }

    private static Map<String, Object> publishAndDeliver(Env env, int pageId, String channel,
                                                         List<String> modes,
                                                         String idempotencyKey, Instant ts)
            throws Exception {
        HandoffPageService.publish(env, pageId, HandoffLimits.defaults(), ts);
        try {
            Map<String, Object> descriptor = HandoffDeliveryService.deliverToBoundOperator(
                    env, pageId, channel, modes, idempotencyKey, ts);
            Map<String, Object> page = HandoffPageService.loadPage(env.sudo(), pageId);
            return responseFor(pageId, str(page.get("state")), intOf(page.get("version")),
                    "delivered", str(descriptor.get("delivery_ref")));
        } catch (Exception e) {
            revertUndelivered(env, pageId, channel, modes, ts);
            Map<String, Object> page = HandoffPageService.loadPage(env.sudo(), pageId);
            return responseFor(pageId, str(page.get("state")), intOf(page.get("version")),
                    "undelivered", null);
        }
    }

    private static void revertUndelivered(Env env, int pageId, String channel,
                                          List<String> modes, Instant ts) throws Exception {
        Env root = env.sudo();
        root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
        Map<String, Object> row = HandoffPageService.loadPage(root, pageId);
        HandoffDeliveryService.revokeDeliveriesForPage(root, pageId, ts);
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("state", "draft");
        upd.put("published_at", null);
        upd.put("delivery_status", "undelivered");
        upd.put("delivery_ref_hash", null);
        upd.put("delivered_at", null);
        upd.put("delivered_version", 0);
        upd.put("updated_at", ts.toString());
        root.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
        HandoffPageService.appendAudit(root, pageId, intOf(row.get("version")),
                "delivery.undelivered", "failed", env.uid, intOf(row.get("operator_user_id")),
                channel, modes.isEmpty() ? null : modes.get(0), "delivery failed",
                HandoffPageService.creatorAudit(row), ts);
    }

    static AgentContext resolveContext(Env env, Map<String, Object> args,
                                       String toolName) throws Exception {
        Map<String, Object> context = env.context();
        int contextSessionId = intOf(context.get("agent_session_id"));
        int argSessionId = intArg(args, "session_id");
        if (contextSessionId > 0 && argSessionId > 0 && argSessionId != contextSessionId)
            throw new IllegalArgumentException(NOT_PERMITTED);
        int sessionId = contextSessionId > 0 ? contextSessionId : argSessionId;
        boolean system = env.uid == Env.SUPERUSER_ID;
        if (sessionId <= 0) {
            if (!system) throw new IllegalArgumentException(NOT_PERMITTED);
            return new AgentContext(0, 0, 0, 0, null, 0, true, toolName);
        }
        Env root = env.sudo();
        if (root.reg.model(AgentDefs.SESSION) == null)
            throw new IllegalArgumentException(NOT_PERMITTED);
        Map<String, Object> session = root.store.get(AgentDefs.SESSION, sessionId);
        if (session == null) throw new IllegalArgumentException(NOT_PERMITTED);
        int sessionUid = intOf(session.get("uid"));
        if (!system && env.uid != sessionUid)
            throw new IllegalArgumentException(NOT_PERMITTED);
        String state = str(session.get("state"));
        if (state != null && TERMINAL_SESSION_STATES.contains(state))
            throw new IllegalArgumentException(NOT_PERMITTED);
        if (numLong(session.get("generation")) != env.reg.generation)
            throw new IllegalArgumentException(NOT_PERMITTED);
        String role = blankToNull(str(session.get("role")));
        if (!system) {
            if (role == null) {
                if (isAgentPrincipal(root, sessionUid))
                    throw new IllegalArgumentException(NOT_PERMITTED);
            } else {
                AiAgentSpec spec = AgentRoleService.role(env, role);
                if (spec == null || !spec.allowedTools().contains(toolName))
                    throw new IllegalArgumentException(NOT_PERMITTED);
            }
        }
        int onBehalf = intOf(session.get("on_behalf_of_uid"));
        int verifiedHuman = onBehalf > 0 ? onBehalf
                : (sessionUid > 0 && sessionUid != Env.SUPERUSER_ID
                        && !isAgentPrincipal(root, sessionUid) ? sessionUid : 0);
        int runId = intOf(session.get("run_id"));
        int objectiveId = intOf(session.get("objective_id"));
        return new AgentContext(sessionId, sessionUid, runId, objectiveId, role,
                verifiedHuman, system, toolName);
    }

    private static OperatorBinding resolveOperator(Env env, Map<String, Object> args,
                                                   AgentContext ctx) throws Exception {
        int explicitUid = intArg(args, "operator_user_id");
        int explicitIdentity = intArg(args, "operator_identity_id");
        boolean system = ctx.systemPath() || env.uid == Env.SUPERUSER_ID;
        if (explicitIdentity > 0 && !system) {
            HandoffIdentityService.auditRejected(env, explicitIdentity, null,
                    "agent identity selection denied", env.uid, Instant.now());
            throw new IllegalArgumentException(NOT_PERMITTED);
        }
        if (explicitUid > 0) {
            boolean operatorThemself = env.uid == explicitUid
                    && !isAgentPrincipal(env.sudo(), env.uid);
            boolean verifiedSame = ctx.verifiedHumanUid() > 0
                    && explicitUid == ctx.verifiedHumanUid();
            if (!system && !operatorThemself && !verifiedSame)
                throw new IllegalArgumentException(NOT_PERMITTED);
        }
        if (explicitIdentity > 0 && explicitUid <= 0) {
            Env root = env.sudo();
            if (root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null
                    || !root.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, explicitIdentity))
                throw new IllegalArgumentException(
                        "bound external identity is missing or unverified");
            Map<String, Object> identity = root.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(explicitIdentity), List.of("operator_user_id")).get(0);
            explicitUid = intOf(identity.get("operator_user_id"));
        }
        int operatorUid = explicitUid > 0 ? explicitUid : ctx.verifiedHumanUid();
        if (operatorUid <= 0) {
            if (system) throw new IllegalArgumentException("bound operator is required");
            throw new IllegalArgumentException(
                    "identity verification is required before creating a handoff page");
        }
        return new OperatorBinding(operatorUid, explicitIdentity);
    }

    private static Map<String, Object> creatorFor(AgentContext ctx, Env env) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (ctx.sessionId() > 0) {
            out.put("creator_kind", "agent_session");
            out.put("creator_uid", ctx.sessionUid() > 0 ? ctx.sessionUid() : env.uid);
            out.put("creator_role", ctx.sessionRole());
            out.put("creator_session_id", ctx.sessionId());
            out.put("creator_run_id", ctx.sessionRunId());
        } else {
            out.put("creator_kind", "system");
            out.put("creator_uid", env.uid);
            out.put("creator_role", null);
            out.put("creator_session_id", 0);
            out.put("creator_run_id", 0);
        }
        return out;
    }

    private static void authorizeCreator(Env env, AgentContext ctx, Map<String, Object> page,
                                         int pageId, String operation, Instant ts) {
        if (ctx.systemPath()) return;
        if (!isCreator(env, ctx, page)) {
            HandoffPageService.denied(env, pageId, env.uid, operation, "not authorized", ts);
            throw new IllegalArgumentException(NOT_PERMITTED);
        }
    }

    private static void authorizeRevoke(Env env, AgentContext ctx, Map<String, Object> page,
                                        int pageId, Instant ts) {
        if (ctx.systemPath()) return;
        boolean creator = isCreator(env, ctx, page);
        boolean operator = env.uid == intOf(page.get("operator_user_id"));
        if (!creator && !operator) {
            HandoffPageService.denied(env, pageId, env.uid, "revoke", "not authorized", ts);
            throw new IllegalArgumentException(NOT_PERMITTED);
        }
    }

    private static boolean isCreator(Env env, AgentContext ctx, Map<String, Object> page) {
        String kind = str(page.get("creator_kind"));
        int creatorSession = intOf(page.get("creator_session_id"));
        int creatorRun = intOf(page.get("creator_run_id"));
        int creatorUid = intOf(page.get("creator_uid"));
        switch (kind == null ? "" : kind) {
            case "agent_session":
                if (creatorSession > 0)
                    return ctx.sessionId() > 0 && creatorSession == ctx.sessionId();
                return creatorRun > 0 && ctx.sessionRunId() > 0 && creatorRun == ctx.sessionRunId();
            case "agent_run":
                return creatorRun > 0 && ctx.sessionRunId() > 0 && creatorRun == ctx.sessionRunId();
            case "agent_role":
                return ctx.sessionRole() != null
                        && ctx.sessionRole().equals(str(page.get("creator_role")))
                        && ctx.sessionUid() == env.uid;
            case "user":
            case "system":
                return creatorUid > 0 && creatorUid == env.uid;
            default:
                return false;
        }
    }

    static boolean isAgentPrincipal(Env root, int uid) {
        if (uid <= 0 || root.reg.model("res.users") == null
                || !root.recordExists("res.users", uid))
            return false;
        Object login = root.read("res.users", List.of(uid), List.of("login")).get(0).get("login");
        return login != null && String.valueOf(login).startsWith("agent.");
    }

    private static String scopeHash(AgentContext ctx, Env env) {
        String scope = ctx.sessionId() > 0 ? "session:" + ctx.sessionId()
                : "system:" + env.uid;
        return HandoffSecrets.hash(scope);
    }

    private static IdempotentEntry findIdempotent(Env env, String scopeHash, String operation,
                                                  String keyHash) throws Exception {
        if (env.reg.model(AiHandoffDefs.IDEMPOTENCY) == null) return null;
        Env root = env.sudo();
        List<Integer> ids = root.search(AiHandoffDefs.IDEMPOTENCY, List.of(
                List.of("scope_hash", "=", scopeHash),
                List.of("operation", "=", operation),
                List.of("idempotency_key_hash", "=", keyHash)));
        if (ids.isEmpty()) return null;
        Map<String, Object> row = root.read(AiHandoffDefs.IDEMPOTENCY, List.of(ids.get(0)),
                List.of("page_id", "response_json")).get(0);
        Map<String, Object> response;
        try {
            response = Json.object(str(row.get("response_json")));
        } catch (RuntimeException e) {
            response = new LinkedHashMap<>();
        }
        return new IdempotentEntry(ids.get(0), intOf(row.get("page_id")), response);
    }

    private static void storeIdempotency(Env env, String scopeHash, String operation,
                                         String keyHash, int pageId,
                                         Map<String, Object> response, Instant ts)
            throws Exception {
        Map<String, Object> stored = new LinkedHashMap<>(response);
        stored.remove("delivery_ref");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("scope_hash", scopeHash);
        vals.put("operation", operation);
        vals.put("idempotency_key_hash", keyHash);
        vals.put("page_id", pageId);
        vals.put("response_json", Json.stringify(stored));
        vals.put("created_at", ts.toString());
        env.create(AiHandoffDefs.IDEMPOTENCY, vals);
    }

    private static void updateIdempotencyResponse(Env env, int id,
                                                  Map<String, Object> response)
            throws Exception {
        Map<String, Object> stored = new LinkedHashMap<>(response);
        stored.remove("delivery_ref");
        env.write(AiHandoffDefs.IDEMPOTENCY, List.of(id),
                Map.of("response_json", Json.stringify(stored)));
    }

    private static Map<String, Object> responseFor(int pageId, String state, int version,
                                                   String deliveryStatus, String deliveryRef) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page_id", pageId);
        out.put("state", state);
        out.put("version", version);
        out.put("delivery_status", deliveryStatus);
        if (deliveryRef != null && !deliveryRef.isBlank()) out.put("delivery_ref", deliveryRef);
        return out;
    }

    private static String requireIdempotencyKey(Env env, Map<String, Object> args) {
        String bodyKey = blankToNull(str(args.get("idempotency_key")));
        Map<String, Object> context = env == null ? Map.of() : env.context();
        String headerKey = blankToNull(str(context.get("http_idempotency_key")));
        if (bodyKey != null && headerKey != null && !bodyKey.equals(headerKey))
            throw new IllegalArgumentException("Idempotency-Key is required");
        String key = bodyKey != null ? bodyKey : headerKey;
        if (key == null || key.length() > 256 || hasControl(key))
            throw new IllegalArgumentException("Idempotency-Key is required");
        return key;
    }

    private static boolean hasControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f) return true;
        }
        return false;
    }

    private static int requirePageId(Map<String, Object> args) {
        int pageId = intArg(args, "page_id");
        if (pageId <= 0) throw new IllegalArgumentException("page_id is required");
        return pageId;
    }

    private static String requireChannel(Map<String, Object> args) {
        String channel = blankToNull(str(args.get("channel")));
        if (channel == null) throw new IllegalArgumentException("delivery channel is required");
        return channel.trim();
    }

    static List<String> modesArg(Map<String, Object> args, boolean required) {
        Object raw = args.get("modes");
        List<String> parsed = new ArrayList<>();
        if (raw == null) {
            if (required) parsed.add("url");
            return List.copyOf(parsed);
        }
        if (raw instanceof List<?> list) {
            for (Object item : list)
                if (item != null) parsed.add(String.valueOf(item).trim());
        } else if (raw instanceof String text) {
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                Object decoded = Json.parse(trimmed);
                if (!(decoded instanceof List<?> list))
                    throw new IllegalArgumentException("unsupported delivery modes");
                for (Object item : list)
                    if (item != null) parsed.add(String.valueOf(item).trim());
            } else if (!trimmed.isEmpty()) {
                for (String part : trimmed.split(",")) parsed.add(part.trim());
            }
        } else {
            throw new IllegalArgumentException("unsupported delivery modes");
        }
        if (parsed.isEmpty() && required)
            throw new IllegalArgumentException("unsupported delivery modes");
        List<String> out = new ArrayList<>();
        for (String mode : parsed) {
            if (mode.isEmpty() || !HandoffDeliveryService.MODES.contains(mode)
                    || out.contains(mode))
                throw new IllegalArgumentException("unsupported delivery modes");
            out.add(mode);
        }
        return List.copyOf(out);
    }

    private static String jsonText(Object raw) {
        if (raw == null) return null;
        if (raw instanceof String text) return text;
        return Json.stringify(raw);
    }

    private static boolean boolArg(Object raw) {
        if (raw instanceof Boolean b) return b;
        if (raw instanceof Number n) return n.intValue() != 0;
        if (raw instanceof String s) return "true".equalsIgnoreCase(s.trim())
                || "1".equals(s.trim());
        return false;
    }

    private static int intArg(Map<String, Object> args, String key) {
        return intOf(args.get(key));
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static long numLong(Object raw) {
        if (raw instanceof Number n) return n.longValue();
        return 0L;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
