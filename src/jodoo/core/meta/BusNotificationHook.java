package jodoo.core.meta;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Generation-scoped hook invoked by {@code Env.write} and chatter posting when
 * the realtime notification bus is enabled. Declared in {@code meta} so the ORM
 * never imports concrete bus services. Returned ids are bus notification rows
 * registered with the caller's undo log so aborted writes never leave stale
 * notifications behind.
 */
public interface BusNotificationHook {
    /** Name of the notification row model ({@code bus.bus}). */
    String busModel();

    /** Emits a record-update notification for a write; returns created row ids. */
    List<Integer> onWrite(CallContext ctx, String model, List<Integer> ids, Set<String> fields)
            throws Exception;

    /** Emits chatter notifications to the author and followers; returns created row ids. */
    List<Integer> onChatterMessage(CallContext ctx, String model, int id,
                                   Map<String, Object> message) throws Exception;
}
