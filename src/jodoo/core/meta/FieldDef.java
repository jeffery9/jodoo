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
    /** Java compute method name (model method layer); null for expression computes. */
    public final String computeMethod;
    /** True when the Java compute method returns void and assigns the field via set(). */
    public final boolean computeVoid;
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
    /** Odoo help text (metadata only). */
    public final String help;
    /** Odoo index=True storage hint (no uniqueness semantics). */
    public final boolean index;
    /** Odoo copy=True: field participates in Record.copy. */
    public final boolean copy;
    /** Odoo relation domain metadata (string form). */
    public final String domain;
    /** Odoo relation context metadata (string form). */
    public final String context;
    /** Odoo related path evaluated through existing ORM/Values semantics. */
    public final String related;
    /** Public static model method name providing the field default value. */
    public final String defaultMethod;
    /** Public instance model method name writing this computed field back on write. */
    public final String inverseMethod;
    /** Public static model method name replacing this field's domain predicate. */
    public final String searchMethod;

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
        if (b.compute != null && b.computeMethod != null)
            throw new IllegalArgumentException("field cannot have both compute and compute_method: " + b.name);
        if (b.computeVoid && b.computeMethod == null)
            throw new IllegalArgumentException("compute_void requires compute_method: " + b.name);
        if (b.related != null) {
            if (b.compute != null || b.computeMethod != null)
                throw new IllegalArgumentException("field cannot have both compute and related: " + b.name);
            String[] segs = b.related.split("\\.", -1);
            if (b.related.isBlank() || segs.length == 0)
                throw new IllegalArgumentException("invalid related path: " + b.related);
            for (String seg : segs)
                if (!seg.matches("[a-z_][a-z0-9_]*"))
                    throw new IllegalArgumentException("invalid related path: " + b.related);
        }
        if (b.defaultMethod != null) {
            if (!b.defaultMethod.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid default method name: " + b.defaultMethod);
            if (b.defaultValue != null)
                throw new IllegalArgumentException("field cannot have both default value and default method: " + b.name);
        }
        if (b.inverseMethod != null) {
            if (!b.inverseMethod.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid inverse method name: " + b.inverseMethod);
            if (b.compute == null && b.computeMethod == null && b.related == null)
                throw new IllegalArgumentException("inverse_method requires a computed field: " + b.name);
        }
        if (b.searchMethod != null && !b.searchMethod.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("invalid search method name: " + b.searchMethod);
        if (b.ondelete == OnDelete.SET_DEFAULT && !b.type.isRelational())
            throw new IllegalArgumentException("ondelete set_default requires a relation field: " + b.name);
        if (b.help != null && b.help.isBlank())
            throw new IllegalArgumentException("help must not be blank: " + b.name);
        if (b.domain != null && b.domain.isBlank())
            throw new IllegalArgumentException("domain must not be blank: " + b.name);
        if (b.context != null && b.context.isBlank())
            throw new IllegalArgumentException("context must not be blank: " + b.name);
        this.name = b.name;
        this.type = b.type;
        String defaultLabel = b.type == FieldType.MANY2ONE && b.name.endsWith("_id")
                ? humanize(b.name.substring(0, b.name.length() - 3)) : humanize(b.name);
        this.label = b.label != null ? b.label : defaultLabel;
        this.required = b.required;
        this.readonly = b.readonly;
        this.comodel = b.comodel;
        this.inverse = b.inverse;
        this.selection = List.copyOf(b.selection);
        this.selectionLabels = Map.copyOf(b.selectionLabels);
        this.defaultValue = b.defaultValue;
        this.compute = b.compute;
        this.computeMethod = b.computeMethod;
        this.computeVoid = b.computeVoid;
        List<String> effectiveDepends = new ArrayList<>();
        if (b.related != null) effectiveDepends.add(b.related);
        for (String dep : b.depends) if (!effectiveDepends.contains(dep)) effectiveDepends.add(dep);
        this.depends = List.copyOf(effectiveDepends);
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
        this.help = b.help;
        this.index = b.index;
        this.copy = b.copy;
        this.domain = b.domain;
        this.context = b.context;
        this.related = b.related;
        this.defaultMethod = b.defaultMethod;
        this.inverseMethod = b.inverseMethod;
        this.searchMethod = b.searchMethod;
    }

    private FieldDef(FieldDef src, boolean computeVoid) {
        this(src, computeVoid, src.depends);
    }

    private FieldDef(FieldDef src, boolean computeVoid, List<String> depends) {
        this.name = src.name;
        this.type = src.type;
        this.label = src.label;
        this.required = src.required;
        this.readonly = src.readonly;
        this.comodel = src.comodel;
        this.inverse = src.inverse;
        this.selection = src.selection;
        this.selectionLabels = src.selectionLabels;
        this.defaultValue = src.defaultValue;
        this.compute = src.compute;
        this.computeMethod = src.computeMethod;
        this.computeVoid = computeVoid;
        this.depends = List.copyOf(depends);
        this.store = src.store;
        this.ondelete = src.ondelete;
        this.digits = src.digits;
        this.precision = src.precision;
        this.currencyField = src.currencyField;
        this.groups = src.groups;
        this.companyDependent = src.companyDependent;
        this.translate = src.translate;
        this.maskPolicy = src.maskPolicy;
        this.revealGroups = src.revealGroups;
        this.protectMode = src.protectMode;
        this.keyId = src.keyId;
        this.srid = src.srid;
        this.geometryType = src.geometryType;
        this.track = src.track;
        this.help = src.help;
        this.index = src.index;
        this.copy = src.copy;
        this.domain = src.domain;
        this.context = src.context;
        this.related = src.related;
        this.defaultMethod = src.defaultMethod;
        this.inverseMethod = src.inverseMethod;
        this.searchMethod = src.searchMethod;
    }

    /** Returns a copy of this field marked as computed by a void Java compute method. */
    public FieldDef withComputeVoid() {
        if (computeMethod == null)
            throw new IllegalArgumentException("compute_void requires compute_method: " + name);
        return computeVoid ? this : new FieldDef(this, true);
    }

    /** Returns a copy merging additional dependency paths (deduplicated, order-preserving). */
    public FieldDef withDepends(List<String> extra) {
        if (extra == null || extra.isEmpty()) return this;
        if (!isComputed())
            throw new IllegalArgumentException("depends requires a computed field: " + name);
        List<String> merged = new ArrayList<>(depends);
        for (String dep : extra) if (dep != null && !merged.contains(dep)) merged.add(dep);
        if (merged.equals(depends)) return this;
        return new FieldDef(this, computeVoid, merged);
    }

    public static Builder of(String name, FieldType type) { return new Builder(name, type); }

    /** True when this field is computed by an expression or a Java compute method. */
    public boolean isComputed() { return compute != null || computeMethod != null || related != null; }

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
        boolean readonly = Boolean.TRUE.equals(f.get("readonly"));
        if (f.containsKey("readonly")) b.readonly(readonly);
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
        if (f.containsKey("compute_method")) {
            b.computeMethod(str(f.get("compute_method")), strs(f.get("depends")).toArray(String[]::new));
            if (Boolean.TRUE.equals(f.get("compute_void"))) b.computeVoid(true);
        }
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
        if (f.containsKey("help")) b.help(str(f.get("help")));
        if (f.containsKey("index")) b.index(Boolean.TRUE.equals(f.get("index")));
        if (f.containsKey("copy")) b.copy(Boolean.TRUE.equals(f.get("copy")));
        if (f.containsKey("domain")) {
            Object d = f.get("domain");
            if (d instanceof List<?> l) b.domain(l);
            else b.domain(str(d));
        }
        if (f.containsKey("context")) b.context(str(f.get("context")));
        if (f.containsKey("related") && f.get("related") != null) {
            b.related(str(f.get("related")));
            if (!readonly) b.readonly(false);
        }
        if (f.containsKey("default_method")) b.defaultMethod(str(f.get("default_method")));
        if (f.containsKey("inverse_method")) b.inverseMethod(str(f.get("inverse_method")));
        if (f.containsKey("search_method")) b.searchMethod(str(f.get("search_method")));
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
        private String computeMethod;
        private boolean computeVoid;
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
        private String help;
        private boolean index;
        private boolean copy = true;
        private String domain;
        private String context;
        private String related;
        private String defaultMethod;
        private String inverseMethod;
        private String searchMethod;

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
            if (related != null)
                throw new IllegalArgumentException("field cannot have both compute and related: " + name);
            if (computeMethod != null)
                throw new IllegalArgumentException("field cannot have both compute and compute_method: " + name);
            compute = expr;
            depends.clear();
            depends.addAll(List.of(deps));
            if (expr != null) readonly = true;
            return this;
        }
        /** Declares a Java compute method layer evaluated by Env as a computed field. */
        public Builder computeMethod(String method, String... deps) {
            if (related != null)
                throw new IllegalArgumentException("field cannot have both compute and related: " + name);
            if (method == null || !method.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid compute method name: " + method);
            if (compute != null)
                throw new IllegalArgumentException("field cannot have both compute and compute_method: " + name);
            computeMethod = method;
            depends.clear();
            depends.addAll(List.of(deps));
            readonly = true;
            return this;
        }
        /** Marks the compute method as void; the method assigns the field via Record.set. */
        public Builder computeVoid(boolean v) { computeVoid = v; return this; }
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
        public Builder help(String v) { help = v; return this; }
        public Builder index(boolean v) { index = v; return this; }
        public Builder copy(boolean v) { copy = v; return this; }
        public Builder domain(String v) { domain = v; return this; }
        public Builder domain(List<?> v) {
            if (v == null) throw new IllegalArgumentException("domain must not be null");
            domain = jodoo.core.store.Json.stringify(v);
            return this;
        }
        public Builder context(String v) { context = v; return this; }
        public Builder related(String v) {
            if (v == null || v.isBlank())
                throw new IllegalArgumentException("related path is required");
            related = v;
            if (compute != null || computeMethod != null)
                throw new IllegalArgumentException("field cannot have both compute and related: " + name);
            readonly = true;
            return this;
        }
        public Builder defaultMethod(String v) {
            if (v == null || !v.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid default method name: " + v);
            defaultMethod = v;
            return this;
        }
        public Builder inverseMethod(String v) {
            if (v == null || !v.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid inverse method name: " + v);
            inverseMethod = v;
            return this;
        }
        public Builder searchMethod(String v) {
            if (v == null || !v.matches("[a-z_][a-z0-9_]*"))
                throw new IllegalArgumentException("invalid search method name: " + v);
            searchMethod = v;
            return this;
        }
        public FieldDef build() { return new FieldDef(this); }
    }
}
