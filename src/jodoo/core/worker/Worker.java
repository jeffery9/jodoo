package jodoo.core.worker;

import jodoo.core.config.WorkerConfig;
import jodoo.core.runtime.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;
import jodoo.core.orm.Env;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Background worker: polls the durable {@link JobQueue}, enforces global and
 * per-kind slots, executes registered {@link JobHandler}s, and schedules
 * {@code ir.cron} definitions. All state transitions use {@link Env}.
 */
public final class Worker implements WorkerControl {
    public enum State { NEW, RUNNING, PAUSED, DRAINING, STOPPED }

    private final RegistryManager manager;
    private final Store store;
    private final WorkerConfig config;
    private final JobQueue queue;
    private final LongSupplier clock;
    private final Map<String, JobHandler> handlers = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> activeByKind = new ConcurrentHashMap<>();
    private final ScheduledThreadPoolExecutor scheduler;
    private final ExecutorService executor;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private final AtomicInteger activeWorkers = new AtomicInteger();
    private final Object tickLock = new Object();
    private volatile String lastError;

    public Worker(RegistryManager manager, Store store) {
        this(manager, store, WorkerConfig.defaults(), System::currentTimeMillis);
    }

    public Worker(RegistryManager manager, Store store, WorkerConfig config) {
        this(manager, store, config, System::currentTimeMillis);
    }

    /** Injectable clock allows deterministic lease, backoff and cron testing. */
    public Worker(RegistryManager manager, Store store, WorkerConfig config, LongSupplier clock) {
        this(manager, store, config, new JobQueue(manager, store, config), clock);
    }

    /** Shares an externally owned {@link JobQueue} across multiple worker instances. */
    public Worker(RegistryManager manager, Store store, WorkerConfig config,
                  JobQueue queue, LongSupplier clock) {
        if (clock == null || config == null || queue == null)
            throw new IllegalArgumentException("config, queue and clock are required");
        this.manager = manager;
        this.store = store;
        this.config = config;
        this.clock = clock;
        this.queue = queue;
        AtomicLong threadIndex = new AtomicLong();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "jodoo-worker-" + threadIndex.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        this.scheduler = new ScheduledThreadPoolExecutor(1, factory);
        this.executor = new ThreadPoolExecutor(config.maxWorkers(), config.maxWorkers(), 0L,
                TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(config.maxJobsPerPoll() * 4), factory);
        register(WorkerDefs.CRON_KIND, this::runCron);
    }

    public JobQueue queue() { return queue; }
    public WorkerConfig config() { return config; }
    public State state() { return state.get(); }
    public boolean paused() { return paused.get(); }

    public Worker register(String kind, JobHandler handler) {
        if (kind == null || kind.isBlank() || handler == null)
            throw new IllegalArgumentException("kind and handler are required");
        handlers.put(kind, handler);
        return this;
    }

    public synchronized void start() {
        if (state.get() != State.NEW) throw new IllegalStateException("worker already started: " + state.get());
        paused.set(false);
        state.set(State.RUNNING);
        scheduler.scheduleWithFixedDelay(this::tickIfRunning, 0,
                config.pollIntervalMillis(), TimeUnit.MILLISECONDS);
    }

    /** Enters the paused state without starting the scheduler (for manual polling). */
    public synchronized void startPaused() {
        if (state.get() != State.NEW) throw new IllegalStateException("worker already started: " + state.get());
        paused.set(true);
        state.set(State.PAUSED);
    }

    /** Stops automatic claiming; in-flight jobs continue to completion. */
    public void pause() {
        synchronized (tickLock) {
            if (state.compareAndSet(State.RUNNING, State.PAUSED)) paused.set(true);
        }
    }

    public void resume() {
        if (state.compareAndSet(State.PAUSED, State.RUNNING)) paused.set(false);
    }

