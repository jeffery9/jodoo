package jodoo.core.meta;

/**
 * Generation-pinned compiled business-logic entry point for a server action.
 * Declared in {@code meta} so the registry can pin handlers without importing
 * the IR action context; the typed subtype lives in {@code ir}.
 */
@FunctionalInterface
public interface ServerActionHandler {
    Object execute(Object context) throws Exception;
}
