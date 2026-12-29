package jodoo.core.agent;

import jodoo.core.integration.Neutralization;
import jodoo.core.ir.AgentDefs;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * R46 durable agent session: the loop lives in {@code ai.agent.session} rows, not in a
 * process or call stack. One step performs one bounded provider completion and a bounded
 * batch of allowlisted tool calls on the caller's Env, then commits state and transcript
 * on a separate system Env so session state survives a caller business rollback.
 */
public final class AgentSessionService {
    public static final int MAX_CONTEXT_CHARS = 256_000;
    public static final int MAX_RESUME_COUNT = 32;
    public static final long MAX_TIMEOUT_MILLIS = 120_000L;
    private static final int MAX_TOOL_OUTPUT = 32_768;
    private static final int MAX_TOOL_CALLS_PER_STEP = 8;
    private static final long DEFAULT_LEASE_MILLIS = 30_000L;
    private static final Set<String> TERMINAL =
            Set.of("done", "error", "timeout", "max_iterations", "rejected");

    @FunctionalInterface
    public interface ProviderResolver {
        ModelProvider resolve(Env env, Session session);

        /** Optional stable provider name to persist on the session; null keeps default resolution. */
        default String providerName(Env env, Session session) { return null; }
    }

    public record Session(int id, Map<String, Object> row) {
        public String state() { return str(row.get("state")); }
        public int uid() { return num(row.get("uid")); }
        public long generation() { return numLong(row.get("generation")); }
        public int runId() { return num(row.get("run_id")); }
        public int iterationCount() { return num(row.get("iteration_count")); }
        public int resumeCount() { return num(row.get("resume_count")); }
        public int maxIterations() { return num(row.get("max_iterations")); }
        public int contextBudgetUsed() { return num(row.get("context_budget_used")); }
        public int toolCallsUsed() { return num(row.get("tool_calls_used")); }
        public int providerCallsUsed() { return num(row.get("provider_calls_used")); }
        public int maxToolCalls() { return num(row.get("max_tool_calls")); }
        public int maxProviderCalls() { return num(row.get("max_provider_calls")); }
        public int maxContextChars() { return num(row.get("max_context_chars")); }
        public long maxWallMillis() { return numLong(row.get("max_wall_millis")); }
        public long startedAt() { return numLong(row.get("started_at")); }
        public int objectiveId() { return num(row.get("objective_id")); }
        public long timeoutMillis() { return numLong(row.get("timeout_millis")); }
        public String providerName() { return str(row.get("provider_name")); }
        public String skill() { return str(row.get("skill")); }
        public String systemPrompt() { return str(row.get("system_prompt")); }
        public String output() { return str(row.get("output")); }
        public String error() { return str(row.get("error")); }
        public Map<String, Object> pendingToolCall() {
            Object raw = row.get("pending_tool_call");
            if (raw instanceof Map<?, ?> m) {
                Map<String, Object> out = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
                return out;
            }
            if (raw instanceof String s && !s.isBlank()) return Json.object(s);
            return null;
        }
        public String leaseOwner() { return str(row.get("lease_owner")); }
        public int leaseEpoch() { return num(row.get("lease_epoch")); }
        public long leaseUntil() { return numLong(row.get("lease_until")); }
        public boolean rolledBack() { return Boolean.TRUE.equals(row.get("rolled_back")); }
        public Map<String, Object> toMap() { return Map.copyOf(row); }
    }

