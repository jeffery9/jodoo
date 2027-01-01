package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Payment method catalog (PAY-001). */
public class AccountPaymentMethod extends Record<AccountPaymentMethod> {
    public static final String _name = "account.payment.method";
    public static final String _rec_name = "name";

    public static final List<String> TYPES = List.of("inbound", "outbound", "internal");

    public static final Field<String> name = fields.Char().label("Payment Method").required();
    public static final Field<String> code = fields.Char().label("Code").required();
    public static final Field<String> payment_type = fields.Selection(TYPES.toArray(String[]::new))
            .label("Payment Type").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"name", "code", "payment_type"})
    public void _check_method() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("payment method name is required");
        if (AccountModels.trimmed(get(code)).isEmpty())
            throw new IllegalArgumentException("payment method code is required");
        if (!TYPES.contains(get(payment_type)))
            throw new IllegalArgumentException("invalid payment_type: " + get(payment_type));
    }
}
