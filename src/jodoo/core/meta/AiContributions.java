package jodoo.core.meta;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Immutable, generation-scoped set of addon AI tools, provider factories and agent roles. */
public record AiContributions(List<AiToolSpec> tools, List<AiProviderSpec> providers,
                              List<AiAgentSpec> roles) {
    public static final AiContributions EMPTY = new AiContributions(List.of(), List.of(), List.of());

    public AiContributions(List<AiToolSpec> tools, List<AiProviderSpec> providers) {
        this(tools, providers, List.of());
    }

    public AiContributions {
        List<AiToolSpec> declaredTools = tools == null ? List.of() : tools;
        List<AiProviderSpec> declaredProviders = providers == null ? List.of() : providers;
        List<AiAgentSpec> declaredRoles = roles == null ? List.of() : roles;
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
        Set<String> seenRoles = new HashSet<>();
        for (AiAgentSpec spec : declaredRoles) {
            if (spec == null) throw new IllegalArgumentException("AI agent role spec is required");
            if (!seenRoles.add(spec.name()))
                throw new IllegalArgumentException("duplicate AI agent role: " + spec.name());
        }
        tools = List.copyOf(declaredTools);
        providers = List.copyOf(declaredProviders);
        roles = List.copyOf(declaredRoles);
    }

    public AiToolSpec tool(String name) {
        for (AiToolSpec spec : tools) if (spec.name().equals(name)) return spec;
        return null;
    }

    public AiProviderSpec provider(String name) {
        for (AiProviderSpec spec : providers) if (spec.name().equals(name)) return spec;
        return null;
    }

    public AiAgentSpec role(String name) {
        for (AiAgentSpec spec : roles) if (spec.name().equals(name)) return spec;
        return null;
    }
}
