package jodoo.addons.mail.models;

import jodoo.core.meta.CallContext;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;
import jodoo.core.meta.TrackHook;
import jodoo.core.orm.Env;
import jodoo.core.security.MaskingService;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * R26 automatic {@code _track_} diff generation for {@code mail.thread} models.
 * Invoked by {@code Env.write} on staged before/after snapshots so generated
 * chatter messages participate in the same undo/commit boundary and ACL context.
 */
public final class MailTrackHook implements TrackHook {
    public static final TrackHook INSTANCE = new MailTrackHook();
    private static final int MAX_RECORDS = 1000;
    private static final int MAX_FIELDS = 32;

    private MailTrackHook() {}

    @Override
    public void onWrite(CallContext ctx, String model,
                        Map<Integer, Map<String, Object>> before,
                        Map<Integer, Map<String, Object>> after,
                        Set<String> changedFields) throws Exception {
        Env env = Env.of(ctx);
        if (env == null || before == null || after == null || changedFields == null) return;
        Model def = env.reg.model(model);
        if (def == null || def.abstractModel || MailDefs.MESSAGE.equals(model)) return;
        if (env.reg.model(MailDefs.MESSAGE) == null
                || !def.mixins().contains(MailDefs.THREAD)) return;
        Set<String> tracked = new LinkedHashSet<>();
        for (String name : changedFields) {
            FieldDef f = def.fields.get(name);
            if (f == null || !f.track || f.compute != null || def.isProxyField(name)) continue;
            // At-rest encrypted or tokenized values must never be copied into chatter.
            if (f.protectMode != null && !"none".equals(f.protectMode)) continue;
            tracked.add(name);
            if (tracked.size() >= MAX_FIELDS) break;
        }
        if (tracked.isEmpty()) return;
        int count = 0;
        for (Map.Entry<Integer, Map<String, Object>> entry : after.entrySet()) {
            if (++count > MAX_RECORDS) break;
            int id = entry.getKey();
            Map<String, Object> old = before.get(id);
            if (old == null) continue;
            Map<String, Object> next = entry.getValue();
            for (String field : tracked) {
                Object oldValue = display(env, model, field, old.get(field));
                Object newValue = display(env, model, field, next.get(field));
                if (Objects.equals(oldValue, newValue)) continue;
                MailService.postTracked(env, model, id, field, oldValue, newValue);
            }
        }
    }

    /** Applies dynamic masking so tracked diffs never leak protected plaintext. */
    private static Object display(Env env, String model, String field, Object value) {
        return MaskingService.maskField(env, model, field, value);
    }
}
