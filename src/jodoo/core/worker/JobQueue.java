package jodoo.core.worker;

import jodoo.core.config.WorkerConfig;
import jodoo.core.store.Json;
import jodoo.core.meta.RegistryManager;
import jodoo.core.store.Store;
import jodoo.core.orm.Env;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Durable job state machine backed by {@code jodoo.job} records through {@link Env}.
 * All transitions are lease-epoch guarded; synchronization is per-queue so that
 * claim, completion and reaping are atomic within one JVM.
 */
public final class JobQueue {
    public record Job(int id, String name, String kind, String state, int attempts, int maxAttempts,
                      int sequence, String leaseOwner, int leaseEpoch, long leaseUntil, long runAfter,
                      String singletonKey, String payload, String result, String error, int cronId) {}

    public record Stats(long ready, long running, long done, long dead, long claimed,
                        long completed, long retried, long reaped, long deadLettered) {}

    private final RegistryManager manager;
    private final Store store;
    private final WorkerConfig config;
    private final AtomicLong claimed = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong retried = new AtomicLong();
    private final AtomicLong reaped = new AtomicLong();
    private final AtomicLong deadLettered = new AtomicLong();

    public JobQueue(RegistryManager manager, Store store, WorkerConfig config) {
        if (manager == null || store == null || config == null)
            throw new IllegalArgumentException("manager, store and config are required");
        if (manager.current().model(WorkerDefs.JOB) == null
                || manager.current().model(WorkerDefs.IR_CRON) == null)
            throw new IllegalArgumentException("worker models are not registered; use RegistryPresets.withWorkerModels");
        this.manager = manager;
        this.store = store;
        this.config = config;
    }

    public Env env() { return new Env(manager.current(), store); }

