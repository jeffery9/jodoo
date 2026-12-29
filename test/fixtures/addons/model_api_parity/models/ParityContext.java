package jodoo.addons.model_api_parity.models;

import jodoo.core.model.Field;
import jodoo.core.model.depends_context;
import jodoo.core.model.fields;
import jodoo.core.orm.Record;

public class ParityContext extends Record<ParityContext> {
    public static final String _name = "parity.context";
    public static final Field<String> name = fields.Char();
    public static final Field<String> greeting =
            fields.Char().computeMethod("_compute_greeting").store(false);

    @depends_context({"lang", "tz"})
    public String _compute_greeting() {
        Object lang = env().context().get("lang");
        Object tz = env().context().get("tz");
        return "greet:" + (lang == null ? "default" : lang) + "@"
                + (tz == null ? "default" : tz);
    }
}
