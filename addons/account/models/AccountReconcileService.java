package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reconciliation engine: line-to-line partial/full reconciliation, reversal,
 * write-off and multi-currency exchange difference (REC-001..REC-007,
 * AC-011, §8).
 */
public final class AccountReconcileService {
    public static final List<String> PARTIAL_FIELDS = List.of(
            "id", "name", "debit_move_id", "credit_move_id", "amount", "amount_currency",
            "debit_amount_currency", "credit_amount_currency", "currency_id", "company_id",
            "date", "exchange_move_id", "writeoff_move_id", "full_reconcile_id", "active");
    private static final double EPS = 0.005d;

    private AccountReconcileService() {}

    /** Reconciles debit-side and credit-side journal items in one transaction. */
    public static Map<String, Object> reconcile(Env env, List<Integer> debitIds,
                                                List<Integer> creditIds, Map<String, Object> kw)
            throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Map<String, Object> options = kw == null ? Map.of() : kw;
            String date = options.get("date") == null
                    ? java.time.LocalDate.now().toString()
                    : AccountModels.requiredDate(options.get("date"), "reconciliation date");
            Map<Integer, Map<String, Object>> debitLines = new LinkedHashMap<>();
            Map<Integer, Map<String, Object>> creditLines = new LinkedHashMap<>();
            for (int id : debitIds) debitLines.put(id, requireReconcilable(env, id, true));
            for (int id : creditIds) creditLines.put(id, requireReconcilable(env, id, false));
            if (debitLines.isEmpty() || creditLines.isEmpty())
                throw new IllegalArgumentException("reconciliation requires debit and credit lines");
            int company = AccountModels.asId(debitLines.values().iterator().next().get("company_id"));
            for (Map<String, Object> line : creditLines.values()) {
                if (!Integer.valueOf(company).equals(AccountModels.asId(line.get("company_id"))))
                    throw new IllegalArgumentException("reconciliation cannot cross company boundaries");
            }
            AccountPostingService.assertNotLocked(env, date, company);

