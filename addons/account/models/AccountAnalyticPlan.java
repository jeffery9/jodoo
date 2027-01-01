package jodoo.addons.account.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Independent analytic dimension such as Cost Center or Profit Center (ANA-001). */
public class AccountAnalyticPlan extends Record<AccountAnalyticPlan> {
    public static final String _name = "account.analytic.plan";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char().label("Analytic Plan").required();
    public static final Field<String> code = fields.Char().label("Code");
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Boolean> required = fields.Boolean().label("Required")
            .defaultValue(false);
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);
    public static final Field<String> color = fields.Char().label("Color");

    @Constraint({"name"})
    public void _check_plan() {
        if (AccountModels.trimmed(get(name)).isEmpty())
            throw new IllegalArgumentException("analytic plan name is required");
    }
}
