package jodoo.addons.ai_demo.models;

import jodoo.core.agent.AiProvider;
import jodoo.core.agent.AiTool;
import jodoo.core.agent.ModelProvider;
import jodoo.core.meta.AiProviderSpec;
import jodoo.core.meta.AiToolSpec;
import jodoo.core.module.AddonCode;
import jodoo.core.orm.Query;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Example of an addon extending the built-in agent runtime through the
 * generation-scoped AI SPI. Declared under {@code code} in manifest.toml and
 * published by the ordinary ModuleManager lifecycle.
 *
 * <p>No model declarations are needed: tools execute on the caller's Env and the
 * provider factory only returns a ModelProvider, so neither bypasses ACLs,
 * transactions or the bounded agent loop.</p>
 */
public final class AiDemoModels implements AddonCode {
    @Override
    public String addon() { return "ai_demo"; }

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

    private static ModelProvider scriptedProvider() {
        return (system, messages, tools) -> {
            boolean toolResultSeen = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (toolResultSeen) return ModelProvider.text("addon provider done");
            return new ModelProvider.Reply("", List.of(
                    new ModelProvider.ToolCall("call-1", "partner_count", "{}")));
        };
    }
}
