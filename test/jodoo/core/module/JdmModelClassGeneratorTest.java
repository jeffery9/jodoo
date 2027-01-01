package jodoo.core.module;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.model.Field;
import jodoo.core.model.fields;
import jodoo.core.test.Test;

import static jodoo.core.test.Assert.*;

/** Unit coverage for JDM model class source projection edge cases. */
public class JdmModelClassGeneratorTest {
    private static final JdmModelClassGenerator.Options OPTS =
            JdmModelClassGenerator.Options.defaults().withPackageName("conv.unit.models");

    @Test
    public void classNameForDerivesValidJavaIdentifiers() {
        eq(JdmModelClassGenerator.classNameFor("res.partner"), "ResPartner");
        eq(JdmModelClassGenerator.classNameFor("demo_partner"), "DemoPartner");
        eq(JdmModelClassGenerator.classNameFor("a1_b2.c3"), "A1B2C3");
        eq(JdmModelClassGenerator.classNameFor("record"), "RecordModel");
        eq(JdmModelClassGenerator.classNameFor("fields"), "FieldsModel");
    }

    @Test
    public void pureExtensionEmitsInheritWithoutName() {
        ModelDef ext = ModelDef.extendFor("demo", "res.partner")
                .inherit("demo.mixin")
                .field(FieldDef.of("loyalty_points", FieldType.INTEGER).defaultValue(0).build())
                .build();
        JdmModelClassGenerator.GeneratedClass g = JdmModelClassGenerator.generate(ext, OPTS);
        String src = g.source();
        isTrue(src.contains("public class ResPartner extends Record<ResPartner>"), src);
        isTrue(!src.contains("public static final String _name"), src);
        isTrue(src.contains("public static final String[] _inherit = {"), src);
        isTrue(src.contains("\"res.partner\","), src);
        isTrue(src.contains("\"demo.mixin\","), src);
        isTrue(src.contains("fields.Integer()"), src);
        isTrue(src.contains(".defaultValue(0)"), src);
    }

    @Test
    public void stringLiteralsAreEscapedAndMultiEntryAttributesUseMapOfEntries() {
        ModelDef def = ModelDef.define("demo", "demo.escaped")
                .description("Order \"quoted\"\nline")
                .delegate("res.partner", "partner_id")
                .delegate("res.company", "company_id")
                .sqlConstraint("demo_esced_a", java.util.List.of("a"), "bad\\value")
                .field(FieldDef.of("a", FieldType.CHAR).help("say \"hi\"\tnow").build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("demo.escaped").build())
                .build();
        JdmModelClassGenerator.GeneratedClass g = JdmModelClassGenerator.generate(def, OPTS);
        String src = g.source();
        isTrue(src.contains("Order \\\"quoted\\\"\\nline"), src);
        isTrue(src.contains("say \\\"hi\\\"\\tnow"), src);
        isTrue(src.contains("bad\\\\value"), src);
        isTrue(src.contains("Map.ofEntries("), src);
        isTrue(src.contains("new SqlConstraint(\"demo_esced_a\""), src);
        isTrue(src.contains("fields.Many2one(DemoEscaped.class)"), src);
    }

    @Test
    public void relationFactoriesRejectInvalidModelNames() {
        boolean rejected = false;
        try {
            fields.Many2one("Bad Name");
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        isTrue(rejected, "invalid comodel name must fail");
        Field<Integer> f = fields.Many2one("res.partner");
        eq("res.partner", f.comodel());
        eq("res.partner", fields.One2many("res.partner", "parent_id").comodel());
        eq("res.partner", fields.Many2many("res.partner").comodel());
    }

    @Test
    public void noStubsOptionAndInvalidOptionsFailFast() {
        ModelDef def = ModelDef.define("demo", "demo.flags")
                .kwargsMethod("do_work")
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
        JdmModelClassGenerator.GeneratedClass withStubs = JdmModelClassGenerator.generate(def, OPTS);
        isTrue(withStubs.source().contains("public Object do_work("), withStubs.source());
        JdmModelClassGenerator.GeneratedClass noStubs = JdmModelClassGenerator.generate(
                def, OPTS.withEmitMethodStubs(false));
        isTrue(!noStubs.source().contains("public Object do_work("), noStubs.source());
        boolean rejected = false;
        try {
            OPTS.withPackageName("bad-package");
        } catch (IllegalArgumentException e) {
            rejected = true;
        }
        isTrue(rejected, "invalid package must fail");
    }

    @Test
    public void defaultInverseAndSearchMethodStubsCompile() {
        ModelDef def = ModelDef.define("demo", "demo.hooks")
                .field(FieldDef.of("name", FieldType.CHAR).defaultMethod("_default_name").build())
                .field(FieldDef.of("amount", FieldType.FLOAT)
                        .computeMethod("_compute_amount", "name").inverseMethod("_inverse_amount").build())
                .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                        .comodel("res.partner").searchMethod("_search_partner").build())
                .build();
        JdmModelClassGenerator.GeneratedClass g = JdmModelClassGenerator.generate(def, OPTS);
        String src = g.source();
        isTrue(src.contains("public static String _default_name(Env env)"), src);
        isTrue(src.contains("public void _inverse_amount(Double value)"), src);
        isTrue(src.contains("public static java.util.List<Object> _search_partner("), src);
        isTrue(src.contains("public Double _compute_amount()"), src);
    }
}
