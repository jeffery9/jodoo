package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class DemoOrderLine extends Record<DemoOrderLine> {
    public static final String _name = "demo.order.line";
    public static final Field<String> name = fields.Char();
    public static final Field<Integer> order_id = fields.Many2one(DemoOrder.class);
    public static final Field<Integer> qty = fields.Integer().defaultValue(3);
}
