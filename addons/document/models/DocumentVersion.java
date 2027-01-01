package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Immutable content version declared through the JDM developer model API. */
public class DocumentVersion extends Record<DocumentVersion> {
    public static final String _name = DocumentDefs.VERSION;
    public static final String _rec_name = "name";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> version_no = fields.Integer().required();
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> note = fields.Text();
    public static final Field<String> datas = fields.Binary();
    public static final Field<String> checksum = fields.Char().readonly();
    public static final Field<Integer> file_size = fields.Integer().readonly();
    public static final Field<String> mimetype = fields.Char().readonly();
}
