package jodoo.core.message;

import jodoo.core.integration.Neutralization;
import jodoo.core.meta.AutomationHook;
import jodoo.core.meta.BusNotificationHook;
import jodoo.core.meta.CallContext;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * R41 event source: turns the existing ORM automation, server-action and bus
 * notification hooks into declarative webhook fan-out. Declared in
 * {@code message} against the {@code meta} hook SPIs, so the ORM keeps no
 * dependency on the webhook subsystem and no new event bus is introduced.
 *
 * <p>Event names are {@code orm.on_create}, {@code orm.on_write},
 * {@code orm.on_unlink} and {@code bus.notification}. The payload carries only
 * bounded ids and changed field names, never record contents or secrets. Every
 * delivery uses the caller's {@link Env}; an optional delegate keeps the
 * {@code base.automation} hook chain alive when the host installs this source.</p>
 */
public final class WebhookEventSource implements AutomationHook {
    public static final String ORM_PREFIX = "orm.";
    public static final String BUS_EVENT = "bus.notification";
    private static final int MAX_IDS = 100;
    private static final int MAX_FIELDS = 64;
    private static final int MAX_DEPTH = 3;
    private static final Set<String> INTERNAL_MODELS = Set.of(
            WebhookDefs.ENDPOINT, WebhookDefs.DELIVERY, "bus.bus", "ir.message.delivery");

    private final WebhookService hooks;
    private final AutomationHook delegate;
    private final AtomicLong sequence = new AtomicLong();
    private final ThreadLocal<AtomicInteger> depth =
            ThreadLocal.withInitial(AtomicInteger::new);

    /** Creates a source without a {@code base.automation} delegate. */
    public WebhookEventSource(WebhookService hooks) { this(hooks, null); }

    /** Composes the webhook source with the existing automation hook chain. */
    public WebhookEventSource(WebhookService hooks, AutomationHook delegate) {
        if (hooks == null) throw new IllegalArgumentException("WebhookService is required");
        this.hooks = hooks;
        this.delegate = delegate;
    }

    @Override
    public void run(CallContext ctx, String trigger, String model,
                    Collection<Integer> ids, Set<String> fields) throws Exception {
        if (delegate != null) delegate.run(ctx, trigger, model, ids, fields);
        if (trigger == null || !Set.of("on_create", "on_write", "on_unlink").contains(trigger)) return;
        guarded(ctx, ORM_PREFIX + trigger, model, ids, fields);
    }

    /**
     * Decorates the realtime bus hook so its record-update notifications also
     * fan out to {@code bus.notification} endpoints. Chatter is passed through
     * unchanged: its bodies are never copied into webhook payloads.
     */
    public BusNotificationHook busHook(BusNotificationHook busHook) {
        if (busHook == null) throw new IllegalArgumentException("bus hook is required");
        return new BusNotificationHook() {
            @Override public String busModel() { return busHook.busModel(); }

            @Override
            public List<Integer> onWrite(CallContext ctx, String model, List<Integer> ids,
                                         Set<String> fields) throws Exception {
                List<Integer> created = busHook.onWrite(ctx, model, ids, fields);
                guarded(ctx, BUS_EVENT, model, ids, fields);
                return created;
            }

            @Override
            public List<Integer> onChatterMessage(CallContext ctx, String model, int id,
                                                  Map<String, Object> message) throws Exception {
                return busHook.onChatterMessage(ctx, model, id, message);
            }
        };
    }

    private void guarded(CallContext ctx, String event, String model,
                         Collection<Integer> ids, Set<String> fields) throws Exception {
        if (!(ctx instanceof Env env) || internal(model) || skipped(ctx)) return;
        AtomicInteger current = depth.get();
        if (current.incrementAndGet() > MAX_DEPTH) {
            current.decrementAndGet();
            return;
        }
        try {
            emit(env, event, model, ids, fields);
        } finally {
            current.decrementAndGet();
            if (current.get() == 0) depth.remove();
        }
    }

    private void emit(Env env, String event, String model,
                      Collection<Integer> ids, Set<String> fields) throws Exception {
        List<Integer> boundedIds = new ArrayList<>();
        if (ids != null)
            for (Integer id : ids) {
                if (id == null || id <= 0) continue;
                boundedIds.add(id);
                if (boundedIds.size() >= MAX_IDS) break;
            }
        List<String> boundedFields = new ArrayList<>();
        if (fields != null)
            for (String field : fields) {
                if (field == null || field.isBlank() || field.length() > 128) continue;
                boundedFields.add(field);
                if (boundedFields.size() >= MAX_FIELDS) break;
            }
        boundedFields.sort(String::compareTo);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("event", event);
        payload.put("model", model);
        payload.put("ids", boundedIds);
        payload.put("fields", boundedFields);
        String key = event + ":" + model + ":" + sequence.incrementAndGet()
                + ":" + Instant.now().toEpochMilli();
        try {
            hooks.fire(env, event, model, event + ":" + model, Json.stringify(payload), key);
        } catch (Neutralization.NeutralizedException | AccessError blocked) {
            // A neutralized database or an ACL-denied caller must not break the
            // business write that produced the event; fan-out is simply skipped.
        }
    }

    private static boolean internal(String model) {
        return model == null || INTERNAL_MODELS.contains(model);
    }

    private static boolean skipped(CallContext ctx) {
        Map<String, Object> context = ctx.context();
        return Boolean.TRUE.equals(context.get("skip_automation"))
                || Boolean.TRUE.equals(context.get("skip_webhook_events"));
    }
}
