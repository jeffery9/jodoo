package jodoo.addons.credit_control.models;

import jodoo.addons.account.models.AccountModels;
import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Customer credit limit and mandatory prepayment ratio (CC-001, CC-012). */
public class CreditControlPolicy extends Record<CreditControlPolicy> {
    public static final String _name = "credit.control.policy";
    public static final String _rec_name = "name";

    public static final List<String> MODES = List.of(
            "down_payment_invoice", "customer_prepayment", "either");
    public static final List<String> ENFORCEMENTS = List.of("block", "warn");
    public static final List<String> OVERDUE_ACTIONS = List.of("allow", "warn", "block");

    public static final Field<String> name = fields.Char().label("Name").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company")
            .label("Company").required();
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Customer");
    public static final Field<Double> credit_limit = fields.Float().label("Credit Limit")
            .required().defaultValue(0.0d);
    public static final Field<Double> prepayment_percent = fields.Float()
            .label("Prepayment Percent").required().defaultValue(0.0d);
    public static final Field<String> prepayment_mode = fields.Selection(
                    MODES.toArray(String[]::new))
            .label("Prepayment Mode").defaultValue("either");
    public static final Field<String> enforcement = fields.Selection(
                    ENFORCEMENTS.toArray(String[]::new))
            .label("Enforcement").defaultValue("block");
    public static final Field<String> overdue_action = fields.Selection(
                    OVERDUE_ACTIONS.toArray(String[]::new))
            .label("Overdue Action").defaultValue("block");
    public static final Field<Integer> overdue_grace_days = fields.Integer()
            .label("Overdue Grace Days").defaultValue(0);
    public static final Field<Boolean> active = fields.Boolean().label("Active")
            .defaultValue(true);

    @Constraint({"name", "company_id", "partner_id", "credit_limit", "prepayment_percent",
            "prepayment_mode", "enforcement", "overdue_action", "overdue_grace_days"})
    public void _check_policy() {
        if (get(name) == null || get(name).trim().isEmpty())
            throw new IllegalArgumentException("credit control policy name is required");
        if (get(company_id) == null)
            throw new IllegalArgumentException("credit control policy company is required");
        double limit = get(credit_limit) == null ? 0.0d : get(credit_limit);
        double percent = get(prepayment_percent) == null ? 0.0d : get(prepayment_percent);
        if (!Double.isFinite(limit) || limit < 0)
            throw new IllegalArgumentException("credit limit must be finite and non-negative");
        if (!Double.isFinite(percent) || percent < 0 || percent > 100)
            throw new IllegalArgumentException("prepayment percent must be between 0 and 100");
        if (get(prepayment_mode) != null && !MODES.contains(get(prepayment_mode)))
            throw new IllegalArgumentException("invalid prepayment mode: " + get(prepayment_mode));
        if (get(enforcement) != null && !ENFORCEMENTS.contains(get(enforcement)))
            throw new IllegalArgumentException("invalid enforcement: " + get(enforcement));
        if (get(overdue_action) != null && !OVERDUE_ACTIONS.contains(get(overdue_action)))
            throw new IllegalArgumentException("invalid overdue action: " + get(overdue_action));
        Integer grace = get(overdue_grace_days);
        if (grace != null && grace < 0)
            throw new IllegalArgumentException("overdue grace days must be non-negative");
    }

    @Constraint({"company_id", "partner_id", "active"})
    public void _check_unique_active() {
        if (!Boolean.TRUE.equals(get(active))) return;
        Integer company = get(company_id);
        Integer partner = get(partner_id);
        for (Map<String, Object> row : env().searchRead(_name,
                List.of(
                        List.of("company_id", "=", company),
                        List.of("active", "=", true)),
                List.of("id", "partner_id"))) {
            int found = ((Number) row.get("id")).intValue();
            Integer other = AccountModels.asId(row.get("partner_id"));
            if (found != id() && Objects.equals(partner, other))
                throw new IllegalArgumentException("active credit control policy already exists");
        }
    }
}
