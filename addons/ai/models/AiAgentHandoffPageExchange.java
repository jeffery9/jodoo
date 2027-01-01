package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentHandoffPageExchange extends Record<AiAgentHandoffPageExchange> {
    public static final String _name = "ai.agent.handoff_page.exchange";
    public static final String _rec_name = "channel";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_handoff_exchange", new String[] {"code_hash"}, "handoff page exchange code already exists"),
    };

    public static final Field<Integer> page_id = fields.Many2one(AiAgentHandoffPage.class)
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> operator_user_id = fields.Many2one("res.users")
            .required()
            .ondelete(OnDelete.RESTRICT);
    public static final Field<Integer> operator_identity_id = fields.Many2one(AiAgentExternalIdentity.class);
    public static final Field<String> channel = fields.Char()
            .required();
    public static final Field<String> code_hash = fields.Char()
            .required();
    public static final Field<String> state = fields.Selection("active", "consumed", "expired", "revoked")
            .required()
            .defaultValue("active");
    public static final Field<String> expires_at = fields.DateTime()
            .required();
    public static final Field<String> consumed_at = fields.DateTime();
    public static final Field<String> created_at = fields.DateTime()
            .required();

}
