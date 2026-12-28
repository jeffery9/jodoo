package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityLead extends Record<ParityLead> {
    public static final String _name = "parity.lead";
    public static final Map<String, String> _inherits = Map.of("parity.partner", "partner_id");
    public static final String _description = "Parity lead delegating to partner";
    public static final Field<Integer> partner_id =
            fields.Many2one(ParityPartner.class).required();
    public static final Field<String> title = fields.Char();
    public static final Field<String> partner_display =
            fields.Char().related("name").store(false);
    public static final Field<String> partner_email_copy =
            fields.Char().related("email");
}
