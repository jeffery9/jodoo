package jodoo.core.store;

import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * JDBC-backed {@link Store} for dynamic models without DDL per model.
 * Each record is stored as a JSON text row keyed by (model, id), so any
 * JDBC database with VARCHAR/TEXT support can host arbitrary runtime models.
 * All writes go through {@link ConnectionPool}; {@code Env} owns the transaction
 * boundary and binds a single non-auto-commit connection to each transaction,
 * so commit and rollback are atomic with the undo-log settlement.
 */
public final class JdbcStore implements Store {
    private final ConnectionPool pool;
    /** Local stored fields declared by the current generation; gates JSONB lookups. */
    private final Set<String> declaredFields = ConcurrentHashMap.newKeySet();
    /** One pooled connection pinned by the current thread's Env transaction, if any. */
    private final ThreadLocal<JdbcTx> active = new ThreadLocal<>();

    public JdbcStore(ConnectionPool pool) {
        this.pool = java.util.Objects.requireNonNull(pool, "pool");
        initSchema();
    }

    public ConnectionPool pool() { return pool; }

    private Connection borrow() throws SQLException {
        JdbcTx tx = active.get();
        return tx == null ? pool.borrow() : tx.view();
    }

    /** Pins one pooled connection to the current Env undo boundary. */
    @Override
    public Store.Tx openTransaction() {
        Connection c = null;
        try {
            c = pool.borrow();
            JdbcTx tx = new JdbcTx(this, c);
            active.set(tx);
            return tx;
        } catch (SQLException e) {
            if (c != null) {
                try { c.close(); } catch (SQLException ignored) { }
            }
            throw new IllegalStateException("open JDBC transaction", e);
        }
    }

    private static final class JdbcTx implements Store.Tx {
        private final JdbcStore owner;
        private final Connection conn;
        /** Non-closing view handed to individual Store operations while this tx is active. */
        private final Connection view;
        private boolean committed;
        private boolean closed;

        JdbcTx(JdbcStore owner, Connection conn) throws SQLException {
            this.owner = owner;
            this.conn = conn;
            conn.setAutoCommit(false);
            this.view = PooledConnection.wrap(conn, () -> {}, () -> {});
        }

        Connection view() { return view; }

        @Override public void commit() throws SQLException {
            try {
                conn.commit();
                committed = true;
            } finally {
                close();
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            owner.active.remove();
            try {
                if (!committed) conn.rollback();
            } catch (SQLException ignored) {
                // A broken connection is discarded by ConnectionPool on release.
            } finally {
                try { conn.setAutoCommit(true); }
                catch (SQLException ignored) { /* validation on return discards broken connections */ }
                try { conn.close(); }
                catch (SQLException ignored) { /* pooled proxy always returns its entry */ }
            }
        }
    }

    @Override
    public void indexField(String model, String field) {
        declaredFields.add(model + "\0" + field);
    }

    /**
     * Parameterised JSONB candidate lookup matching {@link Store#indexKey} and
     * {@code Domain.eq}. No index table is maintained, so writes and undo replay
     * carry no extra SQL statements.
     */
    @Override
    public Set<Integer> indexLookup(String model, String field, Object value) {
        if (!declaredFields.contains(model + "\0" + field)) return null;
        Object canonical = Store.indexKey(value);
        if (canonical == Store.NULL_KEY)
            return queryIndex(model, field,
                    "SELECT id FROM jodoo_record WHERE model=? AND (data::jsonb -> ?) IS NULL",
                    List.of(model, field));
        if (canonical instanceof Double d) {
            // Values.num returns 0 for arbitrary unparseable strings, so d=0 needs a full scan.
            if (!Double.isFinite(d) || d == 0.0) return null;
            String sql = "SELECT id FROM jodoo_record WHERE model=? AND ("
                    + "(jsonb_typeof(data::jsonb -> ?) = 'number' "
                    + "AND (data::jsonb ->> ?)::double precision = ?) OR "
                    + "(jsonb_typeof(data::jsonb -> ?) = 'boolean' "
                    + "AND CASE WHEN (data::jsonb ->> ?) = 'true' THEN 1.0 ELSE 0.0 END = ?) OR "
                    + "(jsonb_typeof(data::jsonb -> ?) = 'string' "
                    + "AND (data::jsonb ->> ?) ~ ? "
                    + "AND regexp_replace(data::jsonb ->> ?, '[dDfF]$', '')::double precision = ?)"
                    + ")";
            return queryIndex(model, field, sql, List.of(model, field, field, d,
                    field, field, d, field, field, NUMERIC_PATTERN, field, d));
        }
        return queryIndex(model, field,
                "SELECT id FROM jodoo_record WHERE model=? "
                        + "AND jsonb_typeof(data::jsonb -> ?) = 'string' "
                        + "AND data::jsonb ->> ? = ?",
                List.of(model, field, field, canonical.toString()));
    }

