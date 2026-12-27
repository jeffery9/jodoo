package jodoo.core.bdd;

import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/orm.feature. */
public class OrmBddTest {
    @Test("Given a counting store and a RecordSet of several sale orders; when I read several fields, map a relational field and check record existence; then results match per-record reads and each batch uses one getAll without per-cell reads")
    public void ormRecordSetBatchReads() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int p1 = Fixtures.partner(env, "P1");
        int p2 = Fixtures.partner(env, "P2");
        int o1 = Fixtures.order(env, "SO1", p1);
        int o2 = Fixtures.order(env, "SO2", p2);
        jodoo.core.orm.RecordSet set = jodoo.core.orm.RecordSet.browse(env, "sale.order", List.of(o1, o2));

        store.resetReads();
        List<Map<String, Object>> rows = set.read("name", "partner_id");
        eq(rows.size(), 2);
        eq(rows.get(0).get("id"), o1);
        eq(rows.get(0).get("name"), "SO1");
        eq(rows.get(0).get("partner_id"), p1);
        eq(rows.get(1).get("id"), o2);
        eq(rows.get(1).get("name"), "SO2");
        eq(rows.get(1).get("partner_id"), p2);
        eq("recordset read uses one getAll", store.getAllCalls, 1);
        eq("recordset read avoids per-cell getField", store.getFieldCalls, 0);
        eq("recordset read avoids per-record get", store.getCalls, 0);

        store.resetReads();
        eq(set.mapped("partner_id"), List.of(p1, p2));
        eq("mapped reads the relation in one getAll", store.getAllCalls, 1);
        eq("mapped avoids per-cell getField", store.getFieldCalls, 0);
        eq("mapped avoids per-record get", store.getCalls, 0);

