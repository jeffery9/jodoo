package jodoo.addons.model_api_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;

public class DemoOrderExt extends DemoOrder {
    public static final String _inherit = "demo.order";
    public static final Field<String> extra_note = fields.Char();

    @Override
    public String action_confirm() throws Exception {
        return "ext+" + invokeSuper();
    }

    public String direct_base_call() throws Exception {
        return super.action_confirm();
    }

    public Integer read_qty_plus_one() throws Exception {
        Integer current = get(qty);
        return current == null ? 0 : current + 1;
    }
}
