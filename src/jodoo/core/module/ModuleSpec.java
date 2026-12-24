package jodoo.core.module;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Parses JSON/map module declarations into {@link ModuleManifest} instances. */
public final class ModuleSpec {
    private ModuleSpec() {}

    @SuppressWarnings("unchecked")
    public static ModuleManifest fromMap(Map<String, Object> m) {
        String name = str(m.get("name"));
        ModuleManifest.Builder b = ModuleManifest.builder(name);
        if (m.containsKey("version")) b.version(str(m.get("version")));
        if (m.containsKey("summary")) b.summary(str(m.get("summary")));
        if (m.containsKey("short_desc")) b.shortDesc(str(m.get("short_desc")));
        if (m.containsKey("description")) b.description(str(m.get("description")));
        if (m.containsKey("author")) b.author(str(m.get("author")));
        if (m.containsKey("license")) b.license(str(m.get("license")));
        if (m.containsKey("category")) b.category(str(m.get("category")));
        if (m.containsKey("application")) b.application(Boolean.TRUE.equals(m.get("application")));
        if (m.containsKey("depends")) b.depends(strings(m.get("depends")));
        if (m.containsKey("excludes")) b.excludes(strings(m.get("excludes")));
        if (m.containsKey("auto_install")) b.autoInstall(Boolean.TRUE.equals(m.get("auto_install")));
        for (Object o : list(m, "models")) b.model(modelFromMap(asMap(o), name));
        for (Object o : list(m, "data")) {
            Map<String, Object> row = asMap(o);
            String xmlId = row.get("xml_id") != null ? str(row.get("xml_id")) : str(row.get("id"));
            boolean noupdate = Boolean.TRUE.equals(row.get("noupdate"));
            b.data(xmlId, str(row.get("model")), asMap(row.get("values")), noupdate);
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private static ModelDef modelFromMap(Map<String, Object> spec, String module) {
        String name = spec.get("name") == null ? "" : str(spec.get("name"));
        ModelDef.Builder b = ModelDef.define(module, name);
        if (Boolean.TRUE.equals(spec.get("abstract")) || Boolean.TRUE.equals(spec.get("mixin")))
            b.abstractModel(true);
        if (spec.containsKey("rec_name")) b.recName(str(spec.get("rec_name")));
        if (spec.containsKey("inherit")) b.inherit(strings(spec.get("inherit")).toArray(String[]::new));
        for (Map.Entry<String, Object> e : asMap(spec.get("inherits")).entrySet())
            b.inherits(e.getKey(), str(e.getValue()));
        for (Object o : list(spec, "fields")) b.field(FieldDef.fromMap(asMap(o)));
        for (Object o : list(spec, "methods")) {
            AddonMethod method = AddonMethod.fromMap(asMap(o));
            b.method(method.name(), method);
        }
        for (Object o : list(spec, "constraints")) {
            Map<String, Object> c = asMap(o);
            b.constraint(strings(c.get("fields")), str(c.get("method")));
        }
        return b.build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    private static List<Object> list(Map<String, Object> m, String key) {
        return m.get(key) instanceof List<?> l ? new ArrayList<>(l) : List.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static List<String> strings(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        List<String> out = new ArrayList<>();
        for (Object x : l) out.add(String.valueOf(x));
        return out;
    }
}
