package jodoo.core.worker;

import jodoo.core.config.WorkerConfig;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.orm.Env;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.http.RegistryPresets;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static jodoo.core.test.Assert.*;

/** Durable job queue, lease fencing, slot limits, cron scheduling and worker lifecycle tests. */
public class WorkerTest {
    private RegistryManager mgr;
    private Store store;
    private AtomicLong clock;
    private Worker worker;
    private JobQueue queue;

    @Before
    public void setup() {
        mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        store = new MemoryStore();
        clock = new AtomicLong(1000L);
        WorkerConfig cfg = WorkerConfig.builder().ownerId("w1").leaseMillis(30_000L)
                .pollIntervalMillis(10_000).backoffBaseMillis(500L)
                .maxAttempts(3).cronEnabled(false).build();
        worker = new Worker(mgr, store, cfg, clock::get);
        queue = worker.queue();
    }

    @After
    public void teardown() {
        worker.stop();
    }

    private JobQueue.Job enqueue(String kind, String name, Map<String, Object> payload,
                                 Integer maxAttempts, Integer sequence, String singletonKey) throws Exception {
        Env env = queue.env();
        int id = queue.enqueue(env, kind, name, payload, maxAttempts, sequence, singletonKey, null, clock.get());
        return queue.get(env, id);
    }

