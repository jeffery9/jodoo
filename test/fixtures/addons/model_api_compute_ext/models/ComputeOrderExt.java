package jodoo.addons.model_api_compute_ext.models;

import jodoo.core.orm.Record;

public class ComputeOrderExt extends Record<ComputeOrderExt> {
    public static final String _inherit = "demo.order";
    public Double _compute_total() throws Exception {
        Object base = invokeSuper();
        if (!(base instanceof Number n))
            throw new IllegalStateException("base compute did not return a number");
        return n.doubleValue() + 10.0;
    }
}
