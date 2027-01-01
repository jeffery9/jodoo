package jodoo.addons.sale_account.models;

import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;
import jodoo.addons.account.models.AccountInvoiceService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.addons.account.models.AccountBridgeSupport;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * O2C bridge addon: adds {@code action_create_invoice} and
 * {@code action_post_invoice} to {@code sale.order} through
 * Odoo-style in-place method extension without making {@code account}
 * depend on {@code sale} (ACC-SPEC-001 §13.1).
 */
public final class SaleAccountBridge implements AddonCode {
    @Override
    public String addon() { return "sale_account"; }

    @Override
    public List<AddonCode.MethodSpec> methods() {
        return List.of(
                new AddonCode.MethodSpec("sale.order", "action_create_invoice",
                        (call, args) -> createInvoice(Env.of(call.env), call.ids)),
                new AddonCode.MethodSpec("sale.order", "action_post_invoice",
                        (call, args) -> postInvoice(Env.of(call.env), call.ids)));
    }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("sale_account", "/sale_account/order/<int:id>/create_invoice",
                        List.of("POST"), "user", "json", null, (env, req) -> {
                            int id = ((Number) req.path().get("id")).intValue();
                            return createInvoice(env, List.of(id));
                        }),
                AddonController.code("sale_account", "/sale_account/order/<int:id>/post_invoice",
                        List.of("POST"), "user", "json", null, (env, req) -> {
                            int id = ((Number) req.path().get("id")).intValue();
                            return postInvoice(env, List.of(id));
                        }));
    }

    /** Creates one draft customer invoice per confirmed sales order. */
    public static Map<String, Object> createInvoice(Env env, List<Integer> orderIds)
            throws Exception {
        List<Integer> invoices = new ArrayList<>();
        for (int orderId : orderIds) {
            Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                    List.of("name", "partner_id", "company_id", "currency_id", "date",
                            "state", "invoice_id", "analytic_distribution", "client_order_ref"));
            if (order.isEmpty()) throw new IllegalArgumentException("unknown sale.order #" + orderId);
            if (!"confirmed".equals(order.get("state")))
                throw new IllegalArgumentException("sales order must be confirmed before invoicing");
            Integer existing = AccountBridgeSupport.asId(order.get("invoice_id"));
            if (existing != null && existing > 0)
                throw new IllegalArgumentException("sales order already has invoice #" + existing);
            int company = AccountBridgeSupport.companyOf(env, AccountBridgeSupport.asId(order.get("company_id")));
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
            int invoiceId = AccountInvoiceService.createFromOrder(env, "sale.order", orderId,
                    vals, lines);
            env.write("sale.order", List.of(orderId), Map.of(
                    "invoice_id", invoiceId, "invoice_state", "draft"));
            invoices.add(invoiceId);
        }
        return bridgeResult(invoices);
    }

    /** Posts the invoice linked to each sales order. */
    public static Map<String, Object> postInvoice(Env env, List<Integer> orderIds) throws Exception {
        List<Integer> posted = new ArrayList<>();
        for (int orderId : orderIds) {
            Map<String, Object> order = AccountBridgeSupport.row(env, "sale.order", orderId,
                    List.of("invoice_id"));
            Integer invoiceId = AccountBridgeSupport.asId(order.get("invoice_id"));
            if (invoiceId == null || invoiceId <= 0)
                throw new IllegalArgumentException("sales order #" + orderId + " has no invoice");
            AccountPostingService.post(env, List.of(invoiceId));
            env.write("sale.order", List.of(orderId), Map.of("invoice_state", "posted"));
            posted.add(invoiceId);
        }
        return bridgeResult(posted);
    }

    private static Map<String, Object> bridgeResult(List<Integer> ids) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("invoice_ids", ids);
        out.put("invoice_id", ids.isEmpty() ? null : ids.get(0));
        return out;
    }
}
