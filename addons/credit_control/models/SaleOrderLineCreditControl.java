package jodoo.addons.credit_control.models;

import jodoo.core.model.Constraint;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Line-level fulfillment facts used to compute open order exposure (CC-014). */
public class SaleOrderLineCreditControl extends Record<SaleOrderLineCreditControl> {
    public static final String _inherit = "sale.order.line";

    public static final Field<Double> qty_delivered = fields.Float()
            .label("Delivered Quantity").defaultValue(0.0d);
    public static final Field<Boolean> will_fulfill = fields.Boolean()
            .label("Will Fulfill").defaultValue(true);

    @Constraint({"quantity", "qty_delivered", "will_fulfill"})
    public void _check_fulfillment() {
        double delivered = get(qty_delivered) == null ? 0.0d : get(qty_delivered);
        if (!Double.isFinite(delivered) || delivered < 0)
            throw new IllegalArgumentException("delivered quantity must be finite and non-negative");
        Object ordered = env().read("sale.order.line", id(), "quantity");
        double orderedQty = ordered instanceof Number n ? n.doubleValue() : Double.NaN;
        if (!Double.isFinite(orderedQty) || orderedQty <= 0)
            throw new IllegalArgumentException("ordered quantity must be finite and positive");
        if (delivered > orderedQty)
            throw new IllegalArgumentException("delivered quantity cannot exceed ordered quantity");
    }
}
