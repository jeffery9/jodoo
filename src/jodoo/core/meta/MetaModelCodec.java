package jodoo.core.meta;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.store.Json;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bidirectional codec between declarative {@link ModelDef} instances and
 * Odoo-style meta-model records (ir.model / ir.model.fields / ir.model.constraint).
 * No Store access: identity resolution (comodel_id ↔ comodel name) is supplied
 * by the caller as an id-to-name map.
 */
public final class MetaModelCodec {
    private MetaModelCodec() {}

    public static Map<String, Object> encodeModelRow(ModelDef def, String state, List<String> modules) {
        String target = def.target();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", target);
        row.put("model", target);
        row.put("state", state);
        row.put("abstract", def.abstractModel);
        row.put("transient", def.transientModel);
        row.put("rec_name", def.recName);
        row.put("inherit", String.join(",", def.inherit));
        row.put("inherits", Json.stringify(def.delegates));
        row.put("modules", String.join(",", modules));
        return row;
    }

    public static Map<String, Object> encodeFieldRow(FieldDef f, int modelId, Integer comodelId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", f.name);
        row.put("model_id", modelId);
        row.put("field_description", f.label);
        row.put("ttype", f.type.name().toLowerCase(Locale.ROOT));
        row.put("required", f.required);
        row.put("readonly", f.readonly);
        row.put("store", f.store);
        row.put("ondelete", f.ondelete == null ? null : f.ondelete.name().toLowerCase(Locale.ROOT));
        row.put("comodel_id", comodelId);
        row.put("inverse", f.inverse);
        row.put("compute", f.compute);
        row.put("depends", String.join(",", f.depends));
        List<String> selection = new ArrayList<>();
        for (String key : f.selection) {
            String label = f.selectionLabels.get(key);
            selection.add(label == null ? key : key + "=" + label);
        }
        row.put("selection", String.join(",", selection));
        row.put("default_value", f.defaultValue == null ? null : Json.stringify(f.defaultValue));
        row.put("digits", f.digits >= 0 ? f.digits : null);
        row.put("precision", f.precision);
        row.put("currency_field", f.currencyField);
        row.put("groups", String.join(",", f.groups));
        row.put("mask_policy", f.maskPolicy);
        row.put("reveal_groups", String.join(",", f.revealGroups));
        row.put("protect_mode", f.protectMode);
        row.put("key_id", f.keyId);
        row.put("srid", f.type == FieldType.GEOMETRY ? f.srid : null);
        row.put("geometry_type", f.geometryType);
        row.put("track", f.track);
        return row;
    }