    public record StepResult(int sessionId, String state, String output, int iterations,
                             List<Map<String, Object>> steps, boolean stale) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("session_id", sessionId);
            out.put("state", state);
            out.put("output", output == null ? "" : output);
            out.put("iterations", iterations);
            out.put("steps", steps);
            out.put("stale", stale);
            return out;
        }
    }

    private final ProviderResolver resolver;
    private final Predicate<String> approvalRequired;
    private final Set<String> allowedTools;

    public AgentSessionService(ProviderResolver resolver) {
        this(resolver, name -> !ToolRegistry.isPureTool(name), null);
    }

    private AgentSessionService(ProviderResolver resolver, Predicate<String> approvalRequired,
                                Set<String> allowedTools) {
        if (resolver == null) throw new IllegalArgumentException("provider resolver is required");
        this.resolver = resolver;
        this.approvalRequired = approvalRequired;
        this.allowedTools = allowedTools;
    }

    public AgentSessionService withApprovalTools(Set<String> tools) {
        Set<String> copy = tools == null ? Set.of() : Set.copyOf(tools);
        return new AgentSessionService(resolver, copy::contains, allowedTools);
    }

    /** R49 objective autonomy: tools in this set execute without a per-step human gate. */
    public AgentSessionService withAutoApproveTools(Set<String> tools) {
        Set<String> copy = tools == null ? Set.of() : Set.copyOf(tools);
        return new AgentSessionService(resolver,
                name -> !copy.contains(name) && !ToolRegistry.isPureTool(name), allowedTools);
    }

    /** Restricts every tool registry created by this service to the declared role subset. */
    public AgentSessionService withAllowedTools(Set<String> tools) {
        Set<String> copy = tools == null || tools.isEmpty() ? null : Set.copyOf(tools);
        return new AgentSessionService(resolver, approvalRequired, copy);
    }

    /** Creates a durable session and its linked ai.agent.run, claiming the initial lease. */
    public Session create(Env env, String prompt, int maxIterations, long timeoutMillis,
                          String owner, long now) throws Exception {
        return create(env, prompt, maxIterations, timeoutMillis, owner, now, Map.of());
    }

    /** Creates a durable session carrying R47 role / envelope / delegation attributes. */
    public Session create(Env env, String prompt, int maxIterations, long timeoutMillis,
                          String owner, long now, Map<String, Object> attributes) throws Exception {
        if (env == null) throw new IllegalArgumentException("env is required");
        if (prompt == null || prompt.isBlank()) throw new IllegalArgumentException("prompt is required");
        if (maxIterations < 1 || maxIterations > 64)
            throw new IllegalArgumentException("invalid maxIterations: " + maxIterations);
        Neutralization.assertEgressAllowed(env, "ai.provider");
        long timeout = Math.max(1, Math.min(timeoutMillis, MAX_TIMEOUT_MILLIS));
        Map<String, Object> attrs = attributes == null ? Map.of() : attributes;
        String systemPrompt = attrs.get("system_prompt") instanceof String sp && !sp.isBlank()
                ? boundedSystemPrompt(sp) : AgentLoop.SYSTEM;
        Env sys = system(env);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "running");
        vals.put("prompt", prompt);
        vals.put("uid", env.uid);
        vals.put("generation", env.reg.generation);
        vals.put("max_iterations", maxIterations);
        vals.put("timeout_millis", timeout);
        vals.put("system_prompt", systemPrompt);
        vals.put("system_prompt_hash", Integer.toHexString(systemPrompt.hashCode()));
        vals.put("lease_owner", owner == null || owner.isBlank() ? "driver" : owner);
        vals.put("lease_epoch", 1);
        vals.put("lease_until", now + DEFAULT_LEASE_MILLIS);
        vals.put("started_at", now);
        vals.put("rolled_back", env.transactionActive());
        for (String key : List.of("role", "envelope_id", "correlation_id", "skill"))
            if (attrs.get(key) != null) vals.put(key, bounded(String.valueOf(attrs.get(key))));
        if (attrs.get("on_behalf_of_uid") instanceof Number n) vals.put("on_behalf_of_uid", n.intValue());
        for (String key : List.of("objective_id", "max_tool_calls", "max_provider_calls",
                "max_context_chars", "max_wall_millis"))
            if (attrs.get(key) instanceof Number n) vals.put(key, n.intValue());
        int sessionId = sys.create(AgentDefs.SESSION, vals);
        Session provisional = get(sys, sessionId);
        try {
            ModelProvider resolved = resolver.resolve(env, provisional);
            String providerName = resolved == null ? null
                    : resolver.providerName(env, provisional);
            if (providerName != null && !providerName.isBlank())
                sys.write(AgentDefs.SESSION, List.of(sessionId),
                        Map.of("provider_name", providerName));
        } catch (RuntimeException ignored) {
            // Resolver may be unavailable at creation; step resolves it when needed.
        }
        Map<String, Object> runVals = new LinkedHashMap<>();
        runVals.put("state", "running");
        runVals.put("prompt", prompt);
        runVals.put("uid", env.uid);
        runVals.put("provider", "ModelProvider");
        runVals.put("session_id", sessionId);
        for (String key : List.of("agent", "envelope_id", "skill"))
            if (attrs.get(key) != null) runVals.put(key, bounded(String.valueOf(attrs.get(key))));
        int runId = sys.create(AgentDefs.RUN, runVals);
        sys.write(AgentDefs.SESSION, List.of(sessionId), Map.of("run_id", runId));
        int seq = 0;
        if (env.transactionActive())
            append(sys, sessionId, runId, "system", "rolled_back: caller transaction active",
                    null, null, ++seq);
        append(sys, sessionId, runId, "user", prompt, null, null, ++seq);
        return get(sys, sessionId);
    }

    public Session get(Env env, int sessionId) {
        Map<String, Object> row = env.store.get(AgentDefs.SESSION, sessionId);
        return row == null ? null : new Session(sessionId, row);
    }

    /** Takes a fresh lease epoch; expired leases may be taken over by another driver. */
    public boolean claim(Env env, int sessionId, String owner, long now, long leaseMillis) throws Exception {
        Env sys = system(env);
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (TERMINAL.contains(s.state()) || "awaiting_human".equals(s.state())
                || "paused".equals(s.state())) return false;
        String nextOwner = owner == null || owner.isBlank() ? "driver" : owner;
        if ("running".equals(s.state()) && s.leaseUntil() > now
                && s.leaseOwner() != null && !s.leaseOwner().equals(nextOwner)) return false;
        sys.write(AgentDefs.SESSION, List.of(sessionId), Map.of(
                "state", "running",
                "lease_owner", nextOwner,
                "lease_epoch", s.leaseEpoch() + 1,
                "lease_until", now + Math.max(100, leaseMillis)));
        return true;
    }

    /** Claims when eligible and performs one bounded step; session state is the only loop state. */
    public StepResult advance(Env env, int sessionId, String owner, long now, long leaseMillis)
            throws Exception {
        Env sys = system(env);
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (TERMINAL.contains(s.state()))
            return new StepResult(sessionId, s.state(), s.output(), s.iterationCount(), List.of(), false);
        if (s.generation() != env.reg.generation) {
            pause(env, sessionId, "generation changed from " + s.generation()
                    + " to " + env.reg.generation);
            Session paused = get(sys, sessionId);
            return new StepResult(sessionId, paused.state(), paused.output(),
                    paused.iterationCount(), List.of(), false);
        }
        try {
            Neutralization.assertEgressAllowed(env, "ai.provider");
        } catch (Exception | Error e) {
            return failStep(sys, sessionId, s, e, nextSequence(sys, sessionId));
        }
        if ("awaiting_human".equals(s.state()) || "paused".equals(s.state()))
            return new StepResult(sessionId, s.state(), s.output(), s.iterationCount(), List.of(), false);
        if ("running".equals(s.state()) && (s.leaseOwner() == null || s.leaseOwner().equals(owner)
                || s.leaseUntil() <= now)) {
            claim(env, sessionId, owner, now, leaseMillis);
            s = get(sys, sessionId);
        }
        return step(env, sessionId, owner, s.leaseEpoch(), now);
    }

    /** One bounded provider completion and tool batch, fenced by lease epoch and generation. */
    public StepResult step(Env env, int sessionId, String owner, int epoch, long now) throws Exception {
        Env sys = system(env);
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (!"running".equals(s.state()) || s.leaseEpoch() != epoch
                || !Objects.equals(owner, s.leaseOwner()) || s.leaseUntil() <= now) {
            return new StepResult(sessionId, s.state(), s.output(), s.iterationCount(), List.of(), true);
        }
        if (s.generation() != env.reg.generation) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("state", "paused");
            vals.put("error", "generation changed from " + s.generation()
                    + " to " + env.reg.generation);
            vals.put("lease_owner", null);
            vals.put("lease_until", 0);
            sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
            syncRun(sys, sessionId, "paused", s.output(), vals.get("error"));
            return new StepResult(sessionId, "paused", s.output(), s.iterationCount(), List.of(), false);
        }
        if (s.startedAt() > 0 && s.maxWallMillis() > 0
                && now - s.startedAt() > s.maxWallMillis())
            return finishStep(sys, s, "paused", "wall-clock budget exhausted", List.of(), false);
        if (s.iterationCount() >= s.maxIterations())
            return finishStep(sys, s, "max_iterations", s.output(), List.of(), false);
        int contextLimit = s.maxContextChars() <= 0 ? MAX_CONTEXT_CHARS
                : Math.min(MAX_CONTEXT_CHARS, s.maxContextChars());
        if (s.contextBudgetUsed() >= contextLimit || s.resumeCount() > MAX_RESUME_COUNT)
            return finishStep(sys, s, "paused", "context or resume budget exhausted", List.of(), false);
        try {
            Neutralization.assertEgressAllowed(env, "ai.provider");
        } catch (Exception | Error e) {
            return failStep(sys, sessionId, s, e, nextSequence(sys, sessionId));
        }
        long timeout = TimeUnit.MILLISECONDS.toNanos(
                Math.max(1, Math.min(s.timeoutMillis(), MAX_TIMEOUT_MILLIS)));
        long deadline = System.nanoTime() > Long.MAX_VALUE - timeout
                ? Long.MAX_VALUE : System.nanoTime() + timeout;
        ModelProvider provider;
        try {
            provider = resolver.resolve(env, s);
        } catch (Exception | Error e) {
            return failStep(sys, sessionId, s, e, nextSequence(sys, sessionId));
        }
        if (provider == null)
            return failStep(sys, sessionId, s, new IllegalStateException("provider unavailable"), nextSequence(sys, sessionId));
        ToolRegistry tools = toolsFor(env.reg);
        Env toolEnv = toolContext(env, s, sessionId);
        int seq = nextSequence(sys, sessionId);
        int iterations = s.iterationCount();
        int context = s.contextBudgetUsed();
        int toolCalls = s.toolCallsUsed();
        int providerCalls = s.providerCallsUsed();
        String output = "";
        String status = "running";
        List<Map<String, Object>> steps = new ArrayList<>();
        boolean rolledBack = s.rolledBack() || env.transactionActive();
        try {
            Map<String, Object> pending = s.pendingToolCall();
            if (pending != null && Boolean.TRUE.equals(pending.get("approved"))) {
                if (toolCalls >= s.maxToolCalls()) {
                    status = "paused";
                    output = "tool call budget exhausted";
                } else {
                    toolCalls++;
                    String name = str(pending.get("name"));
                    String result = executeTool(toolEnv, tools, name, str(pending.get("arguments_json")), steps);
                    append(sys, sessionId, s.runId(), "tool", result, name,
                            str(pending.get("tool_call_id")), seq++);
                    recordReasoning(sys, sessionId, s.runId(), name, result);
                    sys.write(AgentDefs.SESSION, List.of(sessionId), clearPending());
                }
            } else if (pending != null) {
                return new StepResult(sessionId, "awaiting_human", "", iterations, List.of(), false);
            }
            if (System.nanoTime() >= deadline) status = "timeout";
            if ("running".equals(status)) {
                if (providerCalls >= s.maxProviderCalls()) {
                    status = "paused";
                    output = "provider call budget exhausted";
                } else {
                    providerCalls++;
                    List<ModelProvider.Message> history = rebuildMessages(sys, sessionId);
                    ModelProvider.Reply reply = provider.complete(
                            s.systemPrompt() == null || s.systemPrompt().isBlank()
                                    ? AgentLoop.SYSTEM : s.systemPrompt(),
                            history, tools.specs());
                iterations++;
                context += contextChars(history) + (reply.content() == null ? 0 : reply.content().length());
                if (System.nanoTime() >= deadline) status = "timeout";
                if ("running".equals(status)) {
                    String content = reply.content() == null ? "" : reply.content();
                    append(sys, sessionId, s.runId(), "assistant",
                            reply.toolCalls().isEmpty() ? content : Json.stringify(reply.toolCalls()),
                            null, null, seq++);
                    if (reply.toolCalls().isEmpty()) {
                        status = "done";
                        output = content;
                    } else {
                        boolean gated = false;
                        int limit = Math.min(reply.toolCalls().size(), MAX_TOOL_CALLS_PER_STEP);
                        for (int i = 0; i < limit; i++) {
                            ModelProvider.ToolCall call = reply.toolCalls().get(i);
                            if (System.nanoTime() >= deadline) { status = "timeout"; break; }
                            if (toolCalls >= s.maxToolCalls()) {
                                status = "paused";
                                output = "tool call budget exhausted";
                                break;
                            }
                            if (approvalRequired.test(call.name())) {
                                Map<String, Object> gate = new LinkedHashMap<>();
                                gate.put("name", call.name());
                                gate.put("arguments_json",
                                        call.argumentsJson() == null ? "{}" : call.argumentsJson());
                                gate.put("tool_call_id", call.id());
                                gate.put("sequence", seq);
                                gate.put("approved", false);
                                sys.write(AgentDefs.SESSION, List.of(sessionId), Map.of(
                                        "pending_tool_call", Json.stringify(gate),
                                        "iteration_count", iterations,
                                        "context_budget_used", context));
                                status = "awaiting_human";
                                gated = true;
                                break;
                            }
                            toolCalls++;
                            String result = executeTool(toolEnv, tools, call.name(),
                                    call.argumentsJson(), steps);
                            append(sys, sessionId, s.runId(), "tool", result, call.name(),
                                    call.id(), seq++);
                            recordReasoning(sys, sessionId, s.runId(), call.name(), result);
                            if (isUnknown(result)) {
                                status = "awaiting_human";
                                break;
                            }
                        }
                        if (!gated && "running".equals(status) && iterations >= s.maxIterations())
                            status = "max_iterations";
                    }
                }
                }
            }
            if ("running".equals(status) && rolledBack)
                status = "awaiting_human";
            if ("running".equals(status) && System.nanoTime() >= deadline) status = "timeout";
        } catch (Exception e) {
            status = "error";
            output = safeMessage(e);
            rolledBack = true;
            append(sys, sessionId, s.runId(), "assistant", "error: " + output, null, null, seq++);
        } catch (Error e) {
            status = "error";
            output = safeMessage(e);
            rolledBack = true;
            append(sys, sessionId, s.runId(), "assistant", "error: " + output, null, null, seq++);
        }
        sys.write(AgentDefs.SESSION, List.of(sessionId), Map.of(
                "tool_calls_used", toolCalls, "provider_calls_used", providerCalls));
        return finishStep(sys, s, status, output, steps, rolledBack,
                iterations, context, "awaiting_human".equals(status));
    }

    public void pause(Env env, int sessionId, String reason) throws Exception {
        Env sys = system(env);
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (TERMINAL.contains(s.state())) return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "paused");
        vals.put("error", reason == null ? "paused by operator" : reason);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
        syncRun(sys, sessionId, "paused", s.output(), vals.get("error"));
    }

    /** Transitions a failed ingress run to human takeover without exposing raw error text. */
    public void pauseForHuman(Env env, int sessionId, String reason) throws Exception {
        Env sys = system(env);
        Session s = get(sys, sessionId);
        if (s == null || "done".equals(s.state()) || "rejected".equals(s.state())
                || "timeout".equals(s.state()) || "max_iterations".equals(s.state())) return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "awaiting_human");
        vals.put("error", reason == null ? "awaiting human handoff" : reason);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
        syncRun(sys, sessionId, "awaiting_human", s.output(), vals.get("error"));
    }

    /**
     * Human takeover: approve / revise / reject a pending call or migrate a generation-pinned
     * session. Re-checks owner uid, ACL and neutralization, and audits the decision with actor uid.
     */
    public Map<String, Object> handoff(Env env, int sessionId, String decision, String content)
            throws Exception {
        return handoffWith(env, sessionId, decision, content, system(env));
    }

    /**
     * Same as {@link #handoff} but writes through the caller's shared transaction view so the
     * decision and its transcript entry commit or roll back with the caller's work.
     */
    public Map<String, Object> handoffInTransaction(Env env, int sessionId, String decision,
                                                    String content) throws Exception {
        return handoffWith(env, sessionId, decision, content, env.sudo());
    }

    private Map<String, Object> handoffWith(Env env, int sessionId, String decision,
                                            String content, Env sys) throws Exception {
        if (decision == null || !Set.of("approve", "revise", "reject", "migrate").contains(decision))
            throw new IllegalArgumentException("unknown handoff decision: " + decision);
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (env.uid != Env.SUPERUSER_ID && env.uid != s.uid())
            throw new IllegalArgumentException("session owner uid mismatch");
        env.checkAccess(AgentDefs.SESSION, "write");
        Neutralization.assertEgressAllowed(env, "ai.provider");
        checkPendingAcl(env, s);
        int seq = nextSequence(sys, sessionId);
        Map<String, Object> audit = new LinkedHashMap<>();
        audit.put("decision", decision);
        audit.put("actor_uid", env.uid);
        audit.put("generation", env.reg.generation);
        append(sys, sessionId, s.runId(), "human", Json.stringify(audit), null, null, seq);
        int resume = s.resumeCount() + 1;
        if ("reject".equals(decision)) {
            return finishStep(sys, s, "rejected", "rejected by human", List.of(), false,
                    s.iterationCount(), s.contextBudgetUsed(), false).toMap();
        }
        if ("migrate".equals(decision)) {
            if (s.generation() == env.reg.generation)
                throw new IllegalArgumentException("session generation unchanged");
            Map<String, Object> pending = s.pendingToolCall();
            if (pending != null) {
                if (!toolsFor(env.reg).names().contains(str(pending.get("name"))))
                    throw new IllegalArgumentException("pending tool unavailable in new generation: "
                            + pending.get("name"));
                pending.put("approved", true);
            }
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("generation", env.reg.generation);
            vals.put("state", "running");
            vals.put("resume_count", resume);
            vals.put("lease_owner", null);
            vals.put("lease_until", 0);
            if (pending != null) vals.put("pending_tool_call", Json.stringify(pending));
            sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
            syncRun(sys, sessionId, "running", s.output(), null);
            return inspect(env, sessionId);
        }
        Map<String, Object> pending = s.pendingToolCall();
        if (pending == null) throw new IllegalArgumentException("no pending tool call for " + decision);
        if ("revise".equals(decision) && content != null && !content.isBlank()) {
            Map<String, Object> args = Json.object(content);
            pending.put("arguments_json", Json.stringify(args));
        }
        pending.put("approved", true);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("pending_tool_call", Json.stringify(pending));
        vals.put("state", "running");
        vals.put("resume_count", resume);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
        syncRun(sys, sessionId, "running", s.output(), null);
        return inspect(env, sessionId);
    }

    /** Appends a human transcript message inside the caller's shared transaction view. */
    public int appendHumanMessage(Env env, int sessionId, String content) throws Exception {
        Env sys = env.sudo();
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        int seq = nextSequence(sys, sessionId);
        append(sys, sessionId, s.runId(), "human", content, null, null, seq);
        return seq;
    }

    /** Resumes a checkpoint-paused session after a recorded non-approval handoff result. */
    public void resumeFromHandoff(Env env, int sessionId, String reason) throws Exception {
        Env sys = env.sudo();
        Session s = get(sys, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        if (TERMINAL.contains(s.state()))
            throw new IllegalArgumentException("agent session is terminated");
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "running");
        vals.put("error", null);
        vals.put("resume_count", s.resumeCount() + 1);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        sys.write(AgentDefs.SESSION, List.of(sessionId), vals);
        syncRun(sys, sessionId, "running", s.output(), null);
    }

    /** Reads a session and its append-only transcript through the caller's Env. */
    public Map<String, Object> inspect(Env env, int sessionId) {
        Session s = get(env, sessionId);
        if (s == null) throw new IllegalArgumentException("unknown agent session #" + sessionId);
        Env sys = system(env);
        List<Integer> ids = sys.search(AgentDefs.MESSAGE,
                Query.of().domain(List.of(List.of("session_id", "=", sessionId))));
        Map<String, Object> out = new LinkedHashMap<>(s.row());
        out.put("messages", sys.read(AgentDefs.MESSAGE, ids, List.of()));
        return out;
    }

    private StepResult failStep(Env sys, int sessionId, Session s, Throwable failure, int sequence)
            throws Exception {
        String output = safeMessage(failure);
        append(sys, sessionId, s.runId(), "assistant", "error: " + output, null, null, sequence);
        return finishStep(sys, s, "error", output, List.of(), true);
    }

    private StepResult finishStep(Env sys, Session s, String state, String output,
                                  List<Map<String, Object>> steps, boolean rolledBack) throws Exception {
        return finishStep(sys, s, state, output, steps, rolledBack,
                s.iterationCount(), s.contextBudgetUsed(), "awaiting_human".equals(state));
    }

    private StepResult finishStep(Env sys, Session s, String state, String output,
                                  List<Map<String, Object>> steps, boolean rolledBack,
                                  int iterations, int context, boolean keepPending) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", state);
        vals.put("output", output == null ? "" : bounded(output));
        vals.put("iteration_count", iterations);
        vals.put("context_budget_used", context);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        vals.put("rolled_back", rolledBack);
        if (!keepPending) vals.put("pending_tool_call", null);
        if ("error".equals(state) || "paused".equals(state)) vals.put("error", bounded(output));
        sys.write(AgentDefs.SESSION, List.of(s.id()), vals);
        syncRun(sys, s.id(), state, output, "error".equals(state) ? bounded(output) : null);
        return new StepResult(s.id(), state, output == null ? "" : output, iterations,
                List.copyOf(steps), false);
    }

    private static void syncRun(Env sys, int sessionId, String state, String output, Object error)
            throws Exception {
        Session s = readSession(sys, sessionId);
        if (s == null || s.runId() <= 0) return;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", state);
        vals.put("iterations", s.iterationCount());
        if (output != null) vals.put("output", bounded(output));
        vals.put("error", error == null ? null : bounded(String.valueOf(error)));
        sys.write(AgentDefs.RUN, List.of(s.runId()), vals);
    }

    /** Carries owning session identity to tools without changing their payload contract. */
    private static Env toolContext(Env env, Session s, int sessionId) {
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("agent_session_id", sessionId);
        if (s.runId() > 0) ctx.put("agent_run_id", s.runId());
        if (s.uid() > 0) ctx.put("agent_uid", s.uid());
        Object onBehalf = s.row().get("on_behalf_of_uid");
        if (onBehalf instanceof Number n && n.intValue() > 0)
            ctx.put("agent_on_behalf_of_uid", n.intValue());
        Object role = s.row().get("role");
        if (role != null && !String.valueOf(role).isBlank())
            ctx.put("agent_role", String.valueOf(role));
        return env.withContext(ctx);
    }

    private static String executeTool(Env env, ToolRegistry tools, String name, String args,
                                      List<Map<String, Object>> steps) {
        try {
            String result = bounded(Json.stringify(tools.execute(env, name, args)));
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("tool", name);
            step.put("arguments", args == null ? "{}" : args);
            step.put("result", result);
            steps.add(step);
            return result;
        } catch (Exception e) {
            String result = bounded(Json.stringify(Map.of("error", safeMessage(e))));
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("tool", name);
            step.put("arguments", args == null ? "{}" : args);
            step.put("result", result);
            steps.add(step);
            return result;
        }
    }

    /** R48: persists a reasoning conclusion and evidence alongside the durable transcript. */
    private static void recordReasoning(Env sys, int sessionId, int runId, String tool,
                                        String result) {
        if (!ToolRegistry.REASONING_TOOLS.contains(tool)) return;
        try {
            Map<String, Object> parsed = Json.object(result);
            RuleSnapshotService.recordReasoning(sys, sessionId, runId, tool, parsed);
        } catch (Exception ignored) {
            // Reasoning is auxiliary and never aborts the business step.
        }
    }

    private static boolean isUnknown(String result) {
        try {
            return Boolean.TRUE.equals(Json.object(result).get("unknown"));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void checkPendingAcl(Env env, Session s) {
        Map<String, Object> pending = s.pendingToolCall();
        if (pending == null) return;
        String name = str(pending.get("name"));
        String mode = switch (name == null ? "" : name) {
            case "create" -> "create";
            case "write" -> "write";
            case "unlink" -> "unlink";
            default -> null;
        };
        if (mode == null) return;
        try {
            Map<String, Object> args = Json.object(str(pending.get("arguments_json")));
            Object model = args.get("model");
            if (model != null) env.checkAccess(String.valueOf(model), mode);
        } catch (IllegalArgumentException ignored) {
            // Unparseable pending arguments are validated again when the tool executes.
        } catch (Exception e) {
            throw new IllegalStateException("human approval ACL denied", e);
        }
    }

    private static void append(Env sys, int sessionId, int runId, String role, String content,
                               String toolName, String toolCallId, int sequence) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("run_id", runId);
        vals.put("session_id", sessionId);
        vals.put("role", role);
        vals.put("content", bounded(content == null ? "" : content));
        vals.put("sequence", sequence);
        if (toolName != null) vals.put("tool_name", toolName);
        if (toolCallId != null) vals.put("tool_call_id", toolCallId);
        sys.create(AgentDefs.MESSAGE, vals);
    }

    private static int nextSequence(Env sys, int sessionId) {
        List<Integer> ids = sys.search(AgentDefs.MESSAGE,
                Query.of().domain(List.of(List.of("session_id", "=", sessionId))));
        int max = 0;
        for (Map<String, Object> row : sys.read(AgentDefs.MESSAGE, ids, List.of("sequence"))) {
            Object raw = row.get("sequence");
            if (raw instanceof Number n) max = Math.max(max, n.intValue());
        }
        return max + 1;
    }

    private static List<ModelProvider.Message> rebuildMessages(Env sys, int sessionId) {
        List<Integer> ids = sys.search(AgentDefs.MESSAGE,
                Query.of().domain(List.of(List.of("session_id", "=", sessionId))));
        List<Map<String, Object>> rows = new ArrayList<>(sys.read(AgentDefs.MESSAGE, ids, List.of()));
        rows.sort(Comparator.comparingInt(r -> num(r.get("sequence"))));
        List<ModelProvider.Message> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String role = str(row.get("role"));
            String content = str(row.get("content"));
            switch (role == null ? "" : role) {
                case "system" -> { }
                case "human" -> out.add(new ModelProvider.Message("user", content));
                case "tool" -> out.add(new ModelProvider.Message("tool", content,
                        str(row.get("tool_call_id")), List.of()));
                case "assistant" -> out.add(new ModelProvider.Message("assistant", content,
                        null, parseToolCalls(content)));
                default -> out.add(new ModelProvider.Message(role == null ? "user" : role, content));
            }
        }
        return out;
    }

    private static List<ModelProvider.ToolCall> parseToolCalls(String content) {
        if (content == null || !content.trim().startsWith("[")) return List.of();
        try {
            Object parsed = Json.parse(content);
            if (!(parsed instanceof List<?> list)) return List.of();
            List<ModelProvider.ToolCall> out = new ArrayList<>();
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) continue;
                Object name = m.get("name");
                if (name == null) continue;
                out.add(new ModelProvider.ToolCall(str(m.get("id")), String.valueOf(name),
                        str(m.get("argumentsJson"))));
            }
            return List.copyOf(out);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static int contextChars(List<ModelProvider.Message> messages) {
        int total = 0;
        for (ModelProvider.Message m : messages)
            total += (m.content() == null ? 0 : m.content().length());
        return total;
    }

    private static Map<String, Object> clearPending() {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("pending_tool_call", null);
        return vals;
    }

    private ToolRegistry toolsFor(jodoo.core.meta.Registry reg) {
        return allowedTools == null ? new ToolRegistry(reg) : new ToolRegistry(reg, allowedTools);
    }

    private static Env system(Env env) {
        return new Env(env.reg, env.store);
    }

    private static Session readSession(Env env, int sessionId) {
        Map<String, Object> row = env.store.get(AgentDefs.SESSION, sessionId);
        return row == null ? null : new Session(sessionId, row);
    }

    private static String safeMessage(Throwable e) {
        String raw = e == null || e.getMessage() == null ? e == null ? "error" : e.getClass().getSimpleName()
                : String.valueOf(e.getMessage());
        String redacted = raw.replaceAll("(?i)(api[_-]?key|authorization|bearer|token)\\s*[:=]?\\s*\\S+",
                "[redacted]");
        return bounded(redacted.length() > 512 ? redacted.substring(0, 512) : redacted);
    }

    private static String bounded(String value) {
        if (value == null) return "null";
        return value.length() <= MAX_TOOL_OUTPUT ? value
                : value.substring(0, MAX_TOOL_OUTPUT) + "...[truncated]";
    }

    private static String boundedSystemPrompt(String value) {
        return value.length() <= 16_384 ? value : value.substring(0, 16_384) + "...[truncated]";
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) { return o instanceof Number n ? n.intValue() : 0; }
    private static long numLong(Object o) { return o instanceof Number n ? n.longValue() : 0L; }
}
