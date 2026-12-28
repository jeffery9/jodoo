package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Declared in the addon package but deliberately absent from model_classes. */
public class UnlistedModel extends Record<UnlistedModel> {
    public static final String _name = "demo.unlisted";
    public static final Field<String> name = fields.Char();
}