        store.resetReads();
        jodoo.core.orm.RecordSet withMissing =
                jodoo.core.orm.RecordSet.browse(env, "sale.order", List.of(o2, 999999, o1));
        eq(withMissing.exists().ids(), List.of(o2, o1));
        eq("exists uses one batched getAll", store.getAllCalls, 1);
        eq("exists avoids per-record get", store.getCalls, 0);
        eq("exists avoids per-cell getField", store.getFieldCalls, 0);
    }

    @Test("Given a sale order line with qty 2 and price 10; then line subtotal and order total are 20.0")
    public void ormComputedSubtotalAndOrderTotal() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        numEq(r.env().read("sale.order.line", lid, "subtotal"), 20.0);
        numEq(r.env().read("sale.order", oid, "amount_total"), 20.0);
    }

    @Test("Given a sale order line; when I attempt to write qty 0; then constraint fails and write rolls back")
    public void ormConstraintRollback() throws Exception {
        Fixtures.Runtime r = base();
        int pid = Fixtures.partner(r.env(), "P1");
        int oid = Fixtures.order(r.env(), "SO1", pid);
        int lid = r.env().create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> r.env().write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        isTrue(err.getMessage().contains("qty must be positive"));
        eq(r.env().read("sale.order.line", lid, "qty"), 2);
    }

    @Test("Given partners P1 and P2; when I search by name = P2; then one record is returned")
    public void ormDomainSearchByField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("name", "=", "P2"))), List.of(p2));
    }

    @Test("Given partners P1 and P2; when I search by id = 2; then one record is returned")
    public void ormDomainSearchByIdPseudoField() throws Exception {
        Fixtures.Runtime r = base();
        Fixtures.partner(r.env(), "P1");
        int p2 = Fixtures.partner(r.env(), "P2");
        eq(r.env().search("res.partner", List.of(List.of("id", "=", p2))), List.of(p2));
    }

    @Test("Given two many2many models with explicit inverse fields and a document linked to two tags; "
            + "when I remove one tag, write the inverse side, abort a transaction and unlink the document; "
            + "then both sides stay symmetric and rollback restores the previous links")
    public void ormSymmetricMany2ManyInverse() throws Exception {
        jodoo.core.meta.Registry reg = jodoo.core.meta.Registry.compose(1L, List.of(
                jodoo.core.meta.ModelDef.define("t", "t.tag")
                        .field(jodoo.core.meta.FieldDef.of("name", jodoo.core.meta.FieldType.CHAR).build())
                        .field(jodoo.core.meta.FieldDef.of("doc_ids", jodoo.core.meta.FieldType.MANY2MANY)
                                .comodel("t.doc").inverse("tag_ids").build())
                        .build(),
                jodoo.core.meta.ModelDef.define("t", "t.doc")
                        .field(jodoo.core.meta.FieldDef.of("name", jodoo.core.meta.FieldType.CHAR).build())
                        .field(jodoo.core.meta.FieldDef.of("tag_ids", jodoo.core.meta.FieldType.MANY2MANY)
                                .comodel("t.tag").inverse("doc_ids").build())
                        .build()));
        jodoo.core.orm.Env env = new jodoo.core.orm.Env(reg, new jodoo.core.store.MemoryStore());
        int t1 = env.create("t.tag", Map.of("name", "urgent"));
        int t2 = env.create("t.tag", Map.of("name", "billing"));
        int d1 = env.create("t.doc", Map.of("name", "D1", "tag_ids", List.of(t1, t2)));
        int d2 = env.create("t.doc", Map.of("name", "D2", "tag_ids", List.of(t1)));
        eq(env.read("t.tag", t1, "doc_ids"), List.of(d1, d2));
        eq(env.read("t.tag", t2, "doc_ids"), List.of(d1));

        env.write("t.doc", List.of(d1), Map.of("tag_ids", List.of(t2)));
        eq(env.read("t.tag", t1, "doc_ids"), List.of(d2));
        eq(env.read("t.tag", t2, "doc_ids"), List.of(d1));

        env.write("t.tag", List.of(t1), Map.of("doc_ids", List.of(d1, d2)));
        eq(env.read("t.doc", d1, "tag_ids"), List.of(t1, t2));
        eq(env.read("t.doc", d2, "tag_ids"), List.of(t1));

        throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
            env.write("t.doc", List.of(d1), Map.of("tag_ids", List.of()));
            throw new IllegalStateException("abort");
        }));
        eq(env.read("t.doc", d1, "tag_ids"), List.of(t1, t2));
        eq(env.read("t.tag", t1, "doc_ids"), List.of(d1, d2));
        eq(env.read("t.tag", t2, "doc_ids"), List.of(d1));

        env.unlink("t.doc", List.of(d1));
        eq(env.read("t.tag", t1, "doc_ids"), List.of(d2));
        eq(env.read("t.tag", t2, "doc_ids"), List.of());
    }

    @Test("Given a JdbcStore-backed runtime; when I commit partners in one transaction and abort another "
            + "transaction with partners; then only committed partners are visible on a separate connection "
            + "and all borrowed connections are returned")
    public void ormJdbcTransactionBoundary() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-boundary");
        jodoo.core.runtime.FakeJdbc.Database db = jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool pool = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store store = new jodoo.core.store.JdbcStore(pool);
            jodoo.core.orm.Env env = new jodoo.core.orm.Env(
                    new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current(), store);
            int committed = env.inTransaction(() -> {
                int p = Fixtures.partner(env, "Committed");
                Fixtures.partner(env, "Committed-2");
                return p;
            });
            throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
                Fixtures.partner(env, "Aborted-1");
                Fixtures.partner(env, "Aborted-2");
                throw new IllegalStateException("abort");
            }));
            eq(db.commits(), 1);
            eq(db.rollbacks(), 1);
            eq(store.ids("res.partner"), List.of(committed, committed + 1));
            eq(pool.getStats().active, 0);
        }
    }

    @Test("Given two JdbcStore instances over separate connection pools on one database; "
            + "when both stores allocate ids concurrently and one transaction is rolled back; "
            + "then all allocated ids are unique and cover the full sequence without gaps")
    public void ormCrossProcessJdbcSequence() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-cross-seq");
        jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(4)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(4)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            int rolledBackId = 0;
            jodoo.core.store.Store.Tx tx = a.openTransaction();
            try {
                rolledBackId = a.nextId("res.partner");
                a.put("res.partner", rolledBackId, java.util.Map.of("name", "Aborted"));
                throw new IllegalStateException("abort");
            } catch (IllegalStateException ignored) {
                tx.close();
            }
            eq(a.get("res.partner", rolledBackId), null);
            int perStore = 20;
            java.util.concurrent.Callable<List<Integer>> allocate = () -> {
                List<Integer> ids = new java.util.ArrayList<>();
                for (int i = 0; i < perStore; i++) ids.add(a.nextId("res.partner"));
                return ids;
            };
            java.util.concurrent.ExecutorService exec = java.util.concurrent.Executors.newFixedThreadPool(2);
            List<Integer> all = new java.util.ArrayList<>();
            try {
                java.util.concurrent.Future<List<Integer>> fa = exec.submit(allocate);
                java.util.concurrent.Future<List<Integer>> fb = exec.submit(() -> {
                    List<Integer> ids = new java.util.ArrayList<>();
                    for (int i = 0; i < perStore; i++) ids.add(b.nextId("res.partner"));
                    return ids;
                });
                all.addAll(fa.get());
                all.addAll(fb.get());
            } finally {
                exec.shutdownNow();
            }
            eq(all.size(), perStore * 2);
            eq(new java.util.HashSet<>(all).size(), perStore * 2);
            java.util.Collections.sort(all);
            for (int i = 0; i < all.size(); i++)
                eq(all.get(i), rolledBackId + 1 + i);
        }
    }

    @Test("Given a JdbcStore row with a tracked revision; when two writers upsert the same row from "
            + "the same expected revision and a third tries to create an existing id; then only the first "
            + "writer succeeds and the stale writers receive a revision conflict")
    public void ormJdbcRevisionConflict() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-rev-conflict");
        jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            isTrue(a.optimisticWrites());
            eq(a.revision("res.partner", 7), 0L);
            eq(a.putIfRevision("res.partner", 7, 0, java.util.Map.of("name", "Initial")), 1L);
            eq(a.revision("res.partner", 7), 1L);
            eq(a.putIfRevision("res.partner", 7, 0, java.util.Map.of("name", "Duplicate")), -1L);

            long expected = b.revision("res.partner", 7);
            eq(expected, 1L);
            eq(a.putIfRevision("res.partner", 7, expected, java.util.Map.of("name", "Writer-A")), 2L);
            eq(b.putIfRevision("res.partner", 7, expected, java.util.Map.of("name", "Writer-B")), -1L);
            eq(b.get("res.partner", 7).get("name"), "Writer-A");
            eq(b.revision("res.partner", 7), 2L);
        }
    }

    @Test("Given two JdbcStore instances over separate connection pools on one database; "
            + "when a long-running transaction reads a row before another store commits a write to it; "
            + "then the stale transaction's write fails with a revision conflict and the committed value survives")
    public void ormLongRunningTransactionSnapshotConflict() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-snapshot");
        jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            isTrue(a.transactionSnapshots());
            eq(a.putIfRevision("res.partner", 7, 0, Map.of("name", "Initial")), 1L);
            jodoo.core.meta.Registry reg = new jodoo.core.meta.RegistryManager(
                    Fixtures.baseModels()).current();
            jodoo.core.orm.Env ea = new jodoo.core.orm.Env(reg, a);
            jodoo.core.orm.Env eb = new jodoo.core.orm.Env(reg, b);
            ea.beginTransaction();
            eq(ea.read("res.partner", 7, "name"), "Initial");
            eb.write("res.partner", List.of(7), Map.of("name", "Other"));
            eq(b.get("res.partner", 7).get("name"), "Other");
            Throwable err = throwsOf(IllegalStateException.class,
                    () -> ea.write("res.partner", List.of(7), Map.of("name", "Stale")));
            isTrue(err.getMessage().contains("concurrent write conflict"));
            ea.rollbackTransaction();
            eq(a.get("res.partner", 7).get("name"), "Other");
            eq(a.revision("res.partner", 7), 2L);
        }
    }

    @Test("Given two JdbcStore instances over separate connection pools on one database; "
            + "when one transaction locks a row with FOR UPDATE NOWAIT and another transaction tries to lock it; "
            + "then the second lock fails fast until the first transaction commits or rolls back")
    public void ormLockRowsForUpdate() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-lock-rows");
        jodoo.core.runtime.FakeJdbc.Database db = jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            eq(a.putIfRevision("res.partner", 7, 0, Map.of("name", "Initial")), 1L);
            jodoo.core.meta.Registry reg = new jodoo.core.meta.RegistryManager(
                    Fixtures.baseModels()).current();
            jodoo.core.orm.Env ea = new jodoo.core.orm.Env(reg, a);
            jodoo.core.orm.Env eb = new jodoo.core.orm.Env(reg, b);
            ea.beginTransaction();
            ea.lockRows("res.partner", List.of(7), true);
            isTrue(db.calls().stream().anyMatch(c -> c.sql().contains("FOR UPDATE NOWAIT")));
            Throwable err = throwsOf(IllegalStateException.class,
                    () -> eb.lockRows("res.partner", List.of(7), true));
            isTrue(err.getMessage().contains("lockIds res.partner"));
            ea.commitTransaction();
            eb.lockRows("res.partner", List.of(7), true);
            eb.write("res.partner", List.of(7), Map.of("name", "AfterCommit"));
            eb.commitTransaction();
            eq(b.get("res.partner", 7).get("name"), "AfterCommit");

            ea.beginTransaction();
            ea.lockRows("res.partner", List.of(7), true);
            Throwable err2 = throwsOf(IllegalStateException.class,
                    () -> eb.lockRows("res.partner", List.of(7), true));
            isTrue(err2.getMessage().contains("lockIds res.partner"));
            ea.rollbackTransaction();
            eb.lockRows("res.partner", List.of(7), true);
            eb.commitTransaction();
            eq(db.rollbacks(), 1);
        }
    }

    @Test("Given two JdbcStore instances over separate connection pools on one database; "
            + "when a second transaction waits for a row locked by the first transaction; "
            + "then the wait resumes after commit and observes the committed revision")
    public void ormBlockingForUpdateWaitsForCommit() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-lock-wait");
        jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            eq(a.putIfRevision("res.partner", 7, 0, Map.of("name", "Initial")), 1L);
            jodoo.core.meta.Registry reg = new jodoo.core.meta.RegistryManager(
                    Fixtures.baseModels()).current();
            jodoo.core.orm.Env ea = new jodoo.core.orm.Env(reg, a);
            jodoo.core.orm.Env eb = new jodoo.core.orm.Env(reg, b);
            ea.beginTransaction();
            ea.lockRows("res.partner", List.of(7));
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.ExecutorService exec =
                    java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                java.util.concurrent.Future<Object> waiting = exec.submit(() -> {
                    started.countDown();
                    eb.lockRows("res.partner", List.of(7));
                    return eb.read("res.partner", 7, "name");
                });
                started.await();
                Thread.sleep(80);
                isTrue(!waiting.isDone());
                ea.write("res.partner", List.of(7), Map.of("name", "Committed"));
                ea.commitTransaction();
                eq(waiting.get(5, java.util.concurrent.TimeUnit.SECONDS), "Committed");
                eb.commitTransaction();
            } finally {
                exec.shutdownNow();
            }
        }
    }

    @Test("Given a base runtime with a res.partner model; when an inner transaction commits and the outer transaction rolls back, then both commit; then no row survives the outer rollback and both rows survive the full commit")
    public void ormNestedTransactionDepth() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        env.beginTransaction();
        int outer = Fixtures.partner(env, "Outer");
        env.beginTransaction();
        int inner = Fixtures.partner(env, "Inner");
        env.commitTransaction();
        eq(env.read("res.partner", outer, "name"), "Outer");
        env.rollbackTransaction();
        isNull(r.store().get("res.partner", outer));
        isNull(r.store().get("res.partner", inner));
        eq(r.store().ids("res.partner").size(), 0);

        env.beginTransaction();
        int first = Fixtures.partner(env, "First");
        env.beginTransaction();
        int second = Fixtures.partner(env, "Second");
        env.commitTransaction();
        env.commitTransaction();
        eq(r.store().ids("res.partner").size(), 2);
        eq(env.read("res.partner", first, "name"), "First");
        eq(env.read("res.partner", second, "name"), "Second");
    }

    @Test("Given a base runtime with a res.partner model; when one view opens a transaction and another view commits or rolls it back; then writes made through any view follow the shared undo-log boundary")
    public void ormEnvViewsShareTransactionState() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        jodoo.core.orm.Env sudo = env.sudo();
        jodoo.core.orm.Env user = env.withUser(7).withContext(Map.of("active_test", false));
        eq(sudo.context(), env.context());
        sudo.beginTransaction();
        int viaSudo = Fixtures.partner(sudo, "ViaSudo");
        int viaUser = Fixtures.partner(user, "ViaUser");
        user.rollbackTransaction();
        isNull(r.store().get("res.partner", viaSudo));
        isNull(r.store().get("res.partner", viaUser));
        eq(r.store().ids("res.partner").size(), 0);

        sudo.beginTransaction();
        int committed = Fixtures.partner(env, "Committed");
        env.commitTransaction();
        eq(env.read("res.partner", committed, "name"), "Committed");
        eq(r.store().ids("res.partner").size(), 1);
    }

    @Test("Given a base runtime with a sale order line constraint; when a write violates the constraint inside an open transaction and the caller commits; then the constraint write is undone but earlier writes in the same transaction survive")
    public void ormConstraintFailureKeepsOuterTransaction() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        int pid = Fixtures.partner(env, "P1");
        int oid = Fixtures.order(env, "SO1", pid);
        int lid = env.create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        env.beginTransaction();
        int extra = Fixtures.partner(env, "Kept");
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> env.write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        isTrue(err.getMessage().contains("qty must be positive"), err.getMessage());
        env.commitTransaction();
        eq(env.read("res.partner", extra, "name"), "Kept");
        eq(env.read("sale.order.line", lid, "qty"), 2);
        numEq(env.read("sale.order.line", lid, "subtotal"), 20.0);
    }

    /** MemoryStore with an observable, idempotent Store.Tx handle, like JdbcTx. */
    private static final class CountingStore implements jodoo.core.store.Store {
        private final jodoo.core.store.MemoryStore rows = new jodoo.core.store.MemoryStore();
        int opened;
        int commits;
        int closes;
        boolean failCommit;
        boolean failClose;
        int getCalls;
        int getAllCalls;
        int getFieldCalls;

        void resetReads() { getCalls = 0; getAllCalls = 0; getFieldCalls = 0; }

        @Override public Map<String, Object> get(String model, int id) {
            getCalls++;
            return rows.get(model, id);
        }
        @Override public void put(String model, int id, Map<String, Object> data) { rows.put(model, id, data); }
        @Override public int nextId(String model) { return rows.nextId(model); }
        @Override public List<Integer> ids(String model) { return rows.ids(model); }
        @Override public void delete(String model, int id) { rows.delete(model, id); }
        @Override public Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
            getAllCalls++;
            return rows.getAll(model, ids);
        }
        @Override public Map<Integer, Map<String, Object>> getAllOfModel(String model) {
            return rows.getAllOfModel(model);
        }
        @Override public boolean immutableRows() { return rows.immutableRows(); }
        @Override public Object getField(String model, int id, String field) {
            getFieldCalls++;
            return rows.getField(model, id, field);
        }
        @Override public void indexField(String model, String field) { rows.indexField(model, field); }
        @Override public java.util.Set<Integer> indexLookup(String model, String field, Object value) {
            return rows.indexLookup(model, field, value);
        }
        @Override public long nextSequence(String name, int increment) {
            return rows.nextSequence(name, increment);
        }

        @Override public jodoo.core.store.Store.Tx openTransaction() {
            opened++;
            return new jodoo.core.store.Store.Tx() {
                private boolean closed;
                @Override public void commit() throws Exception {
                    try {
                        commits++;
                        if (failCommit) throw new java.io.IOException("commit failed");
                    } finally { close(); }
                }
                @Override public void close() throws Exception {
                    if (closed) return;
                    closed = true;
                    closes++;
                    if (failClose) throw new java.io.IOException("close failed");
                }
            };
        }

        private jodoo.core.orm.Env env() {
            return new jodoo.core.orm.Env(
                    new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current(), this);
        }
    }

    @Test("Given a counting Store.Tx backend and a base runtime; when nested creates, a failed inner write and the outer commit all run in one boundary; then the handle is opened once and committed once with the failed write undone")
    public void ormNestedOperationsShareOneStoreTx() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int pid = Fixtures.partner(env, "P1");
        int oid = Fixtures.order(env, "SO1", pid);
        int lid = env.create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        int a = Fixtures.partner(env, "A");
        eq(store.opened, opened + 1);
        throwsOf(IllegalArgumentException.class,
                () -> env.write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        eq(store.opened, opened + 1);
        eq(store.commits, commits);
        eq(store.closes, closes);
        int b = Fixtures.partner(env, "B");
        env.commitTransaction();
        eq(store.opened, opened + 1);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 1);
        eq(env.read("sale.order.line", lid, "qty"), 2);
        eq(env.read("res.partner", a, "name"), "A");
        eq(env.read("res.partner", b, "name"), "B");
    }

    @Test("Given a counting Store.Tx backend and a base runtime; when nested creates run and the caller rolls the outer boundary back; then the handle is opened once, closed once and never committed")
    public void ormOuterRollbackClosesOneStoreTx() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        int a = Fixtures.partner(env, "A");
        env.beginTransaction();
        int b = Fixtures.partner(env, "B");
        env.commitTransaction();
        eq(store.commits, commits);
        eq(store.closes, closes);
        env.rollbackTransaction();
        eq(store.opened, opened + 1);
        eq(store.commits, commits);
        eq(store.closes, closes + 1);
        isNull(store.get("res.partner", a));
        isNull(store.get("res.partner", b));
        eq(store.ids("res.partner").size(), 0);
    }

    @Test("Given a counting Store.Tx backend whose first commit fails; when the commit fails and later transactions commit and roll back; then the error is wrapped, the handle is released and every later boundary opens exactly one handle")
    public void ormFailingStoreCommitLeavesNoResidualState() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        store.failCommit = true;
        env.beginTransaction();
        Fixtures.partner(env, "A");
        Throwable err = throwsOf(IllegalStateException.class, () -> env.commitTransaction());
        isTrue(err.getMessage().contains("commit store transaction"), err.getMessage());
        eq(store.opened, 1);
        eq(store.commits, 1);
        eq(store.closes, 1);
        store.failCommit = false;
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        int b = Fixtures.partner(env, "B");
        env.commitTransaction();
        eq(store.opened, opened + 1);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 1);
        eq(env.read("res.partner", b, "name"), "B");
        env.beginTransaction();
        int c = Fixtures.partner(env, "C");
        env.rollbackTransaction();
        eq(store.opened, opened + 2);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 2);
        isNull(store.get("res.partner", c));
    }

    @Test("Given two environments sharing one memory store; when both write concurrently and one commits while the other rolls back; then only the committed row survives and no undo log is shared")
    public void ormInterleavedTransactionsKeepSeparateUndoLogs() throws Exception {
        jodoo.core.store.MemoryStore store = new jodoo.core.store.MemoryStore();
        jodoo.core.meta.Registry reg =
                new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current();
        jodoo.core.orm.Env a = new jodoo.core.orm.Env(reg, store);
        jodoo.core.orm.Env b = new jodoo.core.orm.Env(reg, store);
        java.util.concurrent.CyclicBarrier ready = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.atomic.AtomicInteger committed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger aborted = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.ExecutorService exec =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Future<?> first = exec.submit(() -> {
                a.beginTransaction();
                committed.set(Fixtures.partner(a, "Committed"));
                ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
                a.commitTransaction();
                return null;
            });
            java.util.concurrent.Future<?> second = exec.submit(() -> {
                b.beginTransaction();
                aborted.set(Fixtures.partner(b, "Aborted"));
                ready.await(5, java.util.concurrent.TimeUnit.SECONDS);
                b.rollbackTransaction();
                return null;
            });
            first.get(5, java.util.concurrent.TimeUnit.SECONDS);
            second.get(5, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            exec.shutdownNow();
        }
        eq(store.ids("res.partner"), List.of(committed.get()));
        isFalse(committed.get() == aborted.get());
        eq(a.read("res.partner", committed.get(), "name"), "Committed");
        isNull(store.get("res.partner", aborted.get()));
    }

    @Test("Given a JdbcStore row and an explicit transaction that pins it with FOR UPDATE; when that transaction rolls back and a fresh transaction locks and writes the same row; then the lock is acquired twice and the committed value is visible with no borrowed connection left")
    public void ormRollbackReleasesPinnedRowsAndLocks() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-lock-release");
        jodoo.core.runtime.FakeJdbc.Database db = jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool pool = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build())) {
            jodoo.core.store.JdbcStore store = new jodoo.core.store.JdbcStore(pool);
            eq(store.putIfRevision("res.partner", 7, 0, Map.of("name", "Initial")), 1L);
            jodoo.core.orm.Env env = new jodoo.core.orm.Env(
                    new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current(), store);
            env.beginTransaction();
            env.lockRows("res.partner", List.of(7));
            eq(env.read("res.partner", 7, "name"), "Initial");
            env.rollbackTransaction();
            env.beginTransaction();
            env.lockRows("res.partner", List.of(7));
            env.write("res.partner", List.of(7), Map.of("name", "After"));
            env.commitTransaction();
            eq(store.get("res.partner", 7).get("name"), "After");
            eq(pool.getStats().active, 0);
            long locks = db.calls().stream().filter(c -> c.sql().contains("FOR UPDATE")).count();
            eq(locks, 2L);
        }
    }

    @Test("Given two environments on separate JdbcStore pools and a long-running explicit transaction; when an external write invalidates the pinned revision and the stale write fails; then the earlier write in the same transaction is also undone and the external value survives")
    public void ormRevisionConflictRollsBackWholeExplicitTransaction() throws Exception {
        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-conflict-boundary");
        jodoo.core.runtime.FakeJdbc.db(url);
        try (jodoo.core.store.ConnectionPool poolA = new jodoo.core.store.ConnectionPool(url, "", "",
                jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                        .evictionPeriodMs(0).build());
             jodoo.core.store.ConnectionPool poolB = new jodoo.core.store.ConnectionPool(url, "", "",
                     jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                             .evictionPeriodMs(0).build())) {
            jodoo.core.store.Store a = new jodoo.core.store.JdbcStore(poolA);
            jodoo.core.store.Store b = new jodoo.core.store.JdbcStore(poolB);
            eq(a.putIfRevision("res.partner", 7, 0, Map.of("name", "Initial")), 1L);
            jodoo.core.meta.Registry reg =
                    new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current();
            jodoo.core.orm.Env ea = new jodoo.core.orm.Env(reg, a);
            jodoo.core.orm.Env eb = new jodoo.core.orm.Env(reg, b);
            ea.beginTransaction();
            int earlier = Fixtures.partner(ea, "Earlier");
            eq(ea.read("res.partner", 7, "name"), "Initial");
            eb.write("res.partner", List.of(7), Map.of("name", "Other"));
            Throwable err = throwsOf(IllegalStateException.class,
                    () -> ea.write("res.partner", List.of(7), Map.of("name", "Stale")));
            isTrue(err.getMessage().contains("concurrent write conflict"), err.getMessage());
            ea.rollbackTransaction();
            isNull(a.get("res.partner", earlier));
            eq(a.get("res.partner", 7).get("name"), "Other");
            eq(a.revision("res.partner", 7), 2L);
            eq(poolA.getStats().active, 0);
            eq(poolB.getStats().active, 0);
        }
    }

    @Test("Given a counting Store.Tx backend and a base runtime; when twelve rounds of multi-model writes alternate between commit and rollback; then each round opens exactly one handle and only committed rounds survive")
    public void ormRepeatedMixedBoundariesLeaveNoResidualState() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        for (int round = 1; round <= 12; round++) {
            int partners = store.ids("res.partner").size();
            int opened = store.opened, commits = store.commits, closes = store.closes;
            env.beginTransaction();
            int partner = Fixtures.partner(env, "P" + round);
            int order = Fixtures.order(env, "SO" + round, partner);
            env.beginTransaction();
            int line = env.create("sale.order.line",
                    Map.of("order_id", order, "qty", 2, "price", 10.0));
            env.commitTransaction();
            boolean keep = round % 2 == 0;
            if (keep) env.commitTransaction();
            else env.rollbackTransaction();
            eq(store.opened, opened + 1);
            eq(store.commits, commits + (keep ? 1 : 0));
            eq(store.closes, closes + 1);
            if (keep) {
                eq(env.read("res.partner", partner, "name"), "P" + round);
                eq(env.read("sale.order.line", line, "qty"), 2);
                eq(store.ids("res.partner").size(), partners + 1);
            } else {
                isNull(store.get("res.partner", partner));
                isNull(store.get("sale.order.line", line));
                eq(store.ids("res.partner").size(), partners);
            }
        }
        eq(store.opened, 12);
        eq(store.commits, 6);
        eq(store.closes, 12);
    }

    @Test("Given a counting Store.Tx backend and a base runtime; when one nested inTransaction aborts and a rolled-back row was written three times; then outer layers survive, the aborted layer vanishes and the original value is restored")
    public void ormDeepSavepointMarksAndReverseUndoReplay() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int original = Fixtures.partner(env, "Original");
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        int l1 = Fixtures.partner(env, "L1");
        env.beginTransaction();
        int l2 = Fixtures.partner(env, "L2");
        throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
            Fixtures.partner(env, "Aborted");
            throw new IllegalStateException("inner abort");
        }));
        eq(env.read("res.partner", l1, "name"), "L1");
        eq(env.read("res.partner", l2, "name"), "L2");
        eq(store.opened, opened + 1);
        eq(store.commits, commits);
        eq(store.closes, closes);
        env.commitTransaction();
        env.commitTransaction();
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 1);
        eq(store.ids("res.partner").size(), 3);

        env.beginTransaction();
        env.write("res.partner", List.of(original), Map.of("name", "First"));
        env.write("res.partner", List.of(original), Map.of("name", "Second"));
        env.write("res.partner", List.of(original), Map.of("name", "Third"));
        env.rollbackTransaction();
        eq(env.read("res.partner", original, "name"), "Original");
        eq(store.ids("res.partner").size(), 3);
    }

    @Test("Given a base runtime with a computed order total and a line constraint; when a valid write, a failing inner write and another valid write share one transaction; then totals follow the surviving writes and no stale computation is replayed")
    public void ormFailedInnerWriteDiscardsQueuedComputeWork() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        int pid = Fixtures.partner(env, "P1");
        int oid = Fixtures.order(env, "SO1", pid);
        int lid = env.create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        env.beginTransaction();
        env.write("sale.order.line", List.of(lid), Map.of("qty", 5));
        numEq(env.read("sale.order", oid, "amount_total"), 50.0);
        throwsOf(IllegalArgumentException.class,
                () -> env.write("sale.order.line", List.of(lid), Map.of("qty", 0)));
        eq(env.read("sale.order.line", lid, "qty"), 5);
        numEq(env.read("sale.order", oid, "amount_total"), 50.0);
        env.write("sale.order.line", List.of(lid), Map.of("qty", 3));
        env.commitTransaction();
        eq(env.read("sale.order.line", lid, "qty"), 3);
        numEq(env.read("sale.order.line", lid, "subtotal"), 30.0);
        numEq(env.read("sale.order", oid, "amount_total"), 30.0);
    }

    @Test("Given a counting Store.Tx backend whose close fails; when an explicit transaction rolls back after a write; then the close error is wrapped, the handle is released and every row is restored")
    public void ormFailingStoreRollbackStillReplaysUndo() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int baseline = store.ids("res.partner").size();
        store.failClose = true;
        env.beginTransaction();
        int a = Fixtures.partner(env, "A");
        int b = Fixtures.partner(env, "B");
        Throwable err = throwsOf(IllegalStateException.class, () -> env.rollbackTransaction());
        isTrue(err.getMessage().contains("rollback store transaction"), err.getMessage());
        eq(store.closes, 1);
        eq(store.ids("res.partner").size(), baseline);
        isNull(store.get("res.partner", a));
        isNull(store.get("res.partner", b));
        store.failClose = false;
        env.beginTransaction();
        int c = Fixtures.partner(env, "C");
        env.commitTransaction();
        eq(env.read("res.partner", c, "name"), "C");
        eq(store.opened, 2);
    }

    @Test("Given a counting Store.Tx backend and a base runtime; when an Error escapes inTransaction and a later transaction commits; then the failing boundary is aborted and the later boundary opens exactly one handle")
    public void ormErrorFromInTransactionDoesNotLeakBoundary() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int opened = store.opened, commits = store.commits, closes = store.closes;
        int[] leaked = new int[1];
        Throwable err = throwsOf(AssertionError.class, () -> env.inTransaction(() -> {
            leaked[0] = Fixtures.partner(env, "Leaked");
            throw new AssertionError("boom");
        }));
        eq(err.getMessage(), "boom");
        isNull(store.get("res.partner", leaked[0]));
        eq(store.opened, opened + 1);
        eq(store.closes, closes + 1);
        eq(store.commits, commits);
        env.beginTransaction();
        int kept = Fixtures.partner(env, "Kept");
        env.commitTransaction();
        eq(env.read("res.partner", kept, "name"), "Kept");
        eq(store.opened, opened + 2);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 2);
    }

    @Test("Given a base runtime with required partner fields; when a required-field create fails inside an open transaction and the caller commits; then no row from the failed create survives and earlier writes remain")
    public void ormCreateValidationFailureKeepsOuterTransaction() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        env.beginTransaction();
        int kept = Fixtures.partner(env, "Kept");
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> env.create("res.partner", Map.of()));
        isTrue(err.getMessage().contains("required"), err.getMessage());
        env.commitTransaction();
        eq(env.read("res.partner", kept, "name"), "Kept");
        eq(r.store().ids("res.partner"), List.of(kept));
    }

    @Test("Given a base runtime with a computed order total; when a line write recomputes the total and the explicit transaction rolls back; then both the line and the computed total are restored and the compute chain still works")
    public void ormRollbackUndoesRankOrderedComputeWrites() throws Exception {
        Fixtures.Runtime r = base();
        jodoo.core.orm.Env env = r.env();
        int pid = Fixtures.partner(env, "P1");
        int oid = Fixtures.order(env, "SO1", pid);
        int lid = env.create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        numEq(env.read("sale.order", oid, "amount_total"), 20.0);
        env.beginTransaction();
        env.write("sale.order.line", List.of(lid), Map.of("qty", 7));
        numEq(env.read("sale.order", oid, "amount_total"), 70.0);
        env.rollbackTransaction();
        eq(env.read("sale.order.line", lid, "qty"), 2);
        numEq(env.read("sale.order", oid, "amount_total"), 20.0);
        env.beginTransaction();
        env.write("sale.order.line", List.of(lid), Map.of("qty", 3));
        env.commitTransaction();
        numEq(env.read("sale.order", oid, "amount_total"), 30.0);
    }

    @Test("Given a counting Store.Tx backend with a computed order total; when a line write, an explicit flush and an outer rollback share one boundary; then the handle is opened once, never committed and the compute writes are undone")
    public void ormExplicitFlushOpensNoExtraStoreHandle() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        int pid = Fixtures.partner(env, "P1");
        int oid = Fixtures.order(env, "SO1", pid);
        int lid = env.create("sale.order.line",
                Map.of("order_id", oid, "qty", 2, "price", 10.0));
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        env.write("sale.order.line", List.of(lid), Map.of("qty", 7));
        env.flush();
        eq(store.opened, opened + 1);
        eq(store.commits, commits);
        eq(store.closes, closes);
        numEq(env.read("sale.order", oid, "amount_total"), 70.0);
        env.rollbackTransaction();
        eq(store.commits, commits);
        eq(store.closes, closes + 1);
        eq(env.read("sale.order.line", lid, "qty"), 2);
        numEq(env.read("sale.order", oid, "amount_total"), 20.0);
    }

    @Test("Given a counting Store.Tx backend and a newly added default field; when bootstrap runs and then runs again with a ledger; then the first bootstrap opens exactly one handle and the ledger skips the second")
    public void ormBootstrapSettlesOneStoreTransaction() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.meta.RegistryManager mgr =
                new jodoo.core.meta.RegistryManager(Fixtures.baseModels());
        jodoo.core.orm.Env seed = new jodoo.core.orm.Env(mgr.current(), store);
        int pid = Fixtures.partner(seed, "P1");
        mgr.addFields("res.partner", List.of(jodoo.core.meta.FieldDef
                .of("vip_level", jodoo.core.meta.FieldType.INTEGER).defaultValue(3).build()));
        int opened = store.opened, commits = store.commits, closes = store.closes;
        jodoo.core.meta.BootstrapLedger ledger = new jodoo.core.meta.BootstrapLedger();
        jodoo.core.orm.Env boot = jodoo.core.orm.Env.bootstrap(
                mgr.current(), store, jodoo.core.orm.Env.SUPERUSER_ID, null, ledger);
        eq(store.opened, opened + 1);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 1);
        eq(boot.read("res.partner", pid, "vip_level"), 3);
        jodoo.core.orm.Env.bootstrap(
                mgr.current(), store, jodoo.core.orm.Env.SUPERUSER_ID, null, ledger);
        eq(store.opened, opened + 1);
        eq(store.commits, commits + 1);
        eq(store.closes, closes + 1);
    }

    private static List<Integer> interleavedBoundaries(jodoo.core.store.Store store) throws Exception {
        jodoo.core.meta.Registry reg =
                new jodoo.core.meta.RegistryManager(Fixtures.baseModels()).current();
        jodoo.core.orm.Env env = new jodoo.core.orm.Env(reg, store);
        List<Integer> kept = new java.util.ArrayList<>();
        for (int round = 1; round <= 6; round++) {
            env.beginTransaction();
            List<Integer> batch = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++)
                batch.add(Fixtures.partner(env, "R" + round + "-" + i));
            throwsOf(IllegalArgumentException.class, () -> env.create("res.partner", Map.of()));
            if (round % 2 == 0) { env.commitTransaction(); kept.addAll(batch); }
            else env.rollbackTransaction();
        }
        return kept;
    }

    @Test("Given memory, counting and jdbc store backends and a base runtime; when six interleaved boundaries commit or roll back batches of partners; then only committed rows survive in id order and no handle or connection leaks")
    public void ormInterleavedBoundariesAcrossStoreBackends() throws Exception {
        jodoo.core.store.MemoryStore memory = new jodoo.core.store.MemoryStore();
        List<Integer> memoryKept = interleavedBoundaries(memory);
        eq(memory.ids("res.partner"), memoryKept);

        CountingStore counting = new CountingStore();
        List<Integer> countingKept = interleavedBoundaries(counting);
        eq(counting.ids("res.partner"), countingKept);
        eq(counting.opened, 6);
        eq(counting.commits, 3);
        eq(counting.closes, 6);

        String url = jodoo.core.runtime.FakeJdbc.url("bdd-tx-backends");
        jodoo.core.runtime.FakeJdbc.Database db = jodoo.core.runtime.FakeJdbc.db(url);
        List<Integer> jdbcKept;
        List<String> jdbcNames;
        try (jodoo.core.store.ConnectionPool pool =
                     new jodoo.core.store.ConnectionPool(url, "", "",
                             jodoo.core.store.PoolConfig.builder().minIdle(1).maxSize(3)
                                     .evictionPeriodMs(0).build())) {
            jodoo.core.store.JdbcStore jdbc = new jodoo.core.store.JdbcStore(pool);
            jdbcKept = interleavedBoundaries(jdbc);
            eq(jdbc.ids("res.partner"), jdbcKept);
            eq(db.commits(), 3);
            eq(db.rollbacks(), 3);
            eq(pool.getStats().active, 0);
            jdbcNames = namesOf(jdbc, jdbcKept);
        }
        eq(memoryKept.size(), 12);
        eq(countingKept.size(), 12);
        eq(jdbcKept.size(), 12);
        eq(namesOf(memory, memoryKept), namesOf(counting, countingKept));
        eq(namesOf(counting, countingKept), jdbcNames);
    }

    private static List<String> namesOf(jodoo.core.store.Store store, List<Integer> ids) {
        List<String> out = new java.util.ArrayList<>();
        for (int id : ids) out.add(String.valueOf(store.get("res.partner", id).get("name")));
        return out;
    }

    @Test("Given a counting Store.Tx backend with 24 partners; when 24 rows are rewritten in one explicit transaction that rolls back; then ids and values are restored in the original order with one handle closed")
    public void ormLargeIdSetRestoresInExactOrder() throws Exception {
        CountingStore store = new CountingStore();
        jodoo.core.orm.Env env = store.env();
        List<Integer> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 24; i++) ids.add(Fixtures.partner(env, "P" + i));
        int opened = store.opened, commits = store.commits, closes = store.closes;
        env.beginTransaction();
        for (int i = 0; i < ids.size(); i++)
            env.write("res.partner", List.of(ids.get(i)), Map.of("name", "X" + i));
        env.rollbackTransaction();
        eq(store.ids("res.partner"), ids);
        for (int i = 0; i < ids.size(); i++)
            eq(env.read("res.partner", ids.get(i), "name"), "P" + i);
        eq(store.opened, opened + 1);
        eq(store.commits, commits);
        eq(store.closes, closes + 1);
    }
}
