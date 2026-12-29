package jodoo.addons.ai.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/**
 * Odoo-style {@code ai} addon models for Agent Handoff Pages per
 * {@code docs/AGENT-HANDOFF-PAGE-SPEC.md}: the persisted page record, its
 * immutable content versions, its append-only CloudEvents audit trail and the
 * external identity records that map verified channel identities to Operator
 * Principals. All reads and writes go through the caller's {@code Env}.
 */
public final class AiHandoffDefs {
    public static final String PAGE = "ai.agent.handoff_page";
    public static final String VERSION = "ai.agent.handoff_page.version";
    public static final String AUDIT = "ai.agent.handoff_page.audit";
    public static final String EXTERNAL_IDENTITY = "ai.agent.external_identity";
    public static final String SESSION = "ai.agent.handoff_page.session";
    public static final String EXCHANGE = "ai.agent.handoff_page.exchange";
    public static final String DELIVERY = "ai.agent.handoff_page.delivery";
    public static final String IDEMPOTENCY = "ai.agent.handoff_page.idempotency";
    public static final String OUTBOX = "ai.agent.handoff_page.outbox";
    public static final String EXTERNAL_OPERATOR_PROFILE =
            "ai.agent.external_operator_profile";
    public static final String IDENTITY_AUDIT = "ai.agent.identity.audit";
    public static final String VERIFICATION_CHALLENGE = "ai.agent.verification_challenge";

    public static final List<String> STATES = List.of(
            "draft", "published", "completed", "revoked", "expired");
    public static final List<String> CHECKPOINT_KINDS = List.of(
            "approval", "confirmation", "input", "selection", "exception", "custom");
    public static final List<String> CREATOR_KINDS = List.of(
            "user", "agent_role", "agent_session", "agent_run", "system");
    public static final List<String> DELIVERY_STATUSES = List.of(
            "pending", "delivered", "undelivered", "denied", "expired");

    private AiHandoffDefs() {}

    public static List<ModelDef> defs() {
        return List.of(page(), version(), audit(), externalIdentity(), session(), exchange(),
                delivery(), idempotency(), outbox(), externalOperatorProfile(), identityAudit(),
                verificationChallenge());
    }

