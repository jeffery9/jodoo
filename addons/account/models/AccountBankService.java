package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bank statement import, duplicate detection, statement reconciliation and
 * bank charges (BANK-001..BANK-007, T-004, T-005, T-009).
 */
public final class AccountBankService {
    public static final List<String> LINE_FIELDS = List.of(
            "statement_id", "date", "amount", "currency_id", "payment_ref", "ref",
            "partner_id", "external_reference", "journal_id", "company_id", "state",
            "move_id", "payment_id", "is_duplicate", "duplicate_of_id",
            "counterpart_account_id", "analytic_distribution");

    private AccountBankService() {}

    /** Imports a statement line, flagging exact duplicates instead of discarding rows. */
    public static int importLine(Env env, Map<String, Object> vals, Map<String, Object> kw)
            throws Exception {
        Map<String, Object> v = new LinkedHashMap<>(vals);
        Integer statementId = AccountModels.asId(v.get("statement_id"));
        Map<String, Object> statement = statementId == null ? Map.of()
                : AccountModels.row(env, "account.bank.statement", statementId,
                        List.of("journal_id", "company_id", "currency_id", "state"));
        int journalId = AccountModels.asId(v.get("journal_id")) != null
                ? AccountModels.asId(v.get("journal_id"))
                : AccountModels.asId(statement.get("journal_id")) != null
                ? AccountModels.asId(statement.get("journal_id"))
                : -1;
        if (journalId <= 0) throw new IllegalArgumentException("bank journal is required");
        Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                List.of("company_id", "currency_id", "type", "active"));
        if (journal.isEmpty() || !AccountModels.asBool(journal.get("active")))
            throw new IllegalArgumentException("unknown or inactive bank journal #" + journalId);
        int company = AccountModels.asId(v.get("company_id")) != null
                ? AccountModels.asId(v.get("company_id"))
                : AccountModels.asId(statement.get("company_id")) != null
                ? AccountModels.asId(statement.get("company_id"))
                : AccountModels.asId(journal.get("company_id")) != null
                ? AccountModels.asId(journal.get("company_id"))
                : AccountModels.companyOf(env, null);
        int currency = AccountModels.asId(v.get("currency_id")) != null
                ? AccountModels.asId(v.get("currency_id"))
                : AccountModels.asId(journal.get("currency_id")) != null
                ? AccountModels.asId(journal.get("currency_id"))
                : AccountPostingService.companyCurrency(env, company);
        String date = AccountModels.requiredDate(v.get("date"), "transaction date");
        double amount = AccountModels.roundMoney(v.get("amount"));
        String external = AccountModels.asText(v.get("external_reference"));
        String paymentRef = AccountModels.asText(v.get("payment_ref"));
        String key = external.isBlank() ? paymentRef : external;
        Integer duplicateOf = null;
        if (!key.isBlank()) {
            List<Map<String, Object>> existing = env.searchRead("account.bank.statement.line",
                    List.of(), List.of("id", "date", "amount", "external_reference",
                            "payment_ref", "journal_id", "company_id"));
            for (Map<String, Object> row : existing) {
                if (!Integer.valueOf(journalId).equals(AccountModels.asId(row.get("journal_id")))) continue;
                if (!Integer.valueOf(company).equals(AccountModels.asId(row.get("company_id")))) continue;
                if (!date.equals(row.get("date"))) continue;
                if (!DecimalMath.equals(amount, AccountModels.asNum(row.get("amount")))) continue;
                String otherKey = AccountModels.asText(row.get("external_reference"));
                if (otherKey.isBlank()) otherKey = AccountModels.asText(row.get("payment_ref"));
                if (!key.equals(otherKey)) continue;
                duplicateOf = ((Number) row.get("id")).intValue();
                break;
            }
        }
        boolean strict = kw != null && AccountModels.asBool(kw.get("strict"));
        if (duplicateOf != null && strict)
            throw new IllegalArgumentException("duplicate bank statement line: " + key);
        v.put("company_id", company);
        v.put("journal_id", journalId);
        v.put("currency_id", currency);
        v.put("date", date);
        v.put("amount", amount);
        v.put("state", "pending");
        v.put("is_duplicate", duplicateOf != null);
        v.put("duplicate_of_id", duplicateOf == null ? null : duplicateOf);
        return env.create("account.bank.statement.line", v);
    }

    /** Reconciles a statement line with a payment, invoice or explicit expense account. */
    public static Map<String, Object> reconcileLine(Env env, int lineId, Map<String, Object> kw)
            throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Map<String, Object> options = kw == null ? Map.of() : kw;
            Map<String, Object> line = AccountModels.row(env, "account.bank.statement.line",
                    lineId, LINE_FIELDS);
            if (line.isEmpty()) throw new IllegalArgumentException("unknown statement line #" + lineId);
            if (AccountModels.asBool(line.get("is_duplicate")))
                throw new IllegalArgumentException("duplicate statement line cannot be reconciled");
            if (!"pending".equals(line.get("state")))
                throw new IllegalArgumentException("statement line is not pending");
            String date = AccountModels.asText(line.get("date"));
            int company = AccountModels.asId(line.get("company_id"));
            AccountPostingService.assertNotLocked(env, date, company);
            int journalId = AccountModels.relationId(line.get("journal_id"), "journal_id");
            int companyCurrency = AccountPostingService.companyCurrency(env, company);
            int currency = AccountModels.asId(line.get("currency_id")) != null
                    ? AccountModels.asId(line.get("currency_id")) : companyCurrency;
            double amount = AccountModels.asNum(line.get("amount"));
            double companyAmount = CurrencyService.convert(env, currency, companyCurrency,
                    amount, date, company, true);
            Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                    List.of("default_account_id", "outstanding_receipt_account_id",
                            "outstanding_payment_account_id"));
            int bankAccount = AccountModels.relationId(journal.get("default_account_id"),
                    "bank journal default_account_id");
            boolean positive = amount > 0;
            Integer explicitAccount = AccountModels.asId(options.get("counterpart_account_id"));
            int counterpartAccount = explicitAccount != null ? explicitAccount
                    : outstandingAccount(env, journal, company, positive);

            List<Map<String, Object>> targetLines = new ArrayList<>();
            Integer paymentId = AccountModels.asId(options.get("payment_id"));
            if (paymentId != null) {
                targetLines.addAll(reconcileTargetLinesForPayment(env, paymentId));
            } else if (options.get("move_ids") instanceof List<?> moveIds) {
                for (Object raw : moveIds) {
                    Integer moveId = AccountModels.asId(raw);
                    if (moveId != null) targetLines.addAll(reconcileTargetLinesForMove(env, moveId));
                }
            } else if (explicitAccount == null) {
                targetLines.addAll(findCandidates(env, line, companyCurrency));
            }
            String outcome = "posted";
            if (!targetLines.isEmpty() && explicitAccount == null) {
                double targetTotal = 0.0d;
                for (Map<String, Object> target : targetLines)
                    targetTotal = DecimalMath.add(targetTotal,
                            AccountModels.asNum(target.get("amount_residual")));
                double matched = Math.min(Math.abs(companyAmount), targetTotal);
                if (matched <= 0.005d)
                    throw new IllegalArgumentException("no matching residual for statement line");
                List<Integer> debitIds = new ArrayList<>();
                List<Integer> creditIds = new ArrayList<>();
                Map<String, Object> createdMove = createStatementMove(env, journalId, company,
                        currency, companyCurrency, date, amount, companyAmount,
                        bankAccount, counterpartAccount, line);
                int statementOutstandingId = ((Number) createdMove.get("counterpart_line_id")).intValue();
                Map<String, Object> outstanding = AccountModels.row(env, "account.move.line",
                        statementOutstandingId, AccountPostingService.LINE_FIELDS);
                if (AccountModels.asNum(outstanding.get("balance")) > 0) debitIds.add(statementOutstandingId);
                else creditIds.add(statementOutstandingId);
                for (Map<String, Object> target : targetLines) {
                    int id = ((Number) target.get("id")).intValue();
                    if (AccountModels.asNum(target.get("balance")) > 0) debitIds.add(id);
                    else creditIds.add(id);
                }
                Map<String, Object> result = AccountReconcileService.reconcile(env,
                        debitIds, creditIds, Map.of("date", date, "amount", matched));
                for (Map<String, Object> target : targetLines) {
                    Integer moveId = AccountModels.asId(target.get("move_id"));
                    if (moveId != null) AccountReconcileService.recomputeMoveResiduals(env, List.of(moveId));
                }
                outcome = "matched";
                if (paymentId == null) {
                    List<Map<String, Object>> payments = env.searchRead("account.payment",
                            List.of(List.of("move_id", "=", AccountModels.asId(targetLines.get(0).get("move_id")))),
                            List.of("id"));
                    if (!payments.isEmpty()) paymentId = ((Number) payments.get(0).get("id")).intValue();
                }
                Map<String, Object> patch = new LinkedHashMap<>();
                patch.put("state", outcome);
                patch.put("move_id", createdMove.get("move_id"));
                if (paymentId != null) patch.put("payment_id", paymentId);
                patch.put("counterpart_account_id", counterpartAccount);
                env.write("account.bank.statement.line", List.of(lineId), patch);
            } else {
                Map<String, Object> createdMove = createStatementMove(env, journalId, company,
                        currency, companyCurrency, date, amount, companyAmount, bankAccount,
                        counterpartAccount, line);
                env.write("account.bank.statement.line", List.of(lineId), Map.of(
                        "state", outcome, "move_id", createdMove.get("move_id"),
                        "counterpart_account_id", counterpartAccount));
            }
            AccountAuditLogService.log(env, "reconcile_statement_line",
                    "account.bank.statement.line", lineId, company);
            return Map.of("statement_line_id", lineId, "state", outcome,
                    "counterpart_account_id", counterpartAccount);
        });
    }

    private static Map<String, Object> createStatementMove(Env env, int journalId, int company, int currency,
                                           int companyCurrency, String date, double amount,
                                           double companyAmount, int bankAccount,
                                           int counterpartAccount, Map<String, Object> line)
            throws Exception {
        Map<String, Object> moveVals = new LinkedHashMap<>();
        moveVals.put("journal_id", journalId);
        moveVals.put("company_id", company);
        moveVals.put("currency_id", currency);
        moveVals.put("date", date);
        moveVals.put("invoice_date", date);
        moveVals.put("move_type", "entry");
        moveVals.put("ref", AccountModels.asText(line.get("payment_ref")));
        moveVals.put("partner_id", line.get("partner_id"));
        moveVals.put("source_model", "account.bank.statement.line");
        moveVals.put("source_id", line.get("id"));
        Map<String, Object> bankLine = new LinkedHashMap<>();
        bankLine.put("account_id", bankAccount);
        bankLine.put("partner_id", line.get("partner_id"));
        bankLine.put("name", AccountModels.asText(line.get("payment_ref")));
        bankLine.put("date", date);
        bankLine.put("date_maturity", date);
        bankLine.put("balance", AccountModels.roundMoney(companyAmount));
        bankLine.put("amount_currency", AccountModels.roundMoney(amount));
        Map<String, Object> counterLine = new LinkedHashMap<>();
        counterLine.put("account_id", counterpartAccount);
        counterLine.put("partner_id", line.get("partner_id"));
        counterLine.put("name", AccountModels.asText(line.get("payment_ref")));
        counterLine.put("date", date);
        counterLine.put("date_maturity", date);
        counterLine.put("balance", AccountModels.roundMoney(-companyAmount));
        counterLine.put("amount_currency", AccountModels.roundMoney(-amount));
        counterLine.put("analytic_distribution", line.get("analytic_distribution"));
        int moveId = AccountPostingService.createMove(env, moveVals, List.of(bankLine, counterLine));
        AccountPostingService.post(env, List.of(moveId));
        List<Map<String, Object>> lines = AccountPostingService.moveLines(env, moveId);
        for (Map<String, Object> l : lines) {
            if (Integer.valueOf(counterpartAccount).equals(AccountModels.asId(l.get("account_id")))) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("move_id", moveId);
                out.put("counterpart_line_id", l.get("id"));
                return out;
            }
        }
        throw new IllegalStateException("statement counterpart line not found");
    }

    private static int outstandingAccount(Env env, Map<String, Object> journal, int company,
                                          boolean positive) throws Exception {
        Integer configured = AccountModels.asId(journal.get(positive
                ? "outstanding_receipt_account_id" : "outstanding_payment_account_id"));
        if (configured != null) return configured;
        String hint = positive ? "outstanding receipt" : "outstanding payment";
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "name", "reconcile", "active"));
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (AccountModels.asText(a.get("name")).toLowerCase().contains(hint)
                    && AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no " + hint + " account configured");
    }

    private static List<Map<String, Object>> reconcileTargetLinesForPayment(Env env, int paymentId)
            throws Exception {
        Map<String, Object> payment = AccountModels.row(env, "account.payment", paymentId,
                AccountPaymentService.PAYMENT_FIELDS);
        if (payment.isEmpty()) throw new IllegalArgumentException("unknown payment #" + paymentId);
        if (!"posted".equals(payment.get("state")))
            throw new IllegalArgumentException("payment must be posted before bank matching");
        Integer moveId = AccountModels.asId(payment.get("move_id"));
        int journalId = AccountModels.relationId(payment.get("journal_id"), "journal_id");
        Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                List.of("outstanding_receipt_account_id", "outstanding_payment_account_id"));
        int company = AccountModels.asId(payment.get("company_id"));
        boolean inbound = "inbound".equals(payment.get("payment_type"));
        int outstanding = outstandingAccount(env, journal, company, inbound);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId)) {
            if (Integer.valueOf(outstanding).equals(AccountModels.asId(line.get("account_id")))
                    && AccountModels.asNum(line.get("amount_residual")) > 0.005d)
                out.add(line);
        }
        return out;
    }

    private static List<Map<String, Object>> reconcileTargetLinesForMove(Env env, int moveId)
            throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId)) {
            Integer account = AccountModels.asId(line.get("account_id"));
            if (account == null) continue;
            if (!AccountModels.asBool(AccountModels.row(env, "account.account", account,
                    List.of("reconcile")).get("reconcile"))) continue;
            if (AccountModels.asNum(line.get("amount_residual")) > 0.005d) out.add(line);
        }
        return out;
    }

    /** Finds a unique posted AR/AP line matching payment reference, partner and amount. */
    private static List<Map<String, Object>> findCandidates(Env env, Map<String, Object> line,
                                                            int companyCurrency) throws Exception {
        double amount = AccountModels.asNum(line.get("amount"));
        String ref = AccountModels.asText(line.get("payment_ref"));
        String external = AccountModels.asText(line.get("external_reference"));
        Integer partner = AccountModels.asId(line.get("partner_id"));
        int company = AccountModels.asId(line.get("company_id"));
        List<Map<String, Object>> candidates = new ArrayList<>();
        List<Map<String, Object>> payments = env.searchRead("account.payment", List.of(),
                AccountPaymentService.PAYMENT_FIELDS);
        for (Map<String, Object> payment : payments) {
            if (!"posted".equals(payment.get("state"))) continue;
            if (!Integer.valueOf(company).equals(AccountModels.asId(payment.get("company_id")))) continue;
            if (!DecimalMath.equals(Math.abs(amount),
                    AccountModels.asNum(payment.get("residual")))) continue;
            String pref = AccountModels.asText(payment.get("payment_reference"));
            if (!ref.isBlank() && !pref.isBlank() && !ref.equals(pref) && !external.equals(pref))
                continue;
            if (partner != null && AccountModels.asId(payment.get("partner_id")) != null
                    && !partner.equals(AccountModels.asId(payment.get("partner_id")))) continue;
            candidates.addAll(reconcileTargetLinesForPayment(env,
                    ((Number) payment.get("id")).intValue()));
        }
        if (candidates.isEmpty()) {
            List<Map<String, Object>> moves = env.searchRead("account.move", List.of(),
                    AccountPostingService.MOVE_FIELDS);
            for (Map<String, Object> move : moves) {
                if (!"posted".equals(move.get("state"))) continue;
                if (!Integer.valueOf(company).equals(AccountModels.asId(move.get("company_id")))) continue;
                String moveRef = AccountModels.asText(move.get("ref")) + " "
                        + AccountModels.asText(move.get("name"));
                if (ref.isBlank() || !moveRef.contains(ref)) continue;
                if (partner != null && AccountModels.asId(move.get("partner_id")) != null
                        && !partner.equals(AccountModels.asId(move.get("partner_id")))) continue;
                List<Map<String, Object>> targets = reconcileTargetLinesForMove(env,
                        ((Number) move.get("id")).intValue());
                double total = 0.0d;
                for (Map<String, Object> t : targets)
                    total = DecimalMath.add(total, AccountModels.asNum(t.get("amount_residual")));
                if (DecimalMath.equals(Math.abs(amount), total)) candidates.addAll(targets);
            }
        }
        return candidates;
    }
}
