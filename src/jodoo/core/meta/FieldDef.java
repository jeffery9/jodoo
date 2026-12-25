package jodoo.core.meta;

import jodoo.core.meta.OnDelete;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One field declaration; compute is a runtime expression stored as metadata. */
public final class FieldDef {
    public final String name;
    public final FieldType type;
    public final String label;
    public final boolean required;
    public final boolean readonly;
    public final String comodel;
    public final String inverse;
    public final List<String> selection;
    /** Odoo selection labels keyed by stored value; missing keys fall back to a humanized label. */
    public final Map<String, String> selectionLabels;
    public final Object defaultValue;
    public final String compute;
    public final List<String> depends;
    public final boolean store;
    public final OnDelete ondelete;
    /** Optional Odoo digits (decimal places, -1 when unset), named precision and currency field. */
    public final int digits;
    public final String precision;
    public final String currencyField;
    /** Odoo field-level groups attribute: group xmlids (or ids) permitted to access this field. */
    public final List<String> groups;
    /** R32 company-dependent JSON value: resolve via {company_id: value} with global fallback. */
    public final boolean companyDependent;
    /** Odoo translate=True: CHAR/TEXT/HTML values and SELECTION labels are localized per context lang. */
    public final boolean translate;
    /** R35 read-path mask policy: none, partial, email, phone, card, full. */
    public final String maskPolicy;
    /** R35 groups allowed to see the unmasked value. */
    public final List<String> revealGroups;
    /** R35 at-rest protection: null, encrypt (AES-GCM) or tokenize (HMAC-SHA256). */
    public final String protectMode;
    /** R35 key alias for at-rest protection, resolved through the secret registry. */
    public final String keyId;
    /** R36 spatial reference system id for GEOMETRY fields (default 4326). */
    public final int srid;
    /** R36 allowed geometry type constraint (POINT, POLYGON, ..., or GEOMETRY for any). */
    public final String geometryType;
    /** R26 Odoo track_visibility: generate a tracked chatter message when this field changes. */
    public final boolean track;

    private FieldDef(Builder b) {
        if ((b.digits >= 0 || b.precision != null)
                && b.type != FieldType.FLOAT && b.type != FieldType.MONETARY)
            throw new IllegalArgumentException("digits/precision requires float or monetary: " + b.name);
        if (b.currencyField != null && b.type != FieldType.MONETARY)
            throw new IllegalArgumentException("currency_field requires monetary: " + b.name);
        if (b.maskPolicy != null && !List.of("none", "partial", "email", "phone", "card", "full")
                .contains(b.maskPolicy))
            throw new IllegalArgumentException("invalid mask policy: " + b.maskPolicy);
        if (b.protectMode != null && !List.of("encrypt", "tokenize").contains(b.protectMode))
            throw new IllegalArgumentException("invalid protect mode: " + b.protectMode);
        if (b.protectMode != null && (b.keyId == null || b.keyId.isBlank()))
            throw new IllegalArgumentException("protect mode requires a key id: " + b.name);
        if (b.srid < 0 || b.srid > 999999)
            throw new IllegalArgumentException("invalid srid: " + b.srid);
        if ((b.srid != 0 || b.geometryType != null) && b.type != FieldType.GEOMETRY)
            throw new IllegalArgumentException("srid/geometry_type requires a geometry field: " + b.name);
        if (b.geometryType != null) jodoo.core.geo.GeoGeometry.Type.parse(b.geometryType);
        this.name = b.name;
        this.type = b.type;
        this.label = b.label != null ? b.label : b.name;
        this.required = b.required;
        this.readonly = b.readonly;
        this.comodel = b.comodel;
        this.inverse = b.inverse;
        this.selection = List.copyOf(b.selection);
        this.selectionLabels = Map.copyOf(b.selectionLabels);
        this.defaultValue = b.defaultValue;
        this.compute = b.compute;
        this.depends = List.copyOf(b.depends);
        this.store = b.store;
        this.ondelete = b.ondelete != null ? b.ondelete : OnDelete.defaultFor(type.name());
        this.digits = b.digits;
        this.precision = b.precision;
        this.currencyField = b.currencyField;
        this.groups = List.copyOf(b.groups);
        this.companyDependent = b.companyDependent;
        this.translate = b.translate;
        this.maskPolicy = b.maskPolicy;
        this.revealGroups = List.copyOf(b.revealGroups);
        this.protectMode = b.protectMode;
        this.keyId = b.keyId;
        this.srid = b.type == FieldType.GEOMETRY
                ? (b.srid > 0 ? b.srid : jodoo.core.geo.GeoGeometry.DEFAULT_SRID) : 0;
        this.geometryType = b.geometryType;
        this.track = b.track;
    }

    public static Builder of(String name, FieldType type) { return new Builder(name, type); }

