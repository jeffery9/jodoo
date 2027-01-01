package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Official document review declared through the JDM developer model API. */
public class DocumentReview extends Record<DocumentReview> {
    public static final String _name = DocumentDefs.REVIEW;
    public static final String _rec_name = "state";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> reviewer_id = fields.Many2one("res.users")
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> version_id = fields.Many2one(DocumentDefs.VERSION)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> round = fields.Integer().required().defaultValue(1);
    public static final Field<String> state = fields.Selection("pending", "approved", "rejected")
            .required().defaultValue("pending");
    public static final Field<String> opinion = fields.Text();
    public static final Field<String> decided_on = fields.Char();

    public boolean approve(Object opinion) throws Exception {
        return DocumentWorkflowService.decideReview(env(), firstId(), true, opinion);
    }

    public boolean reject(Object opinion) throws Exception {
        return DocumentWorkflowService.decideReview(env(), firstId(), false, opinion);
    }

    private int firstId() {
        return DocumentModels.firstId(ids());
    }
}
