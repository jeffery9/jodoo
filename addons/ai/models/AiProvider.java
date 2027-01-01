package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class AiProvider extends Record<AiProvider> {
    public static final String _name = "ai.provider";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .required();
    public static final Field<String> description = fields.Char();
    public static final Field<String> url = fields.Char()
            .required();
    public static final Field<String> model = fields.Char()
            .defaultValue("default");
    public static final Field<String> access_token = fields.Char()
            .mask("full")
            .protect("encrypt", "ai.provider.secret");
    public static final Field<Integer> timeout_millis = fields.Integer()
            .defaultValue(30000);
    public static final Field<Boolean> active = fields.Boolean()
            .defaultValue(true);

    public int create(Map<String, Object> vals) throws Exception {
        Object id = invokeSuper(AiConfigService.createProvider(env(), vals));
        return ((Number) id).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        return Boolean.TRUE.equals(
                invokeSuper(ids, AiConfigService.writeProvider(env(), ids, vals)));
    }
}
