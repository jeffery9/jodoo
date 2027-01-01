package jodoo.addons.mail.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;

/** Scheduled chatter activity declared through the JDM developer model API. */
public class MailActivity extends Record<MailActivity> {
    public static final String _name = MailDefs.ACTIVITY;
    public static final String _rec_name = "summary";

    public static final Field<String> res_model = fields.Char().required();
    public static final Field<Integer> res_id = fields.Integer().required();
    public static final Field<Integer> activity_type_id = fields.Many2one(MailDefs.ACTIVITY_TYPE)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> summary = fields.Char();
    public static final Field<String> note = fields.Text();
    public static final Field<String> date_deadline = fields.Date();
    public static final Field<Integer> user_id = fields.Many2one("res.users")
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> state = fields.Selection("planned", "done", "cancelled")
            .defaultValue("planned");

    public boolean action_done() throws Exception {
        return setAllState("done");
    }

    public boolean action_cancel() throws Exception {
        return setAllState("cancelled");
    }

    public boolean action_feedback(Object... args) throws Exception {
        Env env = env();
        String note = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
        for (int id : ids()) {
            env.write(MailDefs.ACTIVITY, List.of(id), Map.of("state", "done"));
            if (!note.isBlank()) {
                Object resModel = env.read(MailDefs.ACTIVITY, id, "res_model");
                Object resId = env.read(MailDefs.ACTIVITY, id, "res_id");
                if (resModel != null && resId instanceof Number n)
                    MailService.post(env, String.valueOf(resModel),
                            List.of(n.intValue()), note, "mail.mt_comment", "");
            }
        }
        return true;
    }

    private boolean setAllState(String state) throws Exception {
        Env env = env();
        for (int id : ids()) env.write(MailDefs.ACTIVITY, List.of(id), Map.of("state", state));
        return true;
    }
}
