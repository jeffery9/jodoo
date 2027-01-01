package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AiAgentHandoffPageVersion extends Record<AiAgentHandoffPageVersion> {
    public static final String _name = "ai.agent.handoff_page.version";
    public static final boolean _immutable = true;
    public static final String _rec_name = "content_hash";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_handoff_page_version", new String[] {"page_id", "version"}, "handoff page version already exists"),
    };

    public static final Field<Integer> page_id = fields.Many2one(AiAgentHandoffPage.class)
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> version = fields.Integer()
            .required();
    public static final Field<String> document = fields.Text()
            .required();
    public static final Field<String> document_format = fields.Char()
            .required()
            .defaultValue("text/html; charset=utf-8");
    public static final Field<Integer> document_bytes = fields.Integer()
            .required()
            .defaultValue(0);
    public static final Field<String> content_hash = fields.Char()
            .required();
    public static final Field<String> grant_json = fields.Text()
            .required();
    public static final Field<String> result_contract_json = fields.Text()
            .required();
    public static final Field<String> created_at = fields.DateTime()
            .required();
    public static final Field<Integer> created_uid = fields.Integer()
            .defaultValue(0);

}
