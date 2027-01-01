package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentVerificationChallenge extends Record<AiAgentVerificationChallenge> {
    public static final String _name = "ai.agent.verification_challenge";
    public static final String _rec_name = "handle";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_verification_handle", new String[] {"handle"}, "verification challenge handle already exists"),
        new SqlConstraint("unique_verification_idempotency", new String[] {"scope_hash", "operation", "idempotency_key_hash"}, "verification challenge idempotency key already exists"),
    };

    public static final Field<String> handle = fields.Char()
            .required();
    public static final Field<String> channel = fields.Char()
            .required();
    public static final Field<String> tenant = fields.Char()
            .required()
            .defaultValue("");
    public static final Field<String> target_kind = fields.Selection("interaction", "record", "system")
            .required();
    public static final Field<String> target_model = fields.Char();
    public static final Field<Integer> target_res_id = fields.Integer()
            .defaultValue(0);
    public static final Field<String> target_subject = fields.Char()
            .required();
    public static final Field<String> target_display_name = fields.Char();
    public static final Field<Integer> target_identity_id = fields.Many2one(AiAgentExternalIdentity.class);
    public static final Field<Integer> operator_user_id = fields.Many2one("res.users");
    public static final Field<Integer> owner_session_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owner_run_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owner_objective_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> creator_uid = fields.Integer()
            .defaultValue(0);
    public static final Field<String> creator_role = fields.Char();
    public static final Field<String> state = fields.Selection("pending", "redirected", "verified", "denied", "expired", "cancelled")
            .required()
            .defaultValue("pending");
    public static final Field<String> presentation_json = fields.Text();
    public static final Field<String> adapter_state_json = fields.Text();
    public static final Field<String> expires_at = fields.DateTime()
            .required();
    public static final Field<String> created_at = fields.DateTime()
            .required();
    public static final Field<String> updated_at = fields.DateTime();
    public static final Field<String> verified_at = fields.DateTime();
    public static final Field<String> denied_at = fields.DateTime();
    public static final Field<String> cancelled_at = fields.DateTime();
    public static final Field<String> consumed_at = fields.DateTime();
    public static final Field<Integer> verified_identity_id = fields.Many2one(AiAgentExternalIdentity.class);
    public static final Field<Integer> verified_operator_user_id = fields.Many2one("res.users");
    public static final Field<String> scope_hash = fields.Char()
            .required();
    public static final Field<String> operation = fields.Char()
            .required();
    public static final Field<String> idempotency_key_hash = fields.Char()
            .required();

}
