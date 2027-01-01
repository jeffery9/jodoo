package jodoo.core.module;

import jodoo.core.meta.Constraint;
import jodoo.core.meta.DeclarativeModelDefCodec;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.OnDelete;
import jodoo.core.meta.SqlConstraintDef;
import jodoo.core.model.SqlConstraint;
import jodoo.core.orm.CrudMethods;
import jodoo.core.store.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Projects declarative {@link ModelDef} contributions into JDM model class Java
 * source ({@code extends Record<T>} with {@code fields.*} descriptors).
 *
 * <p>The converter is source-level only: it never touches a {@code Registry} or
 * {@code Store}. Generated declarations can be compiled back through
 * {@link ModelClassCompiler} into an equivalent {@code ModelDef} contribution;
 * metadata that has no JDM declaration surface (Java method bodies, annotation
 * origin, method-layer kinds) is reported in {@link GeneratedClass#warnings()}.
 */
public final class JdmModelClassGenerator {
    private static final String DEFAULT_PACKAGE = "jodoo.addons.generated.models";
    private static final int DEFAULT_SRID = 4326;

    private JdmModelClassGenerator() {}

    /** Conversion settings; immutable and copy-on-write. */
    public record Options(String packageName,
                          Map<String, String> comodelClasses,
                          boolean emitMethodStubs,
                          boolean strict) {
        public Options {
            if (packageName == null || !packageName.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*"))
                throw new IllegalArgumentException("invalid package name: " + packageName);
            comodelClasses = comodelClasses == null
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(comodelClasses));
        }

        public static Options defaults() {
            return new Options(DEFAULT_PACKAGE, Map.of(), true, false);
        }

        public Options withPackageName(String value) {
            return new Options(value, comodelClasses, emitMethodStubs, strict);
        }

        public Options withComodelClasses(Map<String, String> value) {
            return new Options(packageName, value, emitMethodStubs, strict);
        }

        public Options withEmitMethodStubs(boolean value) {
            return new Options(packageName, comodelClasses, value, strict);
        }

        public Options withStrict(boolean value) {
            return new Options(packageName, comodelClasses, emitMethodStubs, value);
        }
    }

    /** One generated JDM model class and its non-fatal conversion diagnostics. */
    public record GeneratedClass(String modelName, String className, String source,
                                 List<String> warnings) {
        public GeneratedClass {
            warnings = List.copyOf(warnings);
        }
    }

    /** Converts one declarative model definition. */
    public static GeneratedClass generate(ModelDef def, Options options) {
        if (def == null) throw new IllegalArgumentException("model def is required");
        Options opt = options == null ? Options.defaults() : options;
        String model = def.name.isEmpty() ? def.target() : def.name;
        String className = classNameFor(model);
        Map<String, String> comodels = new LinkedHashMap<>(opt.comodelClasses());
        comodels.putIfAbsent(model, opt.packageName() + "." + className);
        return new Converter(opt.withComodelClasses(comodels)).convert(def, className);
    }

    /** Converts a set of definitions with consistent class names and typed intra-batch relations. */
    public static List<GeneratedClass> generate(List<ModelDef> defs, Options options) {
        if (defs == null) throw new IllegalArgumentException("model defs are required");
        Options opt = options == null ? Options.defaults() : options;
        Map<String, String> classNames = new LinkedHashMap<>();
        Map<String, String> comodels = new LinkedHashMap<>(opt.comodelClasses());
        List<String> names = new ArrayList<>();
        for (ModelDef def : defs) {
            if (def == null) throw new IllegalArgumentException("model def is required");
            String model = def.name.isEmpty() ? def.target() : def.name;
            String base = classNameFor(model);
            String className = base;
            int suffix = 2;
            while (classNames.containsValue(className)) className = base + suffix++;
            classNames.put(model, className);
            comodels.putIfAbsent(model, opt.packageName() + "." + className);
            names.add(model);
        }
        Converter converter = new Converter(opt.withComodelClasses(comodels));
        List<GeneratedClass> out = new ArrayList<>();
        for (int i = 0; i < defs.size(); i++)
            out.add(converter.convert(defs.get(i), classNames.get(names.get(i))));
        return List.copyOf(out);
    }

    /** Decodes a JSON array of declarative {@code ModelDef}s and converts every entry. */
    public static List<GeneratedClass> generateJson(String json, Options options) {
        if (json == null) throw new IllegalArgumentException("json is required");
        return generate(DeclarativeModelDefCodec.decode(json), options);
    }

    /** Derives a Java class name from a dotted model name (e.g. {@code res.partner -> ResPartner}). */
    public static String classNameFor(String modelName) {
        if (modelName == null || modelName.isEmpty())
            throw new IllegalArgumentException("model name is required");
        StringBuilder out = new StringBuilder();
        boolean upper = true;
        for (int i = 0; i < modelName.length(); i++) {
            char c = modelName.charAt(i);
            if (c == '.') { upper = true; continue; }
            if (c == '_') { upper = true; continue; }
            out.append(upper ? Character.toUpperCase(c) : c);
            upper = false;
        }
        if (out.length() == 0) throw new IllegalArgumentException("invalid model name: " + modelName);
        String name = out.toString();
        if (Set.of("Record", "Field", "Fields", "Env", "Object", "Class", "System").contains(name))
            return name + "Model";
        return name;
    }

    private static final class Converter {
        private final Options opt;
        private final Set<String> imports = new TreeSet<>();
        private final List<String> warnings = new ArrayList<>();
        private String packageName;

        private Converter(Options opt) {
            this.opt = opt;
        }

        private GeneratedClass convert(ModelDef def, String className) {
            this.packageName = opt.packageName();
            this.imports.clear();
            this.warnings.clear();
            imports.add("jodoo.core.model.Field");
            imports.add("jodoo.core.model.fields");
            imports.add("jodoo.core.orm.Record");
            for (FieldDef f : def.fields)
                if (f.type == FieldType.ONE2MANY || f.type == FieldType.MANY2MANY)
                    imports.add("java.util.List");
            if (def.methods != null && !def.methods.isEmpty())
                warn("model " + def.target() + ": " + def.methods.size()
                        + " Java method layer(s) cannot be serialized into ModelDef; implement them in the generated class");
            if (def.annotations != null && !def.annotations.isEmpty())
                warn("model " + def.target() + ": annotation metadata is not a JDM declaration attribute");
            if (def.annotationSources != null && !def.annotationSources.isEmpty())
                warn("model " + def.target() + ": annotation_sources provenance is not a JDM declaration attribute");

            StringBuilder body = new StringBuilder();
            emitAttributes(def, body);
            emitFields(def, body);
            if (opt.emitMethodStubs()) emitMethodStubs(def, body);
            String source = renderSource(def, className, body.toString());
            if (opt.strict() && !warnings.isEmpty())
                throw new IllegalArgumentException("strict conversion failed for " + def.target()
                        + ": " + String.join("; ", warnings));
            return new GeneratedClass(def.name.isEmpty() ? def.target() : def.name,
                    className, source.toString(), warnings);
        }

        private String renderSource(ModelDef def, String className, String body) {
            StringBuilder source = new StringBuilder();
            source.append("package ").append(packageName).append(";\n\n");
            for (String imp : imports) {
                if (imp.startsWith("java.lang.")) continue;
                int dot = imp.lastIndexOf('.');
                if (dot < 0 || imp.substring(0, dot).equals(packageName)) continue;
                source.append("import ").append(imp).append(";\n");
            }
            source.append('\n');
            if (def.description != null && !def.description.isBlank())
                source.append("/** ").append(escapeJava(def.description)).append(" */\n");
            source.append("public class ").append(className)
                    .append(" extends Record<").append(className).append("> {\n");
            source.append(body);
            source.append("}\n");
            return source.toString();
        }

        private void warn(String message) {
            warnings.add(message);
        }

        private void emitAttributes(ModelDef def, StringBuilder out) {
            int start = out.length();
            boolean extension = def.name.isEmpty()
                    || (!def.inherit.isEmpty() && def.inherit.contains(def.name));
            String model = def.name.isEmpty() ? def.target() : def.name;
            if (!extension) out.append("    public static final String _name = ").append(str(model)).append(";\n");
            List<String> inherit = def.inherit;
            if (!inherit.isEmpty()) {
                if (inherit.size() == 1) {
                    out.append("    public static final String _inherit = ")
                            .append(str(inherit.get(0))).append(";\n");
                } else {
                    out.append("    public static final String[] _inherit = {\n");
                    for (String entry : inherit)
                        out.append("        ").append(str(entry)).append(",\n");
                    out.append("    };\n");
                }
            }
            if (def.abstractModel) out.append("    public static final boolean _abstract = true;\n");
            if (def.transientModel) out.append("    public static final boolean _transient = true;\n");
            if (def.transientMaxHours > 0)
                out.append("    public static final int _transient_max_hours = ")
                        .append(def.transientMaxHours).append(";\n");
            if (def.transientMaxCount > 0)
                out.append("    public static final int _transient_max_count = ")
                        .append(def.transientMaxCount).append(";\n");
            if (def.immutable) out.append("    public static final boolean _immutable = true;\n");
            if (def.recName != null && !def.recName.isEmpty())
                out.append("    public static final String _rec_name = ").append(str(def.recName)).append(";\n");
            if (!def.recNamesSearch.isEmpty()) {
                out.append("    public static final String[] _rec_names_search = {\n");
                for (String f : def.recNamesSearch)
                    out.append("        ").append(str(f)).append(",\n");
                out.append("    };\n");
            }
            if (def.description != null && !def.description.isBlank())
                out.append("    public static final String _description = ").append(str(def.description)).append(";\n");
            if (def.order != null && !def.order.isBlank())
                out.append("    public static final String _order = ").append(str(def.order)).append(";\n");
            if (def.parentStore) out.append("    public static final boolean _parent_store = true;\n");
            if (def.parentNameDeclared)
                out.append("    public static final String _parent_name = ").append(str(def.parentName)).append(";\n");
            if (def.logAccess) out.append("    public static final boolean _log_access = true;\n");
            if (!def.sqlConstraints.isEmpty()) {
                imports.add("jodoo.core.model.SqlConstraint");
                out.append("    public static final SqlConstraint[] _sql_constraints = {\n");
                for (SqlConstraintDef c : def.sqlConstraints) {
                    out.append("        new SqlConstraint(").append(str(c.name())).append(", new String[] {");
                    for (int i = 0; i < c.fields().size(); i++) {
                        if (i > 0) out.append(", ");
                        out.append(str(c.fields().get(i)));
                    }
                    out.append("}, ").append(str(c.message() == null ? "" : c.message())).append("),\n");
                }
                out.append("    };\n");
            }
            if (!def.delegates.isEmpty()) {
                imports.add("java.util.Map");
                List<Map.Entry<String, String>> entries = new ArrayList<>(def.delegates.entrySet());
                if (entries.size() == 1) {
                    out.append("    public static final Map<String, String> _inherits = Map.of(")
                            .append(str(entries.get(0).getKey())).append(", ")
                            .append(str(entries.get(0).getValue())).append(");\n");
                } else {
                    out.append("    public static final Map<String, String> _inherits = Map.ofEntries(\n");
                    for (Map.Entry<String, String> e : entries)
                        out.append("        Map.entry(").append(str(e.getKey())).append(", ")
                                .append(str(e.getValue())).append("),\n");
                    out.append("    );\n");
                }
            }
            if (out.length() > start) out.append('\n');
        }

        private void emitFields(ModelDef def, StringBuilder out) {
            for (FieldDef f : def.fields) {
                String factory = factoryExpression(f);
                if (factory == null) continue;
                List<String> mods = fieldModifiers(f);
                out.append("    public static final Field<").append(javaValueType(f.type)).append("> ")
                        .append(f.name).append(" = ").append(factory);
                for (String mod : mods)
                    out.append("\n            ").append(mod);
                out.append(";\n");
            }
            if (!def.fields.isEmpty()) out.append('\n');
        }

        private String factoryExpression(FieldDef f) {
            String cname = f.comodel;
            switch (f.type) {
                case CHAR -> { return "fields.Char()"; }
                case TEXT -> { return "fields.Text()"; }
                case HTML -> { return "fields.Html()"; }
                case INTEGER -> { return "fields.Integer()"; }
                case FLOAT -> { return "fields.Float()"; }
                case MONETARY -> { return "fields.Monetary()"; }
                case BOOLEAN -> { return "fields.Boolean()"; }
                case DATE -> { return "fields.Date()"; }
                case DATETIME -> { return "fields.DateTime()"; }
                case BINARY -> { return "fields.Binary()"; }
                case IMAGE -> { return "fields.Image()"; }
                case JSON -> { return "fields.Json()"; }
                case GEOMETRY -> { return "fields.Geometry()"; }
                case REFERENCE -> { return "fields.Reference()"; }
                case SELECTION -> {
                    List<String> keys = new ArrayList<>();
                    for (String key : f.selection) keys.add(str(key));
                    return "fields.Selection(" + String.join(", ", keys) + ")";
                }
                case MANY2ONE -> {
                    return "fields.Many2one(" + relationComodel(f, cname) + ")";
                }
                case ONE2MANY -> {
                    if (f.inverse == null || f.inverse.isBlank()) {
                        warn("field " + f.name + ": one2many without inverse cannot be emitted");
                        return null;
                    }
                    return "fields.One2many(" + relationComodel(f, cname) + ", " + str(f.inverse) + ")";
                }
                case MANY2MANY -> {
                    return "fields.Many2many(" + relationComodel(f, cname) + ")";
                }
                default -> {
                    warn("field " + f.name + ": unsupported field type " + f.type);
                    return null;
                }
            }
        }

        private String relationComodel(FieldDef f, String comodel) {
            if (comodel == null || comodel.isBlank()) {
                warn("field " + f.name + ": relation without comodel cannot be emitted");
                return "\"\"";
            }
            String mapped = opt.comodelClasses().get(comodel);
            if (mapped == null || mapped.isBlank()) {
                warn("field " + f.name + ": comodel " + comodel
                        + " has no Java class; using model-name relation factory");
                return str(comodel);
            }
            String pkg = mapped.contains(".") ? mapped.substring(0, mapped.lastIndexOf('.')) : "";
            String simple = mapped.substring(mapped.lastIndexOf('.') + 1);
            if (!pkg.isEmpty() && !pkg.equals(packageName)) imports.add(mapped);
            return simple + ".class";
        }

        private List<String> fieldModifiers(FieldDef f) {
            List<String> mods = new ArrayList<>();
            if (f.label != null && !f.label.equals(f.name)) mods.add(".label(" + str(f.label) + ")");
            if (f.required) mods.add(".required()");
            if (f.readonly && f.related == null) mods.add(".readonly()");
            if (f.defaultValue != null) {
                String literal = defaultLiteral(f);
                if (literal == null) warn("field " + f.name + ": default value cannot be represented");
                else mods.add(".defaultValue(" + literal + ")");
            }
            for (Map.Entry<String, String> e : f.selectionLabels.entrySet()) {
                if (!e.getValue().equals(FieldDef.humanize(e.getKey())))
                    mods.add(".selectionLabel(" + str(e.getKey()) + ", " + str(e.getValue()) + ")");
            }
            if (f.computeMethod != null)
                mods.add(".computeMethod(" + str(f.computeMethod) + depsArgs(f.depends) + ")");
            else if (f.compute != null)
                mods.add(".compute(" + str(f.compute) + depsArgs(f.depends) + ")");
            if (!f.store) mods.add(".store(false)");
            if (f.inverse != null && f.type != FieldType.ONE2MANY)
                mods.add(".inverse(" + str(f.inverse) + ")");
            if (f.ondelete != null && f.ondelete != OnDelete.defaultFor(f.type.name())) {
                imports.add("jodoo.core.meta.OnDelete");
                mods.add(".ondelete(OnDelete." + f.ondelete.name() + ")");
            }
            if (f.digits >= 0) mods.add(".digits(" + f.digits + ")");
            if (f.precision != null) mods.add(".precision(" + str(f.precision) + ")");
            if (f.currencyField != null) mods.add(".currencyField(" + str(f.currencyField) + ")");
            if (!f.groups.isEmpty()) mods.add(".groups(" + quotedList(f.groups) + ")");
            if (f.companyDependent) mods.add(".companyDependent()");
            if (f.translate) mods.add(".translate()");
            if (f.maskPolicy != null) mods.add(".mask(" + str(f.maskPolicy)
                    + (f.revealGroups.isEmpty() ? "" : ", " + quotedList(f.revealGroups)) + ")");
            if (f.protectMode != null)
                mods.add(".protect(" + str(f.protectMode) + ", " + str(f.keyId) + ")");
            if (f.type == FieldType.GEOMETRY) {
                if (f.srid > 0 && f.srid != DEFAULT_SRID) mods.add(".srid(" + f.srid + ")");
                if (f.geometryType != null) mods.add(".geometryType(" + str(f.geometryType) + ")");
            }
            if (f.track) mods.add(".track()");
            if (f.help != null) mods.add(".help(" + str(f.help) + ")");
            if (f.index) mods.add(".index()");
            if (!f.copy) mods.add(".copy(false)");
            if (f.domain != null) mods.add(".domain(" + str(f.domain) + ")");
            if (f.context != null) mods.add(".context(" + str(f.context) + ")");
            if (f.related != null) {
                if (!f.readonly) mods.add(".readonly(false)");
                mods.add(".related(" + str(f.related) + ")");
            }
            if (f.defaultMethod != null) mods.add(".defaultMethod(" + str(f.defaultMethod) + ")");
            if (f.inverseMethod != null) mods.add(".inverseMethod(" + str(f.inverseMethod) + ")");
            if (f.searchMethod != null) mods.add(".searchMethod(" + str(f.searchMethod) + ")");
            if (f.computeVoid)
                warn("field " + f.name + ": computeVoid is derived from a void Java compute method");
            return mods;
        }

        private String defaultLiteral(FieldDef f) {
            Object value = f.defaultValue;
            if (value instanceof String s) return str(s);
            if (value instanceof Boolean b) return b ? "true" : "false";
            if (value instanceof Integer || value instanceof Long) return String.valueOf(value);
            if (value instanceof Double d) {
                if (!Double.isFinite(d)) return null;
                return d + "d";
            }
            if (value instanceof Map<?, ?> || value instanceof List<?>) {
                if (f.type != FieldType.JSON) return null;
                imports.add("jodoo.core.store.Json");
                return "Json.parse(" + str(Json.stringify(value)) + ")";
            }
            return null;
        }

        private void emitMethodStubs(ModelDef def, StringBuilder out) {
            Map<String, Stub> stubs = new LinkedHashMap<>();
            Map<String, String> computeReturns = new LinkedHashMap<>();
            Set<String> voidComputes = new LinkedHashSet<>();
            Set<String> computeMethods = new LinkedHashSet<>();
            for (FieldDef f : def.fields) {
                if (f.defaultMethod != null) {
                    stubs.computeIfAbsent(f.defaultMethod, Stub::defaultMethod)
                            .mergeReturn(computeReturn(f));
                }
                if (f.inverseMethod != null) {
                    stubs.computeIfAbsent(f.inverseMethod, Stub::inverseMethod)
                            .mergeParam(computeParam(f));
                }
                if (f.searchMethod != null) {
                    stubs.computeIfAbsent(f.searchMethod, Stub::searchMethod);
                }
                if (f.computeMethod != null) {
                    computeMethods.add(f.computeMethod);
                    computeReturns.merge(f.computeMethod, computeReturn(f), (a, b) -> a.equals(b) ? a : "Object");
                    if (f.computeVoid) voidComputes.add(f.computeMethod);
                }
            }
            for (String method : computeMethods) {
                String ret = voidComputes.contains(method) ? "void" : computeReturns.get(method);
                stubs.computeIfAbsent(method, k -> new Stub(k, "record", ret, false, false));
            }
            for (Map.Entry<String, List<String>> e : def.onchangeMethods.entrySet())
                stubs.computeIfAbsent(e.getKey(), Stub::record).onchange = e.getValue();
            for (Map.Entry<String, List<String>> e : def.computeDepends.entrySet())
                stubs.computeIfAbsent(e.getKey(), Stub::record).depends = e.getValue();
            for (Map.Entry<String, List<String>> e : def.contextDepends.entrySet())
                stubs.computeIfAbsent(e.getKey(), Stub::record).contextDepends = e.getValue();
            for (Constraint c : def.constraints)
                stubs.computeIfAbsent(c.method(), Stub::record).constraintFields = c.fields();
            for (String method : def.privateMethods)
                stubs.computeIfAbsent(method, Stub::record).isPrivate = true;
            for (String method : def.readonlyMethods)
                stubs.computeIfAbsent(method, Stub::record).isReadonly = true;
            for (Map.Entry<String, Boolean> e : def.ondeleteMethods.entrySet())
                stubs.computeIfAbsent(e.getKey(), Stub::record).ondelete = e.getValue();
            for (String method : def.kwargsMethods)
                stubs.computeIfAbsent(method, Stub::kwargs).kwargs = true;

            List<String> names = new ArrayList<>(stubs.keySet());
            Collections.sort(names);
            for (String name : names) {
                if (CrudMethods.isCanonical(name)) {
                    warn("method " + name + ": canonical CRUD override requires manual Java implementation");
                    continue;
                }
                if (!AddonCode.METHOD.matcher(name).matches()) {
                    warn("method " + name + ": invalid JDM method name");
                    continue;
                }
                Stub stub = stubs.get(name);
                if (stub.kwargs && stub.noArgRequired()) {
                    warn("method " + name + ": @Kwargs conflicts with no-argument decorator; omitting kwargs parameter");
                    stub.kwargs = false;
                }
                emitStub(stub, out);
            }
        }

        private void emitStub(Stub stub, StringBuilder out) {
            if (stub.onchange != null) {
                imports.add("jodoo.core.model.Onchange");
                out.append("    @Onchange({").append(quotedList(stub.onchange)).append("})\n");
            }
            if (stub.depends != null) {
                imports.add("jodoo.core.model.depends");
                out.append("    @depends({").append(quotedList(stub.depends)).append("})\n");
            }
            if (stub.contextDepends != null) {
                imports.add("jodoo.core.model.depends_context");
                out.append("    @depends_context({").append(quotedList(stub.contextDepends)).append("})\n");
            }
            if (stub.constraintFields != null) {
                imports.add("jodoo.core.model.Constraint");
                out.append("    @Constraint({").append(quotedList(stub.constraintFields)).append("})\n");
            }
            if (stub.ondelete != null) {
                imports.add("jodoo.core.model.ondelete");
                out.append("    @ondelete(at_uninstall = ").append(stub.ondelete).append(")\n");
            }
            if (stub.isPrivate) {
                imports.add("jodoo.core.model.Private");
                out.append("    @Private\n");
            }
            if (stub.isReadonly) {
                imports.add("jodoo.core.model.Readonly");
                out.append("    @Readonly\n");
            }
            String ret = stub.kwargs ? "Object" : stub.returnType;
            String params = "";
            if (stub.kwargs) {
                imports.add("jodoo.core.model.Kwargs");
                imports.add("java.util.Map");
                params = "@Kwargs Map<String, Object> kwargs";
            } else if (stub.paramType != null) {
                params = stub.paramType + " value";
            }
            boolean isStatic = "static".equals(stub.kind);
            if (isStatic) imports.add("jodoo.core.orm.Env");
            if ("List<Integer>".equals(stub.returnType)) imports.add("java.util.List");
            out.append("    public ").append(isStatic ? "static " : "").append(ret)
                    .append(' ').append(stub.name).append('(');
            if (isStatic) out.append("Env env").append(params.isEmpty() ? "" : ", " + params);
            else out.append(params);
            out.append(") throws Exception {\n");
            out.append("        throw new UnsupportedOperationException(\"implement ")
                    .append(stub.name).append("\");\n");
            out.append("    }\n\n");
        }

        private static final class Stub {
            final String name;
            final String kind;
            String returnType;
            String paramType;
            boolean kwargs;
            boolean isPrivate;
            boolean isReadonly;
            List<String> onchange;
            List<String> depends;
            List<String> contextDepends;
            List<String> constraintFields;
            Boolean ondelete;

            Stub(String name) { this(name, "record", "Object", false, false); }
            Stub(String name, String kind, String returnType, boolean isStatic, boolean kwargs) {
                this.name = name;
                this.kind = isStatic ? "static" : kind;
                this.returnType = returnType;
                this.kwargs = kwargs;
            }
            static Stub record(String name) { return new Stub(name, "record", "Object", false, false); }
            static Stub defaultMethod(String name) { return new Stub(name, "static", "Object", true, false); }
            static Stub inverseMethod(String name) { return new Stub(name, "record", "void", false, false); }
            static Stub searchMethod(String name) { return new Stub(name, "static", "java.util.List<Object>", true, false); }
            static Stub kwargs(String name) { return new Stub(name, "record", "Object", false, true); }

            void mergeReturn(String ret) {
                if ("Object".equals(returnType)) returnType = ret;
                else if (!returnType.equals(ret)) returnType = "Object";
            }
            void mergeParam(String param) {
                if (paramType == null) paramType = param;
                else if (!paramType.equals(param)) paramType = "Object";
            }
            boolean noArgRequired() {
                return onchange != null || depends != null || contextDepends != null
                        || constraintFields != null || ondelete != null || paramType != null;
            }
        }

        private static String computeReturn(FieldDef f) {
            return switch (f.type) {
                case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE, GEOMETRY, REFERENCE -> "String";
                case INTEGER, MANY2ONE -> "Integer";
                case FLOAT, MONETARY -> "Double";
                case BOOLEAN -> "Boolean";
                case ONE2MANY, MANY2MANY -> "List<Integer>";
                default -> "Object";
            };
        }

        private static String computeParam(FieldDef f) {
            return switch (f.type) {
                case CHAR, TEXT, HTML, DATE, DATETIME, SELECTION, BINARY, IMAGE, GEOMETRY, REFERENCE -> "String";
                case INTEGER, MANY2ONE -> "Integer";
                case FLOAT, MONETARY -> "Double";
                case BOOLEAN -> "Boolean";
                case ONE2MANY, MANY2MANY -> "List<Integer>";
                default -> "Object";
            };
        }

        private static String javaValueType(FieldType type) {
            return switch (type) {
                case INTEGER, MANY2ONE -> "Integer";
                case FLOAT, MONETARY -> "Double";
                case BOOLEAN -> "Boolean";
                case ONE2MANY, MANY2MANY -> "List<Integer>";
                case JSON -> "Object";
                default -> "String";
            };
        }

        private static String depsArgs(List<String> deps) {
            if (deps.isEmpty()) return "";
            return ", " + quotedList(deps);
        }

        private static String quotedList(List<String> values) {
            List<String> quoted = new ArrayList<>();
            for (String value : values) quoted.add(str(value));
            return String.join(", ", quoted);
        }

        private static String str(String value) {
            return '"' + escapeJava(value == null ? "" : value) + '"';
        }

        private static String escapeJava(String value) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                switch (c) {
                    case '\\' -> out.append("\\\\");
                    case '"' -> out.append("\\\"");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                        else out.append(c);
                    }
                }
            }
            return out.toString();
        }
    }
}
