package jodoo.core.agent;

import jodoo.core.ir.AgentDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded agent loop over an untrusted ModelProvider and a deterministic ToolRegistry.
 * Every transcript write goes through the caller's Env (undo/commit/ACL).
 */
public final class AgentLoop {
    private static final String SYSTEM = "You are jodoo's deterministic ERP agent. "
            + "Only call registered tools with JSON arguments. Never execute code or scripts.";
    private static final int MAX_TOOL_OUTPUT = 32_768;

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
        if (prompt == null || prompt.isBlank())
            throw new IllegalArgumentException("prompt is required");
        if (provider == null || tools == null)
            throw new IllegalArgumentException("provider and tools are required");
        if (maxIterations < 1 || maxIterations > 64)
            throw new IllegalArgumentException("invalid maxIterations: " + maxIterations);
        jodoo.core.integration.Neutralization.assertEgressAllowed(env, "ai.provider");
        long deadline = System.nanoTime() + Math.max(100, timeoutMillis) * 1_000_000L;
        // Audit transcript is system-maintained; tool calls below always run on caller's Env.
        Env audit = env.sudo();
        int runId = audit.create(AgentDefs.RUN, Map.of(
                "state", "running", "prompt", prompt, "uid", env.uid,
                "provider", provider.getClass().getSimpleName()));
        int seq = 0;
        append(audit, runId, "user", prompt, null, ++seq);
        List<ModelProvider.Message> messages =
                new ArrayList<>(List.of(new ModelProvider.Message("user", prompt)));
        int iterations = 0;
        String status = "max_iterations";
        String output = "";
        List<Map<String, Object>> steps = new ArrayList<>();
        try {
            while (iterations < maxIterations) {
                if (System.nanoTime() >= deadline) { status = "timeout"; break; }
                ModelProvider.Reply reply = provider.complete(SYSTEM, messages, tools.specs());
                iterations++;
                if (System.nanoTime() >= deadline) { status = "timeout"; break; }
                String content = reply.content() == null ? "" : reply.content();
                append(audit, runId, "assistant",
                        reply.toolCalls().isEmpty() ? content : Json.stringify(reply.toolCalls()),
                        null, ++seq);
                if (reply.toolCalls().isEmpty()) {
                    status = "done";
                    output = content;
                    break;
                }
                messages.add(new ModelProvider.Message("assistant", content, null, reply.toolCalls()));
                for (ModelProvider.ToolCall call : reply.toolCalls()) {
                    String result;
                    try {
                        result = bounded(Json.stringify(tools.execute(env, call.name(), call.argumentsJson())));
                    } catch (Exception e) {
                        result = bounded(Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
                    }
                    append(audit, runId, "tool", result, call.name(), ++seq);
                    messages.add(new ModelProvider.Message("tool", result, call.id(), List.of()));
                    Map<String, Object> step = new LinkedHashMap<>();
                    step.put("tool", call.name());
                    step.put("arguments", call.argumentsJson() == null ? "{}" : call.argumentsJson());
                    step.put("result", result);
                    steps.add(step);
                }
            }
            if ("timeout".equals(status) && System.nanoTime() < deadline && iterations >= maxIterations)
                status = "max_iterations";
        } catch (Exception e) {
            status = "error";
            output = String.valueOf(e.getMessage());
            append(audit, runId, "assistant", "error: " + output, null, ++seq);
        }
        Map<String, Object> done = new LinkedHashMap<>();
        done.put("state", status);
        done.put("iterations", iterations);
        done.put("output", output);
        if ("error".equals(status)) done.put("error", output);
        audit.write(AgentDefs.RUN, List.of(runId), done);
        return new Result(runId, status, output, iterations, List.copyOf(steps));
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

    private static void append(Env env, int runId, String role, String content,
                               String toolName, int sequence) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("run_id", runId);
        vals.put("role", role);
        vals.put("content", content == null ? "" : content);
        vals.put("sequence", sequence);
        if (toolName != null) vals.put("tool_name", toolName);
        env.create(AgentDefs.MESSAGE, vals);
    }

    private static String bounded(String value) {
        if (value == null) return "null";
        return value.length() <= MAX_TOOL_OUTPUT ? value
                : value.substring(0, MAX_TOOL_OUTPUT) + "...[truncated]";
    }
}
