package jodoo.addons.purchase_account.models;

import jodoo.addons.account.models.AccountBridgeSupport;
import jodoo.addons.account.models.AccountInvoiceService;
import jodoo.addons.account.models.AccountPostingService;
import jodoo.core.module.AddonCode;
import jodoo.core.module.AddonController;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * P2P bridge addon: adds {@code action_create_bill} and {@code action_post_bill}
 * to {@code purchase.order} through in-place method extension, keeping
 * {@code account} independent of {@code purchase} (ACC-SPEC-001 §13.1).
 */
public final class PurchaseAccountBridge implements AddonCode {
    @Override
    public String addon() { return "purchase_account"; }

    @Override
    public List<AddonCode.MethodSpec> methods() {
        return List.of(
                new AddonCode.MethodSpec("purchase.order", "action_create_bill",
                        (call, args) -> createBill(Env.of(call.env), call.ids)),
                new AddonCode.MethodSpec("purchase.order", "action_post_bill",
                        (call, args) -> postBill(Env.of(call.env), call.ids)));
    }

    @Override
    public List<AddonController> controllers() {
        return List.of(
                AddonController.code("purchase_account", "/purchase_account/order/<int:id>/create_bill",
                        List.of("POST"), "user", "json", null, (env, req) -> {
                            int id = ((Number) req.path().get("id")).intValue();
                            return createBill(env, List.of(id));
                        }),
                AddonController.code("purchase_account", "/purchase_account/order/<int:id>/post_bill",
                        List.of("POST"), "user", "json", null, (env, req) -> {
                            int id = ((Number) req.path().get("id")).intValue();
                            return postBill(env, List.of(id));
                        }));
    }

    /** Creates one draft vendor bill per confirmed purchase order. */
    public static Map<String, Object> createBill(Env env, List<Integer> orderIds) throws Exception {
        List<Integer> bills = new ArrayList<>();
        for (int orderId : orderIds) {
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
            bills.add(billId);
        }
        return bridgeResult(bills);
    }

    /** Posts the vendor bill linked to each purchase order. */
    public static Map<String, Object> postBill(Env env, List<Integer> orderIds) throws Exception {
        List<Integer> posted = new ArrayList<>();
        for (int orderId : orderIds) {
            Map<String, Object> order = AccountBridgeSupport.row(env, "purchase.order", orderId,
                    List.of("invoice_id"));
            Integer billId = AccountBridgeSupport.asId(order.get("invoice_id"));
            if (billId == null || billId <= 0)
                throw new IllegalArgumentException("purchase order #" + orderId + " has no bill");
            AccountPostingService.post(env, List.of(billId));
            env.write("purchase.order", List.of(orderId), Map.of("invoice_state", "posted"));
            posted.add(billId);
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
