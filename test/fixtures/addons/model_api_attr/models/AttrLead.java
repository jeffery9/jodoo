package jodoo.addons.model_api_attr.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;


public class AttrLead extends Record<AttrLead> {
    public static final String _name = "attr.lead";
    public static final Map<String, String> _inherits = Map.of("attr.partner", "partner_id");
    public static final Field<Integer> partner_id = fields.Many2one(AttrPartner.class);
    public static final Field<String> title = fields.Char();

    public String action_partner_name() throws Exception {
        return get(AttrPartner.name);
    }
}
