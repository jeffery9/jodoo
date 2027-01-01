package jodoo.addons.credit_control.models;

import jodoo.addons.account.models.AccountModels;
import jodoo.addons.sale.models.SaleOrder;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** In-place extension of {@code sale.order} enforcing the three credit control points. */
public class SaleOrderCreditControl extends SaleOrder {
    public static final String _inherit = "sale.order";

    public static final List<String> CREDIT_STATES = List.of(
            "pass", "prepayment_required", "balance_exceeded", "overdue_blocked", "warn");
    public static final List<String> OVERDUE_STATES = List.of("none", "allow", "warn", "block");

    public static final Field<Integer> credit_policy_id = fields.Integer().label("Credit Policy ID");
    public static final Field<String> credit_state = fields.Selection(
                    CREDIT_STATES.toArray(String[]::new))
            .label("Credit Status").defaultValue("pass");
    public static final Field<Double> credit_required_amount = fields.Float()
            .label("Credit Required").defaultValue(0.0d);
    public static final Field<Double> credit_secured_amount = fields.Float()
            .label("Credit Secured").defaultValue(0.0d);
    public static final Field<Double> credit_open_orders = fields.Float()
            .label("Open Orders").defaultValue(0.0d);
    public static final Field<Double> credit_balance = fields.Float()
            .label("Credit Balance").defaultValue(0.0d);
    public static final Field<Double> credit_projected_balance = fields.Float()
            .label("Projected Balance").defaultValue(0.0d);
    public static final Field<Double> credit_shortfall = fields.Float()
            .label("Credit Shortfall").defaultValue(0.0d);
    public static final Field<Double> credit_overdue_amount = fields.Float()
            .label("Overdue Receivables").defaultValue(0.0d);
    public static final Field<String> credit_overdue_state = fields.Selection(
                    OVERDUE_STATES.toArray(String[]::new))
            .label("Overdue Status").defaultValue("none");

    /** Delivery gate: prepayment, credit balance and overdue behavior are checked first. */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> action_deliver(Object... args) throws Exception {
        checkCredit(env(), id(), "delivery");
        return (Map<String, Object>) invokeSuper(args);
    }

    /** Invoicing gate: the same three controls are checked again before invoice creation. */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> action_create_invoice() throws Exception {
        checkCredit(env(), id(), "invoicing");
        return (Map<String, Object>) invokeSuper();
    }

    /** Invoicing gate: the same three controls are checked again before posting. */
    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> action_post_invoice() throws Exception {
        checkCredit(env(), id(), "invoicing");
        return (Map<String, Object>) invokeSuper();
    }

    private static void checkCredit(Env env, int orderId, String action) throws Exception {
        Map<String, Object> decision = CreditControlService.evaluate(env, orderId);
        if (!Boolean.TRUE.equals(decision.get("allowed"))) {
            Map<String, Object> order = AccountModels.row(env, "sale.order", orderId,
                    List.of("name"));
            String reason = decision.get("reason") == null
                    ? "credit control blocked" : String.valueOf(decision.get("reason"));
            throw new IllegalArgumentException(reason + " before " + action + " "
                    + (order.get("name") == null ? "#" + orderId : order.get("name")));
        }
        Map<String, Object> diagnostics = new LinkedHashMap<>();
        diagnostics.put("credit_policy_id", decision.get("policy_id"));
        diagnostics.put("credit_state", decision.get("state"));
        diagnostics.put("credit_required_amount", decision.get("required_amount"));
        diagnostics.put("credit_secured_amount", decision.get("secured_amount"));
        diagnostics.put("credit_open_orders", decision.get("open_orders"));
        diagnostics.put("credit_balance", decision.get("credit_balance"));
        diagnostics.put("credit_projected_balance", decision.get("projected_balance"));
        diagnostics.put("credit_shortfall", decision.get("shortfall"));
        diagnostics.put("credit_overdue_amount", decision.get("overdue_amount"));
        diagnostics.put("credit_overdue_state", decision.get("overdue_state"));
        env.write("sale.order", List.of(orderId), diagnostics);
    }
}
