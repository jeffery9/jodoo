package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;

/** Journal item: the atomic accounting fact (P-01, P-02, AC-007, REC-001). */
public class AccountMoveLine extends Record<AccountMoveLine> {
    public static final String _name = "account.move.line";
    public static final String _rec_name = "name";

    /** Fields that reconciliation services may update on posted entries. */
    public static final List<String> RECONCILE_FIELDS = List.of(
            "reconciled", "amount_residual", "amount_residual_currency",
            "full_reconcile_id", "state");

    public static final Field<Integer> move_id = fields.Many2one(AccountMove.class)
            .label("Journal Entry").required();
    public static final Field<String> move_type = fields.Char().label("Entry Type");
    public static final Field<String> state = fields.Selection(
                    AccountMove.STATES.toArray(String[]::new))
            .label("Status").defaultValue("draft");
    public static final Field<String> name = fields.Char().label("Label");
    public static final Field<String> ref = fields.Char().label("Reference");
    public static final Field<String> date = fields.Date().label("Date").required();
    public static final Field<String> date_maturity = fields.Date().label("Due Date");
    public static final Field<Integer> journal_id = fields.Many2one(AccountJournal.class)
            .label("Journal");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> company_currency_id = fields.Many2one("res.currency")
            .label("Company Currency");
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<Integer> account_id = fields.Many2one(AccountAccount.class)
            .label("Account").required();
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Partner");
    public static final Field<Double> debit = fields.Float().label("Debit").defaultValue(0.0d);
    public static final Field<Double> credit = fields.Float().label("Credit").defaultValue(0.0d);
    public static final Field<Double> balance = fields.Float().label("Balance").defaultValue(0.0d);
    public static final Field<Double> amount_currency = fields.Float().label("Amount in Currency")
            .defaultValue(0.0d);
    public static final Field<List<Integer>> tax_ids = fields.Many2many(AccountTax.class)
            .label("Taxes");
    public static final Field<Integer> tax_line_id = fields.Many2one(AccountTax.class)
            .label("Originator Tax");
    public static final Field<Double> tax_base_amount = fields.Float().label("Tax Base")
            .defaultValue(0.0d);
    public static final Field<Boolean> reconciled = fields.Boolean().label("Reconciled")
            .defaultValue(false);
    public static final Field<Double> amount_residual = fields.Float().label("Residual")
            .defaultValue(0.0d);
    public static final Field<Double> amount_residual_currency = fields.Float()
            .label("Residual in Currency").defaultValue(0.0d);
    public static final Field<Integer> full_reconcile_id = fields.Many2one(AccountFullReconcile.class)
            .label("Full Reconciliation");
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");
    public static final Field<String> source_model = fields.Char().label("Source Model");
    public static final Field<Integer> source_id = fields.Integer().label("Source ID");
    public static final Field<Boolean> blocked = fields.Boolean().label("Blocked")
            .defaultValue(false);

    @Constraint({"date", "debit", "credit", "balance", "account_id"})
    public void _check_line() {
        AccountModels.requiredDate(get(date), "line date");
        Integer account = get(account_id);
        if (account == null || account <= 0)
            throw new IllegalArgumentException("line account is required");
        double debitValue = AccountModels.num(get(debit), "debit");
        double creditValue = AccountModels.num(get(credit), "credit");
        if (debitValue < 0 || creditValue < 0)
            throw new IllegalArgumentException("debit and credit must be non-negative");
        if (debitValue > 0 && creditValue > 0)
            throw new IllegalArgumentException("a journal item cannot carry both debit and credit");
        double expected = AccountModels.roundMoney(debitValue - creditValue);
        double balanceValue = AccountModels.num(get(balance), "balance");
        if (!DecimalMath.equals(expected, balanceValue))
            throw new IllegalArgumentException("line balance must equal debit minus credit");
    }

    /** CRUD override: accounting facts on posted moves cannot be altered. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        AccountPostingService.assertLineEditable(env(), ids, vals);
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    /** CRUD override: journal items of posted moves cannot be deleted. */
    public boolean unlink(List<Integer> ids) throws Exception {
        AccountPostingService.assertLineUnlinkable(env(), ids);
        return Boolean.TRUE.equals(invokeSuper(ids));
    }
}
