package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoChild extends Record<DemoChild> {
    public static final String _name = "demo.child";
    public static final String _inherit = "demo.order";
    public static final Field<String> child_note = fields.Char();
}
