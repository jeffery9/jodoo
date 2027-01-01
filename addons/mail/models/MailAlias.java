package jodoo.addons.mail.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Inbound email alias declared through the JDM developer model API. */
public class MailAlias extends Record<MailAlias> {
    public static final String _name = MailDefs.ALIAS;
    public static final String _rec_name = "alias_name";

    public static final Field<String> alias_name = fields.Char().required();
    public static final Field<String> alias_model = fields.Char().required();
    public static final Field<String> alias_defaults = fields.Char().defaultValue("{}");
    public static final Field<Integer> alias_force_thread_id = fields.Integer();
    public static final Field<String> alias_contact = fields
            .Selection("everyone", "partners", "followers", "employees")
            .defaultValue("everyone");
    public static final Field<Boolean> alias_incoming_local = fields.Boolean().defaultValue(false);
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
}
