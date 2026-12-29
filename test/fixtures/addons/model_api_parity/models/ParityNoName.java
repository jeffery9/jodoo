package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityNoName extends Record<ParityNoName> {
    public static final String _name = "parity.noname";
    public static final String _description = "Parity model without rec_name field";
    public static final Field<String> code = fields.Char();
}
