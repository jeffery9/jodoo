package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Financial and analytic reports derived exclusively from posted journal items (REP-001..REP-006). */
public final class AccountReportService {
    private AccountReportService() {}

    /** Returns posted journal items with optional date/account/partner/journal filters. */
    public static List<Map<String, Object>> generalLedger(Env env, Map<String, Object> kw)
            throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        String from = AccountModels.optionalDate(options.get("date_from"), "date_from");
        String to = AccountModels.optionalDate(options.get("date_to"), "date_to");
        Integer accountId = AccountModels.asId(options.get("account_id"));
        Integer partnerId = AccountModels.asId(options.get("partner_id"));
        Integer journalId = AccountModels.asId(options.get("journal_id"));
        List<Map<String, Object>> out = new ArrayList<>();
        double debit = 0.0d;
        double credit = 0.0d;
        for (Map<String, Object> row : postedLines(env)) {
            String date = AccountModels.asText(row.get("date"));
            if (from != null && date.compareTo(from) < 0) continue;
            if (to != null && date.compareTo(to) > 0) continue;
            if (accountId != null && !accountId.equals(AccountModels.asId(row.get("account_id")))) continue;
            if (partnerId != null && !partnerId.equals(AccountModels.asId(row.get("partner_id")))) continue;
            if (journalId != null && !journalId.equals(AccountModels.asId(row.get("journal_id")))) continue;
            Map<String, Object> account = AccountModels.row(env, "account.account",
                    AccountModels.asId(row.get("account_id")), List.of("code", "name", "account_type"));
            Map<String, Object> move = AccountModels.row(env, "account.move",
                    AccountModels.asId(row.get("move_id")),
                    List.of("name", "ref", "move_type", "state", "source_model", "source_id"));
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("id", row.get("id"));
            line.put("date", date);
            line.put("move_id", row.get("move_id"));
            line.put("move_name", move.get("name"));
            line.put("ref", row.get("ref"));
            line.put("account_id", row.get("account_id"));
            line.put("account_code", account.get("code"));
            line.put("account_name", account.get("name"));
            line.put("account_type", account.get("account_type"));
            line.put("partner_id", row.get("partner_id"));
            line.put("journal_id", row.get("journal_id"));
            line.put("debit", AccountModels.asNum(row.get("debit")));
            line.put("credit", AccountModels.asNum(row.get("credit")));
            line.put("balance", AccountModels.asNum(row.get("balance")));
            line.put("amount_currency", AccountModels.asNum(row.get("amount_currency")));
            line.put("currency_id", row.get("currency_id"));
            line.put("amount_residual", AccountModels.asNum(row.get("amount_residual")));
            line.put("reconciled", AccountModels.asBool(row.get("reconciled")));
            line.put("source_model", row.get("source_model"));
            line.put("source_id", row.get("source_id"));
            debit = DecimalMath.add(debit, AccountModels.asNum(row.get("debit")));
            credit = DecimalMath.add(credit, AccountModels.asNum(row.get("credit")));
            out.add(line);
        }
        return out;
    }

    /** Trial balance grouped by account; verifies exact debit/credit equality. */
    public static Map<String, Object> trialBalance(Env env, Map<String, Object> kw) throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        List<Map<String, Object>> lines = generalLedger(env, options);
        Map<Integer, Map<String, Object>> byAccount = new LinkedHashMap<>();
        double totalDebit = 0.0d;
        double totalCredit = 0.0d;
        for (Map<String, Object> line : lines) {
            int accountId = AccountModels.asId(line.get("account_id"));
            Map<String, Object> agg = byAccount.computeIfAbsent(accountId, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("account_id", k);
                m.put("code", line.get("account_code"));
                m.put("name", line.get("account_name"));
                m.put("account_type", line.get("account_type"));
                m.put("debit", 0.0d);
                m.put("credit", 0.0d);
                m.put("balance", 0.0d);
                return m;
            });
            double d = AccountModels.asNum(line.get("debit"));
            double c = AccountModels.asNum(line.get("credit"));
            agg.put("debit", DecimalMath.add(AccountModels.asNum(agg.get("debit")), d));
            agg.put("credit", DecimalMath.add(AccountModels.asNum(agg.get("credit")), c));
            totalDebit = DecimalMath.add(totalDebit, d);
            totalCredit = DecimalMath.add(totalCredit, c);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> agg : byAccount.values()) {
            double balance = DecimalMath.round(DecimalMath.subtract(
                    AccountModels.asNum(agg.get("debit")), AccountModels.asNum(agg.get("credit"))), 2);
            agg.put("balance", balance);
            rows.add(agg);
        }
        rows.sort((a, b) -> AccountModels.asText(a.get("code"))
                .compareTo(AccountModels.asText(b.get("code"))));
        boolean balanced = DecimalMath.equals(totalDebit, totalCredit);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lines", rows);
        out.put("total_debit", AccountModels.roundMoney(totalDebit));
        out.put("total_credit", AccountModels.roundMoney(totalCredit));
        out.put("balanced", balanced);
        return out;
    }

    /** Balance sheet: assets equal liabilities plus equity including current profit. */
    public static Map<String, Object> balanceSheet(Env env, Map<String, Object> kw) throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        options = new LinkedHashMap<>(options);
        if (options.get("date_to") == null) options.put("date_to", LocalDate.now().toString());
        List<Map<String, Object>> lines = generalLedger(env, options);
        double assets = 0.0d;
        double liabilities = 0.0d;
        double equity = 0.0d;
        double income = 0.0d;
        double expense = 0.0d;
        for (Map<String, Object> line : lines) {
            double balance = AccountModels.asNum(line.get("balance"));
            String type = AccountModels.asText(line.get("account_type"));
            if (type.startsWith("asset_")) assets = DecimalMath.add(assets, balance);
            else if (type.startsWith("liability_")) liabilities = DecimalMath.subtract(liabilities, balance);
            else if ("equity".equals(type)) equity = DecimalMath.subtract(equity, balance);
            else if (type.startsWith("income")) income = DecimalMath.subtract(income, balance);
            else if (type.startsWith("expense")) expense = DecimalMath.add(expense, balance);
        }
        double profit = DecimalMath.round(DecimalMath.subtract(income, expense), 2);
        double totalEquity = DecimalMath.round(DecimalMath.add(equity, profit), 2);
        assets = AccountModels.roundMoney(assets);
        liabilities = AccountModels.roundMoney(liabilities);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("assets", assets);
        out.put("liabilities", liabilities);
        out.put("equity", totalEquity);
        out.put("opening_equity", AccountModels.roundMoney(equity));
        out.put("current_profit", profit);
        out.put("total_liabilities_and_equity", DecimalMath.round(DecimalMath.add(liabilities, totalEquity), 2));
        out.put("balanced", DecimalMath.equals(assets,
                DecimalMath.add(liabilities, totalEquity)));
        out.put("lines", lines);
        return out;
    }

    /** Profit and loss statement from posted income and expense journal items. */
    public static Map<String, Object> profitAndLoss(Env env, Map<String, Object> kw) throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        options = new LinkedHashMap<>(options);
        if (options.get("date_to") == null) options.put("date_to", LocalDate.now().toString());
        List<Map<String, Object>> lines = generalLedger(env, options);
        Map<Integer, Map<String, Object>> byAccount = new LinkedHashMap<>();
        double income = 0.0d;
        double expense = 0.0d;
        for (Map<String, Object> line : lines) {
            String type = AccountModels.asText(line.get("account_type"));
            if (!type.startsWith("income") && !type.startsWith("expense")) continue;
            double balance = AccountModels.asNum(line.get("balance"));
            int accountId = AccountModels.asId(line.get("account_id"));
            Map<String, Object> agg = byAccount.computeIfAbsent(accountId, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("account_id", k);
                m.put("code", line.get("account_code"));
                m.put("name", line.get("account_name"));
                m.put("account_type", type);
                m.put("amount", 0.0d);
                return m;
            });
            double amount = type.startsWith("income")
                    ? DecimalMath.subtract(0.0d, balance) : balance;
            agg.put("amount", DecimalMath.add(AccountModels.asNum(agg.get("amount")), amount));
            if (type.startsWith("income")) income = DecimalMath.add(income, amount);
            else expense = DecimalMath.add(expense, amount);
        }
        List<Map<String, Object>> rows = new ArrayList<>(byAccount.values());
        rows.sort((a, b) -> AccountModels.asText(a.get("code"))
                .compareTo(AccountModels.asText(b.get("code"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("income", AccountModels.roundMoney(income));
        out.put("expense", AccountModels.roundMoney(expense));
        out.put("net_profit", DecimalMath.round(DecimalMath.subtract(income, expense), 2));
        out.put("lines", rows);
        return out;
    }

    /** Aged receivable or payable report over unreconciled residual journal items. */
    public static Map<String, Object> agedBalances(Env env, boolean receivable,
                                                   Map<String, Object> kw) throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        String asOf = AccountModels.optionalDate(options.get("as_of_date"), "as_of_date") == null
                ? LocalDate.now().toString()
                : AccountModels.requiredDate(options.get("as_of_date"), "as_of_date");
        LocalDate today = LocalDate.parse(asOf);
        String wanted = receivable ? "asset_receivable" : "liability_payable";
        List<Map<String, Object>> rows = new ArrayList<>();
        double[] buckets = new double[5];
        double total = 0.0d;
        for (Map<String, Object> line : postedLines(env)) {
            Map<String, Object> account = AccountModels.row(env, "account.account",
                    AccountModels.asId(line.get("account_id")), List.of("account_type"));
            if (!wanted.equals(account.get("account_type"))) continue;
            double residual = AccountModels.asNum(line.get("amount_residual"));
            if (residual <= 0.005d) continue;
            String maturity = line.get("date_maturity") == null
                    ? AccountModels.asText(line.get("date"))
                    : AccountModels.asText(line.get("date_maturity"));
            long days = ChronoUnit.DAYS.between(LocalDate.parse(maturity), today);
            int bucket = days <= 0 ? 0 : days <= 30 ? 1 : days <= 60 ? 2 : days <= 90 ? 3 : 4;
            buckets[bucket] = DecimalMath.add(buckets[bucket], residual);
            total = DecimalMath.add(total, residual);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", line.get("id"));
            item.put("move_id", line.get("move_id"));
            item.put("date", line.get("date"));
            item.put("date_maturity", maturity);
            item.put("days_overdue", Math.max(0L, days));
            item.put("bucket", bucketName(bucket));
            item.put("partner_id", line.get("partner_id"));
            item.put("account_id", line.get("account_id"));
            item.put("currency_id", line.get("currency_id"));
            item.put("amount_residual", residual);
            item.put("amount_residual_currency", AccountModels.asNum(line.get("amount_residual_currency")));
            item.put("source_model", line.get("source_model"));
            item.put("source_id", line.get("source_id"));
            rows.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", receivable ? "receivable" : "payable");
        out.put("as_of_date", asOf);
        out.put("lines", rows);
        out.put("current", AccountModels.roundMoney(buckets[0]));
        out.put("1_30", AccountModels.roundMoney(buckets[1]));
        out.put("31_60", AccountModels.roundMoney(buckets[2]));
        out.put("61_90", AccountModels.roundMoney(buckets[3]));
        out.put("91_plus", AccountModels.roundMoney(buckets[4]));
        out.put("total", AccountModels.roundMoney(total));
        return out;
    }

    private static String bucketName(int bucket) {
        return switch (bucket) {
            case 0 -> "current";
            case 1 -> "1_30";
            case 2 -> "31_60";
            case 3 -> "61_90";
            default -> "91_plus";
        };
    }

    /** Analytic report grouped by analytic account, separating revenue and expense. */
    public static Map<String, Object> analyticReport(Env env, Map<String, Object> kw) throws Exception {
        Map<String, Object> options = kw == null ? Map.of() : kw;
        Integer planId = AccountModels.asId(options.get("plan_id"));
        Integer accountId = AccountModels.asId(options.get("account_id"));
        Map<Integer, Map<String, Object>> byAccount = new LinkedHashMap<>();
        double revenue = 0.0d;
        double expense = 0.0d;
        List<Map<String, Object>> lines = AccountAnalyticService.analyticLines(env, planId, accountId);
        for (Map<String, Object> line : lines) {
            int analyticAccount = AccountModels.asId(line.get("account_id"));
            Map<String, Object> acc = AccountModels.row(env, "account.analytic.account",
                    analyticAccount, List.of("name", "code", "plan_id"));
            Map<String, Object> agg = byAccount.computeIfAbsent(analyticAccount, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("account_id", k);
                m.put("name", acc.get("name"));
                m.put("code", acc.get("code"));
                m.put("plan_id", acc.get("plan_id"));
                m.put("amount", 0.0d);
                m.put("revenue", 0.0d);
                m.put("expense", 0.0d);
                return m;
            });
            double amount = AccountModels.asNum(line.get("amount"));
            double rev = 0.0d;
            double exp = 0.0d;
            Integer moveLineId = AccountModels.asId(line.get("move_line_id"));
            if (moveLineId != null) {
                Map<String, Object> moveLine = AccountModels.row(env, "account.move.line",
                        moveLineId, List.of("account_id"));
                Integer account = AccountModels.asId(moveLine.get("account_id"));
                if (account != null) {
                    String type = AccountModels.asText(AccountModels.row(env, "account.account",
                            account, List.of("account_type")).get("account_type"));
                    if (type.startsWith("income")) rev = DecimalMath.subtract(0.0d, amount);
                    else if (type.startsWith("expense")) exp = amount;
                }
            }
            agg.put("amount", DecimalMath.add(AccountModels.asNum(agg.get("amount")), amount));
            agg.put("revenue", DecimalMath.add(AccountModels.asNum(agg.get("revenue")), rev));
            agg.put("expense", DecimalMath.add(AccountModels.asNum(agg.get("expense")), exp));
            revenue = DecimalMath.add(revenue, rev);
            expense = DecimalMath.add(expense, exp);
        }
        List<Map<String, Object>> rows = new ArrayList<>(byAccount.values());
        rows.sort((a, b) -> AccountModels.asText(a.get("code"))
                .compareTo(AccountModels.asText(b.get("code"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lines", rows);
        out.put("analytic_lines", lines);
        out.put("revenue", AccountModels.roundMoney(revenue));
        out.put("expense", AccountModels.roundMoney(expense));
        out.put("profit", DecimalMath.round(DecimalMath.subtract(revenue, expense), 2));
        return out;
    }

    /** Drill-down chain from a journal item back to its originating business document (REP-006). */
    public static Map<String, Object> drillDown(Env env, int moveLineId) throws Exception {
        Map<String, Object> line = AccountModels.row(env, "account.move.line", moveLineId,
                AccountPostingService.LINE_FIELDS);
        if (line.isEmpty()) throw new IllegalArgumentException("unknown journal item #" + moveLineId);
        Integer moveId = AccountModels.asId(line.get("move_id"));
        Map<String, Object> move = moveId == null ? Map.of()
                : AccountModels.row(env, "account.move", moveId, AccountPostingService.MOVE_FIELDS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("journal_item_id", moveLineId);
        out.put("journal_entry_id", moveId);
        out.put("journal_entry_name", move.get("name"));
        out.put("move_type", move.get("move_type"));
        out.put("source_model", line.get("source_model") != null
                ? line.get("source_model") : move.get("source_model"));
        out.put("source_id", line.get("source_id") != null
                ? line.get("source_id") : move.get("source_id"));
        return out;
    }

    private static List<Map<String, Object>> postedLines(Env env) throws Exception {
        return env.searchRead("account.move.line", List.of(List.of("state", "=", "posted")),
                List.of("id", "move_id", "date", "date_maturity", "ref", "name", "journal_id",
                        "company_id", "currency_id", "account_id", "partner_id", "debit",
                        "credit", "balance", "amount_currency", "amount_residual",
                        "amount_residual_currency", "reconciled", "source_model", "source_id"));
    }
}
