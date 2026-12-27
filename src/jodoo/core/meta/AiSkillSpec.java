package jodoo.core.meta;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable declaration of an agent skill contributed by an installed addon,
 * pinned to a {@link Registry} generation. A skill bundles bounded static
 * instructions with a non-empty tool allowlist and an optional named provider;
 * execution validates every declared tool against the generation's tool
 * registry, composes the instructions into the system prompt and runs the
 * allowlisted tools on the caller's {@code Env}. This type lives in {@code meta}
 * so it stays neutral and never imports {@code agent}, {@code orm} or {@code config}.
 */
public record AiSkillSpec(String name, String description, String instructions,
                          List<String> allowedTools, String providerName) {
    public static final int MAX_DESCRIPTION = 256;
    public static final int MAX_INSTRUCTIONS = 8_192;
    private static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_.-]{0,39}$");
    private static final Pattern TOOL = Pattern.compile("^[a-z][a-z0-9_]*$");
    private static final Pattern PROVIDER = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");

    public AiSkillSpec(String name, String description, String instructions,
                       List<String> allowedTools) {
        this(name, description, instructions, allowedTools, null);
    }

    public AiSkillSpec {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid AI skill name: " + name);
        if (description == null || description.isBlank() || description.length() > MAX_DESCRIPTION)
            throw new IllegalArgumentException("AI skill description is required");
        if (instructions == null || instructions.isBlank()
                || instructions.length() > MAX_INSTRUCTIONS)
            throw new IllegalArgumentException("AI skill instructions are required");
        if (allowedTools == null || allowedTools.isEmpty())
            throw new IllegalArgumentException("AI skill allowedTools must be non-empty");
        Set<String> unique = new LinkedHashSet<>();
        for (String tool : allowedTools) {
            if (tool == null || !TOOL.matcher(tool).matches())
                throw new IllegalArgumentException("invalid AI skill tool name: " + tool);
            unique.add(tool);
        }
        allowedTools = List.copyOf(unique);
        if (providerName != null && providerName.isBlank()) providerName = null;
        if (providerName != null && !PROVIDER.matcher(providerName).matches())
            throw new IllegalArgumentException("invalid AI skill provider name: " + providerName);
    }
}
