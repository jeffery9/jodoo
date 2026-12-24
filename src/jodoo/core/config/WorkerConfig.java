package jodoo.core.config;

import java.util.UUID;

/** Immutable configuration for the durable job queue and background runner. */
public final class WorkerConfig {
    public static final int DEFAULT_INSTANCES = 2;
    public static final int DEFAULT_MAX_WORKERS = 4;
    public static final int DEFAULT_MAX_PER_KIND = 2;
    public static final int DEFAULT_POLL_INTERVAL_MILLIS = 100;
    public static final long DEFAULT_LEASE_MILLIS = 30_000L;
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    public static final long DEFAULT_BACKOFF_BASE_MILLIS = 500L;
    public static final long DEFAULT_DRAIN_TIMEOUT_MILLIS = 10_000L;
    public static final int DEFAULT_MAX_JOBS_PER_POLL = 16;

    private final String ownerId;
    private final int instances;
    private final int maxWorkers;
    private final int maxPerKind;
    private final int pollIntervalMillis;
    private final long leaseMillis;
    private final int maxAttempts;
    private final long backoffBaseMillis;
    private final long drainTimeoutMillis;
    private final int maxJobsPerPoll;
    private final boolean cronEnabled;
    private final boolean enabled;

    private WorkerConfig(Builder b) {
        this.ownerId = b.ownerId;
        this.instances = b.instances;
        this.maxWorkers = b.maxWorkers;
        this.maxPerKind = b.maxPerKind;
        this.pollIntervalMillis = b.pollIntervalMillis;
        this.leaseMillis = b.leaseMillis;
        this.maxAttempts = b.maxAttempts;
        this.backoffBaseMillis = b.backoffBaseMillis;
        this.drainTimeoutMillis = b.drainTimeoutMillis;
        this.maxJobsPerPoll = b.maxJobsPerPoll;
        this.cronEnabled = b.cronEnabled;
        this.enabled = b.enabled;
    }

    public static WorkerConfig defaults() { return new Builder().build(); }
    public static Builder builder() { return new Builder(); }

    public Builder toBuilder() {
        return new Builder().ownerId(ownerId).instances(instances).maxWorkers(maxWorkers)
                .maxPerKind(maxPerKind).pollIntervalMillis(pollIntervalMillis)
                .leaseMillis(leaseMillis).maxAttempts(maxAttempts)
                .backoffBaseMillis(backoffBaseMillis).drainTimeoutMillis(drainTimeoutMillis)
                .maxJobsPerPoll(maxJobsPerPoll).cronEnabled(cronEnabled).enabled(enabled);
    }

        public String ownerId() { return ownerId; }
        public int instances() { return instances; }
        public int maxWorkers() { return maxWorkers; }
    public int maxPerKind() { return maxPerKind; }
    public int pollIntervalMillis() { return pollIntervalMillis; }
    public long leaseMillis() { return leaseMillis; }
    public int maxAttempts() { return maxAttempts; }
    public long backoffBaseMillis() { return backoffBaseMillis; }
    public long drainTimeoutMillis() { return drainTimeoutMillis; }
    public int maxJobsPerPoll() { return maxJobsPerPoll; }
    public boolean cronEnabled() { return cronEnabled; }
    public boolean enabled() { return enabled; }

    public static final class Builder {
        private String ownerId = "worker-" + UUID.randomUUID();
        private int instances = DEFAULT_INSTANCES;
        private int maxWorkers = DEFAULT_MAX_WORKERS;
        private int maxPerKind = DEFAULT_MAX_PER_KIND;
        private int pollIntervalMillis = DEFAULT_POLL_INTERVAL_MILLIS;
        private long leaseMillis = DEFAULT_LEASE_MILLIS;
        private int maxAttempts = DEFAULT_MAX_ATTEMPTS;
        private long backoffBaseMillis = DEFAULT_BACKOFF_BASE_MILLIS;
        private long drainTimeoutMillis = DEFAULT_DRAIN_TIMEOUT_MILLIS;
        private int maxJobsPerPoll = DEFAULT_MAX_JOBS_PER_POLL;
        private boolean cronEnabled = true;
        private boolean enabled = true;

        public Builder ownerId(String v) { ownerId = v; return this; }
        public Builder instances(int v) { instances = v; return this; }
        public Builder maxWorkers(int v) { maxWorkers = v; return this; }
        public Builder maxPerKind(int v) { maxPerKind = v; return this; }
        public Builder pollIntervalMillis(int v) { pollIntervalMillis = v; return this; }
        public Builder leaseMillis(long v) { leaseMillis = v; return this; }
        public Builder maxAttempts(int v) { maxAttempts = v; return this; }
        public Builder backoffBaseMillis(long v) { backoffBaseMillis = v; return this; }
        public Builder drainTimeoutMillis(long v) { drainTimeoutMillis = v; return this; }
        public Builder maxJobsPerPoll(int v) { maxJobsPerPoll = v; return this; }
        public Builder cronEnabled(boolean v) { cronEnabled = v; return this; }
        public Builder enabled(boolean v) { enabled = v; return this; }

        public WorkerConfig build() {
            if (ownerId == null || ownerId.isBlank())
                throw new IllegalArgumentException("ownerId must not be blank");
            if (instances < 1 || maxWorkers < 1 || maxPerKind < 1 || maxJobsPerPoll < 1)
                throw new IllegalArgumentException("instance, worker, kind and poll limits must be positive");
            if (pollIntervalMillis < 1 || leaseMillis < 1 || backoffBaseMillis < 0
                    || drainTimeoutMillis < 0 || maxAttempts < 1)
                throw new IllegalArgumentException("invalid worker timing or attempt limits");
            return new WorkerConfig(this);
        }
    }
}
