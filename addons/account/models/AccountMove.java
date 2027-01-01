package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.Kwargs;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;
import java.util.Map;

/**
 * Accounting journal entry, customer invoice, vendor bill and credit note.
 * {@code account.move} together with {@code account.move.line} is the single source
 * of accounting truth (P-02, AC-006..AC-009, INV-001..INV-004).
 */
public class AccountMove extends Record<AccountMove> {
    public static final String _name = "account.move";
    public static final String _rec_name = "name";

    public static final List<String> MOVE_TYPES = List.of(
            "entry", "out_invoice", "out_refund", "in_invoice", "in_refund");
    public static final List<String> STATES = List.of("draft", "posted", "cancel");
    public static final List<String> PAYMENT_STATES = List.of("not_paid", "partial", "paid");

    public static final Field<String> name = fields.Char().label("Entry Number");
    public static final Field<String> ref = fields.Char().label("Reference");
    public static final Field<String> move_type = fields.Selection(MOVE_TYPES.toArray(String[]::new))
            .label("Type").defaultValue("entry");
    public static final Field<String> state = fields.Selection(STATES.toArray(String[]::new))
            .label("Status").defaultValue("draft");
    public static final Field<String> payment_state = fields.Selection(
                    PAYMENT_STATES.toArray(String[]::new))
            .label("Payment Status").defaultValue("not_paid");
    public static final Field<String> date = fields.Date().label("Accounting Date").required();
    public static final Field<String> invoice_date = fields.Date().label("Invoice Date");
    public static final Field<String> invoice_date_due = fields.Date().label("Due Date");
    public static final Field<Integer> journal_id = fields.Many2one(AccountJournal.class)
            .label("Journal").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency").required();
    public static final Field<Integer> company_currency_id = fields.Many2one("res.currency")
            .label("Company Currency");
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Partner");
    public static final Field<Integer> invoice_payment_term_id =
            fields.Many2one(AccountPaymentTerm.class).label("Payment Terms");
    public static final Field<Integer> fiscal_position_id =
            fields.Many2one(AccountFiscalPosition.class).label("Fiscal Position");
    public static final Field<Double> amount_untaxed = fields.Float().label("Untaxed Amount")
            .defaultValue(0.0d);
    public static final Field<Double> amount_tax = fields.Float().label("Tax")
            .defaultValue(0.0d);
    public static final Field<Double> amount_total = fields.Float().label("Total")
            .defaultValue(0.0d);
    public static final Field<Double> amount_paid = fields.Float().label("Paid")
            .defaultValue(0.0d);
    public static final Field<Double> amount_residual = fields.Float().label("Residual")
            .defaultValue(0.0d);
    public static final Field<String> source_model = fields.Char().label("Source Model");
    public static final Field<Integer> source_id = fields.Integer().label("Source ID");
    public static final Field<Boolean> is_down_payment = fields.Boolean()
            .label("Down Payment").defaultValue(false);
    public static final Field<Integer> reversed_id = fields.Many2one(AccountMove.class)
            .label("Reversed Entry");
    public static final Field<String> origin = fields.Char().label("Origin");
    public static final Field<String> narration = fields.Text().label("Narration");
    public static final Field<String> posted_at = fields.Char().label("Posted At");
    public static final Field<String> posted_fingerprint = fields.Text()
            .label("Posted Accounting Fingerprint");

    @Constraint({"date", "move_type", "state", "amount_total", "posted_fingerprint"})
    public void _check_move() {
        AccountModels.requiredDate(get(date), "accounting date");
        String type = get(move_type);
        if (type == null || !MOVE_TYPES.contains(type))
            throw new IllegalArgumentException("invalid move_type: " + type);
        String moveState = get(state);
        if (moveState == null || !STATES.contains(moveState))
            throw new IllegalArgumentException("invalid move state: " + moveState);
        if (moveState != null && !"draft".equals(moveState)
                && AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("posted or cancelled move requires a sequence number");
        double totalValue = AccountModels.num(get(amount_total), "amount_total");
        if (totalValue < 0)
            throw new IllegalArgumentException("amount_total must be non-negative");
    }

    /** CRUD override: posted moves are immutable accounting facts (AC-008). */
    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        AccountPostingService.assertEditable(env(), ids, vals);
        return Boolean.TRUE.equals(invokeSuper(ids, vals));
    }

    /** CRUD override: posted or referenced moves cannot be physically deleted. */
    public boolean unlink(List<Integer> ids) throws Exception {
        AccountPostingService.assertUnlinkable(env(), ids);
        return Boolean.TRUE.equals(invokeSuper(ids));
    }

    /** Posts the selected draft move(s) under a single fail-closed transaction. */
    public boolean action_post() throws Exception {
        AccountPostingService.post(env(), ids());
        return true;
    }

    /** Cancels a move that has no unreversed reconciliations. */
    public boolean action_cancel() throws Exception {
        AccountPostingService.cancel(env(), ids());
        return true;
    }

    /** Creates a balanced reversing entry for each posted move. */
    public Map<String, Object> action_reverse() throws Exception {
        return AccountPostingService.reverse(env(), ids(), Map.of());
    }

    /** Recomputes residual and payment state from reconciliation links. */
    public boolean action_recompute_residual() throws Exception {
        AccountReconcileService.recomputeMoveResiduals(env(), ids());
        return true;
    }

    @Constraint({"date"})
    public void _check_lock_date() throws Exception {
        for (int id : ids())
            AccountPostingService.assertNotLocked(env(), AccountModels.requiredDate(get(date), "date"));
    }

    /** Enforces posted-move immutability on every ORM write path (AC-008). */
    @Constraint({"state", "date", "journal_id", "company_id", "currency_id", "partner_id",
            "ref", "move_type", "amount_untaxed", "amount_tax", "amount_total",
            "posted_fingerprint"})
    public void _check_posted_immutability() {
        String fingerprint = get(posted_fingerprint);
        if (!"posted".equals(get(state)) || fingerprint == null || fingerprint.isBlank()) return;
        String current = String.join("|",
                AccountModels.asText(get(date)), AccountModels.asText(get(journal_id)),
                AccountModels.asText(get(company_id)), AccountModels.asText(get(currency_id)),
                AccountModels.asText(get(partner_id)), AccountModels.asText(get(ref)),
                AccountModels.asText(get(move_type)),
                jodoo.core.expr.DecimalMath.format(get(amount_untaxed), 2),
                jodoo.core.expr.DecimalMath.format(get(amount_tax), 2),
                jodoo.core.expr.DecimalMath.format(get(amount_total), 2));
        if (!fingerprint.equals(current))
            throw new IllegalArgumentException("posted move is immutable");
    }

    /** MODEL method: posts moves selected by domain. */
    public static Map<String, Object> post_moves(Env env, List<Object> domain) throws Exception {
        return AccountPostingService.postDomain(env, domain);
    }

    /** MODEL method: generates the trial balance report. */
    public static Map<String, Object> report_trial_balance(Env env, List<Object> domain,
                                                            @Kwargs Map<String, Object> kw)
            throws Exception {
        return AccountReportService.trialBalance(env, kw);
    }
}
