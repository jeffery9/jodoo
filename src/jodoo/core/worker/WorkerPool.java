package jodoo.core.worker;

import jodoo.core.config.WorkerConfig;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Runs multiple {@link Worker} instances in one JVM against a single shared
 * {@link JobQueue}. Each member has a distinct {@code ownerId} and its own poll
 * scheduler and thread pool, while claim, completion, backoff, singleton
 * deduplication and lease_epoch fencing are serialized by the shared queue.
 *
 * <p>Handlers registered on the pool are propagated to every member, so any
 * worker can execute any job kind; per-kind slot limits are enforced globally
 * by {@code JobQueue.claim} across all owners.</p>
 */
public final class WorkerPool implements WorkerControl {
    private final WorkerConfig config;
    private final JobQueue queue;
    private final List<Worker> workers;

    public WorkerPool(RegistryManager manager, Store store, WorkerConfig config) {
        this(manager, store, config, System::currentTimeMillis);
    }

    public WorkerPool(RegistryManager manager, Store store, WorkerConfig config, LongSupplier clock) {
        if (config == null || clock == null)
            throw new IllegalArgumentException("config and clock are required");
        this.config = config;
        this.queue = new JobQueue(manager, store, config);
        this.workers = new ArrayList<>();
        for (int i = 1; i <= config.instances(); i++) {
            WorkerConfig member = config.toBuilder()
                    .ownerId(config.ownerId() + "-" + i)
                    .build();
            workers.add(new Worker(manager, store, member, queue, clock));
        }
    }

    public WorkerConfig config() { return config; }
    public List<Worker> members() { return List.copyOf(workers); }
    @Override public JobQueue queue() { return queue; }
    public Worker.State state() {
        if (workers.stream().allMatch(w -> w.state() == Worker.State.STOPPED)) return Worker.State.STOPPED;
        if (workers.stream().anyMatch(w -> w.state() == Worker.State.DRAINING)) return Worker.State.DRAINING;
        if (workers.stream().allMatch(w -> w.state() == Worker.State.PAUSED)) return Worker.State.PAUSED;
        if (workers.stream().allMatch(w -> w.state() == Worker.State.RUNNING)) return Worker.State.RUNNING;
        return Worker.State.NEW;
    }
    public boolean paused() { return workers.stream().allMatch(Worker::paused); }

    @Override
    public WorkerControl register(String kind, JobHandler handler) {
        for (Worker w : workers) w.register(kind, handler);
        return this;
    }

    @Override public void start() { for (Worker w : workers) w.start(); }
    @Override public void startPaused() { for (Worker w : workers) w.startPaused(); }
    @Override public void pause() { for (Worker w : workers) w.pause(); }
    @Override public void resume() { for (Worker w : workers) w.resume(); }
    @Override public void stop() { for (Worker w : workers) w.stop(); }
    @Override public void tick() { for (Worker w : workers) w.tick(); }

    @Override
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", state());
        out.put("paused", paused());
        out.put("instances", workers.size());
        int active = 0;
        List<String> owners = new ArrayList<>();
        List<Map<String, Object>> members = new ArrayList<>();
        String firstError = null;
        for (Worker w : workers) {
            active += (Integer) w.stats().get("activeWorkers");
            owners.add(w.config().ownerId());
            members.add(w.stats());
            Object err = w.stats().get("lastError");
            if (firstError == null && err != null) firstError = String.valueOf(err);
        }
        out.put("activeWorkers", active);
        out.put("maxWorkers", workers.size() * config.maxWorkers());
        out.put("ownerIds", owners);
        out.put("workers", members);
        out.put("lastError", firstError);
        out.put("queue", queue.stats(queue.env()));
        return out;
    }
}
