package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Fiscal position for partner/country tax and account mapping (AC-013). */
public class AccountFiscalPosition extends Record<AccountFiscalPosition> {
    public static final String _name = "account.fiscal.position";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Fiscal Position").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> note = fields.Text().label("Note");

    @Constraint({"name"})
    public void _check_position() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("fiscal position name is required");
    }
}
