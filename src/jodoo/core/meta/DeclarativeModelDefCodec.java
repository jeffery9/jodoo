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
            fm.put("depends", f.depends);
            fm.put("store", f.store);
            fm.put("ondelete", f.ondelete == null ? null : f.ondelete.name());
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
        if (map.get("recName") != null) b.recName(str(map.get("recName")));
        List<String> recNamesSearch = strs(map.get("recNamesSearch"));
        if (!recNamesSearch.isEmpty()) b.recNamesSearch(recNamesSearch.toArray(String[]::new));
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
        b.readonly(Boolean.TRUE.equals(fm.get("readonly")));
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
        if (fm.get("ondelete") != null) b.ondelete(OnDelete.parse(str(fm.get("ondelete"))));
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
