package jodoo.addons.account.models;

import jodoo.core.expr.DecimalMath;
import jodoo.core.orm.Env;
import jodoo.core.res.CurrencyService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Payment registration, posting, cancellation and reversal (PAY-001..PAY-008). */
public final class AccountPaymentService {
    private AccountPaymentService() {}

    public static final List<String> PAYMENT_FIELDS = List.of(
            "name", "payment_type", "partner_type", "partner_id", "amount", "currency_id",
            "date", "journal_id", "payment_method_id", "payment_reference", "company_id",
            "state", "move_id", "destination_account_id", "source_model", "source_id",
            "is_prepayment", "reconciled_amount", "residual", "analytic_distribution");

    /** Creates a draft payment with resolved company, currency and residual. */
    public static int create(Env env, Map<String, Object> vals) throws Exception {
        Map<String, Object> v = new LinkedHashMap<>(vals);
        int journalId = AccountModels.relationId(v.get("journal_id"), "journal_id");
        Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                List.of("company_id", "currency_id", "active", "type"));
        if (journal.isEmpty()) throw new IllegalArgumentException("unknown journal #" + journalId);
        int company = AccountModels.companyOf(env, AccountModels.asId(v.get("company_id")));
        Integer journalCompany = AccountModels.asId(journal.get("company_id"));
        if (journalCompany != null && journalCompany != company)
            throw new IllegalArgumentException("payment journal company differs from payment company");
        int currency = AccountModels.asId(v.get("currency_id")) != null
                ? AccountModels.asId(v.get("currency_id"))
                : AccountModels.asId(journal.get("currency_id")) != null
                ? AccountModels.asId(journal.get("currency_id"))
                : AccountPostingService.companyCurrency(env, company);
        double amount = AccountModels.roundMoney(v.get("amount"));
        if (amount <= 0) throw new IllegalArgumentException("payment amount must be positive");
        String date = AccountModels.requiredDate(v.get("date"), "payment date");
        String paymentType = AccountModels.asText(v.get("payment_type"));
        if (!AccountPayment.PAYMENT_TYPES.contains(paymentType))
            throw new IllegalArgumentException("invalid payment_type: " + paymentType);
        v.put("company_id", company);
        v.put("currency_id", currency);
        v.put("amount", amount);
        v.put("date", date);
        v.put("state", "draft");
        v.put("reconciled_amount", 0.0d);
        v.put("residual", amount);
        v.put("name", v.get("name") == null ? "" : v.get("name"));
        return env.create("account.payment", v);
    }

    /** Posts draft payments and generates their accounting entries (PAY-003). */
    public static List<Integer> post(Env env, List<Integer> ids) throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            List<Integer> posted = new ArrayList<>();
            for (int id : ids) {
                Map<String, Object> payment = AccountModels.row(env, "account.payment", id,
                        PAYMENT_FIELDS);
                if (payment.isEmpty()) throw new IllegalArgumentException("unknown payment #" + id);
                if (!"draft".equals(payment.get("state")))
                    throw new IllegalArgumentException("only draft payments can be posted");
                String date = AccountModels.asText(payment.get("date"));
                int company = AccountModels.asId(payment.get("company_id"));
                AccountPostingService.assertNotLocked(env, date, company);
                double amount = AccountModels.asNum(payment.get("amount"));
                int currency = AccountModels.asId(payment.get("currency_id"));
                int companyCurrency = AccountPostingService.companyCurrency(env, company);
                String paymentType = AccountModels.asText(payment.get("payment_type"));
                int journalId = AccountModels.relationId(payment.get("journal_id"), "journal_id");
                Map<String, Object> journal = AccountModels.row(env, "account.journal", journalId,
                        List.of("outstanding_receipt_account_id", "outstanding_payment_account_id",
                                "default_account_id"));
                boolean inbound = "inbound".equals(paymentType);
                Integer counterpart = AccountModels.asId(payment.get("destination_account_id"));
                if (counterpart == null) {
                    counterpart = resolveDestinationAccount(env, payment, company, inbound);
                }
                Integer outstanding = inbound
                        ? AccountModels.asId(journal.get("outstanding_receipt_account_id"))
                        : AccountModels.asId(journal.get("outstanding_payment_account_id"));
                if (outstanding == null) outstanding = resolveOutstandingAccount(env, company, inbound);
                double companyAmount = CurrencyService.convert(env, currency, companyCurrency,
                        amount, date, company, true);
                Map<String, Object> moveVals = new LinkedHashMap<>();
                moveVals.put("journal_id", journalId);
                moveVals.put("company_id", company);
                moveVals.put("currency_id", currency);
                moveVals.put("date", date);
                moveVals.put("invoice_date", date);
                moveVals.put("move_type", "entry");
                moveVals.put("ref", AccountModels.asText(payment.get("payment_reference")));
                moveVals.put("partner_id", payment.get("partner_id"));
                moveVals.put("source_model", "account.payment");
                moveVals.put("source_id", id);
                Map<String, Object> outstandingLine = new LinkedHashMap<>();
                outstandingLine.put("account_id", outstanding);
                outstandingLine.put("partner_id", payment.get("partner_id"));
                outstandingLine.put("name", inbound ? "Outstanding receipt" : "Outstanding payment");
                outstandingLine.put("date", date);
                outstandingLine.put("date_maturity", date);
                outstandingLine.put("amount_currency", inbound ? amount : AccountModels.roundMoney(-amount));
                outstandingLine.put("balance", inbound ? companyAmount : AccountModels.roundMoney(-companyAmount));
                outstandingLine.put("analytic_distribution", payment.get("analytic_distribution"));
                Map<String, Object> counterpartLine = new LinkedHashMap<>();
                counterpartLine.put("account_id", counterpart);
                counterpartLine.put("partner_id", payment.get("partner_id"));
                counterpartLine.put("name", inbound ? "Customer payment" : "Vendor payment");
                counterpartLine.put("date", date);
                counterpartLine.put("date_maturity", date);
                counterpartLine.put("amount_currency", inbound ? AccountModels.roundMoney(-amount) : amount);
                counterpartLine.put("balance", inbound ? AccountModels.roundMoney(-companyAmount) : companyAmount);
                List<Map<String, Object>> lines = inbound
                        ? List.of(outstandingLine, counterpartLine)
                        : List.of(counterpartLine, outstandingLine);
                int moveId = AccountPostingService.createMove(env, moveVals, lines);
                AccountPostingService.post(env, List.of(moveId));
                String name = AccountModels.asText(payment.get("name"));
                if (name.isBlank()) name = AccountModels.asText(
                        AccountModels.row(env, "account.move", moveId, List.of("name")).get("name"));
                env.write("account.payment", List.of(id), Map.of(
                        "move_id", moveId, "state", "posted", "name", name,
                        "destination_account_id", counterpart));
                AccountAuditLogService.log(env, "post", "account.payment", id, company);
                posted.add(id);
            }
            return posted;
        });
    }

    private static int resolveDestinationAccount(Env env, Map<String, Object> payment,
                                                 int company, boolean inbound) throws Exception {
        boolean prepayment = AccountModels.asBool(payment.get("is_prepayment"));
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "account_type", "name", "reconcile", "active"));
        String wanted = prepayment
                ? (inbound ? "asset_current" : "liability_current")
                : (inbound ? "asset_receivable" : "liability_payable");
        Integer partner = AccountModels.asId(payment.get("partner_id"));
        if (partner != null && !prepayment) {
            String property = inbound
                    ? "property_account_receivable_id" : "property_account_payable_id";
            Map<String, Object> p = AccountModels.row(env, "res.partner", partner, List.of(property));
            Integer configured = AccountModels.asId(p.get(property));
            if (configured != null) return configured;
        }
        if (prepayment) {
            String hint = inbound ? "customer prepayment" : "vendor prepayment";
            for (Map<String, Object> a : accounts) {
                Integer c = AccountModels.asId(a.get("company_id"));
                if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
                if (AccountModels.asText(a.get("name")).toLowerCase().contains(hint)
                        && AccountModels.asBool(a.get("reconcile")))
                    return ((Number) a.get("id")).intValue();
            }
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (wanted.equals(a.get("account_type"))
                    && AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (wanted.equals(a.get("account_type")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no destination account for "
                + (inbound ? "inbound" : "outbound") + " payment");
    }

    private static int resolveOutstandingAccount(Env env, int company, boolean inbound)
            throws Exception {
        List<Map<String, Object>> accounts = env.searchRead("account.account", List.of(),
                List.of("id", "company_id", "account_type", "name", "reconcile", "active"));
        String hint = inbound ? "outstanding receipt" : "outstanding payment";
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (AccountModels.asText(a.get("name")).toLowerCase().contains(hint)
                    && AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        for (Map<String, Object> a : accounts) {
            Integer c = AccountModels.asId(a.get("company_id"));
            if (c != null && c != company || !AccountModels.asBool(a.get("active"))) continue;
            if (AccountModels.asBool(a.get("reconcile")))
                return ((Number) a.get("id")).intValue();
        }
        throw new IllegalArgumentException("no outstanding " + hint + " account configured");
    }

    /** Cancels a draft or posted payment together with its accounting entry. */
    public static void cancel(Env env, List<Integer> ids) throws Exception {
        AccountPostingService.inTransaction(env, () -> {
            for (int id : ids) {
                Map<String, Object> payment = AccountModels.row(env, "account.payment", id,
                        PAYMENT_FIELDS);
                if (payment.isEmpty()) throw new IllegalArgumentException("unknown payment #" + id);
                String state = AccountModels.asText(payment.get("state"));
                if ("cancel".equals(state)) throw new IllegalArgumentException("payment already cancelled");
                int company = AccountModels.asId(payment.get("company_id"));
                AccountPostingService.assertNotLocked(env, AccountModels.asText(payment.get("date")), company);
                Integer moveId = AccountModels.asId(payment.get("move_id"));
                if (moveId != null && "posted".equals(state)) {
                    AccountPostingService.cancel(env, List.of(moveId));
                }
                env.write("account.payment", List.of(id), Map.of("state", "cancel"));
                AccountAuditLogService.log(env, "cancel", "account.payment", id, company);
            }
            return null;
        });
    }

    /** Reverses posted payments with a balanced reversing move. */
    public static Map<String, Object> reverse(Env env, List<Integer> ids) throws Exception {
        return AccountPostingService.inTransaction(env, () -> {
            List<Integer> created = new ArrayList<>();
            for (int id : ids) {
                Map<String, Object> payment = AccountModels.row(env, "account.payment", id,
                        PAYMENT_FIELDS);
                if (payment.isEmpty()) throw new IllegalArgumentException("unknown payment #" + id);
                if (!"posted".equals(payment.get("state")))
                    throw new IllegalArgumentException("only posted payments can be reversed");
                Integer moveId = AccountModels.asId(payment.get("move_id"));
                if (moveId == null) throw new IllegalArgumentException("posted payment has no entry");
                Map<String, Object> reversal = AccountPostingService.reverse(env,
                        List.of(moveId), Map.of("date", payment.get("date")));
                int reversalMove = ((List<?>) reversal.get("move_ids")).size() == 1
                        ? ((Number) ((List<?>) reversal.get("move_ids")).get(0)).intValue()
                        : -1;
                Map<String, Object> vals = new LinkedHashMap<>(payment);
                vals.remove("id");
                vals.put("name", "REV-" + AccountModels.asText(payment.get("name")));
                vals.put("state", "posted");
                vals.put("move_id", reversalMove);
                vals.put("source_model", "account.payment");
                vals.put("source_id", id);
                vals.put("reconciled_amount", 0.0d);
                vals.put("residual", AccountModels.asNum(payment.get("amount")));
                int newId = env.create("account.payment", vals);
                AccountAuditLogService.log(env, "reverse", "account.payment", id,
                        AccountModels.asId(payment.get("company_id")));
                created.add(newId);
            }
            return Map.of("payment_ids", created, "payment_id",
                    created.isEmpty() ? null : created.get(0));
        });
    }

    /** Reconciles a payment's destination journal item against one or more invoices/bills. */
    public static Map<String, Object> reconcileInvoices(Env env, int paymentId,
                                                        List<Integer> moveIds,
                                                        Map<String, Object> kw)
            throws Exception {
        Map<String, Object> payment = AccountModels.row(env, "account.payment", paymentId,
                PAYMENT_FIELDS);
        if (payment.isEmpty()) throw new IllegalArgumentException("unknown payment #" + paymentId);
        if (!"posted".equals(payment.get("state")))
            throw new IllegalArgumentException("only posted payments can be reconciled");
        Integer paymentMove = AccountModels.asId(payment.get("move_id"));
        int destination = AccountModels.relationId(payment.get("destination_account_id"),
                "destination_account_id");
        List<Integer> debitIds = new ArrayList<>();
        List<Integer> creditIds = new ArrayList<>();
        for (Map<String, Object> line : AccountPostingService.moveLines(env, paymentMove)) {
            if (!Integer.valueOf(destination).equals(AccountModels.asId(line.get("account_id"))))
                continue;
            if (AccountModels.asNum(line.get("balance")) > 0) debitIds.add(((Number) line.get("id")).intValue());
            else creditIds.add(((Number) line.get("id")).intValue());
        }
        for (int moveId : moveIds) {
            for (Map<String, Object> line : AccountPostingService.moveLines(env, moveId)) {
                Integer acc = AccountModels.asId(line.get("account_id"));
                if (acc == null || !AccountModels.asBool(
                        AccountModels.row(env, "account.account", acc,
                                List.of("reconcile")).get("reconcile"))) continue;
                if (AccountModels.asNum(line.get("amount_residual")) <= 0.005d) continue;
                if (AccountModels.asNum(line.get("balance")) > 0) debitIds.add(((Number) line.get("id")).intValue());
                else creditIds.add(((Number) line.get("id")).intValue());
            }
        }
        return AccountReconcileService.reconcile(env, debitIds, creditIds, kw);
    }
}
