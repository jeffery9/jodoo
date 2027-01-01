package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Chart of accounts entry (AC-001..AC-003). */
public class AccountAccount extends Record<AccountAccount> {
    public static final String _name = "account.account";
    public static final String _rec_name = "name";

    public static final List<String> TYPES = List.of(
            "asset_receivable", "asset_cash", "asset_current", "asset_prepayments",
            "asset_non_current", "asset_fixed", "liability_payable", "liability_credit_card",
            "liability_current", "liability_non_current", "equity", "income", "income_other",
            "expense", "expense_depreciation", "expense_closing");

    public static final Field<String> code = fields.Char().label("Code").required();
    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<String> account_type = fields.Selection(TYPES.toArray(String[]::new))
            .label("Account Type").required();
    public static final Field<Boolean> reconcile = fields.Boolean().label("Allow Reconciliation")
            .defaultValue(false);
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Integer> group_id = fields.Many2one(AccountGroup.class)
            .label("Group");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<Boolean> deprecated = fields.Boolean().label("Deprecated")
            .defaultValue(false);

    @Constraint({"code", "name", "account_type", "reconcile"})
    public void _check_account() {
        if (AccountModels.trimmed(get(code)).isEmpty())
            throw new IllegalArgumentException("account code is required");
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("account name is required");
        String type = get(account_type);
        if (type == null || !TYPES.contains(type))
            throw new IllegalArgumentException("invalid account_type: " + type);
        if (Boolean.TRUE.equals(get(reconcile))
                && !("asset_receivable".equals(type) || "liability_payable".equals(type)
                        || "asset_cash".equals(type) || "asset_current".equals(type)
                        || "liability_current".equals(type)))
            throw new IllegalArgumentException("account_type " + type + " cannot be reconcile-enabled");
    }
}
