package jodoo.addons.model_api_attr.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AttrMixin extends Record<AttrMixin> {
    public static final String _name = "attr.mixin";
    public static final boolean _abstract = true;
    public static final Field<String> tag = fields.Char();
}
