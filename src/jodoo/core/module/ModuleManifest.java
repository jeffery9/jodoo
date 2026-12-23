package jodoo.core.module;

import jodoo.core.ModelDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Declarative business module manifest, mirroring Odoo's __manifest__.py:
 * name, version, depends, auto_install, model contributions and initialization data.
 */
public final class ModuleManifest {
    public static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
    public static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+)*");

    /** One initialization data row; xmlId is Odoo's {@code <record id="...">}. */
    public record DataRow(String xmlId, String model, Map<String, Object> values, boolean noupdate) {
        public DataRow(String model, Map<String, Object> values) {
            this(null, model, values, false);
        }
        public DataRow {
            if (xmlId != null && xmlId.isBlank()) xmlId = null;
            values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
        }
    }

    public final String name;
    public final String version;
    public final String summary;
    public final String category;
    public final List<String> depends;
    public final boolean autoInstall;
    public final List<ModelDef> models;
    public final List<DataRow> data;

    private ModuleManifest(Builder b) {
        this.name = b.name;
        this.version = b.version;
        this.summary = b.summary;
        this.category = b.category;
        this.depends = List.copyOf(b.depends);
        this.autoInstall = b.autoInstall;
        this.models = List.copyOf(b.models);
        this.data = List.copyOf(b.data);
    }

    public static Builder builder(String name) { return new Builder(name); }

    public static ModuleManifest of(String name, String version,
                                    List<String> depends, List<ModelDef> models) {
        return builder(name).version(version).depends(depends).models(models).build();
    }

    /** Returns a copy with every ModelDef attributed to this module. */
    public ModuleManifest attributed() {
        List<ModelDef> tagged = new ArrayList<>();
        for (ModelDef d : models) tagged.add(d.withModule(name));
        return builder(name).version(version).summary(summary).category(category)
                .depends(depends).autoInstall(autoInstall).models(tagged).data(data).build();
    }

    public void validate() {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid module name: " + name);
        if (version == null || !VERSION.matcher(version).matches())
            throw new IllegalArgumentException("invalid module version: " + version);
        Set<String> seen = new LinkedHashSet<>();
        for (String dep : depends) {
            if (dep == null || !NAME.matcher(dep).matches())
                throw new IllegalArgumentException("invalid dependency: " + dep);
            if (dep.equals(name))
                throw new IllegalArgumentException("module cannot depend on itself: " + name);
            if (!seen.add(dep))
                throw new IllegalArgumentException("duplicate dependency: " + dep);
        }
        for (DataRow row : data)
            if (row.model() == null || row.model().isBlank())
                throw new IllegalArgumentException("data row requires a model");
    }

    public static final class Builder {
        private final String name;
        private String version = "1.0";
        private String summary = "";
        private String category = "";
        private final Set<String> depends = new LinkedHashSet<>();
        private boolean autoInstall;
        private final List<ModelDef> models = new ArrayList<>();
        private final List<DataRow> data = new ArrayList<>();

        private Builder(String name) { this.name = name; }

        public Builder version(String v) { version = v; return this; }
        public Builder summary(String v) { summary = v == null ? "" : v; return this; }
        public Builder category(String v) { category = v == null ? "" : v; return this; }
        public Builder depends(String... names) { depends.addAll(List.of(names)); return this; }
        public Builder depends(List<String> names) { depends.addAll(names); return this; }
        public Builder autoInstall(boolean v) { autoInstall = v; return this; }
        public Builder models(List<ModelDef> defs) { models.addAll(defs); return this; }
        public Builder model(ModelDef def) { models.add(def); return this; }
        public Builder data(String model, Map<String, Object> values) {
            data.add(new DataRow(model, values));
            return this;
        }
        public Builder data(String xmlId, String model, Map<String, Object> values) {
            data.add(new DataRow(xmlId, model, values, false));
            return this;
        }
        public Builder data(String xmlId, String model, Map<String, Object> values, boolean noupdate) {
            data.add(new DataRow(xmlId, model, values, noupdate));
            return this;
        }
        public Builder data(List<DataRow> rows) { data.addAll(rows); return this; }

        public ModuleManifest build() {
            ModuleManifest m = new ModuleManifest(this);
            m.validate();
            return m;
        }
    }
}
