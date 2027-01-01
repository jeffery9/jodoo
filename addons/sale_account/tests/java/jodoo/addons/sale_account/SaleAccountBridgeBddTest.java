package jodoo.addons.sale_account;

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

/** Gherkin BDD scenarios from addons/sale_account/tests/features/sale_account_bridge.feature. */
public class SaleAccountBridgeBddTest {
    private final Env env;
    private int company;
    private int partner;
    private int ar;
    private int revenue;
    private int saleJournal;

    public SaleAccountBridgeBddTest() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("account", "sale", "sale_account");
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
}
