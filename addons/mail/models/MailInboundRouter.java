package jodoo.addons.mail.models;

import jodoo.core.ir.IrDefs;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.store.Json;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Odoo-style inbound email routing (the {@code mail.thread.message_route}
 * equivalent) between the R33 channel SPI and the R26 chatter.
 *
 * <p>Recipient addresses from {@code Delivered-To}, {@code X-Original-To},
 * {@code To} and {@code Cc} are matched against {@code mail.alias} records or
 * the {@code mail.catchall.alias} / {@code mail.catchall.domain} parameters.
 * A reply whose {@code In-Reply-To} or {@code References} matches a stored
 * {@code mail.message.message_id} updates that thread; otherwise the alias
 * behaves like {@code message_new} and creates a record with its defaults.
 * All header values are untrusted data and all writes go through the caller's
 * {@link Env}, so ACLs and transactions are preserved.</p>
 */
public final class MailInboundRouter {
    public static final String CATCHALL_DOMAIN_PARAM = "mail.catchall.domain";
    public static final String CATCHALL_ALIAS_PARAM = "mail.catchall.alias";
    private static final Pattern ADDRESS = Pattern.compile("[^\\s<>,;]+@[^\\s<>,;]+");
    private static final Pattern MESSAGE_ID = Pattern.compile("<([^<>\\s]{1,512})>");
    private static final int MAX_RECIPIENTS = 64;
    private static final int MAX_REFERENCES = 32;

    public enum Disposition { NEW, UPDATE, REJECTED }

    /** One routing decision, including the chatter message that was posted. */
    public record Route(String model, int resId, int messageId, Disposition disposition) {
        public boolean accepted() { return disposition != Disposition.REJECTED; }
    }

    private record ThreadRef(String model, int resId) {}

    private static final Route REJECTED = new Route(null, 0, 0, Disposition.REJECTED);

    /** Registers this router on the R33 inbound router chain. */
    public MessageService.InboundRouter asRouter() { return this::route; }

    public Route route(Env env, MessageEnvelope envelope) throws Exception {
        if (env == null || envelope == null || !envelope.isInbound())
            throw new IllegalArgumentException("inbound envelope is required");
        Map<String, Object> meta = envelope.metadata() == null ? Map.of() : envelope.metadata();
        String sender = str(envelope.sender()).toLowerCase(Locale.ROOT);
        Integer author = partnerOf(env, sender);
        String domain = config(env, CATCHALL_DOMAIN_PARAM).toLowerCase(Locale.ROOT);
        String catchall = config(env, CATCHALL_ALIAS_PARAM).toLowerCase(Locale.ROOT);
        ThreadRef thread = threadOf(env, references(meta));
        for (String recipient : recipients(meta)) {
            String local = localPart(recipient);
            if (local.isEmpty()) continue;
            Map<String, Object> alias = aliasOf(env, local);
            if (alias != null) {
                if (!contactAllowed(env, str(alias.get("alias_contact")), author, thread))
                    continue;
                if (boolOf(alias.get("alias_incoming_local"), false)
                        && !domainOf(sender).equals(domain)) continue;
                String model = str(alias.get("alias_model"));
                if (!concrete(env, model)) continue;
                if (thread != null) return update(env, thread, envelope, author, meta);
                int forced = intOf(alias.get("alias_force_thread_id"), 0);
                if (forced > 0) return update(env, new ThreadRef(model, forced), envelope, author, meta);
                return create(env, model, defaults(alias), envelope, author, meta);
            }
            if (thread != null && !catchall.isEmpty() && local.equals(catchall)
                    && domainOf(recipient).equals(domain))
                return update(env, thread, envelope, author, meta);
        }
        return REJECTED;
    }

    private static Route update(Env env, ThreadRef thread, MessageEnvelope envelope,
                                Integer author, Map<String, Object> meta) throws Exception {
        int mid = MailService.postEmail(env, thread.model(), thread.resId(), envelope.body(),
                str(envelope.subject()), str(meta.get("message_id")), author);
        return new Route(thread.model(), thread.resId(), mid, Disposition.UPDATE);
    }

