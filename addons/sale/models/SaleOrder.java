package jodoo.addons.sale.models;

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

/** Sales order document (O2C-001); invoicing uses the {@code account} addon directly. */
public class SaleOrder extends Record<SaleOrder> {
    public static final String _name = "sale.order";
    public static final String _rec_name = "name";

    public static final List<String> STATES = List.of("draft", "confirmed", "done", "cancel");
    public static final List<String> INVOICE_STATES = List.of("none", "draft", "posted", "paid");

    public static final Field<String> name = fields.Char().label("Order Number").required();
    public static final Field<Integer> partner_id = fields.Many2one("res.partner")
            .label("Customer").required();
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
    public static final Field<Integer> invoice_id = fields.Integer().label("Customer Invoice ID");
    public static final Field<String> invoice_state = fields.Selection(
                    INVOICE_STATES.toArray(String[]::new))
            .label("Invoice Status").defaultValue("none");
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");
    public static final Field<String> client_order_ref = fields.Char().label("Customer Reference");
    public static final Field<String> note = fields.Text().label("Note");
    public static final Field<Boolean> active = fields.Boolean().label("Active").defaultValue(true);

    @Constraint({"name", "date", "state"})
    public void _check_order() {
        if (get(name) == null || get(name).trim().isEmpty())
            throw new IllegalArgumentException("order name is required");
        if (get(date) == null || get(date).trim().isEmpty())
            throw new IllegalArgumentException("order date is required");
        if (!STATES.contains(get(state)))
            throw new IllegalArgumentException("invalid order state: " + get(state));
    }

    public boolean action_confirm() throws Exception {
        if (!"draft".equals(env().read("sale.order", id(), "state")))
            throw new IllegalArgumentException("only draft orders can be confirmed");
        return setState("confirmed");
    }

    public boolean action_done() throws Exception {
        return setState("done");
    }

    public boolean action_cancel() throws Exception {
        return setState("cancel");
    }

