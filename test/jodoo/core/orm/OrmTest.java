package jodoo.core.orm;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.OnDelete;
import jodoo.core.meta.Registry;
import jodoo.core.store.Store;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Odoo ORM layer: recordsets, query options, read_group, ondelete, m2m and transactions. */
public class OrmTest {
    private Fixtures.Runtime rt;

    @Before
    public void setup() throws Exception {
        rt = Fixtures.base();
    }

    @Test("default_get and name_create honour field defaults and context")
    public void defaultGetAndNameCreateHonourContext() throws Exception {
        Env env = rt.env();
        Map<String, Object> defaults = env.withContext(Map.of("default_vip", true))
                .defaultGet("res.partner", List.of("name", "vip", "active"));
        eq(defaults.get("vip"), true);
        eq(defaults.get("active"), true);
        isTrue(!defaults.containsKey("name"));
        List<Object> created = env.withContext(Map.of("default_vip", true))
                .nameCreate("res.partner", "Quick Partner");
        eq(created.size(), 2);
        eq(created.get(1), "Quick Partner");
        eq(env.read("res.partner", ((Number) created.get(0)).intValue(), "vip"), true);
    }

    @Test("with_context propagates active_test and default_* values across Env views")
    public void envWithContextPropagatesActiveTestAndDefaultValues() throws Exception {
        Env env = rt.env();
        int p1 = env.withContext(Map.of("default_vip", true))
                .create("res.partner", Map.of("name", "A"));
        int p2 = env.create("res.partner", Map.of("name", "B"));
        int p3 = env.withContext(Map.of("default_vip", true))
                .create("res.partner", Map.of("name", "C", "vip", false));
        eq(env.read("res.partner", p1, "vip"), true);
        eq(env.read("res.partner", p2, "vip"), false);
        eq(env.read("res.partner", p3, "vip"), false);
        env.write("res.partner", List.of(p2), Map.of("active", false));
        eq(env.search("res.partner", List.of()), List.of(p1, p3));
        eq(env.searchCount("res.partner", Query.of()), 2);
        Env all = env.withContext(Map.of("active_test", false));
        eq(all.search("res.partner", List.of()), List.of(p1, p2, p3));
        eq(all.searchCount("res.partner", Query.of()), 3);
        eq(all.search("res.partner", Query.of().activeTest(true)), List.of(p1, p3));
        eq(all.withUser(Env.SUPERUSER_ID).context().get("active_test"), false);
        eq(all.sudo().context().get("active_test"), false);
        eq(all.withAcl(null).context().get("active_test"), false);
    }

    @Test("recordset browse, exists, ensureOne, set operations, mapped and filtered")
    public void recordSetBasics() throws Exception {
        Env env = rt.env();
        int p1 = Fixtures.partner(env, "Alpha");
        int p2 = Fixtures.partner(env, "Beta");
        int p3 = Fixtures.partner(env, "Gamma");
        RecordSet a = RecordSet.browse(env, "res.partner", List.of(p1, p2, p3, 999));
        eq(a.size(), 4);
        eq(a.exists().ids(), List.of(p1, p2, p3));
        eq(RecordSet.browse(env, "res.partner", List.of(p1)).ensureOne(), p1);
        eq(a.mapped("name"), java.util.Arrays.asList("Alpha", "Beta", "Gamma", null));

        RecordSet left = RecordSet.browse(env, "res.partner", List.of(p1, p2));
        RecordSet right = RecordSet.browse(env, "res.partner", List.of(p2, p3));
        eq(left.union(right).ids(), List.of(p1, p2, p3));
        eq(left.subtract(right).ids(), List.of(p1));
        eq(left.intersect(right).ids(), List.of(p2));
        eq(left.filteredDomain(List.of(List.of("name", "ilike", "al"))).ids(), List.of(p1));
        eq(left.filtered(rs -> "Beta".equals(rs.get("name"))).ids(), List.of(p2));
        eq(left.sorted("name desc").ids(), List.of(p2, p1));
        eq(left.read("name").size(), 2);
        isFalse(RecordSet.of(env, "res.partner").write(Map.of("name", "X")));
        throwsOf(IllegalStateException.class, () -> a.ensureOne());
        throwsOf(IllegalArgumentException.class, () -> new RecordSet(env, "mail.missing", List.of()));
    }

