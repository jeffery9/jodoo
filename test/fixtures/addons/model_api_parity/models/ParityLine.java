package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityLine extends Record<ParityLine> {
    public static final String _name = "parity.line";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Integer> item_id = fields.Many2one(ParityItem.class);

    @Constraint({"name"})
    public void _check_name() {
        String n = get(name);
        if (n != null && n.contains("forbidden"))
            throw new IllegalArgumentException("line name is forbidden: " + n);
    }
}
