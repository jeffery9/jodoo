package jodoo.core.runtime;

import jodoo.core.store.ConnectionPool;
import jodoo.core.store.Cursor;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

/**
 * Odoo-style test cursor: pins one connection, opens a transaction on first
 * execute, supports nested {@code SAVEPOINT} scopes and rolls back the outer
 * transaction on teardown so consecutive tests never leak rows.
 */
public final class TestCursor implements AutoCloseable {
    private final Connection conn;
    private final Cursor delegate;
    private final boolean ownsConnection;
    private boolean transacted;
    private boolean closed;
    private int savepointSeq;

    private TestCursor(Connection conn, boolean ownsConnection, Runnable onWrite) {
        this.conn = conn;
        this.ownsConnection = ownsConnection;
        this.delegate = Cursor.of(conn, false, onWrite);
    }

    /** Pins the single connection of a test-scoped {@link ConnectionPool}. */
    public static TestCursor pin(ConnectionPool pool, Runnable onWrite) throws SQLException {
        return new TestCursor(pool.borrow(), true, onWrite);
    }

    public int execute(String sql, Object... params) throws SQLException {
        begin();
        return delegate.execute(sql, params);
    }

    public List<Object> fetchone() throws SQLException { return delegate.fetchone(); }
    public List<List<Object>> fetchall() throws SQLException { return delegate.fetchall(); }
    public List<Map<String, Object>> dictfetchall() throws SQLException { return delegate.dictfetchall(); }
    public String mogrify(String sql, Object... params) { return delegate.mogrify(sql, params); }
    public int rowcount() { return delegate.rowcount(); }

    public boolean autocommit() throws SQLException { return conn.getAutoCommit(); }

    public void autocommit(boolean value) throws SQLException {
        if (transacted)
            throw new IllegalStateException("autocommit cannot be changed inside a test transaction");
        conn.setAutoCommit(value);
    }

    /** Establishes a nested savepoint; call {@link Savepoint#rollback()} or close to release it. */
    public Savepoint savepoint() throws SQLException {
        begin();
        String name = "jodoo_sp_" + (++savepointSeq);
        try (Statement st = conn.createStatement()) { st.execute("SAVEPOINT " + name); }
        return new Savepoint(name);
    }

    /** Rolls back the pinned transaction to its pre-test state. */
    public void rollback() throws SQLException {
        if (!transacted) return;
        conn.rollback();
        conn.setAutoCommit(true);
        transacted = false;
    }

    @Override
    public void close() throws SQLException {
        if (closed) return;
        closed = true;
        try {
            delegate.close();
            rollback();
        } finally {
            if (ownsConnection) conn.close();
        }
    }

    private void begin() throws SQLException {
        if (!transacted) {
            conn.setAutoCommit(false);
            transacted = true;
        }
    }

    public final class Savepoint implements AutoCloseable {
        private final String name;
        private boolean released;

        private Savepoint(String name) { this.name = name; }

        public void rollback() throws SQLException {
            if (released) throw new IllegalStateException("savepoint already released: " + name);
            try (Statement st = conn.createStatement()) {
                st.execute("ROLLBACK TO SAVEPOINT " + name);
                st.execute("RELEASE SAVEPOINT " + name);
            }
            released = true;
        }

        @Override
        public void close() throws SQLException {
            if (released) return;
            try (Statement st = conn.createStatement()) { st.execute("RELEASE SAVEPOINT " + name); }
            released = true;
        }
    }
}
