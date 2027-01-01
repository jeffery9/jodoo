package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class AiAgent extends Record<AiAgent> {
    public static final String _name = "ai.agent";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .required();
    public static final Field<String> description = fields.Char()
            .required();
    public static final Field<String> message_kind = fields.Char()
            .required()
            .defaultValue("task");
    public static final Field<String> domain = fields.Char();
    public static final Field<String> model = fields.Char();
    public static final Field<String> xmlid = fields.Char();
    public static final Field<String> allowed_tools = fields.Text()
            .required();
    public static final Field<String> provider_name = fields.Char();
    public static final Field<String> handoff_policy = fields.Selection("human", "dead_letter", "auto")
            .required()
            .defaultValue("human");
    public static final Field<Boolean> active = fields.Boolean()
            .defaultValue(true);

    public int create(Map<String, Object> vals) throws Exception {
        Object id = invokeSuper(AiConfigService.createAgent(env(), vals));
        return ((Number) id).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        return Boolean.TRUE.equals(
                invokeSuper(ids, AiConfigService.writeAgent(env(), ids, vals)));
    }
}
