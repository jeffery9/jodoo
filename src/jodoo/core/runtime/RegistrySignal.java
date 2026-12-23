package jodoo.core.runtime;

import java.util.Map;
import java.util.function.Consumer;

/**
 * Cross-process wakeup channel for {@link RegistrySync}.
 *
 * <p>A signal carries only a generation hint; the authoritative declarative snapshot
 * is always read from {@link RegistryJournal}. Lost, duplicated or reordered signals
 * are therefore safe because followers reconcile against the journal head and keep
 * periodic polling as a fallback. This mirrors the split used by Odoo, where the
 * shared database holds the durable signaling counter and PostgreSQL LISTEN/NOTIFY
 * wakes peers for low-latency delivery.</p>
 */
public interface RegistrySignal extends AutoCloseable {
    record Notification(long generation, String node, long timestamp) {}

    /** Channel name on the underlying notification bus. */
    String channel();

    /** Implementation mode, such as {@code poll} or {@code pg_notify}. */
    String mode();

    /** Publishes a wakeup hint for {@code generation}; failures may be recorded by the caller. */
    void publish(long generation, String node);

    /** Subscribes to wakeup hints. No-op for poll-only implementations. */
    void listen(Consumer<Notification> listener);

    /** Whether this bus provides push notifications. */
    default boolean push() { return !"poll".equals(mode()); }

    /** Diagnostic counters for admin status reporting. */
    default Map<String, Object> stats() {
        return Map.of("mode", mode(), "channel", channel(), "push", push());
    }

    @Override default void close() {}
}
