package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Bank statement header (BANK-002). */
public class AccountBankStatement extends Record<AccountBankStatement> {
    public static final String _name = "account.bank.statement";
    public static final String _rec_name = "name";

    public static final List<String> STATES = List.of("draft", "posted");

    public static final Field<String> name = fields.Char().label("Statement Name").required();
    public static final Field<Integer> journal_id = fields.Many2one(AccountJournal.class)
            .label("Journal").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<String> date = fields.Date().label("Closing Date").required();
    public static final Field<String> date_start = fields.Date().label("Opening Date");
    public static final Field<String> date_end = fields.Date().label("Closing Date");
    public static final Field<Double> balance_start = fields.Float().label("Opening Balance")
            .defaultValue(0.0d);
    public static final Field<Double> balance_end = fields.Float().label("Closing Balance")
            .defaultValue(0.0d);
    public static final Field<String> state = fields.Selection(STATES.toArray(String[]::new))
            .label("Status").defaultValue("draft");

    @Constraint({"name", "date", "state"})
    public void _check_statement() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("statement name is required");
        AccountModels.requiredDate(get(date), "statement date");
        if (!STATES.contains(get(state)))
            throw new IllegalArgumentException("invalid statement state: " + get(state));
    }
}
