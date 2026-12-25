package jodoo.core.bus;

import jodoo.core.expr.Values;
import jodoo.core.meta.BusNotificationHook;
import jodoo.core.meta.CallContext;
import jodoo.core.meta.Registry;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Odoo-style notification bus: {@code bus.bus} records plus per-user channel
 * authorization and live delivery to local and peer-process subscribers.
 * Persistence uses an internal root {@link Env} while every channel access is
 * explicitly authorized against the caller uid.
 */
public final class BusService implements BusNotificationHook {
    public static final String DATABASE_CHANNEL = "database";
    public static final int MAX_POLL_LIMIT = 1000;
    private static final int MAX_WRITE_IDS = 1000;
    private static final int MAX_WRITE_FIELDS = 64;
    private static final int MAX_FOLLOWERS = 100;
    private static final int MAX_TEXT = 256;

    /** One notification record delivered to subscribers. */
    public record BusMessage(int id, String channel, String message) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("channel", channel);
            out.put("message", message);
            return out;
        }
    }

    /** One live listener bound to an authenticated uid. */
    public interface Subscriber {
        int uid();
        void accept(BusMessage message);
    }

    private final Registry registry;
    private final Store store;
    private final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<String>> remoteListeners = new CopyOnWriteArrayList<>();
    private final String senderToken = "b" + ProcessHandle.current().pid()
            + Integer.toHexString(System.identityHashCode(this));
    private volatile BusSignal signal;
    private volatile long lastDelivered;

    public BusService(Registry registry, Store store) {
        if (registry == null || store == null)
            throw new IllegalArgumentException("registry and store are required");
        this.registry = registry;
        this.store = store;
        this.lastDelivered = maxId();
    }

    public static String databaseChannel() { return DATABASE_CHANNEL; }
    public static String userChannel(int uid) { return Json.stringify(List.of("res.users", uid)); }
    public static String partnerChannel(int partnerId) {
        return Json.stringify(List.of("res.partner", partnerId));
    }

    /** Attaches a cross-process signal (for example JdbcStore's LISTEN/NOTIFY bridge). */
    public BusService withSignal(BusSignal signal) {
        this.signal = signal;
        if (signal != null) signal.listen(this::remoteSignal);
        return this;
    }

    public BusSignal signal() { return signal; }

    public Registry registry() { return registry; }
    public Store store() { return store; }

    public void subscribe(Subscriber subscriber) {
        if (subscriber == null) throw new IllegalArgumentException("subscriber is required");
        subscribers.addIfAbsent(subscriber);
    }

    public void unsubscribe(Subscriber subscriber) { subscribers.remove(subscriber); }

    public int subscriberCount() { return subscribers.size(); }

    /** Canonicalizes and validates an Odoo channel name. */
    public static String channel(String raw) {
        if (raw == null || raw.isBlank())
            throw new IllegalArgumentException("channel must not be blank");
        String text = raw.trim();
        if (DATABASE_CHANNEL.equals(text)) return DATABASE_CHANNEL;
        Object parsed;
        try { parsed = Json.parse(text); }
        catch (Exception e) { throw new IllegalArgumentException("invalid channel: " + raw); }
        if (!(parsed instanceof List<?> l) || l.size() != 2 || !(l.get(0) instanceof String kind))
            throw new IllegalArgumentException("invalid channel: " + raw);
        int target;
        try { target = (int) Values.num(l.get(1)); }
        catch (Exception e) { throw new IllegalArgumentException("invalid channel target: " + raw); }
        if (target < 1) throw new IllegalArgumentException("invalid channel target: " + raw);
        if ("res.users".equals(kind)) return userChannel(target);
        if ("res.partner".equals(kind)) return partnerChannel(target);
        throw new IllegalArgumentException("unsupported channel kind: " + kind);
    }

    /** Returns whether {@code uid} may subscribe to or post on {@code raw}; no exception. */
    public boolean authorized(int uid, String raw) {
        try { authorize(uid, raw); return true; }
        catch (SecurityException | IllegalArgumentException e) { return false; }
    }

    /** Enforces Odoo channel authorization against the caller uid. */
    public void authorize(int uid, String raw) {
        if (uid <= 0) throw new SecurityException("authentication required");
        String canon = channel(raw);
        if (DATABASE_CHANNEL.equals(canon) || uid == Env.SUPERUSER_ID) return;
        @SuppressWarnings("unchecked")
        List<Object> parts = (List<Object>) Json.parse(canon);
        int target = (int) Values.num(parts.get(1));
        if ("res.users".equals(parts.get(0))) {
            if (uid == target) return;
        } else if ("res.partner".equals(parts.get(0))) {
            if (target > 0 && target == partnerOf(uid)) return;
        }
        throw new SecurityException("channel not authorized: " + canon);
    }

    private int partnerOf(int uid) {
        if (store.ids("res.users") == null) return -1;
        Object v = store.getField("res.users", uid, "partner_id");
        return v instanceof Number n ? n.intValue() : -1;
    }

    /** Appends one notification to {@code bus.bus} and delivers it to authorized subscribers. */
    public BusMessage sendMessage(Env env, String rawChannel, String message) throws Exception {
        authorize(env.uid, rawChannel);
        if (message == null) throw new IllegalArgumentException("message is required");
        String canon = channel(rawChannel);
        int id = root().create(BusDefs.BUS, Map.of("channel", canon, "message", message));
        BusMessage out = new BusMessage(id, canon, message);
        if (id > lastDelivered) lastDelivered = id;
        deliverLocal(out);
        BusSignal s = signal;
        if (s != null) s.publish(senderToken);
        return out;
    }

    /** Sends one notification to each target user's {@code res.users} channel. */
    public List<BusMessage> sendNotification(Env env, Collection<Integer> userIds, String notification)
            throws Exception {
        Set<Integer> targets = new LinkedHashSet<>(userIds);
        if (env.uid != Env.SUPERUSER_ID)
            for (int uid : targets)
                if (uid != env.uid) throw new SecurityException("cannot notify another user");
        List<BusMessage> out = new ArrayList<>();
        for (int uid : targets) out.add(sendMessage(env, userChannel(uid), notification));
        return out;
    }

    /** Reads {@code bus.bus} rows after {@code lastId} on authorized channels, ordered by id. */
    public List<BusMessage> poll(Env env, Collection<String> channels, long lastId, int limit) {
        if (env.uid <= 0) throw new SecurityException("authentication required");
        if (channels == null || channels.isEmpty()) return List.of();
        Set<String> allowed = new LinkedHashSet<>();
        for (String raw : channels) {
            authorize(env.uid, raw);
            allowed.add(channel(raw));
        }
        return scan(lastId, Math.min(Math.max(1, limit), MAX_POLL_LIMIT), allowed);
    }

    /** Re-reads peer-process rows and delivers them to matching local subscribers. */
    public List<BusMessage> drain() {
        List<BusMessage> messages = scan(lastDelivered, MAX_POLL_LIMIT, null);
        for (BusMessage m : messages) deliverLocal(m);
        return messages;
    }

    /** Handles one remote signal, ignoring signals sent by this instance. */
    public void remoteSignal(String sender) {
        if (sender == null || sender.isBlank() || !sender.equals(senderToken)) drain();
    }

    private List<BusMessage> scan(long from, int cap, Set<String> allowed) {
        List<Integer> ids = new ArrayList<>();
        for (int id : store.ids(BusDefs.BUS)) if (id > from) ids.add(id);
        ids.sort(Comparator.naturalOrder());
        Env root = root();
        List<BusMessage> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = root.read(BusDefs.BUS, List.of(id), List.of()).get(0);
            String ch = String.valueOf(row.get("channel"));
            if (allowed != null && !allowed.contains(ch)) continue;
            out.add(new BusMessage(id, ch, String.valueOf(row.get("message"))));
            if (id > lastDelivered) lastDelivered = id;
            if (out.size() >= cap) break;
        }
        return out;
    }

    private Env root() {
        try { return Env.bootstrap(registry, store); }
        catch (Exception e) { throw new IllegalStateException("cannot bootstrap bus env", e); }
    }

    private void deliverLocal(BusMessage m) {
        for (Subscriber s : subscribers) {
            if (authorized(s.uid(), m.channel())) {
                try { s.accept(m); }
                catch (RuntimeException ignored) { }
            }
        }
    }

    private long maxId() {
        long max = 0;
        for (int id : store.ids(BusDefs.BUS)) if (id > max) max = id;
        return max;
    }

    @Override public String busModel() { return BusDefs.BUS; }

    /**
     * R30 automatic record-update trigger: posts one {@code record_update}
     * notification to the writer's user channel for each Env.write.
     */
    @Override
    public List<Integer> onWrite(CallContext ctx, String model, List<Integer> ids, Set<String> fields)
            throws Exception {
        if (model == null || BusDefs.BUS.equals(model) || ids == null || ids.isEmpty())
            return List.of();
        Env env = Env.of(ctx);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "record_update");
        payload.put("res_model", model);
        payload.put("res_ids", ids.stream().limit(MAX_WRITE_IDS).toList());
        payload.put("fields", fields.stream().limit(MAX_WRITE_FIELDS).sorted().toList());
        return List.of(sendMessage(env, userChannel(env.uid), Json.stringify(payload)).id());
    }

    /**
     * R30 mail.thread <-> bus router binding: posts chatter metadata to the
     * author's user channel and to active follower partner channels. Chatter
     * bodies are never copied into bus notifications.
     */
    @Override
    public List<Integer> onChatterMessage(CallContext ctx, String model, int id,
                                          Map<String, Object> message) throws Exception {
        if (model == null || message == null || BusDefs.BUS.equals(model)) return List.of();
        Env env = Env.of(ctx);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "record_update");
        payload.put("res_model", model);
        payload.put("res_ids", List.of(id));
        if (message.get("message_type") != null)
            payload.put("message_type", truncate(String.valueOf(message.get("message_type"))));
        if (message.get("tracked_field") != null)
            payload.put("tracked_field", truncate(String.valueOf(message.get("tracked_field"))));
        if (message.get("subject") != null)
            payload.put("subject", truncate(String.valueOf(message.get("subject"))));
        String json = Json.stringify(payload);
        List<Integer> created = new ArrayList<>();
        created.add(sendMessage(env, userChannel(env.uid), json).id());
        if (store.ids("mail.followers") != null) {
            Set<Integer> partners = new LinkedHashSet<>();
            int selfPartner = partnerOf(env.uid);
            for (int fid : store.ids("mail.followers")) {
                if (partners.size() >= MAX_FOLLOWERS) break;
                Map<String, Object> row = store.get("mail.followers", fid);
                if (row == null || !model.equals(row.get("res_model"))) continue;
                Object rid = row.get("res_id");
                if (!(rid instanceof Number n) || n.intValue() != id) continue;
                if (!Values.bool(row.get("active"))) continue;
                Object p = row.get("partner_id");
                if (p instanceof Number pn && pn.intValue() > 0 && pn.intValue() != selfPartner)
                    partners.add(pn.intValue());
            }
            Env root = root();
            for (int partner : partners) {
                try { created.add(sendMessage(root, partnerChannel(partner), json).id()); }
                catch (RuntimeException ignored) { }
            }
        }
        return created;
    }

    private static String truncate(String s) {
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
    }
}