    @Test("query active_test, order, offset and limit follow Odoo search semantics")
    public void queryOptions() throws Exception {
        Env env = rt.env();
        int p1 = Fixtures.partner(env, "Cedar");
        int p2 = Fixtures.partner(env, "Alpha");
        int p3 = Fixtures.partner(env, "Beta");
        Fixtures.partner(env, "Inactive");
        int inactive = env.search("res.partner", List.of(List.of("name", "=", "Inactive"))).get(0);
        env.write("res.partner", List.of(inactive), Map.of("active", false));

        eq(env.search("res.partner", Query.of()), List.of(p1, p2, p3));
        eq(env.search("res.partner", Query.of().activeTest(false)), List.of(p1, p2, p3, inactive));
        eq(env.search("res.partner", Query.of().domain(List.of(List.of("active", "=", false)))),
                List.of(inactive));
        eq(env.search("res.partner", Query.of().order("name asc")), List.of(p2, p3, p1));
        eq(env.search("res.partner", Query.of().order("name desc").offset(1).limit(1)), List.of(p3));
        eq(env.searchCount("res.partner", Query.of().order("name").offset(1).limit(1)), 3);
        isTrue(p1 > 0);
    }

    @Test("order supports dot paths and active_test respects explicit domain predicates")
    public void orderDotPathAndActiveDomain() throws Exception {
        Env env = rt.env();
        int a = Fixtures.partner(env, "Zeta");
        int b = Fixtures.partner(env, "Alpha");
        int oa = Fixtures.order(env, "SO-1", a);
        int ob = Fixtures.order(env, "SO-2", b);
        RecordSet orders = RecordSet.of(env, "sale.order");
        eq(orders.search(Query.of().order("partner_id.name asc")).ids(), List.of(ob, oa));
        eq(orders.search(Query.of().order("partner_id.name desc").limit(1)).ids(), List.of(oa));
        eq(orders.search(Query.of().domain(List.of(List.of("state", "=", "draft")))).ids(),
                List.of(oa, ob));
    }

    @Test("domain supports like, ilike, wildcards and optional equals")
    public void domainLikeOperators() throws Exception {
        Env env = rt.env();
        Fixtures.partner(env, "Alpha Beta");
        Fixtures.partner(env, "ALPHA Gamma");
        Fixtures.partner(env, "Omega");
        eq(env.search("res.partner", List.of(List.of("name", "ilike", "alpha"))).size(), 2);
        eq(env.search("res.partner", List.of(List.of("name", "like", "Alpha"))).size(), 1);
        eq(env.search("res.partner", List.of(List.of("name", "ilike", "alpha%"))).size(), 2);
        eq(env.search("res.partner", List.of(List.of("name", "like", "_lpha Beta"))).size(), 1);
        eq(env.search("res.partner", List.of(List.of("name", "not ilike", "alpha"))).size(), 1);
        eq(env.search("res.partner", List.of(List.of("name", "=?", false))).size(), 3);
        eq(env.search("res.partner", List.of(List.of("name", "=?", "Omega"))).size(), 1);
    }

    @Test("read_group groups records and evaluates sum, avg, min, max and count")
    public void readGroupAggregates() throws Exception {
        Env env = rt.env();
        int p = Fixtures.partner(env, "Acme");
        int o1 = Fixtures.order(env, "SO-1", p);
        int o2 = Fixtures.order(env, "SO-2", p);
        env.create("sale.order.line", Map.of("order_id", o1, "qty", 2, "price", 5.0));
        env.create("sale.order.line", Map.of("order_id", o1, "qty", 1, "price", 3.0));
        env.create("sale.order.line", Map.of("order_id", o2, "qty", 4, "price", 2.0));
        env.invoke("sale.order", List.of(o2), "action_confirm");

        List<Map<String, Object>> rows = env.readGroup("sale.order", Query.of().order("state asc"),
                List.of("state"), List.of("amount_total:sum", "amount_total:avg",
                        "amount_total:max", "name:count"));
        eq(rows.size(), 2);
        eq(rows.get(0).get("state"), "confirmed");
        eq(rows.get(0).get("__count"), 1);
        numEq(rows.get(0).get("amount_total:sum"), 8.0);
        numEq(rows.get(0).get("amount_total:avg"), 8.0);
        eq(rows.get(0).get("__domain"), List.of(List.of("state", "=", "confirmed")));
        eq(rows.get(1).get("state"), "draft");
        numEq(rows.get(1).get("amount_total:sum"), 13.0);
        numEq(rows.get(1).get("amount_total:max"), 13.0);
        eq(rows.get(1).get("name:count"), 1);

        eq(env.readGroup("sale.order", Query.of().limit(1), List.of("state"), List.of()).size(), 1);
        throwsOf(IllegalArgumentException.class,
                () -> env.readGroup("sale.order", Query.of(), List.of("state"), List.of("name:median")));
    }

