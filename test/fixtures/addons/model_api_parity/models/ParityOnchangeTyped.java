package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.Onchange;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityOnchangeTyped extends Record<ParityOnchangeTyped> {
    public static final String _name = "parity.onchange_typed";
    public static final Field<String> name = fields.Char();
    public static final Field<String> title = fields.Char();
    public static final Field<String> note = fields.Char();
    public static final Field<String> flag = fields.Char();
    public static final Field<String> secret = fields.Char().groups("base.group_system");
    public static final Field<String> stamp =
            fields.Char().computeMethod("_compute_stamp", "name");

    public static int calls;

    @Onchange({"name"})
    public void _onchange_a() throws Exception {
        calls++;
        set(title, "A:" + get(name));
    }

    @Onchange({"name"})
    public void _onchange_b() throws Exception {
        calls++;
        set(note, "B:" + get(title));
    }

    @Onchange({"title"})
    public void _onchange_title() throws Exception {
        calls++;
        set(note, "T:" + get(title));
    }

    @Onchange({"flag"})
    public void _onchange_flag() throws Exception {
        calls++;
        set(title, "dirty");
        if ("fail".equals(get(flag))) throw new IllegalStateException("onchange failed");
    }

    public String _compute_stamp() {
        return "S:" + get(name);
    }
}
