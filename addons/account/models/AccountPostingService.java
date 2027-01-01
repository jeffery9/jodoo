package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.res.CompanyService;
import jodoo.core.res.CurrencyService;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Posting engine: validates double-entry invariants, lock dates, tax/analytic
 * requirements and immutability, and posts or reverses moves atomically
 * (P-01, AC-007..AC-009, §12.1).
 */
public final class AccountPostingService {
    public static final List<String> MOVE_FIELDS = List.of(
            "name", "ref", "move_type", "state", "payment_state", "date", "invoice_date",
            "invoice_date_due", "journal_id", "company_id", "currency_id",
            "company_currency_id", "partner_id", "invoice_payment_term_id",
            "fiscal_position_id", "amount_untaxed", "amount_tax", "amount_total",
            "amount_paid", "amount_residual", "source_model", "source_id",
            "reversed_id", "origin", "narration", "posted_at", "posted_fingerprint");

    public static final List<String> LINE_FIELDS = List.of(
            "move_id", "move_type", "state", "name", "ref", "date", "date_maturity",
            "journal_id", "company_id", "company_currency_id", "currency_id", "account_id",
            "partner_id", "debit", "credit", "balance", "amount_currency", "tax_ids",
            "tax_line_id", "tax_base_amount", "reconciled", "amount_residual",
            "amount_residual_currency", "full_reconcile_id", "analytic_distribution",
            "source_model", "source_id", "blocked");

    private static final Set<String> POSTED_MOVE_WRITABLE = Set.of(
            "payment_state", "amount_paid", "amount_residual", "reversed_id");
    private static final Set<String> POSTED_PAYMENT_WRITABLE = Set.of(
            "reconciled_amount", "residual", "state");
    private static final Set<String> AMOUNT_KEYS = Set.of(
            "debit", "credit", "balance", "amount_currency", "amount_residual",
            "amount_residual_currency", "amount", "amount_total", "amount_tax",
            "amount_untaxed", "amount_paid", "residual", "reconciled_amount");

    private AccountPostingService() {}

    /** Runs an accounting mutation in one fail-closed transaction. */
    public static <T> T inTransaction(Env env, TxAction<T> action) throws Exception {
        boolean outer = env.transactionActive();
        if (!outer) env.beginTransaction();
        try {
            T result = action.run();
            if (!outer) env.commitTransaction();
            return result;
        } catch (Exception e) {
            if (!outer) env.rollbackTransaction();
            throw e;
        }
    }

    @FunctionalInterface
    public interface TxAction<T> {
        T run() throws Exception;
    }

