package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoWizard extends Record<DemoWizard> {
    public static final String _name = "demo.wizard";
    public static final boolean _transient = true;
    public static final int _transient_max_hours = 1;
    public static final int _transient_max_count = 2;
    public static final Field<String> name = fields.Char();
}
