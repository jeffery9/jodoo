package jodoo.core.store;

import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    /** Committed PostgreSQL row snapshots served without a per-RPC round trip. */
    private final ConcurrentHashMap<String, Map<Integer, Map<String, Object>>> cache =
            new ConcurrentHashMap<>();
    /** Last known row revision, used to skip redundant revision SELECTs in a write batch. */
    private final ConcurrentHashMap<String, Long> revisions = new ConcurrentHashMap<>();
    /** PostgreSQL-native sequence per model, enabled only when LISTEN/NOTIFY is available. */
    private final ConcurrentHashMap<String, String> nativeSeq = new ConcurrentHashMap<>();
    /** Set only after a PostgreSQL LISTEN channel has been established. */
    private volatile boolean cacheEnabled;
    /** Coalesced cross-process invalidation flag, drained by the listener thread. */
    private volatile boolean notifyPending;
    /** Payload identifying this store so its own notifications do not clear local caches. */
    private final String notifyPayload = "j" + ProcessHandle.current().pid()
            + Integer.toHexString(System.identityHashCode(this));
    /** Coalesced cross-process bus signal and its peer listeners. */
    private static final String BUS_NOTIFY_CHANNEL = "jodoo_bus_message";
    private volatile boolean busNotifyPending;
    private final java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<String>> busListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile jodoo.core.bus.BusSignal busSignal;

    public JdbcStore(ConnectionPool pool) {
        this.pool = java.util.Objects.requireNonNull(pool, "pool");
        initSchema();
        startInvalidationListener();
    }

    public ConnectionPool pool() { return pool; }

    /** Returns the PostgreSQL LISTEN/NOTIFY bridge used by {@link jodoo.core.bus.BusService}. */
    public jodoo.core.bus.BusSignal busSignal() {
        jodoo.core.bus.BusSignal s = busSignal;
        if (s == null) {
            synchronized (this) {
                if (busSignal == null) busSignal = new jodoo.core.bus.BusSignal() {
                    @Override public void publish(String payload) { busNotifyPending = true; }
                    @Override public void listen(java.util.function.Consumer<String> listener) {
                        if (listener != null) busListeners.addIfAbsent(listener);
                    }
                };
                s = busSignal;
            }
        }
        return s;
    }

    /** Clears cached rows for a model before any local write touches it. */
    private void invalidate(String model) {
        cache.remove(model);
        JdbcTx tx = active.get();
        if (tx != null) {
            tx.dirty = true;
            tx.touched.add(model);
        }
    }

    /** Schedules one coalesced notification after a committed write is visible. */
    private void scheduleNotify() {
        if (active.get() == null) notifyPending = true;
    }

    /** Clears all cached rows after a direct cursor write bypassing Env operations. */
    public void invalidateAll() {
        cache.clear();
        revisions.clear();
        notifyPending = true;
    }

    @Override
    public Cursor cursor() throws SQLException {
        JdbcTx tx = active.get();
        return tx == null ? new Cursor(pool.borrow(), true, this::invalidateAll)
                : new Cursor(tx.view(), false, this::invalidateAll);
    }

    /** PostgreSQL row-level claim lock, bound to the active {@link Store.Tx} connection. */
    @Override
    public List<Map<String, Object>> lockRows(String model, int limit) throws Exception {
        if (model == null || model.isBlank() || limit < 1 || limit > 10_000)
            throw new IllegalArgumentException("invalid lockRows model or limit");
        try (Cursor c = cursor()) {
            if (!c.productName().toLowerCase(java.util.Locale.ROOT).contains("postgresql"))
                return null;
            c.execute("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id LIMIT ? "
                    + "FOR NO KEY UPDATE SKIP LOCKED", model, limit);
            return c.dictfetchall();
        }
    }

    private static String revKey(String model, int id) { return model + "#" + id; }

    /** Establishes LISTEN synchronously before any inserts, then drains notifications in the background. */
    private void startInvalidationListener() {
        Connection listen = null;
        try {
            listen = pool.borrow();
            listen.setAutoCommit(true);
            Statement st = listen.createStatement();
            st.execute("LISTEN jodoo_store_change");
            st.execute("LISTEN " + BUS_NOTIFY_CHANNEL);
            Class<?> pg = Class.forName("org.postgresql.PGConnection");
            Method notifications = pg.getMethod("getNotifications");
            Method payload = Class.forName("org.postgresql.PGNotification").getMethod("getParameter");
            Method channelNameMethod;
            try { channelNameMethod = Class.forName("org.postgresql.PGNotification").getMethod("getName"); }
            catch (NoSuchMethodException e) { channelNameMethod = null; }
            final Method channelName = channelNameMethod;
            Object driverConn = listen.unwrap(pg);
            Connection pinned = listen;
            cacheEnabled = true;
            Thread t = new Thread(() -> {
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        Thread.sleep(5);
                        if (notifyPending || busNotifyPending) {
                            notifyPending = false;
                            busNotifyPending = false;
                            st.execute("NOTIFY jodoo_store_change, '" + notifyPayload + "'");
                            st.execute("NOTIFY " + BUS_NOTIFY_CHANNEL + ", '" + notifyPayload + "'");
                        } else {
                            try (ResultSet rs = st.executeQuery("SELECT 1")) { /* drains socket */ }
                        }
                        Object pending = notifications.invoke(driverConn);
                        if (pending instanceof Object[] arr) {
                            for (Object n : arr) {
                                Object sender = payload.invoke(n);
                                Object name = channelName == null ? null : channelName.invoke(n);
                                boolean remote = sender == null || !notifyPayload.equals(sender.toString());
                                if (BUS_NOTIFY_CHANNEL.equals(name)) {
                                    if (remote)
                                        for (java.util.function.Consumer<String> l : busListeners)
                                            l.accept(sender == null ? "" : sender.toString());
                                } else if (remote) {
                                    cache.clear();
                                    revisions.clear();
                                    break;
                                }
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    cacheEnabled = false;
                    cache.clear();
                    revisions.clear();
                } finally {
                    try { st.close(); } catch (SQLException ignored) { }
                    try { pinned.close(); } catch (SQLException ignored) { }
                }
            }, "jodoo-store-invalidation");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            cacheEnabled = false;
            cache.clear();
            revisions.clear();
            if (listen != null) {
                try { listen.close(); } catch (SQLException ignored) { }
            }
        }
    }

    private static Map<String, Object> immutableRow(Map<String, Object> row) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(row));
    }

    /** Deterministic, SQL-safe sequence identifier derived from the model name. */
    private String nativeSequence(String model) {
        if (!cacheEnabled) return null;
        return nativeSeq.computeIfAbsent(model, m -> {
            try {
                byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(m.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder name = new StringBuilder("jodoo_seq_");
                for (int i = 0; i < 12; i++) name.append(Character.forDigit((digest[i] >> 4) & 0xF, 16))
                        .append(Character.forDigit(digest[i] & 0xF, 16));
                String seq = name.toString();
                try (Connection c = pool.borrow(); Statement st = c.createStatement()) {
                    st.execute("CREATE SEQUENCE IF NOT EXISTS " + seq + " MINVALUE 1 START 1");
                }
                try (Connection c = pool.borrow();
                     PreparedStatement ps = c.prepareStatement(
                             "SELECT setval('" + seq + "', GREATEST("
                             + "COALESCE((SELECT last_id FROM jodoo_seq WHERE model=?), 0), "
                             + "COALESCE((SELECT MAX(id) FROM jodoo_record WHERE model=?), 0), "
                             + "COALESCE((SELECT CASE WHEN is_called THEN last_value END FROM " + seq + "), 0)"
                             + "), true)")) {
                    ps.setString(1, m);
                    ps.setString(2, m);
                    ps.executeQuery().close();
                }
                return seq;
            } catch (Exception e) {
                return null;
            }
        });
    }

    private boolean cacheReadable() {
        if (!cacheEnabled) return false;
        JdbcTx tx = active.get();
        return tx == null || !tx.dirty;
    }

    private Map<Integer, Map<String, Object>> cachedModel(String model) {
        return cacheReadable() ? cache.get(model) : null;
    }

    /** Loads the full committed model snapshot on the first cache miss. */
    private Map<Integer, Map<String, Object>> loadModel(String model) {
        Map<Integer, Map<String, Object>> cached = cachedModel(model);
        return cached != null ? cached : getAllOfModel(model);
    }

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
        private boolean dirty;
        private final Set<String> touched = new java.util.HashSet<>();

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
                owner.notifyPending = true;
            } finally {
                close();
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            for (String model : touched) {
                owner.cache.remove(model);
                owner.revisions.keySet().removeIf(k -> k.startsWith(model + "#"));
            }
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
        Map<Integer, Map<String, Object>> cached = cacheEnabled ? loadModel(model) : cachedModel(model);
        if (cached != null) {
            Object canonical = Store.indexKey(value);
            Set<Integer> hits = new LinkedHashSet<>();
            for (Map.Entry<Integer, Map<String, Object>> e : cached.entrySet()) {
                Object v = e.getValue() == null ? null : e.getValue().get(field);
                if (canonical.equals(Store.indexKey(v))) hits.add(e.getKey());
            }
            return hits;
        }
        if (!declaredFields.contains(model + "\0" + field)) return null;
        IndexSql predicate = indexPredicate(field, Store.indexKey(value));
        return predicate == null ? null
                : queryIndex(model, field,
                        "SELECT id FROM jodoo_record WHERE model=?" + predicate.where,
                        withModel(model, predicate.params));
    }

    /** Shared parameterised JSONB predicate for {@code indexLookup} and row fetches. */
    private static IndexSql indexPredicate(String field, Object canonical) {
        if (canonical == Store.NULL_KEY)
            return new IndexSql(" AND (data::jsonb -> ?) IS NULL", List.of(field));
        if (canonical instanceof Double d) {
            // Values.num returns 0 for arbitrary unparseable strings, so d=0 needs a full scan.
            if (!Double.isFinite(d) || d == 0.0) return null;
            String where = " AND ("
                    + "(jsonb_typeof(data::jsonb -> ?) = 'number' "
                    + "AND (data::jsonb ->> ?)::double precision = ?) OR "
                    + "(jsonb_typeof(data::jsonb -> ?) = 'boolean' "
                    + "AND CASE WHEN (data::jsonb ->> ?) = 'true' THEN 1.0 ELSE 0.0 END = ?) OR "
                    + "(jsonb_typeof(data::jsonb -> ?) = 'string' "
                    + "AND (data::jsonb ->> ?) ~ ? "
                    + "AND regexp_replace(data::jsonb ->> ?, '[dDfF]$', '')::double precision = ?)"
                    + ")";
            return new IndexSql(where, List.of(field, field, d,
                    field, field, d, field, field, NUMERIC_PATTERN, field, d));
        }
        return new IndexSql(" AND jsonb_typeof(data::jsonb -> ?) = 'string' "
                + "AND data::jsonb ->> ? = ?",
                List.of(field, field, canonical.toString()));
    }

    private static List<Object> withModel(String model, List<Object> params) {
        List<Object> out = new ArrayList<>(params.size() + 1);
        out.add(model);
        out.addAll(params);
        return out;
    }

    private record IndexSql(String where, List<Object> params) {}

    @Override
    public synchronized Map<Integer, Map<String, Object>> getAllOfModel(String model) {
        Map<Integer, Map<String, Object>> cached = cachedModel(model);
        if (cached != null) return cached;
        Map<Integer, Map<String, Object>> loaded =
                queryRows("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id",
                        List.of(model));
        if (cacheReadable()) {
            Map<Integer, Map<String, Object>> snapshot = new LinkedHashMap<>(loaded.size() * 2);
            loaded.forEach((id, row) -> snapshot.put(id, immutableRow(row)));
            cache.put(model, Collections.unmodifiableMap(snapshot));
            return snapshot;
        }
        return loaded;
    }

    /**
     * Batched variant of {@link #indexLookup} for multi-id cascade checks: one
     * parameterised SQL statement per chunk instead of one statement per id.
     */
    @Override
    public Set<Integer> indexLookupAny(String model, String field, Collection<Object> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Map<Integer, Map<String, Object>> cached = cacheEnabled ? loadModel(model) : cachedModel(model);
        if (cached != null) {
            Set<Integer> hits = new LinkedHashSet<>();
            for (Map.Entry<Integer, Map<String, Object>> e : cached.entrySet()) {
                Object v = e.getValue() == null ? null : e.getValue().get(field);
                for (Object key : values)
                    if (Store.indexKey(v).equals(Store.indexKey(key))) {
                        hits.add(e.getKey());
                        break;
                    }
            }
            return hits;
        }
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
            "^\\s*[-+]?([0-9]*\\.?[0-9]+([eE][-+]?[0-9]+)?[dDfF]?|NaN|Infinity)\\s*$";
    private static final String NUMERIC_PATTERN = NUMERIC_REGEX;

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object v = params.get(i);
            if (v instanceof Number n) ps.setDouble(i + 1, n.doubleValue());
            else ps.setString(i + 1, String.valueOf(v));
        }
    }

    private Set<Integer> queryIndex(String model, String field, String sql, List<Object> params) {
        Set<Integer> ids = new LinkedHashSet<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) ids.add(rs.getInt(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("indexLookup " + model + "." + field, e);
        }
        return ids;
    }

    /** Exact parameterised JSONB predicate for count pushdown, or null when widening is needed. */
    private static String candidateWhere(CandidateSpec spec, List<Object> params) {
        if (spec == null || !spec.exact()) return null;
        List<String> branchSql = new ArrayList<>();
        for (List<Store.Leaf> branch : spec.branches()) {
            StringBuilder conjuncts = new StringBuilder();
            List<Object> branchParams = new ArrayList<>();
            for (Store.Leaf leaf : branch) {
                PredicateSql p = leafPredicate(leaf);
                if (p == null) return null;
                if (conjuncts.length() > 0) conjuncts.append(" AND ");
                conjuncts.append(p.where);
                branchParams.addAll(p.params);
            }
            if (conjuncts.length() > 0) {
                branchSql.add("(" + conjuncts + ")");
                params.addAll(branchParams);
            }
        }
        StringBuilder where = new StringBuilder(" AND (1=1 /*cand*/)");
        if (branchSql.size() == 1) where.append(" AND ").append(branchSql.get(0));
        else if (branchSql.size() > 1)
            where.append(" AND (").append(String.join(" OR ", branchSql)).append(")");
        return where.toString();
    }

    /** Counts exact candidate matches in one parameterised SQL statement. */
    @Override
    public Integer countCandidates(String model, CandidateSpec spec) {
        if (spec == null || !spec.exact() || cachedModel(model) != null) return null;
        List<Object> params = new ArrayList<>();
        params.add(model);
        String where = candidateWhere(spec, params);
        if (where == null) return null;
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT COUNT(*) FROM jodoo_record WHERE model=?" + where)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("countCandidates " + model, e);
        }
    }

    /**
     * Pushes a top-level AND prefix domain into one parameterised SQL statement,
     * optionally with ORDER BY and LIMIT/OFFSET when the SQL predicate and ordering
     * are exact. Every predicate is a bound-parameter JSONB expression matching
     * {@link Store#indexKey} and {@code Domain.eq}/{@code Domain.cmp}; no user
     * value or field name is ever concatenated into SQL.
     */
    @Override
    public List<Integer> candidateIds(String model, CandidateSpec spec,
                                      List<OrderBy> order, Integer limit, Integer offset) {
        if (spec == null) return null;
        if (cachedModel(model) != null) return null;
        StringBuilder sql = new StringBuilder(
                "SELECT id FROM jodoo_record WHERE model=? AND (1=1 /*cand*/)");
        List<Object> params = new ArrayList<>();
        params.add(model);
        boolean exactSql = spec.exact();
        List<String> branchSql = new ArrayList<>();
        for (List<Store.Leaf> branch : spec.branches()) {
            StringBuilder conjuncts = new StringBuilder();
            List<Object> branchParams = new ArrayList<>();
            boolean sound = true;
            for (Store.Leaf leaf : branch) {
                PredicateSql p = leafPredicate(leaf);
                if (p == null) { sound = false; break; }
                if (conjuncts.length() > 0) conjuncts.append(" AND ");
                conjuncts.append(p.where);
                branchParams.addAll(p.params);
            }
            if (!sound) {
                exactSql = false;
                branchSql.clear();
                break;
            }
            if (conjuncts.length() > 0) {
                branchSql.add("(" + conjuncts + ")");
                params.addAll(branchParams);
            }
        }
        if (branchSql.size() == 1) sql.append(" AND ").append(branchSql.get(0));
        else if (branchSql.size() > 1)
            sql.append(" AND (").append(String.join(" OR ", branchSql)).append(")");
        StringBuilder orderSql = new StringBuilder();
        List<Object> orderParams = new ArrayList<>();
        boolean exactOrder = true;
        if (order != null) {
            for (Store.OrderBy term : order) {
                if (!validField(term.field())) return null;
                String clause = orderClause(term, orderParams);
                if (clause == null) { exactOrder = false; break; }
                orderSql.append(orderSql.length() == 0 ? " ORDER BY " : ", ").append(clause);
            }
        }
        if (exactOrder) {
            orderSql.append(orderSql.length() == 0 ? " ORDER BY id ASC" : ", id ASC");
            sql.append(orderSql);
        }
        if (limit != null && exactSql && exactOrder) {
            sql.append(" LIMIT ?");
            params.addAll(orderParams);
            params.add(limit);
            if (offset != null && offset > 0) {
                sql.append(" OFFSET ?");
                params.add(offset);
            }
        } else {
            params.addAll(orderParams);
        }
        List<Integer> out = new ArrayList<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(sql.toString())) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(rs.getInt(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("candidateIds " + model, e);
        }
        return out;
    }

    private static boolean validField(String field) {
        return field != null && field.matches("[a-z_][a-z0-9_]*");
    }

    /**
     * Pushes a read_group aggregation over an exact candidate specification into
     * one parameterised SQL GROUP BY statement. Group field names and aggregate
     * field names are bound parameters; missing and JSON null values collapse to
     * one null group key through the CASE expression, and {@code MIN(id)} keeps
     * the ascending-id group order used by the Java fallback.
     */
    @Override
    public List<Store.GroupRow> groupCandidates(String model, CandidateSpec spec,
                                                List<String> groupFields,
                                                List<String> aggregates) {
        if (spec == null || !spec.exact() || cachedModel(model) != null) return null;
        if (groupFields == null || aggregates == null) return null;
        for (String g : groupFields) if (!validField(g)) return null;
        List<Object> params = new ArrayList<>();
        List<String> items = new ArrayList<>();
        items.add("/*agg:first*/ MIN(id)");
        for (String g : groupFields) {
            items.add("/*agg:g*/ (CASE WHEN (data::jsonb -> ?) IS NULL "
                    + "OR jsonb_typeof(data::jsonb -> ?) = 'null' THEN NULL "
                    + "ELSE (data::jsonb -> ?) END)");
            params.add(g); params.add(g); params.add(g);
        }
        items.add("/*agg:rows*/ COUNT(*)");
        List<String> aggKeys = new ArrayList<>();
        for (String a : aggregates) {
            int colon = a == null ? -1 : a.lastIndexOf(':');
            if (colon <= 0 || colon == a.length() - 1) return null;
            String field = a.substring(0, colon);
            String op = a.substring(colon + 1);
            if (!validField(field)) return null;
            String built = groupAggregateSql(field, op, params);
            if (built == null) return null;
            aggKeys.add(field + ":" + op);
            items.add(built);
        }
        params.add(model);
        String where = candidateWhere(spec, params);
        if (where == null) return null;
        StringBuilder sql = new StringBuilder("SELECT ").append(String.join(", ", items))
                .append(" FROM jodoo_record WHERE model=?").append(where);
        if (!groupFields.isEmpty()) {
            sql.append(" GROUP BY ");
            for (int i = 0; i < groupFields.size(); i++) {
                if (i > 0) sql.append(", ");
                sql.append(i + 2);
            }
        }
        List<Store.GroupRow> out = new ArrayList<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(sql.toString())) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int col = 1;
                    String firstText = rs.getString(col++);
                    if (firstText == null) continue; // ungrouped aggregate over no rows
                    int firstId = Integer.parseInt(firstText);
                    List<Object> keys = new ArrayList<>();
                    for (int i = 0; i < groupFields.size(); i++) {
                        String text = rs.getString(col++);
                        keys.add(text == null ? null : Json.parse(text));
                    }
                    int count = Integer.parseInt(rs.getString(col++));
                    Map<String, Object> aggs = new LinkedHashMap<>();
                    for (String key : aggKeys) {
                        String text = rs.getString(col++);
                        String op = key.substring(key.lastIndexOf(':') + 1);
                        Object value;
                        if (text == null) value = null;
                        else if ("count".equals(op)) value = Integer.valueOf(text);
                        else value = Double.valueOf(text);
                        aggs.put(key, value);
                    }
                    out.add(new Store.GroupRow(keys, firstId, count, aggs));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("groupCandidates " + model, e);
        }
        return out;
    }

    /** Null-guard expression for aggregate inputs; consumes two bound field params. */
    private static String nonNullSql(String field, List<Object> params) {
        params.add(field);
        params.add(field);
        return "((data::jsonb -> ?) IS NULL OR jsonb_typeof(data::jsonb -> ?) = 'null')";
    }

    /** One parameterised aggregate select item for {@code groupCandidates}. */
    private static String groupAggregateSql(String field, String op, List<Object> params) {
        return switch (op) {
            case "count" -> "/*agg:count*/ COUNT(CASE WHEN " + nonNullSql(field, params)
                    + " THEN NULL ELSE 1 END)";
            case "sum" -> "/*agg:sum*/ COALESCE(SUM(CASE WHEN " + nonNullSql(field, params)
                    + " THEN 0.0 ELSE " + numExprSql(field, params, "data::jsonb")
                    + " END), 0.0)";
            case "avg" -> "/*agg:avg*/ COALESCE(SUM(CASE WHEN " + nonNullSql(field, params)
                    + " THEN 0.0 ELSE " + numExprSql(field, params, "data::jsonb")
                    + " END) / NULLIF(COUNT(CASE WHEN " + nonNullSql(field, params)
                    + " THEN NULL ELSE 1 END), 0), 0.0)";
            case "min" -> "/*agg:min*/ MIN(CASE WHEN " + nonNullSql(field, params)
                    + " THEN NULL ELSE " + numExprSql(field, params, "data::jsonb") + " END)";
            case "max" -> "/*agg:max*/ MAX(CASE WHEN " + nonNullSql(field, params)
                    + " THEN NULL ELSE " + numExprSql(field, params, "data::jsonb") + " END)";
            default -> null;
        };
    }

    private static String orderClause(Store.OrderBy term, List<Object> params) {
        if ("id".equals(term.field()) && term.path().isEmpty())
            return "id " + (term.desc() ? "DESC" : "ASC");
        String dir = term.desc() ? "DESC" : "ASC";
        if (!term.path().isEmpty()) return dotPathOrderClause(term, params);
        if (term.numeric()) {
            params.add(term.field());
            String expr = numExprSql(term.field(), params, "data::jsonb");
            return "(CASE WHEN (data::jsonb -> ?) IS NULL THEN NULL ELSE "
                    + expr + " END) " + dir + " NULLS LAST";
        }
        params.add(term.field());
        return "(data::jsonb ->> ?) COLLATE \"C\" " + dir + " NULLS LAST";
    }

    /**
     * Correlated scalar subquery ordering over stored {@code many2one} hops.
     * All comodel names, hop names and leaf field names are bound parameters.
     */
    private static String dotPathOrderClause(Store.OrderBy term, List<Object> params) {
        List<String> path = term.path();
        List<String> comodels = term.comodels();
        if (path.isEmpty() || path.size() > Store.MAX_DOT_HOPS
                || comodels == null || comodels.size() != path.size()
                || !validField(term.field())) return null;
        for (String hop : path) if (!validField(hop)) return null;
        for (String model : comodels)
            if (model == null || !model.matches("[a-z][a-z0-9_.]*")) return null;
        String finalCol = "r" + path.size() + ".data::jsonb";
        StringBuilder sql = new StringBuilder("(SELECT ");
        if (term.numeric()) {
            params.add(term.field());
            sql.append("(CASE WHEN (").append(finalCol).append(" -> ?) IS NULL THEN NULL ELSE ");
            sql.append(numExprSql(term.field(), params, finalCol)).append(" END)");
        } else {
            params.add(term.field());
            sql.append('(').append(finalCol).append(" ->> ?)");
        }
        sql.append(" FROM jodoo_record r1");
        for (int i = 1; i < path.size(); i++) sql.append(", jodoo_record r").append(i + 1);
        sql.append(" WHERE ");
        String prevCol = "data::jsonb";
        for (int i = 0; i < path.size(); i++) {
            String alias = "r" + (i + 1);
            if (i > 0) sql.append(" AND ");
            sql.append(alias).append(".model = ? AND ").append(alias)
                    .append(".id::text = (").append(prevCol).append(" ->> ?)");
            params.add(comodels.get(i));
            params.add(path.get(i));
            prevCol = alias + ".data::jsonb";
        }
        sql.append(')');
        if (!term.numeric()) sql.append(" COLLATE \"C\"");
        return sql.append(' ').append(term.desc() ? "DESC" : "ASC").append(" NULLS LAST").toString();
    }

    private static PredicateSql leafPredicate(Store.Leaf leaf) {
        if (leaf.path() != null && !leaf.path().isEmpty()) return dotPathPredicate(leaf);
        String field = leaf.field();
        if (!validField(field)) return null;
        if ("geo_bbox".equals(leaf.op())) {
            return geoBboxPredicate(field, leaf.expected());
        }
        return leafPredicate(field, leaf.op(), leaf.expected(), "data::jsonb");
    }

    /**
     * Correlated EXISTS subqueries over stored many2one hops. Parameters are all
     * bound; no model, field or user value is concatenated into SQL.
     */
    private static PredicateSql dotPathPredicate(Store.Leaf leaf) {
        List<String> path = leaf.path();
        List<String> comodels = leaf.comodels();
        if (path.isEmpty() || path.size() > Store.MAX_DOT_HOPS
                || comodels == null || comodels.size() != path.size())
            return null;
        if (!validField(leaf.field())) return null;
        for (String hop : path) if (!validField(hop)) return null;
        for (String model : comodels)
            if (model == null || !model.matches("[a-z][a-z0-9_.]*")) return null;
        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>();
        String col = "data::jsonb";
        for (int i = 0; i < path.size(); i++) {
            String alias = "r" + (i + 1);
            where.append("EXISTS (SELECT 1 FROM jodoo_record ").append(alias)
                    .append(" WHERE ").append(alias).append(".model = ? AND ")
                    .append(alias).append(".id::text = (").append(col).append(" ->> ?) AND ");
            params.add(comodels.get(i));
            params.add(path.get(i));
            col = alias + ".data::jsonb";
        }
        PredicateSql inner = leafPredicate(leaf.field(), leaf.op(), leaf.expected(), col);
        if (inner == null) return null;
        where.append(inner.where());
        for (int i = 0; i < path.size(); i++) where.append(')');
        params.addAll(inner.params());
        return new PredicateSql(where.toString(), params);
    }

    private static PredicateSql geoBboxPredicate(String field, Object expected) {
        jodoo.core.geo.GeoGeometry.Bbox b = jodoo.core.geo.GeoGeometry.Bbox.from(expected);
        String p = field + "__";
        String where = "((data::jsonb -> ?) IS NULL OR ("
                + "(data::jsonb ->> ?)::double precision <= ? AND "
                + "(data::jsonb ->> ?)::double precision <= ? AND "
                + "(data::jsonb ->> ?)::double precision >= ? AND "
                + "(data::jsonb ->> ?)::double precision >= ?))";
        List<Object> params = new ArrayList<>();
        params.add(p + "minx");
        params.add(p + "minx"); params.add(b.maxX());
        params.add(p + "miny"); params.add(b.maxY());
        params.add(p + "maxx"); params.add(b.minX());
        params.add(p + "maxy"); params.add(b.minY());
        return new PredicateSql(where, params);
    }

    /** Compiles a scalar candidate leaf against the given JSONB column expression. */
    private static PredicateSql leafPredicate(String field, String op,
                                              Object expected, String col) {
        if ("always".equals(op)) return new PredicateSql("1=1", List.of());
        if ("=".equals(op) || "==".equals(op)) {
            return eqSql(field, Store.indexKey(expected), col);
        }
        if ("!=".equals(op) || "<>".equals(op)) {
            PredicateSql eq = eqSql(field, Store.indexKey(expected), col);
            return eq == null ? null : new PredicateSql("NOT (" + eq.where + ")", eq.params);
        }
        if ("in".equals(op) || "not in".equals(op)) {
            Collection<?> vals = expected instanceof Collection<?> c ? c : List.of(expected);
            Set<Object> canonical = new LinkedHashSet<>();
            for (Object v : vals) canonical.add(Store.indexKey(v));
            StringBuilder where = new StringBuilder("(");
            List<Object> params = new ArrayList<>();
            boolean first = true;
            for (Object key : canonical) {
                PredicateSql eq = eqSql(field, key, col);
                if (eq == null) return null;
                if (!first) where.append(" OR ");
                first = false;
                where.append(eq.where);
                params.addAll(eq.params);
            }
            where.append(')');
            if ("not in".equals(op)) return new PredicateSql("NOT " + where, params);
            return new PredicateSql(where.toString(), params);
        }
        if (">".equals(op) || ">=".equals(op) || "<".equals(op) || "<=".equals(op)) {
            if (!(expected instanceof Number n) || !Double.isFinite(n.doubleValue())) return null;
            List<Object> params = new ArrayList<>();
            params.add(field);
            String expr = numExprSql(field, params, col);
            params.add(n.doubleValue());
            return new PredicateSql("((" + col + " -> ?) IS NOT NULL AND ("
                    + expr + " " + op + " ?))", params);
        }
        if ("startswith".equals(op)) {
            if (!(expected instanceof CharSequence raw)) return null;
            String anchor = raw.toString();
            if (anchor.isEmpty() || anchor.length() > 512) return null;
            StringBuilder sqlPattern = new StringBuilder();
            for (int i = 0; i < anchor.length(); i++) {
                char c = anchor.charAt(i);
                if (c == '!') sqlPattern.append("!!");
                else if (c == '%') sqlPattern.append("!%");
                else if (c == '_') sqlPattern.append("!_");
                else sqlPattern.append(c);
            }
            sqlPattern.append('%');
            List<Object> params = new ArrayList<>();
            params.add(field);
            params.add(sqlPattern.toString());
            return new PredicateSql(col + " ->> ? LIKE ? ESCAPE '!'", params);
        }
        if ("like".equals(op) || "ilike".equals(op)
                || "not like".equals(op) || "not ilike".equals(op)) {
            if (!(expected instanceof CharSequence raw)) return null;
            boolean insensitive = op.contains("ilike");
            boolean negated = op.startsWith("not ");
            String pat = insensitive ? raw.toString().toLowerCase(Locale.ROOT) : raw.toString();
            if (pat.length() > 512) return null;
            boolean wildcards = pat.contains("%") || pat.contains("_");
            StringBuilder sqlPattern = new StringBuilder();
            if (!wildcards) sqlPattern.append('%');
            for (int i = 0; i < pat.length(); i++) {
                char c = pat.charAt(i);
                if (wildcards && (c == '%' || c == '_')) sqlPattern.append(c);
                else if (c == '!') sqlPattern.append("!!");
                else if (c == '%') sqlPattern.append("!%");
                else if (c == '_') sqlPattern.append("!_");
                else sqlPattern.append(c);
            }
            if (!wildcards) sqlPattern.append('%');
            String textExpr = insensitive ? "LOWER(" + col + " ->> ?)" : col + " ->> ?";
            List<Object> params = new ArrayList<>();
            params.add(field);
            if (!negated) {
                params.add(sqlPattern.toString());
                return new PredicateSql(textExpr + " LIKE ? ESCAPE '!'", params);
            }
            params.add(field);
            params.add(sqlPattern.toString());
            return new PredicateSql("(" + textExpr + " IS NULL OR "
                    + textExpr + " NOT LIKE ? ESCAPE '!')", params);
        }
        return null;
    }

    /** Exact SQL counterpart of {@code Domain.eq} for canonical keys. */
    private static PredicateSql eqSql(String field, Object canonical, String col) {
        if (canonical == Store.NULL_KEY) return new PredicateSql("1=0", List.of());
        if (canonical instanceof Double d) {
            if (!Double.isFinite(d)) return null;
            List<Object> params = new ArrayList<>();
            String expr = numberEqSql(field, d, params, col);
            return new PredicateSql("(" + expr + ")", params);
        }
        List<Object> params = new ArrayList<>();
        String stringEq = "(jsonb_typeof(" + col + " -> ?) = 'string' "
                + "AND " + col + " ->> ? = ?)";
        params.add(field); params.add(field); params.add(canonical.toString());
        String zeroEq = numberEqSql(field, 0.0, params, col);
        return new PredicateSql("(" + stringEq + " OR " + zeroEq + ")", params);
    }

    private static String numberEqSql(String field, double d, List<Object> params, String col) {
        params.add(field); params.add(field); params.add(d);
        params.add(field); params.add(field); params.add(d);
        params.add(field); params.add(field); params.add(NUMERIC_PATTERN);
        params.add(field); params.add(d);
        return "((jsonb_typeof(" + col + " -> ?) = 'number' "
                + "AND (" + col + " ->> ?)::double precision = ?) OR "
                + "(jsonb_typeof(" + col + " -> ?) = 'boolean' "
                + "AND CASE WHEN (" + col + " ->> ?) = 'true' THEN 1.0 ELSE 0.0 END = ?) OR "
                + "(jsonb_typeof(" + col + " -> ?) = 'string' "
                + "AND (" + col + " ->> ?) ~ ? "
                + "AND regexp_replace(" + col + " ->> ?, '[dDfF]$', '')::double precision = ?))";
    }

    /** SQL counterpart of {@code Values.num} for scalar JSON values. */
    private static String numExprSql(String field, List<Object> params, String col) {
        params.add(field);
        params.add(field);
        params.add(field);
        params.add(field);
        params.add(NUMERIC_PATTERN);
        params.add(field);
        return "(CASE jsonb_typeof(" + col + " -> ?) "
                + "WHEN 'number' THEN (" + col + " ->> ?)::double precision "
                + "WHEN 'boolean' THEN CASE WHEN (" + col + " ->> ?) = 'true' THEN 1.0 ELSE 0.0 END "
                + "WHEN 'string' THEN CASE WHEN (" + col + " ->> ?) ~ ? "
                + "THEN regexp_replace(" + col + " ->> ?, '[dDfF]$', '')::double precision "
                + "ELSE 0.0 END ELSE 0.0 END)";
    }

    private record PredicateSql(String where, List<Object> params) {}

    private Map<Integer, Map<String, Object>> queryRows(String sql, List<Object> params) {
        Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next())
                    out.put(rs.getInt(1), new LinkedHashMap<>(Json.object(rs.getString(2))));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("queryRows " + sql, e);
        }
        return out;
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
            st.execute("CREATE TABLE IF NOT EXISTS jodoo_named_seq ("
                    + "name VARCHAR(255) NOT NULL PRIMARY KEY, last_value BIGINT NOT NULL)");
            try {
                st.execute("DROP TRIGGER IF EXISTS jodoo_record_change ON jodoo_record");
            } catch (SQLException ignored) {
                // Non-PostgreSQL drivers have no LISTEN/NOTIFY; reads bypass the cache.
            }
        } catch (SQLException e) {
            throw new IllegalStateException("failed to initialize jodoo schema", e);
        }
    }

    @Override
    public synchronized Map<String, Object> get(String model, int id) {
        Map<Integer, Map<String, Object>> cached = cacheEnabled ? loadModel(model) : null;
        if (cached != null) return cached.get(id);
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
        Map<Integer, Map<String, Object>> cached = cacheEnabled ? loadModel(model) : null;
        if (cached != null) {
            Map<Integer, Map<String, Object>> out = new LinkedHashMap<>();
            for (int id : ids) out.put(id, cached.get(id));
            return out;
        }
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
    public synchronized boolean uniqueConflict(String model, Map<String, Object> key, int excludeId) {
        Map<Integer, Map<String, Object>> rows =
                queryRows("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id",
                        List.of(model));
        for (Map.Entry<Integer, Map<String, Object>> e : rows.entrySet()) {
            if (e.getKey() == excludeId) continue;
            Map<String, Object> row = e.getValue();
            boolean match = true;
            for (Map.Entry<String, Object> k : key.entrySet()) {
                if (!Store.sameUniqueValue(row.get(k.getKey()), k.getValue())) {
                    match = false;
                    break;
                }
            }
            if (match) return true;
        }
        return false;
    }

    @Override
    public UniqueLock lockUnique(String model, String constraint) {
        long key = advisoryKey(model, constraint);
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            ps.setLong(1, key);
            ps.executeQuery().close();
            return () -> {};
        } catch (SQLException e) {
            throw new IllegalStateException("lockUnique " + model + "." + constraint, e);
        }
    }

    /** Stable 64-bit FNV-1a key for PostgreSQL transaction-scoped advisory locks. */
    private static long advisoryKey(String model, String constraint) {
        String text = model + "\0" + constraint;
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    @Override
    public boolean transactionSnapshots() { return true; }

    /** Batch revision lookup using the active transaction connection when one is pinned. */
    @Override
    public synchronized Map<Integer, Long> revisions(String model, Collection<Integer> ids) {
        Map<Integer, Long> out = new LinkedHashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        List<Integer> missing = new ArrayList<>();
        if (cacheReadable()) {
            boolean complete = true;
            for (int id : ids) {
                Long known = revisions.get(revKey(model, id));
                if (known == null) { complete = false; break; }
                out.put(id, known);
            }
            if (complete) return out;
            out.clear();
        }
        for (int id : ids) if (!out.containsKey(id)) missing.add(id);
        try {
            for (int start = 0; start < missing.size(); start += BATCH_SIZE) {
                List<Integer> chunk = missing.subList(start, Math.min(missing.size(), start + BATCH_SIZE));
                StringBuilder sql = new StringBuilder(
                        "SELECT id, rev FROM jodoo_record WHERE model=? AND id IN (");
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
                        while (rs.next()) {
                            int id = rs.getInt(1);
                            long rev = rs.getLong(2);
                            out.put(id, rev);
                            if (cacheReadable()) revisions.put(revKey(model, id), rev);
                        }
                    }
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("revisions " + model, e);
        }
    }

    /**
     * Acquires PostgreSQL {@code FOR UPDATE} row locks inside the pinned
     * transaction and returns the revisions observed under those locks.
     */
    @Override
    public Map<Integer, Long> lockIds(String model, Collection<Integer> ids, boolean nowait)
            throws Exception {
        if (model == null || model.isBlank() || ids == null || ids.isEmpty()
                || ids.size() > MAX_LOCK_IDS)
            throw new IllegalArgumentException("invalid lockIds model or ids");
        JdbcTx tx = active.get();
        if (tx == null) throw new IllegalStateException("row locks require an active transaction");
        String product = tx.view().getMetaData().getDatabaseProductName();
        if (product == null || !product.toLowerCase(Locale.ROOT).contains("postgresql")) return null;
        List<Integer> sorted = new ArrayList<>(ids);
        sorted.sort(Integer::compareTo);
        StringBuilder sql = new StringBuilder(
                "SELECT id, rev FROM jodoo_record WHERE model=? AND id IN (");
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) sql.append(',');
            sql.append('?');
        }
        sql.append(") ORDER BY id FOR UPDATE");
        if (nowait) sql.append(" NOWAIT");
        Map<Integer, Long> out = new LinkedHashMap<>();
        try (PreparedStatement ps = tx.view().prepareStatement(sql.toString())) {
            ps.setString(1, model);
            for (int i = 0; i < sorted.size(); i++) ps.setInt(i + 2, sorted.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getInt(1), rs.getLong(2));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("lockIds " + model, e);
        }
        tx.dirty = true;
        tx.touched.add(model);
        return out;
    }

    @Override
    public synchronized long revision(String model, int id) {
        if (cacheReadable()) {
            Long known = revisions.get(revKey(model, id));
            if (known != null) return known;
        }
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT rev FROM jodoo_record WHERE model=? AND id=?")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                long rev = rs.next() ? rs.getLong(1) : 0L;
                if (cacheReadable()) revisions.put(revKey(model, id), rev);
                return rev;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("revision " + model + "#" + id, e);
        }
    }

    @Override
    public synchronized long putIfRevision(String model, int id, long expected,
                                           Map<String, Object> row) {
        if (expected < 0) return -1L;
        invalidate(model);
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
                        if (!rs.next()) {
                            revisions.remove(revKey(model, id));
                            return -1L;
                        }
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
                        if (!rs.next()) {
                            revisions.remove(revKey(model, id));
                            return -1L;
                        }
                        rev = rs.getLong(1);
                    }
                }
            }
            advanceSequence(c, model, id);
            revisions.put(revKey(model, id), rev);
            scheduleNotify();
            return rev;
        } catch (SQLException e) {
            throw new IllegalStateException("putIfRevision " + model + "#" + id, e);
        }
    }

    /** Deletes a batch in one statement without fetching row snapshots. */
    @Override
    public synchronized void deleteBatch(String model, Collection<Integer> ids) {
        if (ids == null || ids.isEmpty()) return;
        invalidate(model);
        for (int id : ids) revisions.remove(revKey(model, id));
        try {
            List<Integer> all = new ArrayList<>(ids);
            for (int start = 0; start < all.size(); start += BATCH_SIZE) {
                List<Integer> chunk = all.subList(start, Math.min(all.size(), start + BATCH_SIZE));
                StringBuilder sql = new StringBuilder(
                        "DELETE FROM jodoo_record WHERE model=? AND id IN (");
                for (int i = 0; i < chunk.size(); i++) {
                    if (i > 0) sql.append(',');
                    sql.append('?');
                }
                sql.append(')');
                try (Connection c = borrow();
                     PreparedStatement ps = c.prepareStatement(sql.toString())) {
                    ps.setString(1, model);
                    for (int i = 0; i < chunk.size(); i++) ps.setInt(i + 2, chunk.get(i));
                    ps.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("deleteBatch " + model, e);
        }
        scheduleNotify();
    }

    /** Applies a batch of conditional updates in one statement per chunk. */
    @Override
    public synchronized Map<Integer, Long> putAllIfRevision(String model,
                                                            Map<Integer, Long> expected,
                                                            Map<Integer, Map<String, Object>> rows) {
        invalidate(model);
        Map<Integer, Long> out = new LinkedHashMap<>();
        List<Integer> existing = new ArrayList<>();
        for (Map.Entry<Integer, Map<String, Object>> e : rows.entrySet()) {
            long exp = expected.getOrDefault(e.getKey(), 0L);
            if (exp > 0) existing.add(e.getKey());
            else out.put(e.getKey(), putIfRevision(model, e.getKey(), exp, e.getValue()));
        }
        int chunkSize = 125;
        for (int start = 0; start < existing.size(); start += chunkSize) {
            List<Integer> chunk = existing.subList(start, Math.min(existing.size(), start + chunkSize));
            StringBuilder sql = new StringBuilder(
                    "UPDATE jodoo_record AS r SET data=v.data, rev=r.rev+1 FROM (VALUES ");
            for (int i = 0; i < chunk.size(); i++) {
                if (i > 0) sql.append(',');
                sql.append("(?,?,?,?)");
            }
            sql.append(") AS v(id,data,rev) WHERE r.model=? AND r.id=v.id AND r.rev=v.rev "
                    + "RETURNING r.id, r.rev");
            try (Connection c = borrow();
                 PreparedStatement ps = c.prepareStatement(sql.toString())) {
                int p = 1;
                for (int id : chunk) {
                    ps.setInt(p++, id);
                    ps.setString(p++, Json.stringify(rows.get(id)));
                    ps.setLong(p++, expected.get(id));
                    ps.setLong(p++, expected.get(id));
                }
                ps.setString(p++, model);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int id = rs.getInt(1);
                        long rev = rs.getLong(2);
                        out.put(id, rev);
                        revisions.put(revKey(model, id), rev);
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException("putAllIfRevision " + model, e);
            }
            for (int id : chunk) out.putIfAbsent(id, -1L);
        }
        scheduleNotify();
        return out;
    }

    @Override
    public synchronized void put(String model, int id, Map<String, Object> row) {
        invalidate(model);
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
            revisions.merge(revKey(model, id), 1L, Long::sum);
            scheduleNotify();
        } catch (SQLException e) {
            throw new IllegalStateException("put " + model + "#" + id, e);
        }
    }

    /** Mirrors MemoryStore.put by keeping the sequence above any explicit id, atomically. */
    private void advanceSequence(Connection c, String model, int id) throws SQLException {
        String seq = nativeSequence(model);
        if (seq != null) {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT setval('" + seq + "', GREATEST(?, "
                            + "COALESCE((SELECT CASE WHEN is_called THEN last_value END FROM " + seq + "), 0)), true)")) {
                ps.setInt(1, id);
                ps.executeQuery().close();
            }
            return;
        }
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
        String seq = nativeSequence(model);
        if (seq != null) {
            try (Connection c = pool.borrow();
                 PreparedStatement ps = c.prepareStatement("SELECT nextval('" + seq + "')");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next())
                    throw new IllegalStateException("nextId " + model + ": no sequence value returned");
                return rs.getInt(1);
            } catch (SQLException e) {
                throw new IllegalStateException("nextId " + model, e);
            }
        }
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

    /** Atomically allocates a named sequence block on a dedicated auto-commit connection. */
    @Override
    public synchronized long nextSequence(String name, int increment) {
        if (increment < 1) throw new IllegalArgumentException("sequence increment must be >= 1");
        try (Connection c = pool.borrow();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO jodoo_named_seq (name, last_value) VALUES (?, ?) "
                             + "ON CONFLICT (name) DO UPDATE SET last_value = "
                             + "jodoo_named_seq.last_value + excluded.last_value RETURNING last_value")) {
            ps.setString(1, name);
            ps.setInt(2, increment);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next())
                    throw new IllegalStateException("nextSequence " + name + ": no value returned");
                return rs.getLong(1) - increment + 1;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("nextSequence " + name, e);
        }
    }

    /** Allocates the sequence id and inserts the row in one atomic statement. */
    @Override
    public synchronized int insertNew(String model, Map<String, Object> row) {
        invalidate(model);
        String json = Json.stringify(row);
        String seq = nativeSequence(model);
        if (seq != null) {
            try (Connection c = borrow();
                 PreparedStatement ps = c.prepareStatement(
                         "WITH id AS (SELECT nextval('" + seq + "') AS id) "
                         + "INSERT INTO jodoo_record (model, id, data, rev) "
                         + "SELECT ?, id.id, "
                         + "(jsonb_set(?::jsonb, '{id}', to_jsonb(id.id)))::text, 1 "
                         + "FROM id RETURNING id")) {
                ps.setString(1, model);
                ps.setString(2, json);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next())
                        throw new IllegalStateException("insertNew " + model + ": no id returned");
                    int id = rs.getInt(1);
                    row.put("id", id);
                    revisions.put(revKey(model, id), 1L);
                    scheduleNotify();
                    return id;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("insertNew " + model, e);
            }
        }
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "WITH seq AS ("
                     + "INSERT INTO jodoo_seq (model, last_id) VALUES (?, 1) "
                     + "ON CONFLICT (model) DO UPDATE SET last_id = jodoo_seq.last_id + 1 "
                     + "RETURNING last_id) "
                     + "INSERT INTO jodoo_record (model, id, data, rev) "
                     + "SELECT ?, seq.last_id, "
                     + "(jsonb_set(?::jsonb, '{id}', to_jsonb(seq.last_id)))::text, 1 "
                     + "FROM seq RETURNING id")) {
            ps.setString(1, model);
            ps.setString(2, model);
            ps.setString(3, json);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next())
                    throw new IllegalStateException("insertNew " + model + ": no id returned");
                int id = rs.getInt(1);
                row.put("id", id);
                revisions.put(revKey(model, id), 1L);
                return id;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("insertNew " + model, e);
        }
    }

    @Override
    public synchronized List<Integer> ids(String model) {
        Map<Integer, Map<String, Object>> cached = cacheEnabled ? loadModel(model) : cachedModel(model);
        if (cached != null) return new ArrayList<>(cached.keySet());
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
        invalidate(model);
        revisions.remove(revKey(model, id));
        try (Connection c = borrow();
             PreparedStatement ps = c.prepareStatement(
                     "DELETE FROM jodoo_record WHERE model=? AND id=?")) {
            ps.setString(1, model);
            ps.setInt(2, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("delete " + model + "#" + id, e);
        }
        scheduleNotify();
    }

    /** Deletes a batch in one statement and returns the old rows for undo replay. */
    @Override
    public synchronized Map<Integer, Map<String, Object>> deleteAll(String model,
                                                                   Collection<Integer> ids) {
        Map<Integer, Map<String, Object>> removed = new LinkedHashMap<>();
        if (ids == null || ids.isEmpty()) return removed;
        invalidate(model);
        for (int id : ids) revisions.remove(revKey(model, id));
        try {
            List<Integer> all = new ArrayList<>(ids);
            for (int start = 0; start < all.size(); start += BATCH_SIZE) {
                List<Integer> chunk = all.subList(start, Math.min(all.size(), start + BATCH_SIZE));
                StringBuilder sql = new StringBuilder(
                        "DELETE FROM jodoo_record WHERE model=? AND id IN (");
                for (int i = 0; i < chunk.size(); i++) {
                    if (i > 0) sql.append(',');
                    sql.append('?');
                }
                sql.append(") RETURNING id, data");
                try (Connection c = borrow();
                     PreparedStatement ps = c.prepareStatement(sql.toString())) {
                    ps.setString(1, model);
                    for (int i = 0; i < chunk.size(); i++) ps.setInt(i + 2, chunk.get(i));
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next())
                            removed.put(rs.getInt(1), new LinkedHashMap<>(Json.object(rs.getString(2))));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("deleteAll " + model, e);
        }
        scheduleNotify();
        return removed;
    }
}
