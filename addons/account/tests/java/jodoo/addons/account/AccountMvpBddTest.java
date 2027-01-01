package jodoo.addons.account;

import jodoo.addons.account.models.AccountAnalyticService;
import jodoo.addons.account.models.AccountBridgeSupport;
import jodoo.addons.account.models.AccountBankService;
import jodoo.addons.account.models.AccountInvoiceService;
import jodoo.addons.account.models.AccountPaymentService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.addons.account.models.AccountReconcileService;
import jodoo.addons.account.models.AccountReportService;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/account/tests/features/account_mvp.feature. */
public class AccountMvpBddTest {
    private final RegistryManager manager;
    private final Store memory;
    private final ModuleManager modules;
    private final Env env;

    private int company;
    private int usd;
    private int eur;
    private int customer;
    private int vendor;
    private int ar;
    private int outstandingReceipt;
    private int bankAccount;
    private int prepaymentReceived;
    private int ap;
    private int outstandingPayment;
    private int prepaymentPaid;
    private int equity;
    private int revenue;
    private int expense;
    private int outputTaxAccount;
    private int inputTaxAccount;
    private int exchangeAccount;
    private int writeoffAccount;
    private int saleJournal;
    private int purchaseJournal;
    private int bankJournal;
    private int generalJournal;
    private int outTax;
    private int inTax;
    private int costCenterPlan;
    private int profitCenterPlan;
    private int ccProduction;
    private int ccRd;
    private int pcMim;

    public AccountMvpBddTest() throws Exception {
        manager = RegistryPresets.withResModels(WorkerDefs.defs());
        memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        for (String addon : List.of("account", "sale", "purchase"))
            modules.install(addon);
        env = new Env(manager.current(), memory);
        seed();
    }

    private void seed() throws Exception {
        usd = env.create("res.currency", Map.of("name", "USD", "symbol", "$",
                "decimal_places", 2, "rounding", 0.01));
        eur = env.create("res.currency", Map.of("name", "EUR", "symbol", "€",
                "decimal_places", 2, "rounding", 0.01));
        env.create("res.currency.rate", Map.of("currency_id", eur, "name", "2026-01-01",
                "company_rate", 1.10));
        env.create("res.currency.rate", Map.of("currency_id", eur, "name", "2026-02-01",
                "company_rate", 1.00));
        List<Map<String, Object>> companies = env.searchRead("res.company", List.of(), List.of("id"));
        if (companies.isEmpty()) {
            int companyPartner = env.create("res.partner", Map.of("name", "Main Co"));
            company = env.create("res.company", Map.of("name", "Main Co",
                    "partner_id", companyPartner, "currency_id", usd));
        } else {
            company = ((Number) companies.get(0).get("id")).intValue();
            env.write("res.company", List.of(company), Map.of("currency_id", usd));
        }
        customer = env.create("res.partner", Map.of("name", "Acme Customer", "company_id", company));
        vendor = env.create("res.partner", Map.of("name", "Supply Vendor", "company_id", company));

        ar = account("1000", "Accounts Receivable", "asset_receivable", true);
        outstandingReceipt = account("1010", "Outstanding Receipts", "asset_current", true);
        bankAccount = account("1020", "Bank Account", "asset_cash", true);
        prepaymentReceived = account("1030", "Customer Prepayments", "liability_current", true);
        ap = account("1100", "Accounts Payable", "liability_payable", true);
        outstandingPayment = account("1110", "Outstanding Payments", "asset_current", true);
        prepaymentPaid = account("1120", "Vendor Prepayments", "asset_current", true);
        equity = account("2000", "Opening Equity", "equity", false);
        outputTaxAccount = account("2100", "Output Tax", "liability_current", false);
        inputTaxAccount = account("2200", "Input Tax", "asset_current", false);
        revenue = account("4000", "Sales Revenue", "income", false);
        expense = account("5000", "Operating Expense", "expense", false);
        exchangeAccount = account("6000", "Currency Exchange Difference", "expense", false);
        writeoffAccount = account("6100", "Write-off Difference", "expense", false);

        saleJournal = journal("SAL", "Customer Invoices", "sale");
        purchaseJournal = journal("PUR", "Vendor Bills", "purchase");
        bankJournal = journal("BNK", "Bank Journal", "bank");
        generalJournal = journal("GEN", "Miscellaneous", "general");
        env.write("account.journal", List.of(bankJournal), Map.of(
                "default_account_id", bankAccount,
                "outstanding_receipt_account_id", outstandingReceipt,
                "outstanding_payment_account_id", outstandingPayment));

        outTax = env.create("account.tax", Map.of("name", "Output VAT 10%", "amount", 10.0,
                "amount_type", "percent", "type_tax_use", "sale",
                "account_id", outputTaxAccount, "company_id", company));
        inTax = env.create("account.tax", Map.of("name", "Input VAT 10%", "amount", 10.0,
                "amount_type", "percent", "type_tax_use", "purchase",
                "account_id", inputTaxAccount, "company_id", company));

        costCenterPlan = env.create("account.analytic.plan", Map.of(
                "name", "Cost Center", "code", "CC", "company_id", company));
        profitCenterPlan = env.create("account.analytic.plan", Map.of(
                "name", "Profit Center", "code", "PC", "required", true, "company_id", company));
        ccProduction = env.create("account.analytic.account", Map.of(
                "name", "Production", "code", "CC-PROD", "plan_id", costCenterPlan,
                "company_id", company));
        ccRd = env.create("account.analytic.account", Map.of(
                "name", "R&D", "code", "CC-RD", "plan_id", costCenterPlan,
                "company_id", company));
        pcMim = env.create("account.analytic.account", Map.of(
                "name", "MIM", "code", "PC-MIM", "plan_id", profitCenterPlan,
                "company_id", company));
    }

