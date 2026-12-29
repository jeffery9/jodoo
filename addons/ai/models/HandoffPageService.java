package jodoo.addons.ai.models;

import jodoo.core.meta.Model;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Active Record style domain service for Agent Handoff Pages: page creation,
 * immutable versioning, document and contract validation, lifecycle transitions,
 * read-only receipts, retention cleanup and the append-only CloudEvents audit
 * trail (JAH-PAGE-001..005, JAH-AUDIT-001). Every operation executes through the
 * caller's {@link Env} so ACL, generation pinning and transaction rollback apply.
 */
public final class HandoffPageService {
    public static final String EVENT_SOURCE = "jodoo/addons/ai/handoff";
    public static final String EVENT_TYPE_PREFIX = "jodoo.handoff.page.";

    private static final List<String> PAGE_FIELDS = List.of(
            "name", "state", "operator_user_id", "operator_identity_id", "creator_kind",
            "creator_uid", "creator_role", "creator_session_id", "creator_run_id",
            "owning_session_id", "owning_run_id", "owning_objective_id", "checkpoint_kind",
            "target_model", "target_res_id", "replaces_page_id", "document",
            "document_format", "document_bytes",
            "version", "content_hash", "grant_json", "result_contract_json", "token_hash",
            "token_expires_at", "delivery_ref_hash", "delivery_status", "delivered_at", "delivered_version",
            "generation", "artifact_epoch", "expires_at", "created_at", "updated_at",
            "published_at", "completed_at", "revoked_at", "expired_at", "content_cleaned_at",
            "revoke_reason", "result_json", "result_decision", "completed_by_uid");

    private static final List<String> APPROVAL_DECISIONS = List.of("approve", "revise", "reject");
    private static final List<String> CONFIRMATION_DECISIONS = List.of("confirm", "cancel");

    private HandoffPageService() {}

    /** Creation input for a draft handoff page. */
    public record PageInput(String name, int operatorUserId, int operatorIdentityId,
                            String creatorKind, int creatorUid, String creatorRole,
                            int creatorSessionId, int creatorRunId, int owningSessionId,
                            int owningRunId, int owningObjectiveId, String checkpointKind,
                            String targetModel, int targetResId, String document,
                            String documentFormat, String grantJson,
                            String resultContractJson, String expiresAt) {}

    /** Update input; null members keep the current page value. */
    public record UpdateInput(String name, String document, String documentFormat,
                              String grantJson, String resultContractJson) {}

    /** Result of a retention cleanup pass. */
    public record CleanupResult(int pagesCleaned, int versionsDeleted, int auditEventsPruned) {}

    public static PageInput pageInputFromVals(Map<String, Object> vals) {
        Map<String, Object> v = vals == null ? Map.of() : vals;
        return new PageInput(str(v.get("name")), intVal(v.get("operator_user_id")),
                intVal(v.get("operator_identity_id")), str(v.get("creator_kind")),
                intVal(v.get("creator_uid")), str(v.get("creator_role")),
                intVal(v.get("creator_session_id")), intVal(v.get("creator_run_id")),
                intVal(v.get("owning_session_id")), intVal(v.get("owning_run_id")),
                intVal(v.get("owning_objective_id")), str(v.get("checkpoint_kind")),
                str(v.get("target_model")), intVal(v.get("target_res_id")),
                str(v.get("document")), str(v.get("document_format")),
                str(v.get("grant_json")), str(v.get("result_contract_json")),
                str(v.get("expires_at")));
    }

    public static UpdateInput updateInputFromVals(Map<String, Object> vals) {
        Map<String, Object> v = vals == null ? Map.of() : vals;
        return new UpdateInput(str(v.get("name")), str(v.get("document")),
                str(v.get("document_format")), str(v.get("grant_json")),
                str(v.get("result_contract_json")));
    }

    /** Creates a draft page with its first immutable version and audited creation event. */
    public static int createDraft(Env env, PageInput input) throws Exception {
        return createDraft(env, input, HandoffLimits.defaults(), Instant.now());
    }

    public static int createDraft(Env env, PageInput input, HandoffLimits limits,
                                  Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        Objects.requireNonNull(input, "input");
        HandoffLimits effective = limits == null ? HandoffLimits.defaults() : limits;
        Instant ts = now == null ? Instant.now() : now;
        return env.inTransaction(() -> doCreate(env, input, effective, ts));
    }

