package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.integration.Neutralization;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiContributions;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Facade for starting and inspecting agent runs; disabled by default. */
public final class AgentService {
    private AgentService() {}

    /** Built-in OpenAI-compatible provider, used when no addon provider is registered. */
    public static ModelProvider provider(ServerConfig config) {
        requireEnabled(config);
        return new OpenAiModelProvider(config.aiEndpoint(), config.aiModel(),
                config.aiApiKey(), config.aiTimeoutMillis());
    }

    /** Resolves the provider published by the caller's pinned registry generation. */
    public static ModelProvider provider(Env env, ServerConfig config) {
        if (env == null) throw new IllegalArgumentException("env is required");
        Neutralization.assertEgressAllowed(env, "ai.provider");
        return provider(env.reg, config);
    }

    /** Resolves the first addon provider of the generation, or falls back to the built-in one. */
    public static ModelProvider provider(Registry reg, ServerConfig config) {
        return provider(reg, config, null);
    }

    /** Resolves a named addon provider through the caller's Env egress gate. */
    public static ModelProvider provider(Env env, ServerConfig config, String name) {
        if (env == null) throw new IllegalArgumentException("env is required");
        Neutralization.assertEgressAllowed(env, "ai.provider");
        return provider(env.reg, config, name);
    }

    /**
     * Resolves a named addon provider of the generation. A {@code null} name selects
     * the first provider in addon install order; with no registered providers the
     * built-in OpenAI-compatible provider is used.
     */
    public static ModelProvider provider(Registry reg, ServerConfig config, String name) {
        requireEnabled(config);
        AiContributions ai = reg == null ? AiContributions.EMPTY : reg.ai;
        if (ai.providers().isEmpty()) {
            if (name != null) throw new IllegalArgumentException("unknown AI provider: " + name);
            return provider(config);
        }
        AiProviderSpec spec = name == null ? ai.providers().get(0) : ai.provider(name);
        if (spec == null) throw new IllegalArgumentException("unknown AI provider: " + name);
        Object created;
        try {
            created = spec.factory().create(config);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "AI provider " + spec.name() + " failed to initialize", e);
        }
        if (!(created instanceof ModelProvider resolved))
            throw new IllegalArgumentException(
                    "AI provider must return a ModelProvider: " + spec.name());
        return resolved;
    }

    public static AgentLoop.Result start(Env env, String prompt, ServerConfig config) throws Exception {
        return run(env, prompt, provider(env, config),
                config.aiMaxIterations(), config.aiTimeoutMillis());
    }

    public static AgentLoop.Result start(Env env, String prompt, ServerConfig config,
                                        String providerName) throws Exception {
        return run(env, prompt, provider(env, config, providerName),
                config.aiMaxIterations(), config.aiTimeoutMillis());
    }

    /** Runs the declared addon skill with its allowed tools and composed system prompt. */
    public static AgentLoop.Result startSkill(Env env, String skillName, String prompt,
                                              ServerConfig config) throws Exception {
        return AgentSkillService.start(env, skillName, prompt, config);
    }

    /** Runs a declared addon skill with an injected provider. */
    public static AgentLoop.Result runSkill(Env env, String skillName, String prompt,
                                            ModelProvider provider, int maxIterations,
                                            long timeoutMillis) throws Exception {
        return AgentSkillService.run(env, skillName, prompt, provider,
                maxIterations, timeoutMillis);
    }

    public static AgentLoop.Result run(Env env, String prompt, ModelProvider provider,
                                       int maxIterations, long timeoutMillis) throws Exception {
        return AgentLoop.run(env, prompt, provider, new ToolRegistry(env.reg),
                maxIterations, timeoutMillis);
    }

    public static Map<String, Object> inspect(Env env, int runId) {
        return AgentLoop.inspect(env, runId);
    }

    /** R46: durable session service resolving the provider pinned on each session. */
    public static AgentSessionService sessionService(ServerConfig config) {
        return new AgentSessionService((env, session) ->
                provider(env.reg, config, session.providerName()));
    }

    /**
     * R49 host worker: session service for one objective, applying the declared role's
     * tool subset and the objective's bounded {@code auto_approve_tools} set.
     */
    public static AgentSessionService objectiveSessionService(Env env, Map<String, Object> objective,
                                                              ServerConfig config) {
        AgentSessionService base = sessionService(config);
        Object rawRole = objective == null ? null : objective.get("agent");
        String role = rawRole == null ? null : String.valueOf(rawRole);
        AiAgentSpec spec = role == null ? null : AgentRoleService.role(env, role);
        if (spec != null) base = base.withAllowedTools(Set.copyOf(spec.allowedTools()));
        return base.withAutoApproveTools(autoApproveTools(
                objective == null ? null : objective.get("auto_approve_tools")));
    }

    private static Set<String> autoApproveTools(Object raw) {
        if (raw == null) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String part : String.valueOf(raw).split(",")) {
            String name = part.trim();
            if (!name.isEmpty()) out.add(name);
        }
        return Set.copyOf(out);
    }

    public static AgentSessionService.Session startSession(Env env, String prompt,
                                                           ServerConfig config, String owner,
                                                           long now) throws Exception {
        return sessionService(config).create(env, prompt, config.aiMaxIterations(),
                config.aiTimeoutMillis(), owner, now);
    }

    public static AgentSessionService.StepResult advance(Env env, int sessionId,
                                                         ServerConfig config, String owner,
                                                         long now) throws Exception {
        return sessionService(config).advance(env, sessionId, owner, now, 30_000L);
    }

    public static Map<String, Object> handoff(Env env, int sessionId, ServerConfig config,
                                              String decision, String content) throws Exception {
        return sessionService(config).handoff(env, sessionId, decision, content);
    }

    public static Map<String, Object> inspectSession(Env env, int sessionId) {
        return new AgentSessionService((e, s) -> null).inspect(env, sessionId);
    }

    private static void requireEnabled(ServerConfig config) {
        if (config == null || !config.aiEnabled())
            throw new IllegalArgumentException("ai.enabled=false: agent runtime is disabled");
    }
}
