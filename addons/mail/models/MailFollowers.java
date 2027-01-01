package jodoo.addons.mail.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Follower subscription declared through the JDM developer model API. */
public class MailFollowers extends Record<MailFollowers> {
    public static final String _name = MailDefs.FOLLOWERS;

    public static final Field<String> res_model = fields.Char().required();
    public static final Field<Integer> res_id = fields.Integer().required();
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .required().ondelete(OnDelete.CASCADE);
    public static final Field<String> subtype = fields.Char().defaultValue(MailService.MT_COMMENT);
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
}
