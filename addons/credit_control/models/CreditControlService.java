package jodoo.addons.credit_control.models;

import jodoo.addons.account.models.AccountModels;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Exact credit evaluation over posted accounting facts (CC-002..CC-013). */
public final class CreditControlService {
    private static final List<String> POLICY_FIELDS = List.of(
            "id", "company_id", "partner_id", "credit_limit", "prepayment_percent",
            "prepayment_mode", "enforcement", "active");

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
        out.put("available_credit", 0.0d);
        out.put("required_amount", 0.0d);
        out.put("secured_amount", 0.0d);
        out.put("shortfall", 0.0d);
        out.put("enforcement", "block");
        out.put("state", "pass");
        out.put("allowed", true);
        if (policy == null) return out;

        double creditLimit = AccountModels.roundMoney(policy.get("credit_limit"));
        double percent = AccountModels.asNum(policy.get("prepayment_percent"));
        String mode = AccountModels.asText(policy.get("prepayment_mode"));
        String enforcement = AccountModels.asText(policy.get("enforcement"));
        if (mode.isEmpty()) mode = "either";
        if (enforcement.isEmpty()) enforcement = "block";
        double openAr = openReceivables(env, company, companyCurrency,
                AccountModels.asId(order.get("partner_id")));
        double availableCredit = Math.max(0.0d, DecimalMath.subtract(creditLimit, openAr));
        double required = percent <= 0.0d ? 0.0d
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
        double shortfall = Math.max(0.0d, DecimalMath.subtract(required, secured));
        boolean allowed = DecimalMath.compare(shortfall, 0.0d) <= 0 || "warn".equals(enforcement);
        String state = DecimalMath.compare(shortfall, 0.0d) <= 0 ? "pass"
                : "warn".equals(enforcement) ? "warn" : "prepayment_required";
        out.put("credit_limit", creditLimit);
        out.put("open_ar", openAr);
        out.put("available_credit", availableCredit);
        out.put("required_amount", required);
        out.put("secured_amount", secured);
        out.put("shortfall", shortfall);
        out.put("enforcement", enforcement);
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