    /** Creates a draft move and its lines atomically, normalizing exact amounts. */
    public static int createMove(Env env, Map<String, Object> vals,
                                 List<Map<String, Object>> lines) throws Exception {
        return inTransaction(env, () -> {
            Map<String, Object> move = new LinkedHashMap<>(vals);
            int journalId = AccountModels.relationId(move.get("journal_id"), "journal_id");
            Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                    List.of("company_id", "currency_id", "type", "active"));
            if (journal.isEmpty()) throw new IllegalArgumentException("unknown journal #" + journalId);
            if (!AccountModels.asBool(journal.get("active")))
                throw new IllegalArgumentException("inactive journal #" + journalId);
            int company = AccountModels.companyOf(env,
                    AccountModels.asId(move.get("company_id")));
            Integer journalCompany = AccountModels.asId(journal.get("company_id"));
            if (journalCompany != null && journalCompany != company)
                throw new IllegalArgumentException("journal company differs from move company");
            int companyCurrency = companyCurrency(env, company);
            Integer currency = AccountModels.asId(move.get("currency_id"));
            if (currency == null) currency = AccountModels.asId(journal.get("currency_id"));
            if (currency == null) currency = companyCurrency;
            int currencyId = currency;
            String date = AccountModels.requiredDate(move.get("date"), "accounting date");
            assertNotLocked(env, date, company);
            move.put("company_id", company);
            move.put("company_currency_id", companyCurrency);
            move.put("currency_id", currencyId);
            move.put("date", date);
            move.putIfAbsent("invoice_date", date);
            move.put("state", "draft");
            move.put("payment_state", "not_paid");
            move.put("amount_paid", 0.0d);
            move.put("amount_residual", 0.0d);
            move.put("amount_untaxed", AccountModels.roundMoney(move.get("amount_untaxed")));
            move.put("amount_tax", AccountModels.roundMoney(move.get("amount_tax")));
            move.put("amount_total", AccountModels.roundMoney(move.get("amount_total")));
            int moveId = env.create("account.move", move);
            if (lines != null) {
                for (Map<String, Object> line : lines) {
                    createLine(env, moveId, line);
                }
            }
            syncMoveTotals(env, moveId);
            AccountAuditLogService.log(env, "create", "account.move", moveId, company);
            return moveId;
        });
    }

    /** Creates one normalized journal item for an existing move. */
    public static int createLine(Env env, int moveId, Map<String, Object> raw) throws Exception {
        Map<String, Object> move = AccountModels.row(env, "account.move", moveId, MOVE_FIELDS);
        if (move.isEmpty()) throw new IllegalArgumentException("unknown account.move #" + moveId);
        if (!"draft".equals(move.get("state")))
            throw new IllegalArgumentException("cannot add journal items to a posted move");
        Map<String, Object> vals = new LinkedHashMap<>(raw);
        int accountId = AccountModels.relationId(vals.get("account_id"), "account_id");
        Map<String, Object> account = AccountModels.row(env, "account.account", accountId,
                List.of("active", "deprecated", "company_id", "account_type", "reconcile"));
        if (account.isEmpty()) throw new IllegalArgumentException("unknown account #" + accountId);
        if (!AccountModels.asBool(account.get("active")) || AccountModels.asBool(account.get("deprecated")))
            throw new IllegalArgumentException("inactive or deprecated account #" + accountId);
        int company = AccountModels.asId(move.get("company_id"));
        Integer accountCompany = AccountModels.asId(account.get("company_id"));
        if (accountCompany != null && accountCompany != company)
            throw new IllegalArgumentException("account company differs from move company");
        double debit = AccountModels.roundMoney(vals.get("debit"));
        double credit = AccountModels.roundMoney(vals.get("credit"));
        if (debit < 0 || credit < 0)
            throw new IllegalArgumentException("debit and credit must be non-negative");
        if (debit > 0 && credit > 0)
            throw new IllegalArgumentException("a journal item cannot carry both debit and credit");
        if (debit == 0 && credit == 0 && vals.get("balance") != null) {
            double balance = AccountModels.roundMoney(vals.get("balance"));
            if (balance > 0) debit = balance;
            else credit = AccountModels.roundMoney(-balance);
        }
        double balance = AccountModels.roundMoney(debit - credit);
        int currency = AccountModels.asId(move.get("currency_id"));
        double amountCurrency;
        if (vals.containsKey("amount_currency")) {
            amountCurrency = AccountModels.roundMoney(vals.get("amount_currency"));
        } else {
            String date = AccountModels.asText(vals.getOrDefault("date", move.get("date")));
            amountCurrency = currency == AccountModels.asId(move.get("company_currency_id"))
                    ? balance
                    : CurrencyService.convert(env, AccountModels.asId(move.get("company_currency_id")),
                            currency, balance, date, company, true);
        }
        boolean reconciled = AccountModels.asBool(account.get("reconcile"));
        vals.put("move_id", moveId);
        vals.put("move_type", move.get("move_type"));
        vals.put("state", "draft");
        vals.put("company_id", company);
        vals.put("company_currency_id", move.get("company_currency_id"));
        vals.put("currency_id", currency);
        vals.put("journal_id", vals.getOrDefault("journal_id", move.get("journal_id")));
        vals.put("date", vals.getOrDefault("date", move.get("date")));
        vals.put("date_maturity", vals.getOrDefault("date_maturity", move.get("date")));
        vals.put("account_id", accountId);
        vals.put("debit", debit);
        vals.put("credit", credit);
        vals.put("balance", balance);
        vals.put("amount_currency", amountCurrency);
        vals.put("name", vals.getOrDefault("name", move.get("name") == null
                ? "" : move.get("name")));
        vals.put("tax_base_amount", AccountModels.roundMoney(vals.get("tax_base_amount")));
        vals.put("reconciled", false);
        vals.put("amount_residual", reconciled ? Math.abs(balance) : 0.0d);
        vals.put("amount_residual_currency", reconciled ? Math.abs(amountCurrency) : 0.0d);
        vals.put("full_reconcile_id", null);
        if (vals.get("tax_ids") == null) vals.put("tax_ids", List.of());
        if (vals.get("analytic_distribution") != null) {
            AccountAnalyticService.validateDistribution(env, company,
                    AccountModels.asText(vals.get("analytic_distribution")));
        }
        for (String key : new ArrayList<>(vals.keySet())) {
            if (!LINE_FIELDS.contains(key)) vals.remove(key);
        }
        int lineId = env.create("account.move.line", vals);
        return lineId;
    }

    /** Recomputes the move's untaxed, tax and total amounts from its lines. */
    public static void syncMoveTotals(Env env, int moveId) throws Exception {
        Map<String, Object> move = AccountModels.row(env, "account.move", moveId, MOVE_FIELDS);
        if (move.isEmpty()) return;
        List<Map<String, Object>> lines = env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", moveId)),
                List.of("debit", "credit", "balance", "tax_line_id", "account_id", "reconciled"));
        double tax = 0.0d;
        double total = 0.0d;
        boolean invoice = List.of("out_invoice", "in_invoice", "out_refund", "in_refund")
                .contains(AccountModels.asText(move.get("move_type")));
        for (Map<String, Object> line : lines) {
            double balance = AccountModels.asNum(line.get("balance"));
            if (line.get("tax_line_id") != null) tax = DecimalMath.add(tax, Math.abs(balance));
            Integer accountId = AccountModels.asId(line.get("account_id"));
            if (accountId == null) continue;
            boolean counted = invoice ? isArAp(env, accountId) : isReceivableOrPayable(env, accountId);
            if (counted) total = DecimalMath.add(total, Math.abs(balance));
        }
        double declaredTotal = AccountModels.asNum(move.get("amount_total"));
        if (declaredTotal > 0 && total == 0) total = declaredTotal;
        double untaxed = AccountModels.roundMoney(DecimalMath.subtract(total, tax));
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("amount_tax", AccountModels.roundMoney(tax));
        update.put("amount_total", AccountModels.roundMoney(total));
        update.put("amount_untaxed", untaxed);
        update.put("amount_residual", AccountModels.roundMoney(total - AccountModels.asNum(move.get("amount_paid"))));
        env.write("account.move", List.of(moveId), update);
    }

    private static boolean isArAp(Env env, int accountId) throws Exception {
        Map<String, Object> a = AccountModels.row(env, "account.account", accountId,
                List.of("account_type", "reconcile"));
        String type = AccountModels.asText(a.get("account_type"));
        return ("asset_receivable".equals(type) || "liability_payable".equals(type))
                && AccountModels.asBool(a.get("reconcile"));
    }

    private static boolean isReceivableOrPayable(Env env, int accountId) {
        Map<String, Object> a = AccountModels.row(env, "account.account", accountId,
                List.of("account_type", "reconcile"));
        String type = AccountModels.asText(a.get("account_type"));
        return "asset_receivable".equals(type) || "liability_payable".equals(type)
                || Boolean.TRUE.equals(a.get("reconcile"))
                && ("asset_current".equals(type) || "liability_current".equals(type));
    }

    /** Validates all posting invariants and posts each selected draft move. */
    public static List<Integer> post(Env env, List<Integer> ids) throws Exception {
        return inTransaction(env, () -> {
            List<Integer> posted = new ArrayList<>();
            for (int id : ids) {
                Map<String, Object> move = AccountModels.row(env, "account.move", id, MOVE_FIELDS);
                if (move.isEmpty()) throw new IllegalArgumentException("unknown account.move #" + id);
                String state = AccountModels.asText(move.get("state"));
                if ("posted".equals(state)) throw new IllegalArgumentException("move is already posted");
                if (!"draft".equals(state)) throw new IllegalArgumentException("cancelled move cannot be posted");
                assertNotLocked(env, AccountModels.asText(move.get("date")),
                        AccountModels.asId(move.get("company_id")));
                List<Map<String, Object>> lines = moveLines(env, id);
                validateBalance(env, move, lines);
                validateDatesAndCompanies(env, move, lines);
                String name = AccountModels.asText(move.get("name"));
                if (name.isBlank()) name = AccountModels.entryName(env,
                        AccountModels.asId(move.get("journal_id")));
                List<Integer> lineIds = new ArrayList<>();
                for (Map<String, Object> line : lines) {
                    int lineId = ((Number) line.get("id")).intValue();
                    lineIds.add(lineId);
                    if (line.get("analytic_distribution") != null
                            && !AccountModels.asText(line.get("analytic_distribution")).isBlank()) {
                        AccountAnalyticService.splitLine(env, lineId);
                    }
                }
                env.write("account.move", List.of(id), Map.of(
                        "name", name,
                        "state", "posted",
                        "posted_at", java.time.Instant.now().toString(),
                        "posted_fingerprint", moveFingerprint(move)));
                if (!lineIds.isEmpty()) env.write("account.move.line", lineIds, Map.of("state", "posted"));
                AccountAuditLogService.log(env, "post", "account.move", id,
                        AccountModels.asId(move.get("company_id")));
                posted.add(id);
            }
            return posted;
        });
    }

    /** Posts all draft moves matching a domain. */
    public static Map<String, Object> postDomain(Env env, List<Object> domain) throws Exception {
        List<Map<String, Object>> rows = env.searchRead("account.move",
                domain == null ? List.of() : domain, List.of("id", "state"));
        List<Integer> ids = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if ("draft".equals(row.get("state"))) ids.add(((Number) row.get("id")).intValue());
        }
        return Map.of("move_ids", post(env, ids));
    }

    /** Cancels a draft or posted move with no active reconciliation links. */
    public static void cancel(Env env, List<Integer> ids) throws Exception {
        inTransaction(env, () -> {
            for (int id : ids) {
                Map<String, Object> move = AccountModels.row(env, "account.move", id, MOVE_FIELDS);
                if (move.isEmpty()) throw new IllegalArgumentException("unknown account.move #" + id);
                String state = AccountModels.asText(move.get("state"));
                if ("cancel".equals(state)) throw new IllegalArgumentException("move is already cancelled");
                assertNotLocked(env, AccountModels.asText(move.get("date")),
                        AccountModels.asId(move.get("company_id")));
                List<Map<String, Object>> lines = moveLines(env, id);
                for (Map<String, Object> line : lines) {
                    int lineId = ((Number) line.get("id")).intValue();
                    List<Map<String, Object>> splits = env.searchRead("account.partial.reconcile",
                            List.of(List.of("debit_move_id", "=", lineId)), List.of("id"));
                    splits.addAll(env.searchRead("account.partial.reconcile",
                            List.of(List.of("credit_move_id", "=", lineId)), List.of("id")));
                    if (!splits.isEmpty())
                        throw new IllegalArgumentException("reconciled move cannot be cancelled: #" + id);
                }
                env.write("account.move", List.of(id), Map.of("state", "cancel"));
                if (!lines.isEmpty()) {
                    List<Integer> lineIds = lines.stream()
                            .map(l -> ((Number) l.get("id")).intValue()).toList();
                    env.write("account.move.line", lineIds, Map.of("state", "cancel"));
                }
                AccountAuditLogService.log(env, "cancel", "account.move", id,
                        AccountModels.asId(move.get("company_id")));
            }
            return null;
        });
    }

    /** Creates a balanced reversing entry for each posted move (AC-008). */
    public static Map<String, Object> reverse(Env env, List<Integer> ids, Map<String, Object> kw)
            throws Exception {
        return inTransaction(env, () -> {
            List<Integer> created = new ArrayList<>();
            String date = kw == null ? null : AccountModels.optionalDate(kw.get("date"), "date");
            for (int id : ids) {
                Map<String, Object> move = AccountModels.row(env, "account.move", id, MOVE_FIELDS);
                if (move.isEmpty()) throw new IllegalArgumentException("unknown account.move #" + id);
                if (!"posted".equals(move.get("state")))
                    throw new IllegalArgumentException("only posted moves can be reversed");
                int company = AccountModels.asId(move.get("company_id"));
                String reversalDate = date == null ? AccountModels.asText(move.get("date")) : date;
                assertNotLocked(env, reversalDate, company);
                Map<String, Object> vals = new LinkedHashMap<>();
                vals.put("journal_id", move.get("journal_id"));
                vals.put("company_id", company);
                vals.put("currency_id", move.get("currency_id"));
                vals.put("date", reversalDate);
                vals.put("invoice_date", reversalDate);
                vals.put("partner_id", move.get("partner_id"));
                vals.put("ref", "Reversal of " + AccountModels.asText(move.get("name")));
                vals.put("origin", AccountModels.asText(move.get("origin")));
                String type = AccountModels.asText(move.get("move_type"));
                vals.put("move_type", "entry".equals(type) ? "entry" : type);
                vals.put("reversed_id", id);
                vals.put("source_model", "account.move");
                vals.put("source_id", id);
                List<Map<String, Object>> reversedLines = new ArrayList<>();
                for (Map<String, Object> line : moveLines(env, id)) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("account_id", line.get("account_id"));
                    r.put("partner_id", line.get("partner_id"));
                    r.put("name", line.get("name"));
                    r.put("date", reversalDate);
                    r.put("date_maturity", reversalDate);
                    r.put("debit", line.get("credit"));
                    r.put("credit", line.get("debit"));
                    r.put("amount_currency", AccountModels.roundMoney(
                            -AccountModels.asNum(line.get("amount_currency"))));
                    r.put("tax_ids", line.get("tax_ids"));
                    r.put("tax_line_id", line.get("tax_line_id"));
                    r.put("analytic_distribution", line.get("analytic_distribution"));
                    reversedLines.add(r);
                }
                int reversalId = createMove(env, vals, reversedLines);
                post(env, List.of(reversalId));
                env.write("account.move", List.of(id), Map.of("reversed_id", reversalId));
                AccountAuditLogService.log(env, "reverse", "account.move", id, company);
                created.add(reversalId);
            }
            return Map.of("move_ids", created, "move_id",
                    created.isEmpty() ? null : created.get(0));
        });
    }

    /** Validates double-entry balance in company currency and per-currency groups. */
    public static void validateBalance(Env env, Map<String, Object> move,
                                       List<Map<String, Object>> lines) throws Exception {
        if (lines.isEmpty()) throw new IllegalArgumentException("journal entry has no lines");
        Set<String> currencies = new HashSet<>();
        double debit = 0.0d;
        double credit = 0.0d;
        Map<String, Double> currencyBalance = new LinkedHashMap<>();
        for (Map<String, Object> line : lines) {
            double d = AccountModels.asNum(line.get("debit"));
            double c = AccountModels.asNum(line.get("credit"));
            if (d < 0 || c < 0 || (d > 0 && c > 0))
                throw new IllegalArgumentException("invalid debit/credit on line #" + line.get("id"));
            debit = DecimalMath.add(debit, d);
            credit = DecimalMath.add(credit, c);
            int currency = AccountModels.asId(line.get("currency_id")) != null
                    ? AccountModels.asId(line.get("currency_id"))
                    : AccountModels.asId(move.get("currency_id"));
            currencies.add(String.valueOf(currency));
            String key = String.valueOf(currency);
            currencyBalance.put(key, DecimalMath.add(currencyBalance.getOrDefault(key, 0.0d),
                    AccountModels.asNum(line.get("amount_currency"))));
        }
        if (!DecimalMath.equals(debit, credit))
            throw new IllegalArgumentException("unbalanced journal entry: debit "
                    + DecimalMath.format(debit, 2) + " != credit " + DecimalMath.format(credit, 2));
        for (Map.Entry<String, Double> entry : currencyBalance.entrySet()) {
            if (!DecimalMath.equals(entry.getValue(), 0.0d))
                throw new IllegalArgumentException("unbalanced amount_currency for currency "
                        + entry.getKey() + ": " + DecimalMath.format(entry.getValue(), 2));
        }
    }

    private static void validateDatesAndCompanies(Env env, Map<String, Object> move,
                                                  List<Map<String, Object>> lines) throws Exception {
        String date = AccountModels.requiredDate(move.get("date"), "accounting date");
        int company = AccountModels.asId(move.get("company_id"));
        int journal = AccountModels.relationId(move.get("journal_id"), "journal_id");
        Map<String, Object> j = AccountModels.row(env, "account.journal", journal,
                List.of("company_id", "active"));
        if (j.isEmpty() || !AccountModels.asBool(j.get("active")))
            throw new IllegalArgumentException("unknown or inactive journal #" + journal);
        Integer journalCompany = AccountModels.asId(j.get("company_id"));
        if (journalCompany != null && journalCompany != company)
            throw new IllegalArgumentException("journal company differs from move company");
        for (Map<String, Object> line : lines) {
            String lineDate = AccountModels.requiredDate(line.get("date"), "line date");
            if (lineDate.compareTo(date) != 0)
                throw new IllegalArgumentException("journal item date differs from entry date");
            Integer lineCompany = AccountModels.asId(line.get("company_id"));
            if (lineCompany != null && lineCompany != company)
                throw new IllegalArgumentException("journal item company differs from entry company");
            Integer accountId = AccountModels.asId(line.get("account_id"));
            if (accountId == null)
                throw new IllegalArgumentException("journal item requires an account");
            Map<String, Object> account = AccountModels.row(env, "account.account", accountId,
                    List.of("active", "deprecated", "company_id"));
            if (account.isEmpty() || !AccountModels.asBool(account.get("active"))
                    || AccountModels.asBool(account.get("deprecated")))
                throw new IllegalArgumentException("invalid account #" + accountId);
            Integer accountCompany = AccountModels.asId(account.get("company_id"));
            if (accountCompany != null && accountCompany != company)
                throw new IllegalArgumentException("account company differs from entry company");
            if (line.get("analytic_distribution") != null
                    && !AccountModels.asText(line.get("analytic_distribution")).isBlank())
                AccountAnalyticService.validateDistribution(env, company,
                        AccountModels.asText(line.get("analytic_distribution")));
        }
    }

    /** Returns all journal items of a move with their ids. */
    public static List<Map<String, Object>> moveLines(Env env, int moveId) throws Exception {
        List<Map<String, Object>> rows = env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", moveId)),
                List.of("id", "move_id", "state", "date", "company_id", "currency_id",
                        "account_id", "debit", "credit", "balance", "amount_currency",
                        "amount_residual", "amount_residual_currency", "reconciled",
                        "tax_ids", "tax_line_id", "analytic_distribution", "partner_id",
                        "date_maturity", "name", "ref", "journal_id", "full_reconcile_id"));
        return rows;
    }

    public static int companyCurrency(Env env, int company) throws Exception {
        Map<String, Object> row = AccountModels.row(env, "res.company", company,
                List.of("currency_id"));
        Integer currency = AccountModels.asId(row.get("currency_id"));
        if (currency == null) throw new IllegalArgumentException("company #" + company + " has no currency");
        return currency;
    }

    /** Rejects accounting mutations on or before an active lock date for non-superusers. */
    public static void assertNotLocked(Env env, String date) throws Exception {
        assertNotLocked(env, date, AccountModels.companyOf(env, null));
    }

    public static void assertNotLocked(Env env, String date, Integer company) throws Exception {
        if (env.uid == Env.SUPERUSER_ID) return;
        String iso = AccountModels.requiredDate(date, "accounting date");
        int current = company != null ? company : AccountModels.companyOf(env, null);
        List<Map<String, Object>> locks = env.searchRead("account.lock.date", List.of(),
                List.of("kind", "active", "date_start", "date_end", "company_id", "name"));
        for (Map<String, Object> lock : locks) {
            if (!AccountModels.asBool(lock.get("active"))) continue;
            Integer lockCompany = AccountModels.asId(lock.get("company_id"));
            if (lockCompany != null && lockCompany != 0 && lockCompany != current) continue;
            String end = AccountModels.asText(lock.get("date_end"));
            String start = AccountModels.asText(lock.get("date_start"));
            if (end.isBlank() || iso.compareTo(end) > 0) continue;
            if (!start.isBlank() && iso.compareTo(start) < 0) continue;
            throw new IllegalArgumentException("accounting date " + iso
                    + " is locked by " + AccountModels.asText(lock.get("name")));
        }
    }

    /** Guards writes on moves: posted moves only allow reconciliation-derived updates. */
    public static void assertEditable(Env env, List<Integer> ids, Map<String, Object> vals)
            throws Exception {
        if (ids == null || ids.isEmpty()) return;
        for (int id : ids) {
            Map<String, Object> move = AccountModels.row(env, "account.move", id, MOVE_FIELDS);
            if (move.isEmpty()) continue;
            String state = AccountModels.asText(move.get("state"));
            if ("cancel".equals(state))
                throw new IllegalArgumentException("cancelled move cannot be modified");
            if ("posted".equals(state)) {
                for (String key : vals.keySet()) {
                    if (!POSTED_MOVE_WRITABLE.contains(key))
                        throw new IllegalArgumentException("posted move is immutable: " + key);
                }
            }
            if (vals.containsKey("date") || !"posted".equals(state))
                assertNotLocked(env, AccountModels.asText(
                        vals.getOrDefault("date", move.get("date"))),
                        AccountModels.asId(move.get("company_id")));
        }
    }

    public static void assertUnlinkable(Env env, List<Integer> ids) throws Exception {
        if (ids == null) return;
        for (int id : ids) {
            Map<String, Object> move = AccountModels.row(env, "account.move", id, MOVE_FIELDS);
            if (move.isEmpty()) continue;
            if (!"draft".equals(move.get("state")))
                throw new IllegalArgumentException("only draft moves can be deleted");
            assertNotLocked(env, AccountModels.asText(move.get("date")),
                    AccountModels.asId(move.get("company_id")));
        }
    }

    public static void assertLineEditable(Env env, List<Integer> ids, Map<String, Object> vals)
            throws Exception {
        if (ids == null || ids.isEmpty()) return;
        for (int id : ids) {
            Map<String, Object> line = AccountModels.row(env, "account.move.line", id, LINE_FIELDS);
            if (line.isEmpty()) continue;
            Integer moveId = AccountModels.asId(line.get("move_id"));
            Map<String, Object> move = moveId == null ? Map.of()
                    : AccountModels.row(env, "account.move", moveId, MOVE_FIELDS);
            String state = AccountModels.asText(move.get("state"));
            if ("cancel".equals(state))
                throw new IllegalArgumentException("journal item of cancelled entry cannot be modified");
            if ("posted".equals(state)) {
                for (String key : vals.keySet()) {
                    if (!AccountMoveLine.RECONCILE_FIELDS.contains(key))
                        throw new IllegalArgumentException("posted journal item is immutable: " + key);
                }
            }
            if (vals.containsKey("date") || !"posted".equals(state))
                assertNotLocked(env, AccountModels.asText(
                        vals.getOrDefault("date", line.get("date"))),
                        AccountModels.asId(line.get("company_id")));
        }
    }

    public static void assertLineUnlinkable(Env env, List<Integer> ids) throws Exception {
        if (ids == null) return;
        for (int id : ids) {
            Map<String, Object> line = AccountModels.row(env, "account.move.line", id, LINE_FIELDS);
            if (line.isEmpty()) continue;
            Integer moveId = AccountModels.asId(line.get("move_id"));
            Map<String, Object> move = moveId == null ? Map.of()
                    : AccountModels.row(env, "account.move", moveId, MOVE_FIELDS);
            if (!"draft".equals(move.get("state")))
                throw new IllegalArgumentException("journal items of posted entries cannot be deleted");
        }
    }

    public static void assertPaymentEditable(Env env, List<Integer> ids, Map<String, Object> vals)
            throws Exception {
        if (ids == null || ids.isEmpty()) return;
        for (int id : ids) {
            Map<String, Object> payment = AccountModels.row(env, "account.payment", id,
                    List.of("state", "date", "company_id"));
            if (payment.isEmpty()) continue;
            String state = AccountModels.asText(payment.get("state"));
            if ("cancel".equals(state))
                throw new IllegalArgumentException("cancelled payment cannot be modified");
            if ("posted".equals(state)) {
                for (String key : vals.keySet()) {
                    if (!POSTED_PAYMENT_WRITABLE.contains(key))
                        throw new IllegalArgumentException("posted payment is immutable: " + key);
                }
            }
            if (vals.containsKey("date") || !"posted".equals(state))
                assertNotLocked(env, AccountModels.asText(
                        vals.getOrDefault("date", payment.get("date"))),
                        AccountModels.asId(payment.get("company_id")));
        }
    }

    public static void assertPaymentUnlinkable(Env env, List<Integer> ids) throws Exception {
        if (ids == null) return;
        for (int id : ids) {
            Map<String, Object> payment = AccountModels.row(env, "account.payment", id,
                    List.of("state", "date", "company_id"));
            if (payment.isEmpty()) continue;
            if (!"draft".equals(payment.get("state")))
                throw new IllegalArgumentException("only draft payments can be deleted");
        }
    }

    /** Immutable fingerprint of a move's accounting fields at posting time. */
    public static String moveFingerprint(Map<String, Object> move) {
        return String.join("|",
                AccountModels.asText(move.get("date")),
                AccountModels.asText(move.get("journal_id")),
                AccountModels.asText(move.get("company_id")),
                AccountModels.asText(move.get("currency_id")),
                AccountModels.asText(move.get("partner_id")),
                AccountModels.asText(move.get("ref")),
                AccountModels.asText(move.get("move_type")),
                DecimalMath.format(move.get("amount_untaxed"), 2),
                DecimalMath.format(move.get("amount_tax"), 2),
                DecimalMath.format(move.get("amount_total"), 2));
    }

    /** Exact rounding of any monetary amount to two decimals. */
    public static double money(double value) {
        return DecimalMath.round(value, 2);
    }

    /** Returns true when a key represents a monetary amount. */
    public static boolean isMoneyKey(String key) {
        return AMOUNT_KEYS.contains(key);
    }
}
