package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentHandoffPageAudit extends Record<AiAgentHandoffPageAudit> {
    public static final String _name = "ai.agent.handoff_page.audit";
    public static final boolean _immutable = true;
    public static final String _rec_name = "event_id";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_handoff_audit_event", new String[] {"event_id"}, "handoff audit event already exists"),
    };

    public static final Field<Integer> page_id = fields.Many2one(AiAgentHandoffPage.class)
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> page_version = fields.Integer()
            .defaultValue(0);
    public static final Field<String> event_type = fields.Char()
            .required();
    public static final Field<String> specversion = fields.Char()
            .required()
            .defaultValue("1.0");
    public static final Field<String> event_id = fields.Char()
            .required();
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
    public static final Field<String> delivery_mode = fields.Char();
    public static final Field<String> outcome = fields.Char()
            .required();
    public static final Field<String> reason = fields.Text();

}