    /**
     * Batched variant of {@link #indexLookup} for multi-id cascade checks: one
     * parameterised SQL statement per chunk instead of one statement per id.
     */
    @Override
    public Set<Integer> indexLookupAny(String model, String field, Collection<Object> values) {
        if (values == null || values.isEmpty()) return Set.of();
        if (!declaredFields.contains(model + "\0" + field)) return null;
        List<Object> canonical = new ArrayList<>(values.size());
        boolean numeric = true;
        for (Object v : values) {
            Object key = Store.indexKey(v);
            if (!(key instanceof Double d) || !Double.isFinite(d) || d == 0.0) {
                numeric = false;
                break;
            }
            canonical.add(d);
        }
        Set<Integer> out = new LinkedHashSet<>();
        for (int start = 0; start < canonical.size(); start += BATCH_SIZE) {
            List<Object> chunk = canonical.subList(start,
                    Math.min(canonical.size(), start + BATCH_SIZE));
            if (numeric) out.addAll(queryNumericAny(model, field, chunk));
            else {
                for (Object key : chunk) {
                    Set<Integer> found = indexLookup(model, field, key);
                    if (found == null) return null;
                    out.addAll(found);
                }
            }
        }
        return out;
    }

    private Set<Integer> queryNumericAny(String model, String field, List<Object> numbers) {
        StringBuilder in = new StringBuilder("?");
        for (int i = 1; i < numbers.size(); i++) in.append(",?");
        String sql = "SELECT id FROM jodoo_record WHERE model=? AND ("
                + "(jsonb_typeof(data::jsonb -> ?) = 'number' "
                + "AND (data::jsonb ->> ?)::double precision IN (" + in + ")) OR "
                + "(jsonb_typeof(data::jsonb -> ?) = 'boolean' "
                + "AND CASE WHEN (data::jsonb ->> ?) = 'true' THEN 1.0 ELSE 0.0 END IN (" + in + ")) OR "
                + "(jsonb_typeof(data::jsonb -> ?) = 'string' "
                + "AND (data::jsonb ->> ?) ~ '" + NUMERIC_REGEX + "' "
                + "AND regexp_replace(data::jsonb ->> ?, '[dDfF]$', '')::double precision IN ("
                + in + "))"
                + ")";
        List<Object> params = new ArrayList<>();
        params.add(model);
        params.add(field); params.add(field); params.addAll(numbers);
        params.add(field); params.add(field); params.addAll(numbers);
        params.add(field); params.add(field); params.add(field); params.addAll(numbers);
        return queryIndex(model, field, sql, params);
    }

    private static final String NUMERIC_REGEX =
            "^\\s*[-+]?(NaN|Infinity|[0-9]*\\.?[0-9]+([eE][-+]?[0-9]+)?[dDfF]?)\\s*$";
    private static final String NUMERIC_PATTERN = NUMERIC_REGEX;

    private Set<Integer> queryIndex(String model, String field, String sql, List<Object> params) {
        Set<Integer> ids = new LinkedHashSet<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                Object v = params.get(i);
                if (v instanceof Number n) ps.setDouble(i + 1, n.doubleValue());
                else ps.setString(i + 1, String.valueOf(v));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) ids.add(rs.getInt(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("indexLookup " + model + "." + field, e);
        }
        return ids;
    }

    private void initSchema() {
        try (Connection c = borrow(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS jodoo_record ("
                    + "model VARCHAR(255) NOT NULL, id INTEGER NOT NULL, "
                    + "data TEXT NOT NULL, rev BIGINT NOT NULL DEFAULT 0, "
                    + "PRIMARY KEY (model, id))");
            try {
                st.execute("ALTER TABLE jodoo_record ADD COLUMN rev BIGINT NOT NULL DEFAULT 0");
            } catch (SQLException ignored) {
                // Existing database already carries the revision column.
            }
            st.execute("CREATE TABLE IF NOT EXISTS jodoo_seq ("
                    + "model VARCHAR(255) NOT NULL PRIMARY KEY, last_id INTEGER NOT NULL)");
        } catch (SQLException e) {
            throw new IllegalStateException("failed to initialize jodoo schema", e);
        }
    }

    @Override
    public synchronized Map<String, Object> get(String model, int id) {
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT data FROM jodoo_record WHERE model=? AND id=?")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                return new LinkedHashMap<>(Json.object(rs.getString(1)));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("get " + model + "#" + id, e);
        }
    }

    private static final int BATCH_SIZE = 500;

