package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;

/** Tax definition with account mapping (AC-012). */
public class AccountTax extends Record<AccountTax> {
    public static final String _name = "account.tax";
    public static final String _rec_name = "name";

    public static final List<String> USES = List.of("sale", "purchase", "none");

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<Double> amount = fields.Float().label("Amount").defaultValue(0.0d);
    public static final Field<String> amount_type = fields.Selection("percent", "fixed")
            .label("Amount Type").defaultValue("percent");
    public static final Field<String> type_tax_use = fields.Selection(USES.toArray(String[]::new))
            .label("Tax Use").defaultValue("sale");
    public static final Field<Boolean> price_include = fields.Boolean().label("Price Include")
            .defaultValue(false);
    public static final Field<Integer> account_id = fields.Many2one(AccountAccount.class)
            .label("Tax Account");
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"name", "amount", "amount_type", "type_tax_use"})
    public void _check_tax() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("tax name is required");
        double taxAmount = AccountModels.num(get(amount), "amount");
        if (taxAmount < 0)
            throw new IllegalArgumentException("tax amount must be non-negative");
        if ("percent".equals(get(amount_type)) && taxAmount > 100)
            throw new IllegalArgumentException("percent tax cannot exceed 100");
        String use = get(type_tax_use);
        if (use == null || !USES.contains(use))
            throw new IllegalArgumentException("invalid type_tax_use: " + use);
    }
}
