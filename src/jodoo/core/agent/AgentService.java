package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.orm.Env;

import java.util.Map;

/** Facade for starting and inspecting agent runs; disabled by default. */
public final class AgentService {
    private AgentService() {}

    public static ModelProvider provider(ServerConfig config) {
        if (config == null || !config.aiEnabled())
            throw new IllegalArgumentException("ai.enabled=false: agent runtime is disabled");
        return new OpenAiModelProvider(config.aiEndpoint(), config.aiModel(),
                config.aiApiKey(), config.aiTimeoutMillis());
    }

    public static AgentLoop.Result start(Env env, String prompt, ServerConfig config) throws Exception {
        return run(env, prompt, provider(config), config.aiMaxIterations(), config.aiTimeoutMillis());
    }

    public static AgentLoop.Result run(Env env, String prompt, ModelProvider provider,
                                       int maxIterations, long timeoutMillis) throws Exception {
        return AgentLoop.run(env, prompt, provider, new ToolRegistry(env.reg),
                maxIterations, timeoutMillis);
    }

    public static Map<String, Object> inspect(Env env, int runId) {
        return AgentLoop.inspect(env, runId);
    }
}
