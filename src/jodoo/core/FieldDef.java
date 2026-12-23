package jodoo.core;

import jodoo.core.meta.OnDelete;

import java.util.ArrayList;
import java.util.List;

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
    }

    public static Builder of(String name, FieldType type) { return new Builder(name, type); }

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
        public FieldDef build() { return new FieldDef(this); }
    }
}
