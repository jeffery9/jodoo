package jodoo.core.agent;

import jodoo.core.config.ServerConfig;
import jodoo.core.meta.AiProviderSpec;

/**
 * Typed bridge for an {@link AiProviderSpec.Factory} contributed by an addon.
 * Addons implement the typed method; the untyped SPI keeps {@code meta} free of
 * {@code agent} and {@code config} imports.
 */
@FunctionalInterface
public interface AiProvider extends AiProviderSpec.Factory {
    ModelProvider create(ServerConfig config) throws Exception;

    @Override
    default Object create(Object config) throws Exception {
        if (!(config instanceof ServerConfig cfg))
            throw new IllegalArgumentException("AI provider requires a ServerConfig");
        return create(cfg);
    }
}
