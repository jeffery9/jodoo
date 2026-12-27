package jodoo.core.agent;

import jodoo.core.ir.AgentDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * R21/R46 bounded agent loop over an untrusted ModelProvider and a deterministic ToolRegistry.
 * R46 moves loop state into a persisted ai.agent.session: {@link #run} simply drives one
 * {@link AgentSessionService#step} at a time until a terminal or paused state, so no messages
 * or steps accumulator survives across transactions. Business tools always run on the caller's
 * Env, while session and transcript writes commit on a separate system Env.
 */
public final class AgentLoop {
    static final String SYSTEM = "You are jodoo's deterministic ERP agent. "
            + "Only call registered tools with JSON arguments. Never execute code or scripts.";
    private static final Set<String> NON_ADVANCING =
            Set.of("done", "error", "timeout", "max_iterations", "rejected", "paused", "awaiting_human");

    public record Result(int runId, String status, String output, int iterations,
                         List<Map<String, Object>> steps) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("run_id", runId);
            out.put("state", status);
            out.put("output", output == null ? "" : output);
            out.put("iterations", iterations);
            out.put("steps", steps);
            return out;
        }
    }

    private AgentLoop() {}

    public static Result run(Env env, String prompt, ModelProvider provider, ToolRegistry tools,
                             int maxIterations, long timeoutMillis) throws Exception {
        return run(env, prompt, provider, tools, maxIterations, timeoutMillis, Map.of());
    }

    /** Runs the bounded loop with generation-scoped skill attributes (skill name and system prompt). */
    public static Result run(Env env, String prompt, ModelProvider provider, ToolRegistry tools,
                             int maxIterations, long timeoutMillis,
                             Map<String, Object> attributes) throws Exception {
        if (provider == null || tools == null)
            throw new IllegalArgumentException("provider and tools are required");
        AgentSessionService sessions = new AgentSessionService((e, session) -> provider)
                .withApprovalTools(Set.of())
                .withAllowedTools(tools.names());
        AgentSessionService.Session session = sessions.create(env, prompt, maxIterations,
                timeoutMillis, "driver", System.currentTimeMillis(),
                attributes == null ? Map.of() : attributes);
        List<Map<String, Object>> steps = new ArrayList<>();
        String state = session.state();
        String output = "";
        int iterations = 0;
        while (!NON_ADVANCING.contains(state)) {
            AgentSessionService.StepResult result = sessions.advance(env, session.id(), "driver",
                    System.currentTimeMillis(), 30_000L);
            state = result.state();
            output = result.output();
            iterations = result.iterations();
            steps.addAll(result.steps());
            if (result.stale()) break;
        }
        return new Result(session.runId(), state, output, iterations, List.copyOf(steps));
    }

    /** Reads a persisted run and its transcript through the caller's Env. */
    public static Map<String, Object> inspect(Env env, int runId) {
        List<Map<String, Object>> rows = env.read(AgentDefs.RUN, List.of(runId), List.of());
        if (rows.isEmpty()) throw new IllegalArgumentException("unknown agent run #" + runId);
        List<Integer> ids = env.search(AgentDefs.MESSAGE,
                Query.of().domain(List.of(List.of("run_id", "=", runId))));
        Map<String, Object> out = new LinkedHashMap<>(rows.get(0));
        out.put("messages", env.read(AgentDefs.MESSAGE, ids, List.of()));
        return out;
    }
}
