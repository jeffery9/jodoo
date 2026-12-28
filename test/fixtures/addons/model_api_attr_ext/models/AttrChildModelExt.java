package jodoo.addons.model_api_attr_ext.models;

import jodoo.addons.model_api_attr.models.AttrChild;
import jodoo.core.orm.Record;

public class AttrChildModelExt extends Record<AttrChildModelExt> {
    public static final String _name = "attr.child";
    public static final String _inherit = "attr.child";

    public String ext_model_label() {
        return "m:" + get(AttrChild.extra);
    }
}
