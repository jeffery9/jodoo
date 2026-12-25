package jodoo.core.message;

import jodoo.core.orm.Env;

import java.util.List;
import java.util.Map;

/**
 * R33 channel-neutral SPI. Concrete providers (email, SMS, webhook, push, chat)
 * implement this interface; the shared {@link MessageService} enforces
 * neutralization, idempotency, retries and audit before calling any channel.
 */
public interface MessageChannel {
    String id();

    String kind();

    /** Sends one outbound envelope through this channel; failures throw. */
    DeliveryReceipt send(Env env, MessageEnvelope envelope) throws Exception;

    /** Optional polling intake for channels that do not use inbound webhooks. */
    default List<MessageEnvelope> receive(Env env, int limit) throws Exception { return List.of(); }

    /** Descriptor without credentials or secrets, safe for diagnostics. */
    default Map<String, Object> describe() {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("id", id());
        out.put("kind", kind());
        out.put("healthy", healthy());
        return out;
    }

    default boolean healthy() { return true; }
}