    /** Enqueues a job; an existing active job with the same singleton key is returned unchanged. */
    public synchronized int enqueue(Env env, String kind, String name, Map<String, Object> payload,
                                    Integer maxAttempts, Integer sequence, String singletonKey,
                                    Integer cronId, long now) throws Exception {
        if (kind == null || kind.isBlank()) throw new IllegalArgumentException("job kind is required");
        if (singletonKey != null && !singletonKey.isBlank()) {
            for (Job existing : all(env))
                if (singletonKey.equals(existing.singletonKey())
                        && ("ready".equals(existing.state()) || "running".equals(existing.state())))
                    return existing.id();
        }
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name == null ? kind : name);
        vals.put("kind", kind);
        vals.put("state", "ready");
        vals.put("payload", Json.stringify(payload == null ? Map.of() : payload));
        vals.put("max_attempts", maxAttempts == null ? config.maxAttempts() : maxAttempts);
        vals.put("sequence", sequence == null ? 10 : sequence);
        vals.put("singleton_key", singletonKey);
        vals.put("cron_id", cronId);
        vals.put("created_at", now);
        vals.put("run_after", now);
        return env.create(WorkerDefs.JOB, vals);
    }

    public int enqueue(Env env, String kind, String name, Map<String, Object> payload, long now)
            throws Exception {
        return enqueue(env, kind, name, payload, null, null, null, null, now);
    }

    /** Claims ready jobs with a fresh lease epoch, respecting global and per-kind slots. */
    public synchronized List<Job> claim(Env env, String owner, long now, int limit,
                                        int globalCapacity, int perKindCapacity,
                                        Map<String, Integer> activeByKind) throws Exception {
        if (store.cursor() == null) return claimInProcess(env, owner, now, limit,
                globalCapacity, perKindCapacity, activeByKind);
        return env.inTransaction(() -> {
            List<Map<String, Object>> locked = store.lockRows(WorkerDefs.JOB, 256);
            List<Job> candidates = readyCandidates(env, now);
            if (locked != null) {
                java.util.Set<Integer> lockedIds = new java.util.HashSet<>();
                for (Map<String, Object> row : locked) {
                    Object rawId = row.get("id");
                    if (rawId instanceof Number n) lockedIds.add(n.intValue());
                    else if (rawId != null) lockedIds.add(Integer.parseInt(String.valueOf(rawId)));
                }
                candidates = candidates.stream().filter(j -> lockedIds.contains(j.id())).toList();
            }
            return claimCandidates(env, owner, now, limit, globalCapacity, perKindCapacity,
                    activeByKind, candidates);
        });
    }

    private List<Job> claimInProcess(Env env, String owner, long now, int limit,
                                     int globalCapacity, int perKindCapacity,
                                     Map<String, Integer> activeByKind) throws Exception {
        return claimCandidates(env, owner, now, limit, globalCapacity, perKindCapacity,
                activeByKind, readyCandidates(env, now));
    }

    private List<Job> readyCandidates(Env env, long now) throws Exception {
        return all(env).stream()
                .filter(j -> "ready".equals(j.state()) && j.runAfter() <= now)
                .sorted(Comparator.comparingInt(Job::sequence).thenComparingInt(Job::id))
                .toList();
    }

    private List<Job> claimCandidates(Env env, String owner, long now, int limit,
                                      int globalCapacity, int perKindCapacity,
                                      Map<String, Integer> activeByKind,
                                      List<Job> candidates) throws Exception {
        Map<String, Integer> runningByKind = new LinkedHashMap<>(activeByKind);
        for (Job j : all(env))
            if ("running".equals(j.state())) runningByKind.merge(j.kind(), 1, Integer::sum);
        List<Job> out = new ArrayList<>();
        for (Job j : candidates) {
            if (out.size() >= limit || out.size() >= globalCapacity) break;
            if (runningByKind.getOrDefault(j.kind(), 0) >= perKindCapacity) continue;
            if (j.singletonKey() != null && !j.singletonKey().isBlank()
                    && hasActiveSingleton(env, j.singletonKey(), j.id())) continue;
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("state", "running");
            vals.put("lease_owner", owner);
            vals.put("lease_epoch", j.leaseEpoch() + 1);
            vals.put("lease_until", now + config.leaseMillis());
            vals.put("attempts", j.attempts() + 1);
            env.write(WorkerDefs.JOB, List.of(j.id()), vals);
            runningByKind.merge(j.kind(), 1, Integer::sum);
            out.add(get(env, j.id()));
            claimed.incrementAndGet();
        }
        return out;
    }

    /** Transitions a leased job to {@code done}; returns false when the lease was lost. */
    public synchronized boolean complete(Env env, int id, int epoch, String owner,
                                         String result, long now) throws Exception {
        Job job = get(env, id);
        if (!leased(job, epoch, owner)) return false;
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "done");
        vals.put("result", result);
        vals.put("error", null);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        vals.put("finished_at", now);
        env.write(WorkerDefs.JOB, List.of(id), vals);
        completed.incrementAndGet();
        return true;
    }

    /** Retries with exponential backoff or dead-letters once max_attempts is exhausted. */
    public synchronized boolean retry(Env env, int id, int epoch, String owner,
                                      String error, long now) throws Exception {
        Job job = get(env, id);
        if (!leased(job, epoch, owner)) return false;
        if (job.attempts() >= job.maxAttempts()) return dead(env, job, error, now);
        long backoff = config.backoffBaseMillis() << Math.min(job.attempts() - 1, 20);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "ready");
        vals.put("error", error);
        vals.put("run_after", now + backoff);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        env.write(WorkerDefs.JOB, List.of(id), vals);
        retried.incrementAndGet();
        return true;
    }

    /** Moves a leased job directly to {@code dead} (non-retryable failure). */
    public synchronized boolean fail(Env env, int id, int epoch, String owner,
                                     String error, long now) throws Exception {
        Job job = get(env, id);
        if (!leased(job, epoch, owner)) return false;
        return dead(env, job, error, now);
    }

    private boolean dead(Env env, Job job, String error, long now) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("state", "dead");
        vals.put("error", error);
        vals.put("lease_owner", null);
        vals.put("lease_until", 0);
        vals.put("finished_at", now);
        env.write(WorkerDefs.JOB, List.of(job.id()), vals);
        deadLettered.incrementAndGet();
        return true;
    }

    /** Reaps expired leases back to ready (with backoff) or dead when attempts are exhausted. */
    public synchronized int reap(Env env, long now) throws Exception {
        int count = 0;
        for (Job job : all(env)) {
            if (!"running".equals(job.state()) || job.leaseUntil() <= 0 || job.leaseUntil() > now)
                continue;
            Map<String, Object> vals = new LinkedHashMap<>();
            vals.put("error", "lease expired for " + job.leaseOwner());
            vals.put("lease_owner", null);
            vals.put("lease_until", 0);
            if (job.attempts() >= job.maxAttempts()) {
                vals.put("state", "dead");
                vals.put("finished_at", now);
                deadLettered.incrementAndGet();
            } else {
                long backoff = config.backoffBaseMillis() << Math.min(Math.max(0, job.attempts() - 1), 20);
                vals.put("state", "ready");
                vals.put("run_after", now + backoff);
            }
            env.write(WorkerDefs.JOB, List.of(job.id()), vals);
            reaped.incrementAndGet();
            count++;
        }
        return count;
    }

    public synchronized Job get(Env env, int id) {
        Map<String, Object> row = store.get(WorkerDefs.JOB, id);
        return row == null ? null : fromRow(id, row);
    }

    public synchronized List<Job> all(Env env) {
        List<Job> out = new ArrayList<>();
        for (int id : env.search(WorkerDefs.JOB, List.of())) {
            Map<String, Object> row = store.get(WorkerDefs.JOB, id);
            if (row != null) out.add(fromRow(id, row));
        }
        out.sort(Comparator.comparingInt(Job::id));
        return out;
    }

    public synchronized Stats stats(Env env) {
        long ready = 0, running = 0, done = 0, dead = 0;
        for (Job j : all(env)) switch (j.state()) {
            case "ready" -> ready++;
            case "running" -> running++;
            case "done" -> done++;
            case "dead" -> dead++;
            default -> { }
        }
        return new Stats(ready, running, done, dead, claimed.get(), completed.get(),
                retried.get(), reaped.get(), deadLettered.get());
    }

    /** Returns active ir.cron rows whose nextcall is due. */
    public synchronized List<Job> dueCron(Env env, long now) {
        List<Job> out = new ArrayList<>();
        for (int id : env.search(WorkerDefs.IR_CRON, List.of())) {
            Object active = env.read(WorkerDefs.IR_CRON, id, "active");
            Object calls = env.read(WorkerDefs.IR_CRON, id, "numbercall");
            Object next = env.read(WorkerDefs.IR_CRON, id, "nextcall");
            if (!Boolean.TRUE.equals(active)) continue;
            if (calls instanceof Number n && n.intValue() == 0) continue;
            if (next instanceof String s && !s.isBlank() && Instant.parse(s).toEpochMilli() > now) continue;
            out.add(cronJob(env, id));
        }
        return out;
    }

    /** Advances a cron row to its next scheduled instant and decrements its remaining calls. */
    public synchronized void advanceCron(Env env, int cronId, long now) throws Exception {
        Object intervalType = env.read(WorkerDefs.IR_CRON, cronId, "interval_type");
        Object intervalNumber = env.read(WorkerDefs.IR_CRON, cronId, "interval_number");
        Object calls = env.read(WorkerDefs.IR_CRON, cronId, "numbercall");
        Object doall = env.read(WorkerDefs.IR_CRON, cronId, "doall");
        long step = intervalSeconds(String.valueOf(intervalType),
                intervalNumber instanceof Number n ? Math.max(1, n.intValue()) : 1);
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("lastcall", Instant.ofEpochMilli(now).toString());
        vals.put("nextcall", Instant.ofEpochMilli(now + step * 1000L).toString());
        if (calls instanceof Number n && n.intValue() > 0) {
            int left = n.intValue() - 1;
            vals.put("numbercall", left);
            if (left == 0 && !Boolean.TRUE.equals(doall)) vals.put("active", false);
        }
        env.write(WorkerDefs.IR_CRON, List.of(cronId), vals);
    }

    public Job cronJob(Env env, int cronId) {
        Map<String, Object> row = store.get(WorkerDefs.IR_CRON, cronId);
        if (row == null) throw new IllegalArgumentException("missing ir.cron #" + cronId);
        return new Job(cronId, str(row.get("name")), WorkerDefs.CRON_KIND, "active", 0, 0, 10,
                null, 0, 0, 0, null, Json.stringify(cronPayload(row)), null, null, cronId);
    }

    private static Map<String, Object> cronPayload(Map<String, Object> row) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cron_id", row.get("id"));
        payload.put("model", row.get("model"));
        payload.put("method", row.get("method"));
        payload.put("args", row.get("args"));
        payload.put("uid", row.get("uid"));
        return payload;
    }

    public static long intervalSeconds(String type, int number) {
        long unit = switch (type) {
            case "minutes" -> 60L;
            case "hours" -> 3600L;
            case "days" -> 86400L;
            case "weeks" -> 7L * 86400L;
            case "months" -> 30L * 86400L;
            default -> throw new IllegalArgumentException("unknown interval_type: " + type);
        };
        return unit * Math.max(1, number);
    }

    private boolean hasActiveSingleton(Env env, String key, int excludingId) {
        for (Job j : all(env))
            if (j.id() != excludingId && key.equals(j.singletonKey())
                    && ("ready".equals(j.state()) || "running".equals(j.state()))) return true;
        return false;
    }

    private static boolean leased(Job job, int epoch, String owner) {
        return job != null && "running".equals(job.state())
                && job.leaseEpoch() == epoch && owner != null && owner.equals(job.leaseOwner());
    }

    private static Job fromRow(int id, Map<String, Object> r) {
        return new Job(id, str(r.get("name")), str(r.get("kind")), str(r.get("state")),
                num(r.get("attempts")), num(r.get("max_attempts")), num(r.get("sequence")),
                str(r.get("lease_owner")),
                num(r.get("lease_epoch")), numLong(r.get("lease_until")), numLong(r.get("run_after")),
                str(r.get("singleton_key")), str(r.get("payload")), str(r.get("result")),
                str(r.get("error")), num(r.get("cron_id")));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) { return o instanceof Number n ? n.intValue() : 0; }
    private static long numLong(Object o) { return o instanceof Number n ? n.longValue() : 0L; }
}
