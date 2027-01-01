package jodoo.addons.ai.models;

import jodoo.core.model.Field;
import jodoo.core.model.fields;
import java.util.List;
import java.util.Map;
import jodoo.core.orm.Record;

public class AiAgentSkill extends Record<AiAgentSkill> {
    public static final String _name = "ai.agent.skill";
    public static final String _rec_name = "name";

    public static final Field<String> name = fields.Char()
            .required();
    public static final Field<String> description = fields.Char()
            .required();
    public static final Field<String> instructions = fields.Text()
            .required();
    public static final Field<String> allowed_tools = fields.Text()
            .required();
    public static final Field<String> provider_name = fields.Char();
    public static final Field<Boolean> active = fields.Boolean()
            .defaultValue(true);

    public int create(Map<String, Object> vals) throws Exception {
        Object id = invokeSuper(AiConfigService.createSkill(env(), vals));
        return ((Number) id).intValue();
    }

    public boolean write(List<Integer> ids, Map<String, Object> vals) throws Exception {
        return Boolean.TRUE.equals(
                invokeSuper(ids, AiConfigService.writeSkill(env(), ids, vals)));
    }
}
