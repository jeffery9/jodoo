package jodoo.host;

import jodoo.core.agent.AgentMessageRouter;
import jodoo.core.config.ServerConfig;
import jodoo.core.http.RpcServer;
import jodoo.core.http.WebhookIngestor;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageService;
import jodoo.core.message.WebhookDefs;
import jodoo.core.message.WebhookEventSource;
import jodoo.core.message.WebhookService;
import jodoo.core.meta.BusNotificationHook;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.security.MaskingService;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.util.Map;

/**
 * R41 host composition root for the opt-in webhook subsystem. It lives in
 * {@code host} so the {@code http} transport keeps no dependency on
 * {@code message}, and the ORM keeps none on the webhook subsystem.
 *
 * <p>Composition is explicit: no endpoint, channel, hook or route exists until
 * the host calls {@link #compose} with key material for the R35 masking
 * envelope. Persisted endpoints are rebuilt by {@code WebhookService.restore},
 * and the ORM / bus event sources are installed on the registry manager's
 * existing generation-scoped hook chain.</p>
 */
public final class WebhookComposition {
    public static final String KEY_ID = "webhook.secret";
    public static final String KEY_ENV = "JODOO_WEBHOOK_SECRET_KEY";
    public static final int MAX_KEY_MATERIAL_LENGTH = 256;

    private WebhookComposition() {}

    /** The composed services and the ingress SPI handed to {@code JodooServer}. */
    public record Composition(WebhookService hooks, MessageService messages,
                              WebhookIngestor ingestor) {}

    /** Key material for the masking envelope, supplied by the host from its config secret source. */
    public static String keyMaterial(String configured) {
        String material = configured == null || configured.isBlank()
                ? System.getenv(KEY_ENV) : configured;
        if (material == null || material.isBlank()
                || material.trim().length() > MAX_KEY_MATERIAL_LENGTH)
            throw new IllegalArgumentException("webhook masking key material is required");
        return material.trim();
    }

    /** Installs persisted endpoints and the ORM / bus event sources on one runtime. */
    public static Composition compose(RegistryManager manager, Store store,
                                      String configuredKeyMaterial) throws Exception {
        return compose(manager, store, configuredKeyMaterial, null);
    }

    /** Composes webhooks and, when ai.enabled, the R47 internal agent message router. */
    public static Composition compose(RegistryManager manager, Store store,
                                      String configuredKeyMaterial, ServerConfig serverConfig)
            throws Exception {
        if (manager == null || store == null)
            throw new IllegalArgumentException("manager and store are required");
        String material = keyMaterial(configuredKeyMaterial);
        if (manager.current().automationHook instanceof WebhookEventSource)
            throw new IllegalStateException("webhook event source is already composed");
        if (!MaskingService.hasKey(KEY_ID)) MaskingService.setKey(KEY_ID, material);
        for (ModelDef def : WebhookDefs.defs())
            if (manager.current().model(def.name) == null) manager.addModel(def);

        MessageService messages = new MessageService(0, 0);
        if (serverConfig != null && serverConfig.aiEnabled())
            messages.addRouter(new AgentMessageRouter(serverConfig));
        WebhookService hooks = new WebhookService(messages);
        Env root = new Env(manager.current(), store);
        hooks.restore(root);

        WebhookEventSource source = new WebhookEventSource(hooks, manager.current().automationHook);
        manager.automationHook(source);
        BusNotificationHook bus = manager.current().busHook;
        if (bus != null) manager.busHook(source.busHook(bus));
        if (serverConfig != null && serverConfig.aiEnabled()
                && manager.current().model(jodoo.core.ir.AgentDefs.OBJECTIVE) != null
                && manager.current().model(jodoo.core.worker.WorkerDefs.JOB) != null) {
            // R49 hook order: base.automation -> webhook fan-out -> agent objective triggers.
            jodoo.core.worker.JobQueue queue = new jodoo.core.worker.JobQueue(manager, store,
                    jodoo.core.config.WorkerConfig.builder().build());
            manager.automationHook(jodoo.core.agent.AgentObjectiveService.listener(queue, source));
            if (manager.current().busHook != null)
                manager.busHook(jodoo.core.agent.AgentObjectiveService.busHook(queue,
                        manager.current().busHook));
        }

        WebhookIngestor ingestor = (endpointId, body, signature, timestampSeconds, nonce,
                                    authorization) -> {
            DeliveryReceipt receipt = hooks.ingest(root, endpointId, body, signature,
                    timestampSeconds, nonce);
            return new RpcServer.Reply(200, Json.stringify(Map.of(
                    "status", receipt.status().name(), "channel", receipt.channel())));
        };
        return new Composition(hooks, messages, ingestor);
    }
}
