package jodoo.addons.message_center.models;

import jodoo.addons.hr.models.HrDefs;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Per-message access grant declared through the JDM developer model API. */
public class MessageAccess extends Record<MessageAccess> {
    public static final String _name = MessageCenterDefs.ACCESS;
    public static final String _rec_name = "level";

    public static final Field<Integer> message_id = fields.Many2one(MessageCenterDefs.MESSAGE)
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<Integer> unit_id = fields.Many2one(HrDefs.ORG_UNIT)
            .ondelete(OnDelete.CASCADE);
    public static final Field<Integer> user_id = fields.Many2one("res.users")
            .ondelete(OnDelete.CASCADE);
    public static final Field<String> level = fields.Selection("read", "manage")
            .required().defaultValue("read");

    public boolean action_revoke() throws Exception {
        return MessageCenterService.revokeAccess(env(), MessageCenterModels.firstId(ids()));
    }
}
