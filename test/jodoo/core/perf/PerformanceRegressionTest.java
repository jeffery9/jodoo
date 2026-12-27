package jodoo.core.perf;

import jodoo.core.meta.BootstrapLedger;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.store.ConnectionPool;
import jodoo.core.runtime.FakeJdbc;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.PoolConfig;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/**
 * Deterministic, wall-clock-free performance regressions and JDBC/MemoryStore
 * domain equivalence checks backing ROADMAP R1–R5 and R12.
 */
public class PerformanceRegressionTest {
    /** Delegating store that counts storage calls without any timing assumptions. */
    private static final class CountingStore implements Store {
        final Store delegate;
        int idsCalls, getCalls, getAllCalls, getFieldCalls, putCalls;

        CountingStore(Store delegate) { this.delegate = delegate; }

        @Override public Map<String, Object> get(String model, int id) {
            getCalls++;
            return delegate.get(model, id);
        }
        @Override public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
            getAllCalls++;
            return delegate.getAll(model, ids);
        }
        @Override public Object getField(String model, int id, String field) {
            getFieldCalls++;
            return delegate.getField(model, id, field);
        }
        @Override public boolean immutableRows() { return delegate.immutableRows(); }
        @Override public void indexField(String model, String field) {
            delegate.indexField(model, field);
        }
        @Override public Set<Integer> indexLookup(String model, String field, Object value) {
            return delegate.indexLookup(model, field, value);
        }
        @Override public void put(String model, int id, Map<String, Object> row) {
            putCalls++;
            delegate.put(model, id, row);
        }
        @Override public int nextId(String model) { return delegate.nextId(model); }
        @Override public List<Integer> ids(String model) {
            idsCalls++;
            return delegate.ids(model);
        }
        @Override public void delete(String model, int id) { delegate.delete(model, id); }
    }

    @Test("bootstrap, read, indexed search, write and unlink stay within store-call bounds")
    public void storeCallBounds() throws Exception {
        Fixtures.Runtime fixture = Fixtures.tiny();
        CountingStore store = new CountingStore(new MemoryStore());
        BootstrapLedger ledger = new BootstrapLedger();
        Registry g1 = fixture.mgr().current();
        Env boot = Env.bootstrap(g1, store, Env.SUPERUSER_ID, null, ledger);
        int firstIds = store.idsCalls;
        isTrue("bootstrap scans each model once", firstIds > 0 && firstIds < 20);
        Env.bootstrap(g1, store, Env.SUPERUSER_ID, null, ledger);
        eq("settled generation performs no store reads", store.idsCalls, firstIds);
        eq(store.getAllCalls, 0);
        eq(store.getFieldCalls, 0);

        List<Integer> ids = new ArrayList<>();
        for (int i = 0; i < 120; i++)
            ids.add(boot.create("t.item", Map.of("name", "N" + i, "qty", i % 7)));

        store.idsCalls = 0;
        store.getAllCalls = 0;
        store.getFieldCalls = 0;
        eq(boot.read("t.item", ids, List.of("name", "qty")).size(), 120);
        eq("batch read uses one getAll", store.getAllCalls, 1);

        store.getAllCalls = 0;
        store.getFieldCalls = 0;
        List<Map<String, Object>> recordRows = jodoo.core.orm.RecordSet
                .browse(boot, "t.item", ids).read("name", "qty");
        eq(recordRows.size(), 120);
        eq(recordRows.get(119).get("qty"), 119 % 7);
        eq("recordset read uses one getAll", store.getAllCalls, 1);
        eq("recordset read avoids per-cell getField", store.getFieldCalls, 0);

        store.idsCalls = 0;
        eq(boot.search("t.item", List.of(List.of("qty", "=", 3))).size(), 17);
        eq("indexed equality avoids full id scan", store.idsCalls, 0);

        int putsBefore = store.putCalls;
        boot.write("t.item", ids, Map.of("name", "Updated"));
        isTrue("write is bounded by row count plus compute settles",
                store.putCalls - putsBefore < 400);

        store.idsCalls = 0;
        boot.unlink("t.item", ids.subList(0, 20));
        isTrue("batch unlink avoids per-row full scans", store.idsCalls < 20);

        // A dynamic field publish re-settles the new generation and backfills defaults.
        fixture.mgr().addField("t.item",
                FieldDef.of("flag", FieldType.BOOLEAN).defaultValue(true).build());
        Env refreshed = Env.bootstrap(fixture.mgr().current(), store, Env.SUPERUSER_ID, null, ledger);
        eq(refreshed.read("t.item", ids.get(119), "flag"), true);
    }

    @Test("JdbcStore and MemoryStore agree across domain operators, prefix trees and dot paths")
    public void jdbcAndMemoryDomainEquivalence() throws Exception {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        Store memory = new MemoryStore();
        FakeJdbc.Database db = FakeJdbc.db(FakeJdbc.url("perf-equivalence"));
        try (ConnectionPool pool = new ConnectionPool(FakeJdbc.url("perf-equivalence"), "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Store jdbc = new JdbcStore(pool);
            Env memEnv = Env.bootstrap(mgr.current(), memory);
            Env jdbcEnv = Env.bootstrap(mgr.current(), jdbc);
            seed(memEnv);
            seed(jdbcEnv);

            List<List<Object>> domains = List.of(
                    List.of(),
                    List.of(List.of("name", "=", "Acme")),
                    List.of(List.of("name", "!=", "Acme")),
                    List.of(List.of("active", "=", true)),
                    List.of(List.of("active", "=", false)),
                    List.of(List.of("vip", "=", true)),
                    List.of(List.of("name", "in", List.of("Acme", "Beta"))),
                    List.of(List.of("name", "not in", List.of("Acme"))),
                    List.of(List.of("name", "ilike", "a")),
                    List.of(List.of("name", "not ilike", "a")),
                    List.of(List.of("name", "like", "A")),
                    List.of(List.of("name", "not like", "A")),
                    List.of(List.of("name", "=?", false)),
                    List.of(List.of("name", "=?", true)),
                    List.of(List.of("name", "=", "5")),
                    List.of(List.of("name", "<>", "Acme")),
                    List.of(List.of("name", "=ilike", "acme")),
                    List.of(List.of("name", ">", "Beta")),
                    List.of(List.of("name", ">=", "Beta")),
                    List.of(List.of("name", "<", "Beta")),
                    List.of(List.of("name", "<=", "Beta")),
                    List.of(List.of("id", ">", 2)),
                    List.of(List.of("id", "in", List.of(1, 3))),
                    List.of("&", List.of("active", "=", true), List.of("name", "ilike", "a")),
                    List.of("|", List.of("name", "=", "Acme"), List.of("name", "=", "Beta")),
                    List.of("!", List.of("name", "=", "Acme")),
                    List.of("&", "|", List.of("name", "=", "Acme"),
                            List.of("name", "=", "Beta"), "!", List.of("vip", "=", true)),
                    List.of("|", "&", List.of("active", "=", true),
                            List.of("name", ">=", "Beta"), List.of("id", "<=", 2)));
            for (List<Object> domain : domains) {
                eq("res.partner search " + domain,
                        memEnv.search("res.partner", domain),
                        jdbcEnv.search("res.partner", domain));
                eq("res.partner count " + domain,
                        memEnv.searchCount("res.partner", Query.of().domain(domain)),
                        jdbcEnv.searchCount("res.partner", Query.of().domain(domain)));
            }
            List<List<Object>> orderDomains = List.of(
                    List.of(List.of("state", "=", "draft")),
                    List.of(List.of("partner_id.name", "ilike", "acme")),
                    List.of(List.of("partner_id.name", ">=", "Beta")),
                    List.of(List.of("partner_id.name", "<", "Beta")),
                    List.of(List.of("amount_total", ">=", 10)),
                    List.of(List.of("amount_total", ">", 14)),
                    List.of(List.of("amount_total", "<=", 14)),
                    List.of("|", List.of("state", "=", "draft"),
                            List.of("partner_id.name", "=", "Acme")));
            for (List<Object> domain : orderDomains) {
                eq("sale.order search " + domain,
                        memEnv.search("sale.order", domain),
                        jdbcEnv.search("sale.order", domain));
                eq("sale.order count " + domain,
                        memEnv.searchCount("sale.order", Query.of().domain(domain)),
                        jdbcEnv.searchCount("sale.order", Query.of().domain(domain)));
            }
            for (String order : List.of("amount_total desc, name asc",
                    "partner_id.name asc, name desc", "state asc, id desc")) {
                Query q = Query.of().order(order).offset(0).limit(10);
                eq("sale.order searchRead order " + order,
                        memEnv.searchRead("sale.order", q, List.of("name", "state", "amount_total")),
                        jdbcEnv.searchRead("sale.order", q, List.of("name", "state", "amount_total")));
            }
            for (List<Object> domain : List.<List<Object>>of(
                    List.of(),
                    List.of(List.of("state", "=", "draft")),
                    List.of("|", List.of("state", "=", "draft"),
                            List.of("state", "=", "done")))) {
                for (Query q : List.of(Query.of().domain(domain),
                        Query.of().domain(domain).order("state asc").limit(2))) {
                    eq("sale.order read_group " + domain,
                            memEnv.readGroup("sale.order", q, List.of("state"),
                                    List.of("amount_total:sum", "amount_total:avg", "name:count")),
                            jdbcEnv.readGroup("sale.order", q, List.of("state"),
                                    List.of("amount_total:sum", "amount_total:avg", "name:count")));
                }
            }
            isTrue("FakeJdbc executed candidate lookups", db.calls().size() > 0);
            isTrue("read_group aggregates were pushed into SQL GROUP BY",
                    db.calls().stream().anyMatch(c ->
                            c.sql().startsWith("SELECT /*agg:first*/ MIN(id)")));
        }
    }

    @Test("JDBC and MemoryStore agree on child_of and parent_of over a materialized parent_path")
    public void jdbcAndMemoryParentStoreEquivalence() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.baseModels());
        defs.add(ModelDef.define("dyn", "perf.node")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE).comodel("perf.node").build())
                .field(FieldDef.of("parent_path", FieldType.CHAR).build())
                .build());
        RegistryManager mgr = new RegistryManager(defs);
        String url = FakeJdbc.url("perf-parent-store");
        FakeJdbc.db(url);
        try (ConnectionPool pool = new ConnectionPool(url, "", "",
                PoolConfig.builder().minIdle(1).maxSize(4).evictionPeriodMs(0).build())) {
            Env mem = Env.bootstrap(mgr.current(), new MemoryStore());
            Env jdbc = Env.bootstrap(mgr.current(), new JdbcStore(pool));
            for (Env e : List.of(mem, jdbc)) {
                int root = e.create("perf.node", Map.of("name", "Root"));
                int a = e.create("perf.node", Map.of("name", "A", "parent_id", root));
                int b = e.create("perf.node", Map.of("name", "B", "parent_id", a));
                e.create("perf.node", Map.of("name", "C", "parent_id", b));
                e.create("perf.node", Map.of("name", "Other"));
                e.write("perf.node", List.of(a), Map.of("parent_id", root));
            }
            List<List<Object>> domains = List.of(
                    List.of(List.of("parent_id", "child_of", 1)),
                    List.of(List.of("parent_id", "child_of", 2)),
                    List.of(List.of("parent_id", "child_of", List.of(1, 2))),
                    List.of(List.of("parent_id", "parent_of", 4)),
                    List.of(List.of("parent_id", "parent_of", 3)),
                    List.of("&", List.of("parent_id", "child_of", 1),
                            List.of("name", "!=", "B")));
            for (List<Object> domain : domains) {
                eq("parent_store search " + domain,
                        mem.search("perf.node", domain), jdbc.search("perf.node", domain));
                eq("parent_store count " + domain,
                        mem.searchCount("perf.node", Query.of().domain(domain)),
                        jdbc.searchCount("perf.node", Query.of().domain(domain)));
            }
        }
    }

    private static void seed(Env env) throws Exception {
        int acme = env.create("res.partner", Map.of("name", "Acme", "vip", true));
        int beta = env.create("res.partner", Map.of("name", "Beta"));
        env.create("res.partner", Map.of("name", "Gamma", "active", false));
        env.create("res.partner", Map.of("name", "5"));
        int o1 = env.create("sale.order", Map.of("name", "SO-1", "partner_id", acme));
        int o2 = env.create("sale.order", Map.of("name", "SO-2", "partner_id", beta));
        env.create("sale.order", Map.of("name", "SO-3", "partner_id", acme, "state", "done"));
        env.create("sale.order.line", Map.of("order_id", o1, "qty", 2, "price", 7.0));
        env.create("sale.order.line", Map.of("order_id", o2, "qty", 1, "price", 3.0));
    }
}
