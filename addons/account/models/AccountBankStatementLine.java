package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** One bank or cash transaction inside a statement (BANK-002, BANK-004, BANK-007). */
public class AccountBankStatementLine extends Record<AccountBankStatementLine> {
    public static final String _name = "account.bank.statement.line";
    public static final String _rec_name = "payment_ref";

    public static final List<String> STATES = List.of("pending", "matched", "posted");

    public static final Field<Integer> statement_id = fields.Many2one(AccountBankStatement.class)
            .label("Statement").required();
    public static final Field<String> date = fields.Date().label("Transaction Date").required();
    public static final Field<Double> amount = fields.Float().label("Amount").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<String> payment_ref = fields.Char().label("Payment Reference");
    public static final Field<String> ref = fields.Char().label("Reference");
    public static final Field<Integer> partner_id = fields.Many2one("res.partner").label("Partner");
    public static final Field<String> external_reference = fields.Char()
            .label("External Transaction Reference");
    public static final Field<Integer> journal_id = fields.Many2one(AccountJournal.class)
            .label("Journal");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<String> state = fields.Selection(STATES.toArray(String[]::new))
            .label("Status").defaultValue("pending");
    public static final Field<Integer> move_id = fields.Many2one(AccountMove.class)
            .label("Journal Entry");
    public static final Field<Integer> payment_id = fields.Many2one(AccountPayment.class)
            .label("Payment");
    public static final Field<Boolean> is_duplicate = fields.Boolean().label("Duplicate")
            .defaultValue(false);
    public static final Field<Integer> duplicate_of_id = fields.Integer()
            .label("Duplicate Of Line");
    public static final Field<Integer> counterpart_account_id = fields.Many2one(AccountAccount.class)
            .label("Counterpart Account");
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");

    @Constraint({"statement_id", "date", "amount", "state"})
    public void _check_statement_line() {
        Integer statement = get(statement_id);
        if (statement == null || statement <= 0)
            throw new IllegalArgumentException("statement is required");
        AccountModels.requiredDate(get(date), "transaction date");
        AccountModels.num(get(amount), "amount");
        if (!STATES.contains(get(state)))
            throw new IllegalArgumentException("invalid statement line state: " + get(state));
    }
}