    @Test("read_group sum and avg accumulate decimal fields without binary float drift")
    public void readGroupDecimalAggregates() throws Exception {
        Env env = rt.env();
        int p = Fixtures.partner(env, "Precision");
        int o = Fixtures.order(env, "SO-P", p);
        env.create("sale.order.line", Map.of("order_id", o, "qty", 1, "price", 0.1));
        env.create("sale.order.line", Map.of("order_id", o, "qty", 1, "price", 0.2));
        List<Map<String, Object>> rows = env.readGroup("sale.order.line",
                Query.of().domain(List.of(List.of("order_id", "=", o))),
                List.of("order_id"), List.of("price:sum", "price:avg", "subtotal:sum"));
        eq(rows.size(), 1);
        numEq(rows.get(0).get("price:sum"), 0.3);
        numEq(rows.get(0).get("price:avg"), 0.15);
        numEq(rows.get(0).get("subtotal:sum"), 0.3);
    }

    @Test("ondelete set null, cascade and restrict propagate with full rollback")
    public void ondeletePolicies() throws Exception {
        Env env = rt.env();
        int p1 = Fixtures.partner(env, "Acme");
        int o1 = Fixtures.order(env, "SO-1", p1);
        int line = env.create("sale.order.line",
                Map.of("order_id", o1, "qty", 2, "price", 5.0));
        // default m2o set null on partner unlink
        env.unlink("res.partner", List.of(p1));
        isNull(env.readRaw("sale.order", o1, "partner_id"));
        eq(env.read("sale.order", o1, "name"), "SO-1");

        // default o2m cascade on order unlink
        env.unlink("sale.order", List.of(o1));
        isNull(storeRow("sale.order.line", line));

        // restrict blocks deletion and leaves data intact
        Registry reg = Registry.compose(2L, new ArrayList<>(Fixtures.baseModels()) {{
            add(ModelDef.extend("sale.order")
                    .field(FieldDef.of("partner_id", FieldType.MANY2ONE)
                            .comodel("res.partner").ondelete(OnDelete.RESTRICT).build()).build());
        }});
        Env env2 = new Env(reg, rt.store());
        int p2 = Fixtures.partner(env2, "Locked");
        int o2 = Fixtures.order(env2, "SO-2", p2);
        isTrue(String.valueOf(fails(() -> env2.unlink("res.partner", List.of(p2)))
                .getMessage()).contains("referenced by sale.order.partner_id"));
        notNull(storeRow("res.partner", p2));
        notNull(storeRow("sale.order", o2));
    }