    /** Stops claiming, waits for in-flight jobs up to drainTimeoutMillis, then shuts down. */
    public void stop() {
        State prev = state.getAndUpdate(s -> (s == State.RUNNING || s == State.PAUSED)
                ? State.DRAINING : s);
        if (prev != State.RUNNING && prev != State.PAUSED) {
            if (prev == State.NEW) state.set(State.STOPPED);
            return;
        }
        paused.set(true);
        scheduler.shutdownNow();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(config.drainTimeoutMillis(), TimeUnit.MILLISECONDS))
                executor.shutdownNow();
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        activeWorkers.set(0);
        activeByKind.clear();
        state.set(State.STOPPED);
    }

    private void tickIfRunning() {
        if (state.get() == State.RUNNING && !paused.get()) tick();
    }

    /** One poll cycle: reap expired leases, enqueue due cron jobs, claim and dispatch. */
    public void tick() {
        synchronized (tickLock) {
            tickInternal();
        }
    }

    private void tickInternal() {
        State s = state.get();
        if (s == State.NEW || s == State.DRAINING || s == State.STOPPED) return;
        long now = clock.getAsLong();
        try {
            Env env = queue.env();
            queue.reap(env, now);
            if (config.cronEnabled()) {
                for (JobQueue.Job cron : queue.dueCron(env, now)) {
                    env.inTransaction(() -> {
                        queue.enqueue(env, WorkerDefs.CRON_KIND, cron.name(),
                                Json.object(cron.payload()), null, null,
                                "cron:" + cron.id(), cron.id(), now);
                        queue.advanceCron(env, cron.id(), now);
                        return null;
                    });
                }
            }
            List<JobQueue.Job> claimed = queue.claim(env, config.ownerId(), now,
                    config.maxJobsPerPoll(), config.maxWorkers() - activeWorkers.get(),
                    config.maxPerKind(), activeSnapshot());
            for (JobQueue.Job job : claimed) {
                activeWorkers.incrementAndGet();
                activeByKind.computeIfAbsent(job.kind(), k -> new AtomicInteger()).incrementAndGet();
                try {
                    executor.execute(() -> runJob(job));
                } catch (RejectedExecutionException e) {
                    release(job.kind());
                    queue.retry(queue.env(), job.id(), job.leaseEpoch(), config.ownerId(),
                            "worker capacity reached", clock.getAsLong());
                }
            }
        } catch (Exception e) {
            // Scheduler stays alive; the next tick retries after lease expiry.
            lastError = String.valueOf(e);
        }
    }

    private void runJob(JobQueue.Job job) {
        try {
            JobHandler handler = handlers.get(job.kind());
            Env env = queue.env();
            if (handler == null) {
                queue.fail(env, job.id(), job.leaseEpoch(), config.ownerId(),
                        "unknown job kind: " + job.kind(), clock.getAsLong());
                return;
            }
            try {
                String result = handler.run(env, job);
                queue.complete(env, job.id(), job.leaseEpoch(), config.ownerId(),
                        result, clock.getAsLong());
            } catch (Exception e) {
                queue.retry(env, job.id(), job.leaseEpoch(), config.ownerId(),
                        String.valueOf(e.getMessage()), clock.getAsLong());
            }
        } catch (Exception e) {
            // If the state transition itself fails, the lease expires and reap() recovers the job.
        } finally {
            release(job.kind());
        }
    }

    private String runCron(Env env, JobQueue.Job job) throws Exception {
        Map<String, Object> payload = Json.object(job.payload());
        String model = String.valueOf(payload.get("model"));
        String method = String.valueOf(payload.get("method"));
        Object rawArgs = payload.get("args");
        List<?> args = rawArgs instanceof String s
                ? asList(Json.parse(s))
                : (rawArgs instanceof List<?> l ? l : List.of());
        Object[] invokeArgs = args.toArray();
        return String.valueOf(env.invoke(model, List.of(), method, invokeArgs));
    }

    private static List<?> asList(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }

    private Map<String, Integer> activeSnapshot() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, AtomicInteger> e : activeByKind.entrySet())
            if (e.getValue().get() > 0) out.put(e.getKey(), e.getValue().get());
        return out;
    }

    private void release(String kind) {
        activeWorkers.decrementAndGet();
        AtomicInteger counter = activeByKind.get(kind);
        if (counter != null && counter.decrementAndGet() <= 0) activeByKind.remove(kind, counter);
    }

    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state.get());
        out.put("paused", paused.get());
        out.put("activeWorkers", activeWorkers.get());
        out.put("maxWorkers", config.maxWorkers());
        out.put("handlers", List.copyOf(handlers.keySet()));
        out.put("lastError", lastError);
        out.put("queue", queue.stats(queue.env()));
        return out;
    }
}
