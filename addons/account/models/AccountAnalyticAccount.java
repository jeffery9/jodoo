package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Analytic account belonging to one analytic plan (ANA-002). */
public class AccountAnalyticAccount extends Record<AccountAnalyticAccount> {
    public static final String _name = "account.analytic.account";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Analytic Account").required();
    public static final Field<String> code = fields.Char().label("Code");
    public static final Field<Integer> plan_id = fields.Many2one(AccountAnalyticPlan.class)
            .label("Analytic Plan").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company");
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Partner");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> color = fields.Char().label("Color");

    @Constraint({"name", "plan_id"})
    public void _check_analytic_account() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("analytic account name is required");
        Integer plan = get(plan_id);
        if (plan == null || plan <= 0)
            throw new IllegalArgumentException("analytic plan is required");
    }
}
