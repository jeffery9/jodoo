package jodoo.addons.mail.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Odoo-style discuss channel: a mail.thread model owning its messages. */
public class MailChannel extends Record<MailChannel> {
    public static final String _name = MailDefs.CHANNEL;
    public static final String[] _inherit = { MailDefs.THREAD };
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required();
    public static final Field<String> description = fields.Text();
    public static final Field<String> channel_type = fields.Selection("channel", "chat", "group")
            .defaultValue("channel");
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
}
