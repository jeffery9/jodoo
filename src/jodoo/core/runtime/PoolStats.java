package jodoo.core.runtime;

/** Point-in-time snapshot of {@link ConnectionPool} counters. */
public final class PoolStats {
    public final int idle;
    public final int active;
    public final int creating;
    public final int total;
    public final int waiting;
    public final int maxSize;
    public final long borrowCount;
    public final long returnCount;
    public final long evictionCount;
    public final long validationFailures;
    public final long timeoutCount;
    public final int maxActive;
    public final long totalWaitNanos;
    public final boolean closed;

    PoolStats(int idle, int active, int creating, int waiting, int maxSize,
              long borrowCount, long returnCount, long evictionCount,
              long validationFailures, long timeoutCount, int maxActive,
              long totalWaitNanos, boolean closed) {
        this.idle = idle;
        this.active = active;
        this.creating = creating;
        this.total = idle + active + creating;
        this.waiting = waiting;
        this.maxSize = maxSize;
        this.borrowCount = borrowCount;
        this.returnCount = returnCount;
        this.evictionCount = evictionCount;
        this.validationFailures = validationFailures;
        this.timeoutCount = timeoutCount;
        this.maxActive = maxActive;
        this.totalWaitNanos = totalWaitNanos;
        this.closed = closed;
    }

    public double avgWaitMs() {
        return borrowCount == 0 ? 0.0 : totalWaitNanos / 1_000_000.0 / borrowCount;
    }

    @Override
    public String toString() {
        return "PoolStats{active=" + active + ", idle=" + idle + ", creating=" + creating
                + ", waiting=" + waiting + ", total=" + total + "/" + maxSize
                + ", borrow=" + borrowCount + ", return=" + returnCount
                + ", eviction=" + evictionCount + ", validationFailures=" + validationFailures
                + ", timeouts=" + timeoutCount + ", maxActive=" + maxActive
                + ", avgWaitMs=" + String.format(java.util.Locale.ROOT, "%.3f", avgWaitMs())
                + ", closed=" + closed + "}";
    }
}
