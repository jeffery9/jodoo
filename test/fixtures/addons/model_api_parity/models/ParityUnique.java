package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityUnique extends Record<ParityUnique> {
    public static final String _name = "parity.unique";
    public static final SqlConstraint[] _sql_constraints = {
            new SqlConstraint("parity_unique_code_uniq", new String[]{"code"},
                    "Code must be unique"),
            new SqlConstraint("parity_unique_scope_slot_uniq", new String[]{"scope", "slot"},
                    "Scope and slot must be unique"),
            new SqlConstraint("parity_unique_key_uniq", new String[]{"key"},
                    "Key must be unique")
    };
    public static final Field<String> name = fields.Char();
    public static final Field<String> code = fields.Char();
    public static final Field<String> scope = fields.Char();
    public static final Field<Integer> slot = fields.Integer();
    public static final Field<String> key =
            fields.Char().computeMethod("_compute_key", "name").copy(false);

    public String _compute_key() {
        Object value = get(name);
        return value == null ? null : String.valueOf(value).toLowerCase();
    }
}