    private int account(String code, String name, String type, boolean reconcile) throws Exception {
        return env.create("account.account", Map.of("code", code, "name", name,
                "account_type", type, "reconcile", reconcile, "company_id", company));
    }

    private int journal(String code, String name, String type) throws Exception {
        return env.create("account.journal", Map.of("code", code, "name", name,
                "type", type, "company_id", company, "currency_id", usd,
                "sequence_prefix", code));
    }

    private Map<String, Object> line(int accountId, double balance, double amountCurrency) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("account_id", accountId);
        line.put("name", "Journal line");
        line.put("date", "2026-01-15");
        line.put("balance", balance);
        line.put("amount_currency", amountCurrency);
        return line;
    }

    private List<Map<String, Object>> linesOf(int moveId) throws Exception {
        return AccountPostingService.moveLines(env, moveId);
    }

    private Map<String, Object> row(int moveId) throws Exception {
        return AccountBridgeSupport.row(env, "account.move", moveId, AccountPostingService.MOVE_FIELDS);
    }

    @Test("Given an accounting runtime with a chart of accounts, journals and a tax; when I post a balanced journal entry and reject unbalanced or posted-edit attempts; then debit equals credit in company currency and tax lines carry the mapped tax account")
    public void foundationAndPosting() throws Exception {
        int move = AccountPostingService.createMove(env, Map.of(
                "journal_id", generalJournal, "company_id", company, "date", "2026-01-15",
                "move_type", "entry", "ref", "Opening"),
                List.of(line(expense, 100.0, 100.0), line(equity, -100.0, -100.0)));
        List<Map<String, Object>> before = linesOf(move);
        eq(before.size(), 2);
        double debit = 0.0;
        double credit = 0.0;
        for (Map<String, Object> l : before) {
            debit += ((Number) l.get("debit")).doubleValue();
            credit += ((Number) l.get("credit")).doubleValue();
        }
        eq(Math.round(debit * 100.0) / 100.0, 100.0);
        eq(Math.round(credit * 100.0) / 100.0, 100.0);
        AccountPostingService.post(env, List.of(move));
        eq(row(move).get("state"), "posted");
        isTrue(jodoo.core.expr.DecimalMath.equals(debit, credit), "debit equals credit");

        int lineCountBefore = env.searchCount("account.move.line",
                jodoo.core.orm.Query.of().domain(List.of(List.of("state", "=", "posted"))));
        Throwable unbalanced = throwsOf(IllegalArgumentException.class, () -> {
            int bad = AccountPostingService.createMove(env, Map.of(
                    "journal_id", generalJournal, "company_id", company, "date", "2026-01-15"),
                    List.of(line(expense, 100.0, 100.0), line(equity, -90.0, -90.0)));
            AccountPostingService.post(env, List.of(bad));
        });
        isTrue(unbalanced.getMessage().contains("unbalanced"), unbalanced.getMessage());
        eq(env.searchCount("account.move.line",
                jodoo.core.orm.Query.of().domain(List.of(List.of("state", "=", "posted")))), lineCountBefore);

        Throwable immutable = throwsOf(IllegalArgumentException.class,
                () -> env.write("account.move", List.of(move), Map.of("ref", "Tampered")));
        isTrue(immutable.getMessage().contains("immutable"), immutable.getMessage());
        eq(row(move).get("ref"), "Opening");

        int taxMove = AccountPostingService.createMove(env, Map.of(
                "journal_id", generalJournal, "company_id", company, "date", "2026-01-15"),
                List.of(line(expense, 110.0, 110.0), line(revenue, -100.0, -100.0),
                        line(outputTaxAccount, -10.0, -10.0)));
        AccountPostingService.post(env, List.of(taxMove));
        boolean taxLinePresent = false;
        for (Map<String, Object> l : linesOf(taxMove)) {
            if (Integer.valueOf(outputTaxAccount).equals(
                    jodoo.core.expr.Values.idsOf(l.get("account_id")).stream().findFirst().orElse(-1)))
                taxLinePresent = true;
        }
        isTrue(taxLinePresent, "tax line carries mapped tax account");

        env.create("account.lock.date", Map.of("name", "January 2026", "kind", "accounting",
                "date_end", "2026-01-31", "company_id", company));
        Env user = env.withUser(2);
        Throwable locked = throwsOf(IllegalArgumentException.class, () ->
                AccountPostingService.post(user, List.of(AccountPostingService.createMove(user,
                        Map.of("journal_id", generalJournal, "company_id", company,
                                "date", "2026-01-20"),
                        List.of(line(expense, 5.0, 5.0), line(equity, -5.0, -5.0))))));
        isTrue(locked.getMessage().contains("locked"), locked.getMessage());
    }

    @Test("Given an accounting runtime with a confirmed sales order; when I create and post its customer invoice; then the posted entry debits accounts receivable and credits revenue and output tax")
    public void salesOrderToCustomerInvoice() throws Exception {
        int order = confirmedSaleOrder("SO-001", 100.0, outTax);
        Map<String, Object> result = (Map<String, Object>) env.invoke(
                "sale.order", List.of(order), "action_create_invoice");
        int invoice = ((Number) result.get("invoice_id")).intValue();
        env.invoke("sale.order", List.of(order), "action_post_invoice");
        Map<String, Object> move = row(invoice);
        eq(move.get("move_type"), "out_invoice");
        eq(move.get("state"), "posted");
        eq(move.get("amount_untaxed"), 100.0);
        eq(move.get("amount_tax"), 10.0);
        eq(move.get("amount_total"), 110.0);
        eq(move.get("source_model"), "sale.order");
        eq(move.get("source_id"), order);
        double arDebit = 0.0;
        double revenueCredit = 0.0;
        double taxCredit = 0.0;
        for (Map<String, Object> l : linesOf(invoice)) {
            Integer acc = jodoo.core.expr.Values.idsOf(l.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(ar)) arDebit += ((Number) l.get("debit")).doubleValue();
            if (acc.equals(revenue)) revenueCredit += ((Number) l.get("credit")).doubleValue();
            if (acc.equals(outputTaxAccount)) taxCredit += ((Number) l.get("credit")).doubleValue();
        }
        eq(Math.round(arDebit * 100.0) / 100.0, 110.0);
        eq(Math.round(revenueCredit * 100.0) / 100.0, 100.0);
        eq(Math.round(taxCredit * 100.0) / 100.0, 10.0);
        eq(env.read("sale.order", order, "invoice_state"), "posted");
    }

    @Test("Given an accounting runtime with a confirmed purchase order; when I create and post its vendor bill; then the posted entry debits expense and input tax and credits accounts payable")
    public void purchaseOrderToVendorBill() throws Exception {
        int order = confirmedPurchaseOrder("PO-001", 200.0, inTax);
        Map<String, Object> result = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(order), "action_create_bill");
        int bill = ((Number) result.get("invoice_id")).intValue();
        AccountPostingService.post(env, List.of(bill));
        Map<String, Object> move = row(bill);
        eq(move.get("move_type"), "in_invoice");
        eq(move.get("amount_total"), 220.0);
        eq(move.get("source_model"), "purchase.order");
        eq(move.get("source_id"), order);
        double expenseDebit = 0.0;
        double taxDebit = 0.0;
        double apCredit = 0.0;
        for (Map<String, Object> l : linesOf(bill)) {
            Integer acc = jodoo.core.expr.Values.idsOf(l.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(expense)) expenseDebit += ((Number) l.get("debit")).doubleValue();
            if (acc.equals(inputTaxAccount)) taxDebit += ((Number) l.get("debit")).doubleValue();
            if (acc.equals(ap)) apCredit += ((Number) l.get("credit")).doubleValue();
        }
        eq(Math.round(expenseDebit * 100.0) / 100.0, 200.0);
        eq(Math.round(taxDebit * 100.0) / 100.0, 20.0);
        eq(Math.round(apCredit * 100.0) / 100.0, 220.0);
    }

    @Test("Given an accounting runtime with posted customer invoices; when I register customer payments and reconcile them against invoices; then outstanding receipts are cleared by bank reconciliation and each invoice residual equals invoice total minus reconciled amount")
    public void customerPaymentAndMultipleInvoices() throws Exception {
        int inv1 = postedInvoice(100.0, null);
        int inv2 = postedInvoice(50.0, null);
        int pay1 = postedPayment("inbound", customer, 60.0, false);
        int pay2 = postedPayment("inbound", customer, 90.0, false);
        int ar1 = arLine(inv1);
        int ar2 = arLine(inv2);
        Map<String, Object> p1 = AccountPaymentService.reconcileInvoices(env, pay1,
                List.of(inv1), Map.of("date", "2026-01-20"));
        eq(((List<?>) p1.get("partial_ids")).size(), 1);
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", ar1,
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 40.0);
        eq(row(inv1).get("payment_state"), "partial");

        // One payment settles two invoices.
        AccountPaymentService.reconcileInvoices(env, pay2, List.of(inv1, inv2),
                Map.of("date", "2026-01-21"));
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", ar1,
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 0.0);
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", ar2,
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 0.0);
        eq(row(inv1).get("payment_state"), "paid");
        eq(row(inv2).get("payment_state"), "paid");

        // Bank statement clears outstanding receipt.
        for (int pay : List.of(pay1, pay2)) {
            int paymentMove = ((Number) AccountBridgeSupport.row(env, "account.payment", pay,
                    List.of("move_id")).get("move_id")).intValue();
            int outstanding = outstandingLine(paymentMove, outstandingReceipt);
            double amount = ((Number) AccountBridgeSupport.row(env, "account.move.line", outstanding,
                    List.of("debit")).get("debit")).doubleValue();
            int statement = env.create("account.bank.statement", Map.of(
                    "name", "ST-" + pay, "journal_id", bankJournal, "company_id", company,
                    "date", "2026-01-22"));
            int stmtLine = AccountBankService.importLine(env, Map.of(
                    "statement_id", statement, "date", "2026-01-22", "amount", amount,
                    "payment_ref", "PAY-" + pay, "external_reference", "EXT-" + pay,
                    "company_id", company), Map.of());
            Map<String, Object> rec = AccountBankService.reconcileLine(env, stmtLine,
                    Map.of("payment_id", pay));
            eq(rec.get("state"), "matched");
        }
        int paymentMove1 = ((Number) AccountBridgeSupport.row(env, "account.payment", pay1,
                List.of("move_id")).get("move_id")).intValue();
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line",
                outstandingLine(paymentMove1, outstandingReceipt),
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 0.0);
    }

    @Test("Given an accounting runtime with posted vendor bills; when I register vendor payments, prepayments and reconcile them; then outstanding payments are cleared and residuals match the reconciled amounts")
    public void vendorPaymentAndPrepayment() throws Exception {
        int bill1 = postedBill(100.0, null);
        int bill2 = postedBill(80.0, null);
        int pay = postedPayment("outbound", vendor, 60.0, false);
        AccountPaymentService.reconcileInvoices(env, pay, List.of(bill1),
                Map.of("date", "2026-01-20"));
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", arLine(bill1),
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 40.0);
        int pay2 = postedPayment("outbound", vendor, 120.0, false);
        AccountPaymentService.reconcileInvoices(env, pay2, List.of(bill1, bill2),
                Map.of("date", "2026-01-21"));
        eq(row(bill1).get("payment_state"), "paid");
        eq(row(bill2).get("payment_state"), "paid");

        int prepay = postedPayment("outbound", vendor, 50.0, true);
        int prepaymentMove = ((Number) AccountBridgeSupport.row(env, "account.payment", prepay,
                List.of("move_id")).get("move_id")).intValue();
        int prepayLine = outstandingLine(prepaymentMove, prepaymentPaid);
        isTrue(((Number) AccountBridgeSupport.row(env, "account.move.line", prepayLine,
                List.of("amount_residual")).get("amount_residual")).doubleValue() > 0,
                "vendor prepayment stays open");
        int futureBill = postedBill(50.0, null);
        AccountPaymentService.reconcileInvoices(env, prepay, List.of(futureBill),
                Map.of("date", "2026-01-25"));
        eq(row(futureBill).get("payment_state"), "paid");
    }

    @Test("Given an accounting runtime with a bank journal and statement lines; when I import statement lines, detect duplicates and reconcile payments, invoices and bank charges; then duplicate external references are rejected and unidentified lines stay pending")
    public void bankStatementsDuplicatesAndCharges() throws Exception {
        int invoice = postedInvoice(100.0, null);
        int statement = env.create("account.bank.statement", Map.of(
                "name", "ST-BANK-01", "journal_id", bankJournal, "company_id", company,
                "date", "2026-01-22"));
        int first = AccountBankService.importLine(env, Map.of(
                "statement_id", statement, "date", "2026-01-22", "amount", 100.0,
                "external_reference", "BANK-REF-1", "payment_ref", "Direct Settlement",
                "company_id", company), Map.of());
        eq(AccountBridgeSupport.row(env, "account.bank.statement.line", first,
                List.of("is_duplicate")).get("is_duplicate"), false);
        int duplicate = AccountBankService.importLine(env, Map.of(
                "statement_id", statement, "date", "2026-01-22", "amount", 100.0,
                "external_reference", "BANK-REF-1", "payment_ref", "Direct Settlement",
                "company_id", company), Map.of());
        eq(AccountBridgeSupport.row(env, "account.bank.statement.line", duplicate,
                List.of("is_duplicate")).get("is_duplicate"), true);
        Throwable strict = throwsOf(IllegalArgumentException.class, () ->
                AccountBankService.importLine(env, Map.of(
                        "statement_id", statement, "date", "2026-01-22", "amount", 100.0,
                        "external_reference", "BANK-REF-1", "company_id", company),
                        Map.of("strict", true)));
        isTrue(strict.getMessage().contains("duplicate"), strict.getMessage());
        eq(String.valueOf(AccountBridgeSupport.row(env, "account.bank.statement.line", duplicate,
                List.of("state")).get("state")), "pending");

        Map<String, Object> matched = AccountBankService.reconcileLine(env, first,
                Map.of("move_ids", List.of(invoice)));
        eq(matched.get("state"), "matched");
        eq(row(invoice).get("payment_state"), "paid");

        int charge = AccountBankService.importLine(env, Map.of(
                "statement_id", statement, "date", "2026-01-23", "amount", -5.0,
                "external_reference", "FEE-1", "payment_ref", "Bank Charge",
                "company_id", company), Map.of());
        Map<String, Object> chargeRes = AccountBankService.reconcileLine(env, charge,
                Map.of("counterpart_account_id", expense));
        eq(chargeRes.get("state"), "posted");
        int chargeMove = ((Number) AccountBridgeSupport.row(env, "account.bank.statement.line", charge,
                List.of("move_id")).get("move_id")).intValue();
        double expenseDebit = 0.0;
        for (Map<String, Object> l : linesOf(chargeMove)) {
            Integer acc = jodoo.core.expr.Values.idsOf(l.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(expense)) expenseDebit += ((Number) l.get("debit")).doubleValue();
        }
        eq(Math.round(expenseDebit * 100.0) / 100.0, 5.0);
    }

    @Test("Given an accounting runtime with a foreign-currency invoice and a payment at a different rate; when I reconcile, reverse reconciliation and apply a write-off; then exchange difference is posted as a separate journal line and reversal restores the original residuals")
    public void exchangeDifferenceReversalAndWriteOff() throws Exception {
        int invoice = AccountInvoiceService.createInvoice(env, Map.of(
                "move_type", "out_invoice", "journal_id", saleJournal,
                "company_id", company, "currency_id", eur, "partner_id", customer,
                "date", "2026-01-15"),
                List.of(invoiceLine("EUR service", revenue, 100.0)));
        AccountPostingService.post(env, List.of(invoice));
        int arLine = arLine(invoice);
        double invoiceBalance = ((Number) AccountBridgeSupport.row(env, "account.move.line", arLine,
                List.of("balance")).get("balance")).doubleValue();
        eq(Math.round(invoiceBalance * 100.0) / 100.0, 110.0);

        int payment = postedPayment("inbound", customer, 100.0, false);
        int paymentMove = ((Number) AccountBridgeSupport.row(env, "account.payment", payment,
                List.of("move_id")).get("move_id")).intValue();
        int paymentAr = outstandingLine(paymentMove, ar);
        Map<String, Object> rec = AccountReconcileService.reconcile(env, List.of(arLine),
                List.of(paymentAr), Map.of("date", "2026-02-01", "amount", 100.0));
        List<?> exchange = (List<?>) rec.get("exchange_move_ids");
        isTrue(exchange.size() == 1, "exchange difference entry posted");
        int exchangeMove = ((Number) exchange.get(0)).intValue();
        boolean hasFxLine = false;
        for (Map<String, Object> l : linesOf(exchangeMove)) {
            Integer acc = jodoo.core.expr.Values.idsOf(l.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(exchangeAccount)) hasFxLine = true;
        }
        isTrue(hasFxLine, "exchange difference carries FX account");
        eq(row(invoice).get("payment_state"), "paid");
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", arLine,
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 0.0);

        List<?> partials = (List<?>) rec.get("partial_ids");
        List<Integer> allPartials = new ArrayList<>();
        for (Object p : partials) allPartials.add(((Number) p).intValue());
        AccountReconcileService.unreconcile(env, allPartials);
        eq(Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", arLine,
                List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0, 110.0);
        eq(row(invoice).get("payment_state"), "not_paid");

        Map<String, Object> writeoff = AccountReconcileService.writeOff(env, List.of(arLine),
                Map.of("date", "2026-02-02"));
        isTrue(!((List<?>) writeoff.get("partial_ids")).isEmpty());
        eq(row(invoice).get("payment_state"), "paid");
    }

    @Test("Given an accounting runtime with cost center and profit center plans; when I post an invoice carrying analytic distribution and query analytic lines; then distribution percentages must sum to 100 per plan and analytic lines split the amount exactly")
    public void analyticDistributionAndPropagation() throws Exception {
        String distribution = "{\"" + ccProduction + "\": 60, \"" + ccRd + "\": 40, \""
                + pcMim + "\": 100}";
        int order = confirmedSaleOrder("SO-ANA", 100.0, null);
        env.write("sale.order.line", env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", order)), List.of("id")).stream()
                .map(r -> ((Number) r.get("id")).intValue()).toList(),
                Map.of("analytic_distribution", distribution));
        int invoice = ((Number) ((Map<String, Object>) env.invoke(
                "sale.order", List.of(order), "action_create_invoice"))
                .get("invoice_id")).intValue();
        AccountPostingService.post(env, List.of(invoice));
        List<Map<String, Object>> analytic = AccountAnalyticService.analyticLines(env,
                costCenterPlan, null);
        double prod = 0.0;
        double rd = 0.0;
        for (Map<String, Object> l : analytic) {
            int acc = ((Number) l.get("account_id")).intValue();
            if (acc == ccProduction) prod += ((Number) l.get("amount")).doubleValue();
            if (acc == ccRd) rd += ((Number) l.get("amount")).doubleValue();
        }
        eq(Math.round(prod * 100.0) / 100.0, -60.0);
        eq(Math.round(rd * 100.0) / 100.0, -40.0);

        Throwable badDistribution = throwsOf(IllegalArgumentException.class, () ->
                AccountAnalyticService.validateDistribution(env, company,
                        "{\"" + ccProduction + "\": 60, \"" + ccRd + "\": 30}"));
        isTrue(badDistribution.getMessage().contains("100"), badDistribution.getMessage());

        Map<String, Object> report = AccountReportService.analyticReport(env,
                Map.of("plan_id", costCenterPlan));
        eq(Math.round(((Number) report.get("revenue")).doubleValue() * 100.0) / 100.0, 100.0);
    }

    @Test("Given an accounting runtime with posted invoices, payments and bank settlements; when I generate the general ledger, trial balance, balance sheet and profit and loss; then trial balance debits equal credits and balance sheet assets equal liabilities plus equity")
    public void generalLedgerAndStatements() throws Exception {
        int invoice = postedInvoice(100.0, null);
        int payment = postedPayment("inbound", customer, 100.0, false);
        AccountPaymentService.reconcileInvoices(env, payment, List.of(invoice),
                Map.of("date", "2026-01-20"));
        int paymentMove = ((Number) AccountBridgeSupport.row(env, "account.payment", payment,
                List.of("move_id")).get("move_id")).intValue();
        int outstanding = outstandingLine(paymentMove, outstandingReceipt);
        double bankAmount = ((Number) AccountBridgeSupport.row(env, "account.move.line", outstanding,
                List.of("debit")).get("debit")).doubleValue();
        int statement = env.create("account.bank.statement", Map.of(
                "name", "ST-FIN", "journal_id", bankJournal, "company_id", company,
                "date", "2026-01-22"));
        int stmtLine = AccountBankService.importLine(env, Map.of(
                "statement_id", statement, "date", "2026-01-22", "amount", bankAmount,
                "external_reference", "FIN-1", "company_id", company), Map.of());
        AccountBankService.reconcileLine(env, stmtLine, Map.of("payment_id", payment));

        List<Map<String, Object>> ledger = AccountReportService.generalLedger(env,
                Map.of("date_from", "2026-01-01", "date_to", "2026-01-31"));
        isTrue(ledger.size() >= 6, "general ledger lists posted items");
        Map<String, Object> trial = AccountReportService.trialBalance(env, Map.of());
        eq(trial.get("balanced"), true);
        eq(Math.round(((Number) trial.get("total_debit")).doubleValue() * 100.0) / 100.0,
                Math.round(((Number) trial.get("total_credit")).doubleValue() * 100.0) / 100.0);
        Map<String, Object> bs = AccountReportService.balanceSheet(env,
                Map.of("date_to", "2026-01-31"));
        eq(bs.get("balanced"), true);
        eq(Math.round(((Number) bs.get("assets")).doubleValue() * 100.0) / 100.0,
                Math.round(((Number) bs.get("total_liabilities_and_equity")).doubleValue() * 100.0) / 100.0);
        Map<String, Object> pnl = AccountReportService.profitAndLoss(env,
                Map.of("date_to", "2026-01-31"));
        eq(Math.round(((Number) pnl.get("net_profit")).doubleValue() * 100.0) / 100.0, 100.0);
        Map<String, Object> drill = AccountReportService.drillDown(env,
                ((Number) ledger.get(0).get("id")).intValue());
        notNull(drill.get("journal_entry_id"));
    }

    @Test("Given an accounting runtime with partially settled invoices and bills; when I generate aged receivable, aged payable and analytic reports; then aged totals equal the unreconciled residuals and analytic totals equal analytic line sums")
    public void agedBalancesAndAnalyticTotals() throws Exception {
        String distribution = "{\"" + ccProduction + "\": 100, \"" + pcMim + "\": 100}";
        int inv = postedInvoice(100.0, null, distribution);
        int pay = postedPayment("inbound", customer, 40.0, false);
        AccountPaymentService.reconcileInvoices(env, pay, List.of(inv),
                Map.of("date", "2026-01-20"));
        int bill = postedBill(80.0, null, distribution);
        int vendorPay = postedPayment("outbound", vendor, 30.0, false);
        AccountPaymentService.reconcileInvoices(env, vendorPay, List.of(bill),
                Map.of("date", "2026-01-20"));
        Map<String, Object> arAged = AccountReportService.agedBalances(env, true,
                Map.of("as_of_date", "2026-03-01"));
        eq(Math.round(((Number) arAged.get("total")).doubleValue() * 100.0) / 100.0, 60.0);
        Map<String, Object> apAged = AccountReportService.agedBalances(env, false,
                Map.of("as_of_date", "2026-03-01"));
        eq(Math.round(((Number) apAged.get("total")).doubleValue() * 100.0) / 100.0, 50.0);
        eq(Math.round(((Number) arAged.get("total")).doubleValue() * 100.0) / 100.0,
                Math.round(((Number) AccountBridgeSupport.row(env, "account.move.line", arLine(inv),
                        List.of("amount_residual")).get("amount_residual")).doubleValue() * 100.0) / 100.0);
        Map<String, Object> analytic = AccountReportService.analyticReport(env, Map.of());
        eq(Math.round(((Number) analytic.get("revenue")).doubleValue() * 100.0) / 100.0, 100.0);
        eq(Math.round(((Number) analytic.get("expense")).doubleValue() * 100.0) / 100.0, 80.0);
    }

    private int confirmedSaleOrder(String name, double amount, Integer taxId) throws Exception {
        int order = env.create("sale.order", Map.of("name", name, "partner_id", customer,
                "company_id", company, "currency_id", usd, "date", "2026-01-10"));
        env.create("sale.order.line", Map.of("order_id", order, "name", "Consulting",
                "account_id", revenue, "quantity", 1.0, "price_unit", amount,
                "tax_id", taxId == null ? 0 : taxId));
        env.invoke("sale.order", List.of(order), "action_confirm");
        return order;
    }

    private int confirmedPurchaseOrder(String name, double amount, Integer taxId) throws Exception {
        int order = env.create("purchase.order", Map.of("name", name, "partner_id", vendor,
                "company_id", company, "currency_id", usd, "date", "2026-01-10"));
        env.create("purchase.order.line", Map.of("order_id", order, "name", "Materials",
                "account_id", expense, "quantity", 1.0, "price_unit", amount,
                "tax_id", taxId == null ? 0 : taxId));
        env.invoke("purchase.order", List.of(order), "action_confirm");
        return order;
    }

    private Map<String, Object> invoiceLine(String name, int account, double amount) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("name", name);
        line.put("account_id", account);
        line.put("quantity", 1.0);
        line.put("price_unit", amount);
        return line;
    }

    private int postedInvoice(double amount, Integer taxId) throws Exception {
        return postedInvoice(amount, taxId, null);
    }

    private int postedInvoice(double amount, Integer taxId, String distribution) throws Exception {
        Map<String, Object> line = invoiceLine("Service", revenue, amount);
        if (taxId != null) line.put("tax_ids", List.of(taxId));
        if (distribution != null) line.put("analytic_distribution", distribution);
        int move = AccountInvoiceService.createInvoice(env, Map.of(
                "move_type", "out_invoice", "journal_id", saleJournal, "company_id", company,
                "currency_id", usd, "partner_id", customer, "date", "2026-01-10"),
                List.of(line));
        AccountPostingService.post(env, List.of(move));
        return move;
    }

    private int postedBill(double amount, Integer taxId) throws Exception {
        return postedBill(amount, taxId, null);
    }

    private int postedBill(double amount, Integer taxId, String distribution) throws Exception {
        Map<String, Object> line = invoiceLine("Goods", expense, amount);
        if (taxId != null) line.put("tax_ids", List.of(taxId));
        if (distribution != null) line.put("analytic_distribution", distribution);
        int move = AccountInvoiceService.createInvoice(env, Map.of(
                "move_type", "in_invoice", "journal_id", purchaseJournal, "company_id", company,
                "currency_id", usd, "partner_id", vendor, "date", "2026-01-10"),
                List.of(line));
        AccountPostingService.post(env, List.of(move));
        return move;
    }

    private int postedPayment(String paymentType, int partner, double amount,
                              boolean prepayment) throws Exception {
        int payment = AccountPaymentService.create(env, Map.of(
                "payment_type", paymentType,
                "partner_type", "inbound".equals(paymentType) ? "customer" : "supplier",
                "partner_id", partner, "journal_id", bankJournal, "currency_id", usd,
                "company_id", company, "date", "2026-01-20", "amount", amount,
                "is_prepayment", prepayment, "payment_reference", "PAY-" + paymentType));
        AccountPaymentService.post(env, List.of(payment));
        return payment;
    }

    private int arLine(int moveId) throws Exception {
        for (Map<String, Object> line : linesOf(moveId)) {
            Integer acc = jodoo.core.expr.Values.idsOf(line.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(ar) || acc.equals(ap)) return ((Number) line.get("id")).intValue();
        }
        throw new IllegalStateException("no receivable/payable line on move #" + moveId);
    }

    private int outstandingLine(int moveId, int accountId) throws Exception {
        for (Map<String, Object> line : linesOf(moveId)) {
            Integer acc = jodoo.core.expr.Values.idsOf(line.get("account_id")).stream().findFirst().orElse(-1);
            if (acc.equals(accountId)) return ((Number) line.get("id")).intValue();
        }
        throw new IllegalStateException("no line for account #" + accountId + " on move #" + moveId);
    }
}
