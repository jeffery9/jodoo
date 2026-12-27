package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generation-scoped agent skill facade. A skill is an addon-contributed bundle of
 * bounded instructions, a non-empty tool allowlist and an optional named model
 * provider. Skills are pinned to the caller's immutable {@code Registry}, every
 * referenced tool is validated against the generation's {@link ToolRegistry}
 * before a run, and business tools still execute on the caller's {@code Env}
 * with the caller's ACL and transaction (no {@code sudo()}).
 */
public final class AgentSkillService {
    private AgentSkillService() {}

    /** Safe deterministic skill descriptors for the caller's generation. */
    public static List<Map<String, Object>> list(Env env) {
        requireEnv(env);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiSkillSpec spec : env.reg.ai.skills()) out.add(descriptor(spec, false));
        return List.copyOf(out);
    }

    /** Returns one skill descriptor including its declared instructions. */
    public static Map<String, Object> describe(Env env, String name) {
        return descriptor(require(env, name), true);
    }

    /** Resolves a declared skill by exact name in the caller's pinned generation. */
    public static AiSkillSpec require(Env env, String name) {
        requireEnv(env);
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("AI skill name is required");
        AiSkillSpec spec = env.reg.ai.skill(name);
        if (spec == null) throw new IllegalArgumentException("unknown AI skill: " + name);
        return spec;
    }

    /** Validates that every tool declared by a skill exists in the generation's tool registry. */
    public static AiSkillSpec requireRunnable(Env env, String name) {
        AiSkillSpec skill = require(env, name);
        Set<String> available = new ToolRegistry(env.reg).names();
        for (String tool : skill.allowedTools())
            if (!available.contains(tool))
                throw new IllegalArgumentException("AI skill " + skill.name()
                        + " references unknown tool: " + tool);
        return skill;
    }

    /** Runs a skill resolving its declared provider or the generation's first provider. */
    public static AgentLoop.Result start(Env env, String skillName, String prompt,
                                         ServerConfig config) throws Exception {
        AiSkillSpec skill = requireRunnable(env, skillName);
        ModelProvider provider = skill.providerName() == null
                ? AgentService.provider(env, config)
                : AgentService.provider(env, config, skill.providerName());
        return runSkill(env, skill, prompt, provider, config.aiMaxIterations(),
                config.aiTimeoutMillis());
    }

    /** Runs a skill with an injected provider; still validates the skill and its tools. */
    public static AgentLoop.Result run(Env env, String skillName, String prompt,
                                       ModelProvider provider, int maxIterations,
                                       long timeoutMillis) throws Exception {
        return runSkill(env, requireRunnable(env, skillName), prompt, provider,
                maxIterations, timeoutMillis);
    }

    /** Composes the bounded base prompt with the skill name, description and instructions. */
    public static String systemPrompt(AiSkillSpec skill) {
        if (skill == null) throw new IllegalArgumentException("AI skill is required");
        return AgentLoop.SYSTEM + "\n\nSkill " + skill.name() + ": " + skill.description()
                + "\n" + skill.instructions();
    }

    private static AgentLoop.Result runSkill(Env env, AiSkillSpec skill, String prompt,
                                             ModelProvider provider, int maxIterations,
                                             long timeoutMillis) throws Exception {
        if (provider == null) throw new IllegalArgumentException("AI skill provider is required");
        ToolRegistry tools = new ToolRegistry(env.reg, Set.copyOf(skill.allowedTools()));
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("skill", skill.name());
        attributes.put("system_prompt", systemPrompt(skill));
        return AgentLoop.run(env, prompt, provider, tools, maxIterations, timeoutMillis,
                attributes);
    }

    private static Map<String, Object> descriptor(AiSkillSpec spec, boolean includeInstructions) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", spec.name());
        out.put("description", spec.description());
        out.put("allowed_tools", spec.allowedTools());
        if (spec.providerName() != null) out.put("provider", spec.providerName());
        if (includeInstructions) out.put("instructions", spec.instructions());
        return out;
    }

    private static void requireEnv(Env env) {
        if (env == null || env.reg == null)
            throw new IllegalArgumentException("env is required");
    }
}
