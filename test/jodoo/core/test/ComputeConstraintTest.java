package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Compute triggers, rank-ordered flush, inverse propagation, constraints and rollback. */
public class ComputeConstraintTest {

    @Test("chained computes settle in rank order on create and write")
    public void chainedCompute() throws Exception {
        Fixtures.Runtime rt = Fixtures.tiny();
        Env env = rt.env();
        int id = env.create("t.item", Map.of("name", "A", "qty", 3, "unit", 2.0));
        eq(env.readRaw("t.item", id, "total"), 6.0);
        eq(env.readRaw("t.item", id, "double_total"), 12.0);
        isTrue(rt.reg().rankOf("t.item", "double_total") > rt.reg().rankOf("t.item", "total"));
        env.write("t.item", List.of(id), Map.of("qty", 5));
        eq(env.read("t.item", id, "total"), 10.0);
        eq(env.read("t.item", id, "double_total"), 20.0);
        env.write("t.item", List.of(id), Map.of("unit", 1.5));
        eq(env.read("t.item", id, "total"), 7.5);
        eq(env.read("t.item", id, "double_total"), 15.0);
    }

    @Test("inverse relation propagates line writes to parent aggregate")
    public void inversePropagation() throws Exception {
        Fixtures.Runtime rt = Fixtures.base();
        Env env = rt.env();
        int p = Fixtures.partner(env, "Acme");
        int o = Fixtures.order(env, "SO-1", p);
        int l1 = env.create("sale.order.line",
                Map.of("order_id", o, "qty", 2, "price", 5.0));
        int l2 = env.create("sale.order.line",
                Map.of("order_id", o, "qty", 3, "price", 5.0));
        eq(env.read("sale.order", o, "amount_total"), 25.0);
        env.write("sale.order.line", List.of(l1), Map.of("qty", 4));
        eq(env.read("sale.order.line", l1, "subtotal"), 20.0);
        eq(env.read("sale.order", o, "amount_total"), 35.0);
        env.write("sale.order.line", List.of(l2), Map.of("price", 1.0));
        eq(env.read("sale.order", o, "amount_total"), 23.0);
    }

    @Test("constraint rejection rolls back both create and write")
    public void constraintRollback() throws Exception {
        Fixtures.Runtime rt = Fixtures.tiny();
        Env env = rt.env();
        int id = env.create("t.item", Map.of("name", "A", "qty", 2, "unit", 3.0));
        Throwable onWrite = Assert.fails(() -> env.write("t.item", List.of(id), Map.of("qty", -1)));
        isTrue(onWrite.getMessage().contains("negative qty"));
        eq(env.read("t.item", id, "qty"), 2);
        eq(env.read("t.item", id, "total"), 6.0);
        eq(env.read("t.item", id, "double_total"), 12.0);
        eq(env.store.ids("t.item"), List.of(id));
        Throwable onCreate = Assert.fails(() -> env.create("t.item", Map.of("name", "B", "qty", -5)));
        isTrue(onCreate.getMessage().contains("negative qty"));
        eq(env.store.ids("t.item"), List.of(id));
    }

    @Test("constraints can watch computed fields and roll back their source")
    public void constraintOnComputedField() throws Exception {
        ModelDef def = ModelDef.define("t", "t.guard")
                .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                .field(FieldDef.of("doubled", FieldType.INTEGER)
                        .compute("qty * 2", "qty").build())
                .method("_small", (c, a) -> {
                    if (((Number) c.get("doubled")).intValue() > 10)
                        throw new IllegalArgumentException("too big");
                    return true;
                })
                .constraint(List.of("doubled"), "_small")
                .build();
        Fixtures.Runtime rt = new Fixtures.Runtime(new jodoo.core.meta.RegistryManager(List.of(def)),
                new jodoo.core.runtime.MemoryStore(), null);
        Env env = new Env(rt.reg(), rt.store());
        int id = env.create("t.guard", Map.of("qty", 4));
        eq(env.read("t.guard", id, "doubled"), 8);
        Assert.fails(() -> env.write("t.guard", List.of(id), Map.of("qty", 6)));
        eq(env.read("t.guard", id, "qty"), 4);
        eq(env.read("t.guard", id, "doubled"), 8);
    }

    @Test("required validation failure leaves no partial record")
    public void requiredRollback() throws Exception {
        Fixtures.Runtime rt = Fixtures.tiny();
        Env env = rt.env();
        int id = env.create("t.item", Map.of("name", "A"));
        Assert.fails(() -> env.write("t.item", List.of(id), Map.of("name", null)));
        eq(env.read("t.item", id, "name"), "A");
    }

