package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Analytic distribution validation and exact split into analytic lines
 * (ANA-003..ANA-005, ANA-007, ANA-008).
 */
public final class AccountAnalyticService {
    private AccountAnalyticService() {}

    /** Parses an analytic distribution JSON object into analytic account id -> percent. */
    public static Map<Integer, Double> parse(String raw) {
        Map<Integer, Double> out = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) return out;
        Object parsed;
        try {
            parsed = Json.parse(raw);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("invalid analytic distribution JSON", e);
        }
        if (!(parsed instanceof Map<?, ?> map))
            throw new IllegalArgumentException("analytic distribution must be a JSON object");
        for (Map.Entry<?, ?> e : map.entrySet()) {
            int accountId;
            try {
                accountId = Integer.parseInt(String.valueOf(e.getKey()).trim());
            } catch (NumberFormatException nfe) {
                throw new IllegalArgumentException("analytic account key must be numeric: " + e.getKey());
            }
            double percent = AccountModels.roundMoney(e.getValue());
            if (accountId <= 0 || percent <= 0 || percent > 100)
                throw new IllegalArgumentException("analytic distribution percent out of range");
            out.put(accountId, DecimalMath.add(out.getOrDefault(accountId, 0.0d), percent));
        }
        return out;
    }

    /** Validates plans, required dimensions, company boundary and exact 100% sums per plan. */
    public static void validateDistribution(Env env, int company, String raw) throws Exception {
        Map<Integer, Double> parsed = parse(raw);
        Map<Integer, Double> byPlan = new LinkedHashMap<>();
        List<Map<String, Object>> plans = env.searchRead("account.analytic.plan", List.of(),
                List.of("id", "name", "required", "company_id", "active"));
        for (Map.Entry<Integer, Double> e : parsed.entrySet()) {
            int accountId = e.getKey();
            Map<String, Object> account = AccountModels.row(env, "account.analytic.account",
                    accountId, List.of("id", "active", "company_id", "plan_id"));
            if (account.isEmpty() || !AccountModels.asBool(account.get("active")))
                throw new IllegalArgumentException("unknown or inactive analytic account #" + accountId);
            Integer accountCompany = AccountModels.asId(account.get("company_id"));
            if (accountCompany != null && accountCompany != company)
                throw new IllegalArgumentException("analytic account company differs from move company");
            Integer planId = AccountModels.asId(account.get("plan_id"));
            if (planId == null || planId <= 0)
                throw new IllegalArgumentException("analytic account #" + accountId + " has no plan");
            byPlan.put(planId, DecimalMath.add(byPlan.getOrDefault(planId, 0.0d), e.getValue()));
        }
        for (Map<String, Object> plan : plans) {
            if (!AccountModels.asBool(plan.get("active"))) continue;
            Integer planCompany = AccountModels.asId(plan.get("company_id"));
            if (planCompany != null && planCompany != 0 && planCompany != company) continue;
            int planId = ((Number) plan.get("id")).intValue();
            Double total = byPlan.get(planId);
            if (total == null || !DecimalMath.equals(total, 100.0d)) {
                if (AccountModels.asBool(plan.get("required")) || total != null)
                    throw new IllegalArgumentException("analytic plan "
                            + AccountModels.asText(plan.get("name"))
                            + " distribution must sum to 100, got "
                            + DecimalMath.format(total == null ? 0.0d : total, 2));
            }
        }
    }

    /** Splits a journal item amount into analytic lines with exact decimal remainder. */
    public static List<Integer> splitLine(Env env, int lineId) throws Exception {
        Map<String, Object> line = AccountModels.row(env, "account.move.line", lineId,
                AccountPostingService.LINE_FIELDS);
        if (line.isEmpty()) throw new IllegalArgumentException("unknown journal item #" + lineId);
        Map<Integer, Double> distribution = parse(AccountModels.asText(line.get("analytic_distribution")));
        if (distribution.isEmpty()) return List.of();
        int company = AccountModels.asId(line.get("company_id"));
        validateDistribution(env, company, AccountModels.asText(line.get("analytic_distribution")));
        List<Map<String, Object>> existing = env.searchRead("account.analytic.line",
                List.of(List.of("move_line_id", "=", lineId)), List.of("id"));
        if (!existing.isEmpty()) {
            List<Integer> ids = existing.stream()
                    .map(r -> ((Number) r.get("id")).intValue()).toList();
            env.unlink("account.analytic.line", ids);
        }
        double amount = AccountModels.asNum(line.get("balance"));
        double amountCurrency = AccountModels.asNum(line.get("amount_currency"));
        List<Integer> created = new ArrayList<>();
        double allocated = 0.0d;
        double allocatedCurrency = 0.0d;
        int count = distribution.size();
        int index = 0;
        for (Map.Entry<Integer, Double> e : distribution.entrySet()) {
            index++;
            int accountId = e.getKey();
            double percent = e.getValue();
            double portion = index == count
                    ? DecimalMath.round(DecimalMath.subtract(amount, allocated), 2)
                    : DecimalMath.round(DecimalMath.divide(
                            DecimalMath.multiply(amount, percent), 100.0d, 12), 2);
            double portionCurrency = index == count
                    ? DecimalMath.round(DecimalMath.subtract(amountCurrency, allocatedCurrency), 2)
                    : DecimalMath.round(DecimalMath.divide(
                            DecimalMath.multiply(amountCurrency, percent), 100.0d, 12), 2);
            allocated = DecimalMath.add(allocated, portion);
            allocatedCurrency = DecimalMath.add(allocatedCurrency, portionCurrency);
            Map<String, Object> account = AccountModels.row(env, "account.analytic.account",
                    accountId, List.of("plan_id"));
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("name", line.get("name"));
            vals.put("account_id", accountId);
            vals.put("plan_id", account.get("plan_id"));
            vals.put("move_id", line.get("move_id"));
            vals.put("move_line_id", lineId);
            vals.put("partner_id", line.get("partner_id"));
            vals.put("company_id", company);
            vals.put("currency_id", line.get("currency_id"));
            vals.put("date", line.get("date"));
            vals.put("amount", portion);
            vals.put("amount_currency", portionCurrency);
            vals.put("percentage", percent);
            created.add(env.create("account.analytic.line", vals));
        }
        return created;
    }

    /** Queries analytic lines by plan and account for reporting. */
    public static List<Map<String, Object>> analyticLines(Env env, Integer planId,
                                                          Integer accountId) throws Exception {
        List<Map<String, Object>> lines = env.searchRead("account.analytic.line", List.of(),
                List.of("id", "name", "account_id", "plan_id", "move_id", "move_line_id",
                        "partner_id", "company_id", "currency_id", "date", "amount",
                        "amount_currency", "percentage"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> line : lines) {
            if (planId != null && !planId.equals(AccountModels.asId(line.get("plan_id")))) continue;
            if (accountId != null && !accountId.equals(AccountModels.asId(line.get("account_id")))) continue;
            out.add(line);
        }
        return out;
    }
}
