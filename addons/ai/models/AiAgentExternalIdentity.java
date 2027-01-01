package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentExternalIdentity extends Record<AiAgentExternalIdentity> {
    public static final String _name = "ai.agent.external_identity";
    public static final String _rec_name = "subject";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_external_identity", new String[] {"channel", "tenant", "subject"}, "external identity already exists"),
    };

    public static final Field<String> channel = fields.Char()
            .required();
    public static final Field<String> tenant = fields.Char()
            .required()
            .defaultValue("");
    public static final Field<String> subject = fields.Char()
            .required();
    public static final Field<String> display_name = fields.Char();
    public static final Field<Integer> operator_user_id = fields.Many2one("res.users");
    public static final Field<String> verification_method = fields.Char();
    public static final Field<String> verified_at = fields.DateTime();
    public static final Field<Boolean> active = fields.Boolean()
            .defaultValue(true);
    public static final Field<String> revoked_at = fields.DateTime();

}