    /** Marks order lines delivered, either fully or by explicit per-line delivery quantities. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> action_deliver(Object... args) throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                List.of("name", "state"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
        if (!"confirmed".equals(order.get("state")) && !"done".equals(order.get("state")))
            throw new IllegalArgumentException("sales order must be confirmed before delivery");
        Map<String, Object> options = Map.of();
        if (args != null && args.length > 0 && args[0] instanceof Map<?, ?> raw)
            options = (Map<String, Object>) raw;
        List<Map<String, Object>> lines = env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", orderId)),
                List.of("id", "quantity", "qty_delivered", "will_fulfill"));
        Map<Integer, Map<String, Object>> updates = new LinkedHashMap<>();
        if (options.get("lines") instanceof List<?> requested) {
            for (Object item : requested) {
                if (!(item instanceof Map<?, ?> rawLine))
                    throw new IllegalArgumentException("delivery lines must be objects");
                Map<String, Object> spec = (Map<String, Object>) rawLine;
                Object lineIdRaw = spec.get("line_id");
                if (!(lineIdRaw instanceof Number))
                    throw new IllegalArgumentException("delivery line requires line_id");
                int lineId = ((Number) lineIdRaw).intValue();
                Map<String, Object> line = null;
                for (Map<String, Object> candidate : lines) {
                    if (((Number) candidate.get("id")).intValue() == lineId) {
                        line = candidate;
                        break;
                    }
                }
                if (line == null)
                    throw new IllegalArgumentException("delivery line #" + lineId
                            + " does not belong to sales order #" + orderId);
                Map<String, Object> patch = new LinkedHashMap<>();
                double current = AccountModels.asNum(line.get("qty_delivered"));
                double quantity = AccountModels.asNum(line.get("quantity"));
                if (spec.get("qty_delivered") != null) {
                    double delivered = AccountModels.num(spec.get("qty_delivered"), "delivered quantity");
                    if (!Double.isFinite(delivered) || delivered < current || delivered > quantity)
                        throw new IllegalArgumentException("delivered quantity out of range for line #" + lineId);
                    patch.put("qty_delivered", delivered);
                } else {
                    patch.put("qty_delivered", quantity);
                }
                if (spec.get("will_fulfill") != null)
                    patch.put("will_fulfill", AccountModels.asBool(spec.get("will_fulfill")));
                updates.put(lineId, patch);
            }
        } else {
            for (Map<String, Object> line : lines) {
                if (!AccountModels.asBool(line.get("will_fulfill"))) continue;
                int lineId = ((Number) line.get("id")).intValue();
                updates.put(lineId, Map.of("qty_delivered",
                        AccountModels.asNum(line.get("quantity"))));
            }
        }
        for (Map.Entry<Integer, Map<String, Object>> entry : updates.entrySet())
            env.write("sale.order.line", List.of(entry.getKey()), entry.getValue());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order_id", orderId);
        out.put("line_ids", List.copyOf(updates.keySet()));
        return out;
    }

    /** Creates one draft customer invoice from this confirmed sales order. */
    public Map<String, Object> action_create_invoice() throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                List.of("name", "partner_id", "company_id", "currency_id", "date",
                        "state", "invoice_id", "analytic_distribution", "client_order_ref"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
        if (!"confirmed".equals(order.get("state")))
            throw new IllegalArgumentException("sales order must be confirmed before invoicing");
        Integer existing = AccountBridgeSupport.asId(order.get("invoice_id"));
        if (existing != null && existing > 0)
            throw new IllegalArgumentException("sales order already has invoice #" + existing);
        int company = AccountBridgeSupport.companyOf(env,
                AccountBridgeSupport.asId(order.get("company_id")));
        Map<String, Object> journal = AccountBridgeSupport.findJournal(env, "sale", company);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("move_type", "out_invoice");
        vals.put("journal_id", journal.get("id"));
        vals.put("company_id", company);
        vals.put("currency_id", order.get("currency_id"));
        vals.put("partner_id", order.get("partner_id"));
        vals.put("date", order.get("date"));
        vals.put("ref", AccountBridgeSupport.asText(order.get("client_order_ref")));
        vals.put("origin", order.get("name"));
        List<Map<String, Object>> lines = new ArrayList<>();
        List<Map<String, Object>> orderLines = env.searchRead("sale.order.line",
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
        Map<String, Object> downPayment = AccountInvoiceService.downPaymentTotals(
                env, "sale.order", orderId);
        double downPaymentAmount = AccountModels.asNum(downPayment.get("amount"));
        if (DecimalMath.compare(downPaymentAmount, 0.0d) > 0) {
            Map<String, Object> deduction = new LinkedHashMap<>();
            deduction.put("name", "Down payment deduction");
            deduction.put("account_id", downPayment.get("account_id"));
            deduction.put("quantity", 1.0d);
            deduction.put("price_unit", DecimalMath.round(-downPaymentAmount, 2));
            deduction.put("tax_ids", List.of());
            lines.add(deduction);
        }
        int invoiceId = AccountInvoiceService.createFromOrder(env, "sale.order", orderId,
                vals, lines);
        env.write("sale.order", List.of(orderId), Map.of(
                "invoice_id", invoiceId, "invoice_state", "draft"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_ids", List.of(invoiceId));
        out.put("invoice_id", invoiceId);
        return out;
    }

    /** Posts the customer invoice linked to this sales order. */
    public Map<String, Object> action_post_invoice() throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                List.of("invoice_id"));
        Integer invoiceId = AccountBridgeSupport.asId(order.get("invoice_id"));
        if (invoiceId == null || invoiceId <= 0)
            throw new IllegalArgumentException("sales order #" + orderId + " has no invoice");
        AccountPostingService.post(env, List.of(invoiceId));
        env.write("sale.order", List.of(orderId), Map.of("invoice_state", "posted"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_ids", List.of(invoiceId));
        out.put("invoice_id", invoiceId);
        return out;
    }

    /** Creates and posts a customer down payment invoice for this confirmed sales order. */
    public Map<String, Object> action_create_down_payment_invoice(Map<String, Object> vals)
            throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                List.of("name", "partner_id", "company_id", "currency_id", "date", "state"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
        if (!"confirmed".equals(order.get("state")) && !"done".equals(order.get("state")))
            throw new IllegalArgumentException("sales order must be confirmed before creating a down payment");
        Map<String, Object> options = vals == null ? Map.of() : vals;
        double orderTotal = 0.0d;
        for (Map<String, Object> ol : env.searchRead("sale.order.line",
                List.of(List.of("order_id", "=", orderId)),
                List.of("quantity", "price_unit"))) {
            orderTotal = DecimalMath.add(orderTotal, DecimalMath.multiply(
                    AccountModels.asNum(ol.get("quantity")),
                    AccountModels.asNum(ol.get("price_unit"))));
        }
        orderTotal = AccountModels.roundMoney(orderTotal);
        double amount;
        if (options.get("amount") != null) {
            amount = AccountModels.roundMoney(options.get("amount"));
        } else if (options.get("percent") != null) {
            double percent = AccountModels.num(options.get("percent"), "down payment percent");
            amount = AccountModels.roundMoney(DecimalMath.multiply(
                    orderTotal, DecimalMath.divide(percent, 100.0d)));
        } else {
            throw new IllegalArgumentException("down payment requires amount or percent");
        }
        if (DecimalMath.compare(amount, 0.0d) <= 0 || DecimalMath.compare(amount, orderTotal) > 0)
            throw new IllegalArgumentException("down payment amount exceeds the order total");
        int company = AccountBridgeSupport.companyOf(env,
                AccountBridgeSupport.asId(order.get("company_id")));
        Map<String, Object> journal = AccountBridgeSupport.findJournal(env, "sale", company);
        Map<String, Object> invoiceVals = new LinkedHashMap<>();
        invoiceVals.put("journal_id", journal.get("id"));
        invoiceVals.put("company_id", company);
        invoiceVals.put("currency_id", order.get("currency_id"));
        invoiceVals.put("partner_id", order.get("partner_id"));
        invoiceVals.put("date", options.get("date") == null ? order.get("date") : options.get("date"));
        invoiceVals.put("ref", options.get("ref") == null
                ? "Down payment " + AccountBridgeSupport.asText(order.get("name"))
                : options.get("ref"));
        invoiceVals.put("origin", order.get("name"));
        int invoiceId = AccountInvoiceService.createDownPayment(
                env, "sale.order", orderId, invoiceVals, amount);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_id", invoiceId);
        out.put("amount", amount);
        return out;
    }

    /** Registers a customer prepayment from this confirmed sales order. */
    public Map<String, Object> action_register_prepayment(Map<String, Object> vals)
            throws Exception {
        Env env = env();
        int orderId = id();
        Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                List.of("partner_id", "company_id", "currency_id", "date", "state"));
        if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
        if (!"confirmed".equals(order.get("state")) && !"done".equals(order.get("state")))
            throw new IllegalArgumentException("sales order must be confirmed before registering a prepayment");
        Map<String, Object> options = vals == null ? Map.of() : vals;
        double amount = AccountModels.roundMoney(options.get("amount"));
        if (DecimalMath.compare(amount, 0.0d) <= 0)
            throw new IllegalArgumentException("prepayment amount must be positive");
        int company = AccountBridgeSupport.companyOf(env,
                AccountBridgeSupport.asId(order.get("company_id")));
        Map<String, Object> journal = AccountBridgeSupport.findJournal(env, "bank", company);
        Map<String, Object> paymentVals = new LinkedHashMap<>();
        paymentVals.put("payment_type", "inbound");
        paymentVals.put("partner_type", "customer");
        paymentVals.put("partner_id", order.get("partner_id"));
        paymentVals.put("company_id", company);
        paymentVals.put("currency_id", order.get("currency_id"));
        paymentVals.put("journal_id", journal.get("id"));
        paymentVals.put("amount", amount);
        paymentVals.put("date", options.get("date") == null ? order.get("date") : options.get("date"));
        paymentVals.put("payment_reference", options.get("payment_reference"));
        paymentVals.put("is_prepayment", true);
        paymentVals.put("source_model", "sale.order");
        paymentVals.put("source_id", orderId);
        int paymentId = AccountPaymentService.create(env, paymentVals);
        AccountPaymentService.post(env, List.of(paymentId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("payment_id", paymentId);
        out.put("move_id", AccountBridgeSupport.asId(AccountBridgeSupport.row(env,
                "account.payment", paymentId, List.of("move_id")).get("move_id")));
        return out;
    }

    /** Reconciles open customer prepayments against this order's posted invoices. */
    public Map<String, Object> action_reconcile_payments(Map<String, Object> options)
            throws Exception {
        return AccountBridgeSupport.reconcileOrderPayments(env(), "sale.order", id(), options);
    }

    private boolean setState(String value) throws Exception {
        write(Map.of("state", value));
        return true;
    }
}
