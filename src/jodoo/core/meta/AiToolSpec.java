package jodoo.core.meta;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Immutable declaration of an AI tool contributed by an installed addon.
 *
 * <p>Declared in {@code meta} so a {@link Registry} generation can pin addon
 * contributions without importing {@code agent} or {@code orm}. The handler is
 * untyped on purpose: the typed {@code agent} bridge adapts it to the caller's
 * {@code Env} and an argument map, exactly as {@link ServerActionHandler} does
 * for IR action contexts.</p>
 */
public record AiToolSpec(String name, String description, Map<String, Object> parameters,
                         Set<String> allowedArgs, Handler handler, boolean pure) {
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

    public AiToolSpec(String name, String description, Map<String, Object> parameters,
                      Set<String> allowedArgs, Handler handler) {
        this(name, description, parameters, allowedArgs, handler, false);
    }

    /** Untyped execution SPI; implementations receive an {@code Env} and an argument {@code Map}. */
    @FunctionalInterface
    public interface Handler {
        Object execute(Object env, Object args) throws Exception;
    }

    public AiToolSpec {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid AI tool name: " + name);
        if (description == null || description.isBlank())
            throw new IllegalArgumentException("AI tool description is required: " + name);
        Map<String, Object> schema = parameters == null ? Map.of() : parameters;
        parameters = Collections.unmodifiableMap(new LinkedHashMap<>(schema));
        Set<String> args = allowedArgs == null ? Set.of() : allowedArgs;
        allowedArgs = Collections.unmodifiableSet(new LinkedHashSet<>(args));
        if (handler == null)
            throw new IllegalArgumentException("AI tool handler is required: " + name);
    }
}
