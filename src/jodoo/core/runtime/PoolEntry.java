package jodoo.core.runtime;

import java.sql.Connection;

/** Package-private pool entry holding one physical connection and its lifecycle timestamps. */
final class PoolEntry {
    final Connection conn;
    final long createdAt;
    long lastUsedAt;
    boolean borrowed;
    boolean broken;

    PoolEntry(Connection conn, long now) {
        this.conn = conn;
        this.createdAt = now;
        this.lastUsedAt = now;
    }

    boolean expiredIdle(long idleTimeoutMs, long now) {
        return idleTimeoutMs > 0 && now - lastUsedAt >= idleTimeoutMs * 1_000_000L;
    }

    boolean expiredLifetime(long maxLifetimeMs, long now) {
        return maxLifetimeMs > 0 && now - createdAt >= maxLifetimeMs * 1_000_000L;
    }
}