    @Test("many2many stores relation ids and honors ondelete set null")
    public void many2manyRelation() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.tag").field(FieldDef.of("name", FieldType.CHAR).build()).build(),
                ModelDef.define("t", "t.doc")
                        .field(FieldDef.of("name", FieldType.CHAR).build())
                        .field(FieldDef.of("tag_ids", FieldType.MANY2MANY).comodel("t.tag").build())
                        .build()));
        Env env = new Env(reg, rt.store());
        int t1 = env.create("t.tag", Map.of("name", "urgent"));
        int t2 = env.create("t.tag", Map.of("name", "billing"));
        int d = env.create("t.doc", Map.of("name", "D", "tag_ids", List.of(t1, t2)));
        eq(env.read("t.doc", d, "tag_ids"), List.of(t1, t2));
        eq(env.search("t.doc", List.of(List.of("tag_ids", "in", List.of(t2)))), List.of(d));
        env.unlink("t.tag", List.of(t1));
        eq(env.read("t.doc", d, "tag_ids"), List.of(t2));
        eq(reg.model("t.doc").fields.get("tag_ids").ondelete, OnDelete.SET_NULL);
    }

    @Test("non-stored computed fields are evaluated on read without persisting")
    public void nonStoredCompute() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.item")
                        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(2).build())
                        .field(FieldDef.of("price", FieldType.FLOAT).defaultValue(3.0).build())
                        .field(FieldDef.of("amount", FieldType.FLOAT)
                                .compute("qty * price", "qty", "price").store(false).build())
                        .build()));
        Env env = new Env(reg, rt.store());
        int id = env.create("t.item", Map.of());
        isNull(env.readRaw("t.item", id, "amount"));
        numEq(env.read("t.item", id, "amount"), 6.0);
        env.write("t.item", List.of(id), Map.of("qty", 5));
        isNull(env.readRaw("t.item", id, "amount"));
        numEq(env.read("t.item", id, "amount"), 15.0);
    }

    @Test("name_get and name_search honor _rec_name with id fallback")
    public void nameGetAndSearch() throws Exception {
        Registry reg = Registry.compose(1L, List.of(
                ModelDef.define("t", "t.code")
                        .recName("x_code")
                        .field(FieldDef.of("x_code", FieldType.CHAR).build())
                        .field(FieldDef.of("note", FieldType.CHAR).build()).build()));
        Env env = new Env(reg, rt.store());
        int a = env.create("t.code", Map.of("x_code", "AB-100", "note", "first"));
        int b = env.create("t.code", Map.of("x_code", "CD-200", "note", "second"));
        eq(env.nameGet("t.code", List.of(a, b)), List.of(
                Map.of("id", a, "name", "AB-100"), Map.of("id", b, "name", "CD-200")));
        eq(env.nameSearch("t.code", "ab-", List.of(), 10), List.of(Map.of("id", a, "name", "AB-100")));
        eq(env.nameSearch("t.code", "", List.of(), 1).size(), 1);
        eq(env.nameSearch("t.code", "first", List.of(), 10), List.of()); // note is not _rec_name
        eq(reg.model("t.code").recName, "x_code");
    }

    @Test("explicit Env transaction commits atomically or rolls back all nested writes")
    public void explicitTransaction() throws Exception {
        Env env = rt.env();
        int p = env.inTransaction(() -> Fixtures.partner(env, "Committed"));
        eq(env.read("res.partner", p, "name"), "Committed");
        String message = String.valueOf(fails(() -> env.inTransaction(() -> {
            Fixtures.partner(env, "Rollback-1");
            Fixtures.partner(env, "Rollback-2");
            throw new IllegalStateException("abort");
        })).getMessage());
        eq(message, "abort");
        eq(env.search("res.partner", List.of(List.of("name", "ilike", "Rollback"))), List.of());
        eq(env.search("res.partner", List.of(List.of("name", "=", "Committed"))), List.of(p));
    }

    /** Delegating store that counts ids() calls to verify batch unlink reuse. */
    private static final class CountingIdsStore implements Store {
        final Store delegate;
        int idsCalls;
        CountingIdsStore(Store delegate) { this.delegate = delegate; }
        @Override public Map<String, Object> get(String model, int id) { return delegate.get(model, id); }
        @Override public void put(String model, int id, Map<String, Object> row) { delegate.put(model, id, row); }
        @Override public int nextId(String model) { return delegate.nextId(model); }
        @Override public List<Integer> ids(String model) { idsCalls++; return delegate.ids(model); }
        @Override public void delete(String model, int id) { delegate.delete(model, id); }
    }

    @Test("batch unlink reuses id lists without stale state across cascade policies")
    public void batchUnlinkCascadeConsistency() throws Exception {
        rt.mgr().addModel(ModelDef.define("dyn", "x_r2_owner")
                .field(FieldDef.of("name", FieldType.CHAR).build()).build());
        rt.mgr().addModel(ModelDef.define("dyn", "x_r2_link")
                .field(FieldDef.of("owner_id", FieldType.MANY2ONE).comodel("x_r2_owner")
                        .ondelete("cascade").build())
                .field(FieldDef.of("note", FieldType.CHAR).build()).build());
        CountingIdsStore counting = new CountingIdsStore(rt.store());
        Env env = new Env(rt.reg(), counting);
        int o1 = env.create("x_r2_owner", Map.of("name", "O1"));
        int o2 = env.create("x_r2_owner", Map.of("name", "O2"));
        env.create("x_r2_link", Map.of("owner_id", o1, "note", "L1"));
        env.create("x_r2_link", Map.of("owner_id", o2, "note", "L2"));
        counting.idsCalls = 0;
        env.unlink("x_r2_owner", List.of(o1, o2));
        isTrue("id lists stay bounded across batch unlink: " + counting.idsCalls,
                counting.idsCalls < 40);
        eq(env.search("x_r2_owner", List.of()), List.of());
        eq(env.search("x_r2_link", List.of()), List.of());
        int o3 = env.create("x_r2_owner", Map.of("name", "O3"));
        env.create("x_r2_link", Map.of("owner_id", o3, "note", "L3"));
        env.unlink("x_r2_owner", List.of(o3));
        eq(env.search("x_r2_link", List.of()), List.of());
    }

    private Map<String, Object> storeRow(String model, int id) {
        return rt.store().get(model, id);
    }
}
