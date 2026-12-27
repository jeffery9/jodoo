package jodoo.addons.mail.models;

import jodoo.core.meta.Method;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.TrackHook;
import jodoo.core.module.AddonCode;
import jodoo.core.module.TrackHookProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Compiled Java entry point for the {@code mail} addon, declared under
 * {@code code} in {@code manifest.toml}. Exposes the {@code mail.thread}
 * mixin, chatter models and their method layers to the module lifecycle.
 */
public final class MailModels implements AddonCode, TrackHookProvider {
    @Override
    public String addon() { return "mail"; }

    @Override
    public TrackHook trackHook() { return MailTrackHook.INSTANCE; }

    @Override
    public List<ModelSpec> models() {
        List<ModelSpec> out = new ArrayList<>();
        for (ModelDef d : MailDefs.defs())
            out.add(new ModelSpec(d.name, d.recName, List.copyOf(d.fields), d.abstractModel,
                    List.copyOf(d.inherit)));
        return out;
    }

    @Override
    public List<MethodSpec> methods() {
        List<MethodSpec> out = new ArrayList<>();
        for (ModelDef d : MailDefs.defs())
            for (Map.Entry<String, Method> e : d.methods.entrySet())
                out.add(new MethodSpec(d.name, e.getKey(), e.getValue()));
        return out;
    }
}
