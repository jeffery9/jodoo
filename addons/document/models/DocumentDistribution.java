package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Distribution task declared through the JDM developer model API. */
public class DocumentDistribution extends Record<DocumentDistribution> {
    public static final String _name = DocumentDefs.DISTRIBUTION;
    public static final String _rec_name = "state";

    public static final Field<Integer> document_id = fields.Many2one(DocumentDefs.DOCUMENT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> unit_id = fields.Many2one(DocumentDefs.ORG_UNIT)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> state = fields
            .Selection("pending", "received", "executing", "completed")
            .required().defaultValue("pending");
    public static final Field<String> note = fields.Text();
    public static final Field<String> updated_at = fields.Char();

    public boolean action_receive(Object note) throws Exception {
        return DocumentWorkflowService.transitionDistribution(env(), firstId(), "received", note);
    }

    public boolean action_execute(Object note) throws Exception {
        return DocumentWorkflowService.transitionDistribution(env(), firstId(), "executing", note);
    }

    public boolean action_complete(Object note) throws Exception {
        return DocumentWorkflowService.transitionDistribution(env(), firstId(), "completed", note);
    }

    private int firstId() {
        return DocumentModels.firstId(ids());
    }
}
