package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityAudit extends Record<ParityAudit> {
    public static final String _name = "parity.audit";
    public static final boolean _log_access = true;
    public static final Field<String> name = fields.Char();
    public static final Field<String> code = fields.Char().required();
    public static final Field<Integer> amount = fields.Integer();
    public static final Field<String> label =
            fields.Char().computeMethod("_compute_label").store(false);

    public String _compute_label() {
        Object name = get(ParityAudit.name);
        Object amount = get(ParityAudit.amount);
        return (name == null ? "" : name) + ":" + (amount == null ? 0 : amount);
    }
}
