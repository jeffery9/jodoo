package jodoo.addons.ai.models;

import jodoo.core.meta.AiAgentSpec;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.meta.Call;
import jodoo.core.orm.Env;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Validation and CRUD-layer hooks for {@code ai.agent} and
 * {@code ai.agent.skill}. Records are validated against the same
 * {@link AiSkillSpec} / {@link AiAgentSpec} contracts used by the generation
 * AI SPI, then delegated to the base ORM layer through {@link Call#superWith}.
 */
public final class AiConfigService {
    private static final List<String> SKILL_FIELDS = List.of("name", "description",
            "instructions", "allowed_tools", "provider_name");
    private static final List<String> AGENT_FIELDS = List.of("name", "description",
            "message_kind", "domain", "model", "xmlid", "allowed_tools", "provider_name",
            "handoff_policy");

    private AiConfigService() {}

    public static Object createSkill(Call call, Object... args) throws Exception {
        Env env = Env.of(call.env);
        Map<String, Object> vals = call.vals();
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : SKILL_FIELDS) row.put(field, vals.get(field));
        validateSkill(env, row, 0);
        return call.superWith(vals);
    }

    public static Object writeSkill(Call call, Object... args) throws Exception {
        Env env = Env.of(call.env);
        Map<String, Object> vals = call.vals();
        if (vals.isEmpty()) return call.invokeSuper(args);
        for (int id : call.ids) validateSkill(env, merged(env, AiDefs.AGENT_SKILL, id, vals, SKILL_FIELDS), id);
        return call.superWith(vals);
    }

    public static Object createAgent(Call call, Object... args) throws Exception {
        Env env = Env.of(call.env);
        Map<String, Object> vals = call.vals();
        Map<String, Object> row = new LinkedHashMap<>();
        for (String field : AGENT_FIELDS) row.put(field, vals.get(field));
        validateAgent(env, row, 0);
        return call.superWith(vals);
    }

    public static Object writeAgent(Call call, Object... args) throws Exception {
        Env env = Env.of(call.env);
        Map<String, Object> vals = call.vals();
        if (vals.isEmpty()) return call.invokeSuper(args);
        for (int id : call.ids)
            validateAgent(env, merged(env, AiDefs.AGENT, id, vals, AGENT_FIELDS), id);
        return call.superWith(vals);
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
