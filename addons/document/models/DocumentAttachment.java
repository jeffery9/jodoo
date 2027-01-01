package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Attachment link declared through the JDM developer model API. */
public class DocumentAttachment extends Record<DocumentAttachment> {
    public static final String _name = DocumentDefs.ATTACHMENT;
    public static final String _rec_name = "name";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> attachment_id = fields.Many2one("ir.attachment")
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> sequence = fields.Integer().defaultValue(10);
}