    private static int doCreate(Env env, PageInput input, HandoffLimits limits,
                                Instant ts) throws Exception {
        String name = requireText(input.name(), "page name", 512);
        String checkpoint = requireChoice(input.checkpointKind(), "checkpoint kind",
                AiHandoffDefs.CHECKPOINT_KINDS);
        validateOperator(env, input.operatorUserId(), input.operatorIdentityId());
        Map<String, Object> creator = resolveCreator(env, input);
        validateTarget(env, input.targetModel(), input.targetResId());
        String expiresAt = validateExpiry(input.expiresAt(), ts);
        HandoffDocument.Info doc = HandoffDocument.validate(input.document(),
                input.documentFormat(), limits);
        String grant = HandoffJsonSchema.validateGrant(input.grantJson());
        String contract = HandoffJsonSchema.validateResultContract(input.resultContractJson());
        enforceActiveLimits(env, creator, input.operatorUserId(), limits);

        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("state", "draft");
        vals.put("operator_user_id", input.operatorUserId());
        vals.put("operator_identity_id", input.operatorIdentityId() > 0
                ? input.operatorIdentityId() : null);
        vals.putAll(creator);
        vals.put("checkpoint_kind", checkpoint);
        vals.put("target_model", blankToNull(input.targetModel()));
        vals.put("target_res_id", Math.max(0, input.targetResId()));
        vals.put("document", input.document());
        vals.put("document_format", doc.format());
        vals.put("document_bytes", doc.bytes());
        vals.put("version", 1);
        vals.put("content_hash", doc.hash());
        vals.put("grant_json", grant);
        vals.put("result_contract_json", contract);
        vals.put("token_hash", null);
        vals.put("delivery_ref_hash", null);
        vals.put("delivery_status", "pending");
        vals.put("delivered_at", null);
        vals.put("delivered_version", 0);
        vals.put("generation", env.reg.generation);
        vals.put("artifact_epoch", 0);
        vals.put("expires_at", expiresAt);
        vals.put("created_at", ts.toString());
        vals.put("updated_at", ts.toString());
        vals.put("published_at", null);
        vals.put("completed_at", null);
        vals.put("revoked_at", null);
        vals.put("expired_at", null);
        vals.put("content_cleaned_at", null);
        vals.put("revoke_reason", null);
        vals.put("result_json", null);
        vals.put("result_decision", null);
        vals.put("completed_by_uid", 0);
        int pageId = env.create(AiHandoffDefs.PAGE, vals);
        createVersion(env, pageId, 1, doc, input.document(), grant, contract, ts);
        appendAudit(env, pageId, 1, "created", "success", env.uid,
                input.operatorUserId(), null, null, null,
                auditExtra(vals, Map.of("checkpoint_kind", checkpoint,
                        "content_hash", doc.hash())), ts);
        if (input.operatorIdentityId() > 0) {
            Map<String, Object> identity = env.sudo().read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(input.operatorIdentityId()),
                    List.of("channel", "verification_method")).get(0);
            Map<String, Object> identityExtra = new LinkedHashMap<>();
            identityExtra.put("verification_method", identity.get("verification_method"));
            auditIdentityVerified(env, pageId, env.uid, "create",
                    str(identity.get("channel")), identityExtra, ts);
        }
        return pageId;
    }

    /** Appends a new immutable version; rejected after delivery and outside draft/published. */
    public static int update(Env env, int pageId, UpdateInput input) throws Exception {
        return update(env, pageId, input, HandoffLimits.defaults(), Instant.now());
    }

    public static int update(Env env, int pageId, UpdateInput input, HandoffLimits limits,
                             Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        if (input == null) throw new IllegalArgumentException("update input is required");
        HandoffLimits effective = limits == null ? HandoffLimits.defaults() : limits;
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> doUpdate(env, pageId, input, effective, ts));
        } catch (Exception e) {
            denied(env, pageId, env.uid, "update", e.getMessage(), ts);
            throw e;
        }
    }

    private static int doUpdate(Env env, int pageId, UpdateInput input, HandoffLimits limits,
                                Instant ts) throws Exception {
        Map<String, Object> row = loadPage(env, pageId);
        String state = str(row.get("state"));
        if (!"draft".equals(state) && !"published".equals(state))
            throw new IllegalArgumentException("handoff page is " + state + " and cannot be updated");
        int creatorUid = intOf(row.get("creator_uid"));
        if (env.uid != Env.SUPERUSER_ID && (creatorUid <= 0 || env.uid != creatorUid))
            throw new IllegalArgumentException("not authorized to update this handoff page");
        if (isDelivered(row))
            throw new IllegalArgumentException("handoff page content is frozen after delivery");
        String name = input.name() != null
                ? requireText(input.name(), "page name", 512) : str(row.get("name"));
        String document = input.document() != null ? input.document() : str(row.get("document"));
        String format = input.documentFormat() != null
                ? input.documentFormat() : str(row.get("document_format"));
        HandoffDocument.Info doc = HandoffDocument.validate(document, format, limits);
        String grant = input.grantJson() != null
                ? HandoffJsonSchema.validateGrant(input.grantJson())
                : HandoffJsonSchema.validateGrant(str(row.get("grant_json")));
        String contract = input.resultContractJson() != null
                ? HandoffJsonSchema.validateResultContract(input.resultContractJson())
                : HandoffJsonSchema.validateResultContract(str(row.get("result_contract_json")));
        int nextVersion = intOf(row.get("version")) + 1;
        createVersion(env, pageId, nextVersion, doc, document, grant, contract, ts);
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("name", name);
        upd.put("document", document);
        upd.put("document_format", doc.format());
        upd.put("document_bytes", doc.bytes());
        upd.put("version", nextVersion);
        upd.put("content_hash", doc.hash());
        upd.put("grant_json", grant);
        upd.put("result_contract_json", contract);
        upd.put("updated_at", ts.toString());
        env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
        appendAudit(env, pageId, nextVersion, "updated", "success", env.uid,
                intOf(row.get("operator_user_id")), null, null, null,
                auditExtra(row, Map.of("content_hash", doc.hash())), ts);
        return nextVersion;
    }

    /**
     * Replaces a delivered page with a new page instance (JAH-PAGE-001): the
     * replacement copies the previous page's bindings and contracts, is
     * published and re-delivered through
     * {@link HandoffDeliveryService#deliverToBoundOperator}, and the previous
     * page is revoked as replaced with its delivery references, page token,
     * exchange codes and Page Sessions invalidated. A failed re-delivery rolls
     * the whole replacement back so the previous page stays intact.
     */
    public static Map<String, Object> replace(Env env, int pageId, UpdateInput input,
                                              String channel, List<String> modes,
                                              String idempotencyKey, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        final UpdateInput effectiveInput = input == null
                ? new UpdateInput(null, null, null, null, null) : input;
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> doReplace(env, pageId, effectiveInput, channel,
                    modes, idempotencyKey, ts));
        } catch (Exception e) {
            denied(env, pageId, env.uid, "replace", e.getMessage(), ts);
            throw e;
        }
    }

    private static Map<String, Object> doReplace(Env env, int pageId, UpdateInput input,
                                                 String channel, List<String> modes,
                                                 String idempotencyKey, Instant ts)
            throws Exception {
        Env root = env.sudo();
        root.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
        Map<String, Object> row = loadPage(root, pageId);
        String state = str(row.get("state"));
        if (!"published".equals(state))
            throw new IllegalArgumentException("handoff page is " + state
                    + " and cannot be replaced");
        if (!isDelivered(row))
            throw new IllegalArgumentException(
                    "handoff page is not delivered and cannot be replaced");
        int creatorUid = intOf(row.get("creator_uid"));
        if (env.uid != Env.SUPERUSER_ID && (creatorUid <= 0 || env.uid != creatorUid))
            throw new IllegalArgumentException("not authorized to replace this handoff page");
        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > 256)
            throw new IllegalArgumentException("idempotency key is required");
        String expiry = blankToNull(str(row.get("expires_at")));
        if (expiry != null) {
            Instant due;
            try {
                due = Instant.parse(expiry);
            } catch (DateTimeException e) {
                throw new IllegalArgumentException("handoff page expiry timestamp is invalid");
            }
            if (!due.isAfter(ts))
                throw new IllegalArgumentException("handoff page is expired");
        }
        Map<String, Object> resolved = resolveVersion(root, row, pageId);
        String effectiveChannel = blankToNull(channel);
        List<String> effectiveModes = modes == null
                ? new ArrayList<>() : new ArrayList<>(modes);
        if (effectiveChannel == null || effectiveModes.isEmpty()) {
            Map<String, Object> latest = latestDelivery(root, pageId);
            if (latest != null) {
                if (effectiveChannel == null)
                    effectiveChannel = blankToNull(str(latest.get("channel")));
                if (effectiveModes.isEmpty())
                    effectiveModes = new ArrayList<>(
                            HandoffDeliveryService.parseModes(str(latest.get("modes"))));
            }
        }
        if (effectiveChannel == null)
            throw new IllegalArgumentException("delivery channel is required");
        if (effectiveModes.isEmpty()) effectiveModes.add("url");
        int operatorUid = intOf(row.get("operator_user_id"));
        int identityId = intOf(row.get("operator_identity_id"));
        PageInput pageInput = new PageInput(
                input.name() != null ? input.name() : str(row.get("name")),
                operatorUid, identityId,
                str(row.get("creator_kind")), creatorUid, str(row.get("creator_role")),
                intOf(row.get("creator_session_id")), intOf(row.get("creator_run_id")),
                intOf(row.get("owning_session_id")), intOf(row.get("owning_run_id")),
                intOf(row.get("owning_objective_id")), str(row.get("checkpoint_kind")),
                str(row.get("target_model")), intOf(row.get("target_res_id")),
                input.document() != null ? input.document() : str(resolved.get("document")),
                input.documentFormat() != null ? input.documentFormat()
                        : str(resolved.get("document_format")),
                input.grantJson() != null ? input.grantJson()
                        : str(resolved.get("grant_json")),
                input.resultContractJson() != null ? input.resultContractJson()
                        : str(resolved.get("result_contract_json")),
                expiry);
        int newId = createDraft(env, pageInput, HandoffLimits.defaults(), ts);
        root.write(AiHandoffDefs.PAGE, List.of(newId), Map.of("replaces_page_id", pageId));
        int prevVersion = resolveVersionNumber(row);
        revoke(env, pageId, "replaced", ts);
        root.write(AiHandoffDefs.PAGE, List.of(pageId), Map.of("delivery_status", "expired"));
        appendAudit(root, pageId, prevVersion, "replaced", "success", env.uid, operatorUid,
                effectiveChannel, effectiveModes.get(0), "replaced by page " + newId,
                auditExtra(row, Map.of("replacement_page_id", newId)), ts);
        appendAudit(root, newId, 1, "replaced", "success", env.uid, operatorUid,
                effectiveChannel, effectiveModes.get(0), "replaces page " + pageId,
                Map.of("replaces_page_id", pageId), ts);
        publish(env, newId, HandoffLimits.defaults(), ts);
        Map<String, Object> descriptor;
        try {
            descriptor = HandoffDeliveryService.deliverToBoundOperator(env, newId,
                    effectiveChannel, effectiveModes, idempotencyKey, ts);
        } catch (Exception e) {
            throw new IllegalArgumentException("replacement delivery failed");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page_id", newId);
        out.put("state", "published");
        out.put("version", 1);
        out.put("delivery_status", "delivered");
        out.put("delivery_ref", descriptor.get("delivery_ref"));
        out.put("replaces_page_id", pageId);
        out.put("previous_state", "revoked");
        return out;
    }

    private static Map<String, Object> latestDelivery(Env root, int pageId) throws Exception {
        if (root.reg.model(AiHandoffDefs.DELIVERY) == null) return null;
        List<Map<String, Object>> rows = root.searchRead(AiHandoffDefs.DELIVERY,
                Query.of().domain(List.of(List.of("page_id", "=", pageId)))
                        .order("id desc").limit(1),
                List.of("channel", "modes"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Publishes a draft page after revalidating operator binding, document and contracts. */
    public static void publish(Env env, int pageId) throws Exception {
        publish(env, pageId, HandoffLimits.defaults(), Instant.now());
    }

    public static void publish(Env env, int pageId, HandoffLimits limits,
                               Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        HandoffLimits effective = limits == null ? HandoffLimits.defaults() : limits;
        Instant ts = now == null ? Instant.now() : now;
        try {
            env.inTransaction(() -> {
                env.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> row = loadPage(env, pageId);
                String state = str(row.get("state"));
                if (!"draft".equals(state))
                    throw new IllegalArgumentException("handoff page is " + state
                            + " and cannot be published");
                int creatorUid = intOf(row.get("creator_uid"));
                if (env.uid != Env.SUPERUSER_ID && (creatorUid <= 0 || env.uid != creatorUid))
                    throw new IllegalArgumentException(
                            "not authorized to publish this handoff page");
                validateOperator(env, intOf(row.get("operator_user_id")),
                        intOf(row.get("operator_identity_id")));
                HandoffJsonSchema.validateGrant(str(row.get("grant_json")));
                HandoffJsonSchema.validateResultContract(str(row.get("result_contract_json")));
                HandoffDocument.validate(str(row.get("document")), str(row.get("document_format")),
                        effective);
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("state", "published");
                upd.put("published_at", ts.toString());
                upd.put("updated_at", ts.toString());
                env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                appendAudit(env, pageId, intOf(row.get("version")), "published", "success",
                        env.uid, intOf(row.get("operator_user_id")), null, null, null,
                        auditExtra(row, Map.of()), ts);
                return null;
            });
        } catch (Exception e) {
            denied(env, pageId, env.uid, "publish", e.getMessage(), ts);
            throw e;
        }
    }

    /**
     * Records a bound delivery to the operator, freezing the delivered version
     * (JAH-PAGE-001). Delivery reference, token and channel mechanics are added
     * by the delivery and link slices on top of this state transition.
     */
    public static void markDelivered(Env env, int pageId, String channel, Instant now)
            throws Exception {
        Objects.requireNonNull(env, "env");
        Instant ts = now == null ? Instant.now() : now;
        try {
            env.inTransaction(() -> {
                env.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> row = loadPage(env, pageId);
                String state = str(row.get("state"));
                if (!"published".equals(state))
                    throw new IllegalArgumentException("handoff page is " + state
                            + " and cannot be delivered");
                int operatorUid = intOf(row.get("operator_user_id"));
                if (env.uid != Env.SUPERUSER_ID && env.uid != operatorUid
                        && env.uid != intOf(row.get("creator_uid")))
                    throw new IllegalArgumentException(
                            "not authorized to deliver this handoff page");
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("delivered_at", ts.toString());
                upd.put("delivered_version", intOf(row.get("version")));
                upd.put("delivery_status", "delivered");
                upd.put("updated_at", ts.toString());
                env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                appendAudit(env, pageId, intOf(row.get("version")), "delivered", "success",
                        env.uid, operatorUid, blankToNull(channel), "url", null, Map.of(), ts);
                return null;
            });
        } catch (Exception e) {
            denied(env, pageId, env.uid, "deliver", e.getMessage(), ts);
            throw e;
        }
    }

    /**
     * Completes a published page as its bound operator: validates the result
     * contract, records the immutable result and audits completion atomically.
     */
    public static Map<String, Object> complete(Env env, int pageId,
                                               Map<String, Object> payload) throws Exception {
        return complete(env, pageId, payload, Instant.now());
    }

    public static Map<String, Object> complete(Env env, int pageId, Map<String, Object> payload,
                                               Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        Instant ts = now == null ? Instant.now() : now;
        try {
            return env.inTransaction(() -> {
                env.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> row = loadPage(env, pageId);
                int operatorUid = intOf(row.get("operator_user_id"));
                if (env.uid != operatorUid)
                    throw new IllegalArgumentException("handoff page is not available");
                try {
                    validateOperator(env.sudo(), operatorUid,
                            intOf(row.get("operator_identity_id")));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("handoff page is not available");
                }
                String state = str(row.get("state"));
                if ("completed".equals(state))
                    throw new IllegalArgumentException("handoff page is already completed");
                if (!"published".equals(state))
                    throw new IllegalArgumentException("handoff page is not published");
                if (payload == null)
                    throw new IllegalArgumentException("completion payload is required");
                Map<String, Object> resolved = resolveVersion(env, row, pageId);
                int resolvedVersion = intOf(resolved.get("version"));
                HandoffJsonSchema.validateCompletion(
                        str(resolved.get("result_contract_json")), payload);
                String decision = validateDecision(str(row.get("checkpoint_kind")), payload);
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("state", "completed");
                upd.put("result_json", Json.stringify(payload));
                upd.put("result_decision", decision);
                upd.put("completed_at", ts.toString());
                upd.put("completed_by_uid", env.uid);
                upd.put("updated_at", ts.toString());
                upd.put("delivery_ref_hash", null);
                upd.put("artifact_epoch", intOf(row.get("artifact_epoch")) + 1);
                env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                HandoffPageSessionService.revokeExchangesForPage(env, pageId, ts);
                HandoffDeliveryService.revokeDeliveriesForPage(env, pageId, ts);
                Map<String, Object> outboxRow = new LinkedHashMap<>(row);
                outboxRow.put("version", resolvedVersion);
                HandoffResultOutboxService.enqueueResult(env, outboxRow, payload, decision, ts);
                Map<String, Object> extra = new LinkedHashMap<>();
                if (decision != null) extra.put("decision", decision);
                appendAudit(env, pageId, resolvedVersion, "completed", "success",
                        env.uid, operatorUid, null, null, null, extra, ts);
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("page_id", pageId);
                out.put("state", "completed");
                out.put("version", resolvedVersion);
                out.put("decision", decision);
                out.put("completed_at", ts.toString());
                return out;
            });
        } catch (Exception e) {
            denied(env, pageId, env.uid, "complete", e.getMessage(), ts);
            throw e;
        }
    }

    /**
     * Returns the immutable Read-only Receipt to the bound operator (or an
     * authorized system component) and audits the access.
     */
    public static Map<String, Object> receipt(Env env, int pageId) throws Exception {
        return receipt(env, pageId, Instant.now());
    }

    public static Map<String, Object> receipt(Env env, int pageId, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        Instant ts = now == null ? Instant.now() : now;
        if (pageId <= 0 || env.reg.model(AiHandoffDefs.PAGE) == null
                || !env.recordExists(AiHandoffDefs.PAGE, pageId))
            throw new IllegalArgumentException("handoff page is not available");
        Map<String, Object> row = loadPage(env, pageId);
        int operatorUid = intOf(row.get("operator_user_id"));
        if (env.uid != operatorUid && env.uid != Env.SUPERUSER_ID) {
            denied(env, pageId, env.uid, "receipt", "operator mismatch", ts);
            throw new IllegalArgumentException("handoff page is not available");
        }
        try {
            validateOperator(env.sudo(), operatorUid,
                    intOf(row.get("operator_identity_id")));
        } catch (IllegalArgumentException e) {
            denied(env, pageId, env.uid, "receipt", "operator binding is unavailable", ts);
            throw new IllegalArgumentException("handoff page is not available");
        }
        if (!"completed".equals(str(row.get("state")))) {
            denied(env, pageId, env.uid, "receipt", "page is not completed", ts);
            throw new IllegalArgumentException("handoff page is not completed");
        }
        String cleaned = str(row.get("content_cleaned_at"));
        if (cleaned != null && !cleaned.isBlank()) {
            denied(env, pageId, env.uid, "receipt", "receipt content was removed by retention cleanup",
                    ts);
            throw new IllegalArgumentException("handoff page receipt is no longer available");
        }
        Map<String, Object> resolved = resolveVersion(env, row, pageId);
        int resolvedVersion = intOf(resolved.get("version"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page_id", pageId);
        out.put("name", row.get("name"));
        out.put("state", "completed");
        out.put("version", resolvedVersion);
        out.put("document", resolved.get("document"));
        out.put("document_format", resolved.get("document_format"));
        out.put("content_hash", resolved.get("content_hash"));
        out.put("result", parseJsonOrNull(str(row.get("result_json"))));
        out.put("result_decision", row.get("result_decision"));
        out.put("operator_user_id", operatorUid);
        out.put("operator_identity_id", row.get("operator_identity_id"));
        out.put("operator_name", operatorName(env, operatorUid));
        out.put("completed_at", row.get("completed_at"));
        out.put("completed_by_uid", intOf(row.get("completed_by_uid")));
        out.put("checkpoint_kind", row.get("checkpoint_kind"));
        out.put("target_model", row.get("target_model"));
        out.put("target_res_id", intOf(row.get("target_res_id")));
        appendAudit(env, pageId, resolvedVersion, "receipt.opened", "success",
                env.uid, operatorUid, null, null, null, Map.of(), ts);
        return out;
    }

    /** Revokes a draft or published page; invalidates token, delivery reference and sessions. */
    public static void revoke(Env env, int pageId, String reason) throws Exception {
        revoke(env, pageId, reason, Instant.now());
    }

    public static void revoke(Env env, int pageId, String reason, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        Instant ts = now == null ? Instant.now() : now;
        try {
            env.inTransaction(() -> {
                env.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> row = loadPage(env, pageId);
                String state = str(row.get("state"));
                if ("completed".equals(state))
                    throw new IllegalArgumentException(
                            "completed handoff page cannot be revoked");
                if ("revoked".equals(state) || "expired".equals(state))
                    throw new IllegalArgumentException("handoff page is already " + state);
                int operatorUid = intOf(row.get("operator_user_id"));
                int creatorUid = intOf(row.get("creator_uid"));
                boolean allowed = env.uid == Env.SUPERUSER_ID || env.uid == operatorUid
                        || (creatorUid > 0 && env.uid == creatorUid);
                if (!allowed)
                    throw new IllegalArgumentException("not authorized to revoke this handoff page");
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("state", "revoked");
                upd.put("revoked_at", ts.toString());
                upd.put("revoke_reason", reason);
                upd.put("updated_at", ts.toString());
                upd.put("token_hash", null);
                upd.put("token_expires_at", null);
                upd.put("delivery_ref_hash", null);
                upd.put("artifact_epoch", intOf(row.get("artifact_epoch")) + 1);
                env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                HandoffPageSessionService.revokeSessionsForPage(env, pageId, "revoked", ts);
                HandoffPageSessionService.revokeExchangesForPage(env, pageId, ts);
                HandoffDeliveryService.revokeDeliveriesForPage(env, pageId, ts);
                HandoffResultOutboxService.enqueueTermination(env, row, "revoked", reason, ts);
                appendAudit(env, pageId, intOf(row.get("version")), "revoked", "success",
                        env.uid, operatorUid, null, null, reason,
                        auditExtra(row, Map.of()), ts);
                return null;
            });
        } catch (Exception e) {
            denied(env, pageId, env.uid, "revoke", e.getMessage(), ts);
            throw e;
        }
    }

    /** Expires a draft or published page whose expiry timestamp has been reached. */
    public static void expire(Env env, int pageId, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        if (env.uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException("page expiry requires a system environment");
        Instant ts = now == null ? Instant.now() : now;
        try {
            env.inTransaction(() -> {
                env.lockRows(AiHandoffDefs.PAGE, List.of(pageId));
                Map<String, Object> row = loadPage(env, pageId);
                String state = str(row.get("state"));
                if ("completed".equals(state))
                    throw new IllegalArgumentException(
                            "completed handoff page cannot expire");
                if ("revoked".equals(state) || "expired".equals(state))
                    throw new IllegalArgumentException("handoff page is already " + state);
                String raw = str(row.get("expires_at"));
                Instant due;
                try {
                    due = raw == null || raw.isBlank() ? null : Instant.parse(raw);
                } catch (DateTimeException e) {
                    throw new IllegalArgumentException("handoff page expiry timestamp is invalid");
                }
                if (due == null)
                    throw new IllegalArgumentException("handoff page has no expiry timestamp");
                if (due.isAfter(ts))
                    throw new IllegalArgumentException("handoff page has not expired yet");
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("state", "expired");
                upd.put("expired_at", ts.toString());
                upd.put("updated_at", ts.toString());
                upd.put("token_hash", null);
                upd.put("token_expires_at", null);
                upd.put("delivery_ref_hash", null);
                upd.put("artifact_epoch", intOf(row.get("artifact_epoch")) + 1);
                env.write(AiHandoffDefs.PAGE, List.of(pageId), upd);
                HandoffPageSessionService.revokeSessionsForPage(env, pageId, "expired", ts);
                HandoffPageSessionService.revokeExchangesForPage(env, pageId, ts);
                HandoffDeliveryService.revokeDeliveriesForPage(env, pageId, ts);
                HandoffResultOutboxService.enqueueTermination(env, row, "expired",
                        "expiry timestamp reached", ts);
                appendAudit(env, pageId, intOf(row.get("version")), "expired", "success",
                        env.uid, intOf(row.get("operator_user_id")), null, null,
                        "expiry timestamp reached", Map.of(), ts);
                return null;
            });
        } catch (Exception e) {
            denied(env, pageId, env.uid, "expire", e.getMessage(), ts);
            throw e;
        }
    }

    /** Expires every draft or published page whose expiry timestamp is due; returns the count. */
    public static int expireDue(Env env, Instant now) throws Exception {
        Objects.requireNonNull(env, "env");
        if (env.uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException("page expiry requires a system environment");
        Instant ts = now == null ? Instant.now() : now;
        List<Integer> candidates = env.search(AiHandoffDefs.PAGE,
                List.of(List.of("state", "in", List.of("draft", "published"))));
        int expired = 0;
        for (int id : candidates) {
            Map<String, Object> row = loadPage(env, id);
            String raw = str(row.get("expires_at"));
            if (raw == null || raw.isBlank()) continue;
            Instant due;
            try {
                due = Instant.parse(raw);
            } catch (DateTimeException e) {
                continue;
            }
            if (due.isAfter(ts)) continue;
            expire(env, id, ts);
            expired++;
        }
        return expired;
    }

    /**
     * Removes page content, immutable versions and receipts past the content
     * retention window and prunes audit events past the audit retention window
     * with audited deletion (JAH-PAGE-005, JAH-AUDIT-001).
     */
    public static CleanupResult cleanupRetention(Env env, Instant now) throws Exception {
        return cleanupRetention(env, now, HandoffLimits.defaults());
    }

    public static CleanupResult cleanupRetention(Env env, Instant now, HandoffLimits limits)
            throws Exception {
        Objects.requireNonNull(env, "env");
        if (env.uid != Env.SUPERUSER_ID)
            throw new IllegalArgumentException("retention cleanup requires a system environment");
        HandoffLimits effective = limits == null ? HandoffLimits.defaults() : limits;
        Instant ts = now == null ? Instant.now() : now;
        return env.inTransaction(() -> {
            int pagesCleaned = 0;
            int versionsDeleted = 0;
            int auditPruned = 0;
            Instant contentCutoff = ts.minus(effective.contentRetention());
            List<Integer> terminal = env.search(AiHandoffDefs.PAGE,
                    List.of(List.of("state", "in", List.of("completed", "revoked", "expired"))));
            for (int id : terminal) {
                Map<String, Object> row = loadPage(env, id);
                String cleaned = str(row.get("content_cleaned_at"));
                if (cleaned != null && !cleaned.isBlank()) continue;
                String state = str(row.get("state"));
                String terminalAt = switch (state) {
                    case "completed" -> str(row.get("completed_at"));
                    case "revoked" -> str(row.get("revoked_at"));
                    default -> str(row.get("expired_at"));
                };
                if (terminalAt == null || terminalAt.isBlank()) terminalAt = str(row.get("created_at"));
                Instant at;
                try {
                    at = terminalAt == null || terminalAt.isBlank() ? null : Instant.parse(terminalAt);
                } catch (DateTimeException e) {
                    at = null;
                }
                if (at == null || at.isAfter(contentCutoff)) continue;
                List<Integer> versionIds = env.search(AiHandoffDefs.VERSION,
                        List.of(List.of("page_id", "=", id)));
                if (!versionIds.isEmpty()) {
                    env.sudo().unlink(AiHandoffDefs.VERSION, versionIds, true);
                    versionsDeleted += versionIds.size();
                }
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("document", "");
                upd.put("grant_json", "");
                upd.put("result_contract_json", "");
                upd.put("result_json", "");
                upd.put("result_decision", null);
                upd.put("content_cleaned_at", ts.toString());
                upd.put("updated_at", ts.toString());
                upd.put("token_hash", null);
                upd.put("token_expires_at", null);
                upd.put("delivery_ref_hash", null);
                env.write(AiHandoffDefs.PAGE, List.of(id), upd);
                appendAudit(env, id, intOf(row.get("version")), "deleted", "success", env.uid,
                        intOf(row.get("operator_user_id")), null, null, "retention cleanup",
                        Map.of(), ts);
                pagesCleaned++;
            }
            Instant auditCutoff = ts.minus(effective.auditRetention());
            List<Integer> auditIds = env.search(AiHandoffDefs.AUDIT,
                    List.of(List.of("event_time", "<", auditCutoff.toString())));
            if (!auditIds.isEmpty()) {
                Map<Integer, Integer> countsByPage = new LinkedHashMap<>();
                for (int aid : auditIds) {
                    List<Map<String, Object>> rows = env.read(AiHandoffDefs.AUDIT,
                            List.of(aid), List.of("page_id"));
                    if (rows.isEmpty()) continue;
                    int pid = intOf(rows.get(0).get("page_id"));
                    countsByPage.merge(pid, 1, Integer::sum);
                }
                for (Map.Entry<Integer, Integer> entry : countsByPage.entrySet()) {
                    int pid = entry.getKey();
                    if (!env.recordExists(AiHandoffDefs.PAGE, pid)) continue;
                    Map<String, Object> prow = loadPage(env, pid);
                    appendAudit(env, pid, intOf(prow.get("version")), "audit.pruned", "success",
                            env.uid, intOf(prow.get("operator_user_id")), null, null,
                            "retention cleanup", Map.of("pruned_events", entry.getValue()), ts);
                }
                env.sudo().unlink(AiHandoffDefs.AUDIT, auditIds, true);
                auditPruned = auditIds.size();
            }
            return new CleanupResult(pagesCleaned, versionsDeleted, auditPruned);
        });
    }

    /**
     * Appends one append-only CloudEvents 1.0 audit event (JAH-AUDIT-001). Data
     * carries only safe metadata; callers never pass tokens, session secrets,
     * bearer tokens, exchange codes or protected field values.
     */
    /** Records an identity verification event on a page audit trail without secrets. */
    static void auditIdentityVerified(Env env, int pageId, int actorUid, String operation,
                                      String channel, Map<String, Object> extra, Instant now) {
        appendIdentityAudit(env, pageId, true, actorUid, operation, channel, null, extra, now);
    }

    /** Records an identity rejection event on a page audit trail without secrets. */
    static void auditIdentityRejection(Env env, int pageId, int actorUid, String operation,
                                       String channel, String reason, Instant now) {
        appendIdentityAudit(env, pageId, false, actorUid, operation, channel, reason, null, now);
    }

    /**
     * Fans an identity verification or rejection outcome out to every page
     * bound to the affected external identity, or to the operator when no
     * identity is known.
     */
    static void auditIdentityOutcome(Env env, int identityId, int operatorUid, boolean verified,
                                     String channel, int actorUid, String reason,
                                     Map<String, Object> extra, Instant now) {
        try {
            Env root = env == null ? null : env.sudo();
            if (root == null || root.reg.model(AiHandoffDefs.PAGE) == null
                    || root.reg.model(AiHandoffDefs.AUDIT) == null) return;
            List<Integer> pages;
            if (identityId > 0)
                pages = root.search(AiHandoffDefs.PAGE,
                        List.of(List.of("operator_identity_id", "=", identityId)));
            else if (operatorUid > 0)
                pages = root.search(AiHandoffDefs.PAGE,
                        List.of(List.of("operator_user_id", "=", operatorUid)));
            else return;
            for (int pageId : pages) {
                if (verified)
                    appendIdentityAudit(env, pageId, true, actorUid, null, channel, null,
                            extra, now);
                else
                    appendIdentityAudit(env, pageId, false, actorUid, null, channel, reason,
                            extra, now);
            }
        } catch (Exception ignored) {
            // Identity audit must not mask the verification decision.
        }
    }

    private static void appendIdentityAudit(Env env, int pageId, boolean verified, int actorUid,
                                            String operation, String channel, String reason,
                                            Map<String, Object> extra, Instant now) {
        try {
            Env root = env == null ? null : env.sudo();
            if (root == null || pageId <= 0 || root.reg.model(AiHandoffDefs.PAGE) == null
                    || root.reg.model(AiHandoffDefs.AUDIT) == null
                    || !root.recordExists(AiHandoffDefs.PAGE, pageId)) return;
            Map<String, Object> page = loadPage(root, pageId);
            int identityId = intOf(page.get("operator_identity_id"));
            if (identityId <= 0) return;
            String ch = channel;
            if ((ch == null || ch.isBlank())
                    && root.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) != null
                    && root.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, identityId)) {
                ch = str(root.read(AiHandoffDefs.EXTERNAL_IDENTITY, List.of(identityId),
                        List.of("channel")).get(0).get("channel"));
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("identity_id", identityId);
            if (operation != null) data.put("operation", operation);
            if (extra != null)
                for (Map.Entry<String, Object> entry : extra.entrySet())
                    if (entry.getKey() != null && entry.getValue() != null
                            && !"identity_id".equals(entry.getKey()))
                        data.put(entry.getKey(), entry.getValue());
            String eventType = verified ? "identity.verified" : "identity.rejected";
            String outcome = verified ? "success" : "denied";
            appendAudit(root, pageId, intOf(page.get("version")), eventType, outcome, actorUid,
                    intOf(page.get("operator_user_id")), ch, null,
                    verified || reason == null ? null
                            : HandoffPageRuntime.safeDetail(reason,
                                    "identity verification denied"),
                    data, now);
        } catch (Exception ignored) {
            // Identity audit must not mask the original decision.
        }
    }

    public static int appendAudit(Env env, int pageId, int pageVersion, String eventType,
                                  String outcome, int actorUid, int operatorUid,
                                  String channel, String deliveryMode, String reason,
                                  Map<String, Object> extra, Instant now) throws Exception {
        Instant ts = now == null ? Instant.now() : now;
        String eventId = UUID.randomUUID().toString();
        String subject = "page:" + pageId + ":v" + pageVersion;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("page_id", pageId);
        data.put("page_version", pageVersion);
        data.put("event_type", eventType);
        data.put("actor_uid", actorUid);
        data.put("operator_uid", operatorUid);
        data.put("outcome", outcome);
        if (channel != null) data.put("channel", channel);
        if (deliveryMode != null) data.put("delivery_mode", deliveryMode);
        if (reason != null) data.put("reason", reason);
        if (extra != null)
            for (Map.Entry<String, Object> entry : extra.entrySet())
                if (entry.getKey() != null && entry.getValue() != null)
                    data.put(entry.getKey(), entry.getValue());
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("page_id", pageId);
        vals.put("page_version", pageVersion);
        vals.put("event_type", eventType);
        vals.put("specversion", "1.0");
        vals.put("event_id", eventId);
        vals.put("source", EVENT_SOURCE);
        vals.put("type", EVENT_TYPE_PREFIX + eventType);
        vals.put("subject", subject);
        vals.put("event_time", ts.toString());
        vals.put("data_json", Json.stringify(data));
        vals.put("actor_uid", actorUid);
        vals.put("operator_uid", operatorUid);
        vals.put("channel", channel);
        vals.put("delivery_mode", deliveryMode);
        vals.put("outcome", outcome);
        vals.put("reason", reason);
        return env.create(AiHandoffDefs.AUDIT, vals);
    }

    private static int createVersion(Env env, int pageId, int version, HandoffDocument.Info doc,
                                     String document, String grant, String contract,
                                     Instant ts) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("page_id", pageId);
        vals.put("version", version);
        vals.put("document", document);
        vals.put("document_format", doc.format());
        vals.put("document_bytes", doc.bytes());
        vals.put("content_hash", doc.hash());
        vals.put("grant_json", grant);
        vals.put("result_contract_json", contract);
        vals.put("created_at", ts.toString());
        vals.put("created_uid", env.uid);
        return env.create(AiHandoffDefs.VERSION, vals);
    }

    private static Map<String, Object> resolveCreator(Env env, PageInput input) {
        String kind = input.creatorKind() == null || input.creatorKind().isBlank()
                ? "system" : input.creatorKind();
        if (!AiHandoffDefs.CREATOR_KINDS.contains(kind))
            throw new IllegalArgumentException("invalid creator kind: " + kind);
        int uid = input.creatorUid();
        String role = blankToNull(input.creatorRole());
        int sessionId = Math.max(0, input.creatorSessionId());
        int runId = Math.max(0, input.creatorRunId());
        switch (kind) {
            case "user" -> {
                if (uid <= 0) uid = env.uid;
                if (!env.recordExists("res.users", uid))
                    throw new IllegalArgumentException("creator user is missing: " + uid);
            }
            case "agent_role" -> {
                if (role == null)
                    throw new IllegalArgumentException("agent role creator requires creator_role");
            }
            case "agent_session" -> {
                if (sessionId <= 0)
                    throw new IllegalArgumentException(
                            "agent session creator requires creator_session_id");
                requireRecordIfModel(env, "ai.agent.session", sessionId, "creator agent session");
            }
            case "agent_run" -> {
                if (runId <= 0)
                    throw new IllegalArgumentException("agent run creator requires creator_run_id");
                requireRecordIfModel(env, "ai.agent.run", runId, "creator agent run");
            }
            case "system" -> {
                if (uid <= 0) uid = env.uid;
            }
            default -> throw new IllegalArgumentException("invalid creator kind: " + kind);
        }
        if (input.owningSessionId() > 0)
            requireRecordIfModel(env, "ai.agent.session", input.owningSessionId(),
                    "owning agent session");
        if (input.owningRunId() > 0)
            requireRecordIfModel(env, "ai.agent.run", input.owningRunId(), "owning agent run");
        if (input.owningObjectiveId() > 0)
            requireRecordIfModel(env, "ai.agent.objective", input.owningObjectiveId(),
                    "owning agent objective");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("creator_kind", kind);
        out.put("creator_uid", uid);
        out.put("creator_role", role);
        out.put("creator_session_id", sessionId);
        out.put("creator_run_id", runId);
        out.put("owning_session_id", Math.max(0, input.owningSessionId()));
        out.put("owning_run_id", Math.max(0, input.owningRunId()));
        out.put("owning_objective_id", Math.max(0, input.owningObjectiveId()));
        return out;
    }

    static Map<String, Object> creatorAudit(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        String kind = blankToNull(str(row.get("creator_kind")));
        if (kind != null) out.put("creator_kind", kind);
        int uid = intOf(row.get("creator_uid"));
        if (uid > 0) out.put("creator_uid", uid);
        String role = blankToNull(str(row.get("creator_role")));
        if (role != null) out.put("creator_role", role);
        int sessionId = intOf(row.get("creator_session_id"));
        if (sessionId > 0) out.put("creator_session_id", sessionId);
        int runId = intOf(row.get("creator_run_id"));
        if (runId > 0) out.put("creator_run_id", runId);
        return out;
    }

    static Map<String, Object> auditExtra(Map<String, Object> creatorSource,
                                          Map<String, Object> extra) {
        Map<String, Object> out = new LinkedHashMap<>(creatorAudit(creatorSource));
        if (extra != null) out.putAll(extra);
        return out;
    }

    static void validateOperator(Env env, int operatorUserId, int operatorIdentityId) {
        if (operatorUserId <= 0)
            throw new IllegalArgumentException("bound operator is required");
        if (!env.recordExists("res.users", operatorUserId))
            throw new IllegalArgumentException("bound operator is missing or inactive");
        if (Boolean.FALSE.equals(env.read("res.users", operatorUserId, "active")))
            throw new IllegalArgumentException("bound operator is inactive");
        Object loginRaw = env.read("res.users", operatorUserId, "login");
        String login = loginRaw == null ? "" : String.valueOf(loginRaw);
        if (login.startsWith("agent."))
            throw new IllegalArgumentException(
                    "bound operator must not be an agent principal");
        if (login.startsWith(HandoffIdentityService.SHADOW_LOGIN_PREFIX)) {
            Object password = env.read("res.users", operatorUserId, "password");
            if (password != null && !String.valueOf(password).isBlank())
                throw new IllegalArgumentException(
                        "bound operator principal must not allow interactive login");
        }
        if (operatorIdentityId > 0) {
            if (env.reg.model(AiHandoffDefs.EXTERNAL_IDENTITY) == null
                    || !env.recordExists(AiHandoffDefs.EXTERNAL_IDENTITY, operatorIdentityId))
                throw new IllegalArgumentException(
                        "bound external identity is missing or unverified");
            Map<String, Object> identity = env.read(AiHandoffDefs.EXTERNAL_IDENTITY,
                    List.of(operatorIdentityId),
                    List.of("active", "verified_at", "operator_user_id")).get(0);
            if (Boolean.FALSE.equals(identity.get("active")))
                throw new IllegalArgumentException(
                        "bound external identity is inactive or revoked");
            Object verifiedAt = identity.get("verified_at");
            if (verifiedAt == null || String.valueOf(verifiedAt).isBlank())
                throw new IllegalArgumentException(
                        "bound external identity is not verified");
            if (intOf(identity.get("operator_user_id")) != operatorUserId)
                throw new IllegalArgumentException(
                        "bound external identity does not map to the bound operator");
        }
    }

    private static void validateTarget(Env env, String targetModel, int targetResId) {
        String model = blankToNull(targetModel);
        if (targetResId < 0)
            throw new IllegalArgumentException("target record id must not be negative");
        if (model == null) {
            if (targetResId > 0)
                throw new IllegalArgumentException("target record requires a target model");
            return;
        }
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel)
            throw new IllegalArgumentException("unknown target model: " + model);
        if (targetResId > 0 && !env.recordExists(model, targetResId))
            throw new IllegalArgumentException(
                    "missing target record " + model + "#" + targetResId);
    }

    private static String validateExpiry(String expiresAt, Instant now) {
        String raw = blankToNull(expiresAt);
        if (raw == null) return null;
        Instant parsed;
        try {
            parsed = Instant.parse(raw.trim());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("invalid page expiry timestamp: " + expiresAt);
        }
        if (!parsed.isAfter(now))
            throw new IllegalArgumentException("page expiry must be in the future");
        return parsed.toString();
    }

    private static void enforceActiveLimits(Env env, Map<String, Object> creator,
                                            int operatorUserId, HandoffLimits limits)
            throws Exception {
        List<Object> active = List.of(List.of("state", "in", List.of("draft", "published")));
        String kind = String.valueOf(creator.get("creator_kind"));
        List<Object> creatorDomain = new ArrayList<>(active);
        creatorDomain.add(List.of("creator_kind", "=", kind));
        switch (kind) {
            case "user", "system" ->
                    creatorDomain.add(List.of("creator_uid", "=", creator.get("creator_uid")));
            case "agent_role" ->
                    creatorDomain.add(List.of("creator_role", "=", creator.get("creator_role")));
            case "agent_session" ->
                    creatorDomain.add(List.of("creator_session_id", "=",
                            creator.get("creator_session_id")));
            case "agent_run" ->
                    creatorDomain.add(List.of("creator_run_id", "=", creator.get("creator_run_id")));
            default -> { }
        }
        if (env.search(AiHandoffDefs.PAGE, creatorDomain).size()
                >= limits.maxActivePagesPerCreator())
            throw new IllegalArgumentException("active handoff page limit reached for creator");
        List<Object> operatorDomain = new ArrayList<>(active);
        operatorDomain.add(List.of("operator_user_id", "=", operatorUserId));
        if (env.search(AiHandoffDefs.PAGE, operatorDomain).size()
                >= limits.maxActivePagesPerOperator())
            throw new IllegalArgumentException("active handoff page limit reached for operator");
    }

    /** Resolves the Page Version a Page Link addresses: the delivered version, or the latest published version before delivery. */
    static int resolveVersionNumber(Map<String, Object> page) {
        int delivered = intOf(page.get("delivered_version"));
        return delivered > 0 ? delivered : intOf(page.get("version"));
    }

    /**
     * Returns a page view whose document, format, content hash, grant and result
     * contract come from the immutable version row for the resolved version
     * (JAH-PAGE-001); falls back to the page row when the version row is absent.
     */
    static Map<String, Object> resolveVersion(Env env, Map<String, Object> page, int pageId) {
        Map<String, Object> merged = new LinkedHashMap<>(page);
        int version = resolveVersionNumber(page);
        merged.put("version", version);
        try {
            Env root = env == null ? null : env.sudo();
            if (root != null && root.reg.model(AiHandoffDefs.VERSION) != null) {
                List<Integer> ids = root.search(AiHandoffDefs.VERSION, List.of(
                        List.of("page_id", "=", pageId),
                        List.of("version", "=", version)));
                if (!ids.isEmpty()) {
                    Map<String, Object> row = root.read(AiHandoffDefs.VERSION,
                            List.of(ids.get(0)), List.of("version", "document",
                                    "document_format", "document_bytes", "content_hash",
                                    "grant_json", "result_contract_json")).get(0);
                    for (String key : List.of("document", "document_format",
                            "document_bytes", "content_hash", "grant_json",
                            "result_contract_json"))
                        if (row.get(key) != null) merged.put(key, row.get(key));
                }
            }
        } catch (Exception ignored) {
            // Resolution falls back to the page row when the immutable version is unavailable.
        }
        return merged;
    }

    static Map<String, Object> loadPage(Env env, int pageId) {
        if (pageId <= 0 || env.reg.model(AiHandoffDefs.PAGE) == null
                || !env.recordExists(AiHandoffDefs.PAGE, pageId))
            throw new IllegalArgumentException("handoff page is not available");
        List<Map<String, Object>> rows = env.read(AiHandoffDefs.PAGE, List.of(pageId),
                PAGE_FIELDS);
        if (rows.isEmpty())
            throw new IllegalArgumentException("handoff page is not available");
        return rows.get(0);
    }

    private static boolean isDelivered(Map<String, Object> row) {
        Object deliveredAt = row.get("delivered_at");
        return (deliveredAt != null && !String.valueOf(deliveredAt).isBlank())
                || intOf(row.get("delivered_version")) > 0;
    }

    private static String validateDecision(String checkpointKind, Map<String, Object> payload) {
        Object raw = payload.get("decision");
        if (raw != null && !(raw instanceof String))
            throw new IllegalArgumentException("decision must be a string");
        String decision = raw == null ? null : String.valueOf(raw);
        switch (checkpointKind == null ? "" : checkpointKind) {
            case "approval" -> {
                if (decision == null || !APPROVAL_DECISIONS.contains(decision))
                    throw new IllegalArgumentException(
                            "approval decision must be approve, revise or reject");
            }
            case "confirmation" -> {
                if (decision == null || !CONFIRMATION_DECISIONS.contains(decision))
                    throw new IllegalArgumentException(
                            "confirmation decision must be confirm or cancel");
            }
            default -> { }
        }
        return decision;
    }

    static void denied(Env env, int pageId, int actorUid, String operation,
                               String reason, Instant now) {
        try {
            if (pageId <= 0 || env.reg.model(AiHandoffDefs.PAGE) == null
                    || !env.recordExists(AiHandoffDefs.PAGE, pageId)) return;
            Map<String, Object> row = loadPage(env, pageId);
            appendAudit(env, pageId, intOf(row.get("version")), "access.denied", "denied",
                    actorUid, intOf(row.get("operator_user_id")), null, null, reason,
                    auditExtra(row, Map.of("operation", operation)), now);
        } catch (Exception ignored) {
            // Denied auditing must not mask the original failure.
        }
    }

    private static String operatorName(Env env, int operatorUid) {
        try {
            if (!env.recordExists("res.users", operatorUid)) return null;
            Object name = env.read("res.users", operatorUid, "name");
            return name == null ? null : String.valueOf(name);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void requireRecordIfModel(Env env, String model, int id, String label) {
        if (env.reg.model(model) == null) return;
        if (!env.recordExists(model, id))
            throw new IllegalArgumentException(label + " is missing: " + id);
    }

    private static String requireText(String value, String label, int maxLength) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(label + " is required");
        String trimmed = value.trim();
        if (trimmed.length() > maxLength)
            throw new IllegalArgumentException(label + " exceeds " + maxLength + " characters");
        return trimmed;
    }

    private static String requireChoice(String value, String label, List<String> choices) {
        if (value == null || value.isBlank())
            throw new IllegalArgumentException(label + " is required");
        if (!choices.contains(value))
            throw new IllegalArgumentException("invalid " + label + ": " + value);
        return value;
    }

    static String blankToNull(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    static int intOf(Object raw) {
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof List<?> list)
            for (Object item : list)
                if (item instanceof Number n) return n.intValue();
        return 0;
    }

    private static int intVal(Object raw) {
        if (raw == null) return 0;
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof List<?> list && !list.isEmpty()) {
            for (Object item : list)
                if (item instanceof Number n) return n.intValue();
            return 0;
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static Object parseJsonOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Json.parse(raw);
        } catch (RuntimeException e) {
            return raw;
        }
    }
}
