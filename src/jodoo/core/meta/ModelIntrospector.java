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
            entry.put("immutable", m.immutable);
            entry.put("transient_max_hours", m.transientMaxHours);
            entry.put("transient_max_count", m.transientMaxCount);
            entry.put("rec_name", m.recName);
            entry.put("rec_names_search", m.recNamesSearch);
            entry.put("description", m.description);
            entry.put("order", m.order);
            entry.put("parent_store", m.parentStore);
            entry.put("parent_name", m.parentName);
            entry.put("log_access", m.logAccess);
            entry.put("sql_constraints", sqlConstraints(m));
            entry.put("constraints", constraints(m));
            entry.put("kwargs_methods", List.copyOf(m.kwargsMethods));
            entry.put("onchange_methods", onchangeMethods(m));
            entry.put("depends_context_methods", contextDepends(m));
            entry.put("private_methods", List.copyOf(m.privateMethods));
            entry.put("readonly_methods", List.copyOf(m.readonlyMethods));
            entry.put("ondelete_methods", new LinkedHashMap<>(m.ondeleteMethods));
            entry.put("annotations", m.annotations);
            entry.put("annotation_sources", annotationSources(m));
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

    /** Onchange trigger metadata projected as method name to trigger field list. */
    public static Map<String, Object> onchangeMethods(Model m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : m.onchangeMethods.entrySet())
            out.put(e.getKey(), List.copyOf(e.getValue()));
        return out;
    }

    /** Context dependency metadata projected as compute method name to context keys. */
    public static Map<String, Object> contextDepends(Model m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : m.contextDepends.entrySet())
            out.put(e.getKey(), List.copyOf(e.getValue()));
        return out;
    }

    /** Declarative unique constraints projected as name/fields/message maps. */
    public static List<Object> sqlConstraints(Model m) {
        List<Object> out = new ArrayList<>();
        for (SqlConstraintDef c : m.sqlConstraints()) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name());
            cm.put("fields", List.copyOf(c.fields()));
            if (c.message() != null && !c.message().isEmpty()) cm.put("message", c.message());
            out.add(cm);
        }
        return out;
    }

    /** Field constraint metadata projected as fields/method maps. */
    public static List<Object> constraints(Model m) {
        List<Object> out = new ArrayList<>();
        for (Constraint c : m.constraints()) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("fields", c.fields());
            cm.put("method", c.method());
            out.add(cm);
        }
        return out;
    }

    /** Odoo fields_get capability flags: JDM supports search, sort and grouping on every field kind. */
    public static void putCapabilities(Map<String, Object> meta) {
        meta.put("searchable", true);
        meta.put("sortable", true);
        meta.put("groupable", true);
    }

    /** Declaration sources (annotation kind, Java class, module) in composition order. */
    public static List<Object> annotationSources(Model m) {
        List<Object> out = new ArrayList<>();
        for (ModelDef.AnnotationSource src : m.annotationSources) out.add(src.toMap());
        return out;
    }

    /** Synthetic metadata for the automatic Odoo 20 display_name field. */
    public static FieldDef displayNameField() {
        return FieldDef.of("display_name", FieldType.CHAR)
                .label("Display Name")
                .computeMethod("_compute_display_name")
                .store(false)
                .readonly(true)
                .searchMethod("_search_display_name")
                .copy(false)
                .build();
    }

    public static Map<String, Object> fieldMeta(Model m) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> meta = new LinkedHashMap<>();
            populate(meta, m, f);
            out.put(f.name, meta);
        }
        if (!m.abstractModel) {
            Map<String, Object> meta = new LinkedHashMap<>();
            populate(meta, m, displayNameField());
            out.put("display_name", meta);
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
        if (!m.abstractModel) {
            Map<String, Object> meta = new LinkedHashMap<>();
            populate(meta, m, displayNameField(), translate);
            out.put("display_name", meta);
        }
        return out;
    }

    /** OWS §13.1 field_metadata projection: name/type plus Odoo capability flags. */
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
        meta.put("compute", f.isComputed());
        if (f.computeMethod != null) meta.put("compute_method", f.computeMethod);
        if (f.computeVoid) meta.put("compute_void", true);
        meta.put("store", f.store);
        putCapabilities(meta);
        if (f.comodel != null) {
            meta.put("comodel", f.comodel);
            if (f.type.isRelational()) meta.put("relation", f.comodel);
        }
        meta.put("relation", f.type.isRelational() ? f.comodel : null);
        if (f.type.isRelational() && f.inverse != null) meta.put("relation_field", f.inverse);
        else meta.put("relation_field", null);
        meta.put("model_field", null);
        boolean textual = f.type == FieldType.CHAR || f.type == FieldType.TEXT || f.type == FieldType.HTML;
        meta.put("trim", textual);
        meta.put("size", null);
        meta.put("min_display_digits", null);
        meta.put("groups", f.groups);
        meta.put("definition_record", null);
        meta.put("definition_record_field", null);
        meta.put("aggregator", null);
        meta.put("change_default", false);
        meta.put("falsy_value_label", null);
        meta.put("group_expand", null);
        if (!f.depends.isEmpty()) meta.put("depends", f.depends);
        List<String> contextDepends = f.computeMethod == null ? null
                : m.contextDepends.get(f.computeMethod);
        if (contextDepends != null && !contextDepends.isEmpty())
            meta.put("depends_context", List.copyOf(contextDepends));
        meta.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
        meta.put("proxy", m.isProxyField(f.name));
        meta.put("help", f.help);
        meta.put("index", f.index);
        meta.put("copy", f.copy);
        meta.put("domain", f.domain);
        meta.put("context", f.context);
        meta.put("company_dependent", f.companyDependent);
        if (f.maskPolicy != null) meta.put("mask", f.maskPolicy);
        if (!f.revealGroups.isEmpty()) meta.put("reveal_groups", f.revealGroups);
        if (f.protectMode != null) meta.put("protect", f.protectMode);
        if (f.keyId != null) meta.put("key_id", f.keyId);
        if (f.type == FieldType.GEOMETRY) {
            meta.put("srid", f.srid);
            if (f.geometryType != null) meta.put("geometry_type", f.geometryType);
        }
        meta.put("track", f.track);
        if (m.proxyOf(f.name) != null)
            meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
        else if (f.related != null)
            meta.put("related", f.related);
        else
            meta.put("related", null);
        if (f.defaultMethod != null) meta.put("default_method", f.defaultMethod);
        if (f.inverseMethod != null) meta.put("inverse_method", f.inverseMethod);
        if (f.searchMethod != null) meta.put("search_method", f.searchMethod);
        if (f.defaultValue != null) meta.put("default", f.defaultValue);
        meta.put("digits", f.digits >= 0 ? f.digits : null);
        if (f.precision != null) meta.put("precision", f.precision);
        meta.put("currency_field", f.currencyField);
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
