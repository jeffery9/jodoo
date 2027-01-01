package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Share link declared through the JDM developer model API. */
public class DocumentShare extends Record<DocumentShare> {
    public static final String _name = DocumentDefs.SHARE;
    public static final String _rec_name = "token";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> token = fields.Char().required();
    public static final Field<String> expires_on = fields.Char();
    public static final Field<Boolean> revoked = fields.Boolean().defaultValue(false);

    public boolean action_revoke() throws Exception {
        return DocumentService.revokeShare(env(), ids());
    }
}
