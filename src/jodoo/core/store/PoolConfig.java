package jodoo.core.store;

/** Immutable configuration for {@link ConnectionPool}. */
public final class PoolConfig {
    public final int minIdle;
    public final int maxSize;
    public final long borrowTimeoutMs;
    public final long idleTimeoutMs;
    public final long maxLifetimeMs;
    public final int validationTimeoutSec;
    public final long evictionPeriodMs;
    public final String validationQuery;
    public final boolean testOnBorrow;
    public final boolean testOnReturn;
    public final boolean testWhileIdle;
    public final boolean fair;

    private PoolConfig(Builder b) {
        this.minIdle = b.minIdle;
        this.maxSize = b.maxSize;
        this.borrowTimeoutMs = b.borrowTimeoutMs;
        this.idleTimeoutMs = b.idleTimeoutMs;
        this.maxLifetimeMs = b.maxLifetimeMs;
        this.validationTimeoutSec = b.validationTimeoutSec;
        this.evictionPeriodMs = b.evictionPeriodMs;
        this.validationQuery = b.validationQuery;
        this.testOnBorrow = b.testOnBorrow;
        this.testOnReturn = b.testOnReturn;
        this.testWhileIdle = b.testWhileIdle;
        this.fair = b.fair;
    }

    public static PoolConfig defaults() { return builder().build(); }

    public static Builder builder() { return new Builder(); }

    public void validate() {
        if (minIdle < 0 || maxSize < 1 || minIdle > maxSize)
            throw new IllegalArgumentException("require 0 <= minIdle <= maxSize and maxSize >= 1");
        if (borrowTimeoutMs < 0 || idleTimeoutMs < 0 || maxLifetimeMs < 0 || evictionPeriodMs < 0)
            throw new IllegalArgumentException("timeouts must be non-negative");
        if (validationTimeoutSec < 1)
            throw new IllegalArgumentException("validationTimeoutSec must be >= 1");
        if (validationQuery != null && !validationQuery.isBlank()
                && !validationQuery.matches("(?i)^SELECT\\s+[0-9]+(?:\\s+FROM\\s+[A-Z0-9_]+)?\\s*$"))
            throw new IllegalArgumentException(
                    "validationQuery must be a single read-only SELECT probe");
        if (maxLifetimeMs > 0 && idleTimeoutMs > maxLifetimeMs)
            throw new IllegalArgumentException("idleTimeoutMs must not exceed maxLifetimeMs");
    }

    public static final class Builder {
        private int minIdle = 2;
        private int maxSize = 10;
        private long borrowTimeoutMs = 5000;
        private long idleTimeoutMs = 60_000;
        private long maxLifetimeMs = 30 * 60_000;
        private int validationTimeoutSec = 2;
        private long evictionPeriodMs = 30_000;
        private String validationQuery;
        /** Idle eviction and fatal SQLState eviction handle stale connections without a per-borrow probe. */
        private boolean testOnBorrow = false;
        private boolean testOnReturn;
        private boolean testWhileIdle = true;
        private boolean fair = true;

        public Builder minIdle(int v) { minIdle = v; return this; }
        public Builder maxSize(int v) { maxSize = v; return this; }
        public Builder borrowTimeoutMs(long v) { borrowTimeoutMs = v; return this; }
        public Builder idleTimeoutMs(long v) { idleTimeoutMs = v; return this; }
        public Builder maxLifetimeMs(long v) { maxLifetimeMs = v; return this; }
        public Builder validationTimeoutSec(int v) { validationTimeoutSec = v; return this; }
        public Builder evictionPeriodMs(long v) { evictionPeriodMs = v; return this; }
        public Builder validationQuery(String v) { validationQuery = v; return this; }
        public Builder testOnBorrow(boolean v) { testOnBorrow = v; return this; }
        public Builder testOnReturn(boolean v) { testOnReturn = v; return this; }
        public Builder testWhileIdle(boolean v) { testWhileIdle = v; return this; }
        public Builder fair(boolean v) { fair = v; return this; }

        public PoolConfig build() {
            PoolConfig c = new PoolConfig(this);
            c.validate();
            return c;
        }
    }
}