    public static Map<String, Object> encodeConstraintRow(int modelId, List<String> fields, String method) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("model_id", modelId);
        row.put("fields", String.join(",", fields));
        row.put("method", method);
        return row;
    }

    /** Rebuilds a ModelDef from an ir.model row plus its field and constraint rows. */
    public static ModelDef decodeModelDef(Map<String, Object> modelRow,
                                          List<Map<String, Object>> fieldRows,
                                          List<Map<String, Object>> constraintRows,
                                          Map<Integer, String> modelNamesById) {
        String name = str(modelRow.getOrDefault("model", modelRow.get("name")));
        String module = str(modelRow.get("modules"));
        if (module == null || module.isEmpty()) module = "meta";
        else module = module.split(",")[0].trim();
        ModelDef.Builder b = ModelDef.define(module, name);
        if (Boolean.TRUE.equals(modelRow.get("abstract"))) b.abstractModel(true);
        if (Boolean.TRUE.equals(modelRow.get("transient"))) b.transientModel(true);
        if (modelRow.get("rec_name") != null) b.recName(str(modelRow.get("rec_name")));
        List<String> parents = parseList(modelRow.get("inherit"));
        if (!parents.isEmpty()) b.inherit(parents.toArray(String[]::new));
        for (Map.Entry<String, String> e : parseMap(modelRow.get("inherits")).entrySet())
            b.inherits(e.getKey(), e.getValue());
        for (Map<String, Object> f : fieldRows) b.field(decodeField(f, modelNamesById));
        for (Map<String, Object> c : constraintRows)
            b.constraint(parseList(c.get("fields")), str(c.get("method")));
        return b.build();
    }

    /** Decodes a single field record (or an /admin field spec map). */
    public static FieldDef decodeField(Map<String, Object> row, Map<Integer, String> modelNamesById) {
        FieldType type = FieldType.parse(str(row.get("ttype") != null ? row.get("ttype") : row.get("type")));
        String fieldName = str(row.get("name"));
        FieldDef.Builder b = FieldDef.of(fieldName, type);
        if (row.get("field_description") != null) b.label(str(row.get("field_description")));
        else if (row.get("label") != null) b.label(str(row.get("label")));
        if (row.containsKey("required")) b.required(Boolean.TRUE.equals(row.get("required")));
        if (row.containsKey("readonly")) b.readonly(Boolean.TRUE.equals(row.get("readonly")));
        if (row.containsKey("store")) b.store(Boolean.TRUE.equals(row.get("store")));
        if (row.get("ondelete") != null) b.ondelete(str(row.get("ondelete")));
        if (row.get("comodel_id") != null) {
            String comodel = modelNamesById.get(num(row.get("comodel_id")));
            if (comodel == null)
                throw new IllegalArgumentException("unknown comodel_id " + row.get("comodel_id"));
            b.comodel(comodel);
        }
        if (row.get("comodel") != null) b.comodel(str(row.get("comodel")));
        if (type.isRelational() && row.get("comodel") == null && row.get("comodel_id") == null)
            throw new IllegalArgumentException("relational field requires comodel: " + fieldName);
        if (row.get("inverse") != null) b.inverse(str(row.get("inverse")));
        List<String> selection = parseList(row.get("selection"));
        if (!selection.isEmpty()) {
            List<String> keys = new ArrayList<>();
            List<String[]> labels = new ArrayList<>();
            for (String entry : selection) {
                int eq = entry.indexOf('=');
                if (eq > 0) {
                    String key = entry.substring(0, eq).trim();
                    keys.add(key);
                    labels.add(new String[]{key, entry.substring(eq + 1).trim()});
                } else keys.add(entry);
            }
            b.selection(keys.toArray(String[]::new));
            for (String[] pair : labels) b.selectionLabel(pair[0], pair[1]);
        }
        if (row.get("default_value") != null) b.defaultValue(decodeJson(row.get("default_value")));
        else if (row.get("default") != null) b.defaultValue(row.get("default"));
        if (row.get("digits") instanceof Number n) b.digits(n.intValue());
        else if (row.get("digits") instanceof String s && s.matches("\\d+")) b.digits(Integer.parseInt(s));
        else if (row.get("digits") != null) b.precision(str(row.get("digits")));
        if (row.get("precision") != null) b.precision(str(row.get("precision")));
        if (row.get("currency_field") != null) b.currencyField(str(row.get("currency_field")));
        String compute = str(row.get("compute"));
        if (compute != null && !compute.isEmpty())
            b.compute(compute, parseList(row.get("depends")).toArray(String[]::new));
        List<String> groups = parseList(row.get("groups"));
        if (!groups.isEmpty()) b.groups(groups.toArray(String[]::new));
        List<String> revealGroups = parseList(row.get("reveal_groups"));
        if (row.get("mask_policy") != null)
            b.mask(str(row.get("mask_policy")), revealGroups.toArray(String[]::new));
        else if (!revealGroups.isEmpty())
            b.revealGroups(revealGroups.toArray(String[]::new));
        if (row.get("protect_mode") != null)
            b.protect(str(row.get("protect_mode")), str(row.get("key_id")));
        else if (row.get("key_id") != null)
            b.keyId(str(row.get("key_id")));
        if (row.get("srid") != null) b.srid(num(row.get("srid")));
        if (row.get("geometry_type") != null) b.geometryType(str(row.get("geometry_type")));
        if (row.get("track") != null) b.track(Boolean.TRUE.equals(row.get("track")));
        return b.build();
    }

    static Object decodeJson(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v);
        try { return Json.parse(s); }
        catch (IllegalArgumentException e) { return s; }
    }

    static List<String> parseList(Object v) {
        if (v == null) return List.of();
        if (v instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object x : l) out.add(String.valueOf(x).trim());
            return out;
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return List.of();
        if (s.startsWith("[")) {
            try {
                List<String> out = new ArrayList<>();
                for (Object x : (List<?>) Json.parse(s)) out.add(String.valueOf(x).trim());
                return out;
            } catch (IllegalArgumentException e) { /* fall through to comma-separated */ }
        }
        List<String> out = new ArrayList<>();
        for (String part : s.split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static Map<String, String> parseMap(Object v) {
        if (v == null) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), str(e.getValue()));
            return out;
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty() || "{}".equals(s)) return out;
        try {
            for (Map.Entry<String, Object> e : ((Map<String, Object>) Json.parse(s)).entrySet())
                out.put(e.getKey(), str(e.getValue()));
        } catch (IllegalArgumentException | ClassCastException e) {
            throw new IllegalArgumentException("invalid inherits map: " + s);
        }
        return out;
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
