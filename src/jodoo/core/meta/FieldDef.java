package jodoo.core.meta;

import jodoo.core.meta.OnDelete;

import java.util.ArrayList;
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
    public final Object defaultValue;
    public final String compute;
    public final List<String> depends;
    public final boolean store;
    public final OnDelete ondelete;
    /** Odoo field-level groups attribute: group xmlids (or ids) permitted to access this field. */
    public final List<String> groups;

    private FieldDef(Builder b) {
        this.name = b.name;
        this.type = b.type;
        this.label = b.label != null ? b.label : b.name;
        this.required = b.required;
        this.readonly = b.readonly;
        this.comodel = b.comodel;
        this.inverse = b.inverse;
        this.selection = List.copyOf(b.selection);
        this.defaultValue = b.defaultValue;
        this.compute = b.compute;
        this.depends = List.copyOf(b.depends);
        this.store = b.store;
        this.ondelete = b.ondelete != null ? b.ondelete : OnDelete.defaultFor(type.name());
        this.groups = List.copyOf(b.groups);
    }

    public static Builder of(String name, FieldType type) { return new Builder(name, type); }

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
        if (f.containsKey("selection")) b.selection(strs(f.get("selection")).toArray(String[]::new));
        if (f.containsKey("compute"))
            b.compute(str(f.get("compute")), strs(f.get("depends")).toArray(String[]::new));
        if (f.containsKey("groups")) b.groups(strs(f.get("groups")).toArray(String[]::new));
        return b.build();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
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
        private Object defaultValue;
        private String compute;
        private final List<String> depends = new ArrayList<>();
        private boolean store = true;
        private OnDelete ondelete;
        private final List<String> groups = new ArrayList<>();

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
        public Builder selection(String... v) { selection.clear(); selection.addAll(List.of(v)); return this; }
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
        /** Restricts field access to the listed group xmlids (comma-separated entries are split). */
        public Builder groups(String... v) {
            for (String s : v) groups.addAll(strs(s));
            return this;
        }
        public FieldDef build() { return new FieldDef(this); }
    }
}
