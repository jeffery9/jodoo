package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityExtendable extends Record<ParityExtendable> {
    public static final String _name = "parity.extendable";
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> code = fields.Char();
}
