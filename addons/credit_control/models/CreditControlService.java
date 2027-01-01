package jodoo.addons.credit_control.models;

import jodoo.addons.account.models.AccountModels;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact credit evaluation over posted accounting facts (CC-002..CC-024). */
public final class CreditControlService {
    private static final List<String> POLICY_FIELDS = List.of(
            "id", "company_id", "partner_id", "credit_limit", "prepayment_percent",
            "prepayment_mode", "enforcement", "overdue_action", "overdue_grace_days", "active");

    private CreditControlService() {}

    /** Evaluates one sales order; never creates or modifies accounting records. */
    public static Map<String, Object> evaluate(Env env, int orderId) throws Exception {
        Map<String, Object> order = AccountModels.row(env, "sale.order", orderId,
                List.of("id", "name", "partner_id", "company_id", "currency_id", "date", "state"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
        int company = AccountModels.companyOf(env, AccountModels.asId(order.get("company_id")));
        int companyCurrency = AccountPostingService.companyCurrency(env, company);
        Integer orderCurrency = AccountModels.asId(order.get("currency_id"));
        if (orderCurrency == null) orderCurrency = companyCurrency;
        double orderTotal = 0.0d;
        for (Map<String, Object> line : env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", orderId)),
                List.of("quantity", "price_unit"))) {
            orderTotal = DecimalMath.add(orderTotal, DecimalMath.multiply(
                    AccountModels.asNum(line.get("quantity")),
                    AccountModels.asNum(line.get("price_unit"))));
        }
        orderTotal = AccountModels.roundMoney(convert(env, orderTotal, orderCurrency,
                companyCurrency, AccountModels.asText(order.get("date")), company));
        Map<String, Object> policy = resolvePolicy(env, company,
                AccountModels.asId(order.get("partner_id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("policy_id", policy == null ? null : ((Number) policy.get("id")).intValue());
        out.put("order_total", orderTotal);
        out.put("company_currency_id", companyCurrency);
        out.put("credit_limit", 0.0d);
        out.put("open_ar", 0.0d);
        out.put("open_orders", 0.0d);
        out.put("credit_balance", 0.0d);
        out.put("projected_balance", 0.0d);
        out.put("balance_gap", 0.0d);
        out.put("available_credit", 0.0d);
        out.put("required_amount", 0.0d);
        out.put("secured_amount", 0.0d);
        out.put("shortfall", 0.0d);
        out.put("enforcement", "block");
        out.put("overdue_amount", 0.0d);
        out.put("overdue_action", "block");
        out.put("overdue_grace_days", 0);
        out.put("overdue_state", "none");
        out.put("prepayment_state", "pass");
        out.put("balance_state", "pass");
        out.put("reason", null);
        out.put("state", "pass");
        out.put("allowed", true);
        if (policy == null) return out;

        double creditLimit = AccountModels.roundMoney(policy.get("credit_limit"));
        double percent = AccountModels.asNum(policy.get("prepayment_percent"));
        String mode = AccountModels.asText(policy.get("prepayment_mode"));
        String enforcement = AccountModels.asText(policy.get("enforcement"));
        String overdueAction = AccountModels.asText(policy.get("overdue_action"));
        if (mode.isEmpty()) mode = "either";
        if (enforcement.isEmpty()) enforcement = "block";
        if (overdueAction.isEmpty()) overdueAction = "block";
        int overdueGraceDays = 0;
        if (policy.get("overdue_grace_days") instanceof Number grace)
            overdueGraceDays = Math.max(0, grace.intValue());
        double openAr = openReceivables(env, company, companyCurrency,
                AccountModels.asId(order.get("partner_id")));
        double openOrders = openOrders(env, company, companyCurrency,
                AccountModels.asId(order.get("partner_id")));
        double creditBalance = DecimalMath.subtract(
                DecimalMath.subtract(creditLimit, openAr), openOrders);
        double availableCredit = Math.max(0.0d, DecimalMath.subtract(creditLimit, openAr));
        double percentAmount = percent <= 0.0d ? 0.0d
                : AccountModels.roundMoney(DecimalMath.multiply(orderTotal,
                        DecimalMath.divide(percent, 100.0d)));
        double secured = 0.0d;
        if (!"customer_prepayment".equals(mode))
            secured = DecimalMath.add(secured, downPaymentTotal(env, orderId,
                    companyCurrency, AccountModels.asText(order.get("date")), company));
        if (!"down_payment_invoice".equals(mode))
            secured = DecimalMath.add(secured, customerPrepaymentTotal(env, orderId,
                    companyCurrency, AccountModels.asText(order.get("date")), company));
        secured = AccountModels.roundMoney(secured);
        double balanceGap = Math.max(0.0d, DecimalMath.subtract(0.0d, creditBalance));
        double required = Math.max(percentAmount, balanceGap);
        double projectedBalance = DecimalMath.add(creditBalance, secured);
        double shortfall = Math.max(0.0d, DecimalMath.subtract(required, secured));
        double overdue = overdueReceivables(env, company, companyCurrency,
                AccountModels.asId(order.get("partner_id")), overdueGraceDays);
        String overdueState = DecimalMath.compare(overdue, 0.0d) > 0 ? overdueAction : "none";
        boolean prepaymentBlocking = DecimalMath.compare(shortfall, 0.0d) > 0
                && "block".equals(enforcement);
        boolean balanceBlocking = DecimalMath.compare(projectedBalance, 0.0d) < 0
                && "block".equals(enforcement);
        boolean overdueBlocking = "block".equals(overdueState);
        String prepaymentState = DecimalMath.compare(shortfall, 0.0d) <= 0 ? "pass"
                : "warn".equals(enforcement) ? "warn" : "prepayment_required";
        String balanceState = DecimalMath.compare(projectedBalance, 0.0d) >= 0 ? "pass"
                : "warn".equals(enforcement) ? "warn" : "balance_exceeded";
        boolean allowed = !prepaymentBlocking && !balanceBlocking && !overdueBlocking;
        String state;
        String reason;
        if (prepaymentBlocking) {
            state = "prepayment_required";
            reason = "credit control requires prepayment of " + shortfall;
        } else if (balanceBlocking) {
            state = "balance_exceeded";
            reason = "credit control balance exceeds the limit by "
                    + DecimalMath.round(DecimalMath.subtract(0.0d, projectedBalance), 2);
        } else if (overdueBlocking) {
            state = "overdue_blocked";
            reason = "credit control blocks due to overdue receivables of " + overdue;
        } else if ("warn".equals(prepaymentState) || "warn".equals(balanceState)
                || "warn".equals(overdueState)) {
            state = "warn";
            reason = null;
        } else {
            state = "pass";
            reason = null;
        }
        out.put("credit_limit", creditLimit);
        out.put("open_ar", openAr);
        out.put("open_orders", openOrders);
        out.put("credit_balance", creditBalance);
        out.put("projected_balance", projectedBalance);
        out.put("balance_gap", balanceGap);
        out.put("available_credit", availableCredit);
        out.put("required_amount", required);
        out.put("secured_amount", secured);
        out.put("shortfall", shortfall);
        out.put("enforcement", enforcement);
        out.put("overdue_amount", overdue);
        out.put("overdue_action", overdueAction);
        out.put("overdue_grace_days", overdueGraceDays);
        out.put("overdue_state", overdueState);
        out.put("prepayment_state", prepaymentState);
        out.put("balance_state", balanceState);
        out.put("reason", reason);
        out.put("state", state);
        out.put("allowed", allowed);
        return out;
    }

    /** True when an active policy requires a deposit that is not yet secured (CC-008). */
    public static boolean requiresPrepaymentOnDraft(Env env, int orderId) throws Exception {
        Map<String, Object> decision = evaluate(env, orderId);
        return decision.get("policy_id") != null
                && DecimalMath.compare((Double) decision.get("required_amount"), 0.0d) > 0
                && DecimalMath.compare((Double) decision.get("shortfall"), 0.0d) > 0;
    }

    private static Map<String, Object> resolvePolicy(Env env, int company, Integer partner)
            throws Exception {
        List<Map<String, Object>> rows = env.searchRead(CreditControlPolicy._name,
                List.of(
                        List.of("company_id", "=", company),
                        List.of("active", "=", true)),
                POLICY_FIELDS);
        Map<String, Object> fallback = null;
        for (Map<String, Object> row : rows) {
            Integer rowPartner = AccountModels.asId(row.get("partner_id"));
            if (partner != null && partner.equals(rowPartner)) return row;
            if (rowPartner == null) fallback = row;
        }
        return fallback;
    }

    private static double openReceivables(Env env, int company, int companyCurrency,
                                          Integer partner) throws Exception {
        if (partner == null) return 0.0d;
        double total = 0.0d;
        for (Map<String, Object> move : env.searchRead("account.move",
                List.of(
                        List.of("move_type", "=", "out_invoice"),
                        List.of("partner_id", "=", partner),
                        List.of("company_id", "=", company),
                        List.of("state", "=", "posted")),
                List.of("currency_id", "date", "amount_residual"))) {
            Integer currency = AccountModels.asId(move.get("currency_id"));
            total = DecimalMath.add(total, convert(env,
                    AccountModels.asNum(move.get("amount_residual")),
                    currency == null ? companyCurrency : currency,
                    companyCurrency, AccountModels.asText(move.get("date")), company));
        }
        return AccountModels.roundMoney(total);
    }

    /** Residual of posted trade receivables whose due date is older than today minus grace days.
     *  Down payment invoices are excluded: they are the deposit instrument itself and their
     *  unpaid residual already affects open_ar and credit_balance. */
    private static double overdueReceivables(Env env, int company, int companyCurrency,
                                             Integer partner, int graceDays) throws Exception {
        if (partner == null) return 0.0d;
        LocalDate cutoff = LocalDate.now().minusDays(graceDays);
        double total = 0.0d;
        for (Map<String, Object> move : env.searchRead("account.move",
                List.of(
                        List.of("move_type", "=", "out_invoice"),
                        List.of("partner_id", "=", partner),
                        List.of("company_id", "=", company),
                        List.of("state", "=", "posted"),
                        List.of("is_down_payment", "=", false)),
                List.of("currency_id", "date", "amount_residual", "invoice_date_due"))) {
            String due = AccountModels.asText(move.get("invoice_date_due"));
            if (due == null || due.isEmpty()) continue;
            try {
                if (!LocalDate.parse(due).isBefore(cutoff)) continue;
            } catch (DateTimeParseException e) {
                continue;
            }
            Integer currency = AccountModels.asId(move.get("currency_id"));
            total = DecimalMath.add(total, convert(env,
                    AccountModels.asNum(move.get("amount_residual")),
                    currency == null ? companyCurrency : currency,
                    companyCurrency, AccountModels.asText(move.get("date")), company));
        }
        return AccountModels.roundMoney(total);
    }

    /** Remaining unfulfilled amount of confirmed/done orders that will continue fulfillment. */
    private static double openOrders(Env env, int company, int companyCurrency,
                                     Integer partner) throws Exception {
        if (partner == null) return 0.0d;
        double total = 0.0d;
        for (Map<String, Object> order : env.searchRead("sale.order",
                List.of(
                        List.of("partner_id", "=", partner),
                        List.of("company_id", "=", company),
                        List.of("state", "in", List.of("confirmed", "done"))),
                List.of("id", "currency_id", "date"))) {
            int orderId = ((Number) order.get("id")).intValue();
            Integer currency = AccountModels.asId(order.get("currency_id"));
            int fromCurrency = currency == null ? companyCurrency : currency;
            String date = AccountModels.asText(order.get("date"));
            for (Map<String, Object> line : env.searchRead("sale.order.line",
                    List.of(List.of("order_id", "=", orderId)),
                    List.of("quantity", "price_unit", "qty_delivered", "will_fulfill"))) {
                if (!AccountModels.asBool(line.get("will_fulfill"))) continue;
                double remaining = DecimalMath.subtract(
                        AccountModels.asNum(line.get("quantity")),
                        AccountModels.asNum(line.get("qty_delivered")));
                if (DecimalMath.compare(remaining, 0.0d) <= 0) continue;
                double amount = DecimalMath.multiply(remaining,
                        AccountModels.asNum(line.get("price_unit")));
                total = DecimalMath.add(total, convert(env, amount, fromCurrency,
                        companyCurrency, date, company));
            }
        }
        return AccountModels.roundMoney(total);
    }

    private static double downPaymentTotal(Env env, int orderId, int companyCurrency,
                                           String date, int company) throws Exception {
        double total = 0.0d;
        for (Map<String, Object> move : env.searchRead("account.move",
                List.of(
                        List.of("source_model", "=", "sale.order"),
                        List.of("source_id", "=", orderId),
                        List.of("move_type", "=", "out_invoice"),
                        List.of("is_down_payment", "=", true),
                        List.of("state", "=", "posted")),
                List.of("currency_id", "date", "amount_total"))) {
            Integer currency = AccountModels.asId(move.get("currency_id"));
            total = DecimalMath.add(total, convert(env,
                    AccountModels.asNum(move.get("amount_total")),
                    currency == null ? companyCurrency : currency,
                    companyCurrency, date, company));
        }
        return total;
    }

    private static double customerPrepaymentTotal(Env env, int orderId, int companyCurrency,
                                                  String date, int company) throws Exception {
        double total = 0.0d;
        for (Map<String, Object> payment : env.searchRead("account.payment",
                List.of(
                        List.of("source_model", "=", "sale.order"),
                        List.of("source_id", "=", orderId),
                        List.of("payment_type", "=", "inbound"),
                        List.of("is_prepayment", "=", true),
                        List.of("state", "=", "posted")),
                List.of("currency_id", "amount"))) {
            Integer currency = AccountModels.asId(payment.get("currency_id"));
            total = DecimalMath.add(total, convert(env,
                    AccountModels.asNum(payment.get("amount")),
                    currency == null ? companyCurrency : currency,
                    companyCurrency, date, company));
        }
        return total;
    }

    private static double convert(Env env, double amount, Integer from, int to,
                                  String date, int company) throws Exception {
        if (from == null || from == to) return amount;
        return CurrencyService.convert(env, from, to, amount, date, company, true);
    }
}
