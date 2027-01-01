package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Audit trail row declared through the JDM developer model API. */
public class DocumentAudit extends Record<DocumentAudit> {
    public static final String _name = DocumentDefs.AUDIT;
    public static final String _rec_name = "action";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> action = fields.Char().required();
    public static final Field<String> from_state = fields.Char();
    public static final Field<String> to_state = fields.Char();
    public static final Field<Integer> actor_uid = fields.Integer().required();
    public static final Field<String> detail = fields.Text();
    public static final Field<String> ref_model = fields.Char();
    public static final Field<Integer> ref_id = fields.Integer();
    public static final Field<String> recorded_at = fields.Char().required();
}
