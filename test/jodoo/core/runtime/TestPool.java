package jodoo.core.runtime;

import jodoo.core.store.ConnectionPool;
import jodoo.core.store.JdbcStore;
import jodoo.core.store.PoolConfig;

import java.sql.SQLException;

/** Test-scoped connection pools: FakeJdbc by default, real PostgreSQL opt-in by URL. */
public final class TestPool {
    private TestPool() {}

    /** One pinned in-memory FakeJdbc connection; never opens a network socket. */
    public static ConnectionPool fake(String name) {
        FakeJdbc.resetAll();
        return new ConnectionPool(FakeJdbc.url(name), "sa", "",
                new PoolConfig.Builder().minIdle(1).maxSize(2).testWhileIdle(false).build());
    }

    /** Opt-in real PostgreSQL test pool for integration runs. */
    public static ConnectionPool postgres(String url, String user, String password) {
        return new ConnectionPool(url, user, password,
                new PoolConfig.Builder().minIdle(1).maxSize(2).testWhileIdle(false).build());
    }

    /** Pins the pool connection and invalidates the store cache on direct cursor writes. */
    public static TestCursor cursor(ConnectionPool pool, JdbcStore store) throws SQLException {
        return TestCursor.pin(pool, store::invalidateAll);
    }
}
