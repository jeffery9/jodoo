package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Document access grant declared through the JDM developer model API. */
public class DocumentAccess extends Record<DocumentAccess> {
    public static final String _name = DocumentDefs.ACCESS;
    public static final String _rec_name = "level";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> unit_id = fields.Many2one(DocumentDefs.ORG_UNIT)
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> user_id = fields.Many2one("res.users")
            .ondelete(OnDelete.CASCADE);
    public static final Field<String> level = fields.Selection("read", "execute")
            .required().defaultValue("read");
}
