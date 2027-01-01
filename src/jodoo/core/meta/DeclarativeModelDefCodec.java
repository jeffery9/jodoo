package jodoo.core.meta;

import jodoo.core.meta.Constraint;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.OnDelete;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON codec for the declarative portion of {@link ModelDef} used by the
 * cross-worker registry journal. It preserves fields, constraints, inheritance
 * links and metadata, and deliberately omits Java {@code Method} layers: Java
 * functions cannot be serialized across processes, so every node must supply
 * method layers in its own {@code baseDefs} or register them locally.
 *
 * <p>Pure codec: no {@code Store} access and no generation state.</p>
 */
public final class DeclarativeModelDefCodec {
    private DeclarativeModelDefCodec() {}

    /** Encodes a complete declarative delta set as a JSON array string. */
    public static String encode(List<ModelDef> defs) {
        if (defs == null) throw new IllegalArgumentException("defs is required");
        List<Object> out = new ArrayList<>();
        for (ModelDef def : defs) out.add(encode(def));
        return Json.stringify(out);
    }

    /** Decodes a JSON array string produced by {@link #encode(List)}. */
    @SuppressWarnings("unchecked")
    public static List<ModelDef> decode(String json) {
        if (json == null) throw new IllegalArgumentException("json is required");
        Object parsed = Json.parse(json);
        if (!(parsed instanceof List<?> list))
            throw new IllegalArgumentException("declarative defs must be a JSON array");
        List<ModelDef> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> m))
                throw new IllegalArgumentException("declarative def must be a JSON object");
            out.add(decode((Map<String, Object>) m));
        }
        return List.copyOf(out);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> encode(ModelDef def) {
        if (def == null) throw new IllegalArgumentException("def is required");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("module", def.module);
        out.put("name", def.name);
        out.put("inherit", def.inherit);
        out.put("recName", def.recName);
        out.put("recNamesSearch", def.recNamesSearch);
        out.put("abstractModel", def.abstractModel);
        out.put("transientModel", def.transientModel);
        out.put("immutable", def.immutable);
        out.put("transientMaxHours", def.transientMaxHours);
        out.put("transientMaxCount", def.transientMaxCount);
        out.put("description", def.description);
        out.put("order", def.order);
        out.put("parentStore", def.parentStore);
        if (def.parentNameDeclared) out.put("parentName", def.parentName);
        out.put("logAccess", def.logAccess);
        List<Object> sqlConstraints = new ArrayList<>();
        for (SqlConstraintDef c : def.sqlConstraints) {
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("name", c.name());
            cm.put("fields", List.copyOf(c.fields()));
            cm.put("message", c.message());
            sqlConstraints.add(cm);
        }
        out.put("sqlConstraints", sqlConstraints);
        out.put("kwargsMethods", List.copyOf(def.kwargsMethods));
        Map<String, Object> onchange = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : def.onchangeMethods.entrySet())
            onchange.put(e.getKey(), List.copyOf(e.getValue()));
        out.put("onchangeMethods", onchange);
        Map<String, Object> contextDepends = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : def.contextDepends.entrySet())
            contextDepends.put(e.getKey(), List.copyOf(e.getValue()));
        out.put("contextDepends", contextDepends);
        out.put("privateMethods", List.copyOf(def.privateMethods));
        out.put("readonlyMethods", List.copyOf(def.readonlyMethods));
        out.put("ondeleteMethods", new LinkedHashMap<>(def.ondeleteMethods));
        out.put("annotations", def.annotations);
        List<Object> annotationSources = new ArrayList<>();
        for (ModelDef.AnnotationSource src : def.annotationSources)
            annotationSources.add(src.toMap());
        out.put("annotation_sources", annotationSources);
        out.put("delegates", def.delegates);
        List<Object> fields = new ArrayList<>();
        for (FieldDef f : def.fields) {
            Map<String, Object> fm = new LinkedHashMap<>();
            fm.put("name", f.name);
            fm.put("type", f.type.name());
            fm.put("label", f.label);
            fm.put("required", f.required);
            fm.put("readonly", f.readonly);
            fm.put("comodel", f.comodel);
            fm.put("inverse", f.inverse);
            fm.put("selection", f.selection);
            fm.put("selectionLabels", f.selectionLabels);
            fm.put("default", f.defaultValue);
            fm.put("compute", f.compute);
            fm.put("computeMethod", f.computeMethod);
            fm.put("computeVoid", f.computeVoid);
            fm.put("depends", f.depends);
            fm.put("store", f.store);
            fm.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
            fm.put("digits", f.digits >= 0 ? f.digits : null);
            fm.put("precision", f.precision);
            fm.put("currencyField", f.currencyField);
            fm.put("groups", f.groups);
            fm.put("companyDependent", f.companyDependent);
            fm.put("translate", f.translate);
            fm.put("maskPolicy", f.maskPolicy);
            fm.put("revealGroups", f.revealGroups);
            fm.put("protectMode", f.protectMode);
            fm.put("keyId", f.keyId);
            fm.put("srid", f.srid);
            fm.put("geometryType", f.geometryType);
            fm.put("track", f.track);
            fm.put("help", f.help);
            fm.put("index", f.index);
            fm.put("copy", f.copy);
            fm.put("domain", f.domain);
            fm.put("context", f.context);
            fm.put("related", f.related);
            fm.put("default_method", f.defaultMethod);
            fm.put("inverse_method", f.inverseMethod);
            fm.put("search_method", f.searchMethod);
            fields.add(fm);
        }
        out.put("fields", fields);
        List<Object> constraints = new ArrayList<>();
        for (Constraint c : def.constraints)
            constraints.add(Map.of("fields", c.fields(), "method", c.method()));
        out.put("constraints", constraints);
        return out;
    }

    @SuppressWarnings("unchecked")
    public static ModelDef decode(Map<String, Object> map) {
        if (map == null) throw new IllegalArgumentException("def map is required");
        String module = str(map.get("module"));
        if (module == null || module.isBlank()) module = "dyn";
        String name = str(map.get("name"));
        if (name == null) throw new IllegalArgumentException("declarative def requires name");
        ModelDef.Builder b = ModelDef.define(module, name);
        b.inherit(strs(map.get("inherit")).toArray(String[]::new));
        b.abstractModel(Boolean.TRUE.equals(map.get("abstractModel")));
        if (Boolean.TRUE.equals(map.get("transientModel"))) b.transientModel(true);
        if (Boolean.TRUE.equals(map.get("immutable"))) b.immutable(true);
        if (map.get("transientMaxHours") instanceof Number n && n.intValue() > 0)
            b.transientMaxHours(n.intValue());
        if (map.get("transientMaxCount") instanceof Number n && n.intValue() > 0)
            b.transientMaxCount(n.intValue());
        if (map.get("annotations") instanceof Map<?, ?> am)
            for (Map.Entry<?, ?> e : am.entrySet())
                if (e.getKey() != null && e.getValue() != null)
                    b.annotation(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        if (map.get("annotation_sources") instanceof List<?> sources)
            for (Object item : sources)
                if (item instanceof Map<?, ?> sm && sm.get("annotation") != null)
                    b.annotationSource(String.valueOf(sm.get("annotation")),
                            sm.get("java_class") == null ? null : String.valueOf(sm.get("java_class")),
                            sm.get("module") == null ? null : String.valueOf(sm.get("module")));
        if (map.get("recName") != null) b.recName(str(map.get("recName")));
        List<String> recNamesSearch = strs(map.get("recNamesSearch"));
        if (!recNamesSearch.isEmpty()) b.recNamesSearch(recNamesSearch.toArray(String[]::new));
        if (map.get("description") != null && !str(map.get("description")).isBlank())
            b.description(str(map.get("description")));
        if (map.get("order") != null && !str(map.get("order")).isBlank())
            b.order(str(map.get("order")));
        if (Boolean.TRUE.equals(map.get("parentStore"))) b.parentStore(true);
        if (map.get("parentName") != null) b.parentName(str(map.get("parentName")));
        if (Boolean.TRUE.equals(map.get("logAccess"))) b.logAccess(true);
        if (map.get("sqlConstraints") instanceof List<?> sqls) {
            for (Object item : sqls) {
                if (!(item instanceof Map<?, ?> sm))
                    throw new IllegalArgumentException("sql constraint declaration must be an object");
                String cname = str(sm.get("name"));
                if (cname == null || cname.isBlank())
                    throw new IllegalArgumentException("sql constraint requires name");
                List<String> cfields = strs(sm.get("fields"));
                b.sqlConstraint(cname, cfields, str(sm.get("message")));
            }
        }
        if (map.get("kwargsMethods") instanceof List<?> kws)
            for (String kwMethod : strs(kws)) b.kwargsMethod(kwMethod);
        if (map.get("onchangeMethods") instanceof Map<?, ?> om)
            for (Map.Entry<?, ?> e : om.entrySet())
                b.onchangeMethod(String.valueOf(e.getKey()), strs(e.getValue()).toArray(String[]::new));
        if (map.get("contextDepends") instanceof Map<?, ?> cd)
            for (Map.Entry<?, ?> e : cd.entrySet())
                b.contextDepends(String.valueOf(e.getKey()), strs(e.getValue()).toArray(String[]::new));
        if (map.get("privateMethods") instanceof List<?> pm)
            for (String method : strs(pm)) b.privateMethod(method);
        if (map.get("readonlyMethods") instanceof List<?> rm)
            for (String method : strs(rm)) b.readonlyMethod(method);
        if (map.get("ondeleteMethods") instanceof Map<?, ?> om)
            for (Map.Entry<?, ?> e : om.entrySet())
                b.ondeleteMethod(String.valueOf(e.getKey()), Boolean.TRUE.equals(e.getValue()));
        if (map.get("delegates") instanceof Map<?, ?> dm) {
            for (Map.Entry<?, ?> e : dm.entrySet())
                b.delegate(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        if (!(map.get("fields") instanceof List<?> fields))
            throw new IllegalArgumentException("declarative def requires fields list");
        for (Object item : fields) {
            if (!(item instanceof Map<?, ?> fm))
                throw new IllegalArgumentException("field declaration must be an object");
            b.field(decodeField((Map<String, Object>) fm));
        }
        if (map.get("constraints") instanceof List<?> constraints) {
            for (Object item : constraints) {
                if (!(item instanceof Map<?, ?> cm))
                    throw new IllegalArgumentException("constraint declaration must be an object");
                b.constraint(strs(cm.get("fields")), str(cm.get("method")));
            }
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private static FieldDef decodeField(Map<String, Object> fm) {
        String name = str(fm.get("name"));
        FieldType type = FieldType.parse(str(fm.get("type")));
        FieldDef.Builder b = FieldDef.of(name, type);
        if (fm.get("label") != null) b.label(str(fm.get("label")));
        b.required(Boolean.TRUE.equals(fm.get("required")));
        boolean readonly = Boolean.TRUE.equals(fm.get("readonly"));
        b.readonly(readonly);
        b.store(!Boolean.FALSE.equals(fm.get("store")));
        if (fm.get("comodel") != null) b.comodel(str(fm.get("comodel")));
        if (fm.get("inverse") != null) b.inverse(str(fm.get("inverse")));
        List<String> selection = strs(fm.get("selection"));
        if (!selection.isEmpty()) b.selection(selection.toArray(String[]::new));
        if (fm.get("selectionLabels") instanceof Map<?, ?> labels)
            for (Map.Entry<?, ?> e : labels.entrySet())
                b.selectionLabel(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        if (fm.containsKey("default")) b.defaultValue(fm.get("default"));
        if (fm.get("compute") != null)
            b.compute(str(fm.get("compute")), strs(fm.get("depends")).toArray(String[]::new));
        if (fm.get("computeMethod") != null)
            b.computeMethod(str(fm.get("computeMethod")), strs(fm.get("depends")).toArray(String[]::new));
        if (Boolean.TRUE.equals(fm.get("computeVoid"))) b.computeVoid(true);
        if (fm.get("ondelete") != null) b.ondelete(OnDelete.parse(str(fm.get("ondelete"))));
        if (fm.get("digits") instanceof Number n && n.intValue() >= 0) b.digits(n.intValue());
        if (fm.get("precision") != null) b.precision(str(fm.get("precision")));
        if (fm.get("currencyField") != null) b.currencyField(str(fm.get("currencyField")));
        if (fm.get("groups") != null) b.groups(strs(fm.get("groups")).toArray(String[]::new));
        if (Boolean.TRUE.equals(fm.get("companyDependent"))) b.companyDependent(true);
        if (Boolean.TRUE.equals(fm.get("translate"))) b.translate(true);
        if (fm.get("maskPolicy") != null)
            b.mask(str(fm.get("maskPolicy")), strs(fm.get("revealGroups")).toArray(String[]::new));
        if (fm.get("protectMode") != null) b.protect(str(fm.get("protectMode")), str(fm.get("keyId")));
        if (fm.get("srid") instanceof Number n) b.srid(n.intValue());
        if (fm.get("geometryType") != null) b.geometryType(str(fm.get("geometryType")));
        if (Boolean.TRUE.equals(fm.get("track"))) b.track(true);
        if (fm.get("help") != null) b.help(str(fm.get("help")));
        if (Boolean.TRUE.equals(fm.get("index"))) b.index(true);
        if (fm.containsKey("copy") && fm.get("copy") != null)
            b.copy(Boolean.TRUE.equals(fm.get("copy")));
        if (fm.get("domain") != null) {
            Object d = fm.get("domain");
            if (d instanceof List<?> l) b.domain(l);
            else b.domain(str(d));
        }
        if (fm.get("context") != null) b.context(str(fm.get("context")));
        if (fm.get("related") != null) {
            b.related(str(fm.get("related")));
            if (!readonly) b.readonly(false);
        }
        if (fm.get("default_method") != null) b.defaultMethod(str(fm.get("default_method")));
        if (fm.get("inverse_method") != null) b.inverseMethod(str(fm.get("inverse_method")));
        if (fm.get("search_method") != null) b.searchMethod(str(fm.get("search_method")));
        return b.build();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static List<String> strs(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) if (x != null) out.add(String.valueOf(x));
        return out;
    }
}
