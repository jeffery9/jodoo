package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Constraint;
import jodoo.core.orm.Record;

public class DemoOrderInnerExt extends Record<DemoOrderInnerExt> {
    public static final String _inherit = "demo.order";
    @Constraint("name")
    public void _check_name() throws Exception {
        String value = get(DemoOrder.name);
        if (value != null && value.startsWith("!"))
            throw new IllegalArgumentException("name must not start with !");
    }

    public String action_confirm() throws Exception {
        return "inner(" + invokeSuper() + ")";
    }
}
