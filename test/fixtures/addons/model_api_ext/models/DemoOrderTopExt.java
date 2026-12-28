package jodoo.addons.model_api_ext.models;

import jodoo.core.orm.Record;

public class DemoOrderTopExt extends Record<DemoOrderTopExt> {
    public static final String _inherit = "demo.order";
    public String action_confirm() throws Exception {
        return "top[" + invokeSuper() + "]";
    }
}
