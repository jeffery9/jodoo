package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;

public class DemoParentOrder extends ParentComputeBase<DemoParentOrder> {
    public static final String _name = "demo.parent_order";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Double> parent_total =
            fields.Float().computeMethod("_compute_parent_total", "name");
}
