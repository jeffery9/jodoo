package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** One installment of a payment term (INV-002). */
public class AccountPaymentTermLine extends Record<AccountPaymentTermLine> {
    public static final String _name = "account.payment.term.line";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Label");
    public static final Field<Integer> term_id = fields.Many2one(AccountPaymentTerm.class)
            .label("Payment Terms").required();
    public static final Field<Double> value = fields.Float().label("Installment Percent")
            .defaultValue(100.0d);
    public static final Field<Double> value_amount = fields.Float().label("Fixed Amount")
            .defaultValue(0.0d);
    public static final Field<Integer> days = fields.Integer().label("Days").defaultValue(0);
    public static final Field<String> option = fields.Selection(
                    AccountPaymentTerm.OPTIONS.toArray(String[]::new))
            .label("Due Date Basis").defaultValue("day_after_invoice_date");
    public static final Field<Integer> sequence = fields.Integer().label("Sequence").defaultValue(10);

    @Constraint({"term_id", "value", "value_amount", "days"})
    public void _check_line() {
        Integer term = get(term_id);
        if (term == null || term <= 0)
            throw new IllegalArgumentException("payment term is required");
        double percent = AccountModels.num(get(value), "value");
        double fixed = AccountModels.num(get(value_amount), "value_amount");
        if (percent < 0 || percent > 100)
            throw new IllegalArgumentException("installment percent must be between 0 and 100");
        if (fixed < 0)
            throw new IllegalArgumentException("fixed installment amount must be non-negative");
        Integer daysValue = get(days);
        if (daysValue != null && daysValue < 0)
            throw new IllegalArgumentException("days must be non-negative");
    }
}
