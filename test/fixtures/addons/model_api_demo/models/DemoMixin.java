package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoMixin extends Record<DemoMixin> {
    public static final String _name = "demo.mixin";
    public static final boolean _abstract = true;
    public static final Field<String> code = fields.Char();

    public String describe_mixin() {
        return "mixin";
    }
}
