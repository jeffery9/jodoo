package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityInverse extends Record<ParityInverse> {
    public static final String _name = "parity.inverse";
    public static final Field<String> name = fields.Char();
    public static final Field<String> alias = fields.Char();
    public static final Field<String> note =
            fields.Char().computeMethod("_compute_note", "name").inverseMethod("_inverse_note");

    public String _compute_note() {
        return "note:" + get(name);
    }

    public void _inverse_note(String value) throws Exception {
        if ("reenter".equals(value)) {
            set(name, "before-reenter");
            set(note, "loop");
            return;
        }
        if ("fail".equals(value)) {
            set(name, "dirty");
            throw new IllegalStateException("inverse failed");
        }
        set(name, value);
        set(alias, "alias:" + value);
    }
}
