package jodoo.core.meta;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Immutable, generation-scoped set of addon AI tools and provider factories. */
public record AiContributions(List<AiToolSpec> tools, List<AiProviderSpec> providers) {
    public static final AiContributions EMPTY = new AiContributions(List.of(), List.of());

    public AiContributions {
        List<AiToolSpec> declaredTools = tools == null ? List.of() : tools;
        List<AiProviderSpec> declaredProviders = providers == null ? List.of() : providers;
        Set<String> seenTools = new HashSet<>();
        for (AiToolSpec spec : declaredTools) {
            if (spec == null) throw new IllegalArgumentException("AI tool spec is required");
            if (!seenTools.add(spec.name()))
                throw new IllegalArgumentException("duplicate AI tool: " + spec.name());
        }
        Set<String> seenProviders = new HashSet<>();
        for (AiProviderSpec spec : declaredProviders) {
            if (spec == null) throw new IllegalArgumentException("AI provider spec is required");
            if (!seenProviders.add(spec.name()))
                throw new IllegalArgumentException("duplicate AI provider: " + spec.name());
        }
        tools = List.copyOf(declaredTools);
        providers = List.copyOf(declaredProviders);
    }

    public AiToolSpec tool(String name) {
        for (AiToolSpec spec : tools) if (spec.name().equals(name)) return spec;
        return null;
    }

    public AiProviderSpec provider(String name) {
        for (AiProviderSpec spec : providers) if (spec.name().equals(name)) return spec;
        return null;
    }
}
