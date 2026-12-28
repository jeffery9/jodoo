package jodoo.addons.model_api_partner_ext.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

public class PartnerExt extends Record<PartnerExt> {
    public static final String _inherit = "res.partner";
    public static final Field<String> jdm_code = fields.Char().label("JDM Code");

    public String jdm_describe() {
        return get(jdm_code);
    }

    public static String jdm_model_label(Env env) {
        return "partner:" + env.uid();
    }
}
