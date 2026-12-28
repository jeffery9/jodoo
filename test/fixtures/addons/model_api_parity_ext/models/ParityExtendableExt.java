package jodoo.addons.model_api_parity_ext.models;

import jodoo.addons.model_api_parity.models.ParityExtendable;
import jodoo.core.model.Field;
import jodoo.core.model.SqlConstraint;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityExtendableExt extends Record<ParityExtendableExt> {
    public static final String _inherit = "parity.extendable";
    public static final String _rec_name = "code";
    public static final String[] _rec_names_search = {"name"};
    public static final boolean _immutable = true;
    public static final String _description = "Extended parity model";
    public static final String _order = "code asc";
    public static final boolean _log_access = true;
    public static final SqlConstraint[] _sql_constraints = {new SqlConstraint("parity_extendable_code_uniq", new String[]{"code"}, "Code must be unique")};
    public static final Field<String> note = fields.Char().help("Extension note");

    public String ext_label() {
        return get(ParityExtendable.code) + ":" + get(note);
    }
}
