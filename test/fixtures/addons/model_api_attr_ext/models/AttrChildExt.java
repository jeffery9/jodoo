package jodoo.addons.model_api_attr_ext.models;

import jodoo.addons.model_api_attr.models.AttrChild;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class AttrChildExt extends Record<AttrChildExt> {
    public static final String _inherit = "attr.child";
    public static final Field<String> ext_note = fields.Char();

    public String ext_label() {
        return get(AttrChild.extra) + ":" + get(ext_note);
    }
}
