package jodoo.core.bdd;

import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/orm.feature. */
public class OrmBddTest {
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
}
