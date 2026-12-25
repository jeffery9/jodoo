package jodoo.core.meta;

import java.util.Collection;
import java.util.Set;

/**
 * Generation-scoped hook invoked by the ORM after create/write/unlink.
 * Declared in {@code meta} with {@link CallContext} so the ORM never imports
 * the concrete automation/service packages.
 */
public interface AutomationHook {
    void run(CallContext ctx, String trigger, String model,
             Collection<Integer> ids, Set<String> fields) throws Exception;
}
