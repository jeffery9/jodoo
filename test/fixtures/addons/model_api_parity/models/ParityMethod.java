package jodoo.addons.model_api_parity.models;

import java.util.Map;
import jodoo.core.model.Field;
import jodoo.core.model.Private;
import jodoo.core.model.Readonly;
import jodoo.core.model.fields;
import jodoo.core.orm.Env;
import jodoo.core.orm.Record;

public class ParityMethod extends Record<ParityMethod> {
    public static final String _name = "parity.method";
    public static final Field<String> name = fields.Char();

    @Private
    public String secret_note() {
        return "secret:" + get(name);
    }

    @Private
    public static String secret_model(Env env) {
        return "model-secret:" + env.uid();
    }

    @Readonly
    public String safe_note() {
        return "safe:" + get(name);
    }

    @Readonly
    public String write_note(String value) throws Exception {
        env().write("parity.method", ids(), Map.of("name", value));
        return "written";
    }

    @Readonly
    public static String readonly_model(Env env) throws Exception {
        env.create("parity.method", Map.of("name", "created"));
        return "created";
    }

    public String public_note() {
        return "public:" + secret_note();
    }
}
