package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Line-to-line reconciliation link with optional exchange difference (REC-001, REC-002, REC-005). */
public class AccountPartialReconcile extends Record<AccountPartialReconcile> {
    public static final String _name = "account.partial.reconcile";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Label");
    public static final Field<Integer> debit_move_id = fields.Many2one(AccountMoveLine.class)
            .label("Debit Journal Item").required();
    public static final Field<Integer> credit_move_id = fields.Many2one(AccountMoveLine.class)
            .label("Credit Journal Item").required();
    public static final Field<Double> amount = fields.Float().label("Amount").required();
    public static final Field<Double> amount_currency = fields.Float()
            .label("Amount in Currency").defaultValue(0.0d);
    public static final Field<Double> debit_amount_currency = fields.Float()
            .label("Debit Amount in Currency").defaultValue(0.0d);
    public static final Field<Double> credit_amount_currency = fields.Float()
            .label("Credit Amount in Currency").defaultValue(0.0d);
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<String> date = fields.Date().label("Reconciliation Date").required();
    public static final Field<Integer> exchange_move_id = fields.Many2one(AccountMove.class)
            .label("Exchange Difference Entry");
    public static final Field<Integer> writeoff_move_id = fields.Many2one(AccountMove.class)
            .label("Write-off Entry");
    public static final Field<Integer> full_reconcile_id = fields.Many2one(AccountFullReconcile.class)
            .label("Full Reconciliation");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"debit_move_id", "credit_move_id", "amount", "date"})
    public void _check_partial() {
        Integer debit = get(debit_move_id);
        Integer credit = get(credit_move_id);
        if (debit == null || credit == null || debit.equals(credit))
            throw new IllegalArgumentException("reconciliation needs two distinct journal items");
        double value = AccountModels.num(get(amount), "amount");
        if (value <= 0)
            throw new IllegalArgumentException("reconciliation amount must be positive");
        AccountModels.requiredDate(get(date), "reconciliation date");
    }

    /** CRUD override: active reconciliation links are immutable accounting facts. */
    public boolean unlink(List<Integer> ids) throws Exception {
        for (int id : ids) {
            AccountPostingService.assertNotLocked(env(),
                    AccountModels.requiredDate(env().read("account.partial.reconcile", id, "date"),
                            "reconciliation date"));
        }
        return Boolean.TRUE.equals(invokeSuper(ids));
    }
}
