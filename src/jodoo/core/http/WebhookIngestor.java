package jodoo.core.http;

/**
 * R41 opt-in HTTP webhook ingress SPI: keeps the transport layer independent of
 * the {@code message} package while routing signed inbound requests through a
 * composed {@code WebhookService}.
 */
@FunctionalInterface
public interface WebhookIngestor {
    /** Verifies and routes one replay-windowed webhook request. */
    RpcServer.Reply ingest(int endpointId, String body, String signature,
                            long timestampSeconds, String nonce,
                            String authorization) throws Exception;
}
