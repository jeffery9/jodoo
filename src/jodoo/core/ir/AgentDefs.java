package jodoo.core.ir;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;

/**
 * R21/R46: Store-backed audit transcript and durable agent session, written through Env.
 * Session and transcript rows are system-maintained (written on a separate Env so they
 * survive a caller business rollback), while business tools always run on the caller Env.
 */
public final class AgentDefs {
    public static final String RUN = "ai.agent.run";
    public static final String MESSAGE = "ai.agent.message";
    public static final String SESSION = "ai.agent.session";
    public static final String DEAD_LETTER = "ai.agent.dead_letter";
    public static final String REASONING = "ai.agent.reasoning";
    public static final String OBJECTIVE = "ai.agent.objective";

    private AgentDefs() {}

    public static List<ModelDef> defs() {
        return List.of(
                ModelDef.define("base", SESSION)
                        .recName("prompt")
                        .field(FieldDef.of("state", FieldType.SELECTION)
                                .selection("running", "paused", "awaiting_human", "done", "error",
                                        "timeout", "max_iterations", "rejected")
                                .required(true).defaultValue("running").build())
                        .field(FieldDef.of("prompt", FieldType.TEXT).required(true).build())
                        .field(FieldDef.of("run_id", FieldType.MANY2ONE)
                                .comodel(RUN).ondelete("set_null").build())
                        .field(FieldDef.of("uid", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("on_behalf_of_uid", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("role", FieldType.CHAR).build())
                        .field(FieldDef.of("skill", FieldType.CHAR).build())
                        .field(FieldDef.of("system_prompt", FieldType.TEXT).build())
                        .field(FieldDef.of("objective_id", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("envelope_id", FieldType.CHAR).build())
                        .field(FieldDef.of("correlation_id", FieldType.CHAR).build())
                        .field(FieldDef.of("provider_name", FieldType.CHAR).build())
                        .field(FieldDef.of("iteration_count", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("resume_count", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("context_budget_used", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("tool_calls_used", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("provider_calls_used", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("max_tool_calls", FieldType.INTEGER).defaultValue(16).build())
                        .field(FieldDef.of("max_provider_calls", FieldType.INTEGER).defaultValue(16).build())
                        .field(FieldDef.of("max_context_chars", FieldType.INTEGER).defaultValue(256_000).build())
                        .field(FieldDef.of("max_wall_millis", FieldType.INTEGER).defaultValue(120_000).build())
                        .field(FieldDef.of("started_at", FieldType.FLOAT).defaultValue(0).build())
                        .field(FieldDef.of("max_iterations", FieldType.INTEGER).defaultValue(8).build())
                        .field(FieldDef.of("timeout_millis", FieldType.INTEGER).defaultValue(30_000).build())
                        .field(FieldDef.of("system_prompt_hash", FieldType.CHAR).build())
                        .field(FieldDef.of("pending_tool_call", FieldType.TEXT).build())
                        .field(FieldDef.of("output", FieldType.TEXT).build())
                        .field(FieldDef.of("error", FieldType.TEXT).build())
                        .field(FieldDef.of("rolled_back", FieldType.BOOLEAN).defaultValue(false).build())
                        .field(FieldDef.of("lease_owner", FieldType.CHAR).build())
                        .field(FieldDef.of("lease_epoch", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("lease_until", FieldType.FLOAT).defaultValue(0).build())
                        .build(),
                ModelDef.define("base", RUN)
                        .recName("prompt")
                        .field(FieldDef.of("state", FieldType.SELECTION)
                                .selection("running", "paused", "awaiting_human", "done",
                                        "max_iterations", "timeout", "error", "rejected")
                                .required(true).defaultValue("running").build())
                        .field(FieldDef.of("prompt", FieldType.TEXT).required(true).build())
                        .field(FieldDef.of("output", FieldType.TEXT).build())
                        .field(FieldDef.of("error", FieldType.TEXT).build())
                        .field(FieldDef.of("provider", FieldType.CHAR).build())
                        .field(FieldDef.of("iterations", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("uid", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("agent", FieldType.CHAR).build())
                        .field(FieldDef.of("skill", FieldType.CHAR).build())
                        .field(FieldDef.of("envelope_id", FieldType.CHAR).build())
                        .field(FieldDef.of("session_id", FieldType.MANY2ONE)
                                .comodel(SESSION).ondelete("set_null").build())
                        .build(),
                ModelDef.define("base", MESSAGE)
                        .field(FieldDef.of("run_id", FieldType.MANY2ONE)
                                .comodel(RUN).required(true).ondelete("cascade").build())
                        .field(FieldDef.of("session_id", FieldType.MANY2ONE)
                                .comodel(SESSION).ondelete("cascade").build())
                        .field(FieldDef.of("role", FieldType.SELECTION)
                                .selection("system", "user", "assistant", "tool", "human")
                                .required(true).build())
                        .field(FieldDef.of("content", FieldType.TEXT).build())
                        .field(FieldDef.of("tool_name", FieldType.CHAR).build())
                        .field(FieldDef.of("tool_call_id", FieldType.CHAR).build())
                        .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(0).build())
                        .build(),
                ModelDef.define("base", DEAD_LETTER)
                        .recName("envelope_id")
                        .field(FieldDef.of("envelope_id", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("channel", FieldType.CHAR).build())
                        .field(FieldDef.of("sender", FieldType.CHAR).build())
                        .field(FieldDef.of("reason", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("body", FieldType.TEXT).build())
                        .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                        .build(),
                ModelDef.define("base", REASONING)
                        .recName("conclusion")
                        .field(FieldDef.of("session_id", FieldType.MANY2ONE)
                                .comodel(SESSION).required(true).ondelete("cascade").build())
                        .field(FieldDef.of("run_id", FieldType.MANY2ONE)
                                .comodel(RUN).ondelete("cascade").build())
                        .field(FieldDef.of("tool", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("snapshot_generation", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("conclusion", FieldType.TEXT).build())
                        .field(FieldDef.of("evidence", FieldType.TEXT).build())
                        .field(FieldDef.of("unknown", FieldType.BOOLEAN).defaultValue(false).build())
                        .build(),
                ModelDef.define("base", OBJECTIVE)
                        .recName("name")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("agent", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("objective", FieldType.TEXT).required(true).build())
                        .field(FieldDef.of("trigger_event", FieldType.CHAR).build())
                        .field(FieldDef.of("trigger_model", FieldType.CHAR).build())
                        .field(FieldDef.of("trigger_fields", FieldType.TEXT).build())
                        .field(FieldDef.of("completion_model", FieldType.CHAR).build())
                        .field(FieldDef.of("completion_domain", FieldType.TEXT).build())
                        .field(FieldDef.of("auto_approve_tools", FieldType.TEXT).build())
                        .field(FieldDef.of("max_iterations", FieldType.INTEGER).defaultValue(8).build())
                        .field(FieldDef.of("max_tool_calls", FieldType.INTEGER).defaultValue(16).build())
                        .field(FieldDef.of("max_provider_calls", FieldType.INTEGER).defaultValue(16).build())
                        .field(FieldDef.of("max_context_chars", FieldType.INTEGER).defaultValue(64_000).build())
                        .field(FieldDef.of("max_wall_millis", FieldType.INTEGER).defaultValue(30_000).build())
                        .field(FieldDef.of("on_behalf_of_uid", FieldType.INTEGER).defaultValue(0).build())
                        .field(FieldDef.of("handoff_policy", FieldType.SELECTION)
                                .selection("awaiting_human", "dead_letter")
                                .defaultValue("awaiting_human").build())
                        .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                        .field(FieldDef.of("generation", FieldType.INTEGER).defaultValue(0).build())
                        .build());
    }
}
