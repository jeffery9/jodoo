package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

import java.util.List;

public class ParityDisplay extends Record<ParityDisplay> {
    public static final String _name = "parity.display";
    public static final String _description = "Parity display name model";
    public static final String[] _rec_names_search = {"name", "code"};
    public static final Field<String> name = fields.Char().required();
    public static final Field<String> code = fields.Char();

    public String _compute_display_name() {
        String n = get(name);
        String c = get(code);
        return (c == null ? "" : c) + ":" + (n == null ? "" : n);
    }

    public static List<Object> _search_display_name(Env env, String operator, Object value) {
        return List.of("|", List.of("name", operator, value), List.of("code", operator, value));
    }
}
