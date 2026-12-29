package jodoo.core.model;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.Registry;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * JSON schema and API documentation generator for the models of a Registry.
 * Projects the composed metadata IR (fields, methods, constraints, relations,
 * delegation links and annotation metadata) into stable JSON-friendly maps.
 */
public final class ModelApiSchema {
    public static final int SCHEMA_VERSION = 1;
    /** JSON Schema dialect of the embedded record payload schemas. */
    public static final String JSON_SCHEMA_DIALECT = "https://json-schema.org/draft/2020-12/schema";

    private ModelApiSchema() {}

    /** Document for every model in the registry, keyed by model name. */
    public static Map<String, Object> schema(Registry reg) {
        if (reg == null) throw new IllegalArgumentException("registry is required");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "model_api_index");
        out.put("json_schema_dialect", JSON_SCHEMA_DIALECT);
        out.put("schema_version", SCHEMA_VERSION);
        out.put("generation", reg.generation);
        Map<String, Object> models = new LinkedHashMap<>();
        for (String name : new java.util.TreeSet<>(reg.models.keySet()))
            models.put(name, schema(reg, name));
        out.put("models", models);
        return out;
    }

    /** Document for one model; unknown models raise IllegalArgumentException. */
    public static Map<String, Object> schema(Registry reg, String modelName) {
        if (reg == null) throw new IllegalArgumentException("registry is required");
        if (modelName == null || modelName.isBlank())
            throw new IllegalArgumentException("model name is required");
        jodoo.core.meta.Model m = reg.model(modelName);
        if (m == null) throw new IllegalArgumentException("unknown model " + modelName);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", "model_api");
        out.put("json_schema_dialect", JSON_SCHEMA_DIALECT);
        out.put("schema_version", SCHEMA_VERSION);
        out.put("model", m.name);
        out.put("modules", List.copyOf(m.mods));
        out.put("annotations", new LinkedHashMap<>(m.annotations));
        List<Object> sources = new ArrayList<>();
        for (jodoo.core.meta.ModelDef.AnnotationSource src : m.annotationSources)
            sources.add(src.toMap());
        out.put("annotation_sources", sources);
        out.put("annotation", m.annotations.get("annotation"));
        out.put("abstract", m.abstractModel);
        out.put("transient", m.transientModel);
        out.put("immutable", m.immutable);
        out.put("transient_max_hours", m.transientMaxHours);
        out.put("transient_max_count", m.transientMaxCount);
        out.put("rec_name", m.recName);
        out.put("rec_names_search", List.copyOf(m.recNamesSearch));
        out.put("description", m.description);
        out.put("order", m.order);
        out.put("parent_store", m.parentStore);
        out.put("parent_name", m.parentName);
        out.put("log_access", m.logAccess);
        out.put("sql_constraints",
                jodoo.core.meta.ModelIntrospector.sqlConstraints(m));
        out.put("kwargs_methods", List.copyOf(m.kwargsMethods));
        out.put("onchange_methods", jodoo.core.meta.ModelIntrospector.onchangeMethods(m));
        out.put("depends_context_methods", jodoo.core.meta.ModelIntrospector.contextDepends(m));
        out.put("private_methods", List.copyOf(m.privateMethods));
        out.put("readonly_methods", List.copyOf(m.readonlyMethods));
        out.put("ondelete_methods", new LinkedHashMap<>(m.ondeleteMethods));
        out.put("inherit", m.inheritChain());
        out.put("mixins", m.mixins());
        out.put("inherits", m.delegates());
        Map<String, Object> fields = new LinkedHashMap<>();
        for (FieldDef f : m.fields.values()) fields.put(f.name, fieldSchema(m, f));
        if (!m.abstractModel)
            fields.put("display_name",
                    fieldSchema(m, jodoo.core.meta.ModelIntrospector.displayNameField()));
        out.put("fields", fields);
        out.put("json_schema", recordJsonSchema(m));
        Map<String, Object> methods = new LinkedHashMap<>();
        for (String method : m.methodNames()) {
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("kind", m.methodKind(method).name());
            mm.put("layers", m.methodChain(method).size());
            mm.put("modules", m.methodChain(method));
            if (m.isPrivate(method)) mm.put("private", true);
            if (m.isReadonly(method)) mm.put("readonly", true);
            Boolean atUninstall = m.ondeleteMethods.get(method);
            if (atUninstall != null) mm.put("at_uninstall", atUninstall);
            methods.put(method, mm);
        }
        out.put("methods", methods);
        List<Object> constraints = new ArrayList<>();
        for (jodoo.core.meta.Constraint c : m.constraints()) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("fields", c.fields());
            cm.put("method", c.method());
            constraints.add(cm);
        }
        out.put("constraints", constraints);
        return out;
    }

    /** JSON document for every model. */
    public static String json(Registry reg) {
        return Json.stringify(schema(reg));
    }

    /** JSON document for one model. */
    public static String json(Registry reg, String modelName) {
        return Json.stringify(schema(reg, modelName));
    }

    /** Standard JSON Schema describing a record payload (write/create values). */
    private static Map<String, Object> recordJsonSchema(jodoo.core.meta.Model m) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("$schema", JSON_SCHEMA_DIALECT);
        schema.put("title", m.name);
        schema.put("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        List<String> required = new ArrayList<>();
        for (FieldDef f : m.fields.values()) {
            Map<String, Object> prop = jsonSchemaType(f);
            if (f.label != null) prop.put("title", f.label);
            if (f.readonly) prop.put("readOnly", true);
            if (f.isComputed()) prop.put("x-computed", true);
            if (f.comodel != null) prop.put("x-comodel", f.comodel);
            if (!f.selection.isEmpty()) prop.put("enum", List.copyOf(f.selection));
            if (f.defaultValue != null) prop.put("default", f.defaultValue);
            properties.put(f.name, prop);
            if (f.required && !f.isComputed()) required.add(f.name);
        }
        schema.put("properties", properties);
        if (!required.isEmpty()) schema.put("required", required);
        schema.put("additionalProperties", false);
        return schema;
    }

    private static Map<String, Object> jsonSchemaType(FieldDef f) {
        Map<String, Object> prop = new LinkedHashMap<>();
        switch (f.type) {
            case INTEGER, MANY2ONE -> prop.put("type", "integer");
            case FLOAT, MONETARY -> prop.put("type", "number");
            case BOOLEAN -> prop.put("type", "boolean");
            case ONE2MANY, MANY2MANY -> {
                prop.put("type", "array");
                Map<String, Object> items = new LinkedHashMap<>();
                items.put("type", "integer");
                prop.put("items", items);
            }
            case JSON -> { }
            default -> prop.put("type", "string");
        }
        return prop;
    }

    private static Map<String, Object> fieldSchema(jodoo.core.meta.Model m, FieldDef f) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("name", f.name);
        meta.put("type", f.type.name().toLowerCase(Locale.ROOT));
        meta.put("label", f.label);
        meta.put("string", f.label);
        meta.put("required", f.required);
        meta.put("readonly", f.readonly);
        meta.put("compute", f.isComputed());
        if (f.compute != null) meta.put("compute_expression", f.compute);
        if (f.computeMethod != null) meta.put("compute_method", f.computeMethod);
        if (f.computeVoid) meta.put("compute_void", true);
        if (!f.depends.isEmpty()) meta.put("depends", f.depends);
        List<String> contextDepends = f.computeMethod == null ? null
                : m.contextDepends.get(f.computeMethod);
        if (contextDepends != null && !contextDepends.isEmpty())
            meta.put("depends_context", List.copyOf(contextDepends));
        meta.put("store", f.store);
        meta.put("searchable", true);
        meta.put("sortable", true);
        meta.put("groupable", true);
        if (f.comodel != null) meta.put("comodel", f.comodel);
        if (f.type.isRelational() && f.comodel != null) meta.put("relation", f.comodel);
        if (f.inverse != null) meta.put("inverse", f.inverse);
        if (!f.selection.isEmpty()) {
            List<Object> selection = new ArrayList<>();
            for (String key : f.selection) selection.add(List.of(key, f.labelFor(key)));
            meta.put("selection", selection);
        }
        if (!f.selectionLabels.isEmpty())
            meta.put("selection_labels", new LinkedHashMap<>(f.selectionLabels));
        if (f.defaultValue != null) meta.put("default", f.defaultValue);
        if (f.ondelete != null) meta.put("ondelete", f.ondelete.name());
        if (f.digits >= 0) meta.put("digits", f.digits);
        if (f.precision != null) meta.put("precision", f.precision);
        if (f.currencyField != null) meta.put("currency_field", f.currencyField);
        if (!f.groups.isEmpty()) meta.put("groups", f.groups);
        meta.put("company_dependent", f.companyDependent);
        meta.put("translate", f.translate);
        if (f.maskPolicy != null) meta.put("mask", f.maskPolicy);
        if (!f.revealGroups.isEmpty()) meta.put("reveal_groups", f.revealGroups);
        if (f.protectMode != null) meta.put("protect", f.protectMode);
        if (f.keyId != null) meta.put("key_id", f.keyId);
        if (f.type.name().equals("GEOMETRY")) {
            meta.put("srid", f.srid);
            if (f.geometryType != null) meta.put("geometry_type", f.geometryType);
        }
        meta.put("track", f.track);
        meta.put("proxy", m.isProxyField(f.name));
        meta.put("help", f.help);
        meta.put("index", f.index);
        meta.put("copy", f.copy);
        meta.put("domain", f.domain);
        meta.put("context", f.context);
        if (m.proxyOf(f.name) != null)
            meta.put("related", m.proxyOf(f.name)[1] + "." + m.proxyOf(f.name)[2]);
        else if (f.related != null)
            meta.put("related", f.related);
        if (f.defaultMethod != null) meta.put("default_method", f.defaultMethod);
        if (f.inverseMethod != null) meta.put("inverse_method", f.inverseMethod);
        if (f.searchMethod != null) meta.put("search_method", f.searchMethod);
        return meta;
    }
}
