package jodoo.core.meta;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Model;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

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
            entry.put("transient", m.transientModel);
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
            populate(meta, m, f);
            out.put(f.name, meta);
        }
        return out;
    }

    /** Compact fields_get projection used by /jsonrpc. */
    public static Map<String, Object> fieldsGet(Registry reg, String model) {
        return fieldsGet(reg, model, null);
    }

    /**
     * Compact fields_get projection with optional translation.
     * The translator receives a scope ({@code label:model.field} or
     * {@code selection:model.field}) and the source string.
     */
    public static Map<String, Object> fieldsGet(Registry reg, String model,
                                                BiFunction<String, String, String> translate) {
        Model m = reg.model(model);
        if (m == null) throw new IllegalArgumentException("unknown model " + model);
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            populate(meta, m, f, translate);
            out.put(f.name, meta);
        }
        return out;
    }

    /** OWCS §13.1 field_metadata projection: name/type plus Odoo capability flags. */
    private static void populate(Map<String, Object> meta, Model m, FieldDef f) {
        populate(meta, m, f, null);
    }

    private static void populate(Map<String, Object> meta, Model m, FieldDef f,
                                 BiFunction<String, String, String> translate) {
        meta.put("name", f.name);
        meta.put("type", f.type.name().toLowerCase(Locale.ROOT));
        meta.put("string", translate == null ? f.label
                : translate.apply("label:" + m.name + "." + f.name, f.label));
        meta.put("translate", f.translate);
        meta.put("required", f.required);
        meta.put("readonly", f.readonly);
        meta.put("compute", f.compute != null);
        meta.put("store", f.store);
        meta.put("searchable", f.store);
        meta.put("sortable", f.store);
        meta.put("groupable", f.store);
        if (f.comodel != null) {
            meta.put("comodel", f.comodel);
            if (f.type.isRelational()) meta.put("relation", f.comodel);
        }
        if (!f.depends.isEmpty()) meta.put("depends", f.depends);
        meta.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
        meta.put("proxy", m.isProxyField(f.name));
        if (m.proxyOf(f.name) != null)
            meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
        if (f.defaultValue != null) meta.put("default", f.defaultValue);
        if (f.digits >= 0) meta.put("digits", f.digits);
        if (f.precision != null) meta.put("precision", f.precision);
        if (f.currencyField != null) meta.put("currency_field", f.currencyField);
        if (f.inverse != null) meta.put("inverse", f.inverse);
        if (translate == null) {
            if (!f.selection.isEmpty()) {
                List<Object> pairs = new ArrayList<>();
                for (String key : f.selection) pairs.add(List.of(key, f.labelFor(key)));
                meta.put("selection", pairs);
            }
        } else if (!f.selection.isEmpty()) {
            List<Object> labels = new ArrayList<>();
            String scope = "selection:" + m.name + "." + f.name;
            for (String key : f.selection) {
                String tr = translate.apply(scope, key);
                String fallback = f.labelFor(key);
                labels.add(List.of(key, tr != null && !tr.equals(key) ? tr : fallback));
            }
            meta.put("selection", labels);
        }
    }
}
