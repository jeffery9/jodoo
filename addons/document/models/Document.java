package jodoo.addons.document.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;

/** Official and general document header declared through the JDM developer model API. */
public class Document extends Record<Document> {
    public static final String _name = DocumentDefs.DOCUMENT;
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required();
    public static final Field<String> description = fields.Text();
    public static final Field<String> state = fields.Selection("draft", "active", "archived")
            .required().defaultValue("draft");
    public static final Field<String> res_model = fields.Char();
    public static final Field<Integer> res_id = fields.Integer();
    public static final Field<Integer> version_no = fields.Integer().defaultValue(0);
    public static final Field<String> checksum = fields.Char().readonly();
    public static final Field<Integer> file_size = fields.Integer().readonly();
    public static final Field<String> mimetype = fields.Char().readonly();
    public static final Field<String> doc_type = fields.Selection("general", "official")
            .required().defaultValue("general");
    public static final Field<String> doc_number = fields.Char();
    public static final Field<String> security_level = fields
            .Selection("public", "internal", "secret", "confidential")
            .defaultValue("internal");
    public static final Field<String> urgency = fields.Selection("normal", "urgent", "express")
            .defaultValue("normal");
    public static final Field<String> workflow_state = fields
            .Selection("draft", "reviewing", "approved", "rejected", "published")
            .required().defaultValue("draft");
    public static final Field<Integer> owner_id = fields.Many2one("res.users")
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> author_unit_id = fields.Many2one(DocumentDefs.ORG_UNIT)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> access_scope = fields
            .Selection("public", "unit", "restricted", "private")
            .required().defaultValue("private");
    public static final Field<Integer> review_round = fields.Integer().defaultValue(0);
    public static final Field<String> published_on = fields.Char();

    public int add_version(Object content, Object name, Object note) throws Exception {
        return DocumentService.addVersion(env(), ids(), content, name, note);
    }

    public boolean action_activate() throws Exception {
        return DocumentService.transition(env(), ids(), "active");
    }

    public boolean action_archive() throws Exception {
        return DocumentService.transition(env(), ids(), "archived");
    }

    public int create_share(Object expiresOn) throws Exception {
        return DocumentService.createShare(env(), ids(), expiresOn);
    }

    public List<Integer> submit_review(Object reviewerIds) throws Exception {
        return DocumentWorkflowService.submitReview(env(), firstId(), reviewerIds);
    }

    public List<Integer> publish(Object unitIds) throws Exception {
        return DocumentWorkflowService.publish(env(), firstId(), unitIds);
    }

    public boolean set_access_scope(Object scope) throws Exception {
        return DocumentAccessService.setScope(env(), firstId(), DocumentModels.strArg(scope));
    }

    public static int draft(Env env, Map<String, Object> vals, Object content, Object fileName)
            throws Exception {
        return DocumentWorkflowService.draft(env, vals, content, fileName);
    }

    private int firstId() {
        return DocumentModels.firstId(ids());
    }
}
