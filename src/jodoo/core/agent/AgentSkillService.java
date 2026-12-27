package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generation-scoped agent skill facade. A skill is an addon-contributed bundle of
 * bounded instructions, a non-empty tool allowlist and an optional named model
 * provider, optionally backed by an active {@code ai.agent.skill} management
 * record published by an installed addon. Skills are pinned to the caller's
 * immutable {@code Registry} plus the installed addon models, every referenced
 * tool is validated against the generation's {@link ToolRegistry} before a run,
 * and business tools still execute on the caller's {@code Env} with the caller's
 * ACL and transaction (no {@code sudo()}).
 */
public final class AgentSkillService {
    private static final String SKILL_MODEL = "ai.agent.skill";
    private static final List<String> STORED_SKILL_FIELDS = List.of("name", "description",
            "instructions", "allowed_tools", "provider_name");

    private AgentSkillService() {}

    /** Safe deterministic skill descriptors for the caller's generation and active stored skills. */
    public static List<Map<String, Object>> list(Env env) {
        requireEnv(env);
        List<Map<String, Object>> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (AiSkillSpec spec : env.reg.ai.skills()) {
            if (!seen.add(spec.name())) continue;
            out.add(descriptor(spec, false));
        }
        for (AiSkillSpec spec : storedSkills(env)) {
            if (!seen.add(spec.name())) continue;
            out.add(descriptor(spec, false));
        }
        return List.copyOf(out);
    }

    /** Returns one skill descriptor including its declared instructions. */
    public static Map<String, Object> describe(Env env, String name) {
        return descriptor(require(env, name), true);
    }

    /** Resolves a declared skill by exact name in the caller's pinned generation or active stored skills. */
    public static AiSkillSpec require(Env env, String name) {
        requireEnv(env);
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("AI skill name is required");
        AiSkillSpec spec = env.reg.ai.skill(name);
        if (spec != null) return spec;
        for (AiSkillSpec stored : storedSkills(env))
            if (stored.name().equals(name)) return stored;
        throw new IllegalArgumentException("unknown AI skill: " + name);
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

    private static List<AiSkillSpec> storedSkills(Env env) {
        if (env == null || env.reg == null || env.reg.model(SKILL_MODEL) == null)
            return List.of();
        Env sys = env.sudo();
        List<Integer> ids = new ArrayList<>
                (sys.search(SKILL_MODEL, List.of(List.of("active", "=", true))));
        ids.sort(Integer::compareTo);
        List<AiSkillSpec> out = new ArrayList<>();
        for (int id : ids) {
            List<Map<String, Object>> rows = sys.read(SKILL_MODEL, List.of(id), STORED_SKILL_FIELDS);
            if (rows.isEmpty()) continue;
            try {
                Map<String, Object> row = rows.get(0);
                out.add(new AiSkillSpec(str(row.get("name")), str(row.get("description")),
                        str(row.get("instructions")), parseTools(row.get("allowed_tools")),
                        str(row.get("provider_name"))));
            } catch (RuntimeException ignored) {
                // Malformed stored skills fail closed: omitted from listing and lookup.
            }
        }
        return List.copyOf(out);
    }

    private static List<String> parseTools(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof Collection<?> values) {
            for (Object value : values)
                if (value != null) out.add(String.valueOf(value).trim());
            return out;
        }
        if (raw == null) return out;
        for (String part : String.valueOf(raw).split("[,\\r\\n]+")) {
            String tool = part.trim();
            if (!tool.isEmpty()) out.add(tool);
        }
        return out;
    }

    private static String str(Object raw) {
        return raw == null ? null : String.valueOf(raw);
    }

    private static void requireEnv(Env env) {
        if (env == null || env.reg == null)
            throw new IllegalArgumentException("env is required");
    }
}
