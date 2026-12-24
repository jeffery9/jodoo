package jodoo.core.runtime;

import jodoo.core.runtime.Json;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.meta.DeclarativeModelDefCodec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates {@link Registry} generation changes across worker nodes that share
 * one {@link Store}. Each node owns a local {@link RegistryManager}; local publishes
 * append a declarative snapshot to {@link RegistryJournal} and emit a wakeup hint on
 * a {@link RegistrySignal} (PostgreSQL {@code LISTEN/NOTIFY} or poll-only). Followers
 * apply newer journal snapshots with {@link RegistryManager#applySynced} without
 * firing their own local listeners (so replication never loops).
 *
 * <p>Generation pinning is preserved: in-flight {@code Env} instances keep their old
 * {@code Registry} while {@code AtomicReference<Registry>} publishes the new one.
 * Java method layers are not replicated; every node must supply identical
 * {@code baseDefs} in its own JVM.</p>
 */
public final class RegistrySync implements AutoCloseable {
    private final RegistryManager manager;
    private final RegistryJournal journal;
    private final RegistrySyncConfig config;
    private final RegistrySignal signal;
    private final AtomicLong applied = new AtomicLong();
    private final AtomicLong published = new AtomicLong();
    private final AtomicLong conflicts = new AtomicLong();
    private final AtomicLong signalsPublished = new AtomicLong();
    private final AtomicLong signalsReceived = new AtomicLong();
    private final AtomicBoolean wakeupPending = new AtomicBoolean();
    private volatile String lastError;
    private volatile String lastSignalError;
    private ScheduledExecutorService scheduler;
    private boolean started;
    /** Global journal generation that this node's declarative defs were derived from. */
    private long trackedHead;

    public RegistrySync(RegistryManager manager, Store store, RegistrySyncConfig config) {
        this(manager, store, config, config == null ? null
                : new PollRegistrySignal(config.notifyChannel()));
    }

    /** Explicit signal bus; pass {@link PollRegistrySignal} for polling-only deployments. */
    public RegistrySync(RegistryManager manager, Store store, RegistrySyncConfig config,
                        RegistrySignal signal) {
        if (manager == null || store == null || config == null || signal == null)
            throw new IllegalArgumentException("manager, store, config and signal are required");
        this.manager = manager;
        this.journal = new RegistryJournal(store);
        this.config = config;
        this.signal = signal;
        manager.onGeneration(this::onLocalGeneration);
    }

    public RegistrySync(RegistryManager manager, Store store, String nodeId, int pollIntervalMillis) {
        this(manager, store, RegistrySyncConfig.builder()
                .enabled(true).nodeId(nodeId).pollIntervalMillis(pollIntervalMillis).build());
    }

    public String nodeId() { return config.nodeId(); }
    public RegistryJournal journal() { return journal; }
    public RegistrySyncConfig config() { return config; }
    public RegistrySignal signal() { return signal; }

    /** Applies every newer journal generation; returns the number of generations applied. */
    public synchronized int sync() {
        if (!config.enabled()) return 0;
        long head = journal.head();
        if (head <= trackedHead) return 0;
        int count = 0;
        try {
            for (RegistryJournal.Entry entry : journal.entriesAfter(trackedHead)) {
                if (entry.generation() > head) break;
                if (entry.generation() > manager.generation()) {
                    manager.applySynced(entry.generation(), entry.defs());
                    count++;
                    applied.incrementAndGet();
                }
                trackedHead = entry.generation();
            }
            lastError = null;
        } catch (RuntimeException e) {
            lastError = String.valueOf(e.getMessage());
        }
        return count;
    }

    /** Catches up to the journal head (when configured), then polls and listens for signals. */
    public synchronized void start() {
        if (!config.enabled() || started) return;
        if (config.syncOnStart()) sync();
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "jodoo-registry-sync");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(this::sync, config.pollIntervalMillis(),
                config.pollIntervalMillis(), TimeUnit.MILLISECONDS);
        try {
            signal.listen(this::onSignal);
        } catch (RuntimeException e) {
            scheduler.shutdownNow();
            scheduler = null;
            lastSignalError = String.valueOf(e.getMessage());
            throw e;
        }
        started = true;
    }

    /** Stops polling and the wakeup listener; local publishes still reach the journal if enabled. */
    public synchronized void stop() {
        signal.close();
        wakeupPending.set(false);
        if (scheduler != null) scheduler.shutdownNow();
        scheduler = null;
        started = false;
    }

    @Override public void close() { stop(); }

    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodeId", config.nodeId());
        out.put("enabled", config.enabled());
        out.put("state", started ? "RUNNING" : "STOPPED");
        out.put("pollIntervalMillis", config.pollIntervalMillis());
        out.put("notifyMode", config.notifyMode().key());
        out.put("signal", signal.stats());
        out.put("generation", manager.generation());
        out.put("head", journal.head());
        out.put("applied", applied.get());
        out.put("published", published.get());
        out.put("conflicts", conflicts.get());
        out.put("signalsPublished", signalsPublished.get());
        out.put("signalsReceived", signalsReceived.get());
        out.put("lastError", lastError);
        out.put("lastSignalError", lastSignalError);
        return out;
    }

    /** Handles {@code registry_sync_status} / {@code registry_sync_now}; null for other actions. */
    public Map<String, Object> handle(String action, Map<String, Object> req) {
        if (action == null) return null;
        return switch (action) {
            case "registry_sync_status" -> stats();
            case "registry_sync_now" -> {
                int count = sync();
                Map<String, Object> out = stats();
                out.put("appliedNow", count);
                yield out;
            }
            default -> null;
        };
    }

    /** Called by RegistryManager after a local generation publication. */
    private void onLocalGeneration(Registry next) {
        if (!config.enabled()) return;
        try {
            long head = journal.head();
            List<ModelDef> local = manager.declarativeDefs();
            List<ModelDef> merged = local;
            if (head > trackedHead) {
                conflicts.incrementAndGet();
                List<ModelDef> remote = remoteSnapshot(head);
                merged = mergeUnique(remote, local);
            }
            long gen = journal.publish(nodeId(), merged, manager.generation());
            manager.applySynced(gen, merged);
            trackedHead = gen;
            published.incrementAndGet();
            lastError = null;
            try {
                signal.publish(gen, nodeId());
                signalsPublished.incrementAndGet();
                lastSignalError = null;
            } catch (RuntimeException e) {
                // Durable journal commit succeeded; the poll loop remains the safety net.
                lastSignalError = String.valueOf(e.getMessage());
            }
        } catch (RuntimeException e) {
            lastError = String.valueOf(e.getMessage());
        }
    }

    /** Coalesced follower wakeup: the signal is only a hint, the journal is authoritative. */
    private void onSignal(RegistrySignal.Notification notification) {
        signalsReceived.incrementAndGet();
        ScheduledExecutorService exec = scheduler;
        if (exec == null) return;
        if (wakeupPending.compareAndSet(false, true)) {
            try {
                exec.execute(() -> {
                    try { sync(); }
                    finally { wakeupPending.set(false); }
                });
            } catch (RuntimeException e) {
                wakeupPending.set(false);
                lastSignalError = String.valueOf(e.getMessage());
            }
        }
    }

    /** Latest declarative snapshot committed to the journal up to {@code head}. */
    private List<ModelDef> remoteSnapshot(long head) {
        List<ModelDef> snapshot = List.of();
        for (RegistryJournal.Entry e : journal.entriesAfter(trackedHead)) {
            if (e.generation() > head) break;
            snapshot = e.defs();
        }
        return snapshot;
    }

    /** Merges declarative snapshots in order, removing byte-identical duplicates. */
    private static List<ModelDef> mergeUnique(List<ModelDef> remote, List<ModelDef> local) {
        LinkedHashMap<String, ModelDef> unique = new LinkedHashMap<>();
        for (ModelDef def : remote)
            unique.putIfAbsent(Json.stringify(DeclarativeModelDefCodec.encode(def)), def);
        for (ModelDef def : local)
            unique.putIfAbsent(Json.stringify(DeclarativeModelDefCodec.encode(def)), def);
        return new ArrayList<>(unique.values());
    }
}
