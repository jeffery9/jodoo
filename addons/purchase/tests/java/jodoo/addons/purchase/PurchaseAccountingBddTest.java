package jodoo.addons.purchase;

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

/** Gherkin BDD scenarios from addons/purchase/tests/features/purchase_accounting.feature. */
public class PurchaseAccountingBddTest {
    private final Env env;
    private int company;
    private int partner;
    private int ap;
    private int expense;
    private int purchaseJournal;
    private int vendorPrepayments;
    private int bankJournal;

    public PurchaseAccountingBddTest() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("account", "purchase");
        env = new Env(manager.current(), memory);
        int usd = env.create("res.currency", Map.of("name", "USD", "symbol", "$",
                "decimal_places", 2, "rounding", 0.01));
        int companyPartner = env.create("res.partner", Map.of("name", "Bridge Co"));
        company = env.create("res.company", Map.of("name", "Bridge Co",
                "partner_id", companyPartner, "currency_id", usd));
        partner = env.create("res.partner", Map.of("name", "Supply", "company_id", company));
        ap = env.create("account.account", Map.of("name", "Accounts Payable", "code", "1100",
                "account_type", "liability_payable", "reconcile", true, "company_id", company));
        expense = env.create("account.account", Map.of("name", "Operating Expense", "code", "5000",
                "account_type", "expense", "company_id", company));
        purchaseJournal = env.create("account.journal", Map.of("name", "Vendor Bills",
                "code", "PUR", "type", "purchase", "company_id", company,
                "sequence_prefix", "PUR", "sequence_next", 1));
        vendorPrepayments = env.create("account.account", Map.of(
                "name", "Vendor Prepayments", "code", "1120",
                "account_type", "asset_current", "reconcile", true, "company_id", company));
        int outstandingPayment = env.create("account.account", Map.of(
                "name", "Outstanding Payments", "code", "1110",
                "account_type", "asset_current", "reconcile", true, "company_id", company));
        bankJournal = env.create("account.journal", Map.of("name", "Bank Journal",
                "code", "BNK", "type", "bank", "company_id", company,
                "sequence_prefix", "BNK", "sequence_next", 1,
                "outstanding_payment_account_id", outstandingPayment));
    }

    private int order(boolean confirm) throws Exception {
        int id = env.create("purchase.order", Map.of("name", "PO-BR-1", "partner_id", partner,
                "company_id", company, "date", "2026-03-01"));
        env.create("purchase.order.line", Map.of("order_id", id, "name", "Materials",
                "account_code", "5000", "quantity", 3.0d, "price_unit", 20.0d));
        if (confirm) env.invoke("purchase.order", List.of(id), "action_confirm");
        return id;
    }

    @Test("Given a company with a purchase journal, accounts payable and a confirmed purchase order; when I invoke action_create_bill and action_post_bill on the purchase order; then a posted vendor bill debits expense and credits accounts payable; and the purchase order records the bill id and posted invoice state")
    public void confirmedOrderCreatesAndPostsBill() throws Exception {
        int id = order(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(id), "action_create_bill");
        int billId = ((Number) created.get("invoice_id")).intValue();
        eq(env.read("purchase.order", id, "invoice_state"), "draft");
        eq(((Number) env.read("purchase.order", id, "invoice_id")).intValue(), billId);
        eq(env.read("account.move", billId, "state"), "draft");
        eq(env.read("account.move", billId, "source_model"), "purchase.order");
        eq(((Number) env.read("account.move", billId, "source_id")).intValue(), id);

        env.invoke("purchase.order", List.of(id), "action_post_bill");
        eq(env.read("account.move", billId, "state"), "posted");
        eq(env.read("purchase.order", id, "invoice_state"), "posted");
        List<Map<String, Object>> lines = env.searchRead("account.move.line",
                List.of(List.of("move_id", "=", billId)), List.of("account_id", "debit", "credit"));
        eq(lines.size(), 2);
        boolean debitedExpense = false;
        boolean creditedAp = false;
        for (Map<String, Object> line : lines) {
            int account = ((Number) line.get("account_id")).intValue();
            double debit = ((Number) line.get("debit")).doubleValue();
            double credit = ((Number) line.get("credit")).doubleValue();
            if (account == expense && debit == 60.0d) debitedExpense = true;
            if (account == ap && credit == 60.0d) creditedAp = true;
        }
        isTrue(debitedExpense, "expense must be debited");
        isTrue(creditedAp, "payable must be credited");
    }

    @Test("Given a company with a purchase journal, accounts payable and a draft purchase order; when I attempt to bill the draft order or bill a confirmed order twice; then no additional account move is created")
    public void rejectsDraftAndDuplicateBilling() throws Exception {
        int draft = order(false);
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("purchase.order", List.of(draft), "action_create_bill"));
        int confirmed = order(true);
        env.invoke("purchase.order", List.of(confirmed), "action_create_bill");
        int before = env.search("account.move", List.of()).size();
        throwsOf(IllegalArgumentException.class,
                () -> env.invoke("purchase.order", List.of(confirmed), "action_create_bill"));
        eq(env.search("account.move", List.of()).size(), before);
    }

    @Test("Given a confirmed purchase order with a bank journal and vendor prepayment account; when I register a supplier payment and a prepayment, bill the order and reconcile payments; then both payments settle the vendor bill")
    public void supplierPaymentAndPrepaymentSettleBill() throws Exception {
        int id = order(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> payment = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(id), "action_register_payment",
                Map.of("amount", 20.0d, "date", "2026-03-05",
                        "payment_reference", "PAY-PO-1"));
        int paymentId = ((Number) payment.get("payment_id")).intValue();
        eq(env.read("account.payment", paymentId, "payment_type"), "outbound");
        eq(env.read("account.payment", paymentId, "is_prepayment"), false);
        eq(env.read("account.payment", paymentId, "state"), "posted");
        eq(env.read("account.payment", paymentId, "source_model"), "purchase.order");
        eq(((Number) env.read("account.payment", paymentId, "source_id")).intValue(), id);
        eq(((Number) env.read("account.payment", paymentId, "destination_account_id")).intValue(), ap);
        eq(((Number) env.read("account.payment", paymentId, "journal_id")).intValue(), bankJournal);

        @SuppressWarnings("unchecked")
        Map<String, Object> prepayment = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(id), "action_register_payment",
                Map.of("amount", 40.0d, "date", "2026-03-06", "is_prepayment", true));
        int prepayId = ((Number) prepayment.get("payment_id")).intValue();
        eq(env.read("account.payment", prepayId, "is_prepayment"), true);
        eq(((Number) env.read("account.payment", prepayId, "destination_account_id")).intValue(),
                vendorPrepayments);

        @SuppressWarnings("unchecked")
        Map<String, Object> created = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(id), "action_create_bill");
        int billId = ((Number) created.get("invoice_id")).intValue();
        env.invoke("purchase.order", List.of(id), "action_post_bill");
        eq(env.read("account.move", billId, "payment_state"), "not_paid");

        @SuppressWarnings("unchecked")
        Map<String, Object> reconciled = (Map<String, Object>) env.invoke(
                "purchase.order", List.of(id), "action_reconcile_payments",
                Map.of("date", "2026-03-10"));
        eq(((List<?>) reconciled.get("payment_ids")).size(), 2);
        isTrue(((List<?>) reconciled.get("partial_ids")).size() >= 2,
                "both payments must create reconciliation links");
        eq(env.read("account.move", billId, "payment_state"), "paid");
        eq(((Number) env.read("account.move", billId, "amount_residual")).doubleValue(), 0.0d);
        eq(((Number) env.read("account.payment", paymentId, "residual")).doubleValue(), 0.0d);
        eq(((Number) env.read("account.payment", prepayId, "residual")).doubleValue(), 0.0d);

        throwsOf(IllegalArgumentException.class, () -> env.invoke(
                "purchase.order", List.of(id), "action_register_payment", Map.of("amount", -5.0d)));
    }
}
