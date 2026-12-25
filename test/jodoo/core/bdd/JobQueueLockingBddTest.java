package jodoo.core.bdd;

import jodoo.core.config.WorkerConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.RegistryManager;
import jodoo.core.orm.Env;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.WorkerDefs;
import jodoo.core.runtime.FakeJdbc;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/job_queue_locking.feature. */
public class JobQueueLockingBddTest {

    private static RegistryManager manager() {
        return RegistryPresets.withWorkerModels(Fixtures.baseModels());
    }

    private static ConnectionPool pool(String name) {
        return new ConnectionPool("jdbc:jodoo-fake:" + name, "", "",
                jodoo.core.store.PoolConfig.defaults());
    }

    @Test("Given a PostgreSQL-compatible JDBC store with worker models; when I lock job rows inside an Env transaction; then the SQL uses FOR NO KEY UPDATE SKIP LOCKED with bound parameters and memory stores return null")
    public void lockRowsUsesSkipLocked() throws Exception {
        FakeJdbc.Database db = FakeJdbc.db("jdbc:jodoo-fake:" + "lock-rows");
        try (ConnectionPool p = pool("lock-rows")) {
            Store store = new JdbcStore(p);
            RegistryManager mgr = manager();
            JobQueue queue = new JobQueue(mgr, store, WorkerConfig.defaults());
            Env env = Env.bootstrap(mgr.current(), store);
            queue.enqueue(env, "demo", "job-1", Map.of(), 1000L);
            List<Map<String, Object>> locked = env.inTransaction(
                    () -> store.lockRows(WorkerDefs.JOB, 10));
            notNull(locked);
            eq(locked.size(), 1);
            isTrue(locked.get(0).containsKey("id") && locked.get(0).containsKey("data"));
            boolean skipLocked = db.calls().stream().anyMatch(c ->
                    c.sql().contains("FOR NO KEY UPDATE SKIP LOCKED")
                            && !c.params().isEmpty() && WorkerDefs.JOB.equals(c.params().get(0)));
            isTrue(skipLocked, "expected FOR NO KEY UPDATE SKIP LOCKED with bound model");
            isNull(new MemoryStore().lockRows(WorkerDefs.JOB, 10));
        }
    }

    @Test("Given two independent JdbcStores sharing one PostgreSQL-compatible database and three ready jobs; when each queue claims up to two jobs; then the claimed ids are disjoint and cover all three jobs")
    public void twoQueuesClaimDisjointJobs() throws Exception {
        FakeJdbc.db("jdbc:jodoo-fake:" + "shared-claim");
        try (ConnectionPool p1 = pool("shared-claim"); ConnectionPool p2 = pool("shared-claim")) {
            RegistryManager mgr = manager();
            Store s1 = new JdbcStore(p1);
            Store s2 = new JdbcStore(p2);
            JobQueue q1 = new JobQueue(mgr, s1, WorkerConfig.defaults());
            JobQueue q2 = new JobQueue(mgr, s2, WorkerConfig.defaults());
            Env e1 = Env.bootstrap(mgr.current(), s1);
            q1.enqueue(e1, "demo", "a", Map.of(), 1000L);
            q1.enqueue(e1, "demo", "b", Map.of(), 1000L);
            q1.enqueue(e1, "demo", "c", Map.of(), 1000L);
            List<JobQueue.Job> first = q1.claim(e1, "owner-1", 2000L, 2, 4, 4, Map.of());
            List<JobQueue.Job> second = q2.claim(
                    Env.bootstrap(mgr.current(), s2), "owner-2", 2000L, 2, 4, 4, Map.of());
            eq(first.size(), 2);
            eq(second.size(), 1);
            Set<Integer> ids = new HashSet<>();
            first.forEach(j -> ids.add(j.id()));
            second.forEach(j -> ids.add(j.id()));
            eq(ids.size(), 3);
            eq(q1.claim(e1, "owner-1", 2000L, 2, 4, 4, Map.of()).size(), 0);
        }
    }

    @Test("Given two independent queues over one JDBC database with one claimed job; when the second queue tries to complete the first queue's lease; then completion is rejected while the owner succeeds")
    public void leaseOwnershipEnforcedAcrossQueues() throws Exception {
        FakeJdbc.db("jdbc:jodoo-fake:" + "shared-lease");
        try (ConnectionPool p1 = pool("shared-lease"); ConnectionPool p2 = pool("shared-lease")) {
            RegistryManager mgr = manager();
            Store s1 = new JdbcStore(p1);
            Store s2 = new JdbcStore(p2);
            JobQueue q1 = new JobQueue(mgr, s1, WorkerConfig.defaults());
            JobQueue q2 = new JobQueue(mgr, s2, WorkerConfig.defaults());
            Env e1 = Env.bootstrap(mgr.current(), s1);
            q1.enqueue(e1, "demo", "a", Map.of(), 1000L);
            JobQueue.Job claimed = q1.claim(e1, "owner-1", 2000L, 1, 4, 4, Map.of()).get(0);
            isFalse(q2.complete(Env.bootstrap(mgr.current(), s2), claimed.id(),
                    claimed.leaseEpoch(), "owner-2", "stolen", 3000L));
            isTrue(q1.complete(e1, claimed.id(), claimed.leaseEpoch(),
                    "owner-1", "ok", 3000L));
        }
    }

    @Test("Given a memory-backed worker queue with three ready jobs; when I claim with a limit of two and per-kind capacity of one; then only jobs respecting the capacity bounds are claimed")
    public void memoryFallbackClaim() throws Exception {
        RegistryManager mgr = manager();
        Store store = new MemoryStore();
        JobQueue queue = new JobQueue(mgr, store, WorkerConfig.defaults());
        Env env = Env.bootstrap(mgr.current(), store);
        queue.enqueue(env, "demo", "a", Map.of(), 1000L);
        queue.enqueue(env, "demo", "b", Map.of(), 1000L);
        queue.enqueue(env, "other", "c", Map.of(), 1000L);
        List<JobQueue.Job> claimed = queue.claim(env, "owner", 2000L, 2, 4, 1, Map.of());
        eq(claimed.size(), 2);
        Set<String> kinds = new HashSet<>();
        claimed.forEach(j -> kinds.add(j.kind()));
        eq(kinds.size(), 2);
    }
}
