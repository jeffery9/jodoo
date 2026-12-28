package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

/** Non-model Java base class contributing a static field descriptor and a method layer. */
public abstract class ParityBase<T extends ParityBase<T>> extends Record<T> {
    public static final Field<String> base_note =
            fields.Char().label("Base Note").help("Inherited field help");

    public String inherited_action() {
        return "base:" + get(base_note);
    }
}
