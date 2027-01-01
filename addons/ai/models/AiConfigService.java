package jodoo.addons.ai.models;

import jodoo.addons.ai.models.AiDefs;
import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiProviderConfig;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validation and CRUD-layer hooks for {@code ai.agent}, {@code ai.agent.skill}
 * and {@code ai.provider}. Records are validated against the same
 * {@link AiSkillSpec} / {@link AiAgentSpec} / {@link AiProviderConfig}
 * contracts used by the generation AI SPI before the JDM model class CRUD
 * layer delegates to the base ORM through {@code invokeSuper}.
 */
public final class AiConfigService {
    private static final List<String> SKILL_FIELDS = List.of("name", "description",
            "instructions", "allowed_tools", "provider_name");
    private static final List<String> AGENT_FIELDS = List.of("name", "description",
            "message_kind", "domain", "model", "xmlid", "allowed_tools", "provider_name",
            "handoff_policy");
    private static final List<String> PROVIDER_FIELDS = List.of("name", "description", "url",
            "model", "timeout_millis");

    private AiConfigService() {}

    /** Validates skill values and returns the values to pass to the base create layer. */
    public static Map<String, Object> createSkill(Env env, Map<String, Object> vals) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : SKILL_FIELDS) row.put(field, vals.get(field));
        validateSkill(env, row, 0);
        return vals;
    }

    /** Validates skill updates and returns the values to pass to the base write layer. */
    public static Map<String, Object> writeSkill(Env env, List<Integer> ids,
                                                  Map<String, Object> vals) {
        if (!vals.isEmpty())
            for (int id : ids)
                validateSkill(env, merged(env, AiDefs.AGENT_SKILL, id, vals, SKILL_FIELDS), id);
        return vals;
    }

    /** Validates agent values and returns the values to pass to the base create layer. */
    public static Map<String, Object> createAgent(Env env, Map<String, Object> vals) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : AGENT_FIELDS) row.put(field, vals.get(field));
        validateAgent(env, row, 0);
        return vals;
    }

    /** Validates agent updates and returns the values to pass to the base write layer. */
    public static Map<String, Object> writeAgent(Env env, List<Integer> ids,
                                                  Map<String, Object> vals) {
        if (!vals.isEmpty())
            for (int id : ids)
                validateAgent(env, merged(env, AiDefs.AGENT, id, vals, AGENT_FIELDS), id);
        return vals;
    }

    /** Normalizes and validates provider values for the base create layer. */
    public static Map<String, Object> createProvider(Env env, Map<String, Object> vals) {
        Map<String, Object> next = normalizeProvider(vals);
        validateProvider(env, next, 0);
        return next;
    }

    /** Normalizes and validates provider updates for the base write layer. */
    public static Map<String, Object> writeProvider(Env env, List<Integer> ids,
                                                     Map<String, Object> vals) {
        Map<String, Object> next = normalizeProvider(vals);
        if (!next.isEmpty())
            for (int id : ids) {
                Map<String, Object> row = merged(env, AiDefs.PROVIDER, id, next, PROVIDER_FIELDS);
                if (!next.containsKey("access_token"))
                    row.put("access_token", env.sudo().read(AiDefs.PROVIDER, id, "access_token"));
                validateProvider(env, row, id);
            }
        return next;
    }

    /** Trims or defaults validated provider text fields before validation and persistence. */
    private static Map<String, Object> normalizeProvider(Map<String, Object> vals) {
        Map<String, Object> out = new LinkedHashMap<>(vals);
        if (out.containsKey("description")) {
            String description = str(out.get("description"));
            if (description != null && description.isBlank()) out.put("description", null);
        }
        if (out.containsKey("url") && out.get("url") instanceof String url)
            out.put("url", url.trim());
        if (out.containsKey("model")) {
            String model = out.get("model") == null ? null : String.valueOf(out.get("model")).trim();
            out.put("model", model == null || model.isEmpty() ? "default" : model);
        }
        if (out.containsKey("access_token")) {
            String token = out.get("access_token") == null ? null
                    : String.valueOf(out.get("access_token")).trim();
            out.put("access_token", token == null || token.isEmpty() ? null : token);
        }
        if (out.get("timeout_millis") != null)
            out.put("timeout_millis", timeoutMillis(out.get("timeout_millis")));
        return out;
    }

    private static Map<String, Object> merged(Env env, String model, int id,
                                               Map<String, Object> vals, List<String> fields) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : fields) row.put(field, env.read(model, id, field));
        for (String field : fields)
            if (vals.containsKey(field)) row.put(field, vals.get(field));
        return row;
    }

    private static void validateSkill(Env env, Map<String, Object> row, int excludeId) {
        AiSkillSpec spec = new AiSkillSpec(str(row.get("name")), str(row.get("description")),
                str(row.get("instructions")), parseTools(row.get("allowed_tools")),
                str(row.get("provider_name")));
        if (env.reg.ai.skill(spec.name()) != null)
            throw new IllegalArgumentException("AI skill already declared by an addon: " + spec.name());
        ensureUniqueName(env, AiDefs.AGENT_SKILL, spec.name(), excludeId, "AI skill");
    }

    private static void validateAgent(Env env, Map<String, Object> row, int excludeId) {
        String messageKind = str(row.get("message_kind"));
        if (messageKind == null || messageKind.isBlank()) messageKind = "task";
        String handoff = str(row.get("handoff_policy"));
        if (handoff == null || handoff.isBlank()) handoff = "human";
        AiAgentSpec spec = new AiAgentSpec(str(row.get("name")), str(row.get("description")),
                messageKind, str(row.get("domain")), str(row.get("model")), str(row.get("xmlid")),
                parseTools(row.get("allowed_tools")), str(row.get("provider_name")), handoff);
        if (env.reg.ai.role(spec.name()) != null)
            throw new IllegalArgumentException("AI agent already declared by an addon: " + spec.name());
        ensureUniqueName(env, AiDefs.AGENT, spec.name(), excludeId, "AI agent");
    }

    private static void validateProvider(Env env, Map<String, Object> row, int excludeId) {
        AiProviderConfig config = new AiProviderConfig(str(row.get("name")),
                str(row.get("description")), str(row.get("url")), str(row.get("model")),
                str(row.get("access_token")), timeoutMillis(row.get("timeout_millis")));
        if (env.reg.ai.provider(config.name()) != null)
            throw new IllegalArgumentException(
                    "AI provider already declared by an addon: " + config.name());
        ensureUniqueName(env, AiDefs.PROVIDER, config.name(), excludeId, "AI provider");
    }

    private static int timeoutMillis(Object raw) {
        if (raw == null) return AiProviderConfig.DEFAULT_TIMEOUT_MILLIS;
        if (raw instanceof Number number) return number.intValue();
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid AI provider timeoutMillis");
        }
    }

    private static void ensureUniqueName(Env env, String model, String name, int excludeId,
                                         String label) {
        List<Object> domain = new ArrayList<>();
        domain.add(List.of("name", "=", name));
        if (excludeId > 0) domain.add(List.of("id", "!=", excludeId));
        if (!env.sudo().search(model, domain).isEmpty())
            throw new IllegalArgumentException("duplicate " + label + ": " + name);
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
}
