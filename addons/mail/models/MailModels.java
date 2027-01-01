package jodoo.addons.mail.models;

import jodoo.core.meta.TrackHook;
import jodoo.core.module.AddonCode;
import jodoo.core.module.TrackHookProvider;
import jodoo.core.orm.Record;

import java.util.List;

/**
 * Compiled Java entry point for the {@code mail} addon, declared under
 * {@code code} in {@code manifest.toml}. Models are JDM model classes.
 */
public final class MailModels implements AddonCode, TrackHookProvider {
    @Override
    public String addon() { return "mail"; }

    @Override
    public TrackHook trackHook() { return MailTrackHook.INSTANCE; }

    @Override
    public List<Class<? extends Record<?>>> modelClasses() {
        return classes();
    }

    public static List<Class<? extends Record<?>>> classes() {
        return List.of(MailThread.class, MailChannel.class, MailMessage.class,
                MailFollowers.class, MailAlias.class, MailActivityType.class,
                MailActivity.class, MailInboundMessage.class);
    }
}
