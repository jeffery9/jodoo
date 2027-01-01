package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Completed reconciliation set (REC-003, REC-006). */
public class AccountFullReconcile extends Record<AccountFullReconcile> {
    public static final String _name = "account.full.reconcile";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Full Reconciliation").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<Double> amount = fields.Float().label("Amount").defaultValue(0.0d);
    public static final Field<String> reconcile_date = fields.Date().label("Reconciliation Date");
    public static final Field<Integer> exchange_move_id = fields.Many2one(AccountMove.class)
            .label("Exchange Difference Entry");

    @Constraint({"name"})
    public void _check_full() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("full reconciliation name is required");
    }
}
