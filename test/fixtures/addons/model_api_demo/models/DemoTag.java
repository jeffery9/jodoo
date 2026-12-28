package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoTag extends Record<DemoTag> {
    public static final String _name = "demo.tag";
    public static final Field<String> label = fields.Char();
}