    private static Route create(Env env, String model, Map<String, Object> defaults,
                                MessageEnvelope envelope, Integer author, Map<String, Object> meta)
            throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>(defaults);
        if (env.reg.model(model).fields.containsKey("name") && !vals.containsKey("name"))
            vals.put("name", str(envelope.subject()).isBlank() ? "Inbound email" : envelope.subject());
        int resId = env.create(model, vals);
        int mid = MailService.postEmail(env, model, resId, envelope.body(),
                str(envelope.subject()), str(meta.get("message_id")), author);
        return new Route(model, resId, mid, Disposition.NEW);
    }

    private static List<String> recipients(Map<String, Object> meta) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : List.of("delivered_to", "x_original_to", "to", "cc")) {
            Matcher m = ADDRESS.matcher(str(meta.get(key)));
            while (m.find() && out.size() < MAX_RECIPIENTS)
                out.add(m.group().toLowerCase(Locale.ROOT));
        }
        return List.copyOf(out);
    }

    private static List<String> references(Map<String, Object> meta) {
        Set<String> out = new LinkedHashSet<>();
        for (String key : List.of("in_reply_to", "references")) {
            Matcher m = MESSAGE_ID.matcher(str(meta.get(key)));
            while (m.find() && out.size() < MAX_REFERENCES) out.add(m.group(1));
        }
        return List.copyOf(out);
    }

    private static ThreadRef threadOf(Env env, List<String> refs) {
        if (refs.isEmpty() || !hasModel(env, MailDefs.MESSAGE)) return null;
        for (String ref : refs) {
            for (Map<String, Object> row : env.searchRead(MailDefs.MESSAGE,
                    Query.of().domain(List.of(List.of("message_id", "=", ref))).limit(1),
                    List.of("model", "res_id"))) {
                String model = str(row.get("model"));
                int resId = intOf(row.get("res_id"), 0);
                if (resId > 0 && concrete(env, model)) return new ThreadRef(model, resId);
            }
        }
        return null;
    }

    private static Map<String, Object> aliasOf(Env env, String local) {
        if (!hasModel(env, MailDefs.ALIAS)) return null;
        List<Map<String, Object>> rows = env.searchRead(MailDefs.ALIAS,
                Query.of().domain(List.of(List.of("alias_name", "=", local))).limit(1), List.of());
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static boolean contactAllowed(Env env, String policy,
                                          Integer author, ThreadRef thread) {
        return switch (policy) {
            case "everyone" -> true;
            case "partners" -> author != null;
            case "employees" -> author != null && hasModel(env, "res.users")
                    && !env.search("res.users", Query.of()
                            .domain(List.of(List.of("partner_id", "=", author))).limit(1)).isEmpty();
            case "followers" -> author != null && thread != null
                    && !env.search(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                            List.of("res_model", "=", thread.model()),
                            List.of("res_id", "=", thread.resId()),
                            List.of("partner_id", "=", author))).limit(1)).isEmpty();
            default -> false;
        };
    }

    private static Map<String, Object> defaults(Map<String, Object> alias) {
        String raw = str(alias.get("alias_defaults"));
        if (raw.isBlank()) return Map.of();
        try {
            if (!(Json.parse(raw) instanceof Map<?, ?> parsed)) return Map.of();
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : parsed.entrySet())
                if (e.getKey() != null && e.getValue() != null)
                    out.put(String.valueOf(e.getKey()), e.getValue());
            return out;
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static Integer partnerOf(Env env, String email) {
        if (email.isBlank() || !hasModel(env, "res.partner")) return null;
        List<Integer> ids = env.search("res.partner", Query.of()
                .domain(List.of(List.of("email", "=", email))).limit(1));
        return ids.isEmpty() ? null : ids.get(0);
    }

    private static String config(Env env, String key) {
        if (!hasModel(env, IrDefs.IR_CONFIG_PARAMETER)) return "";
        List<Map<String, Object>> rows = env.sudo().searchRead(IrDefs.IR_CONFIG_PARAMETER,
                List.of(List.of("key", "=", key)), List.of("value"));
        return rows.isEmpty() ? "" : str(rows.get(0).get("value"));
    }

    private static boolean hasModel(Env env, String name) { return env.reg.model(name) != null; }

    private static boolean concrete(Env env, String model) {
        var m = env.reg.model(model);
        return m != null && !m.abstractModel;
    }

    private static String localPart(String address) {
        int at = address.indexOf('@');
        if (at < 1) return "";
        String local = address.substring(0, at).replace("\"", "").trim().toLowerCase(Locale.ROOT);
        int plus = local.indexOf('+');
        return plus > 0 ? local.substring(0, plus) : local;
    }

    private static String domainOf(String address) {
        int at = address.indexOf('@');
        return at < 0 ? "" : address.substring(at + 1).toLowerCase(Locale.ROOT);
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    private static int intOf(Object v, int fallback) {
        return v instanceof Number n ? n.intValue() : fallback;
    }

    private static boolean boolOf(Object v, boolean fallback) {
        if (v == null) return fallback;
        if (v instanceof Boolean b) return b;
        return Boolean.parseBoolean(String.valueOf(v));
    }
}
