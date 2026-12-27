package jodoo.addons.ai.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/**
 * Odoo-style {@code ai} addon models for managing internal agent definitions
 * and reusable agent skills. Records are declarative configuration consumed by
 * the core agent runtime; all reads and writes go through the caller's Env.
 */
public final class AiDefs {
    public static final String AGENT = "ai.agent";
    public static final String AGENT_SKILL = "ai.agent.skill";

    private AiDefs() {}

    public static List<ModelDef> defs() {
        return List.of(agent(), agentSkill());
    }

    private static ModelDef agent() {
        return ModelDef.define("ai", AGENT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("description", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("message_kind", FieldType.CHAR)
                        .required(true).defaultValue("task").build())
                .field(FieldDef.of("domain", FieldType.CHAR).build())
                .field(FieldDef.of("model", FieldType.CHAR).build())
                .field(FieldDef.of("xmlid", FieldType.CHAR).build())
                .field(FieldDef.of("allowed_tools", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("provider_name", FieldType.CHAR).build())
                .field(FieldDef.of("handoff_policy", FieldType.SELECTION)
                        .selection("human", "dead_letter", "auto")
                        .required(true).defaultValue("human").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private static ModelDef agentSkill() {
        return ModelDef.define("ai", AGENT_SKILL)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("description", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("instructions", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("allowed_tools", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("provider_name", FieldType.CHAR).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }
}
