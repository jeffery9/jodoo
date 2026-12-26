package jodoo.core.meta;

import java.util.regex.Pattern;

/**
 * Immutable declaration of an AI model-provider factory contributed by an
 * installed addon, pinned to a {@link Registry} generation.
 *
 * <p>The factory is untyped so {@code meta} stays free of {@code agent} and
 * {@code config} imports; the typed {@code agent} bridge adapts it to a
 * {@code ServerConfig} and validates that the result is a real provider.</p>
 */
public record AiProviderSpec(String name, Factory factory) {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    /** Untyped creation SPI; implementations receive a {@code ServerConfig}. */
    @FunctionalInterface
    public interface Factory {
        Object create(Object config) throws Exception;
    }

    public AiProviderSpec {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid AI provider name: " + name);
        if (factory == null)
            throw new IllegalArgumentException("AI provider factory is required: " + name);
    }
}
