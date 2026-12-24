package jodoo.core.test;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Metadata composition, inheritance, delegation, method layers and rank graph. */
public class MetadataTest {

    @Test("enum parsing is case/whitespace tolerant and rejects unknown types")
    public void fieldTypeParse() {
        eq(FieldType.parse(" char "), FieldType.CHAR);
        eq(FieldType.parse("Many2one"), FieldType.MANY2ONE);
        isTrue(FieldType.MANY2ONE.isRelational());
        isTrue(FieldType.ONE2MANY.isRelational());
        isTrue(FieldType.MANY2MANY.isRelational());
        isFalse(FieldType.CHAR.isRelational());
        isFalse(FieldType.SELECTION.isRelational());
        throwsOf(IllegalArgumentException.class, () -> FieldType.parse(null));
        throwsOf(IllegalArgumentException.class, () -> FieldType.parse("bogus_type"));
    }

    @Test("field names require lowercase snake_case and compute implies readonly")
    public void fieldDefBuilder() {
        FieldDef f = FieldDef.of("x_total", FieldType.INTEGER)
                .compute("qty * 2", "qty").defaultValue(0).build();
        eq(f.name, "x_total");
        eq(f.label, "x_total");
        isTrue(f.readonly);
        eq(f.compute, "qty * 2");
        eq(f.depends, List.of("qty"));
        eq(f.defaultValue, 0);
        isTrue(f.store);
        throwsOf(IllegalArgumentException.class, () -> FieldDef.of("XBad", FieldType.CHAR));
        throwsOf(IllegalArgumentException.class, () -> FieldDef.of("1bad", FieldType.CHAR));
        throwsOf(IllegalArgumentException.class, () -> FieldDef.of(null, FieldType.CHAR));
        FieldDef custom = FieldDef.of("state", FieldType.SELECTION)
                .label("Status").selection("a", "b").store(false).build();
        eq(custom.label, "Status");
        eq(custom.selection, List.of("a", "b"));
        isFalse(custom.store);
    }

    @Test("define and extend resolve target and enforce pure-extension inherit")
    public void modelDefTarget() {
        eq(ModelDef.define("sale", "sale.order").build().target(), "sale.order");
        eq(ModelDef.extend("sale.order").build().target(), "sale.order");
        eq(ModelDef.extend("sale.order").build().module, "base");
        throwsOf(IllegalArgumentException.class, () -> ModelDef.define("base", "").build());
    }

    @Test("module contributions merge fields monotonically and accumulate method layers")
    public void registryMerge() {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("base", "demo.item")
                        .field(FieldDef.of("name", FieldType.CHAR).label("Name").build())
                        .field(FieldDef.of("state", FieldType.SELECTION).selection("draft").build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .method("act", (c, a) -> "base").build(),
                ModelDef.define("sale", "demo.item")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).label("Item Name").build())
                        .field(FieldDef.of("state", FieldType.SELECTION).selection("open").build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(5).readonly(true).build())
                        .method("act", (c, a) -> "sale").build(),
                ModelDef.extend("demo.item")
                        .method("act", (c, a) -> "ext").build()
        ));
        Model m = reg.model("demo.item");
        eq(m.mods, List.of("base", "sale"));
        eq(m.methodChain("act"), List.of("base", "sale", "base"));
        eq(m.fieldOrder(), List.of("name", "state", "qty"));
        isTrue(m.fields.get("name").required);
        eq(m.fields.get("name").label, "Item Name");
        eq(m.fields.get("state").selection, List.of("open"));
        eq(m.fields.get("qty").defaultValue, 5);
        isTrue(m.fields.get("qty").readonly);
        eq(m.methodChain("missing"), List.of());
    }

    @Test("conflicting field types across modules are rejected")
    public void conflictingFieldType() {
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("a", "m").field(FieldDef.of("v", FieldType.CHAR).build()).build(),
                ModelDef.define("b", "m").field(FieldDef.of("v", FieldType.INTEGER).build()).build()
        )));
    }

    @Test("_inherits exposes delegate fields as proxy fields without shadowing local fields")
    public void delegation() {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("base", "res.partner")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).label("Name").build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build(),
                ModelDef.define("base", "res.users")
                        .delegate("res.partner", "partner_id")
                        .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                                .comodel("res.partner").build())
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("login", FieldType.CHAR).build()).build()
        ));
        Model user = reg.model("res.users");
        isTrue(user.isProxyField("email"));
        isFalse(user.isProxyField("name"));
        eq(user.fields.get("email").type, FieldType.CHAR);
        eq(user.fields.get("email").label, "email");
        eq(user.fields.get("name").type, FieldType.CHAR);
    }

    @Test("invalid delegation links and unknown delegates are rejected")
    public void invalidDelegation() {
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("base", "parent").build(),
                ModelDef.define("base", "child").delegate("ghost", "link_id")
                        .field(FieldDef.of("link_id", FieldType.MANY2ONE).comodel("parent").build()).build()
        )));
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("base", "parent").build(),
                ModelDef.define("base", "other").build(),
                ModelDef.define("base", "child").delegate("parent", "other_id")
                        .field(FieldDef.of("other_id", FieldType.MANY2ONE).comodel("other").build()).build()
        )));
    }

    @Test("rank increases along compute dependency chain and triggers are ordered by rank")
    public void rankAndTriggers() {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("a", FieldType.INTEGER).build())
                        .field(FieldDef.of("b", FieldType.INTEGER).compute("a * 2", "a").build())
                        .field(FieldDef.of("c", FieldType.INTEGER).compute("b + 1", "b").build())
                        .field(FieldDef.of("d", FieldType.INTEGER).compute("a + c", "a", "c").build())
                        .build()
        ));
        eq(reg.rankOf("m", "a"), 0);
        eq(reg.rankOf("m", "b"), 1);
        eq(reg.rankOf("m", "c"), 2);
        isTrue(reg.rankOf("m", "d") > reg.rankOf("m", "b"));
        List<Registry.ComputedSpec> onA = reg.triggersFor("m", "a");
        eq(onA.size(), 2);
        isTrue(onA.get(0).rank() <= onA.get(1).rank());
    }

    @Test("self-dependent and cyclic computes are rejected at composition time")
    public void cyclicCompute() {
        throwsOf(IllegalStateException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("a", FieldType.INTEGER).compute("a", "a").build()).build()
        )));
        throwsOf(IllegalStateException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("a", FieldType.INTEGER).compute("b", "b").build())
                        .field(FieldDef.of("b", FieldType.INTEGER).compute("a", "a").build()).build()
        )));
    }

    @Test("registry validates selection values, comodels and depends roots")
    public void registryValidation() {
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("s", FieldType.SELECTION).build()).build()
        )));
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("p", FieldType.MANY2ONE).comodel("ghost").build()).build()
        )));
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "m")
                        .field(FieldDef.of("c", FieldType.INTEGER).compute("1", "ghost").build()).build()
        )));
    }

    @Test("constraints are recorded per module on the composed model")
    public void constraintsMetadata() {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("a", "m")
                        .method("_c", (c, a) -> true)
                        .constraint(List.of("qty"), "_c").build(),
                ModelDef.define("b", "m")
                        .constraint(List.of("price"), "_c").build()
        ));
        eq(reg.model("m").constraints().size(), 2);
        eq(reg.model("m").constraints().get(0), new jodoo.core.meta.Constraint(List.of("qty"), "_c"));
        eq(reg.model("m").constraints().get(1), new jodoo.core.meta.Constraint(List.of("price"), "_c"));
    }
}
