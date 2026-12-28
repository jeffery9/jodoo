package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoPartner extends Record<DemoPartner> {
    public static final String _name = "demo.partner";
    public static final Field<String> name = fields.Char().required();
}
