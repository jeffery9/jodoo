package jodoo.addons.model_api_demo.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoLead extends Record<DemoLead> {
    public static final String _name = "demo.lead";
    public static final Map<String, String> _inherits = Map.of("demo.partner", "partner_id");
    public static final Field<String> title = fields.Char();
    public static final Field<Integer> partner_id = fields.Many2one(DemoPartner.class);

    public String action_partner_name() throws Exception {
        return get(DemoPartner.name);
    }
}
