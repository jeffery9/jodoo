package jodoo.core.ir;

/**
 * Compiled Java business-logic entry point for an {@code ir.actions.server} row.
 *
 * <p>Handlers are contributed by installed addons through {@code AddonCode.serverActions()}
 * and pinned to a {@code Registry} generation; execution always receives the caller's
 * {@code Env} so model, field and record access rules are enforced.</p>
 */
@FunctionalInterface
public interface ServerActionHandler {
    Object execute(ServerActionContext ctx) throws Exception;
}
