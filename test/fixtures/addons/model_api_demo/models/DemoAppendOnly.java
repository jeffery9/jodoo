package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoAppendOnly extends Record<DemoAppendOnly> {
    public static final String _name = "demo.append_only";
    public static final String[] _rec_names_search = {"name", "code"};
    public static final boolean _immutable = true;
    public static final Field<String> name = fields.Char();
    public static final Field<String> code = fields.Char();
}
