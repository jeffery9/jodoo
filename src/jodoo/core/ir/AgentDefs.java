package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/** R21: Store-backed audit transcript for agent runs, written through Env. */
public final class AgentDefs {
    public static final String RUN = "ai.agent.run";
    public static final String MESSAGE = "ai.agent.message";

    private AgentDefs() {}

    public static List<ModelDef> defs() {
        return List.of(
                ModelDef.define("base", RUN)
                        .recName("prompt")
                        .field(FieldDef.of("state", FieldType.SELECTION)
                                .selection("running", "done", "max_iterations", "timeout", "error")
                                .required(true).defaultValue("running").build())
                        .field(FieldDef.of("prompt", FieldType.TEXT).required(true).build())
                        .field(FieldDef.of("output", FieldType.TEXT).build())
                        .field(FieldDef.of("error", FieldType.TEXT).build())
                        .field(FieldDef.of("provider", FieldType.CHAR).build())
                        .field(FieldDef.of("iterations", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("uid", FieldType.INTEGER).defaultValue(0).build())
                        .build(),
                ModelDef.define("base", MESSAGE)
                        .field(FieldDef.of("run_id", FieldType.MANY2ONE)
                                .comodel(RUN).required(true).ondelete("cascade").build())
                        .field(FieldDef.of("role", FieldType.SELECTION)
                                .selection("system", "user", "assistant", "tool")
                                .required(true).build())
                        .field(FieldDef.of("content", FieldType.TEXT).build())
                        .field(FieldDef.of("tool_name", FieldType.CHAR).build())
                        .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(0).build())
                        .build());
    }
}
