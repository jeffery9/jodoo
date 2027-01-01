package jodoo.addons.mail.models;

import jodoo.core.meta.OnDelete;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Chatter message declared through the JDM developer model API. */
public class MailMessage extends Record<MailMessage> {
    public static final String _name = MailDefs.MESSAGE;
    public static final String _rec_name = "subject";

    public static final Field<String> subject = fields.Char();
    public static final Field<String> date = fields.DateTime();
    public static final Field<String> message_id = fields.Char();
    public static final Field<String> body = fields.Text();
    public static final Field<String> message_type = fields
            .Selection("comment", "notification", "email").defaultValue("comment");
    public static final Field<String> subtype = fields.Char().defaultValue("comment");
    public static final Field<String> model = fields.Char().required();
    public static final Field<Integer> res_id = fields.Integer().required();
    public static final Field<Integer> author_id = fields.Many2one("res.partner")
            .ondelete(OnDelete.SET_NULL);
    public static final Field<String> tracked_field = fields.Char();
    public static final Field<String> old_value = fields.Char();
    public static final Field<String> new_value = fields.Char();
}
