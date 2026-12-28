package jodoo.addons.model_api_code_demo.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Record;

import java.util.List;

public final class CodeModels implements AddonCode {
    @Override public String addon() { return "model_api_code_demo"; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return List.of(CodeOrder.class, CodeOrderExt.class);
    }

    public static class CodeOrder extends Record<CodeOrder> {
    public static final String _name = "demo.code_order";
        public static final Field<String> name = fields.Char().required();

        public String action_ping() {
            return "pong";
        }
    }

    public static class CodeOrderExt extends Record<CodeOrderExt> {
    public static final String _inherit = "demo.code_order";
        public String action_ping() throws Exception {
            return "ext:" + invokeSuper();
        }
    }

    public static class HiddenCodeOrder extends Record<HiddenCodeOrder> {
    public static final String _name = "demo.code_hidden";
        public static final Field<String> name = fields.Char();
    }
}
