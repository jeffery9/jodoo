package jodoo.addons.mail.models;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Chatter, followers, tracked diffs and activities for {@code mail.thread} models. */
public final class MailService {
    public static final String MT_NOTE = "mail.mt_note";
    public static final String MT_COMMENT = "mail.mt_comment";

    private MailService() {}

    /** Returns the partner id of the current session user, or null when unset. */
    public static Integer currentPartner(Env env) {
        if (env.reg.model("res.users") == null || env.store.get("res.users", env.uid) == null)
            return null;
        return integer(env.read("res.users", env.uid, "partner_id"));
    }

    /** Returns the current session user's partner as a singleton list, if known. */
    public static List<Integer> currentPartnerIds(Env env) {
        Integer partner = currentPartner(env);
        return partner == null ? List.of() : List.of(partner);
    }

    /** Normalizes follower subtype xmlids from a string or a collection. */
    public static List<String> subtypeNames(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        if (raw instanceof String s) {
            for (String part : s.split(",")) {
                String clean = part.trim();
                if (!clean.isBlank()) out.add(clean);
            }
        } else if (raw instanceof Collection<?> items) {
            for (Object item : items)
                if (item != null && !String.valueOf(item).isBlank())
                    out.add(String.valueOf(item).trim());
        }
        return out;
    }

    /** Posts a message on every record in {@code ids}; returns the created message ids. */
    public static List<Integer> post(Env env, String model, Collection<Integer> ids,
                                     String body, String subtype, String subject) throws Exception {
        return post(env, model, ids, body, subtype, subject, "comment", null, null, null);
    }

    /** Posts a tracked change message with old/new values. */
    public static int postTracked(Env env, String model, int id, String field,
                                  Object oldValue, Object newValue) throws Exception {
        String before = oldValue == null ? "" : String.valueOf(oldValue);
        String after = newValue == null ? "" : String.valueOf(newValue);
        List<Integer> ids = post(env, model, List.of(id),
                field + ": " + before + " -> " + after, MT_COMMENT,
                field + " changed", "notification", field, before, after);
        return ids.get(0);
    }

    /** Posts an inbound email on a thread and pins its RFC 5322 Message-ID for reply threading. */
    public static int postEmail(Env env, String model, int resId, String body, String subject,
                                String messageId, Integer authorId) throws Exception {
        int mid = post(env, model, List.of(resId), body, MT_COMMENT, subject,
                "email", null, null, null).get(0);
        Map<String, Object> vals = new LinkedHashMap<>();
        if (messageId != null && !messageId.isBlank()) vals.put("message_id", messageId);
        if (authorId != null) vals.put("author_id", authorId);
        if (!vals.isEmpty()) env.write(MailDefs.MESSAGE, List.of(mid), vals);
        return mid;
    }

