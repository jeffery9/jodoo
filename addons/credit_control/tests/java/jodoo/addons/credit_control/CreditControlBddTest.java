package jodoo.addons.credit_control;

import jodoo.addons.account.models.AccountModels;
import jodoo.addons.credit_control.models.CreditControlService;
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

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/credit_control/tests/features/credit_control.feature. */
public class CreditControlBddTest {
    private final Env env;
    private int usd;
    private int company;
    private int partner;
    private int ar;
    private int revenue;
    private int downPaymentAccount;
    private int saleJournal;
    private int bankJournal;

    public CreditControlBddTest() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("credit_control");
        env = new Env(manager.current(), memory);
        usd = env.create("res.currency", Map.of("name", "USD", "symbol", "$",
                "decimal_places", 2, "rounding", 0.01));
        int companyPartner = env.create("res.partner", Map.of("name", "Credit Co"));
        company = env.create("res.company", Map.of("name", "Credit Co",
                "partner_id", companyPartner, "currency_id", usd));
        partner = env.create("res.partner", Map.of("name", "Acme", "company_id", company));
        ar = env.create("account.account", Map.of("name", "Accounts Receivable", "code", "1000",
                "account_type", "asset_receivable", "reconcile", true, "company_id", company));
        revenue = env.create("account.account", Map.of("name", "Sales Revenue", "code", "4000",
                "account_type", "income", "company_id", company));
        downPaymentAccount = env.create("account.account", Map.of(
                "name", "Customer Down Payments", "code", "1040",
                "account_type", "liability_current", "reconcile", true, "company_id", company));
        int outstandingReceipt = env.create("account.account", Map.of(
                "name", "Outstanding Receipts", "code", "1010",
                "account_type", "asset_current", "reconcile", true, "company_id", company));
        saleJournal = env.create("account.journal", Map.of("name", "Customer Invoices",
                "code", "SAL", "type", "sale", "company_id", company,
                "sequence_prefix", "SAL", "sequence_next", 1));
        bankJournal = env.create("account.journal", Map.of("name", "Bank Journal",
                "code", "BNK", "type", "bank", "company_id", company,
                "sequence_prefix", "BNK", "sequence_next", 1,
                "outstanding_receipt_account_id", outstandingReceipt));
    }

    private int orderSeq = 0;

    private int policy(String label, Integer customer, double limit, double percent,
                       String mode, String enforcement) throws Exception {
        return policy(label, customer, limit, percent, mode, enforcement, "block", 0);
    }

    private int policy(String label, Integer customer, double limit, double percent,
                       String mode, String enforcement, String overdueAction, int graceDays)
            throws Exception {
        Map<String, Object> vals = new java.util.LinkedHashMap<>();
        vals.put("name", label);
        vals.put("company_id", company);
        vals.put("credit_limit", limit);
        vals.put("prepayment_percent", percent);
        vals.put("prepayment_mode", mode);
        vals.put("enforcement", enforcement);
        vals.put("overdue_action", overdueAction);
        vals.put("overdue_grace_days", graceDays);
        if (customer != null) vals.put("partner_id", customer);
        return env.create("credit.control.policy", vals);
    }

    private int order(double total, boolean confirm) throws Exception {
        int id = env.create("sale.order", Map.of("name", "SO-CC-" + (++orderSeq),
                "partner_id", partner, "company_id", company, "currency_id", usd,
                "date", "2026-03-01"));
        env.create("sale.order.line", Map.of("order_id", id, "name", "Consulting",
                "account_code", "4000", "quantity", 1.0d, "price_unit", total));
        if (confirm) env.invoke("sale.order", List.of(id), "action_confirm");
        return id;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> downPayment(int orderId, double amount) throws Exception {
        return (Map<String, Object>) env.invoke("sale.order", List.of(orderId),
                "action_create_down_payment_invoice", Map.of("amount", amount,
                        "date", "2026-03-02"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> prepayment(int orderId, double amount) throws Exception {
        return (Map<String, Object>) env.invoke("sale.order", List.of(orderId),
                "action_register_prepayment", Map.of("amount", amount,
                        "date", "2026-03-03"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> createInvoice(int orderId) throws Exception {
        return (Map<String, Object>) env.invoke("sale.order", List.of(orderId),
                "action_create_invoice");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> deliver(int orderId, Object... args) throws Exception {
        return (Map<String, Object>) env.invoke("sale.order", List.of(orderId),
                "action_deliver", args);
    }

    private int firstLine(int orderId) throws Exception {
        return ((Number) env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", orderId)), List.of("id"))
                .get(0).get("id")).intValue();
    }

    private int dueInvoice(String dueDate, double residual) throws Exception {
        Map<String, Object> vals = new java.util.LinkedHashMap<>();
        vals.put("move_type", "out_invoice");
        vals.put("journal_id", saleJournal);
        vals.put("company_id", company);
        vals.put("currency_id", usd);
        vals.put("partner_id", partner);
        vals.put("date", java.time.LocalDate.now().toString());
        vals.put("invoice_date_due", dueDate);
        vals.put("state", "posted");
        vals.put("name", "SAL-OVERDUE-" + dueDate);
        vals.put("is_down_payment", false);
        vals.put("amount_total", residual);
        vals.put("amount_residual", residual);
        return env.create("account.move", vals);
    }

    private static double num(Object raw) {
        return ((Number) raw).doubleValue();
    }

    @Test("Given a company with credit control policies for the company and for a customer; when I evaluate credit control on a confirmed sales order of 100 for that customer; then the customer policy is selected with its credit limit and prepayment percent")
    public void policyResolutionPrefersCustomerPolicy() throws Exception {
        int fallback = policy("Company Default", null, 500.0d, 10.0d, "either", "block");
        int specific = policy("Acme Terms", partner, 200.0d, 40.0d, "either", "block");
        int order = order(100.0d, true);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(decision.get("policy_id"), specific);
        eq(num(decision.get("credit_limit")), 200.0d);
        eq(num(decision.get("order_total")), 100.0d);
        eq(num(decision.get("open_ar")), 0.0d);
        eq(num(decision.get("open_orders")), 100.0d);
        eq(num(decision.get("credit_balance")), 100.0d);
        eq(num(decision.get("available_credit")), 200.0d);
        eq(num(decision.get("required_amount")), 40.0d);
        eq(num(decision.get("shortfall")), 40.0d);
        eq(decision.get("allowed"), false);
        isTrue(fallback > 0, "company fallback policy exists");
    }

    @Test("Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 200; when I create a 40 percent down payment invoice on the confirmed 100 sales order and create the final invoice; then the down payment invoice posts for 40 with is_down_payment true")
    public void downPaymentInvoiceSatisfiesRatio() throws Exception {
        policy("Acme 40%", partner, 200.0d, 40.0d, "either", "block");
        int order = order(100.0d, true);
        Map<String, Object> down = downPayment(order, 40.0d);
        int downInvoice = ((Number) down.get("invoice_id")).intValue();
        eq(env.read("account.move", downInvoice, "state"), "posted");
        eq(env.read("account.move", downInvoice, "is_down_payment"), true);
        eq(num(env.read("account.move", downInvoice, "amount_total")), 40.0d);
        Map<String, Object> created = createInvoice(order);
        int invoice = ((Number) created.get("invoice_id")).intValue();
        eq(num(env.read("account.move", invoice, "amount_total")), 60.0d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_shortfall")), 0.0d);
    }

    @Test("Given an active credit policy with a 30 percent prepayment ratio and a confirmed 100 sales order; when I register a 30 customer prepayment and create the final invoice; then the customer prepayment posts with is_prepayment true")
    public void customerPrepaymentSatisfiesRatio() throws Exception {
        policy("Acme 30%", partner, 200.0d, 30.0d, "either", "block");
        int order = order(100.0d, true);
        int payment = ((Number) prepayment(order, 30.0d).get("payment_id")).intValue();
        eq(env.read("account.payment", payment, "is_prepayment"), true);
        eq(env.read("account.payment", payment, "source_model"), "sale.order");
        eq(((Number) env.read("account.payment", payment, "source_id")).intValue(), order);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_required_amount")), 30.0d);
        eq(num(env.read("sale.order", order, "credit_secured_amount")), 30.0d);
    }

    @Test("Given an active credit policy with a 50 percent prepayment ratio on a confirmed 100 sales order; when I create a 20 down payment invoice and register a 30 customer prepayment; then the credit decision reports a secured amount of 50 and no shortfall")
    public void instrumentsCombineTowardRatio() throws Exception {
        policy("Acme 50%", partner, 200.0d, 50.0d, "either", "block");
        int order = order(100.0d, true);
        downPayment(order, 20.0d);
        prepayment(order, 30.0d);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("required_amount")), 50.0d);
        eq(num(decision.get("secured_amount")), 50.0d);
        eq(num(decision.get("shortfall")), 0.0d);
        eq(decision.get("allowed"), true);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy with a 40 percent prepayment ratio on a confirmed 100 sales order; when I create a 10 down payment invoice and attempt to create or post the final invoice; then both attempts fail with a credit control error naming the required amount")
    public void shortfallBlocksInvoicingAndPosting() throws Exception {
        policy("Acme 40%", partner, 200.0d, 40.0d, "either", "block");
        int order = order(100.0d, true);
        int downInvoice = ((Number) downPayment(order, 10.0d).get("invoice_id")).intValue();
        Map<String, Object> before = CreditControlService.evaluate(env, order);
        throwsOf(IllegalArgumentException.class, () -> createInvoice(order));
        throwsOf(IllegalArgumentException.class, () ->
                env.invoke("sale.order", List.of(order), "action_post_invoice"));
        eq(env.searchRead("account.move", List.of(List.of("source_model", "=", "sale.order"),
                List.of("source_id", "=", order)), List.of("id")).size(), 1);
        eq(env.read("account.move", downInvoice, "state"), "posted");
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(CreditControlService.evaluate(env, order), before);
    }

    @Test("Given an active credit policy with warn enforcement and a 40 percent prepayment ratio; when I create the invoice for a confirmed 100 sales order without any prepayment; then the invoice is created with credit state warn and a shortfall of 40")
    public void warnEnforcementAllowsInvoicing() throws Exception {
        policy("Acme Warn", partner, 200.0d, 40.0d, "either", "warn");
        int order = order(100.0d, true);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "warn");
        eq(num(env.read("sale.order", order, "credit_required_amount")), 40.0d);
        eq(num(env.read("sale.order", order, "credit_shortfall")), 40.0d);
    }

    @Test("Given a company with no credit control policy and a confirmed sales order; when I create and post the final invoice; then the invoice posts normally with credit state pass and zero required prepayment")
    public void noPolicyLeavesStandardInvoicingUnchanged() throws Exception {
        int order = order(100.0d, true);
        @SuppressWarnings("unchecked")
        Map<String, Object> created = createInvoice(order);
        int invoice = ((Number) created.get("invoice_id")).intValue();
        env.invoke("sale.order", List.of(order), "action_post_invoice");
        eq(env.read("account.move", invoice, "state"), "posted");
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_required_amount")), 0.0d);
        eq(env.read("sale.order", order, "credit_policy_id"), null);
    }

    @Test("Given an active credit policy with customer_prepayment mode and a 40 percent ratio; when I create a 40 down payment invoice and attempt to create the final invoice; then the down payment invoice does not count toward the secured amount")
    public void prepaymentModeRestrictsInstrument() throws Exception {
        policy("Cash Only", partner, 200.0d, 40.0d, "customer_prepayment", "block");
        int order = order(100.0d, true);
        downPayment(order, 40.0d);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("secured_amount")), 0.0d);
        eq(num(decision.get("shortfall")), 40.0d);
        throwsOf(IllegalArgumentException.class, () -> createInvoice(order));
    }

    @Test("Given an active credit policy with a 25 percent ratio and a customer with posted, draft and cancelled invoices; when I evaluate credit control on a new confirmed sales order; then only posted out_invoice residuals including down payment invoices reduce available credit")
    public void openReceivablesUsePostedInvoicesOnly() throws Exception {
        policy("Acme 25%", partner, 300.0d, 25.0d, "either", "block");
        int earlier = order(50.0d, true);
        downPayment(earlier, 12.5d);
        Map<String, Object> earlierInvoice = createInvoice(earlier);
        env.invoke("sale.order", List.of(earlier), "action_post_invoice");
        int posted = ((Number) earlierInvoice.get("invoice_id")).intValue();
        int draft = env.create("account.move", Map.of("move_type", "out_invoice",
                "journal_id", saleJournal, "company_id", company, "currency_id", usd,
                "partner_id", partner, "date", "2026-03-02", "state", "draft",
                "amount_total", 999.0d, "amount_residual", 999.0d));
        int cancelled = env.create("account.move", Map.of("move_type", "out_invoice",
                "journal_id", saleJournal, "company_id", company, "currency_id", usd,
                "partner_id", partner, "date", "2026-03-02", "state", "cancel",
                "name", "SAL-CANCEL", "amount_total", 888.0d, "amount_residual", 888.0d));
        int current = order(100.0d, true);
        Map<String, Object> decision = CreditControlService.evaluate(env, current);
        eq(num(decision.get("open_ar")), 50.0d);
        eq(num(decision.get("available_credit")), 250.0d);
        eq(num(decision.get("required_amount")), 25.0d);
        isTrue(posted > 0 && draft > 0 && cancelled > 0, "fixture moves exist");
    }

    @Test("Given an active credit policy in USD and a confirmed sales order in EUR; when I evaluate credit control and register a prepayment in EUR; then the order total, required prepayment and secured amount are converted to USD with exact decimal arithmetic")
    public void crossCurrencyConvertsToCompanyCurrency() throws Exception {
        int eur = env.create("res.currency", Map.of("name", "EUR", "symbol", "€",
                "decimal_places", 2, "rounding", 0.01));
        env.create("res.currency.rate", Map.of("currency_id", eur, "company_rate", 2.0d,
                "name", "2026-03-01", "company_id", company));
        policy("Acme Export", partner, 200.0d, 40.0d, "either", "block");
        int order = env.create("sale.order", Map.of("name", "SO-CC-EUR", "partner_id", partner,
                "company_id", company, "currency_id", eur, "date", "2026-03-01"));
        env.create("sale.order.line", Map.of("order_id", order, "name", "Consulting",
                "account_code", "4000", "quantity", 1.0d, "price_unit", 50.0d));
        env.invoke("sale.order", List.of(order), "action_confirm");
        Map<String, Object> before = CreditControlService.evaluate(env, order);
        eq(num(before.get("order_total")), 100.0d);
        eq(num(before.get("required_amount")), 40.0d);
        eq(num(before.get("shortfall")), 40.0d);
        prepayment(order, 20.0d);
        Map<String, Object> after = CreditControlService.evaluate(env, order);
        eq(num(after.get("secured_amount")), 40.0d);
        eq(num(after.get("shortfall")), 0.0d);
        eq(after.get("allowed"), true);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy with a 100 credit limit and 10 percent prepayment ratio and an earlier open order of 80; when I evaluate a 60 confirmed order and register a prepayment covering the credit balance gap; then the credit balance is minus 40 and the required prepayment is the gap of 40")
    public void creditBalanceGapControlsRequiredPrepayment() throws Exception {
        policy("Acme Balance", partner, 100.0d, 10.0d, "either", "block");
        order(80.0d, true);
        int order = order(60.0d, true);
        Map<String, Object> before = CreditControlService.evaluate(env, order);
        eq(num(before.get("open_orders")), 140.0d);
        eq(num(before.get("credit_balance")), -40.0d);
        eq(num(before.get("balance_gap")), 40.0d);
        eq(num(before.get("required_amount")), 40.0d);
        eq(num(before.get("shortfall")), 40.0d);
        eq(before.get("allowed"), false);
        throwsOf(IllegalArgumentException.class, () -> createInvoice(order));
        prepayment(order, 40.0d);
        Map<String, Object> after = CreditControlService.evaluate(env, order);
        eq(num(after.get("projected_balance")), 0.0d);
        eq(num(after.get("shortfall")), 0.0d);
        eq(after.get("allowed"), true);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_balance")), -40.0d);
        eq(num(env.read("sale.order", order, "credit_projected_balance")), 0.0d);
    }

    @Test("Given an active credit policy with a 100 credit limit and 10 percent ratio and a partially fulfilled earlier order; when I evaluate a new fully fulfilled 50 sales order and register the 5 ratio prepayment; then only the undelivered quantity of the earlier order counts as open orders")
    public void partialFulfillmentReducesOpenOrders() throws Exception {
        policy("Acme Partial", partner, 100.0d, 10.0d, "either", "block");
        int earlier = order(100.0d, true);
        int earlierLine = ((Number) env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", earlier)), List.of("id"))
                .get(0).get("id")).intValue();
        env.write("sale.order.line", List.of(earlierLine),
                Map.of("quantity", 10.0d, "price_unit", 10.0d, "qty_delivered", 6.0d));
        int order = order(50.0d, true);
        for (Map<String, Object> line : env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", order)), List.of("id"))) {
            env.write("sale.order.line", List.of(((Number) line.get("id")).intValue()),
                    Map.of("qty_delivered", 1.0d));
        }
        Map<String, Object> before = CreditControlService.evaluate(env, order);
        eq(num(before.get("open_orders")), 40.0d);
        eq(num(before.get("credit_balance")), 60.0d);
        eq(num(before.get("required_amount")), 5.0d);
        prepayment(order, 5.0d);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_open_orders")), 40.0d);
        throwsOf(IllegalArgumentException.class, () -> env.write("sale.order.line",
                env.searchRead("sale.order.line",
                        List.of(List.of("order_id", "=", earlier)), List.of("id"))
                        .stream().map(l -> ((Number) l.get("id")).intValue()).toList(),
                Map.of("qty_delivered", 11.0d)));
    }

    @Test("Given an active credit policy with a 100 credit limit and 10 percent ratio and an earlier order with continuing and cancelled lines; when I evaluate a new 40 sales order and attempt to deliver more than ordered on a line; then only the continuing line of the earlier order counts as open orders")
    public void cancelledFulfillmentLinesExcludedFromOpenOrders() throws Exception {
        policy("Acme Cancelled Lines", partner, 100.0d, 10.0d, "either", "block");
        int earlier = order(50.0d, true);
        int line = ((Number) env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", earlier)), List.of("id")).get(0).get("id")).intValue();
        env.write("sale.order.line", List.of(line), Map.of("quantity", 5.0d, "price_unit", 10.0d));
        int cancelledLine = env.create("sale.order.line", Map.of("order_id", earlier,
                "name", "Not Continuing", "account_code", "4000", "quantity", 5.0d,
                "price_unit", 10.0d, "will_fulfill", false));
        int order = order(40.0d, true);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("open_orders")), 90.0d);
        eq(num(decision.get("credit_balance")), 10.0d);
        eq(num(decision.get("required_amount")), 4.0d);
        throwsOf(IllegalArgumentException.class, () -> env.write("sale.order.line",
                List.of(line), Map.of("qty_delivered", 6.0d)));
        isTrue(cancelledLine > 0, "cancelled fulfillment line exists");
    }

    @Test("Given an active credit policy with a 120 credit limit and 20 percent prepayment ratio; when I register a 20 customer prepayment on a 100 confirmed order and create the final invoice; then the order records an open orders amount of 100, a credit balance of 20 and a projected balance of 40")
    public void expectedBalanceDiagnosticsAreRecorded() throws Exception {
        policy("Acme Expected", partner, 120.0d, 20.0d, "either", "block");
        int order = order(100.0d, true);
        prepayment(order, 20.0d);
        createInvoice(order);
        eq(num(env.read("sale.order", order, "credit_open_orders")), 100.0d);
        eq(num(env.read("sale.order", order, "credit_balance")), 20.0d);
        eq(num(env.read("sale.order", order, "credit_projected_balance")), 40.0d);
        eq(num(env.read("sale.order", order, "credit_required_amount")), 20.0d);
        eq(num(env.read("sale.order", order, "credit_shortfall")), 0.0d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy with a 40 percent prepayment ratio and a credit limit of 200; when I secure 10 on a confirmed 100 order and try to deliver before paying the remaining deposit; then delivery fails with a credit control error and no quantity is delivered or diagnosed")
    public void deliveryBeforePrepaymentIsBlocked() throws Exception {
        policy("Acme Delivery", partner, 200.0d, 40.0d, "either", "block");
        int order = order(100.0d, true);
        int line = firstLine(order);
        downPayment(order, 10.0d);
        throwsOf(IllegalArgumentException.class, () -> deliver(order));
        eq(num(env.read("sale.order.line", line, "qty_delivered")), 0.0d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        prepayment(order, 30.0d);
        deliver(order, Map.of("lines", List.of(Map.of("line_id", line, "qty_delivered", 0.5d))));
        eq(num(env.read("sale.order.line", line, "qty_delivered")), 0.5d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(num(env.read("sale.order", order, "credit_open_orders")), 100.0d);
        eq(num(CreditControlService.evaluate(env, order).get("open_orders")), 50.0d);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy with a 100 credit limit and 10 percent ratio and an earlier open order of 80; when I try to deliver a 60 confirmed order and then register a 40 prepayment; then delivery fails until the credit balance gap is covered")
    public void deliveryRequiresCreditBalanceGap() throws Exception {
        policy("Acme Balance Delivery", partner, 100.0d, 10.0d, "either", "block");
        order(80.0d, true);
        int order = order(60.0d, true);
        Map<String, Object> before = CreditControlService.evaluate(env, order);
        eq(num(before.get("credit_balance")), -40.0d);
        throwsOf(IllegalArgumentException.class, () -> deliver(order));
        eq(env.read("sale.order", order, "credit_state"), "pass");
        prepayment(order, 40.0d);
        deliver(order);
        eq(num(env.read("sale.order.line", firstLine(order), "qty_delivered")), 1.0d);
        eq(num(env.read("sale.order", order, "credit_projected_balance")), 0.0d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy with block overdue action and a posted invoice due 10 days ago; when I evaluate and try to deliver and invoice a new confirmed 50 order; then the overdue amount is 30 and credit state is overdue_blocked")
    public void overdueBlocksDeliveryAndInvoicing() throws Exception {
        policy("Acme Overdue Block", partner, 500.0d, 0.0d, "either", "block", "block", 0);
        dueInvoice(java.time.LocalDate.now().minusDays(10).toString(), 30.0d);
        int order = order(50.0d, true);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("overdue_amount")), 30.0d);
        eq(decision.get("overdue_state"), "block");
        eq(decision.get("state"), "overdue_blocked");
        eq(decision.get("allowed"), false);
        throwsOf(IllegalArgumentException.class, () -> deliver(order));
        throwsOf(IllegalArgumentException.class, () -> createInvoice(order));
        eq(num(env.read("sale.order.line", firstLine(order), "qty_delivered")), 0.0d);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(env.read("sale.order", order, "credit_overdue_state"), "none");
    }

    @Test("Given an active credit policy with allow overdue action and a posted invoice due 10 days ago; when I deliver and invoice a new confirmed 50 order; then delivery and invoicing succeed with overdue state allow and overdue amount 30")
    public void overdueAllowPermitsDeliveryAndInvoicing() throws Exception {
        policy("Acme Overdue Allow", partner, 500.0d, 0.0d, "either", "block", "allow", 0);
        dueInvoice(java.time.LocalDate.now().minusDays(10).toString(), 30.0d);
        int order = order(50.0d, true);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("overdue_amount")), 30.0d);
        eq(decision.get("overdue_state"), "allow");
        eq(decision.get("allowed"), true);
        deliver(order);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "pass");
        eq(env.read("sale.order", order, "credit_overdue_state"), "allow");
        eq(num(env.read("sale.order", order, "credit_overdue_amount")), 30.0d);
    }

    @Test("Given an active credit policy with warn overdue action and a posted invoice due 10 days ago; when I deliver and invoice a new confirmed 50 order; then the order records a warning state with an overdue amount of 30 and overdue state warn")
    public void overdueWarnRecordsDiagnostics() throws Exception {
        policy("Acme Overdue Warn", partner, 500.0d, 0.0d, "either", "block", "warn", 0);
        dueInvoice(java.time.LocalDate.now().minusDays(10).toString(), 30.0d);
        int order = order(50.0d, true);
        eq(CreditControlService.evaluate(env, order).get("state"), "warn");
        deliver(order);
        createInvoice(order);
        eq(env.read("sale.order", order, "credit_state"), "warn");
        eq(env.read("sale.order", order, "credit_overdue_state"), "warn");
        eq(num(env.read("sale.order", order, "credit_overdue_amount")), 30.0d);
    }

    @Test("Given an active credit policy with block overdue action and posted invoices due 3 and 10 days ago; when I set overdue grace days to 5 and then to 15; then only 30 is overdue with grace 5 and blocking applies")
    public void overdueGraceDaysExcludeRecentInvoices() throws Exception {
        int p = policy("Acme Grace", partner, 500.0d, 0.0d, "either", "block", "block", 5);
        dueInvoice(java.time.LocalDate.now().minusDays(3).toString(), 20.0d);
        dueInvoice(java.time.LocalDate.now().minusDays(10).toString(), 30.0d);
        int order = order(50.0d, true);
        Map<String, Object> first = CreditControlService.evaluate(env, order);
        eq(num(first.get("overdue_amount")), 30.0d);
        eq(first.get("allowed"), false);
        throwsOf(IllegalArgumentException.class, () -> deliver(order));
        env.write("credit.control.policy", List.of(p), Map.of("overdue_grace_days", 15));
        Map<String, Object> second = CreditControlService.evaluate(env, order);
        eq(num(second.get("overdue_amount")), 0.0d);
        eq(second.get("overdue_state"), "none");
        eq(second.get("allowed"), true);
        deliver(order);
        eq(num(env.read("sale.order.line", firstLine(order), "qty_delivered")), 1.0d);
    }

    @Test("Given an active credit policy with a 40 percent prepayment ratio and a 200 credit limit; when I secure 40, deliver a confirmed 100 order and then a posted invoice becomes 10 days overdue; then delivery already succeeded but final invoice creation fails with overdue_blocked")
    public void invoicingGateRechecksOverdueAfterDelivery() throws Exception {
        policy("Acme Double Gate", partner, 200.0d, 40.0d, "either", "block", "block", 0);
        int order = order(100.0d, true);
        prepayment(order, 40.0d);
        deliver(order);
        eq(num(env.read("sale.order.line", firstLine(order), "qty_delivered")), 1.0d);
        dueInvoice(java.time.LocalDate.now().minusDays(10).toString(), 20.0d);
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(decision.get("state"), "overdue_blocked");
        throwsOf(IllegalArgumentException.class, () -> createInvoice(order));
        eq(env.read("sale.order", order, "credit_state"), "pass");
    }

    @Test("Given an active credit policy and a confirmed 100 order; when I write a non-finite quantity or unit price on its line; then the write is rejected and credit evaluation stays finite and allowed")
    public void hostileLineAmountsCannotCorruptCreditEvaluation() throws Exception {
        policy("Acme Hostile", partner, 200.0d, 0.0d, "either", "block");
        int order = order(100.0d, true);
        int line = firstLine(order);
        for (String field : List.of("quantity", "price_unit")) {
            for (double hostile : List.of(Double.NaN, Double.POSITIVE_INFINITY)) {
                throwsOf(IllegalArgumentException.class, () ->
                        env.write("sale.order.line", List.of(line), Map.of(field, hostile)));
            }
        }
        Map<String, Object> decision = CreditControlService.evaluate(env, order);
        eq(num(decision.get("order_total")), 100.0d);
        eq(num(decision.get("open_orders")), 100.0d);
        eq(decision.get("allowed"), true);
    }
}
