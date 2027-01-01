package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class AiAgentHandoffPage extends Record<AiAgentHandoffPage> {
    public static final String _name = "ai.agent.handoff_page";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .required();
    public static final Field<String> state = fields.Selection("draft", "published", "completed", "revoked", "expired")
            .required()
            .defaultValue("draft");
    public static final Field<Integer> operator_user_id = fields.Many2one("res.users")
            .required()
            .ondelete(OnDelete.RESTRICT);
    public static final Field<Integer> operator_identity_id = fields.Many2one(AiAgentExternalIdentity.class);
    public static final Field<String> creator_kind = fields.Selection("user", "agent_role", "agent_session", "agent_run", "system")
            .required()
            .defaultValue("system");
    public static final Field<Integer> creator_uid = fields.Integer()
            .defaultValue(0);
    public static final Field<String> creator_role = fields.Char();
    public static final Field<Integer> creator_session_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> creator_run_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owning_session_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owning_run_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owning_objective_id = fields.Integer()
            .defaultValue(0);
    public static final Field<String> checkpoint_kind = fields.Selection("approval", "confirmation", "input", "selection", "exception", "custom")
            .required();
    public static final Field<String> target_model = fields.Char();
    public static final Field<Integer> target_res_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> replaces_page_id = fields.Many2one(AiAgentHandoffPage.class);
    public static final Field<String> document = fields.Text();
    public static final Field<String> document_format = fields.Char()
            .defaultValue("text/html; charset=utf-8");
    public static final Field<Integer> document_bytes = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> version = fields.Integer()
            .defaultValue(0);
    public static final Field<String> content_hash = fields.Char();
    public static final Field<String> grant_json = fields.Text();
    public static final Field<String> result_contract_json = fields.Text();
    public static final Field<String> token_hash = fields.Char();
    public static final Field<String> token_expires_at = fields.DateTime();
    public static final Field<String> delivery_ref_hash = fields.Char();
    public static final Field<String> delivery_status = fields.Selection("pending", "delivered", "undelivered", "denied", "expired")
            .required()
            .defaultValue("pending");
    public static final Field<String> delivered_at = fields.DateTime();
    public static final Field<Integer> delivered_version = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> generation = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> artifact_epoch = fields.Integer()
            .defaultValue(0);
    public static final Field<String> expires_at = fields.DateTime();
    public static final Field<String> created_at = fields.DateTime();
    public static final Field<String> updated_at = fields.DateTime();
    public static final Field<String> published_at = fields.DateTime();
    public static final Field<String> completed_at = fields.DateTime();
    public static final Field<String> revoked_at = fields.DateTime();
    public static final Field<String> expired_at = fields.DateTime();
    public static final Field<String> content_cleaned_at = fields.DateTime();
    public static final Field<String> revoke_reason = fields.Text();
    public static final Field<String> result_json = fields.Text();
    public static final Field<String> result_decision = fields.Char();
    public static final Field<Integer> completed_by_uid = fields.Integer()
            .defaultValue(0);

    public int create(Map<String, Object> vals) throws Exception {
        return HandoffPageService.createDraft(env(),
                HandoffPageService.pageInputFromVals(vals));
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) {
        throw new IllegalArgumentException(
                "handoff pages are updated through versioned handoff operations");
    }

    public boolean unlink(List<Integer> ids) {
        throw new IllegalArgumentException(
                "handoff pages are removed by retention cleanup or module uninstall");
    }

    public int action_update_version(Object... args) throws Exception {
        Map<String, Object> vals = firstMap(args);
        return HandoffPageService.update(env(), firstId(),
                HandoffPageService.updateInputFromVals(vals));
    }

    public boolean action_publish() throws Exception {
        HandoffPageService.publish(env(), firstId());
        return true;
    }

    public Map<String, Object> action_complete(Object... args) throws Exception {
        return HandoffPageService.complete(env(), firstId(),
                args.length > 0 && args[0] instanceof Map<?, ?> map
                        ? castMap(map) : null);
    }

    public boolean action_revoke(Object... args) throws Exception {
        Object reason = args.length > 0 ? args[0] : null;
        HandoffPageService.revoke(env(), firstId(),
                reason == null ? null : String.valueOf(reason));
        return true;
    }

    public Map<String, Object> action_receipt() throws Exception {
        return HandoffPageService.receipt(env(), firstId());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private static Map<String, Object> firstMap(Object[] args) {
        return args.length > 0 && args[0] instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
    }

    private int firstId() {
        if (ids().isEmpty())
            throw new IllegalArgumentException("handoff page recordset is required");
        return ids().get(0);
    }
}
