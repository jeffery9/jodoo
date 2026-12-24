package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Odoo _inherit (extension / prototype / mixin) and _inherits (delegation) semantics. */
public class InheritanceTest {
    private Fixtures.Runtime rt;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
    }

    private static List<ModelDef> with(List<ModelDef> base, ModelDef... more) {
        List<ModelDef> out = new ArrayList<>(base);
        out.addAll(List.of(more));
        return out;
    }

    @Test("_name == _inherit is an in-place extension, not a self-referential prototype")
    public void extensionWithNameEqualsInherit() {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("base", "m").field(FieldDef.of("name", FieldType.CHAR).build()).build(),
                ModelDef.define("sale", "m").inherit("m")
                        .field(FieldDef.of("x_tag", FieldType.CHAR).build()).build()
        ));
        eq(reg.models.size(), 1);
        eq(reg.model("m").mods, List.of("base", "sale"));
        isTrue(reg.model("m").fields.containsKey("x_tag"));
        eq(reg.model("m").inheritChain(), List.of());
    }

    @Test("prototype inheritance copies fields, method layers and constraints into an isolated model")
    public void prototypeCopiesMetadata() throws Exception {
        List<ModelDef> defs = with(Fixtures.baseModels(),
                ModelDef.inherit("custom", "x.vip_order", "sale.order")
                        .field(FieldDef.of("x_level", FieldType.INTEGER).defaultValue(1).build())
                        .method("action_confirm", (c, a) -> c.invokeSuper(a) + "+")
                        .build());
        Registry reg = Registry.compose(2L, defs);
        RegistryManager mgr = new RegistryManager(defs);
        Env env = new Env(mgr.current(), rt.store());
        eq(mgr.current().model("x.vip_order").inheritChain(), List.of("sale.order"));
        eq(mgr.current().model("x.vip_order").methodChain("action_confirm"), List.of("sale", "base", "custom"));
        isTrue(reg.model("x.vip_order").fields.containsKey("amount_total"));
        isTrue(reg.model("x.vip_order").fields.containsKey("x_level"));

        int p = Fixtures.partner(env, "Acme");
        int id = env.create("x.vip_order", Map.of("name", "SO-X", "partner_id", p));
        eq(env.read("x.vip_order", id, "state"), "draft");
        eq(env.read("x.vip_order", id, "x_level"), 1);
        eq(env.invoke("x.vip_order", List.of(id), "action_confirm"), "confirmed++");
        eq(env.read("x.vip_order", id, "state"), "confirmed");
        eq(rt.store().ids("sale.order"), List.of());
    }

    @Test("prototype inherits parent constraints and parent extensions declared earlier")
    public void prototypeInheritsConstraintsAndExtensions() throws Exception {
        List<ModelDef> defs = List.of(
                ModelDef.define("t", "t.item")
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .method("_positive", (c, a) -> {
                            for (int id : c.ids)
                                if (jodoo.core.expr.Values.num(Env.of(c.env).read(c.model.name, id, "qty")) < 0)
                                    throw new IllegalArgumentException("negative qty");
                            return true;
                        })
                        .constraint(List.of("qty"), "_positive").build(),
                ModelDef.extend("t.item").field(FieldDef.of("x_note", FieldType.CHAR).build()).build(),
                ModelDef.inherit("t", "t.item_2", "t.item").build()
        );
        Registry reg = Registry.compose(1L, defs);
        Model m = reg.model("t.item_2");
        isTrue(m.fields.containsKey("x_note"));
        eq(m.constraints().size(), 1);
        Env env = new Env(reg, rt.store());
        int id = env.create("t.item_2", Map.of());
        throwsOf(IllegalArgumentException.class,
                () -> env.write("t.item_2", List.of(id), Map.of("qty", -3)));
        eq(env.read("t.item_2", id, "qty"), 1);
    }

    @Test("multiple _inherit parents merge fields, methods and constraints in order")
    public void mixinMultipleParents() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("a", "m.base")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(0).build())
                        .method("act", (c, a) -> "base")
                        .method("_c", (c, a) -> true)
                        .constraint(List.of("qty"), "_c").build(),
                ModelDef.define("a", "m.mix")
                        .field(FieldDef.of("tag", FieldType.CHAR).build())
                        .method("act", (c, a) -> "mix").build(),
                ModelDef.inherit("b", "m.combo", "m.base", "m.mix")
                        .field(FieldDef.of("extra", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "+combo").build()
        ));
        eq(reg.model("m.combo").fieldOrder(), List.of("name", "qty", "tag", "extra"));
        eq(reg.model("m.combo").methodChain("act"), List.of("a", "a", "b"));
        eq(reg.model("m.combo").inheritChain(), List.of("m.base", "m.mix"));
        eq(reg.model("m.combo").constraints().size(), 1);
        Env env = new Env(reg, rt.store());
        int id = env.create("m.combo", Map.of("name", "A"));
        eq(env.invoke("m.combo", List.of(id), "act"), "mix+combo");
    }

    @Test("multi-level prototype inheritance preserves the full parent chain")
    public void multiLevelPrototype() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("a", "lvl.a").field(FieldDef.of("a", FieldType.CHAR).build())
                        .method("act", (c, a) -> "a").build(),
                ModelDef.inherit("b", "lvl.b", "lvl.a")
                        .field(FieldDef.of("b", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "b").build(),
                ModelDef.inherit("c", "lvl.c", "lvl.b")
                        .field(FieldDef.of("c", FieldType.CHAR).build())
                        .method("act", (c, a) -> c.invokeSuper(a) + "c").build()
        ));
        eq(reg.model("lvl.c").inheritChain(), List.of("lvl.a", "lvl.b"));
        eq(reg.model("lvl.c").fieldOrder(), List.of("a", "b", "c"));
        eq(reg.model("lvl.c").methodChain("act"), List.of("a", "b", "c"));
        Env env = new Env(reg, rt.store());
        int id = env.create("lvl.c", Map.of("a", "1"));
        eq(env.invoke("lvl.c", List.of(id), "act"), "abc");
    }

    @Test("prototype inheritance rejects unknown parents, cycles and field type conflicts")
    public void prototypeErrors() {
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.inherit("t", "a", "ghost").build())));
        throwsOf(IllegalStateException.class, () -> Registry.compose(1L, List.of(
                ModelDef.inherit("t", "a", "b").build(),
                ModelDef.inherit("t", "b", "a").build())));
        throwsOf(IllegalArgumentException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("a", "p").field(FieldDef.of("v", FieldType.CHAR).build()).build(),
                ModelDef.define("a", "q").field(FieldDef.of("v", FieldType.INTEGER).build()).build(),
                ModelDef.inherit("b", "child", "p", "q").build())));
    }

    @Test("a prototype model can also declare _inherits delegation")
    public void prototypeWithDelegation() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("a", "p.base")
                        .field(FieldDef.of("name", FieldType.CHAR).build()).build(),
                ModelDef.inherit("b", "p.child", "p.base")
                        .delegate("res.partner", "partner_id")
                        .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                                .comodel("res.partner").build()).build(),
                ModelDef.define("base", "res.partner")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build()
        ));
        isFalse(reg.model("p.child").isProxyField("name"));
        isTrue(reg.model("p.child").isProxyField("email"));
        Env env = new Env(reg, rt.store());
        int p = env.create("res.partner", Map.of("name", "P", "email", "p@x"));
        int id = env.create("p.child", Map.of("name", "C", "partner_id", p));
        eq(env.read("p.child", id, "name"), "C");
        eq(env.read("p.child", id, "email"), "p@x");
    }

    @Test("_inherits create with proxy fields automatically creates the parent record")
    public void createAutoCreatesParent() throws Exception {
        Env env = rt.env();
        int u = env.create("res.users", Map.of(
                "login", "admin", "name", "Administrator", "email", "admin@example.com"));
        Object link = env.read("res.users", u, "partner_id");
        notNull(link);
        int p = jodoo.core.expr.Values.idsOf(link).get(0);
        eq(rt.store().ids("res.partner"), List.of(p));
        eq(env.read("res.partner", p, "name"), "Administrator");
        eq(env.read("res.users", u, "name"), "Administrator");
        eq(env.read("res.users", u, "email"), "admin@example.com");
        eq(env.read("res.users", u, "active"), Boolean.TRUE);
        eq(env.search("res.users", List.of(List.of("email", "=", "admin@example.com"))), List.of(u));
    }

    @Test("_inherits write delegates to the parent while local fields stay local")
    public void writeDelegatesToParent() throws Exception {
        Env env = rt.env();
        int u = env.create("res.users", Map.of("login", "admin", "name", "Admin"));
        int p = jodoo.core.expr.Values.idsOf(env.read("res.users", u, "partner_id")).get(0);
        env.write("res.users", List.of(u), Map.of("email", "new@example.com", "login", "root"));
        eq(env.read("res.partner", p, "email"), "new@example.com");
        eq(env.read("res.users", u, "email"), "new@example.com");
        eq(env.read("res.users", u, "login"), "root");
        isNull(env.readRaw("res.users", u, "email"));
    }

    @Test("_inherits create with an existing link updates that parent instead of creating a new one")
    public void createWithExistingLink() throws Exception {
        Env env = rt.env();
        int p = Fixtures.partner(env, "Acme");
        int u = env.create("res.users", Map.of("login", "u", "partner_id", p, "email", "u@acme.com"));
        eq(rt.store().ids("res.partner"), List.of(p));
        eq(env.read("res.partner", p, "email"), "u@acme.com");
        eq(env.read("res.users", u, "name"), "Acme");
    }

    @Test("proxy fields validate against parent field types and required constraints atomically")
    public void proxyValidationAndRollback() throws Exception {
        Env env = rt.env();
        throwsOf(IllegalArgumentException.class,
                () -> env.create("res.users", Map.of("login", "u", "vip", "not-a-bool")));
        eq(rt.store().ids("res.partner"), List.of());
        eq(rt.store().ids("res.users"), List.of());

        throwsOf(IllegalArgumentException.class,
                () -> env.create("res.users", Map.of("login", "u", "email", "orphan@x.com")));
        eq(rt.store().ids("res.partner"), List.of());
        eq(rt.store().ids("res.users"), List.of());
    }

    @Test("multiple _inherits delegates route each proxy field to its own parent")
    public void multipleDelegates() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.person")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.org")
                        .field(FieldDef.of("org_name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("code", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.account")
                        .delegate("t.person", "person_id")
                        .delegate("t.org", "org_id")
                        .field(FieldDef.of("person_id", FieldType.MANY2ONE).comodel("t.person").build())
                        .field(FieldDef.of("org_id", FieldType.MANY2ONE).comodel("t.org").build())
                        .field(FieldDef.of("login", FieldType.CHAR).required(true).build()).build()
        ));
        Env env = new Env(reg, rt.store());
        int a = env.create("t.account", Map.of(
                "login", "alice", "name", "Alice", "org_name", "Acme", "code", "O-1"));
        int person = jodoo.core.expr.Values.idsOf(env.read("t.account", a, "person_id")).get(0);
        int org = jodoo.core.expr.Values.idsOf(env.read("t.account", a, "org_id")).get(0);
        eq(env.read("t.person", person, "name"), "Alice");
        eq(env.read("t.org", org, "org_name"), "Acme");
        eq(env.read("t.account", a, "code"), "O-1");
        env.write("t.account", List.of(a), Map.of("email", "alice@x.com", "code", "O-2"));
        eq(env.read("t.person", person, "email"), "alice@x.com");
        eq(env.read("t.org", org, "code"), "O-2");
    }

    @Test("chained _inherits delegates read and write through multiple levels")
    public void chainedDelegation() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.leaf")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.mid")
                        .delegate("t.leaf", "leaf_id")
                        .field(FieldDef.of("leaf_id", FieldType.MANY2ONE).comodel("t.leaf").build())
                        .field(FieldDef.of("login", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.top")
                        .delegate("t.mid", "mid_id")
                        .field(FieldDef.of("mid_id", FieldType.MANY2ONE).comodel("t.mid").build())
                        .field(FieldDef.of("pin", FieldType.CHAR).build()).build()
        ));
        Env env = new Env(reg, rt.store());
        int top = env.create("t.top", Map.of("pin", "1234", "name", "Chain"));
        eq(env.read("t.top", top, "name"), "Chain");
        env.write("t.top", List.of(top), Map.of("email", "chain@x.com"));
        eq(env.read("t.top", top, "email"), "chain@x.com");
        eq(env.search("t.top", List.of(List.of("email", "=", "chain@x.com"))), List.of(top));
        eq(rt.store().ids("t.leaf").size(), 1);
        eq(rt.store().ids("t.mid").size(), 1);
    }

    @Test("parent field changes propagate to child computes depending on a proxy field")
    public void proxyComputePropagation() throws Exception {
        List<ModelDef> defs = List.of(
                ModelDef.define("t", "t.base")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("email", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.child")
                        .delegate("t.base", "base_id")
                        .field(FieldDef.of("base_id", FieldType.MANY2ONE).comodel("t.base").build())
                        .field(FieldDef.of("x_email_len", FieldType.INTEGER)
                                .compute("len(email)", "email").build()).build()
        );
        Registry reg = Registry.compose(1L, defs);
        Env env = new Env(reg, rt.store());
        int c = env.create("t.child", Map.of("email", "a@b.c"));
        int b = jodoo.core.expr.Values.idsOf(env.read("t.child", c, "base_id")).get(0);
        eq(env.read("t.child", c, "x_email_len"), 5);
        eq(env.search("t.child", List.of(List.of("email", "=", "a@b.c"))), List.of(c));

        env.write("t.base", List.of(b), Map.of("email", "longer@x.com"));
        eq(env.read("t.child", c, "email"), "longer@x.com");
        eq(env.read("t.child", c, "x_email_len"), 12);
        eq(env.search("t.child", List.of(List.of("email", "=", "longer@x.com"))), List.of(c));
    }

    @Test("cyclic _inherits delegation is rejected")
    public void cyclicDelegation() {
        throwsOf(IllegalStateException.class, () -> Registry.compose(1L, List.of(
                ModelDef.define("t", "a").delegate("b", "b_id")
                        .field(FieldDef.of("b_id", FieldType.MANY2ONE).comodel("b").build()).build(),
                ModelDef.define("t", "b").delegate("a", "a_id")
                        .field(FieldDef.of("a_id", FieldType.MANY2ONE).comodel("a").build()).build()
        )));
    }

    @Test("dynamic addInherits publishes atomically and exposes proxy fields")
    public void dynamicAddInherits() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        int o = Fixtures.order(rt.env(), "SO-1", p);
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().addInherits("sale.order", "res.partner", "ghost"));
        eq(rt.mgr().generation(), 1L);
        isFalse(rt.reg().model("sale.order").isProxyField("email"));

        Registry reg = rt.mgr().addInherits("sale.order", "res.partner", "partner_id");
        eq(reg.generation, 2L);
        isTrue(reg.model("sale.order").isProxyField("email"));
        eq(List.of(reg.model("sale.order").proxyOf("email")),
                List.of("res.partner", "partner_id", "email"));
        Env env = new Env(reg, rt.store());
        eq(env.read("sale.order", o, "email"), null);
        env.write("sale.order", List.of(o), Map.of("email", "so@acme.com"));
        eq(env.read("res.partner", p, "email"), "so@acme.com");
    }
}
