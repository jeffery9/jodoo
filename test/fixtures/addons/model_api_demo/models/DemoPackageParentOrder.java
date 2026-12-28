package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;

public class DemoPackageParentOrder extends PackageParentComputeBase<DemoPackageParentOrder> {
    public static final String _name = "demo.package_parent_order";
    public static final Field<String> name = fields.Char().required();
    public static final Field<Double> package_parent_total =
            fields.Float().computeMethod("_compute_package_parent", "name");
}
