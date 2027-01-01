package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;
import java.util.Map;

/** Customer receipt, vendor payment or internal transfer (PAY-001..PAY-008). */
public class AccountPayment extends Record<AccountPayment> {
    public static final String _name = "account.payment";
    public static final String _rec_name = "name";

    public static final List<String> PAYMENT_TYPES = List.of("inbound", "outbound", "internal");
    public static final List<String> PARTNER_TYPES = List.of("customer", "supplier");
    public static final List<String> STATES = List.of("draft", "posted", "cancel");

    public static final Field<String> name = fields.Char().label("Payment Number");
    public static final Field<String> payment_type = fields.Selection(PAYMENT_TYPES.toArray(String[]::new))
            .label("Payment Type").required();
    public static final Field<String> partner_type = fields.Selection(PARTNER_TYPES.toArray(String[]::new))
            .label("Partner Type").defaultValue("customer");
    public static final Field<Integer> partner_id = fields.Many2one("res.partner").label("Partner");
    public static final Field<Double> amount = fields.Float().label("Amount").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency").required();
    public static final Field<String> date = fields.Date().label("Payment Date").required();
    public static final Field<Integer> journal_id = fields.Many2one(AccountJournal.class)
            .label("Journal").required();
    public static final Field<Integer> payment_method_id = fields.Many2one(AccountPaymentMethod.class)
            .label("Payment Method");
    public static final Field<String> payment_reference = fields.Char().label("Payment Reference");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<String> state = fields.Selection(STATES.toArray(String[]::new))
            .label("Status").defaultValue("draft");
    public static final Field<Integer> move_id = fields.Many2one(AccountMove.class)
            .label("Journal Entry");
    public static final Field<Integer> destination_account_id = fields.Many2one(AccountAccount.class)
            .label("Destination Account");
    public static final Field<String> source_model = fields.Char().label("Source Model");
    public static final Field<Integer> source_id = fields.Integer().label("Source ID");
    public static final Field<Boolean> is_prepayment = fields.Boolean().label("Prepayment")
            .defaultValue(false);
    public static final Field<Double> reconciled_amount = fields.Float()
            .label("Reconciled Amount").defaultValue(0.0d);
    public static final Field<Double> residual = fields.Float().label("Unreconciled Amount")
            .defaultValue(0.0d);
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");

    @Constraint({"payment_type", "amount", "date", "state"})
    public void _check_payment() {
        if (!PAYMENT_TYPES.contains(get(payment_type)))
            throw new IllegalArgumentException("invalid payment_type: " + get(payment_type));
        double paymentAmount = AccountModels.num(get(amount), "amount");
        if (paymentAmount <= 0)
            throw new IllegalArgumentException("payment amount must be positive");
        AccountModels.requiredDate(get(date), "payment date");
        if (!STATES.contains(get(state)))
            throw new IllegalArgumentException("invalid payment state: " + get(state));
    }

    /** CRUD override: posted payments cannot be edited or removed. */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        AccountPostingService.assertPaymentEditable(env(), ids, vals);
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    public boolean unlink(List<Integer> ids) throws Exception {
        AccountPostingService.assertPaymentUnlinkable(env(), ids);
        return Boolean.TRUE.equals(invokeSuper(ids));
    }

    /** Posts the payment and generates its accounting entry. */
    public boolean action_post() throws Exception {
        AccountPaymentService.post(env(), ids());
        return true;
    }

    /** Cancels a draft or posted payment together with its accounting entry. */
    public boolean action_cancel() throws Exception {
        AccountPaymentService.cancel(env(), ids());
        return true;
    }

    /** Reverses a posted payment and returns the reversing payment. */
    public Map<String, Object> action_reverse() throws Exception {
        return AccountPaymentService.reverse(env(), ids());
    }
}
