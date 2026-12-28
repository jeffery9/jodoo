package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

public class ParityPartner extends Record<ParityPartner> {
    public static final String _name = "parity.partner";
    public static final String _description = "Parity business partner";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> email = fields.Char();
    public static final Field<String> code = fields.Char();
    public static final Field<Boolean> active = fields.Boolean().defaultValue(true);
    public static final Field<List<Integer>> item_ids =
            fields.One2many(ParityItem.class, "partner_id");

    public String label() {
        return get(name) + "<" + get(email) + ">";
    }
}
