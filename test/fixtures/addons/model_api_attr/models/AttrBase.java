package jodoo.addons.model_api_attr.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AttrBase extends Record<AttrBase> {
    public static final String _name = "attr.base";
    public static final Field<String> code = fields.Char();
}