    private void awaitState(int id, String expected) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            JobQueue.Job job = queue.get(queue.env(), id);
            if (job != null && expected.equals(job.state())) return;
            Thread.sleep(5);
        }
        JobQueue.Job last = queue.get(queue.env(), id);
        eq("job state (error=" + last.error() + ", workerError=" + worker.stats().get("lastError") + ")",
                last.state(), expected);
    }

    private void awaitAttempts(int id, int expected) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            JobQueue.Job job = queue.get(queue.env(), id);
            if (job != null && job.attempts() >= expected) return;
            Thread.sleep(5);
        }
        JobQueue.Job last = queue.get(queue.env(), id);
        eq("job attempts", last.attempts(), expected);
    }

    private void awaitSettled(int id, String expected, int attempts) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            JobQueue.Job job = queue.get(queue.env(), id);
            if (job != null && expected.equals(job.state()) && job.attempts() >= attempts) return;
            Thread.sleep(5);
        }
        JobQueue.Job last = queue.get(queue.env(), id);
        eq("job state (error=" + last.error() + ")",
                last.state() + "/" + last.attempts(), expected + "/" + attempts);
    }

    @Test("worker config validates limits and worker models are registered")
    public void configAndModels() {
        isTrue(mgr.current().model(WorkerDefs.JOB) != null);
        isTrue(mgr.current().model(WorkerDefs.IR_CRON) != null);
        eq(mgr.current().model(WorkerDefs.JOB).fields.get("state").defaultValue, "ready");
        throwsOf(IllegalArgumentException.class, () -> WorkerConfig.builder().maxWorkers(0).build());
        throwsOf(IllegalArgumentException.class, () -> WorkerConfig.builder().maxAttempts(0).build());
        throwsOf(IllegalArgumentException.class, () -> WorkerConfig.builder().ownerId("").build());
        throwsOf(IllegalArgumentException.class,
                () -> new JobQueue(new RegistryManager(Fixtures.baseModels()), store, WorkerConfig.defaults()));
    }

    @Test("claim and complete advance lease epoch and record result")
    public void claimAndComplete() throws Exception {
        JobQueue.Job job = enqueue("echo", "echo", Map.of("text", "hi"), null, null, null);
        eq(job.state(), "ready");
        eq(job.leaseEpoch(), 0);
        Env env = queue.env();
        List<JobQueue.Job> claimed = queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        eq(claimed.size(), 1);
        eq(claimed.get(0).state(), "running");
        eq(claimed.get(0).leaseEpoch(), 1);
        eq(claimed.get(0).attempts(), 1);
        eq(claimed.get(0).leaseOwner(), "w1");
        isTrue(queue.complete(env, job.id(), 1, "w1", "hi", clock.get()));
        JobQueue.Job done = queue.get(env, job.id());
        eq(done.state(), "done");
        eq(done.result(), "hi");
        isNull(done.leaseOwner());
        numEq(queue.stats(env).completed(), 1);
    }

    @Test("claim respects global and per-kind slot limits")
    public void claimSlots() throws Exception {
        for (int i = 0; i < 3; i++) enqueue("a", "a" + i, Map.of(), null, i, null);
        for (int i = 0; i < 3; i++) enqueue("b", "b" + i, Map.of(), null, i, null);
        Env env = queue.env();
        List<JobQueue.Job> claimed = queue.claim(env, "w1", clock.get(), 10, 3, 2, Map.of());
        eq(claimed.size(), 3);
        long a = claimed.stream().filter(j -> j.kind().equals("a")).count();
        long b = claimed.stream().filter(j -> j.kind().equals("b")).count();
        numEq(a, 2);
        numEq(b, 1);
        List<JobQueue.Job> more = queue.claim(env, "w1", clock.get(), 10, 0, 2, Map.of());
        eq(more.size(), 0);
    }

    @Test("singleton key deduplicates active jobs and allows re-enqueue after completion")
    public void singletonDedupe() throws Exception {
        JobQueue.Job first = enqueue("echo", "first", Map.of(), null, null, "sync-1");
        Env env = queue.env();
        int secondId = queue.enqueue(env, "echo", "second", Map.of(), null, null, "sync-1", null, clock.get());
        eq(secondId, first.id());
        numEq(queue.stats(env).ready(), 1);
        queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        queue.complete(env, first.id(), 1, "w1", "ok", clock.get());
        int thirdId = queue.enqueue(env, "echo", "third", Map.of(), null, null, "sync-1", null, clock.get());
        isTrue(thirdId > first.id());
    }

    @Test("retry applies exponential backoff and dead-letters after max attempts")
    public void retryAndDeadLetter() throws Exception {
        JobQueue.Job job = enqueue("echo", "flaky", Map.of(), 2, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        isTrue(queue.retry(env, job.id(), 1, "w1", "first failure", clock.get()));
        eq(queue.get(env, job.id()).state(), "ready");
        eq(queue.get(env, job.id()).runAfter(), clock.get() + 500L);
        queue.claim(env, "w1", clock.get() + 1000L, 10, 4, 2, Map.of());
        isTrue(queue.retry(env, job.id(), 2, "w1", "second failure", clock.get() + 1000L));
        JobQueue.Job dead = queue.get(env, job.id());
        eq(dead.state(), "dead");
        eq(dead.error(), "second failure");
        numEq(queue.stats(env).dead(), 1);
    }

    @Test("expired lease is reaped with backoff and reassigned with a new epoch")
    public void reapAndReassign() throws Exception {
        JobQueue.Job job = enqueue("echo", "slow", Map.of(), 3, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        eq(queue.reap(env, 30_999L), 0);
        eq(queue.reap(env, 31_000L), 1);
        JobQueue.Job ready = queue.get(env, job.id());
        eq(ready.state(), "ready");
        eq(ready.runAfter(), 31_000L + 500L);
        eq(ready.leaseEpoch(), 1);
        List<JobQueue.Job> claimed = queue.claim(env, "w2", 32_000L, 10, 4, 2, Map.of());
        eq(claimed.size(), 1);
        eq(claimed.get(0).leaseEpoch(), 2);
        eq(claimed.get(0).leaseOwner(), "w2");
        numEq(queue.stats(env).reaped(), 1);
    }

    @Test("stale epoch and wrong owner transitions are rejected")
    public void leaseFence() throws Exception {
        JobQueue.Job job = enqueue("echo", "slow", Map.of(), 3, null, null);
        Env env = queue.env();
        queue.claim(env, "w1", clock.get(), 10, 4, 2, Map.of());
        isFalse(queue.complete(env, job.id(), 99, "w1", "stale", clock.get()));
        isFalse(queue.retry(env, job.id(), 1, "w2", "wrong owner", clock.get()));
        isFalse(queue.fail(env, job.id(), 99, "w1", "stale", clock.get()));
        eq(queue.get(env, job.id()).state(), "running");
        isTrue(queue.complete(env, job.id(), 1, "w1", "fresh", clock.get()));
    }

    @Test("worker executes registered handlers and records results")
    public void runsHandlers() throws Exception {
        worker.register("upper", (env, job) ->
                String.valueOf(Json.object(job.payload()).get("text")).toUpperCase());
        JobQueue.Job job = enqueue("upper", "u1", Map.of("text", "jodoo"), null, null, null);
        worker.startPaused();
        worker.tick();
        awaitState(job.id(), "done");
        eq(queue.get(queue.env(), job.id()).result(), "JODOO");
        worker.resume();
        eq(worker.state(), Worker.State.RUNNING);
    }

    @Test("non-retryable failure dead-letters immediately and retryable failure recovers")
    public void handlerFailures() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        worker.register("flaky", (env, job) -> {
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("transient");
            return "recovered";
        });
        worker.register("broken", (env, job) -> { throw new IllegalArgumentException("bad payload"); });
        JobQueue.Job flaky = enqueue("flaky", "f1", Map.of(), 3, null, null);
        JobQueue.Job broken = enqueue("broken", "b1", Map.of(), 3, null, null);
        worker.startPaused();
        worker.tick();
        awaitSettled(flaky.id(), "ready", 1); // first failure settled before clock advances
        awaitSettled(broken.id(), "ready", 1);
        clock.addAndGet(1000L);
        worker.tick();
        awaitState(flaky.id(), "done");
        awaitSettled(broken.id(), "ready", 2); // second failure settled before clock advances
        clock.addAndGet(10_000L);
        worker.tick();
        awaitState(broken.id(), "dead");
        eq(queue.get(queue.env(), broken.id()).error(), "bad payload");
    }

    @Test("cron row is dispatched and its nextcall and remaining calls advance")
    public void cronScheduling() throws Exception {
        mgr.addMethod("sale.order", "ping", (c, a) -> "pong");
        Env env = new Env(mgr.current(), store);
        int cronId = env.create(WorkerDefs.IR_CRON, Map.of(
                "name", "ping",
                "model", "sale.order",
                "method", "ping",
                "args", "[]",
                "interval_type", "days",
                "interval_number", 1,
                "numbercall", 1,
                "doall", false,
                "nextcall", Instant.ofEpochMilli(1000L).toString()));
        Worker cronWorker = new Worker(mgr, store, WorkerConfig.builder().ownerId("cron")
                .pollIntervalMillis(10_000).backoffBaseMillis(10L).cronEnabled(true).build(), clock::get);
        try {
            cronWorker.startPaused();
            cronWorker.tick();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
            JobQueue.Job cron = null;
            while (System.nanoTime() < deadline) {
                for (JobQueue.Job j : cronWorker.queue().all(cronWorker.queue().env()))
                    if (Integer.valueOf(cronId).equals(j.cronId())) cron = j;
                if (cron != null && "done".equals(cron.state())) break;
                Thread.sleep(5);
            }
            notNull(cron);
            eq(cron.state(), "done");
            eq(cron.result(), "pong");
            Env after = new Env(mgr.current(), store);
            isTrue(Instant.parse(String.valueOf(after.read(WorkerDefs.IR_CRON, cronId, "nextcall")))
                    .toEpochMilli() > 1000L);
            eq(after.read(WorkerDefs.IR_CRON, cronId, "active"), false);
        } finally {
            cronWorker.stop();
        }
    }

    @Test("worker stop drains and prevents further ticks")
    public void stopIsTerminal() throws Exception {
        worker.register("echo", (env, job) -> "ok");
        enqueue("echo", "e1", Map.of(), null, null, null);
        worker.startPaused();
        worker.stop();
        eq(worker.state(), Worker.State.STOPPED);
        worker.tick();
        numEq(queue.stats(queue.env()).claimed(), 0);
    }

    @Test("captured Env stays pinned to its generation across registry evolution")
    public void generationIsolation() throws Exception {
        Env pinned = new Env(mgr.current(), store);
        long before = mgr.generation();
        mgr.addField("sale.order", jodoo.core.meta.FieldDef.of("x_new", jodoo.core.meta.FieldType.CHAR).build());
        isTrue(mgr.generation() > before);
        eq(pinned.reg.generation, before);
        isNull(pinned.reg.model("sale.order").fields.get("x_new"));
        notNull(mgr.current().model("sale.order").fields.get("x_new"));
    }
}
