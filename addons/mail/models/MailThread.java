package jodoo.addons.mail.models;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.orm.Record;

import java.util.List;

/** Abstract {@code mail.thread} mixin declared through the JDM developer model API. */
public class MailThread extends Record<MailThread> {
    public static final String _name = MailDefs.THREAD;
    public static final boolean _abstract = true;

    public List<Integer> message_post(Object... args) throws Exception {
        String body = args.length > 0 && args[0] != null ? String.valueOf(args[0]) : "";
        String subtype = args.length > 1 && args[1] != null
                ? String.valueOf(args[1]) : MailService.MT_COMMENT;
        String subject = args.length > 2 && args[2] != null ? String.valueOf(args[2]) : "";
        return MailService.post(env(), activeModelName(), ids(), body, subtype, subject);
    }

    public List<Integer> message_subscribe(Object... args) throws Exception {
        Env env = env();
        List<Integer> partners = args.length > 0 && args[0] != null
                ? Values.idsOf(args[0]) : MailService.currentPartnerIds(env);
        List<String> subtypes = args.length > 1 ? MailService.subtypeNames(args[1]) : null;
        return MailService.subscribe(env, activeModelName(), ids(), partners, subtypes);
    }

    public int message_unsubscribe(Object... args) throws Exception {
        Env env = env();
        List<Integer> partners = args.length > 0 && args[0] != null
                ? Values.idsOf(args[0]) : MailService.currentPartnerIds(env);
        return MailService.unsubscribe(env, activeModelName(), ids(), partners);
    }

    public boolean message_is_follower(Object... args) {
        Env env = env();
        Integer partner = args.length > 0 && args[0] instanceof Number n
                ? n.intValue() : MailService.currentPartner(env);
        if (partner == null || ids().isEmpty()) return false;
        return !env.search(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                List.of("res_model", "=", activeModelName()),
                List.of("res_id", "=", ids().get(0)),
                List.of("partner_id", "=", partner),
                List.of("active", "=", true)))).isEmpty();
    }

    public List<Integer> activity_schedule(Object... args) throws Exception {
        return MailService.scheduleActivity(env(), activeModelName(), ids(),
                ((Number) args[0]).intValue(),
                args.length > 1 && args[1] != null ? String.valueOf(args[1]) : "",
                args.length > 2 && args[2] != null ? String.valueOf(args[2]) : null,
                args.length > 3 && args[3] != null
                        ? ((Number) args[3]).intValue() : env().uid());
    }

    public List<Integer> message_track(Object... args) throws Exception {
        return MailService.track(env(), activeModelName(), ids(), args[0], args[1]);
    }
}
