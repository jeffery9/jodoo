package jodoo.addons.model_api_compute_ext.models;

import jodoo.core.model.depends;
import jodoo.core.orm.Record;

public class ComputeDependsExt extends Record<ComputeDependsExt> {
    public static final String _inherit = "demo.depends";
    public static int extCalls;

    @depends({"qty"})
    public Double _compute_double_total() throws Exception {
        extCalls++;
        Object base = invokeSuper();
        return base instanceof Number n ? n.doubleValue() + 1.0 : 1.0;
    }
}
