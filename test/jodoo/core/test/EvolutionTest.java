package jodoo.core.test;

import jodoo.core.orm.Env;
import jodoo.core.FieldDef;
import jodoo.core.FieldType;
import jodoo.core.ModelDef;
import jodoo.core.Registry;
import jodoo.core.RegistryManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static jodoo.core.test.Assert.*;

/** Online model evolution: generation pinning, atomic publish and runtime model synthesis. */
public class EvolutionTest {
    private Fixtures.Runtime rt;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
    }

    @Test("generation increments on every mutation and old Registry is immutable")
    public void generationAndImmutability() {
        Registry g1 = rt.reg();
        eq(rt.mgr().generation(), 1L);
        rt.mgr().addField("res.partner", FieldDef.of("x_score", FieldType.INTEGER).defaultValue(0).build());
        Registry g2 = rt.reg();
        eq(rt.mgr().generation(), 2L);
        isFalse(g1 == g2);
        isFalse(g1.model("res.partner").fields.containsKey("x_score"));
        isTrue(g2.model("res.partner").fields.containsKey("x_score"));
        eq(g1.generation, 1L);
        eq(g2.generation, 2L);
    }

    @Test("addField extends existing records without DDL and Env stays pinned")
    public void addField() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        Env pinned = rt.env();
        rt.mgr().addField("res.partner", FieldDef.of("x_vip_level", FieldType.INTEGER).defaultValue(7).build());
        eq(pinned.read("res.partner", p, "x_vip_level"), null);
        Env fresh = new Env(rt.reg(), rt.store());
        // Existing rows are not backfilled with a newly added field's default.
        isNull(fresh.read("res.partner", p, "x_vip_level"));
        int p2 = fresh.create("res.partner", Map.of("name", "Beta"));
        eq(fresh.read("res.partner", p2, "x_vip_level"), 7);
        fresh.write("res.partner", List.of(p2), Map.of("x_vip_level", 9));
        eq(fresh.read("res.partner", p2, "x_vip_level"), 9);
    }

    @Test("setCompute installs a runtime expression and bootstraps existing rows")
    public void setCompute() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        rt.mgr().addField("res.partner", FieldDef.of("x_bonus", FieldType.INTEGER).defaultValue(0).build());
        rt.mgr().setCompute("res.partner", "x_bonus", "if(active, 10, 0)", "active");
        Env boot = Env.bootstrap(rt.reg(), rt.store());
        eq(boot.read("res.partner", p, "x_bonus"), 10);
        boot.write("res.partner", List.of(p), Map.of("active", false));
        eq(boot.read("res.partner", p, "x_bonus"), 0);
    }

    @Test("setCompute on unknown field is rejected")
    public void setComputeUnknownField() {
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().setCompute("res.partner", "ghost", "1", "active"));
    }

    @Test("addMethod appends a layer that can call invokeSuper")
    public void addMethod() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        int o = Fixtures.order(rt.env(), "SO-1", p);
        rt.mgr().addMethod("sale.order", "action_confirm", (c, a) -> c.invokeSuper(a) + "!");
        eq(rt.reg().model("sale.order").methodChain("action_confirm").size(), 3);
        Env fresh = new Env(rt.reg(), rt.store());
        eq(fresh.invoke("sale.order", List.of(o), "action_confirm"), "confirmed+!");
        eq(fresh.read("sale.order", o, "state"), "confirmed");
    }

    @Test("addConstraint enforces a newly installed invariant")
    public void addConstraint() throws Exception {
        int p = Fixtures.partner(rt.env(), "Acme");
        rt.mgr().addMethod("res.partner", "_forbid_blank", (c, a) -> {
            if ("".equals(c.get("email"))) throw new IllegalArgumentException("blank email");
            return true;
        });
        rt.mgr().addConstraint("res.partner", List.of("email"), "_forbid_blank");
        Env fresh = new Env(rt.reg(), rt.store());
        Assert.fails(() -> fresh.write("res.partner", List.of(p), Map.of("email", "")));
        eq(fresh.read("res.partner", p, "email"), null);
        fresh.write("res.partner", List.of(p), Map.of("email", "a@acme.test"));
        eq(fresh.read("res.partner", p, "email"), "a@acme.test");
    }

    @Test("addModel synthesizes a brand-new model with defaults and required checks")
    public void addModel() throws Exception {
        rt.mgr().addModel(ModelDef.define("dyn", "x.custom")
                .field(FieldDef.of("x_name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("x_qty", FieldType.INTEGER).defaultValue(1).build())
                .build());
        eq(rt.mgr().generation(), 2L);
        Env fresh = new Env(rt.reg(), rt.store());
        int id = fresh.create("x.custom", Map.of("x_name", "Hello"));
        eq(fresh.read("x.custom", id, "x_name"), "Hello");
        eq(fresh.read("x.custom", id, "x_qty"), 1);
        eq(fresh.search("x.custom", List.of(List.of("x_name", "=", "Hello"))), List.of(id));
        throwsOf(IllegalArgumentException.class, () -> fresh.create("x.custom", Map.of()));
    }

    @Test("a failed publication leaves the registry usable for subsequent mutations")
    public void failedPublishIsAtomic() {
        rt.mgr().addField("res.partner", FieldDef.of("x_kind", FieldType.CHAR).build());
        eq(rt.mgr().generation(), 2L);
        throwsOf(IllegalArgumentException.class,
                () -> rt.mgr().addField("res.partner", FieldDef.of("x_kind", FieldType.INTEGER).build()));
        eq(rt.mgr().generation(), 2L);
        rt.mgr().addField("res.partner", FieldDef.of("x_ok", FieldType.INTEGER).defaultValue(1).build());
        eq(rt.mgr().generation(), 3L);
        isTrue(rt.reg().model("res.partner").fields.containsKey("x_kind"));
        isTrue(rt.reg().model("res.partner").fields.containsKey("x_ok"));
    }

    @Test("concurrent generation publishes are atomic and lose no deltas")
    public void concurrentPublish() throws Exception {
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            Thread t = new Thread(() -> {
                try {
                    start.await();
                    rt.mgr().addField("res.partner",
                            FieldDef.of("x_c" + n, FieldType.INTEGER).defaultValue(n).build());
                } catch (Throwable e) {
                    failure.compareAndSet(null, e);
                }
            });
            workers.add(t);
            t.start();
        }
        start.countDown();
        for (Thread t : workers) t.join();
        isNull("concurrent publish error", failure.get());
        eq(rt.mgr().generation(), 1L + threads);
        for (int i = 0; i < threads; i++)
            isTrue("field x_c" + i, rt.reg().model("res.partner").fields.containsKey("x_c" + i));
    }
}