            double totalDebit = 0.0d;
            double totalCredit = 0.0d;
            for (Map<String, Object> line : debitLines.values())
                totalDebit = DecimalMath.add(totalDebit, AccountModels.asNum(line.get("amount_residual")));
            for (Map<String, Object> line : creditLines.values())
                totalCredit = DecimalMath.add(totalCredit, AccountModels.asNum(line.get("amount_residual")));
            double requested = options.get("amount") == null
                    ? Math.min(totalDebit, totalCredit)
                    : AccountModels.roundMoney(options.get("amount"));
            if (requested <= 0)
                throw new IllegalArgumentException("no residual amount available for reconciliation");
            if (requested > Math.min(totalDebit, totalCredit) + EPS)
                throw new IllegalArgumentException("reconciliation amount exceeds available residual");
            double remaining = requested;
            List<Integer> partialIds = new ArrayList<>();
            List<Integer> exchangeMoves = new ArrayList<>();
            for (Map.Entry<Integer, Map<String, Object>> d : debitLines.entrySet()) {
                if (remaining <= EPS) break;
                double dResidual = AccountModels.asNum(d.getValue().get("amount_residual"));
                for (Map.Entry<Integer, Map<String, Object>> c : creditLines.entrySet()) {
                    if (remaining <= EPS) break;
                    double cResidual = AccountModels.asNum(c.getValue().get("amount_residual"));
                    double matched = Math.min(Math.min(dResidual, cResidual), remaining);
                    if (matched <= EPS) continue;
                    matched = AccountModels.roundMoney(matched);
                    Map<String, Object> created = linkPair(env, d.getKey(), d.getValue(),
                            c.getKey(), c.getValue(), matched, date, options);
                    partialIds.addAll(castInts(created.get("partial_ids")));
                    exchangeMoves.addAll(castInts(created.get("exchange_move_ids")));
                    dResidual = DecimalMath.subtract(dResidual, matched);
                    cResidual = DecimalMath.subtract(cResidual, matched);
                    remaining = DecimalMath.subtract(remaining, matched);
                    d.getValue().put("amount_residual", dResidual);
                    c.getValue().put("amount_residual", cResidual);
                }
            }
            Set<Integer> touched = new LinkedHashSet<>(debitIds);
            touched.addAll(creditIds);
            for (Integer moveId : exchangeMoves) {
                for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId))
                    touched.add(((Number) line.get("id")).intValue());
            }
            for (int lineId : touched) recomputeLineResidual(env, lineId);
            List<Integer> fullIds = buildFullReconciliations(env, touched, date, company);
            for (int lineId : debitIds) recomputeMoveResiduals(env,
                    List.of(AccountModels.asId(debitLines.get(lineId).get("move_id"))));
            for (int lineId : creditIds) recomputeMoveResiduals(env,
                    List.of(AccountModels.asId(creditLines.get(lineId).get("move_id"))));
            AccountAuditLogService.log(env, "reconcile", "account.partial.reconcile",
                    partialIds.isEmpty() ? 0 : partialIds.get(0), company);
            return Map.of("partial_ids", partialIds,
                    "full_reconcile_ids", fullIds,
                    "exchange_move_ids", exchangeMoves,
                    "amount", DecimalMath.round(requested, 2));
        });
    }

    /** Creates one partial reconciliation link plus any required exchange difference entry. */
    private static Map<String, Object> linkPair(Env env, int debitId, Map<String, Object> debit,
                                                int creditId, Map<String, Object> credit,
                                                double matched, String date,
                                                Map<String, Object> options) throws Exception {
        int company = AccountModels.asId(debit.get("company_id"));
        int companyCurrency = AccountPostingService.companyCurrency(env, company);
        int debitCurrency = currencyOf(debit, companyCurrency);
        int creditCurrency = currencyOf(credit, companyCurrency);
        int foreignCurrency = debitCurrency != companyCurrency ? debitCurrency
                : creditCurrency != companyCurrency ? creditCurrency : companyCurrency;
        Map<String, Object> foreign = foreignLine(debit, credit, companyCurrency);
        double currencyAmount;
        if (foreignCurrency == companyCurrency || foreign == null) {
            currencyAmount = matched;
        } else {
            double rateAtDate = CurrencyService.rate(env, foreignCurrency, date, company);
            double limit = Math.abs(AccountModels.asNum(foreign.get("amount_currency")));
            if (debitCurrency == foreignCurrency && creditCurrency == foreignCurrency)
                limit = Math.min(limit, Math.abs(AccountModels.asNum(credit.get("amount_currency"))));
            currencyAmount = Math.min(limit,
                    DecimalMath.round(DecimalMath.multiply(matched, rateAtDate), 2));
        }
        double debitCurrencyAmount = debitCurrency == foreignCurrency
                ? currencyAmount : matched;
        double creditCurrencyAmount = creditCurrency == foreignCurrency
                ? currencyAmount : matched;
        Map<String, Object> partial = new LinkedHashMap<>();
        partial.put("name", "Reconcile " + date);
        partial.put("debit_move_id", debitId);
        partial.put("credit_move_id", creditId);
        partial.put("amount", matched);
        partial.put("amount_currency", AccountModels.roundMoney(currencyAmount));
        partial.put("debit_amount_currency", AccountModels.roundMoney(debitCurrencyAmount));
        partial.put("credit_amount_currency", AccountModels.roundMoney(creditCurrencyAmount));
        partial.put("currency_id", foreignCurrency);
        partial.put("company_id", company);
        partial.put("date", date);
        partial.put("active", true);
        List<Integer> partialIds = new ArrayList<>();
        List<Integer> exchangeMoves = new ArrayList<>();
        int partialId = env.create("account.partial.reconcile", partial);
        partialIds.add(partialId);

        double diff = exchangeDifference(env, foreign, matched, currencyAmount,
                foreignCurrency, companyCurrency);
        if (Math.abs(diff) > EPS) {
            double mainCurrencyOnForeign = foreign == debit ? debitCurrencyAmount : creditCurrencyAmount;
            double mainCurrencyOnOther = foreign == debit ? creditCurrencyAmount : debitCurrencyAmount;
            Map<String, Object> fx = createExchangeDifference(env, debit, credit, foreign,
                    diff, mainCurrencyOnForeign, mainCurrencyOnOther, date, company, options);
            exchangeMoves.addAll(castInts(fx.get("exchange_move_ids")));
            partialIds.addAll(castInts(fx.get("partial_ids")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("partial_ids", partialIds);
        out.put("exchange_move_ids", exchangeMoves);
        return out;
    }

    private static int currencyOf(Map<String, Object> line, int companyCurrency) {
        Integer c = AccountModels.asId(line.get("currency_id"));
        return c == null ? companyCurrency : c;
    }

    private static Map<String, Object> foreignLine(Map<String, Object> debit,
                                                   Map<String, Object> credit,
                                                   int companyCurrency) {
        if (currencyOf(debit, companyCurrency) != companyCurrency) return debit;
        if (currencyOf(credit, companyCurrency) != companyCurrency) return credit;
        return null;
    }

    private static double proportionalCurrency(Map<String, Object> line, double matched) {
        double balance = Math.abs(AccountModels.asNum(line.get("balance")));
        double currency = Math.abs(AccountModels.asNum(line.get("amount_currency")));
        if (balance <= EPS || currency <= EPS) return matched;
        return DecimalMath.round(DecimalMath.divide(
                DecimalMath.multiply(currency, matched), balance, 12), 2);
    }

    /**
     * Detects an FX gain/loss when the settled currency equivalent at the booking rate
     * differs from the company amount settled at the reconciliation date.
     */
    private static double exchangeDifference(Env env, Map<String, Object> foreign,
                                             double matched, double currencyAmount,
                                             int foreignCurrency, int companyCurrency) {
        if (foreign == null || foreignCurrency == companyCurrency) return 0.0d;
        double bookingBalance = Math.abs(AccountModels.asNum(foreign.get("balance")));
        double bookingCurrency = Math.abs(AccountModels.asNum(foreign.get("amount_currency")));
        if (bookingBalance <= EPS || bookingCurrency <= EPS) return 0.0d;
        double expectedCompany = DecimalMath.round(DecimalMath.divide(
                DecimalMath.multiply(currencyAmount, bookingBalance), bookingCurrency, 12), 2);
        return DecimalMath.round(expectedCompany - matched, 2);
    }

    private static Map<String, Object> createExchangeDifference(Env env,
                                                               Map<String, Object> debit,
                                                               Map<String, Object> credit,
                                                               Map<String, Object> foreign,
                                                               double diff,
                                                               double mainCurrencyOnForeign,
                                                               double mainCurrencyOnOther,
                                                               String date, int company,
                                                               Map<String, Object> options)
            throws Exception {
        int foreignAccount = AccountModels.asId(foreign.get("account_id"));
        int fxAccount = resolveExchangeAccount(env, company, options);
        Integer journal = AccountModels.asId(foreign.get("journal_id"));
        if (journal == null) journal = generalJournal(env, company);
        Map<String, Object> moveVals = new LinkedHashMap<>();
        moveVals.put("journal_id", journal);
        moveVals.put("company_id", company);
        moveVals.put("date", date);
        moveVals.put("invoice_date", date);
        moveVals.put("move_type", "entry");
        moveVals.put("ref", "Currency exchange difference");
        Map<String, Object> ar = new LinkedHashMap<>();
        ar.put("account_id", foreignAccount);
        ar.put("partner_id", foreign.get("partner_id"));
        ar.put("name", "Currency exchange difference");
        ar.put("date", date);
        ar.put("balance", AccountModels.roundMoney(-diff));
        ar.put("amount_currency", 0.0d);
        Map<String, Object> fx = new LinkedHashMap<>();
        fx.put("account_id", fxAccount);
        fx.put("name", diff > 0 ? "Currency exchange loss" : "Currency exchange gain");
        fx.put("date", date);
        fx.put("balance", AccountModels.roundMoney(diff));
        fx.put("amount_currency", 0.0d);
        int exchangeMoveId = AccountPostingService.createMove(env, moveVals, List.of(ar, fx));
        AccountPostingService.post(env, List.of(exchangeMoveId));
        List<Map<String, Object>> created = AccountPostingService.moveLines(env, exchangeMoveId);
        int arLineId = ((Number) created.get(0).get("id")).intValue();
        Map<String, Object> arLine = created.get(0);
        double foreignCurrencyResidual = Math.max(0.0d, AccountModels.roundMoney(
                Math.abs(AccountModels.asNum(foreign.get("amount_currency")))
                        - mainCurrencyOnForeign));
        Map<String, Object> other = foreign == debit ? credit : debit;
        double otherCurrencyResidual = Math.max(0.0d, AccountModels.roundMoney(
                Math.abs(AccountModels.asNum(other.get("amount_currency")))
                        - mainCurrencyOnOther));
        // diff > 0: foreign debit residual absorbs the exchange credit line;
        // diff < 0: exchange debit line absorbs the remaining credit residual.
        Integer debitLine = diff > 0 ? AccountModels.asId(foreign.get("id")) : arLineId;
        Integer creditLine = diff > 0 ? arLineId : AccountModels.asId(other.get("id"));
        double debitCurrency = diff > 0 ? foreignCurrencyResidual : 0.0d;
        double creditCurrency = diff < 0 ? otherCurrencyResidual : 0.0d;
        Map<String, Object> part = new LinkedHashMap<>();
        part.put("name", "Exchange difference " + date);
        part.put("debit_move_id", debitLine);
        part.put("credit_move_id", creditLine);
        part.put("amount", Math.abs(diff));
        part.put("amount_currency", 0.0d);
        part.put("debit_amount_currency", debitCurrency);
        part.put("credit_amount_currency", creditCurrency);
        part.put("currency_id", AccountPostingService.companyCurrency(env, company));
        part.put("company_id", company);
        part.put("date", date);
        part.put("exchange_move_id", exchangeMoveId);
        part.put("active", true);
        int partialId = env.create("account.partial.reconcile", part);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exchange_move_ids", List.of(exchangeMoveId));
        out.put("partial_ids", List.of(partialId));
        return out;
    }

    private static int resolveExchangeAccount(Env env, int company, Map<String, Object> options)
            throws Exception {
        Integer provided = options == null ? null : AccountModels.asId(options.get("exchange_account_id"));
        if (provided != null) return provided;
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "account_type", "name", "active"));
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company) continue;
            if (!AccountModels.asBool(a.get("active"))) continue;
            String name = AccountModels.asText(a.get("name")).toLowerCase();
            if (name.contains("exchange") || name.contains("fx"))
                return ((Number) a.get("id")).intValue();
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company) continue;
            if (!AccountModels.asBool(a.get("active"))) continue;
            if ("expense".equals(a.get("account_type")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no exchange difference account configured");
    }

    private static int generalJournal(Env env, int company) throws Exception {
        List<Map<String, Object>> journals = env.searchRead("account.journal", List.of(),
                List.of("id", "company_id", "type", "active"));
        for (Map<String, Object> j : journals) {
            Integer c = AccountModels.asId(j.get("company_id"));
            if (c != null && c != company) continue;
            if ("general".equals(j.get("type")) && AccountModels.asBool(j.get("active")))
                return ((Number) j.get("id")).intValue();
        }
        throw new IllegalArgumentException("no general journal configured for company #" + company);
    }

    /** Recomputes residual and reconciled flags for one journal item from active partials. */
    public static Map<String, Object> recomputeLineResidual(Env env, int lineId) throws Exception {
        Map<String, Object> line = AccountModels.row(env, "account.move.line", lineId,
                AccountPostingService.LINE_FIELDS);
        if (line.isEmpty()) return Map.of();
        List<Map<String, Object>> debits = env.searchRead("account.partial.reconcile",
                List.of(List.of("debit_move_id", "=", lineId), List.of("active", "=", true)),
                List.of("amount", "debit_amount_currency"));
        List<Map<String, Object>> credits = env.searchRead("account.partial.reconcile",
                List.of(List.of("credit_move_id", "=", lineId), List.of("active", "=", true)),
                List.of("amount", "credit_amount_currency"));
        double matched = 0.0d;
        double matchedCurrency = 0.0d;
        for (Map<String, Object> p : debits) {
            matched = DecimalMath.add(matched, AccountModels.asNum(p.get("amount")));
            matchedCurrency = DecimalMath.add(matchedCurrency,
                    AccountModels.asNum(p.get("debit_amount_currency")));
        }
        for (Map<String, Object> p : credits) {
            matched = DecimalMath.add(matched, AccountModels.asNum(p.get("amount")));
            matchedCurrency = DecimalMath.add(matchedCurrency,
                    AccountModels.asNum(p.get("credit_amount_currency")));
        }
        double residual = Math.max(0.0d, DecimalMath.round(
                DecimalMath.subtract(Math.abs(AccountModels.asNum(line.get("balance"))), matched), 2));
        double residualCurrency = Math.max(0.0d, DecimalMath.round(
                DecimalMath.subtract(Math.abs(AccountModels.asNum(line.get("amount_currency"))),
                        matchedCurrency), 2));
        if (residual <= EPS) residual = 0.0d;
        if (residualCurrency <= EPS) residualCurrency = 0.0d;
        boolean reconciled = residual == 0.0d && residualCurrency == 0.0d;
        env.write("account.move.line", List.of(lineId), Map.of(
                "amount_residual", residual,
                "amount_residual_currency", residualCurrency,
                "reconciled", reconciled));
        Map<String, Object> out = new LinkedHashMap<>(line);
        out.put("amount_residual", residual);
        out.put("amount_residual_currency", residualCurrency);
        out.put("reconciled", reconciled);
        return out;
    }

    /** Creates full reconciliation records for groups whose lines are all settled. */
    private static List<Integer> buildFullReconciliations(Env env, Set<Integer> lineIds,
                                                          String date, int company)
            throws Exception {
        Map<Integer, Map<String, Object>> lines = new LinkedHashMap<>();
        for (int id : lineIds) {
            Map<String, Object> line = AccountModels.row(env, "account.move.line", id,
                    AccountPostingService.LINE_FIELDS);
            if (!line.isEmpty()) lines.put(id, line);
        }
        List<Integer> fullIds = new ArrayList<>();
        Set<Integer> processed = new LinkedHashSet<>();
        for (int id : lineIds) {
            if (!processed.add(id)) continue;
            LinkedHashSet<Integer> group = new LinkedHashSet<>();
            collectGroup(env, id, group);
            processed.addAll(group);
            if (group.isEmpty()) continue;
            double maxResidual = 0.0d;
            boolean allSettled = true;
            Integer currency = null;
            for (int member : group) {
                Map<String, Object> line = lines.get(member);
                if (line == null) {
                    line = AccountModels.row(env, "account.move.line", member,
                            AccountPostingService.LINE_FIELDS);
                }
                if (line.isEmpty()) continue;
                maxResidual = Math.max(maxResidual, AccountModels.asNum(line.get("amount_residual")));
                maxResidual = Math.max(maxResidual,
                        AccountModels.asNum(line.get("amount_residual_currency")));
                if (currency == null) currency = AccountModels.asId(line.get("currency_id"));
            }
            if (maxResidual > EPS) allSettled = false;
            if (allSettled && group.size() >= 2) {
                Map<String, Object> vals = new LinkedHashMap<>();
                vals.put("name", "FULL-" + date + "-" + id);
                vals.put("company_id", company);
                vals.put("currency_id", currency);
                vals.put("amount", 0.0d);
                vals.put("reconcile_date", date);
                int fullId = env.create("account.full.reconcile", vals);
                List<Integer> members = new ArrayList<>(group);
                env.write("account.move.line", members, Map.of("full_reconcile_id", fullId));
                List<Map<String, Object>> partials = env.searchRead("account.partial.reconcile",
                        List.of(List.of("debit_move_id", "in", members),
                                List.of("active", "=", true)),
                        List.of("id"));
                partials.addAll(env.searchRead("account.partial.reconcile",
                        List.of(List.of("credit_move_id", "in", members),
                                List.of("active", "=", true)),
                        List.of("id")));
                if (!partials.isEmpty()) {
                    List<Integer> partialIds = partials.stream()
                            .map(p -> ((Number) p.get("id")).intValue()).toList();
                    env.write("account.partial.reconcile", partialIds,
                            Map.of("full_reconcile_id", fullId));
                }
                fullIds.add(fullId);
            }
        }
        return fullIds;
    }

    private static void collectGroup(Env env, int startId, LinkedHashSet<Integer> group)
            throws Exception {
        List<Map<String, Object>> partials = env.searchRead("account.partial.reconcile",
                List.of(), PARTIAL_FIELDS);
        List<Integer> frontier = new ArrayList<>();
        frontier.add(startId);
        while (!frontier.isEmpty()) {
            int cur = frontier.remove(0);
            if (!group.add(cur)) continue;
            for (Map<String, Object> p : partials) {
                if (!AccountModels.asBool(p.get("active"))) continue;
                Integer d = AccountModels.asId(p.get("debit_move_id"));
                Integer c = AccountModels.asId(p.get("credit_move_id"));
                if (cur == (d == null ? -1 : d) || cur == (c == null ? -1 : c)) {
                    if (d != null && !group.contains(d)) frontier.add(d);
                    if (c != null && !group.contains(c)) frontier.add(c);
                }
            }
        }
        for (Map<String, Object> p : partials) {
            if (!AccountModels.asBool(p.get("active"))) continue;
            Integer d = AccountModels.asId(p.get("debit_move_id"));
            Integer c = AccountModels.asId(p.get("credit_move_id"));
            if ((d != null && group.contains(d)) || (c != null && group.contains(c))) {
                Integer exchange = AccountModels.asId(p.get("exchange_move_id"));
                if (exchange != null) {
                    for (Map<String, Object> l : AccountPostingService.moveLines(env, exchange))
                        group.add(((Number) l.get("id")).intValue());
                }
                Integer writeoff = AccountModels.asId(p.get("writeoff_move_id"));
                if (writeoff != null) {
                    for (Map<String, Object> l : AccountPostingService.moveLines(env, writeoff))
                        group.add(((Number) l.get("id")).intValue());
                }
            }
        }
    }

    /** Recomputes derived residual and payment_state on moves and payments. */
    public static void recomputeMoveResiduals(Env env, List<Integer> moveIds) throws Exception {
        for (Integer moveId : moveIds) {
            if (moveId == null || moveId <= 0) continue;
            Map<String, Object> move = AccountModels.row(env, "account.move", moveId,
                    AccountPostingService.MOVE_FIELDS);
            if (move.isEmpty() || "draft".equals(move.get("state"))) continue;
            double total = AccountModels.asNum(move.get("amount_total"));
            double residual = 0.0d;
            for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId)) {
                Integer account = AccountModels.asId(line.get("account_id"));
                if (account == null || !isReconcilable(env, account)) continue;
                residual = DecimalMath.add(residual, AccountModels.asNum(line.get("amount_residual")));
            }
            residual = AccountModels.roundMoney(residual);
            double paid = Math.max(0.0d, DecimalMath.round(DecimalMath.subtract(total, residual), 2));
            String paymentState = residual <= EPS ? "paid" : paid > EPS ? "partial" : "not_paid";
            env.write("account.move", List.of(moveId), Map.of(
                    "amount_paid", paid,
                    "amount_residual", residual,
                    "payment_state", paymentState));
            List<Map<String, Object>> payments = env.searchRead("account.payment",
                    List.of(List.of("move_id", "=", moveId)),
                    List.of("id", "amount", "destination_account_id"));
            for (Map<String, Object> payment : payments) {
                int pid = ((Number) payment.get("id")).intValue();
                double paymentAmount = AccountModels.asNum(payment.get("amount"));
                Integer destination = AccountModels.asId(payment.get("destination_account_id"));
                double paymentResidual = 0.0d;
                for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId)) {
                    if (destination == null
                            ? !isReconcilable(env, AccountModels.asId(line.get("account_id")))
                            : !destination.equals(AccountModels.asId(line.get("account_id")))) continue;
                    paymentResidual = DecimalMath.add(paymentResidual,
                            AccountModels.asNum(line.get("amount_residual")));
                }
                paymentResidual = AccountModels.roundMoney(paymentResidual);
                double reconciled = Math.max(0.0d,
                        DecimalMath.subtract(paymentAmount, Math.min(paymentAmount, paymentResidual)));
                env.write("account.payment", List.of(pid), Map.of(
                        "reconciled_amount", reconciled,
                        "residual", AccountModels.roundMoney(paymentAmount - reconciled)));
            }
        }
    }

    /** Reverses one or more partial reconciliations, restoring residuals exactly. */
    public static Map<String, Object> unreconcile(Env env, List<Integer> partialIds)
            throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Set<Integer> touchedLines = new LinkedHashSet<>();
            Set<Integer> touchedMoves = new LinkedHashSet<>();
            List<Integer> exchangeMoves = new ArrayList<>();
            int company = 0;
            for (int id : partialIds) {
                Map<String, Object> part = AccountModels.row(env, "account.partial.reconcile",
                        id, PARTIAL_FIELDS);
                if (part.isEmpty() || !AccountModels.asBool(part.get("active")))
                    throw new IllegalArgumentException("partial reconciliation not active: #" + id);
                company = AccountModels.asId(part.get("company_id"));
                AccountPostingService.assertNotLocked(env,
                        AccountModels.asText(part.get("date")), company);
                Integer d = AccountModels.asId(part.get("debit_move_id"));
                Integer c = AccountModels.asId(part.get("credit_move_id"));
                if (d != null) touchedLines.add(d);
                if (c != null) touchedLines.add(c);
                Integer exchange = AccountModels.asId(part.get("exchange_move_id"));
                if (exchange != null) exchangeMoves.add(exchange);
                Integer full = AccountModels.asId(part.get("full_reconcile_id"));
                if (full != null) {
                    env.unlink("account.full.reconcile", List.of(full));
                }
                env.write("account.partial.reconcile", List.of(id), Map.of("active", false));
            }
            for (int lineId : touchedLines) {
                Map<String, Object> line = recomputeLineResidual(env, lineId);
                Integer moveId = AccountModels.asId(line.get("move_id"));
                if (moveId != null) touchedMoves.add(moveId);
            }
            for (Integer moveId : touchedMoves) recomputeMoveResiduals(env, List.of(moveId));
            for (int exchangeMove : exchangeMoves) AccountPostingService.cancel(env, List.of(exchangeMove));
            AccountAuditLogService.log(env, "unreconcile", "account.partial.reconcile",
                    partialIds.isEmpty() ? 0 : partialIds.get(0), company);
            return Map.of("restored_lines", new ArrayList<>(touchedLines),
                    "reversed_exchange_moves", exchangeMoves);
        });
    }

    /** Writes off residual difference with a balanced journal entry and reconciles it. */
    public static Map<String, Object> writeOff(Env env, List<Integer> lineIds,
                                               Map<String, Object> kw) throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            Map<String, Object> options = kw == null ? Map.of() : kw;
            String date = options.get("date") == null
                    ? java.time.LocalDate.now().toString()
                    : AccountModels.requiredDate(options.get("date"), "write-off date");
            double total = 0.0d;
            int company = 0;
            int account = 0;
            String sign = null;
            for (int id : lineIds) {
                Map<String, Object> line = recomputeLineResidual(env, id);
                if (line.isEmpty()) throw new IllegalArgumentException("unknown journal item #" + id);
                double residual = AccountModels.asNum(line.get("amount_residual"));
                if (residual <= EPS) continue;
                company = AccountModels.asId(line.get("company_id"));
                account = AccountModels.asId(line.get("account_id"));
                double balance = AccountModels.asNum(line.get("balance"));
                String side = balance > 0 ? "debit" : "credit";
                if (sign == null) sign = side;
                else if (!sign.equals(side))
                    throw new IllegalArgumentException("write-off lines must be on the same side");
                total = DecimalMath.add(total, residual);
            }
            if (total <= EPS) throw new IllegalArgumentException("no residual to write off");
            int writeoffAccount = resolveWriteOffAccount(env, company, options);
            int journal = generalJournal(env, company);
            Map<String, Object> moveVals = new LinkedHashMap<>();
            moveVals.put("journal_id", journal);
            moveVals.put("company_id", company);
            moveVals.put("date", date);
            moveVals.put("invoice_date", date);
            moveVals.put("move_type", "entry");
            moveVals.put("ref", "Write-off");
            double amount = AccountModels.roundMoney(total);
            Map<String, Object> reconcileLine = new LinkedHashMap<>();
            reconcileLine.put("account_id", account);
            reconcileLine.put("name", "Write-off counterpart");
            reconcileLine.put("date", date);
            reconcileLine.put("balance", "debit".equals(sign) ? -amount : amount);
            reconcileLine.put("amount_currency", 0.0d);
            Map<String, Object> expenseLine = new LinkedHashMap<>();
            expenseLine.put("account_id", writeoffAccount);
            expenseLine.put("name", "Write-off difference");
            expenseLine.put("date", date);
            expenseLine.put("balance", "debit".equals(sign) ? amount : -amount);
            expenseLine.put("amount_currency", 0.0d);
            int moveId = AccountPostingService.createMove(env, moveVals,
                    List.of(reconcileLine, expenseLine));
            AccountPostingService.post(env, List.of(moveId));
            List<Map<String, Object>> created = AccountPostingService.moveLines(env, moveId);
            int counterpartId = ((Number) created.get(0).get("id")).intValue();
            List<Integer> debitIds = new ArrayList<>();
            List<Integer> creditIds = new ArrayList<>();
            if ("debit".equals(sign)) {
                debitIds.addAll(lineIds);
                creditIds.add(counterpartId);
            } else {
                debitIds.add(counterpartId);
                creditIds.addAll(lineIds);
            }
            Map<String, Object> result = reconcile(env, debitIds, creditIds,
                    Map.of("date", date, "amount", amount));
            AccountAuditLogService.log(env, "write_off", "account.move", moveId, company);
            return result;
        });
    }

    private static int resolveWriteOffAccount(Env env, int company, Map<String, Object> options)
            throws Exception {
        Integer provided = AccountModels.asId(options.get("writeoff_account_id"));
        if (provided != null) return provided;
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "name", "account_type", "active"));
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            String name = AccountModels.asText(a.get("name")).toLowerCase();
            if (name.contains("write") || name.contains("bad debt") || name.contains("rounding"))
                return ((Number) a.get("id")).intValue();
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if ("expense".equals(a.get("account_type")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no write-off account configured");
    }

    private static boolean isReconcilable(Env env, Integer accountId) {
        if (accountId == null) return false;
        Map<String, Object> a = AccountModels.row(env, "account.account", accountId,
                List.of("reconcile"));
        return AccountModels.asBool(a.get("reconcile"));
    }

    private static Map<String, Object> requireReconcilable(Env env, int lineId, boolean debitSide)
            throws Exception {
        Map<String, Object> line = AccountModels.row(env, "account.move.line", lineId,
                AccountPostingService.LINE_FIELDS);
        if (line.isEmpty()) throw new IllegalArgumentException("unknown journal item #" + lineId);
        if (!"posted".equals(line.get("state")))
            throw new IllegalArgumentException("only posted journal items can be reconciled");
        Integer account = AccountModels.asId(line.get("account_id"));
        if (!isReconcilable(env, account))
            throw new IllegalArgumentException("journal item account does not allow reconciliation");
        double residual = AccountModels.asNum(line.get("amount_residual"));
        if (residual <= EPS)
            throw new IllegalArgumentException("journal item #" + lineId + " has no residual");
        double balance = AccountModels.asNum(line.get("balance"));
        if (debitSide && balance <= 0)
            throw new IllegalArgumentException("journal item #" + lineId + " is not a debit line");
        if (!debitSide && balance >= 0)
            throw new IllegalArgumentException("journal item #" + lineId + " is not a credit line");
        Integer moveId = AccountModels.asId(line.get("move_id"));
        Map<String, Object> move = moveId == null ? Map.of()
                : AccountModels.row(env, "account.move", moveId, List.of("state"));
        if ("cancel".equals(move.get("state")))
            throw new IllegalArgumentException("cancelled entry cannot be reconciled");
        return line;
    }

    /** Finds unambiguous reconciliation candidates for statement lines (REC-007). */
    public static Map<String, Object> autoMatch(Env env, List<Integer> statementLineIds,
                                                Map<String, Object> kw) throws Exception {
        boolean apply = kw != null && AccountModels.asBool(kw.get("apply"));
        List<Map<String, Object>> matches = new ArrayList<>();
        List<Integer> reconciled = new ArrayList<>();
        for (int statementId : statementLineIds) {
            Map<String, Object> stmt = AccountModels.row(env, "account.bank.statement.line",
                    statementId, List.of("date", "amount", "currency_id", "partner_id",
                            "payment_ref", "ref", "external_reference", "state", "company_id"));
            if (stmt.isEmpty()) throw new IllegalArgumentException("unknown statement line #" + statementId);
            double amount = AccountModels.asNum(stmt.get("amount"));
            Integer partner = AccountModels.asId(stmt.get("partner_id"));
            Integer currency = AccountModels.asId(stmt.get("currency_id"));
            List<Map<String, Object>> candidates = new ArrayList<>();
            List<Map<String, Object>> lines = env.searchRead("account.move.line",
                    List.of(List.of("state", "=", "posted")),
                    List.of("id", "balance", "amount_residual", "partner_id", "currency_id",
                            "date", "ref", "name", "account_id", "company_id", "reconciled"));
            for (Map<String, Object> line : lines) {
                if (AccountModels.asBool(line.get("reconciled"))) continue;
                if (!Integer.valueOf(AccountModels.asId(stmt.get("company_id")))
                        .equals(AccountModels.asId(line.get("company_id")))) continue;
                double residual = AccountModels.asNum(line.get("amount_residual"));
                double expected = Math.abs(amount);
                boolean positive = amount > 0;
                double balance = AccountModels.asNum(line.get("balance"));
                if (positive && balance <= 0 || !positive && balance >= 0) continue;
                if (!DecimalMath.equals(residual, expected)) continue;
                Integer linePartner = AccountModels.asId(line.get("partner_id"));
                if (partner != null && linePartner != null && !partner.equals(linePartner)) continue;
                if (currency != null && AccountModels.asId(line.get("currency_id")) != null
                        && !currency.equals(AccountModels.asId(line.get("currency_id")))) continue;
                String ref = AccountModels.asText(stmt.get("payment_ref"));
                String lineRef = AccountModels.asText(line.get("ref"))
                        + " " + AccountModels.asText(line.get("name"));
                if (!ref.isBlank() && !lineRef.contains(ref)
                        && !AccountModels.asText(stmt.get("external_reference")).isBlank()
                        && !lineRef.contains(AccountModels.asText(stmt.get("external_reference"))))
                    continue;
                candidates.add(line);
            }
            String status = candidates.size() == 1 ? "matched"
                    : candidates.isEmpty() ? "none" : "ambiguous";
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("statement_line_id", statementId);
            entry.put("status", status);
            entry.put("candidate_ids", candidates.stream()
                    .map(c -> ((Number) c.get("id")).intValue()).toList());
            matches.add(entry);
            if (apply && candidates.size() == 1) {
                int lineId = ((Number) candidates.get(0).get("id")).intValue();
                boolean positive = amount > 0;
                Map<String, Object> result = reconcile(env,
                        positive ? List.of(lineId) : List.of(),
                        positive ? List.of() : List.of(lineId),
                        Map.of("date", AccountModels.asText(stmt.get("date")),
                                "amount", Math.abs(amount)));
                reconciled.addAll(castInts(result.get("partial_ids")));
                env.write("account.bank.statement.line", List.of(statementId),
                        Map.of("state", "matched"));
            }
        }
        return Map.of("matches", matches, "reconciled_partial_ids", reconciled);
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> castInts(Object raw) {
        if (raw instanceof List<?> list) {
            List<Integer> out = new ArrayList<>();
            for (Object o : list) if (o instanceof Number n) out.add(n.intValue());
            return out;
        }
        return List.of();
    }
}
