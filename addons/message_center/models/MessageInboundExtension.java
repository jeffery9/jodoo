package jodoo.addons.message_center.models;

import jodoo.addons.hr.models.HrDefs;
import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;

/** Extension fields and methods contributed to {@code mail.inbound.message}. */
public class MessageInboundExtension extends Record<MessageInboundExtension> {
    public static final String _inherit = MessageCenterDefs.MESSAGE;

    public static final Field<Integer> owner_id = fields.Many2one("res.users")
            .ondelete(OnDelete.SET_NULL);
    public static final Field<Integer> assigned_unit_id = fields.Many2one(HrDefs.ORG_UNIT)
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> access_scope = fields
            .Selection("public", "unit", "restricted", "private")
            .required().defaultValue("private");

    public Map<String, Object> open_message() throws Exception {
        return MessageCenterService.open(env(), firstId());
    }

    public boolean set_access_scope(Object scope) throws Exception {
        return MessageCenterService.setAccessScope(env(), firstId(), MessageCenterModels.strArg(scope));
    }

    public boolean assign_unit(Object unitId) throws Exception {
        return MessageCenterService.assignUnit(env(), firstId(), MessageCenterModels.intArg(unitId));
    }

    public boolean assign_owner(Object ownerId) throws Exception {
        return MessageCenterService.assignOwner(env(), firstId(), MessageCenterModels.intArg(ownerId));
    }

    public int grant_access(Object unitId, Object userId, Object level) throws Exception {
        return MessageCenterService.grantAccess(env(), firstId(),
                MessageCenterModels.intArg(unitId), MessageCenterModels.intArg(userId),
                MessageCenterModels.strArg(level));
    }

    public static List<Map<String, Object>> center_list(Env env, String channel, String state,
                                                        Object limit) throws Exception {
        return MessageCenterService.list(env, channel, state, MessageCenterModels.intArg(limit));
    }

    private int firstId() {
        return MessageCenterModels.firstId(ids());
    }
}
