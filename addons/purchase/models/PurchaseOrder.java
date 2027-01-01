package jodoo.addons.purchase.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

import java.util.List;
import java.util.Map;

/** Minimal purchase order document (P2P-001); accounting integration lives in {@code purchase_account}. */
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

    private boolean setState(String value) throws Exception {
        write(Map.of("state", value));
        return true;
    }
}