    private static List<Integer> post(Env env, String model, Collection<Integer> ids, String body,
                                      String subtype, String subject, String messageType,
                                      String trackedField, String oldValue, String newValue)
            throws Exception {
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> vals = MailDefs.messageValues(model, id, body, subtype, subject, messageType);
            vals.put("date", Instant.now().toString());
            if (trackedField != null) {
                vals.put("tracked_field", trackedField);
                vals.put("old_value", oldValue);
                vals.put("new_value", newValue);
            }
            if (env.reg.model("res.users") != null && env.store.get("res.users", env.uid) != null) {
                Integer partner = integer(env.read("res.users", env.uid, "partner_id"));
                if (partner != null) vals.put("author_id", partner);
            }
            int mid = env.create(MailDefs.MESSAGE, vals);
            env.notifyChatter(model, id, vals);
            out.add(mid);
        }
        return out;
    }

    /** Subscribes partners to the given records; returns follower row ids. */
    public static List<Integer> subscribe(Env env, String model, Collection<Integer> ids,
                                          Collection<Integer> partnerIds) throws Exception {
        return subscribe(env, model, ids, partnerIds, List.of(MT_COMMENT));
    }

    /** Subscribes partners with explicit follower subtype xmlids (mail.mt_comment, mail.mt_note). */
    public static List<Integer> subscribe(Env env, String model, Collection<Integer> ids,
                                          Collection<Integer> partnerIds,
                                          Collection<String> subtypes) throws Exception {
        String subtypeValue = subtypeValue(subtypes);
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            for (int partner : partnerIds) {
                List<Integer> existing = env.search(MailDefs.FOLLOWERS,
                        Query.of().domain(List.of(
                                List.of("res_model", "=", model),
                                List.of("res_id", "=", id),
                                List.of("partner_id", "=", partner))));
                if (!existing.isEmpty()) {
                    Map<String, Object> row = env.read(MailDefs.FOLLOWERS, existing,
                            List.of("active")).get(0);
                    if (!Values.bool(row.get("active")))
                        env.write(MailDefs.FOLLOWERS, existing,
                                Map.of("active", true, "subtype", subtypeValue));
                    out.add(existing.get(0));
                } else {
                    out.add(env.create(MailDefs.FOLLOWERS, Map.of(
                            "res_model", model, "res_id", id, "partner_id", partner,
                            "subtype", subtypeValue)));
                }
            }
        }
        return out;
    }

    private static String subtypeValue(Collection<String> subtypes) {
        Set<String> clean = new LinkedHashSet<>();
        if (subtypes != null)
            for (String raw : subtypes) {
                String value = raw == null ? "" : raw.trim();
                if (MT_COMMENT.equals(value) || MT_NOTE.equals(value)) clean.add(value);
            }
        return clean.isEmpty() ? MT_COMMENT : String.join(",", clean);
    }

    /** Unsubscribes partners by deactivating (tombstoning) follower rows. */
    public static int unsubscribe(Env env, String model, Collection<Integer> ids,
                                  Collection<Integer> partnerIds) throws Exception {
        Set<Integer> idsSet = new LinkedHashSet<>(ids);
        Set<Integer> partnersSet = new LinkedHashSet<>(partnerIds);
        int count = 0;
        for (Map<String, Object> row : env.searchRead(MailDefs.FOLLOWERS, List.of(), List.of())) {
            if (!idsSet.contains(integer(row.get("res_id")))
                    || !model.equals(row.get("res_model"))
                    || !partnersSet.contains(integer(row.get("partner_id")))
                    || !Values.bool(row.get("active"))) continue;
            env.write(MailDefs.FOLLOWERS, List.of(integer(row.get("id"))), Map.of("active", false));
            count++;
        }
        return count;
    }

    /** Schedules an activity on each record; returns the created activity ids. */
    public static List<Integer> scheduleActivity(Env env, String model, Collection<Integer> ids,
                                                 int activityTypeId, String summary,
                                                 String dateDeadline, int userId) throws Exception {
        Object days = env.read(MailDefs.ACTIVITY_TYPE, activityTypeId, "days_to_deadline");
        String deadline = dateDeadline != null ? dateDeadline
                : LocalDate.now().plusDays(days instanceof Number n ? n.intValue() : 1).toString();
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("res_model", model);
            vals.put("res_id", id);
            vals.put("activity_type_id", activityTypeId);
            vals.put("summary", summary == null ? "" : summary);
            vals.put("date_deadline", deadline);
            vals.put("user_id", userId);
            out.add(env.create(MailDefs.ACTIVITY, vals));
        }
        return out;
    }

    /** Records tracked field diffs against a previous record snapshot. */
    public static List<Integer> track(Env env, String model, Collection<Integer> ids,
                                      Object oldValues, Object trackedFields) throws Exception {
        if (!(oldValues instanceof Map<?, ?> old) || !(trackedFields instanceof Collection<?> fields))
            return List.of();
        List<Integer> out = new ArrayList<>();
        for (int id : ids) {
            Map<String, Object> row = env.read(model, List.of(id), List.of()).get(0);
            for (Object f : fields) {
                String name = String.valueOf(f);
                Object before = old.get(name);
                Object after = row.get(name);
                if (java.util.Objects.equals(before, after)) continue;
                out.add(postTracked(env, model, id, name, before, after));
            }
        }
        return out;
    }

    private static Integer integer(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }
}
