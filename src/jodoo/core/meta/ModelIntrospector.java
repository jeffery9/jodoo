package jodoo.core.meta;

import jodoo.core.FieldDef;
import jodoo.core.Model;
import jodoo.core.Registry;
import jodoo.core.RegistryManager;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Read-only model/field introspection shared by /admin and /jsonrpc fields_get. */
public final class ModelIntrospector {
    private ModelIntrospector() {}

    public static Map<String, Object> models(RegistryManager mgr) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generation", mgr.generation());
        Map<String, Object> models = new LinkedHashMap<>();
        for (Model m : mgr.current().models.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("modules", m.mods);
            entry.put("abstract", m.abstractModel);
            entry.put("rec_name", m.recName);
            entry.put("inherit", m.inheritChain());
            entry.put("mixins", m.mixins());
            entry.put("inherits", m.delegates());
            entry.put("fields", fieldMeta(m));
            entry.put("methods", m.methodNames());
            models.put(m.name, entry);
        }
        out.put("models", models);
        return out;
    }

    public static Map<String, Object> fieldMeta(Model m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("type", f.type.name().toLowerCase(Locale.ROOT));
            meta.put("string", f.label);
            meta.put("required", f.required);
            meta.put("readonly", f.readonly);
            meta.put("compute", f.compute != null);
            meta.put("store", f.store);
            if (!f.depends.isEmpty()) meta.put("depends", f.depends);
            meta.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
            meta.put("proxy", m.isProxyField(f.name));
            if (m.proxyOf(f.name) != null)
                meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
            if (f.defaultValue != null) meta.put("default", f.defaultValue);
            if (f.comodel != null) meta.put("comodel", f.comodel);
            if (f.inverse != null) meta.put("inverse", f.inverse);
            if (!f.selection.isEmpty()) meta.put("selection", f.selection);
            out.put(f.name, meta);
        }
        return out;
    }

    /** Compact fields_get projection used by /jsonrpc. */
    public static Map<String, Object> fieldsGet(Registry reg, String model) {
        Model m = reg.model(model);
        if (m == null) throw new IllegalArgumentException("unknown model " + model);
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("type", f.type.name().toLowerCase(Locale.ROOT));
            meta.put("string", f.label);
            meta.put("required", f.required);
            meta.put("readonly", f.readonly);
            meta.put("compute", f.compute != null);
            meta.put("store", f.store);
            if (!f.depends.isEmpty()) meta.put("depends", f.depends);
            meta.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
            meta.put("proxy", m.isProxyField(f.name));
            if (m.proxyOf(f.name) != null)
                meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
            if (f.defaultValue != null) meta.put("default", f.defaultValue);
            if (f.comodel != null) meta.put("comodel", f.comodel);
            if (f.inverse != null) meta.put("inverse", f.inverse);
            if (!f.selection.isEmpty()) meta.put("selection", f.selection);
            out.put(f.name, meta);
        }
        return out;
    }
}
