package jodoo.addons.sale.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Minimal sales order line carrying untaxed values and analytic distribution. */
public class SaleOrderLine extends Record<SaleOrderLine> {
    public static final String _name = "sale.order.line";
    public static final String _rec_name = "name";

    public static final Field<Integer> order_id = fields.Many2one(SaleOrder.class)
            .label("Order").required();
    public static final Field<Integer> sequence = fields.Integer().label("Sequence").defaultValue(10);
    public static final Field<String> name = fields.Char().label("Description").required();
    public static final Field<Integer> account_id = fields.Integer().label("Income Account ID");
    public static final Field<String> account_code = fields.Char().label("Income Account Code");
    public static final Field<Double> quantity = fields.Float().label("Quantity")
            .defaultValue(1.0d);
    public static final Field<Double> price_unit = fields.Float().label("Unit Price")
            .defaultValue(0.0d);
    public static final Field<Integer> tax_id = fields.Integer().label("Tax ID");
    public static final Field<String> analytic_distribution = fields.Text()
            .label("Analytic Distribution");
    public static final Field<Double> amount = fields.Float().label("Amount").defaultValue(0.0d);

    @Constraint({"order_id", "name", "quantity", "price_unit"})
    public void _check_line() {
        Integer order = get(order_id);
        if (order == null || order <= 0)
            throw new IllegalArgumentException("sale order is required");
        if (get(name) == null || get(name).trim().isEmpty())
            throw new IllegalArgumentException("line description is required");
        Double qty = get(quantity);
        if (qty == null || !Double.isFinite(qty) || qty <= 0)
            throw new IllegalArgumentException("quantity must be finite and positive");
        Double price = get(price_unit);
        if (price == null || !Double.isFinite(price) || price < 0)
            throw new IllegalArgumentException("price_unit must be finite and non-negative");
    }
}
