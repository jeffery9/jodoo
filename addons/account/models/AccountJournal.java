package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Accounting journal with entry numbering (AC-004, AC-005). */
public class AccountJournal extends Record<AccountJournal> {
    public static final String _name = "account.journal";
    public static final String _rec_name = "name";

    public static final List<String> TYPES = List.of("sale", "purchase", "bank", "cash", "general");

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<String> code = fields.Char().label("Code").required();
    public static final Field<String> type = fields.Selection(TYPES.toArray(String[]::new))
            .label("Type").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> sequence_prefix = fields.Char().label("Sequence Prefix")
            .defaultValue("ACC");
    public static final Field<Integer> sequence_next = fields.Integer().label("Next Sequence")
            .defaultValue(1);
    public static final Field<Integer> default_account_id = fields.Many2one(AccountAccount.class)
            .label("Default Account");
    public static final Field<Integer> outstanding_receipt_account_id =
            fields.Many2one(AccountAccount.class).label("Outstanding Receipts Account");
    public static final Field<Integer> outstanding_payment_account_id =
            fields.Many2one(AccountAccount.class).label("Outstanding Payments Account");

    @Constraint({"name", "code", "type", "sequence_next"})
    public void _check_journal() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("journal name is required");
        if (AccountModels.trimmed(get(code)).isEmpty())
            throw new IllegalArgumentException("journal code is required");
        String journalType = get(type);
        if (journalType == null || !TYPES.contains(journalType))
            throw new IllegalArgumentException("invalid journal type: " + journalType);
        Integer nextValue = get(sequence_next);
        if (nextValue != null && nextValue < 1)
            throw new IllegalArgumentException("sequence_next must be positive");
    }
}
