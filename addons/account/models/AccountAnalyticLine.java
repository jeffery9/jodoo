package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Analytic fact split from a journal item by distribution percentage (ANA-003, ANA-007, ANA-008). */
public class AccountAnalyticLine extends Record<AccountAnalyticLine> {
    public static final String _name = "account.analytic.line";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Description");
    public static final Field<Integer> account_id = fields.Many2one(AccountAnalyticAccount.class)
            .label("Analytic Account").required();
    public static final Field<Integer> plan_id = fields.Many2one(AccountAnalyticPlan.class)
            .label("Analytic Plan").required();
    public static final Field<Integer> move_id = fields.Many2one(AccountMove.class)
            .label("Journal Entry");
    public static final Field<Integer> move_line_id = fields.Many2one(AccountMoveLine.class)
            .label("Journal Item");
    public static final Field<Integer> partner_id = fields.Many2one("res.partner").label("Partner");
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<String> date = fields.Date().label("Date").required();
    public static final Field<Double> amount = fields.Float().label("Amount").defaultValue(0.0d);
    public static final Field<Double> amount_currency = fields.Float()
            .label("Amount in Currency").defaultValue(0.0d);
    public static final Field<Double> percentage = fields.Float().label("Distribution Percent")
            .defaultValue(0.0d);

    @Constraint({"account_id", "plan_id", "date"})
    public void _check_analytic_line() {
        Integer account = get(account_id);
        Integer plan = get(plan_id);
        if (account == null || plan == null)
            throw new IllegalArgumentException("analytic account and plan are required");
        AccountModels.requiredDate(get(date), "analytic line date");
    }
}
