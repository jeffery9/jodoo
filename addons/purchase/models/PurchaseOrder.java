package jodoo.addons.purchase.models;

import jodoo.addons.account.models.AccountBridgeSupport;
import jodoo.addons.account.models.AccountInvoiceService;
import jodoo.addons.account.models.AccountModels;
import jodoo.addons.account.models.AccountPaymentService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.core.expr.DecimalMath;
import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Purchase order document (P2P-001); billing uses the {@code account} addon directly. */
public class PurchaseOrder extends Record<PurchaseOrder> {
    public static final String _name = "purchase.order";
    public static final String _rec_name = "name";

    public static final List<String> STATES = List.of("draft", "confirmed", "done", "cancel");
    public static final List<String> INVOICE_STATES = List.of("none", "draft", "posted", "paid");

    public static final Field<String> name = fields.Char().label("Order Number").required();
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Vendor").required();
    public static final Field<Integer> company_id = fields.Many2one("res.company").label("Company");
    public static final Field<Integer> currency_id = fields.Many2one("res.currency")
            .label("Currency");
    public static final Field<String> date = fields.Date().label("Order Date").required();
    public static final Field<String> state = fields.Selection(STATES.toArray(String[]::new))
            .label("Status").defaultValue("draft");
    public static final Field<Double> amount_untaxed = fields.Float().label("Untaxed")
            .defaultValue(0.0d);
    public static final Field<Double> amount_tax = fields.Float().label("Tax").defaultValue(0.0d);
    public static final Field<Double> amount_total = fields.Float().label("Total")
            .defaultValue(0.0d);
    public static final Field<Integer> invoice_id = fields.Integer().label("Vendor Bill ID");
    public static final Field<String> invoice_state = fields.Selection(
                    INVOICE_STATES.toArray(String[]::new))
            .label("Bill Status").defaultValue("none");
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");
    public static final Field<String> vendor_ref = fields.Char().label("Vendor Reference");
    public static final Field<String> note = fields.Text().label("Note");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"name", "date", "state"})
    public void _check_order() {
        if (get(name) == null || get(name).trim().isEmpty())
            throw new IllegalArgumentException("purchase order name is required");
        if (get(date) == null || get(date).trim().isEmpty())
            throw new IllegalArgumentException("purchase order date is required");
        if (!STATES.contains(get(state)))
            throw new IllegalArgumentException("invalid purchase order state: " + get(state));
    }

    public boolean action_confirm() throws Exception {
        if (!"draft".equals(env().read("purchase.order", id(), "state")))
            throw new IllegalArgumentException("only draft purchase orders can be confirmed");
        return setState("confirmed");
    }

    public boolean action_done() throws Exception {
        return setState("done");
    }

    public boolean action_cancel() throws Exception {
        return setState("cancel");
    }

    /** Creates one draft vendor bill from this confirmed purchase order. */
    public Map<String, Object> action_create_bill() throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "purchase.order", orderId,
                List.of("name", "partner_id", "company_id", "currency_id", "date",
                        "state", "invoice_id", "analytic_distribution", "vendor_ref"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown purchase.order #" + orderId);
        if (!"confirmed".equals(order.get("state")))
            throw new IllegalArgumentException("purchase order must be confirmed before billing");
        Integer existing = AccountBridgeSupport.asId(order.get("invoice_id"));
        if (existing != null && existing > 0)
            throw new IllegalArgumentException("purchase order already has bill #" + existing);
        int company = AccountBridgeSupport.companyOf(env,
                AccountBridgeSupport.asId(order.get("company_id")));
        Map<String, Object> journal = AccountBridgeSupport.findJournal(env, "purchase", company);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("move_type", "in_invoice");
        vals.put("journal_id", journal.get("id"));
        vals.put("company_id", company);
        vals.put("currency_id", order.get("currency_id"));
        vals.put("partner_id", order.get("partner_id"));
        vals.put("date", order.get("date"));
        vals.put("ref", AccountBridgeSupport.asText(order.get("vendor_ref")));
        vals.put("origin", order.get("name"));
        List<Map<String, Object>> lines = new ArrayList<>();
        List<Map<String, Object>> orderLines = env.searchRead("purchase.order.line",
                List.of(List.of("order_id", "=", orderId)),
                List.of("name", "account_id", "account_code", "quantity", "price_unit",
                        "tax_id", "analytic_distribution"));
        for (Map<String, Object> ol : orderLines) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("name", ol.get("name"));
            Integer account = AccountBridgeSupport.asId(ol.get("account_id"));
            if (account == null) {
                account = AccountBridgeSupport.findAccountByCode(env, company,
                        AccountBridgeSupport.asText(ol.get("account_code")));
            }
            line.put("account_id", account);
            line.put("quantity", ol.get("quantity"));
            line.put("price_unit", ol.get("price_unit"));
            Integer tax = AccountBridgeSupport.asId(ol.get("tax_id"));
            line.put("tax_ids", tax == null ? List.of() : List.of(tax));
            line.put("analytic_distribution", ol.get("analytic_distribution") != null
                    ? ol.get("analytic_distribution") : order.get("analytic_distribution"));
            lines.add(line);
        }
        int billId = AccountInvoiceService.createFromOrder(env, "purchase.order", orderId,
                vals, lines);
        env.write("purchase.order", List.of(orderId), Map.of(
                "invoice_id", billId, "invoice_state", "draft"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_ids", List.of(billId));
        out.put("invoice_id", billId);
        return out;
    }

    /** Posts the vendor bill linked to this purchase order. */
    public Map<String, Object> action_post_bill() throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "purchase.order", orderId,
                List.of("invoice_id"));
        Integer billId = AccountBridgeSupport.asId(order.get("invoice_id"));
        if (billId == null || billId <= 0)
            throw new IllegalArgumentException("purchase order #" + orderId + " has no bill");
        AccountPostingService.post(env, List.of(billId));
        env.write("purchase.order", List.of(orderId), Map.of("invoice_state", "posted"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_ids", List.of(billId));
        out.put("invoice_id", billId);
        return out;
    }

    /** Registers a supplier payment or prepayment from this confirmed purchase order. */
    public Map<String, Object> action_register_payment(Map<String, Object> vals)
            throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "purchase.order", orderId,
                List.of("partner_id", "company_id", "currency_id", "date", "state"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown purchase.order #" + orderId);
        if (!"confirmed".equals(order.get("state")) && !"done".equals(order.get("state")))
            throw new IllegalArgumentException("purchase order must be confirmed before registering a payment");
        Map<String, Object> options = vals == null ? Map.of() : vals;
        double amount = AccountModels.roundMoney(options.get("amount"));
        if (DecimalMath.compare(amount, 0.0d) <= 0)
            throw new IllegalArgumentException("payment amount must be positive");
        int company = AccountBridgeSupport.companyOf(env,
                AccountBridgeSupport.asId(order.get("company_id")));
        Map<String, Object> journal = AccountBridgeSupport.findJournal(env, "bank", company);
        Map<String, Object> paymentVals = new LinkedHashMap<>();
        paymentVals.put("payment_type", "outbound");
        paymentVals.put("partner_type", "supplier");
        paymentVals.put("partner_id", order.get("partner_id"));
        paymentVals.put("company_id", company);
        paymentVals.put("currency_id", order.get("currency_id"));
        paymentVals.put("journal_id", journal.get("id"));
        paymentVals.put("amount", amount);
        paymentVals.put("date", options.get("date") == null ? order.get("date") : options.get("date"));
        paymentVals.put("payment_reference", options.get("payment_reference"));
        paymentVals.put("is_prepayment", AccountModels.asBool(options.get("is_prepayment")));
        paymentVals.put("source_model", "purchase.order");
        paymentVals.put("source_id", orderId);
        int paymentId = AccountPaymentService.create(env, paymentVals);
        AccountPaymentService.post(env, List.of(paymentId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payment_id", paymentId);
        out.put("move_id", AccountBridgeSupport.asId(AccountBridgeSupport.row(env,
                "account.payment", paymentId, List.of("move_id")).get("move_id")));
        return out;
    }

    /** Reconciles open supplier payments and prepayments against this order's posted bills. */
    public Map<String, Object> action_reconcile_payments(Map<String, Object> options)
            throws Exception {
        return AccountBridgeSupport.reconcileOrderPayments(env(), "purchase.order", id(), options);
    }

    private boolean setState(String value) throws Exception {
        write(Map.of("state", value));
        return true;
    }
}
