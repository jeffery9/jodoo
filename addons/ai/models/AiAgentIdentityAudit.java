package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentIdentityAudit extends Record<AiAgentIdentityAudit> {
    public static final String _name = "ai.agent.identity.audit";
    public static final boolean _immutable = true;
    public static final String _rec_name = "event_id";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_identity_audit_event", new String[] {"event_id"}, "identity audit event already exists"),
    };

    public static final Field<String> event_id = fields.Char()
            .required();
    public static final Field<Integer> identity_id = fields.Many2one(AiAgentExternalIdentity.class);
    public static final Field<String> event_type = fields.Char()
            .required();
    public static final Field<String> specversion = fields.Char()
            .required()
            .defaultValue("1.0");
    public static final Field<String> source = fields.Char()
            .required();
    public static final Field<String> type = fields.Char()
            .required();
    public static final Field<String> subject = fields.Char()
            .required();
    public static final Field<String> event_time = fields.DateTime()
            .required();
    public static final Field<String> data_json = fields.Text()
            .required();
    public static final Field<Integer> actor_uid = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> operator_uid = fields.Integer()
            .defaultValue(0);
    public static final Field<String> channel = fields.Char();
    public static final Field<String> outcome = fields.Char()
            .required();
    public static final Field<String> reason = fields.Text();

}
