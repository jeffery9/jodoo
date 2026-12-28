package jodoo.addons.model_api_parity_bad.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class BadOrderModel extends Record<BadOrderModel> {
    public static final String _name = "parity.bad_order";
    public static final String _order = "missing_field asc";
    public static final Field<String> name = fields.Char();
}