    private static ModelDef page() {
        return ModelDef.define("ai", PAGE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection(STATES.toArray(String[]::new))
                        .required(true).defaultValue("draft").build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("restrict").build())
                .field(FieldDef.of("operator_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("creator_kind", FieldType.SELECTION)
                        .selection(CREATOR_KINDS.toArray(String[]::new))
                        .required(true).defaultValue("system").build())
                .field(FieldDef.of("creator_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("creator_role", FieldType.CHAR).build())
                .field(FieldDef.of("creator_session_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("creator_run_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owning_session_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owning_run_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owning_objective_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("checkpoint_kind", FieldType.SELECTION)
                        .selection(CHECKPOINT_KINDS.toArray(String[]::new))
                        .required(true).build())
                .field(FieldDef.of("target_model", FieldType.CHAR).build())
                .field(FieldDef.of("target_res_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("replaces_page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).ondelete("set_null").build())
                .field(FieldDef.of("document", FieldType.TEXT).build())
                .field(FieldDef.of("document_format", FieldType.CHAR)
                        .defaultValue(HandoffDocument.HTML_FORMAT).build())
                .field(FieldDef.of("document_bytes", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("version", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("content_hash", FieldType.CHAR).build())
                .field(FieldDef.of("grant_json", FieldType.TEXT).build())
                .field(FieldDef.of("result_contract_json", FieldType.TEXT).build())
                .field(FieldDef.of("token_hash", FieldType.CHAR).build())
                .field(FieldDef.of("token_expires_at", FieldType.DATETIME).build())
                .field(FieldDef.of("delivery_ref_hash", FieldType.CHAR).build())
                .field(FieldDef.of("delivery_status", FieldType.SELECTION)
                        .selection(DELIVERY_STATUSES.toArray(String[]::new))
                        .required(true).defaultValue("pending").build())
                .field(FieldDef.of("delivered_at", FieldType.DATETIME).build())
                .field(FieldDef.of("delivered_version", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("artifact_epoch", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("expires_at", FieldType.DATETIME).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).build())
                .field(FieldDef.of("updated_at", FieldType.DATETIME).build())
                .field(FieldDef.of("published_at", FieldType.DATETIME).build())
                .field(FieldDef.of("completed_at", FieldType.DATETIME).build())
                .field(FieldDef.of("revoked_at", FieldType.DATETIME).build())
                .field(FieldDef.of("expired_at", FieldType.DATETIME).build())
                .field(FieldDef.of("content_cleaned_at", FieldType.DATETIME).build())
                .field(FieldDef.of("revoke_reason", FieldType.TEXT).build())
                .field(FieldDef.of("result_json", FieldType.TEXT).build())
                .field(FieldDef.of("result_decision", FieldType.CHAR).build())
                .field(FieldDef.of("completed_by_uid", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef version() {
        return ModelDef.define("ai", VERSION)
                .recName("content_hash")
                .immutable(true)
                .sqlConstraint("unique_handoff_page_version",
                        List.of("page_id", "version"),
                        "handoff page version already exists")
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("version", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("document", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("document_format", FieldType.CHAR)
                        .required(true).defaultValue(HandoffDocument.HTML_FORMAT).build())
                .field(FieldDef.of("document_bytes", FieldType.INTEGER)
                        .required(true).defaultValue(0).build())
                .field(FieldDef.of("content_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("grant_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("result_contract_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("created_uid", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef audit() {
        return ModelDef.define("ai", AUDIT)
                .recName("event_id")
                .immutable(true)
                .sqlConstraint("unique_handoff_audit_event",
                        List.of("event_id"),
                        "handoff audit event already exists")
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("page_version", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("event_type", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("specversion", FieldType.CHAR)
                        .required(true).defaultValue("1.0").build())
                .field(FieldDef.of("event_id", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("source", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("type", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("subject", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("event_time", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("data_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("actor_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("operator_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("channel", FieldType.CHAR).build())
                .field(FieldDef.of("delivery_mode", FieldType.CHAR).build())
                .field(FieldDef.of("outcome", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("reason", FieldType.TEXT).build())
                .build();
    }

    private static ModelDef externalIdentity() {
        return ModelDef.define("ai", EXTERNAL_IDENTITY)
                .recName("subject")
                .sqlConstraint("unique_external_identity",
                        List.of("channel", "tenant", "subject"),
                        "external identity already exists")
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("tenant", FieldType.CHAR).required(true).defaultValue("").build())
                .field(FieldDef.of("subject", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("display_name", FieldType.CHAR).build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("verification_method", FieldType.CHAR).build())
                .field(FieldDef.of("verified_at", FieldType.DATETIME).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("revoked_at", FieldType.DATETIME).build())
                .build();
    }

    private static ModelDef session() {
        return ModelDef.define("ai", SESSION)
                .recName("channel")
                .sqlConstraint("unique_handoff_session", List.of("session_hash"),
                        "handoff page session already exists")
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("restrict").build())
                .field(FieldDef.of("operator_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("session_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("csrf_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("active", "revoked", "expired")
                        .required(true).defaultValue("active").build())
                .field(FieldDef.of("expires_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("idle_expires_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("last_seen_at", FieldType.DATETIME).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("revoked_at", FieldType.DATETIME).build())
                .field(FieldDef.of("revoke_reason", FieldType.TEXT).build())
                .field(FieldDef.of("rotated_from_id", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef exchange() {
        return ModelDef.define("ai", EXCHANGE)
                .recName("channel")
                .sqlConstraint("unique_handoff_exchange", List.of("code_hash"),
                        "handoff page exchange code already exists")
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("restrict").build())
                .field(FieldDef.of("operator_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("code_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("active", "consumed", "expired", "revoked")
                        .required(true).defaultValue("active").build())
                .field(FieldDef.of("expires_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("consumed_at", FieldType.DATETIME).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .build();
    }

    private static ModelDef delivery() {
        return ModelDef.define("ai", DELIVERY)
                .recName("channel")
                .sqlConstraint("unique_handoff_delivery_ref", List.of("delivery_ref_hash"),
                        "handoff page delivery reference already exists")
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").required(true).ondelete("restrict").build())
                .field(FieldDef.of("operator_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("modes", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("delivery_ref_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("idempotency_key_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("active", "consumed", "revoked", "expired")
                        .required(true).defaultValue("active").build())
                .field(FieldDef.of("version", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("expires_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("consumed_at", FieldType.DATETIME).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .build();
    }

    private static ModelDef outbox() {
        return ModelDef.define("ai", OUTBOX)
                .recName("event_key")
                .sqlConstraint("unique_handoff_outbox_event",
                        List.of("event_key"),
                        "handoff page outbox event already exists")
                .field(FieldDef.of("event_key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("page_version", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("kind", FieldType.SELECTION)
                        .selection("result", "termination")
                        .required(true).defaultValue("result").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("pending", "delivered", "dead_letter")
                        .required(true).defaultValue("pending").build())
                .field(FieldDef.of("payload_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("owning_session_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owning_run_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owning_objective_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("attempts", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("max_attempts", FieldType.INTEGER).defaultValue(5).build())
                .field(FieldDef.of("next_attempt_at", FieldType.DATETIME).build())
                .field(FieldDef.of("last_error", FieldType.TEXT).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("updated_at", FieldType.DATETIME).build())
                .field(FieldDef.of("delivered_at", FieldType.DATETIME).build())
                .build();
    }

    private static ModelDef externalOperatorProfile() {
        return ModelDef.define("ai", EXTERNAL_OPERATOR_PROFILE)
                .recName("name")
                .sqlConstraint("unique_external_operator_profile",
                        List.of("channel", "tenant"),
                        "external operator profile already exists")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("tenant", FieldType.CHAR).required(true).defaultValue("").build())
                .field(FieldDef.of("group_ids", FieldType.MANY2MANY)
                        .comodel("res.groups").build())
                .field(FieldDef.of("company_id", FieldType.MANY2ONE)
                        .comodel("res.company").required(true).ondelete("restrict").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private static ModelDef identityAudit() {
        return ModelDef.define("ai", IDENTITY_AUDIT)
                .recName("event_id")
                .immutable(true)
                .sqlConstraint("unique_identity_audit_event",
                        List.of("event_id"),
                        "identity audit event already exists")
                .field(FieldDef.of("event_id", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("event_type", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("specversion", FieldType.CHAR)
                        .required(true).defaultValue("1.0").build())
                .field(FieldDef.of("source", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("type", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("subject", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("event_time", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("data_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("actor_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("operator_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("channel", FieldType.CHAR).build())
                .field(FieldDef.of("outcome", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("reason", FieldType.TEXT).build())
                .build();
    }

    private static ModelDef verificationChallenge() {
        return ModelDef.define("ai", VERIFICATION_CHALLENGE)
                .recName("handle")
                .sqlConstraint("unique_verification_handle", List.of("handle"),
                        "verification challenge handle already exists")
                .sqlConstraint("unique_verification_idempotency",
                        List.of("scope_hash", "operation", "idempotency_key_hash"),
                        "verification challenge idempotency key already exists")
                .field(FieldDef.of("handle", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("tenant", FieldType.CHAR).required(true).defaultValue("").build())
                .field(FieldDef.of("target_kind", FieldType.SELECTION)
                        .selection("interaction", "record", "system")
                        .required(true).build())
                .field(FieldDef.of("target_model", FieldType.CHAR).build())
                .field(FieldDef.of("target_res_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("target_subject", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("target_display_name", FieldType.CHAR).build())
                .field(FieldDef.of("target_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("owner_session_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owner_run_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("owner_objective_id", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("creator_uid", FieldType.INTEGER).defaultValue(0).build())
                .field(FieldDef.of("creator_role", FieldType.CHAR).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("pending", "redirected", "verified", "denied", "expired",
                                "cancelled")
                        .required(true).defaultValue("pending").build())
                .field(FieldDef.of("presentation_json", FieldType.TEXT).build())
                .field(FieldDef.of("adapter_state_json", FieldType.TEXT).build())
                .field(FieldDef.of("expires_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .field(FieldDef.of("updated_at", FieldType.DATETIME).build())
                .field(FieldDef.of("verified_at", FieldType.DATETIME).build())
                .field(FieldDef.of("denied_at", FieldType.DATETIME).build())
                .field(FieldDef.of("cancelled_at", FieldType.DATETIME).build())
                .field(FieldDef.of("consumed_at", FieldType.DATETIME).build())
                .field(FieldDef.of("verified_identity_id", FieldType.MANY2ONE)
                        .comodel(EXTERNAL_IDENTITY).ondelete("set_null").build())
                .field(FieldDef.of("verified_operator_user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("scope_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("operation", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("idempotency_key_hash", FieldType.CHAR).required(true).build())
                .build();
    }

    private static ModelDef idempotency() {
        return ModelDef.define("ai", IDEMPOTENCY)
                .recName("operation")
                .sqlConstraint("unique_handoff_idempotency",
                        List.of("scope_hash", "operation", "idempotency_key_hash"),
                        "handoff page idempotency key already exists")
                .field(FieldDef.of("scope_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("operation", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("idempotency_key_hash", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("page_id", FieldType.MANY2ONE)
                        .comodel(PAGE).required(true).ondelete("cascade").build())
                .field(FieldDef.of("response_json", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("created_at", FieldType.DATETIME).required(true).build())
                .build();
    }
}
