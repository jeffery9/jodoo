package jodoo.addons.ai.models;

import java.util.List;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentExternalOperatorProfile extends Record<AiAgentExternalOperatorProfile> {
    public static final String _name = "ai.agent.external_operator_profile";
    public static final String _rec_name = "name";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_external_operator_profile", new String[] {"channel", "tenant"}, "external operator profile already exists"),
    };

    public static final Field<String> name = fields.Char()
            .required();
    public static final Field<String> channel = fields.Char()
            .required();
    public static final Field<String> tenant = fields.Char()
            .required()
            .defaultValue("");
    public static final Field<List<Integer>> group_ids = fields.Many2many("res.groups");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .required()
            .ondelete(OnDelete.RESTRICT);
    public static final Field<Boolean> active = fields.Boolean()
            .defaultValue(true);

}
