package jodoo.addons.ai.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import java.time.Instant;
import java.util.Map;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

public class AiAgentHandoffPageOutbox extends Record<AiAgentHandoffPageOutbox> {
    public static final String _name = "ai.agent.handoff_page.outbox";
    public static final String _rec_name = "event_key";
    public static final SqlConstraint[] _sql_constraints = {
        new SqlConstraint("unique_handoff_outbox_event", new String[] {"event_key"}, "handoff page outbox event already exists"),
    };

    public static final Field<String> event_key = fields.Char()
            .required();
    public static final Field<Integer> page_id = fields.Many2one(AiAgentHandoffPage.class)
            .required()
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> page_version = fields.Integer()
            .defaultValue(0);
    public static final Field<String> kind = fields.Selection("result", "termination")
            .required()
            .defaultValue("result");
    public static final Field<String> state = fields.Selection("pending", "delivered", "dead_letter")
            .required()
            .defaultValue("pending");
    public static final Field<String> payload_json = fields.Text()
            .required();
    public static final Field<Integer> owning_session_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owning_run_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> owning_objective_id = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> generation = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> attempts = fields.Integer()
            .defaultValue(0);
    public static final Field<Integer> max_attempts = fields.Integer()
            .defaultValue(5);
    public static final Field<String> next_attempt_at = fields.DateTime();
    public static final Field<String> last_error = fields.Text();
    public static final Field<String> created_at = fields.DateTime()
            .required();
    public static final Field<String> updated_at = fields.DateTime();
    public static final Field<String> delivered_at = fields.DateTime();

    public static Map<String, Object> action_process_due(Env env) throws Exception {
        return HandoffResultOutboxService.processDue(env, Instant.now());
    }
}
