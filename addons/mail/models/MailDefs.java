package jodoo.addons.mail.models;

import jodoo.core.meta.ModelDef;
import jodoo.core.module.ModelClassCompiler;
import jodoo.core.orm.Env;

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
        return ModelClassCompiler.compile("mail", MailModels.classes());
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