    /** Odoo-style human-readable label for a selection key; explicit labels win over humanization. */
    public String labelFor(String key) {
        String explicit = selectionLabels.get(key);
        if (explicit != null && !explicit.isBlank()) return explicit;
        return humanize(key);
    }

    /** Turns snake_case selection keys such as "in_progress" into "In Progress". */
    public static String humanize(String key) {
        if (key == null || key.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        boolean upper = true;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c == '_' || c == '-') {
                if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') out.append(' ');
                upper = true;
                continue;
            }
            out.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        return out.toString().trim();
    }

    /** Builds a field from a JSON/map declaration (shared by /admin and module manifests). */
    @SuppressWarnings("unchecked")
    public static FieldDef fromMap(Map<String, Object> f) {
        FieldType t = FieldType.parse(str(f.get("type")));
        Builder b = of(str(f.get("name")), t);
        if (f.containsKey("label")) b.label(str(f.get("label")));
        if (f.containsKey("required")) b.required(Boolean.TRUE.equals(f.get("required")));
        if (f.containsKey("readonly")) b.readonly(Boolean.TRUE.equals(f.get("readonly")));
        if (f.containsKey("store")) b.store(Boolean.TRUE.equals(f.get("store")));
        if (f.containsKey("ondelete")) b.ondelete(str(f.get("ondelete")));
        if (f.containsKey("comodel")) b.comodel(str(f.get("comodel")));
        if (f.containsKey("inverse")) b.inverse(str(f.get("inverse")));
        if (f.containsKey("default")) b.defaultValue(f.get("default"));
        if (f.containsKey("selection")) {
            List<String> keys = new ArrayList<>();
            List<String[]> labels = new ArrayList<>();
            for (Object x : items(f.get("selection"))) {
                if (x instanceof List<?> p && p.size() >= 2) {
                    String k = str(p.get(0));
                    keys.add(k);
                    labels.add(new String[]{k, str(p.get(1))});
                } else if (x instanceof Map<?, ?> m && m.get("value") != null) {
                    String k = str(m.get("value"));
                    keys.add(k);
                    labels.add(new String[]{k, str(m.get("label"))});
                } else {
                    String k = str(x);
                    if (k != null) keys.add(k);
                }
            }
            b.selection(keys.toArray(String[]::new));
            for (String[] pair : labels) b.selectionLabel(pair[0], pair[1]);
        }
        if (f.get("selection_labels") instanceof Map<?, ?> labels) {
            for (Map.Entry<?, ?> e : labels.entrySet())
                b.selectionLabel(str(e.getKey()), str(e.getValue()));
        }
        if (f.containsKey("compute"))
            b.compute(str(f.get("compute")), strs(f.get("depends")).toArray(String[]::new));
        if (f.containsKey("groups")) b.groups(strs(f.get("groups")).toArray(String[]::new));
        if (f.containsKey("digits")) {
            Object d = f.get("digits");
            if (d instanceof Number n) b.digits(n.intValue());
            else if (d instanceof List<?> l && l.size() == 2) b.digits(((Number) l.get(1)).intValue());
            else if (d != null) b.precision(str(d));
        }
        if (f.containsKey("precision")) b.precision(str(f.get("precision")));
        if (f.containsKey("currency_field")) b.currencyField(str(f.get("currency_field")));
        if (f.containsKey("company_dependent"))
            b.companyDependent(Boolean.TRUE.equals(f.get("company_dependent")));
        if (f.containsKey("translate")) b.translate(Boolean.TRUE.equals(f.get("translate")));
        if (f.containsKey("mask")) b.mask(str(f.get("mask")), strs(f.get("reveal_groups")).toArray(String[]::new));
        if (f.containsKey("reveal_groups")) b.revealGroups(strs(f.get("reveal_groups")).toArray(String[]::new));
        if (f.containsKey("protect")) b.protect(str(f.get("protect")), str(f.get("key_id")));
        if (f.containsKey("key_id")) b.keyId(str(f.get("key_id")));
        if (f.containsKey("srid")) b.srid(Integer.parseInt(str(f.get("srid"))));
        if (f.containsKey("geometry_type")) b.geometryType(str(f.get("geometry_type")));
        if (f.containsKey("track")) b.track(Boolean.TRUE.equals(f.get("track")));
        return b.build();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static List<Object> items(Object o) {
        if (o instanceof List<?> l) return new ArrayList<>(l);
        if (o == null) return List.of();
        List<Object> out = new ArrayList<>();
        for (String part : String.valueOf(o).split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    private static List<String> strs(Object o) {
        if (o instanceof List<?> l) {
            List<String> out = new ArrayList<>();
            for (Object x : l) out.add(String.valueOf(x).trim());
            return out;
        }
        if (o == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : String.valueOf(o).split(",")) {
            String p = part.trim();
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    public static final class Builder {
        private final String name;
        private final FieldType type;
        private String label;
        private boolean required;
        private boolean readonly;
        private String comodel;
        private String inverse;
        private final List<String> selection = new ArrayList<>();
        private final Map<String, String> selectionLabels = new LinkedHashMap<>();
        private Object defaultValue;
        private String compute;
        private final List<String> depends = new ArrayList<>();
        private boolean store = true;
        private OnDelete ondelete;
        private int digits = -1;
        private String precision;
        private String currencyField;
        private final List<String> groups = new ArrayList<>();
        private boolean companyDependent;
        private boolean translate;
        private String maskPolicy;
        private final List<String> revealGroups = new ArrayList<>();
        private String protectMode;
        private String keyId;
        private int srid;
        private String geometryType;
        private boolean track;

        private Builder(String name, FieldType type) {
            if (name == null || !name.matches("[a-z][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid field name: " + name);
            this.name = name;
            this.type = type;
        }
        public Builder label(String v) { label = v; return this; }
        public Builder required(boolean v) { required = v; return this; }
        public Builder readonly(boolean v) { readonly = v; return this; }
        public Builder comodel(String v) { comodel = v; return this; }
        public Builder inverse(String v) { inverse = v; return this; }
        public Builder selection(String... v) {
            selection.clear();
            selectionLabels.clear();
            selection.addAll(List.of(v));
            return this;
        }
        /** Odoo selection label for a stored key; leaves key order untouched. */
        public Builder selectionLabel(String key, String label) {
            if (key == null || key.isBlank())
                throw new IllegalArgumentException("empty selection key");
            selectionLabels.put(key, label == null ? humanize(key) : label);
            return this;
        }
        /** Copies selection labels from another field definition during registry composition. */
        public Builder selectionLabels(FieldDef source) {
            if (source != null) selectionLabels.putAll(source.selectionLabels);
            return this;
        }
        public Builder defaultValue(Object v) { defaultValue = v; return this; }
        public Builder compute(String expr, String... deps) {
            compute = expr;
            depends.clear();
            depends.addAll(List.of(deps));
            if (expr != null) readonly = true;
            return this;
        }
        public Builder store(boolean v) { store = v; return this; }
        public Builder ondelete(OnDelete v) { ondelete = v; return this; }
        public Builder ondelete(String v) { ondelete = OnDelete.parse(v); return this; }
        /** Inline decimal places (0..18); Odoo digits=(total, decimal) passes the decimal part. */
        public Builder digits(int decimalPlaces) {
            if (decimalPlaces < 0 || decimalPlaces > 18)
                throw new IllegalArgumentException("digits out of range 0..18: " + decimalPlaces);
            digits = decimalPlaces;
            precision = null;
            return this;
        }
        /** Named decimal.precision entry (Odoo digits="Product Price"). */
        public Builder digits(String name) { return precision(name); }
        public Builder precision(String name) {
            if (name != null && name.isBlank())
                throw new IllegalArgumentException("empty decimal precision name");
            precision = name;
            if (name != null) digits = -1;
            return this;
        }
        /** Many2one field on the same model supplying currency decimal_places for MONETARY. */
        public Builder currencyField(String name) { currencyField = name; return this; }
        /** Restricts field access to the listed group xmlids (comma-separated entries are split). */
        public Builder groups(String... v) {
            for (String s : v) groups.addAll(strs(s));
            return this;
        }
        /** Enables R32 company-dependent JSON resolution for this field. */
        public Builder companyDependent(boolean v) { companyDependent = v; return this; }
        public Builder translate(boolean v) { translate = v; return this; }
        /** R35 read-path mask policy with optional reveal group xmlids or numeric ids. */
        public Builder mask(String policy, String... revealGroups) {
            maskPolicy = policy;
            this.revealGroups.clear();
            for (String s : revealGroups) this.revealGroups.addAll(strs(s));
            return this;
        }
        public Builder revealGroups(String... v) {
            for (String s : v) revealGroups.addAll(strs(s));
            return this;
        }
        /** R35 at-rest protection: "encrypt" (AES-GCM) or "tokenize" (deterministic HMAC). */
        public Builder protect(String mode, String keyId) {
            protectMode = mode;
            this.keyId = keyId;
            return this;
        }
        public Builder keyId(String v) { keyId = v; return this; }
        /** R36 spatial reference system id; defaults to EPSG:4326 for GEOMETRY fields. */
        public Builder srid(int v) { srid = v; return this; }
        /** R36 geometry type constraint (POINT, LINESTRING, POLYGON, MULTI*, GEOMETRY). */
        public Builder geometryType(String v) { geometryType = v; return this; }
        /** R26 Odoo track_visibility: emit a tracked diff message on change. */
        public Builder track(boolean v) { track = v; return this; }
        public FieldDef build() { return new FieldDef(this); }
    }
}
