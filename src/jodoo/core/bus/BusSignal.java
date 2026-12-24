package jodoo.core.bus;

import java.util.function.Consumer;

/**
 * Cross-process notification transport for {@link BusService}. In a single JVM a
 * shared in-memory signal simulates fan-out; on JDBC the signal is carried by
 * PostgreSQL {@code LISTEN/NOTIFY}.
 */
public interface BusSignal {
    /** Broadcasts one serialized notification payload to peer processes. */
    void publish(String payload);

    /** Registers a listener invoked for payloads originating from peer processes. */
    void listen(Consumer<String> listener);
}
