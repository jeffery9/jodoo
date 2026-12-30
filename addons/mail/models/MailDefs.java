package jodoo.addons.mail.models;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Odoo-style {@code mail} addon backend: messages, followers, activities and the
 * {@code mail.thread} abstract mixin. All writes go through {@link Env}, so
 * chatter writes participate in undo/commit and three-layer access control.
 */
public final class MailDefs {
    public static final String MESSAGE = "mail.message";
    public static final String FOLLOWERS = "mail.followers";
    public static final String ACTIVITY = "mail.activity";
    public static final String ACTIVITY_TYPE = "mail.activity.type";
    public static final String THREAD = "mail.thread";
    public static final String ALIAS = "mail.alias";
    public static final String INBOUND = "mail.inbound.message";
    public static final String CHANNEL = "mail.channel";

    private MailDefs() {}

    public static List<ModelDef> defs() {
        return List.of(thread(), channel(), message(), followers(), alias(),
                activityType(), activity(), inbound());
    }

    private static ModelDef thread() {
        return ModelDef.mixin("mail", THREAD)
                .method("message_post", (c, a) -> {
                    Object[] args = a == null ? new Object[0] : a;
                    String body = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
                    String subtype = args.length > 1 && args[1] != null
                            ? String.valueOf(args[1]) : MailService.MT_COMMENT;
                    String subject = args.length > 2 && args[2] != null
                            ? String.valueOf(args[2]) : "";
                    return MailService.post(Env.of(c.env), c.model.name, c.ids, body, subtype, subject);
                })
                .method("message_subscribe", (c, a) -> {
                    Env env = Env.of(c.env);
                    Object[] args = a == null ? new Object[0] : a;
                    List<Integer> partners = args.length > 0 && args[0] != null
                            ? jodoo.core.expr.Values.idsOf(args[0])
                            : MailService.currentPartnerIds(env);
                    List<String> subtypes = args.length > 1
                            ? MailService.subtypeNames(args[1]) : null;
                    return MailService.subscribe(env, c.model.name, c.ids, partners, subtypes);
                })
                .method("message_unsubscribe", (c, a) -> {
                    Env env = Env.of(c.env);
                    Object[] args = a == null ? new Object[0] : a;
                    List<Integer> partners = args.length > 0 && args[0] != null
                            ? jodoo.core.expr.Values.idsOf(args[0])
                            : MailService.currentPartnerIds(env);
                    return MailService.unsubscribe(env, c.model.name, c.ids, partners);
                })
                .method("message_is_follower", (c, a) -> {
                    Env env = Env.of(c.env);
                    Object[] args = a == null ? new Object[0] : a;
                    Integer partner = args.length > 0 && args[0] instanceof Number n
                            ? n.intValue() : MailService.currentPartner(env);
                    if (partner == null || c.ids.isEmpty()) return false;
                    return !env.search(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                            List.of("res_model", "=", c.model.name),
                            List.of("res_id", "=", c.ids.get(0)),
                            List.of("partner_id", "=", partner),
                            List.of("active", "=", true)))).isEmpty();
                })
                .method("activity_schedule", (c, a) -> MailService.scheduleActivity(
                        Env.of(c.env), c.model.name, c.ids,
                        ((Number) a[0]).intValue(),
                        a.length > 1 && a[1] != null ? String.valueOf(a[1]) : "",
                        a.length > 2 && a[2] != null ? String.valueOf(a[2]) : null,
                        a.length > 3 && a[3] != null ? ((Number) a[3]).intValue() : c.env.uid()))
                .method("message_track", (c, a) -> MailService.track(
                        Env.of(c.env), c.model.name, c.ids, a[0], a[1]))
                .build();
    }

    /** Odoo-style discuss channel: a mail.thread model owning its messages. */
    private static ModelDef channel() {
        return ModelDef.define("mail", CHANNEL)
                .inherit(THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("description", FieldType.TEXT).build())
                .field(FieldDef.of("channel_type", FieldType.SELECTION)
                        .selection("channel", "chat", "group")
                        .defaultValue("channel").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private static ModelDef message() {
        return ModelDef.define("mail", MESSAGE)
                .recName("subject")
                .field(FieldDef.of("subject", FieldType.CHAR).build())
                .field(FieldDef.of("date", FieldType.DATETIME).build())
                .field(FieldDef.of("message_id", FieldType.CHAR).build())
                .field(FieldDef.of("body", FieldType.TEXT).build())
                .field(FieldDef.of("message_type", FieldType.SELECTION)
                        .selection("comment", "notification", "email")
                        .defaultValue("comment").build())
                .field(FieldDef.of("subtype", FieldType.CHAR).defaultValue("comment").build())
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("author_id", FieldType.MANY2ONE)
                        .comodel("res.partner").ondelete("set_null").build())
                .field(FieldDef.of("tracked_field", FieldType.CHAR).build())
                .field(FieldDef.of("old_value", FieldType.CHAR).build())
                .field(FieldDef.of("new_value", FieldType.CHAR).build())
                .build();
    }

    private static ModelDef followers() {
        return ModelDef.define("mail", FOLLOWERS)
                .field(FieldDef.of("res_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                        .comodel("res.partner").required(true).ondelete("cascade").build())
                .field(FieldDef.of("subtype", FieldType.CHAR).defaultValue(MailService.MT_COMMENT).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    /** Odoo-style email alias: an inbound address bound to a mail.thread model. */
    private static ModelDef alias() {
        return ModelDef.define("mail", ALIAS)
                .recName("alias_name")
                .field(FieldDef.of("alias_name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("alias_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("alias_defaults", FieldType.CHAR).defaultValue("{}").build())
                .field(FieldDef.of("alias_force_thread_id", FieldType.INTEGER).build())
                .field(FieldDef.of("alias_contact", FieldType.SELECTION)
                        .selection("everyone", "partners", "followers", "employees")
                        .defaultValue("everyone").build())
                .field(FieldDef.of("alias_incoming_local", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    /** Persistent inbound message state machine row for the mail addon. */
    private static ModelDef inbound() {
        return ModelDef.define("mail", INBOUND)
                .recName("envelope_id")
                .field(FieldDef.of("envelope_id", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("idempotency_key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("sender", FieldType.CHAR).build())
                .field(FieldDef.of("recipients", FieldType.TEXT).build())
                .field(FieldDef.of("subject", FieldType.CHAR).build())
                .field(FieldDef.of("body", FieldType.TEXT).build())
                .field(FieldDef.of("metadata", FieldType.TEXT).build())
                .field(FieldDef.of("correlation_id", FieldType.CHAR).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("received", "verified", "routed", "dead_letter")
                        .required(true).defaultValue("received").build())
                .field(FieldDef.of("reason", FieldType.CHAR).build())
                .field(FieldDef.of("route_model", FieldType.CHAR).build())
                .field(FieldDef.of("route_res_id", FieldType.INTEGER).build())
                .field(FieldDef.of("retry_count", FieldType.INTEGER).defaultValue(0).build())
                .build();
    }

    private static ModelDef activityType() {
        return ModelDef.define("mail", ACTIVITY_TYPE)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("summary", FieldType.CHAR).build())
                .field(FieldDef.of("icon", FieldType.CHAR).defaultValue("").build())
                .field(FieldDef.of("days_to_deadline", FieldType.INTEGER).defaultValue(1).build())
                .build();
    }

    private static ModelDef activity() {
        return ModelDef.define("mail", ACTIVITY)
                .recName("summary")
                .field(FieldDef.of("res_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).required(true).build())
                .field(FieldDef.of("activity_type_id", FieldType.MANY2ONE)
                        .comodel(ACTIVITY_TYPE).ondelete("set_null").build())
                .field(FieldDef.of("summary", FieldType.CHAR).build())
                .field(FieldDef.of("note", FieldType.TEXT).build())
                .field(FieldDef.of("date_deadline", FieldType.DATE).build())
                .field(FieldDef.of("user_id", FieldType.MANY2ONE)
                        .comodel("res.users").ondelete("set_null").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("planned", "done", "cancelled").defaultValue("planned").build())
                .method("action_done", (c, a) -> {
                    for (int id : c.ids) Env.of(c.env).write(ACTIVITY, List.of(id), Map.of("state", "done"));
                    return true;
                })
                .method("action_cancel", (c, a) -> {
                    for (int id : c.ids)
                        Env.of(c.env).write(ACTIVITY, List.of(id), Map.of("state", "cancelled"));
                    return true;
                })
                .method("action_feedback", (c, a) -> {
                    Env env = Env.of(c.env);
                    String note = a != null && a.length > 0 && a[0] != null
                            ? String.valueOf(a[0]) : "";
                    for (int id : c.ids) {
                        env.write(ACTIVITY, List.of(id), Map.of("state", "done"));
                        if (!note.isBlank()) {
                            Object resModel = env.read(ACTIVITY, id, "res_model");
                            Object resId = env.read(ACTIVITY, id, "res_id");
                            if (resModel != null && resId instanceof Number n)
                                MailService.post(env, String.valueOf(resModel),
                                        List.of(n.intValue()), note, "mail.mt_comment", "");
                        }
                    }
                    return true;
                })
                .build();
    }

    /** Internal helper used by {@link MailService} to build message values. */
    static Map<String, Object> messageValues(String model, int id, String body,
                                             String subtype, String subject, String messageType) {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("model", model);
        vals.put("res_id", id);
        vals.put("body", body == null ? "" : body);
        vals.put("subtype", subtype == null ? "comment" : subtype);
        vals.put("subject", subject == null ? "" : subject);
        vals.put("message_type", messageType == null ? "comment" : messageType);
        return vals;
    }
}
