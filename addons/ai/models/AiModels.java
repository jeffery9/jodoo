package jodoo.addons.ai.models;

import jodoo.addons.ai.models.AiDefs;
import jodoo.core.agent.AiProvider;
import jodoo.core.agent.AiTool;
import jodoo.core.agent.ModelProvider;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiSkillSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Production AI addon extending the built-in agent runtime through the
 * generation-scoped AI SPI. Declared under {@code code} in manifest.toml and
 * published by the ordinary ModuleManager lifecycle.
 *
 * <p>Tools execute on the caller's Env and the provider factory only returns a
 * ModelProvider, so neither bypasses ACLs, transactions or the bounded agent
 * loop. Agent definitions, skills and model provider settings are stored as
 * validated addon-owned records, while the shipped partner skills and
 * provider factory remain generation-scoped contributions.</p>
 */
public final class AiModels implements AddonCode {
    @Override
    public String addon() { return "ai"; }

    @Override
    public List<ModelSpec> models() {
        List<ModelSpec> out = new ArrayList<>();
        for (jodoo.core.meta.ModelDef d : AiDefs.defs())
            out.add(new ModelSpec(d.name, d.recName, List.copyOf(d.fields), d.abstractModel));
        return out;
    }

    @Override
    public List<MethodSpec> methods() {
        return List.of(
                new MethodSpec(AiDefs.AGENT, "create",
                        AiConfigService::createAgent),
                new MethodSpec(AiDefs.AGENT, "write",
                        AiConfigService::writeAgent),
                new MethodSpec(AiDefs.AGENT_SKILL, "create",
                        AiConfigService::createSkill),
                new MethodSpec(AiDefs.AGENT_SKILL, "write",
                        AiConfigService::writeSkill),
                new MethodSpec(AiDefs.PROVIDER, "create",
                        AiConfigService::createProvider),
                new MethodSpec(AiDefs.PROVIDER, "write",
                        AiConfigService::writeProvider));
    }

    @Override
    public List<AiToolSpec> aiTools() {
        return List.of(new AiToolSpec("partner_count", "Count accessible partners",
                Map.of("type", "object", "properties", Map.of()), Set.of(),
                (AiTool) (env, args) -> env.search("res.partner", Query.of()).size()));
    }

    @Override
    public List<AiProviderSpec> aiProviders() {
        return List.of(new AiProviderSpec("scripted", (AiProvider) config -> scriptedProvider()));
    }

    @Override
    public List<AiSkillSpec> aiSkills() {
        return List.of(
                new AiSkillSpec("partner_review",
                        "Review accessible partners with a read-only count and summary",
                        "Use partner_count to count accessible partner records. Do not modify data. Return a concise review summary.",
                        List.of("partner_count", "search_read"), "scripted"),
                new AiSkillSpec("partner_summary",
                        "Summarize accessible partners using the configured agent provider",
                        "Use partner_count to summarize the number of accessible partners and return a short answer.",
                        List.of("partner_count")));
    }

    private static ModelProvider scriptedProvider() {
        return (system, messages, tools) -> {
            boolean toolResultSeen = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (toolResultSeen) return ModelProvider.text("addon provider done");
            return new ModelProvider.Reply("", List.of(
                    new ModelProvider.ToolCall("call-1", "partner_count", "{}")));
        };
    }
}
