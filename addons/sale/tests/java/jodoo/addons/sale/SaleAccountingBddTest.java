package jodoo.addons.sale;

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

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.eq;
import static jodoo.core.test.Assert.isTrue;
import static jodoo.core.test.Assert.throwsOf;

/** Gherkin BDD scenarios from addons/sale/tests/features/sale_accounting.feature. */
public class SaleAccountingBddTest {
    private final Env env;
    private int company;
    private int partner;
    private int ar;
    private int revenue;
    private int saleJournal;
    private int customerPrepayments;
    private int downPaymentAccount;
    private int bankJournal;

    public SaleAccountingBddTest() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("account", "sale");
        env = new Env(manager.current(), memory);
        int usd = env.create("res.currency", Map.of("name", "USD", "symbol", "$",
                "decimal_places", 2, "rounding", 0.01));
        int companyPartner = env.create("res.partner", Map.of("name", "Bridge Co"));
        company = env.create("res.company", Map.of("name", "Bridge Co",
                "partner_id", companyPartner, "currency_id", usd));
        partner = env.create("res.partner", Map.of("name", "Acme", "company_id", company));
        ar = env.create("account.account", Map.of("name", "Accounts Receivable", "code", "1000",
                "account_type", "asset_receivable", "reconcile", true, "company_id", company));
        revenue = env.create("account.account", Map.of("name", "Sales Revenue", "code", "4000",
                "account_type", "income", "company_id", company));
        saleJournal = env.create("account.journal", Map.of("name", "Customer Invoices",
                "code", "SAL", "type", "sale", "company_id", company,
                "sequence_prefix", "SAL", "sequence_next", 1));
        customerPrepayments = env.create("account.account", Map.of(
                "name", "Customer Prepayments", "code", "1030",
                "account_type", "liability_current", "reconcile", true, "company_id", company));
        downPaymentAccount = env.create("account.account", Map.of(
                "name", "Customer Down Payments", "code", "1040",
                "account_type", "liability_current", "reconcile", true, "company_id", company));
        int outstandingReceipt = env.create("account.account", Map.of(
                "name", "Outstanding Receipts", "code", "1010",
                "account_type", "asset_current", "reconcile", true, "company_id", company));
        bankJournal = env.create("account.journal", Map.of("name", "Bank Journal",
                "code", "BNK", "type", "bank", "company_id", company,
                "sequence_prefix", "BNK", "sequence_next", 1,
                "outstanding_receipt_account_id", outstandingReceipt));
    }

    private int order(boolean confirm) throws Exception {
        int id = env.create("sale.order", Map.of("name", "SO-BR-1", "partner_id", partner,
                "company_id", company, "date", "2026-03-01"));
        env.create("sale.order.line", Map.of("order_id", id, "name", "Consulting",
                "account_code", "4000", "quantity", 2.0d, "price_unit", 50.0d));
        if (confirm) env.invoke("sale.order", List.of(id), "action_confirm");
        return id;
    }

    @Test("Given a company with a sale journal, accounts receivable and a confirmed sales order; when I invoke action_create_invoice and action_post_invoice on the sales order; then a posted customer invoice debits accounts receivable and credits revenue; and the sales order records the invoice id and posted invoice state")
    public void confirmedOrderCreatesAndPostsInvoice() throws Exception {
        int id = order(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_create_invoice");
        int invoiceId = ((Number) created.get("invoice_id")).intValue();
        eq(env.read("sale.order", id, "invoice_state"), "draft");
        eq(((Number) env.read("sale.order", id, "invoice_id")).intValue(), invoiceId);
        eq(env.read("account.move", invoiceId, "state"), "draft");
        eq(env.read("account.move", invoiceId, "source_model"), "sale.order");
        eq(((Number) env.read("account.move", invoiceId, "source_id")).intValue(), id);

        env.invoke("sale.order", List.of(id), "action_post_invoice");
        eq(env.read("account.move", invoiceId, "state"), "posted");
        eq(env.read("sale.order", id, "invoice_state"), "posted");
        List<Map<String, Object>> lines = env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", invoiceId)), List.of("account_id", "debit", "credit"));
        eq(lines.size(), 2);
        boolean debitedAr = false;
        boolean creditedRevenue = false;
        for (Map<String, Object> line : lines) {
            int account = ((Number) line.get("account_id")).intValue();
            double debit = ((Number) line.get("debit")).doubleValue();
            double credit = ((Number) line.get("credit")).doubleValue();
            if (account == ar && debit == 100.0d) debitedAr = true;
            if (account == revenue && credit == 100.0d) creditedRevenue = true;
        }
        isTrue(debitedAr, "receivable must be debited");
        isTrue(creditedRevenue, "revenue must be credited");
    }

    @Test("Given a company with a sale journal, accounts receivable and a draft sales order; when I attempt to invoice the draft order or invoice a confirmed order twice; then no additional account move is created")
    public void rejectsDraftAndDuplicateInvoicing() throws Exception {
        int draft = order(false);
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("sale.order", List.of(draft), "action_create_invoice"));
        int confirmed = order(true);
        env.invoke("sale.order", List.of(confirmed), "action_create_invoice");
        int before = env.search("account.move", List.of()).size();
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("sale.order", List.of(confirmed), "action_create_invoice"));
        eq(env.search("account.move", List.of()).size(), before);
    }

    @Test("Given a confirmed sales order with a bank journal and customer prepayment account; when I register a customer prepayment, invoice the order and reconcile payments; then the prepayment is posted to Customer Prepayments and settles the customer invoice")
    public void customerPrepaymentSettlesInvoice() throws Exception {
        int id = order(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> prepayment = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_register_prepayment",
                Map.of("amount", 40.0d, "date", "2026-03-05",
                        "payment_reference", "PREPAY-SO-1"));
        int paymentId = ((Number) prepayment.get("payment_id")).intValue();
        eq(env.read("account.payment", paymentId, "payment_type"), "inbound");
        eq(env.read("account.payment", paymentId, "is_prepayment"), true);
        eq(env.read("account.payment", paymentId, "state"), "posted");
        eq(env.read("account.payment", paymentId, "source_model"), "sale.order");
        eq(((Number) env.read("account.payment", paymentId, "source_id")).intValue(), id);
        eq(((Number) env.read("account.payment", paymentId, "destination_account_id")).intValue(),
                customerPrepayments);
        eq(((Number) env.read("account.payment", paymentId, "journal_id")).intValue(), bankJournal);

        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_create_invoice");
        int invoiceId = ((Number) created.get("invoice_id")).intValue();
        env.invoke("sale.order", List.of(id), "action_post_invoice");
        eq(env.read("account.move", invoiceId, "payment_state"), "not_paid");

        @SuppressWarnings("unchecked")
        Map<String, Object> reconciled = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_reconcile_payments",
                Map.of("date", "2026-03-10"));
        isTrue(!((List<?>) reconciled.get("partial_ids")).isEmpty(),
                "prepayment must create a reconciliation link");
        eq(env.read("account.move", invoiceId, "payment_state"), "partial");
        eq(((Number) env.read("account.move", invoiceId, "amount_residual")).doubleValue(), 60.0d);
        eq(((Number) env.read("account.payment", paymentId, "residual")).doubleValue(), 0.0d);

        throwsOf(IllegalArgumentException.class, () -> env.invoke(
                "sale.order", List.of(id), "action_register_prepayment", Map.of("amount", 0.0d)));
    }

    @Test("Given a confirmed sales order of 100; when I create a 40 percent down payment invoice, create the final invoice and reconcile a 100 customer prepayment; then the down payment and final invoice both post and settle")
    public void downPaymentInvoiceReducesFinalInvoice() throws Exception {
        int draft = order(false);
        throwsOf(IllegalArgumentException.class, () -> env.invoke(
                "sale.order", List.of(draft), "action_create_down_payment_invoice",
                Map.of("percent", 40.0d)));
        int id = order(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> down = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_create_down_payment_invoice",
                Map.of("percent", 40.0d, "date", "2026-03-02"));
        int downInvoice = ((Number) down.get("invoice_id")).intValue();
        eq(((Number) down.get("amount")).doubleValue(), 40.0d);
        eq(env.read("account.move", downInvoice, "state"), "posted");
        eq(env.read("account.move", downInvoice, "is_down_payment"), true);
        eq(env.read("account.move", downInvoice, "amount_total"), 40.0d);
        eq(env.read("account.move", downInvoice, "source_model"), "sale.order");
        eq(((Number) env.read("account.move", downInvoice, "source_id")).intValue(), id);
        for (Map<String, Object> l : env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", downInvoice)),
                List.of("account_id", "debit", "credit"))) {
            int account = ((Number) l.get("account_id")).intValue();
            if (account == ar) eq(((Number) l.get("debit")).doubleValue(), 40.0d);
            if (account == downPaymentAccount) eq(((Number) l.get("credit")).doubleValue(), 40.0d);
        }
        throwsOf(IllegalArgumentException.class, () -> env.invoke(
                "sale.order", List.of(id), "action_create_down_payment_invoice",
                Map.of("amount", 120.0d)));

        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_create_invoice");
        int invoiceId = ((Number) created.get("invoice_id")).intValue();
        env.invoke("sale.order", List.of(id), "action_post_invoice");
        eq(env.read("account.move", invoiceId, "is_down_payment"), false);
        eq(env.read("account.move", invoiceId, "amount_total"), 60.0d);
        for (Map<String, Object> l : env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", invoiceId)),
                List.of("account_id", "debit", "credit"))) {
            int account = ((Number) l.get("account_id")).intValue();
            if (account == downPaymentAccount) eq(((Number) l.get("debit")).doubleValue(), 40.0d);
            if (account == ar) eq(((Number) l.get("debit")).doubleValue(), 60.0d);
            if (account == revenue) eq(((Number) l.get("credit")).doubleValue(), 100.0d);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> prepayment = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_register_prepayment",
                Map.of("amount", 100.0d, "date", "2026-03-05"));
        @SuppressWarnings("unchecked")
        Map<String, Object> reconciled = (Map<String, Object>) env.invoke(
                "sale.order", List.of(id), "action_reconcile_payments",
                Map.of("date", "2026-03-10"));
        isTrue(((List<?>) reconciled.get("partial_ids")).size() >= 2,
                "both the down payment and final invoice must be settled");
        eq(env.read("account.move", downInvoice, "payment_state"), "paid");
        eq(env.read("account.move", invoiceId, "payment_state"), "paid");
        eq(((Number) env.read("account.payment",
                ((Number) prepayment.get("payment_id")).intValue(), "residual")).doubleValue(), 0.0d);
    }

    @Test("Given a confirmed sales order; when I create a line with a non-finite quantity or unit price; then both hostile lines are rejected")
    public void nonFiniteLineQuantityAndPriceAreRejected() throws Exception {
        int id = order(true);
        for (String field : List.of("quantity", "price_unit")) {
            for (double hostile : List.of(Double.NaN,
                    Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                Map<String, Object> vals = new java.util.LinkedHashMap<>();
                vals.put("order_id", id);
                vals.put("name", "Hostile line");
                vals.put("account_code", "4000");
                vals.put("quantity", 1.0d);
                vals.put("price_unit", 10.0d);
                vals.put(field, hostile);
                throwsOf(IllegalArgumentException.class, () -> env.create("sale.order.line", vals));
            }
        }
    }
}