    @Test("bootstrap recomputes all computed fields after registry reload")
    public void bootstrapRecompute() throws Exception {
        Fixtures.Runtime rt = Fixtures.tiny();
        Env env = rt.env();
        int id = env.create("t.item", Map.of("name", "A", "qty", 3, "unit", 2.0));
        rt.mgr().setCompute("t.item", "double_total", "total * 10", "total");
        eq(rt.mgr().generation(), 2L);
        eq(env.read("t.item", id, "double_total"), 12.0);
        Env boot = Env.bootstrap(rt.mgr().current(), rt.store());
        eq(boot.read("t.item", id, "double_total"), 60.0);
    }

    @Test("invokeSuper from the base layer fails with no super layer")
    public void noSuperLayer() throws Exception {
        Fixtures.Runtime rt = new Fixtures.Runtime(
                new jodoo.core.meta.RegistryManager(List.of(ModelDef.define("t", "t.leaf")
                        .method("act", (c, a) -> c.invokeSuper(a)).build())),
                new jodoo.core.runtime.MemoryStore(), null);
        Env env = new Env(rt.reg(), rt.store());
        int id = env.create("t.leaf", Map.of());
        throwsOf(IllegalStateException.class, () -> env.invoke("t.leaf", List.of(id), "act"));
    }

    @Test("Call exposes an Odoo-style self facade for recordset CRUD and vals delegation")
    public void callSelfFacade() throws Exception {
        jodoo.core.meta.RegistryManager mgr = new jodoo.core.meta.RegistryManager(List.of(
                ModelDef.define("t", "t.self")
                        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
                        .method("create", (c, a) -> {
                            Map<String, Object> vals = c.vals();
                            vals.put("name", String.valueOf(vals.get("name")).trim());
                            return c.superWith(vals);
                        })
                        .method("write", (c, a) -> {
                            Map<String, Object> vals = c.vals();
                            vals.put("name", String.valueOf(vals.get("name")).trim());
                            return c.superWith(vals);
                        })
                        .method("action_bump", (c, a) -> c.write(
                                Map.of("qty", jodoo.core.expr.Values.num(c.get("qty")) + 1)))
                        .method("action_read", (c, a) -> c.read("name", "qty"))
                        .method("action_clone", (c, a) -> c.create(Map.of("name", "Clone")))
                        .method("action_remove", (c, a) -> c.unlink())
                        .method("action_bad_super", (c, a) -> c.superWith(Map.of()))
                        .build()));
        jodoo.core.runtime.MemoryStore store = new jodoo.core.runtime.MemoryStore();
        Env env = new Env(mgr.current(), store);
        int id = (int) env.invoke("t.self", List.of(), "create", Map.of("name", "  A  "));
        eq(env.read("t.self", id, "name"), "A");
        eq(env.invoke("t.self", List.of(id), "action_bump"), true);
        eq(env.read("t.self", id, "qty"), 2);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>)
                env.invoke("t.self", List.of(id), "action_read");
        eq(rows.size(), 1);
        eq(rows.get(0).get("name"), "A");
        eq(rows.get(0).get("qty"), 2);

        eq(env.invoke("t.self", List.of(id), "write", List.of(id),
                Map.of("name", "  B  ")), true);
        eq(env.read("t.self", id, "name"), "B");

        Map<String, Object> incoming = new java.util.LinkedHashMap<>(Map.of("name", "  C  "));
        eq(env.invoke("t.self", List.of(), "create", incoming), 2);
        eq("vals() must return a mutable copy", incoming.get("name"), "  C  ");
        eq(env.read("t.self", 2, "name"), "C");

        eq(env.invoke("t.self", List.of(id), "action_clone"), 3);
        eq(env.read("t.self", 3, "name"), "Clone");
        throwsOf(IllegalStateException.class,
                () -> env.invoke("t.self", List.of(id), "action_bad_super"));
        eq(env.invoke("t.self", List.of(id), "action_remove"), true);
        isTrue(env.search("t.self", List.of()).contains(2));
        isTrue(env.search("t.self", List.of()).contains(3));
    }

    @Test("unchanged writes do not trigger recomputation or constraints")
    public void noOpWrite() throws Exception {
        Fixtures.Runtime rt = Fixtures.tiny();
        Env env = rt.env();
        int good = env.create("t.item", Map.of("name", "A", "qty", 2));
        env.write("t.item", List.of(good), Map.of("qty", 2));
        eq(env.read("t.item", good, "total"), 2.0);
        Assert.fails(() -> env.create("t.item", Map.of("name", "B", "qty", -1)));
        eq(env.store.ids("t.item"), List.of(good));
    }
}
