package jodoo.core.bdd;

import jodoo.core.meta.Constraint;
import jodoo.core.meta.DeclarativeModelDefCodec;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.SqlConstraintDef;
import jodoo.core.module.JdmModelClassGenerator;
import jodoo.core.module.ModelClassCompiler;
import jodoo.core.orm.Record;
import jodoo.core.test.Before;
import jodoo.core.test.Test;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/jdm_model_class_converter.feature. */
public class JdmModelClassConverterBddTest {
    private static final String PACKAGE = "jodoo.generated.test.models";

    @Before
    public void setup() {
        // Pure conversion: no Registry or Store is required.
    }

    private static JdmModelClassGenerator.Options options() {
        return JdmModelClassGenerator.Options.defaults().withPackageName(PACKAGE);
    }

    @SuppressWarnings("unchecked")
    private static ModelDef compileBack(String className, String source) throws Exception {
        Path dir = Files.createTempDirectory("jdm-converter-");
        try {
            Path file = dir.resolve(className + ".java");
            Files.writeString(file, source, StandardCharsets.UTF_8);
            JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
            notNull(javac, "javac");
            int status = javac.run(null, null, null, "-cp", System.getProperty("java.class.path"),
                    "-d", dir.toString(), file.toString());
            eq("javac status", status, 0);
            try (URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()},
                    JdmModelClassConverterBddTest.class.getClassLoader())) {
                Class<?> cls = loader.loadClass(PACKAGE + "." + className);
                List<ModelDef> defs = ModelClassCompiler.compile("conv_test",
                        List.of((Class<? extends Record<?>>) cls));
                eq("compiled def count", defs.size(), 1);
                return defs.get(0);
            }
        } finally {
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static ModelDef richDef() {
        return ModelDef.define("conv_test", "conv.order")
                .recName("name")
                .recNamesSearch("name", "code")
                .description("Converted order")
                .order("name asc")
                .parentStore(true)
                .parentName("parent_id")
                .logAccess(true)
                .sqlConstraint("conv_order_code_uniq", List.of("code"), "Code must be unique")
                .delegate("res.partner", "partner_id")
                .field(FieldDef.of("name", FieldType.CHAR).label("Order Name").required(true).translate(true).build())
                .field(FieldDef.of("code", FieldType.CHAR).help("Unique code").index(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("amount", FieldType.MONETARY).digits(2).currencyField("currency_id").build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("draft", "done")
                        .selectionLabel("done", "Completed").build())
                .field(FieldDef.of("note", FieldType.HTML).copy(false).build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                        .comodel("res.partner").required(true).ondelete("cascade").build())
                .field(FieldDef.of("line_ids", FieldType.ONE2MANY)
                        .comodel("conv.order.line").inverse("order_id").build())
                .field(FieldDef.of("tag_ids", FieldType.MANY2MANY).comodel("conv.tag").build())
                .field(FieldDef.of("total", FieldType.FLOAT)
                        .compute("amount * 2", "amount").store(false).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel("conv.order").ondelete("set null").build())
                .field(FieldDef.of("geom", FieldType.GEOMETRY).srid(3857).geometryType("POINT").build())
                .field(FieldDef.of("secret", FieldType.CHAR).mask("email", "base.group_system").build())
                .field(FieldDef.of("token", FieldType.CHAR).protect("encrypt", "conv.key").build())
                .field(FieldDef.of("payload", FieldType.JSON).defaultValue(Map.of("a", 1)).build())
                .field(FieldDef.of("email_from", FieldType.CHAR).related("partner_id.email").build())
                .build();
    }

    @Test
    public void JDM_CONV_001_declarative_model_def_projects_onto_static_attributes_and_field_descriptors() {
        JdmModelClassGenerator.GeneratedClass generated =
                JdmModelClassGenerator.generate(richDef(), options());
        eq("class name", "ConvOrder", generated.className());
        String src = generated.source();
        isTrue(src.contains("public class ConvOrder extends Record<ConvOrder>"), src);
        isTrue(src.contains("public static final String _name = \"conv.order\";"), src);
        isTrue(src.contains("public static final String _rec_name = \"name\";"), src);
        isTrue(src.contains("public static final String[] _rec_names_search = {"), src);
        isTrue(src.contains("public static final boolean _parent_store = true;"), src);
        isTrue(src.contains("public static final String _parent_name = \"parent_id\";"), src);
        isTrue(src.contains("public static final boolean _log_access = true;"), src);
        isTrue(src.contains("new SqlConstraint(\"conv_order_code_uniq\""), src);
        isTrue(src.contains("public static final Map<String, String> _inherits = Map.of("), src);
        isTrue(src.contains(".label(\"Order Name\")"), src);
        isTrue(src.contains(".required()"), src);
        isTrue(src.contains(".digits(2)"), src);
        isTrue(src.contains(".currencyField(\"currency_id\")"), src);
        isTrue(src.contains("fields.Selection(\"draft\", \"done\")"), src);
        isTrue(src.contains(".selectionLabel(\"done\", \"Completed\")"), src);
        isTrue(src.contains(".compute(\"amount * 2\", \"amount\")"), src);
        isTrue(src.contains(".store(false)"), src);
        isTrue(src.contains(".ondelete(OnDelete.CASCADE)"), src);
        isTrue(src.contains(".srid(3857)"), src);
        isTrue(src.contains(".geometryType(\"POINT\")"), src);
        isTrue(src.contains(".mask(\"email\", \"base.group_system\")"), src);
        isTrue(src.contains(".protect(\"encrypt\", \"conv.key\")"), src);
        isTrue(src.contains(".related(\"partner_id.email\")"), src);
    }

    @Test
    public void JDM_CONV_002_generated_source_compiles_back_to_equivalent_field_def_metadata() throws Exception {
        JdmModelClassGenerator.GeneratedClass generated =
                JdmModelClassGenerator.generate(richDef(), options());
        ModelDef back = compileBack(generated.className(), generated.source());
        ModelDef original = richDef();
        eq("name", original.name, back.name);
        eq("recName", original.recName, back.recName);
        eq("recNamesSearch", original.recNamesSearch, back.recNamesSearch);
        eq("description", original.description, back.description);
        eq("order", original.order, back.order);
        eq("parentStore", original.parentStore, back.parentStore);
        eq("parentName", original.parentName, back.parentName);
        eq("logAccess", original.logAccess, back.logAccess);
        eq("delegates", original.delegates, back.delegates);
        eq("sqlConstraints", original.sqlConstraints.size(), back.sqlConstraints.size());
        SqlConstraintDef sc = back.sqlConstraints.get(0);
        eq("sql constraint name", "conv_order_code_uniq", sc.name());
        eq("sql constraint fields", List.of("code"), sc.fields());
        eq("sql constraint message", "Code must be unique", sc.message());
        eq("field count", original.fields.size(), back.fields.size());
        for (FieldDef expected : original.fields) {
            FieldDef actual = back.fields.stream().filter(f -> f.name.equals(expected.name)).findFirst().orElse(null);
            notNull(actual, "missing field " + expected.name);
            eq(expected.name + " type", expected.type, actual.type);
            eq(expected.name + " label", expected.label, actual.label);
            eq(expected.name + " required", expected.required, actual.required);
            eq(expected.name + " readonly", expected.readonly, actual.readonly);
            eq(expected.name + " store", expected.store, actual.store);
            eq(expected.name + " comodel", expected.comodel, actual.comodel);
            eq(expected.name + " inverse", expected.inverse, actual.inverse);
            eq(expected.name + " selection", expected.selection, actual.selection);
            eq(expected.name + " selectionLabels", expected.selectionLabels, actual.selectionLabels);
            eq(expected.name + " defaultValue", expected.defaultValue, actual.defaultValue);
            eq(expected.name + " compute", expected.compute, actual.compute);
            eq(expected.name + " computeMethod", expected.computeMethod, actual.computeMethod);
            eq(expected.name + " depends", expected.depends, actual.depends);
            eq(expected.name + " ondelete", expected.ondelete, actual.ondelete);
            eq(expected.name + " digits", expected.digits, actual.digits);
            eq(expected.name + " currencyField", expected.currencyField, actual.currencyField);
            eq(expected.name + " help", expected.help, actual.help);
            eq(expected.name + " index", expected.index, actual.index);
            eq(expected.name + " copy", expected.copy, actual.copy);
            eq(expected.name + " srid", expected.srid, actual.srid);
            eq(expected.name + " geometryType", expected.geometryType, actual.geometryType);
            eq(expected.name + " maskPolicy", expected.maskPolicy, actual.maskPolicy);
            eq(expected.name + " revealGroups", expected.revealGroups, actual.revealGroups);
            eq(expected.name + " protectMode", expected.protectMode, actual.protectMode);
            eq(expected.name + " keyId", expected.keyId, actual.keyId);
            eq(expected.name + " translate", expected.translate, actual.translate);
            eq(expected.name + " related", expected.related, actual.related);
        }
    }

    @Test
    public void JDM_CONV_003_comodel_mapping_emits_typed_classes_or_string_factories_with_warnings() throws Exception {
        ModelDef def = ModelDef.define("conv_test", "conv.thing")
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE).comodel("res.partner").build())
                .field(FieldDef.of("dynamic_id", FieldType.MANY2ONE).comodel("dynamic.model").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY)
                        .comodel("dynamic.child").inverse("parent_id").build())
                .field(FieldDef.of("tag_ids", FieldType.MANY2MANY).comodel("dynamic.tag").build())
                .build();
        JdmModelClassGenerator.Options opt = options().withComodelClasses(Map.of("res.partner", "java.lang.String"));
        JdmModelClassGenerator.GeneratedClass generated = JdmModelClassGenerator.generate(def, opt);
        String src = generated.source();
        isTrue(src.contains("fields.Many2one(String.class)"), src);
        isTrue(src.contains("fields.Many2one(\"dynamic.model\")"), src);
        isTrue(src.contains("fields.One2many(\"dynamic.child\", \"parent_id\")"), src);
        isTrue(src.contains("fields.Many2many(\"dynamic.tag\")"), src);
        eq("warnings", 3, generated.warnings().size());
        isTrue(generated.warnings().get(0).contains("dynamic.model"), generated.warnings().toString());

        ModelDef unmapped = ModelDef.define("conv_test", "conv.dynamic")
                .field(FieldDef.of("dynamic_id", FieldType.MANY2ONE).comodel("dynamic.model").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY)
                        .comodel("dynamic.child").inverse("parent_id").build())
                .field(FieldDef.of("tag_ids", FieldType.MANY2MANY).comodel("dynamic.tag").build())
                .build();
        JdmModelClassGenerator.GeneratedClass dynamicGenerated =
                JdmModelClassGenerator.generate(unmapped, options());
        ModelDef back = compileBack(dynamicGenerated.className(), dynamicGenerated.source());
        eq("dynamic comodel", "dynamic.model", back.fields.get(0).comodel);
        eq("one2many comodel", "dynamic.child", back.fields.get(1).comodel);
        eq("many2many comodel", "dynamic.tag", back.fields.get(2).comodel);
    }

    @Test
    public void JDM_CONV_004_method_metadata_round_trips_as_annotated_stubs() throws Exception {
        ModelDef def = ModelDef.define("conv_test", "conv.rule")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .field(FieldDef.of("amount", FieldType.FLOAT)
                        .computeMethod("_compute_amount", "name").store(false).build())
                .onchangeMethod("_onchange_name", "name")
                .computeDepends("_compute_amount", "name")
                .contextDepends("_compute_amount", "tz")
                .constraint(List.of("name"), "_check_name")
                .privateMethod("_internal")
                .readonlyMethod("_read_report")
                .ondeleteMethod("_unlink_except_used", false)
                .kwargsMethod("search_custom")
                .build();
        JdmModelClassGenerator.GeneratedClass generated = JdmModelClassGenerator.generate(def, options());
        String src = generated.source();
        isTrue(src.contains("@Onchange({\"name\"})"), src);
        isTrue(src.contains("@depends({\"name\"})"), src);
        isTrue(src.contains("@depends_context({\"tz\"})"), src);
        isTrue(src.contains("@Constraint({\"name\"})"), src);
        isTrue(src.contains("@ondelete(at_uninstall = false)"), src);
        isTrue(src.contains("@Private"), src);
        isTrue(src.contains("@Readonly"), src);
        isTrue(src.contains("@Kwargs Map<String, Object> kwargs"), src);
        isTrue(src.contains("public Double _compute_amount()"), src);
        ModelDef back = compileBack(generated.className(), src);
        eq("onchange", Map.of("_onchange_name", List.of("name")), back.onchangeMethods);
        eq("computeDepends", Map.of("_compute_amount", List.of("name")), back.computeDepends);
        eq("contextDepends", Map.of("_compute_amount", List.of("tz")), back.contextDepends);
        eq("constraints", List.of(new Constraint(List.of("name"), "_check_name")), back.constraints);
        isTrue(back.privateMethods.contains("_internal"), back.privateMethods.toString());
        isTrue(back.readonlyMethods.contains("_read_report"), back.readonlyMethods.toString());
        eq("ondelete", Map.of("_unlink_except_used", false), back.ondeleteMethods);
        isTrue(back.kwargsMethods.contains("search_custom"), back.kwargsMethods.toString());
        eq("computeMethod", "_compute_amount", back.fields.get(1).computeMethod);
    }

    @Test
    public void JDM_CONV_005_json_batch_conversion_and_strict_diagnostics() {
        ModelDef parent = ModelDef.define("conv_test", "conv.parent")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        ModelDef child = ModelDef.define("conv_test", "conv.child")
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("conv.parent").build())
                .build();
        String json = DeclarativeModelDefCodec.encode(List.of(parent, child));
        List<JdmModelClassGenerator.GeneratedClass> generated =
                JdmModelClassGenerator.generateJson(json, options());
        eq("generated count", 2, generated.size());
        eq("first class", "ConvParent", generated.get(0).className());
        eq("second class", "ConvChild", generated.get(1).className());
        String childSrc = generated.get(1).source();
        isTrue(childSrc.contains("fields.Many2one(ConvParent.class)"), childSrc);
        isTrue(!childSrc.contains("import " + PACKAGE + ".ConvParent;"), childSrc);
        eq("warnings", List.of(), generated.get(1).warnings());

        ModelDef withMethod = parent.rebuild().method("do_work", (call, args) -> null).build();
        boolean rejected = false;
        try {
            JdmModelClassGenerator.generate(List.of(withMethod), options().withStrict(true));
        } catch (IllegalArgumentException e) {
            rejected = true;
            isTrue(e.getMessage().contains("Java method layer"), e.getMessage());
        }
        isTrue(rejected, "strict mode must reject Java method layers");
        List<JdmModelClassGenerator.GeneratedClass> lenient =
                JdmModelClassGenerator.generate(List.of(withMethod), options());
        eq("lenient warning count", 1, lenient.get(0).warnings().size());
    }
}
