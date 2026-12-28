package jodoo.addons.model_api_attr.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AttrChild extends Record<AttrChild> {
    public static final String _name = "attr.child";
    public static final String[] _inherit = {"attr.base", "attr.mixin"};
    public static final Field<String> extra = fields.Char();
}
