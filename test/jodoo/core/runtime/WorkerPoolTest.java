package jodoo.core.runtime;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.http.WorkerSupervisor;
import jodoo.core.store.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.JobQueue;
import jodoo.core.worker.Worker;
import jodoo.core.config.WorkerConfig;
import jodoo.core.worker.WorkerPool;
import jodoo.core.http.RegistryPresets;

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static jodoo.core.test.Assert.*;

/** Multi-instance cron worker pool and HTTP/cron worker role supervisor tests. */
public class WorkerPoolTest {
    private static WorkerConfig poolConfig(int instances, int threads, AtomicLong clock) {
        return WorkerConfig.builder().ownerId("pool").instances(instances)
                .maxWorkers(threads).maxPerKind(instances * threads * 3)
                .pollIntervalMillis(10_000).leaseMillis(30_000L)
                .backoffBaseMillis(500L).maxAttempts(3).cronEnabled(false).build();
    }

    @Test("worker pool members share one queue and have distinct owner IDs")
    public void sharedQueueAndOwners() throws Exception {
        RegistryManager mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        WorkerPool pool = new WorkerPool(mgr, store, poolConfig(4, 2, new AtomicLong(1000L)));
        try {
            numEq(pool.stats().get("instances"), 4);
            numEq(pool.stats().get("maxWorkers"), 8);
            eq(pool.kind(), WorkerRole.CRON);
            JobQueue queue = pool.queue();
            for (Worker w : pool.members()) same(w.queue(), queue);
            List<?> owners = (List<?>) pool.stats().get("ownerIds");
            size(owners, 4);
            eq(new java.util.HashSet<>(owners).size(), 4);
        } finally {
            pool.stop();
        }
    }

    @Test("multiple cron worker instances execute queued jobs concurrently")
    public void parallelJobExecution() throws Exception {
        RegistryManager mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        AtomicLong clock = new AtomicLong(1000L);
        WorkerPool pool = new WorkerPool(mgr, store, poolConfig(3, 2, clock), clock::get);
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<java.util.Set<String>> owners = new AtomicReference<>(ConcurrentHashMap.newKeySet());
        try {
            pool.register("slow", (env, job) -> {
                String owner = job.leaseOwner();
                if (owner != null) owners.get().add(owner);
                entered.countDown();
                release.await(5, TimeUnit.SECONDS);
                return "ok";
            });
            pool.startPaused();
            JobQueue q = pool.queue();
            for (int i = 0; i < 9; i++)
                q.enqueue(q.env(), "slow", "s" + i, Map.of(), null, null, null, null, clock.get());
            pool.tick();
            isTrue(entered.await(5, TimeUnit.SECONDS));
            isTrue(owners.get().size() >= 2, "owners=" + owners.get());
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline && q.stats(q.env()).completed() < 9) {
                pool.tick();
                Thread.sleep(10);
            }
            numEq(q.stats(q.env()).completed(), 9);
        } finally {
            release.countDown();
            pool.stop();
        }
    }

    @Test("worker supervisor starts HTTP-only, cron-only and combined roles")
    public void supervisorRoleSelection() throws Exception {
        RegistryManager mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        Store store = new MemoryStore();
        RpcServer rpc = new RpcServer(mgr, store);

        Properties httpOnly = new Properties();
        httpOnly.setProperty("server.httpEnabled", "true");
        httpOnly.setProperty("worker.enabled", "false");
        WorkerSupervisor h = new WorkerSupervisor(JodooConfig.plain(httpOnly), mgr, store, rpc);
        try {
            h.start();
            isTrue(h.hasRole(WorkerRole.HTTP));
            isFalse(h.hasRole(WorkerRole.CRON));
            isNull(h.stats().get(WorkerRole.CRON));
            size(h.roles(), 1);
        } finally {
            h.stop();
        }

        Properties cronOnly = new Properties();
        cronOnly.setProperty("server.httpEnabled", "false");
        cronOnly.setProperty("worker.enabled", "true");
        cronOnly.setProperty("worker.instances", "2");
        WorkerSupervisor c = new WorkerSupervisor(JodooConfig.plain(cronOnly), mgr, store, rpc);
        try {
            c.start();
            isFalse(c.hasRole(WorkerRole.HTTP));
            isTrue(c.hasRole(WorkerRole.CRON));
            isNull(c.http());
            notNull(c.cron());
            eq(c.cron().kind(), WorkerRole.CRON);
        } finally {
            c.stop();
        }

        WorkerSupervisor both = new WorkerSupervisor(JodooConfig.defaults(), mgr, store, rpc);
        try {
            both.start();
            isTrue(both.hasRole(WorkerRole.HTTP));
            isTrue(both.hasRole(WorkerRole.CRON));
            size(both.roles(), 2);
            eq(both.stats().get("roles"), List.of(WorkerRole.HTTP, WorkerRole.CRON));
        } finally {
            both.stop();
        }
    }
}
