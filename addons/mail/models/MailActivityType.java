package jodoo.addons.mail.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Activity type declared through the JDM developer model API. */
public class MailActivityType extends Record<MailActivityType> {
    public static final String _name = MailDefs.ACTIVITY_TYPE;
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().required();
    public static final Field<String> summary = fields.Char();
    public static final Field<String> icon = fields.Char().defaultValue("");
    public static final Field<Integer> days_to_deadline = fields.Integer().defaultValue(1);
}