    /** Fetches multiple rows in one parameterised SELECT per chunk of at most 500 ids. */
    @Override
    public synchronized Map<Integer, Map<String, Object>> getAll(String model, List<Integer> ids) {
        Map<Integer, Map<String, Object>> found = new LinkedHashMap<>();
        if (ids == null || ids.isEmpty()) return found;
        try {
            for (int start = 0; start < ids.size(); start += BATCH_SIZE) {
                List<Integer> chunk = ids.subList(start, Math.min(ids.size(), start + BATCH_SIZE));
                StringBuilder sql = new StringBuilder(
                        "SELECT id, data FROM jodoo_record WHERE model=? AND id IN (");
                for (int i = 0; i < chunk.size(); i++) {
                    if (i > 0) sql.append(',');
                    sql.append('?');
                }
                sql.append(')');
                try (Connection c = borrow();
                     PreparedStatement ps = c.prepareStatement(sql.toString())) {
                    ps.setString(1, model);
                    for (int i = 0; i < chunk.size(); i++) ps.setInt(i + 2, chunk.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next())
                            found.put(rs.getInt(1), new LinkedHashMap<>(Json.object(rs.getString(2))));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("getAll " + model, e);
        }
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        for (int id : ids) out.put(id, found.get(id));
        return out;
    }

    @Override
    public boolean optimisticWrites() { return true; }

    @Override
    public synchronized long revision(String model, int id) {
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT rev FROM jodoo_record WHERE model=? AND id=?")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("revision " + model + "#" + id, e);
        }
    }

    @Override
    public synchronized long putIfRevision(String model, int id, long expected,
                                           Map<String, Object> row) {
        if (expected < 0) return -1L;
        String json = Json.stringify(row);
        try (Connection c = borrow()) {
            long rev;
            if (expected == 0) {
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO jodoo_record (model, id, data, rev) VALUES (?, ?, ?, 1) "
                                + "ON CONFLICT (model, id) DO NOTHING RETURNING rev")) {
                    ps.setString(1, model);
                    ps.setInt(2, id);
                    ps.setString(3, json);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return -1L;
                        rev = rs.getLong(1);
                    }
                }
            } else {
                try (PreparedStatement ps = c.prepareStatement(
                        "UPDATE jodoo_record SET data=?, rev=rev+1 "
                                + "WHERE model=? AND id=? AND rev=? RETURNING rev")) {
                    ps.setString(1, json);
                    ps.setString(2, model);
                    ps.setInt(3, id);
                    ps.setLong(4, expected);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) return -1L;
                        rev = rs.getLong(1);
                    }
                }
            }
            advanceSequence(c, model, id);
            return rev;
        } catch (SQLException e) {
            throw new IllegalStateException("putIfRevision " + model + "#" + id, e);
        }
    }

    @Override
    public synchronized void put(String model, int id, Map<String, Object> row) {
        String json = Json.stringify(row);
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO jodoo_record (model, id, data) VALUES (?, ?, ?) "
                             + "ON CONFLICT (model, id) DO UPDATE SET data = excluded.data, "
                             + "rev = jodoo_record.rev + 1")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            ps.setString(3, json);
            ps.executeUpdate();
            advanceSequence(c, model, id);
        } catch (SQLException e) {
            throw new IllegalStateException("put " + model + "#" + id, e);
        }
    }

    /** Mirrors MemoryStore.put by keeping the sequence above any explicit id, atomically. */
    private void advanceSequence(Connection c, String model, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO jodoo_seq (model, last_id) VALUES (?, ?) "
                        + "ON CONFLICT (model) DO UPDATE SET last_id = "
                        + "CASE WHEN jodoo_seq.last_id < excluded.last_id "
                        + "THEN excluded.last_id ELSE jodoo_seq.last_id END")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            ps.executeUpdate();
        }
    }

    /**
     * Allocates the next id inside one atomic database upsert on a dedicated
     * auto-commit connection, so independent JVMs cannot observe the same
     * last_id or collide on concurrent reads. Sequence allocation is intentionally
     * non-transactional (like PostgreSQL sequences): rolled-back Env work may
     * leave an id gap rather than hand the same id to another process.
     */
    @Override
    public synchronized int nextId(String model) {
        try (Connection c = pool.borrow();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO jodoo_seq (model, last_id) VALUES (?, 1) "
                             + "ON CONFLICT (model) DO UPDATE SET last_id = jodoo_seq.last_id + 1 "
                             + "RETURNING last_id")) {
            ps.setString(1, model);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next())
                    throw new IllegalStateException("nextId " + model + ": no sequence row returned");
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("nextId " + model, e);
        }
    }

    @Override
    public synchronized List<Integer> ids(String model) {
        List<Integer> out = new ArrayList<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT id FROM jodoo_record WHERE model=? ORDER BY id")) {
            ps.setString(1, model);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getInt(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("ids " + model, e);
        }
        return out;
    }

    @Override
    public synchronized void delete(String model, int id) {
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM jodoo_record WHERE model=? AND id=?")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("delete " + model + "#" + id, e);
        }
    }
}
