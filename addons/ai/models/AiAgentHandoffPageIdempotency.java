package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentHandoffPageIdempotency extends Record<AiAgentHandoffPageIdempotency> {
    public static final String _name = "ai.agent.handoff_page.idempotency";
    public static final String _rec_name = "operation";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_handoff_idempotency", new String[] {"scope_hash", "operation", "idempotency_key_hash"}, "handoff page idempotency key already exists"),
    };

    public static final Field<String> scope_hash = fields.Char()
            .required();
    public static final Field<String> operation = fields.Char()
            .required();
    public static final Field<String> idempotency_key_hash = fields.Char()
            .required();
    public static final Field<Integer> page_id = fields.Many2one(AiAgentHandoffPage.class)
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<String> response_json = fields.Text()
            .required();
    public static final Field<String> created_at = fields.DateTime()
            .required();

}
