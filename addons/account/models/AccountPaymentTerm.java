package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Payment terms header (INV-002, PAY-002). */
public class AccountPaymentTerm extends Record<AccountPaymentTerm> {
    public static final String _name = "account.payment.term";
    public static final String _rec_name = "name";

    public static final List<String> OPTIONS = List.of(
            "day_after_invoice_date", "day_after_end_of_month");

    public static final Field<String> name = fields.Char().label("Payment Terms").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> note = fields.Text().label("Note");

    @Constraint({"name"})
    public void _check_term() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("payment term name is required");
    }
}
