package jodoo.core.agent;

import jodoo.core.meta.AiToolSpec;
import jodoo.core.orm.Env;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Typed bridge for an {@link AiToolSpec.Handler} contributed by an addon.
 * Addons implement the typed method; the untyped SPI keeps {@code meta} free of
 * {@code orm} imports. Execution always receives the caller's {@link Env}.
 */
@FunctionalInterface
public interface AiTool extends AiToolSpec.Handler {
    Object execute(Env env, Map<String, Object> args) throws Exception;

    @Override
    default Object execute(Object env, Object args) throws Exception {
        if (!(env instanceof Env caller))
            throw new IllegalArgumentException("AI tool requires an Env");
        if (!(args instanceof Map<?, ?> raw))
            throw new IllegalArgumentException("AI tool requires an argument map");
        Map<String, Object> typed = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet())
            typed.put(String.valueOf(e.getKey()), e.getValue());
        return execute(caller, typed);
    }
}
