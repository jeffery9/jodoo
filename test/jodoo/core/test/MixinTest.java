package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.expr.Values;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Odoo AbstractModel (mixin) semantics: declaration, composition, runtime and dynamic evolution. */
public class MixinTest {
    private Fixtures.Runtime rt;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
    }

    private static List<ModelDef> withBase(ModelDef... more) {
        List<ModelDef> out = new ArrayList<>(Fixtures.baseModels());
        out.addAll(List.of(more));
        return out;
    }

    @Test("mixin declares an abstract model that cannot hold records")
    public void abstractModelCannotHoldRecords() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.mixin("mail", "mail.thread")
                        .field(FieldDef.of("x_note", FieldType.CHAR).build())
                        .method("ping", (c, a) -> "pong").build()));
        Model m = reg.model("mail.thread");
        isTrue(m.isMixin());
        eq(m.mixins(), List.of());
        isTrue(m.fields.containsKey("x_note"));

        Env env = new Env(reg, rt.store());
        isNull(env.read("mail.thread", 1, "x_note"));
        isTrue(String.valueOf(fails(() -> env.create("mail.thread", Map.of("x_note", "A")))
                .getMessage()).contains("abstract model cannot hold records"));
        isTrue(String.valueOf(fails(() -> env.write("mail.thread", List.of(1),
                Map.of("x_note", "B"))).getMessage()).contains("abstract model"));
        isTrue(String.valueOf(fails(() -> env.unlink("mail.thread", List.of(1)))
                .getMessage()).contains("abstract model"));
        isTrue(String.valueOf(fails(() -> env.search("mail.thread", List.of()))
                .getMessage()).contains("abstract model"));
        isTrue(String.valueOf(fails(() -> env.searchRead("mail.thread", List.of(), List.of()))
                .getMessage()).contains("abstract model"));
        isTrue(String.valueOf(fails(() -> env.invoke("mail.thread", List.of(1), "ping"))
                .getMessage()).contains("abstract model"));
        eq(rt.store().ids("mail.thread"), List.of());
        notNull(Env.bootstrap(reg, rt.store()));
    }

    @Test("prototype inheritance from a mixin yields a concrete model with its fields, methods and constraints")
    public void prototypeFromMixin() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.mixin("t", "t.mix")
                        .field(FieldDef.of("x_text", FieldType.CHAR).build())
                        .field(FieldDef.of("x_len", FieldType.INTEGER)
                                .compute("len(x_text)", "x_text").build())
                        .method("act", (c, a) -> "mix")
                        .method("_valid", (c, a) -> {
                            for (int id : c.ids)
                                if ("bad".equals(Env.of(c.env).read("t.doc", id, "x_text")))
                                    throw new IllegalArgumentException("bad text");
                            return true;
                        })
                        .constraint(List.of("x_text"), "_valid").build(),
                ModelDef.inherit("t", "t.doc", "t.mix")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "doc").build()));
        isTrue(reg.model("t.mix").isMixin());
        isFalse(reg.model("t.doc").isMixin());
        eq(reg.model("t.doc").mixins(), List.of("t.mix"));
        eq(reg.model("t.doc").fieldOrder(), List.of("x_text", "x_len", "name"));

        Env env = new Env(reg, rt.store());
        int id = env.create("t.doc", Map.of("name", "D", "x_text", "hello"));
        eq(env.read("t.doc", id, "x_len"), 5);
        eq(env.invoke("t.doc", List.of(id), "act"), "mixdoc");
        eq(rt.store().ids("t.mix"), List.of());

        env.write("t.doc", List.of(id), Map.of("x_text", "world!"));
        eq(env.read("t.doc", id, "x_len"), 6);
        throwsOf(IllegalArgumentException.class,
                () -> env.write("t.doc", List.of(id), Map.of("x_text", "bad")));
        eq(env.read("t.doc", id, "x_text"), "world!");
    }

    @Test("mixin compute may depend on a field declared only by the concrete host")
    public void mixinComputeDependsOnHostField() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.mixin("t", "t.summary_mix")
                        .field(FieldDef.of("x_summary", FieldType.INTEGER)
                                .compute("len(name)", "name").build()).build(),
                ModelDef.inherit("t", "t.doc", "t.summary_mix")
                        .field(FieldDef.of("name", FieldType.CHAR).build()).build()));
        Env env = new Env(reg, rt.store());
        int id = env.create("t.doc", Map.of("name", "abcd"));
        eq(env.read("t.doc", id, "x_summary"), 4);
        env.write("t.doc", List.of(id), Map.of("name", "abcdef"));
        eq(env.read("t.doc", id, "x_summary"), 6);
    }

    @Test("extension inheritance mixes an abstract model into an existing concrete model")
    public void extensionAddsMixinToConcreteModel() throws Exception {
        List<ModelDef> defs = withBase(
                ModelDef.mixin("mail", "mail.thread")
                        .field(FieldDef.of("x_note", FieldType.CHAR).defaultValue("N/A").build())
                        .method("action_confirm", (c, a) -> c.invokeSuper(a) + "+thread").build(),
                ModelDef.extend("sale.order", "mail.thread").build());
        Registry reg = Registry.compose(1L, defs);
        Model so = reg.model("sale.order");
        isFalse(so.isMixin());
        isTrue(so.mixins().contains("mail.thread"));
        isTrue(so.inheritChain().contains("mail.thread"));
        isTrue(so.fields.containsKey("x_note"));
        eq(so.methodChain("action_confirm"), List.of("sale", "base", "mail"));

        Env env = new Env(reg, rt.store());
        int p = Fixtures.partner(env, "Acme");
        int o = Fixtures.order(env, "SO-1", p);
        eq(env.read("sale.order", o, "x_note"), "N/A");
        eq(env.invoke("sale.order", List.of(o), "action_confirm"), "confirmed++thread");
        eq(env.read("sale.order", o, "state"), "confirmed");
    }

    @Test("installing a mixin backfills defaults on existing rows via bootstrap")
    public void mixinInstallationBackfillsDefaults() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        int o = Fixtures.order(rt.env(), "SO-1", p);
        List<ModelDef> defs = withBase(
                ModelDef.mixin("mail", "mail.thread")
                        .field(FieldDef.of("x_note", FieldType.CHAR).defaultValue("N/A").build()).build(),
                ModelDef.extend("sale.order", "mail.thread").build());
        Registry reg = Registry.compose(2L, defs);
        Env boot = Env.bootstrap(reg, rt.store());
        eq(boot.read("sale.order", o, "x_note"), "N/A");
        eq(rt.store().ids("mail.thread"), List.of());
    }

    @Test("multiple mixins merge in declaration order with super chain")
    public void multipleMixinsOrder() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.mixin("a", "t.m1")
                        .field(FieldDef.of("a", FieldType.CHAR).build())
                        .method("act", (c, a) -> "m1").build(),
                ModelDef.mixin("a", "t.m2")
                        .field(FieldDef.of("b", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "m2").build(),
                ModelDef.inherit("b", "t.doc", "t.m1", "t.m2")
                        .field(FieldDef.of("c", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "doc").build()));
        eq(reg.model("t.doc").fieldOrder(), List.of("a", "b", "c"));
        eq(reg.model("t.doc").mixins(), List.of("t.m1", "t.m2"));
        eq(reg.model("t.doc").methodChain("act"), List.of("a", "a", "b"));
        Env env = new Env(reg, rt.store());
        int id = env.create("t.doc", Map.of("a", "1", "b", "2"));
        eq(env.invoke("t.doc", List.of(id), "act"), "m1m2doc");
    }

    @Test("nested mixin chains and mixin extensions stay abstract until a concrete model inherits them")
    public void nestedMixins() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.mixin("a", "t.mix_a")
                        .field(FieldDef.of("a", FieldType.CHAR).build()).build(),
                ModelDef.mixin("a", "t.mix_b").inherit("t.mix_a")
                        .field(FieldDef.of("b", FieldType.CHAR).build()).build(),
                ModelDef.extend("t.mix_b").field(FieldDef.of("c", FieldType.CHAR).build()).build(),
                ModelDef.inherit("b", "t.doc", "t.mix_b").build()));
        isTrue(reg.model("t.mix_a").isMixin());
        isTrue(reg.model("t.mix_b").isMixin());
        eq(reg.model("t.mix_b").fieldOrder(), List.of("a", "b", "c"));
        eq(reg.model("t.mix_b").mixins(), List.of("t.mix_a"));
        isFalse(reg.model("t.doc").isMixin());
        eq(reg.model("t.doc").fieldOrder(), List.of("a", "b", "c"));
        eq(reg.model("t.doc").mixins(), List.of("t.mix_a", "t.mix_b"));
        Env env = new Env(reg, rt.store());
        int id = env.create("t.doc", Map.of("a", "A", "b", "B", "c", "C"));
        eq(env.read("t.doc", id, "b"), "B");
    }

    @Test("a mixin carrying _inherits propagates proxy fields to concrete inheritors")
    public void mixinWithDelegation() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.person")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build(),
                ModelDef.mixin("t", "t.partner_mix")
                        .delegate("t.person", "person_id")
                        .field(FieldDef.of("person_id", FieldType.MANY2ONE)
                                .comodel("t.person").build()).build(),
                ModelDef.inherit("t", "t.doc", "t.partner_mix")
                        .field(FieldDef.of("title", FieldType.CHAR).build()).build()));
        isFalse(reg.model("t.partner_mix").isProxyField("email")); // abstract: no records
        isTrue(reg.model("t.doc").isProxyField("email"));
        eq(List.of(reg.model("t.doc").proxyOf("email")),
                List.of("t.person", "person_id", "email"));

        Env env = new Env(reg, rt.store());
        int id = env.create("t.doc", Map.of("title", "T", "name", "Alice", "email", "a@x.com"));
        int person = Values.idsOf(env.read("t.doc", id, "person_id")).get(0);
        eq(env.read("t.person", person, "email"), "a@x.com");
        eq(env.read("t.doc", id, "name"), "Alice");
        env.write("t.doc", List.of(id), Map.of("email", "b@x.com"));
        eq(env.read("t.person", person, "email"), "b@x.com");
    }

    @Test("abstract mixins are rejected as comodels, delegation targets and cyclic extensions")
    public void invalidMixinUsage() {
        List<ModelDef> base = List.of(
                ModelDef.mixin("t", "t.mix")
                        .field(FieldDef.of("x", FieldType.CHAR).build()).build());
        List<ModelDef> asComodel = new ArrayList<>(base);
        asComodel.add(ModelDef.define("t", "t.doc")
                .field(FieldDef.of("mix_id", FieldType.MANY2ONE).comodel("t.mix").build()).build());
        isTrue(String.valueOf(fails(() -> Registry.compose(1L, asComodel)).getMessage())
                .contains("abstract model cannot be used as comodel"));

        List<ModelDef> asDelegate = new ArrayList<>(base);
        asDelegate.add(ModelDef.define("t", "t.doc")
                .delegate("t.mix", "mix_id")
                .field(FieldDef.of("mix_id", FieldType.MANY2ONE).comodel("t.mix").build()).build());
        isTrue(String.valueOf(fails(() -> Registry.compose(1L, asDelegate)).getMessage())
                .contains("abstract model cannot be a delegation target"));

        throwsOf(IllegalStateException.class, () -> Registry.compose(1L, List.of(
                ModelDef.mixin("t", "t.m1").build(),
                ModelDef.mixin("t", "t.m2").build(),
                ModelDef.extend("t.m1", "t.m2").build(),
                ModelDef.extend("t.m2", "t.m1").build())));
    }

    @Test("dynamic addMixin and applyMixin publish atomically and backfill existing rows")
    public void dynamicMixinEvolution() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        int o = Fixtures.order(rt.env(), "SO-1", p);
        Registry r2 = rt.mgr().addMixin("t.stamp", List.of(
                FieldDef.of("x_stamp", FieldType.CHAR).defaultValue("v1").build()));
        eq(r2.generation, 2L);
        isTrue(r2.model("t.stamp").isMixin());
        isFalse(r2.model("sale.order").fields.containsKey("x_stamp"));

        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().applyMixin("sale.order", "res.partner"));
        eq(rt.mgr().generation(), 2L);
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().applyMixin("sale.order", "ghost"));
        eq(rt.mgr().generation(), 2L);

        Registry r3 = rt.mgr().applyMixin("sale.order", "t.stamp");
        eq(r3.generation, 3L);
        isFalse(r3.model("sale.order").isMixin());
        eq(r3.model("sale.order").mixins(), List.of("t.stamp"));
        isTrue(r3.model("sale.order").fields.containsKey("x_stamp"));
        Env boot = Env.bootstrap(r3, rt.store());
        eq(boot.read("sale.order", o, "x_stamp"), "v1");
        eq(boot.readRaw("sale.order", o, "x_stamp"), "v1");
        isNull(new Env(r2, rt.store()).read("sale.order", o, "x_stamp")); // pinned old generation
        eq(rt.store().ids("t.stamp"), List.of());
    }
}
