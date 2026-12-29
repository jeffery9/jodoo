package jodoo.core.runtime;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/** Pure-JDK in-memory JDBC driver used to test {@link ConnectionPool} and {@link JdbcStore}. */
public final class FakeJdbc {
    static final String PREFIX = "jdbc:jodoo-fake:";
    private static final Map<String, Database> DBS = new ConcurrentHashMap<>();

    static {
        try { DriverManager.registerDriver(new Driver()); }
        catch (SQLException e) { throw new ExceptionInInitializerError(e); }
    }

    public static String url(String name) { return PREFIX + name; }

    public static Database db(String url) {
        return DBS.computeIfAbsent(url.substring(PREFIX.length()), k -> new Database());
    }

    public static void resetAll() { DBS.clear(); }

    /** Records exact SQL text and bound parameters so tests can assert parameterization. */
    public static final class SqlCall {
        final String sql;
        final List<Object> params;

        SqlCall(String sql, Object[] params) {
            this.sql = sql;
            this.params = java.util.Collections.unmodifiableList(
                    Arrays.asList(Arrays.copyOf(params, params.length)));
        }

        public String sql() { return sql; }
        public List<Object> params() { return params; }
        public boolean binds(Object value) { return params.contains(value); }
    }

    public static final class Database {
        final Map<String, Map<Integer, String>> records = new ConcurrentHashMap<>();
        final Map<String, Long> revs = new ConcurrentHashMap<>();
        final Map<String, AtomicInteger> seq = new ConcurrentHashMap<>();
        final Map<String, AtomicLong> namedSeq = new ConcurrentHashMap<>();
        final List<SqlCall> calls = new CopyOnWriteArrayList<>();
        final Map<String, RowLock> locks = new ConcurrentHashMap<>();
        final Map<Long, Object> advisoryLocks = new ConcurrentHashMap<>();
        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger commits = new AtomicInteger();
        final AtomicInteger rollbacks = new AtomicInteger();
        volatile boolean valid = true;
        volatile String fatalMessage;

        public List<SqlCall> calls() { return calls; }
        public Map<String, Map<Integer, String>> records() { return records; }
        public int commits() { return commits.get(); }
        public int rollbacks() { return rollbacks.get(); }

        void reset() {
            records.clear();
            revs.clear();
            seq.clear();
            namedSeq.clear();
            locks.clear();
            advisoryLocks.clear();
            calls.clear();
            created.set(0);
            closed.set(0);
            active.set(0);
            commits.set(0);
            rollbacks.set(0);
            valid = true;
            fatalMessage = null;
        }
    }

    public static final class Driver implements java.sql.Driver {
        @Override public Connection connect(String url, Properties info) throws SQLException {
            if (!acceptsURL(url)) return null;
            Database db = db(url);
            db.created.incrementAndGet();
            db.active.incrementAndGet();
            return connection(db);
        }
        @Override public boolean acceptsURL(String url) { return url != null && url.startsWith(PREFIX); }
        @Override public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
            return new DriverPropertyInfo[0];
        }
        @Override public int getMajorVersion() { return 1; }
        @Override public int getMinorVersion() { return 0; }
        @Override public boolean jdbcCompliant() { return false; }
        @Override public Logger getParentLogger() { return Logger.getGlobal(); }
    }

    /** Uncommitted writes buffered by one fake connection while autoCommit is false. */
    private static final class TxState {
        final Map<String, Map<Integer, String>> records = new java.util.HashMap<>();
        final Map<String, Long> revs = new java.util.HashMap<>();
        final Map<String, Integer> seq = new java.util.HashMap<>();
        final Set<String> locks = new HashSet<>();
        final Set<Long> advisoryLocks = new HashSet<>();
        final List<Snapshot> savepoints = new ArrayList<>();
    }

    /** Simulated PostgreSQL row lock held until the owning transaction commits or rolls back. */
    private static final class RowLock {
        Object owner;
    }

    private static final class Snapshot {
        final String name;
        final Map<String, Map<Integer, String>> records = new java.util.HashMap<>();
        final Map<String, Long> revs;
        final Map<String, Integer> seq;

        Snapshot(String name, TxState tx) {
            this.name = name;
            for (Map.Entry<String, Map<Integer, String>> e : tx.records.entrySet())
                records.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
            revs = new java.util.HashMap<>(tx.revs);
            seq = new java.util.HashMap<>(tx.seq);
        }

        void restore(TxState tx) {
            tx.records.clear();
            for (Map.Entry<String, Map<Integer, String>> e : records.entrySet())
                tx.records.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
            tx.revs.clear();
            tx.revs.putAll(revs);
            tx.seq.clear();
            tx.seq.putAll(seq);
        }
    }

    private static Connection connection(Database db) {
        AtomicBoolean isClosed = new AtomicBoolean();
        boolean[] autoCommit = {true};
        TxState[] tx = {null};
        return proxy(Connection.class, (p, m, args) -> {
            String name = m.getName();
            switch (name) {
                case "close":
                    if (isClosed.compareAndSet(false, true)) {
                        db.closed.incrementAndGet();
                        db.active.decrementAndGet();
                    }
                    return null;
                case "isClosed": return isClosed.get();
                case "isValid": return db.valid && !isClosed.get();
                case "getMetaData": return databaseMetadata();
                case "unwrap": return m.getReturnType().cast(p);
                case "isWrapperFor": return false;
                case "getAutoCommit": return autoCommit[0];
                case "setAutoCommit": {
                    boolean next = (Boolean) args[0];
                    if (!next && autoCommit[0]) tx[0] = new TxState();
                    else if (next && !autoCommit[0]) {
                        commit(db, tx[0]);
                        tx[0] = null;
                    }
                    autoCommit[0] = next;
                    return null;
                }
                case "commit":
                    ensure(db, isClosed);
                    commit(db, tx[0]);
                    tx[0] = null;
                    return null;
                case "rollback":
                    ensure(db, isClosed);
                    if (tx[0] != null) db.rollbacks.incrementAndGet();
                    releaseRowLocks(db, tx[0]);
                    releaseAdvisoryLocks(db, tx[0]);
                    tx[0] = null;
                    return null;
                case "prepareStatement":
                    ensure(db, isClosed);
                    return prepared(db, (String) args[0], isClosed, tx);
                case "createStatement": return statement(db, isClosed, tx);
                case "toString": return "FakeConnection[" + db.created.get() + "]";
                default: return stub(m);
            }
        });
    }

    private static Statement statement(Database db, AtomicBoolean closed, TxState[] tx) {
        return proxy(Statement.class, (p, m, args) -> {
            switch (m.getName()) {
                case "execute":
                    ensure(db, closed);
                    invalidValidation(db, (String) args[0]);
                    db.calls.add(new SqlCall((String) args[0], new Object[0]));
                    run(db, (String) args[0], new Object[0], tx[0]);
                    return false;
                case "executeUpdate":
                    ensure(db, closed);
                    invalidValidation(db, (String) args[0]);
                    db.calls.add(new SqlCall((String) args[0], new Object[0]));
                    return run(db, (String) args[0], new Object[0], tx[0]);
                case "executeQuery":
                    ensure(db, closed);
                    String sql = (String) args[0];
                    db.calls.add(new SqlCall(sql, new Object[0]));
                    if (sql.equals("SELECT 1")) return result(List.of(List.of("1")));
                    return result(List.of());
                case "close": return null;
                case "isClosed": return closed.get();
                default: return stub(m);
            }
        });
    }

    private static PreparedStatement prepared(Database db, String sql, AtomicBoolean closed, TxState[] tx) {
        List<Object> params = new ArrayList<>();
        return proxy(PreparedStatement.class, (p, m, args) -> {
            switch (m.getName()) {
                case "setString":
                case "setInt":
                case "setLong":
                case "setDouble":
                case "setObject":
                    int index = (Integer) args[0];
                    while (params.size() < index) params.add(null);
                    params.set(index - 1, args[1]);
                    return null;
                case "executeUpdate":
                case "execute":
                    ensure(db, closed);
                    Object[] bound = params.toArray();
                    db.calls.add(new SqlCall(sql, bound));
                    return run(db, sql, bound, tx[0]);
                case "executeQuery":
                    ensure(db, closed);
                    Object[] queryBound = params.toArray();
                    db.calls.add(new SqlCall(sql, queryBound));
                    if (sql.startsWith("SELECT model, id, data FROM jodoo_record WHERE model=?"))
                        return cursorQuery(db, sql, queryBound, tx[0]);
                    if (sql.startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id"))
                        return result(query(db, sql, queryBound, tx[0]), List.of("id", "data"));
                    return result(query(db, sql, queryBound, tx[0]));
                case "close": return null;
                case "isClosed": return closed.get();
                default: return stub(m);
            }
        });
    }

    private static void ensure(Database db, AtomicBoolean closed) throws SQLException {
        if (closed.get()) throw new SQLException("connection is closed", "08003");
        if (db.fatalMessage != null) throw new SQLException(db.fatalMessage, "08006");
    }

    private static void invalidValidation(Database db, String sql) throws SQLException {
        if (sql.equals("SELECT 1") && !db.valid)
            throw new SQLException("validation query failed", "08006");
    }

    private static List<List<String>> query(Database db, String sql, Object[] params, TxState tx)
            throws SQLException {
        invalidValidation(db, sql);
        if (sql.startsWith("WITH seq AS (INSERT INTO jodoo_seq")) {
            String model = str(params[0]);
            int next;
            if (tx == null) {
                next = allocateSeq(db, model);
            } else {
                // Match PostgreSQL row-lock semantics on the sequence upsert row:
                // concurrent transactions wait for the owner to commit or roll back.
                acquireAdvisoryLock(db, tx, advisoryKey("seq\0" + model));
                next = Math.max(1, visibleSeq(db, tx, model) + 1);
                writeSeq(db, tx, model, next);
            }
            Map<String, Object> data = new java.util.LinkedHashMap<>(
                    jodoo.core.store.Json.object(str(params[2])));
            data.put("id", next);
            writeCell(db, tx, model, next, jodoo.core.store.Json.stringify(data));
            return List.of(List.of(String.valueOf(next)));
        }
        if (sql.startsWith("WITH d AS (DELETE FROM jodoo_record WHERE model=? AND id IN (")
                || (sql.startsWith("DELETE FROM jodoo_record WHERE model=? AND id IN (")
                        && sql.endsWith(") RETURNING pg_notify('jodoo_store_change', 'change')"))) {
            String model = str(params[0]);
            for (int i = 1; i < params.length; i++) {
                int id = num(params[i]);
                if (visibleCell(db, tx, model, id) != null) writeCell(db, tx, model, id, null);
            }
            return List.of();
        }
        if (sql.startsWith("SELECT data FROM jodoo_record")) {
            String data = visibleCell(db, tx, str(params[0]), num(params[1]));
            return data == null ? List.of() : List.of(List.of(data));
        }
        if (sql.startsWith("SELECT id, rev FROM jodoo_record WHERE model=? AND id IN (")) {
            String model = str(params[0]);
            List<Integer> ids = new ArrayList<>();
            for (int i = 1; i < params.length; i++) ids.add(num(params[i]));
            if (sql.contains("FOR UPDATE"))
                acquireRowLocks(db, tx, model, ids, sql.contains("NOWAIT"));
            List<List<String>> out = new ArrayList<>();
            Collections.sort(ids);
            for (int id : ids) {
                if (visibleCell(db, tx, model, id) == null) continue;
                out.add(List.of(String.valueOf(id), String.valueOf(visibleRev(db, tx, model, id))));
            }
            return out;
        }
        if (sql.startsWith("SELECT rev FROM jodoo_record")) {
            long rev = visibleRev(db, tx, str(params[0]), num(params[1]));
            return rev == 0 ? List.of() : List.of(List.of(String.valueOf(rev)));
        }
        if (sql.startsWith("INSERT INTO jodoo_record (model, id, data, rev) VALUES (?, ?, ?, 1) "
                + "ON CONFLICT (model, id) DO NOTHING RETURNING rev")) {
            String model = str(params[0]);
            int id = num(params[1]);
            if (visibleCell(db, tx, model, id) != null) return List.of();
            writeCell(db, tx, model, id, str(params[2]));
            return List.of(List.of(String.valueOf(visibleRev(db, tx, model, id))));
        }
        if (sql.startsWith("UPDATE jodoo_record AS r SET data=v.data, rev=r.rev+1 FROM (VALUES ")) {
            String model = str(params[params.length - 1]);
            int count = (params.length - 1) / 4;
            List<List<String>> out = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                int id = num(params[i * 4]);
                String data = str(params[i * 4 + 1]);
                long expected = num(params[i * 4 + 2]);
                if (visibleCell(db, tx, model, id) != null
                        && visibleRev(db, tx, model, id) == expected) {
                    writeCell(db, tx, model, id, data);
                    out.add(List.of(String.valueOf(id),
                            String.valueOf(visibleRev(db, tx, model, id))));
                }
            }
            return out;
        }
        if (sql.startsWith("UPDATE jodoo_record SET data=?, rev=rev+1 "
                + "WHERE model=? AND id=? AND rev=? RETURNING rev")) {
            String model = str(params[1]);
            int id = num(params[2]);
            long expected = num(params[3]);
            if (visibleCell(db, tx, model, id) == null
                    || visibleRev(db, tx, model, id) != expected) return List.of();
            writeCell(db, tx, model, id, str(params[0]));
            return List.of(List.of(String.valueOf(visibleRev(db, tx, model, id))));
        }
        if (sql.startsWith("DELETE FROM jodoo_record WHERE model=? AND id IN (")
                && sql.endsWith(" RETURNING id, data")) {
            String model = str(params[0]);
            List<List<String>> out = new ArrayList<>();
            for (int i = 1; i < params.length; i++) {
                int id = num(params[i]);
                String data = visibleCell(db, tx, model, id);
                if (data != null) {
                    writeCell(db, tx, model, id, null);
                    out.add(List.of(String.valueOf(id), data));
                }
            }
            return out;
        }
        if (sql.startsWith("SELECT id, data FROM jodoo_record WHERE model=? AND id IN (")) {
            Map<Integer, String> table = visibleTable(db, tx, str(params[0]));
            List<List<String>> out = new ArrayList<>();
            for (int i = 1; i < params.length; i++) {
                String data = table.get(num(params[i]));
                if (data != null) out.add(List.of(str(params[i]), data));
            }
            return out;
        }
        if (sql.startsWith("SELECT last_id FROM jodoo_seq")) {
            int last = visibleSeq(db, tx, str(params[0]));
            return last == 0 ? List.of() : List.of(List.of(String.valueOf(last)));
        }
        if (sql.startsWith("INSERT INTO jodoo_seq") && sql.contains("RETURNING last_id")) {
            String model = str(params[0]);
            int next = tx == null ? allocateSeq(db, model)
                    : Math.max(1, visibleSeq(db, tx, model) + 1);
            if (tx != null) writeSeq(db, tx, model, next);
            return List.of(List.of(String.valueOf(next)));
        }
        if (sql.startsWith("INSERT INTO jodoo_named_seq") && sql.contains("RETURNING last_value")) {
            AtomicLong cur = db.namedSeq.computeIfAbsent(str(params[0]), k -> new AtomicLong(0));
            long last;
            synchronized (cur) { last = cur.addAndGet(num(params[1])); }
            return List.of(List.of(String.valueOf(last)));
        }
        if (sql.startsWith("SELECT id, data FROM jodoo_record WHERE model=? AND ")
                || sql.startsWith("SELECT id, data FROM jodoo_record WHERE model=? ORDER BY id")) {
            Map<Integer, String> table = visibleTable(db, tx, str(params[0]));
            List<List<String>> out = new ArrayList<>();
            boolean all = sql.contains("ORDER BY id");
            for (Map.Entry<Integer, String> e : table.entrySet()) {
                Object val = all ? null
                        : jodoo.core.store.Json.object(e.getValue()).get(str(params[1]));
                if (!all && !matchesFakeIndexSql(sql, params, val)) continue;
                out.add(List.of(String.valueOf(e.getKey()), e.getValue()));
            }
            return out;
        }
        if (sql.startsWith("SELECT COUNT(*) FROM jodoo_record WHERE model=? AND (1=1 /*cand*/)"))
            return List.of(List.of(String.valueOf(candidateQuery(db,
                    "SELECT id" + sql.substring("SELECT COUNT(*)".length()), params, tx).size())));
        if (sql.startsWith("SELECT /*agg:first*/ MIN(id)"))
            return groupQuery(db, sql, params, tx);
        if (sql.startsWith("SELECT id FROM jodoo_record WHERE model=?") && sql.contains("/*cand*/"))
            return candidateQuery(db, sql, params, tx);
        if (sql.startsWith("SELECT id FROM jodoo_record")) {
            Map<Integer, String> table = visibleTable(db, tx, str(params[0]));
            List<List<String>> out = new ArrayList<>();
            for (Map.Entry<Integer, String> e : table.entrySet()) {
                Object val = (sql.contains("ORDER BY id") || params.length < 2) ? null
                        : jodoo.core.store.Json.object(e.getValue()).get(str(params[1]));
                if (!matchesFakeIndexSql(sql, params, val)) continue;
                out.add(List.of(String.valueOf(e.getKey())));
            }
            return out;
        }
        if (sql.equals("SELECT 1")) return List.of(List.of("1"));
        if (sql.equals("SELECT pg_advisory_xact_lock(?)")) {
            acquireAdvisoryLock(db, tx, ((Number) params[0]).longValue());
            return List.of();
        }
        throw new SQLException("unsupported query: " + sql);
    }

    private static final class GroupBucket {
        final List<Object> keys;
        int firstId = Integer.MAX_VALUE;
        int rows;
        final long[] counts;
        final double[] sums;
        final double[] best;
        final boolean[] has;

        GroupBucket(List<Object> keys, int items) {
            this.keys = keys;
            counts = new long[items];
            sums = new double[items];
            best = new double[items];
            has = new boolean[items];
        }
    }

    private record GroupItem(String kind, String field) {}

    /**
     * Evaluates the parameterised GROUP BY statement generated by
     * {@code JdbcStore.groupCandidates} against the fake table. Select items are
     * matched by their {@code /*agg:...*}{@code /} labels; every field name is read
     * from its bound parameter right after the label, and the candidate WHERE is
     * evaluated with the same {@link Expr} grammar as {@link #candidateQuery}.
     */
    private static List<List<String>> groupQuery(Database db, String sql,
                                                 Object[] params, TxState tx)
            throws SQLException {
        String from = " FROM jodoo_record WHERE ";
        int fromAt = sql.indexOf(from);
        if (fromAt < 0) throw new SQLException("unsupported group query: " + sql);
        String itemsSql = sql.substring("SELECT ".length(), fromAt);
        String rest = sql.substring(fromAt + from.length());
        int groupAt = rest.indexOf(" GROUP BY ");
        String whereSql = groupAt < 0 ? rest : rest.substring(0, groupAt);
        String groupSql = groupAt < 0 ? "" : rest.substring(groupAt + " GROUP BY ".length()).trim();
        String wherePrefix = "model=? AND (1=1 /*cand*/)";
        if (!whereSql.startsWith(wherePrefix))
            throw new SQLException("unsupported group where: " + sql);
        String where = whereSql.substring(wherePrefix.length()).trim();
        if (where.startsWith("AND ")) where = where.substring(4).trim();

        List<GroupItem> items = new ArrayList<>();
        int cursor = 0;
        for (String raw : splitSqlList(itemsSql)) {
            String item = raw.trim();
            String kind = null;
            for (String k : new String[]{"first", "g", "rows", "count", "sum", "avg", "min", "max"}) {
                if (item.startsWith("/*agg:" + k + "*/")) { kind = k; break; }
            }
            if (kind == null) throw new SQLException("unsupported group item: " + item);
            int expected = switch (kind) {
                case "g" -> 3;
                case "sum", "min", "max" -> 8;
                case "avg" -> 10;
                case "count" -> 2;
                default -> 0;
            };
            int actual = countParams(item);
            if (actual != expected)
                throw new SQLException("group item param mismatch (" + actual + " != "
                        + expected + "): " + item);
            String field = expected > 0 && cursor < params.length ? str(params[cursor]) : null;
            if (expected > 0 && field == null)
                throw new SQLException("missing group field parameter: " + item);
            cursor += expected;
            items.add(new GroupItem(kind, field));
        }
        int keyCount = 0;
        for (GroupItem it : items) if ("g".equals(it.kind)) keyCount++;
        if (groupSql.isEmpty()) {
            if (keyCount > 0) throw new SQLException("missing GROUP BY: " + sql);
        } else {
            String[] ordinals = groupSql.split(",");
            if (ordinals.length != keyCount)
                throw new SQLException("group ordinal mismatch: " + sql);
            for (String ord : ordinals) Integer.parseInt(ord.trim());
        }
        if (cursor >= params.length) throw new SQLException("missing model parameter: " + sql);
        String model = str(params[cursor]);
        int whereStart = cursor + 1;

        Map<String, GroupBucket> buckets = new LinkedHashMap<>();
        Map<Integer, String> table = visibleTable(db, tx, model);
        for (Map.Entry<Integer, String> e : table.entrySet()) {
            Map<String, Object> row = jodoo.core.store.Json.object(e.getValue());
            if (!where.isEmpty()) {
                Expr expr = new Expr(where, params, whereStart, row, db, tx,
                        Map.of(), "data::jsonb");
                if (!(expr.parseOr() && expr.p >= expr.s.length())) continue;
            }
            List<Object> keyValues = new ArrayList<>();
            for (GroupItem it : items) if ("g".equals(it.kind)) keyValues.add(row.get(it.field));
            String bucketKey = jodoo.core.store.Json.stringify(keyValues);
            GroupBucket bucket = buckets.get(bucketKey);
            if (bucket == null) {
                bucket = new GroupBucket(keyValues, items.size());
                buckets.put(bucketKey, bucket);
            }
            bucket.rows++;
            if (e.getKey() < bucket.firstId) bucket.firstId = e.getKey();
            for (int i = 0; i < items.size(); i++) {
                GroupItem it = items.get(i);
                Object value = it.field == null ? null : row.get(it.field);
                switch (it.kind) {
                    case "count" -> { if (value != null) bucket.counts[i]++; }
                    case "avg" -> {
                        if (value != null) {
                            bucket.counts[i]++;
                            bucket.sums[i] += jodoo.core.expr.Values.num(value);
                        }
                    }
                    case "sum" -> {
                        if (value != null) bucket.sums[i] += jodoo.core.expr.Values.num(value);
                    }
                    case "min", "max" -> {
                        if (value != null) {
                            double d = jodoo.core.expr.Values.num(value);
                            if (!bucket.has[i]) { bucket.has[i] = true; bucket.best[i] = d; }
                            else if ("min".equals(it.kind) ? d < bucket.best[i] : d > bucket.best[i])
                                bucket.best[i] = d;
                        }
                    }
                    default -> { /* key, first and rows are accumulated above */ }
                }
            }
        }
        List<List<String>> out = new ArrayList<>();
        for (GroupBucket b : buckets.values()) {
            List<String> cols = new ArrayList<>();
            int keyIndex = 0;
            for (int i = 0; i < items.size(); i++) {
                GroupItem it = items.get(i);
                String value;
                switch (it.kind) {
                    case "first" -> value = String.valueOf(b.firstId);
                    case "g" -> {
                        Object raw = keyIndex < b.keys.size() ? b.keys.get(keyIndex++) : null;
                        value = raw == null ? null : jodoo.core.store.Json.stringify(raw);
                    }
                    case "rows" -> value = String.valueOf(b.rows);
                    case "count" -> value = String.valueOf(b.counts[i]);
                    case "sum" -> value = Double.toString(b.sums[i]);
                    case "avg" -> value = Double.toString(b.counts[i] == 0
                            ? 0.0 : b.sums[i] / (double) b.counts[i]);
                    case "min", "max" -> value = b.has[i] ? Double.toString(b.best[i]) : null;
                    default -> value = null;
                }
                cols.add(value);
            }
            out.add(cols);
        }
        return out;
    }

    private static List<String> splitSqlList(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean quote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') quote = !quote;
            else if (!quote) {
                if (c == '(') depth++;
                else if (c == ')') depth--;
                else if (c == ',' && depth == 0) {
                    out.add(s.substring(start, i));
                    start = i + 1;
                }
            }
        }
        out.add(s.substring(start));
        return out;
    }

    /**
     * Evaluates the candidate SQL generated by {@code JdbcStore.candidateIds} against
     * the fake table, parsing the bound JSONB predicates and ORDER BY/LIMIT clauses.
     * This keeps the pure-JDK driver faithful to the exact SQL sent to PostgreSQL.
     */
    private static List<List<String>> candidateQuery(Database db, String sql,
                                                     Object[] params, TxState tx)
            throws SQLException {
        String prefix = "SELECT id FROM jodoo_record WHERE model=? AND (1=1 /*cand*/)";
        if (!sql.startsWith(prefix)) throw new SQLException("unsupported candidate query: " + sql);
        int orderAt = sql.indexOf(" ORDER BY ", prefix.length());
        String where = orderAt < 0 ? sql.substring(prefix.length()) : sql.substring(prefix.length(), orderAt);
        where = where.trim();
        if (where.startsWith("AND ")) where = where.substring(4).trim();
        String tail = orderAt < 0 ? "" : sql.substring(orderAt + 1);
        int limitAt = tail.indexOf(" LIMIT ?");
        String orderPart = limitAt < 0 ? tail : tail.substring(0, limitAt);
        Integer limit = null, offset = null;
        if (limitAt >= 0) {
            limit = num(params[params.length - 1]);
            if (tail.indexOf(" OFFSET ?", limitAt) >= 0) {
                offset = num(params[params.length - 1]);
                limit = num(params[params.length - 2]);
            }
        }
        Map<Integer, String> table = visibleTable(db, tx, str(params[0]));
        int orderParam = 1 + countParams(where);
        List<Map.Entry<Integer, Map<String, Object>>> rows = new ArrayList<>();
        for (Map.Entry<Integer, String> e : table.entrySet()) {
            Map<String, Object> row = jodoo.core.store.Json.object(e.getValue());
            if (!where.isEmpty()) {
                Expr expr = new Expr(where, params, 1, row, db, tx, Map.of(), "data::jsonb");
                if (!(expr.parseOr() && expr.p >= expr.s.length())) continue;
            }
            rows.add(Map.entry(e.getKey(), row));
        }
        List<String> terms = orderPart.isBlank() ? List.of()
                : splitOrderTerms(orderPart.substring("ORDER BY ".length()));
        rows.sort((a, b) -> {
            int[] cursor = { orderParam };
            int result = 0;
            for (String term : terms) {
                result = compareOrder(term, params, cursor, db, tx, a, b);
                if (result != 0) break;
            }
            return result != 0 ? result : Integer.compare(a.getKey(), b.getKey());
        });
        int from = offset == null ? 0 : Math.min(offset, rows.size());
        int to = limit == null ? rows.size() : Math.min(from + limit, rows.size());
        List<List<String>> out = new ArrayList<>();
        for (int i = from; i < to; i++) out.add(List.of(String.valueOf(rows.get(i).getKey())));
        return out;
    }

    private static int countParams(String sql) {
        int count = 0;
        for (int i = 0; i < sql.length(); i++) if (sql.charAt(i) == '?') count++;
        return count;
    }

    private static List<String> splitOrderTerms(String s) {
        List<String> out = new ArrayList<>();
        int depth = 0, start = 0;
        boolean quote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') quote = !quote;
            else if (!quote) {
                if (c == '(') depth++;
                else if (c == ')') depth--;
                else if (c == ',' && depth == 0 && i + 1 < s.length() && s.charAt(i + 1) == ' ') {
                    out.add(s.substring(start, i));
                    start = i + 2;
                    i++;
                }
            }
        }
        out.add(s.substring(start));
        return out;
    }

    private static int compareOrder(String term, Object[] params, int[] cursor,
                                    Database db, TxState tx,
                                    Map.Entry<Integer, Map<String, Object>> a,
                                    Map.Entry<Integer, Map<String, Object>> b) {
        boolean desc = term.contains(" DESC");
        int descending = desc ? -1 : 1;
        if (term.startsWith("id ")) return Integer.compare(a.getKey(), b.getKey()) * descending;
        if (term.startsWith("(SELECT ")) {
            boolean numeric = term.contains("CASE WHEN");
            String field = str(params[cursor[0]++]);
            if (numeric) cursor[0] += 6;
            int hops = 0;
            int from = term.indexOf(" FROM jodoo_record");
            for (int i = from; i < term.length(); i++) if (term.startsWith(".model = ?", i)) hops++;
            Map<String, Object> ra = a.getValue(), rb = b.getValue();
            for (int i = 0; i < hops; i++) {
                String comodel = str(params[cursor[0]++]);
                String hop = str(params[cursor[0]++]);
                ra = resolveHop(db, tx, comodel, ra, hop);
                rb = resolveHop(db, tx, comodel, rb, hop);
            }
            Object va = ra == null ? null : ra.get(field);
            Object vb = rb == null ? null : rb.get(field);
            if (va == null && vb == null) return 0;
            if (va == null) return 1;
            if (vb == null) return -1;
            return (numeric
                    ? Double.compare(jodoo.core.expr.Values.num(va), jodoo.core.expr.Values.num(vb))
                    : textValue(va).compareTo(textValue(vb))) * descending;
        }
        if (term.startsWith("(data::jsonb ->> ?) COLLATE")) {
            String field = str(params[cursor[0]++]);
            String va = textValue(a.getValue().get(field));
            String vb = textValue(b.getValue().get(field));
            if (va == null && vb == null) return 0;
            if (va == null) return 1;
            if (vb == null) return -1;
            return va.compareTo(vb) * descending;
        }
        if (term.startsWith("(CASE WHEN (data::jsonb -> ?) IS NULL")) {
            String field = str(params[cursor[0]]);
            cursor[0] += 7; // null guard + 6 fixed numExprSql params
            Object va = a.getValue().get(field);
            Object vb = b.getValue().get(field);
            if (va == null && vb == null) return 0;
            if (va == null) return 1;
            if (vb == null) return -1;
            return Double.compare(jodoo.core.expr.Values.num(va),
                    jodoo.core.expr.Values.num(vb)) * descending;
        }
        throw new IllegalStateException("unsupported candidate order: " + term);
    }

    private static Map<String, Object> resolveHop(Database db, TxState tx, String comodel,
                                                  Map<String, Object> row, String hop) {
        if (row == null) return null;
        Object id = row.get(hop);
        if (id == null) return null;
        int target;
        try { target = (int) Double.parseDouble(String.valueOf(id)); }
        catch (NumberFormatException e) { return null; }
        String data = visibleTable(db, tx, comodel).get(target);
        return data == null ? null : jodoo.core.store.Json.object(data);
    }

    private static String textValue(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String jsonType(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean) return "boolean";
        if (v instanceof Number) return "number";
        if (v instanceof CharSequence) return "string";
        return "array";
    }

    /** Interprets a SQL LIKE pattern with ESCAPE '!' using Java regex. */
    private static boolean likeMatch(String text, String pattern) {
        StringBuilder rx = new StringBuilder("^");
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '!' && i + 1 < pattern.length()) {
                rx.append(java.util.regex.Pattern.quote(String.valueOf(pattern.charAt(++i))));
            } else if (c == '%') rx.append(".*");
            else if (c == '_') rx.append('.');
            else rx.append(java.util.regex.Pattern.quote(String.valueOf(c)));
        }
        return java.util.regex.Pattern.compile(rx.append('$').toString(),
                java.util.regex.Pattern.DOTALL).matcher(text).matches();
    }

    private static boolean compareNum(double a, String op, double b) {
        int c = Double.compare(a, b);
        return switch (op) {
            case "=" -> c == 0;
            case ">" -> c > 0;
            case ">=" -> c >= 0;
            case "<" -> c < 0;
            case "<=" -> c <= 0;
            default -> throw new IllegalStateException("unsupported operator: " + op);
        };
    }

    /** Interprets the JSONB predicate grammar emitted by {@code JdbcStore.candidateIds}. */
    private static final class Expr {
        final String s;
        final Object[] params;
        final Map<String, Object> row;
        final Database db;
        final TxState tx;
        final Map<String, Map<String, Object>> aliases;
        final String col;
        int p, pi;

        Expr(String s, Object[] params, int pi, Map<String, Object> row) {
            this(s, params, pi, row, null, null, Map.of(), "data::jsonb");
        }

        Expr(String s, Object[] params, int pi, Map<String, Object> row, Database db,
             TxState tx, Map<String, Map<String, Object>> aliases, String col) {
            this.s = s; this.params = params; this.pi = pi; this.row = row;
            this.db = db; this.tx = tx; this.aliases = aliases; this.col = col;
        }

        void ws() { while (p < s.length() && Character.isWhitespace(s.charAt(p))) p++; }
        boolean eat(String lit) {
            ws();
            if (!s.startsWith(lit, p)) return false;
            p += lit.length();
            return true;
        }
        Object param() {
            ws();
            if (p >= s.length() || s.charAt(p) != '?')
                throw new IllegalStateException("expected ? at " + p + " around " + s.substring(Math.max(0, p - 20), Math.min(s.length(), p + 20)));
            p++;
            if (pi >= params.length) throw new IllegalStateException("missing bound param");
            return params[pi++];
        }
        String op() {
            ws();
            String[] ops = {">=", "<=", "=", ">", "<"};
            for (String o : ops) if (s.startsWith(o, p)) { p += o.length(); return o; }
            throw new IllegalStateException("expected operator at " + p + " in " + s);
        }
        String quoted() {
            ws();
            int end = s.indexOf('\'', p + 1);
            if (end < 0) throw new IllegalStateException("unterminated quote in " + s);
            String out = s.substring(p + 1, end);
            p = end + 1;
            return out;
        }

        static int matchingClose(String s, int open) {
            int depth = 0;
            for (int i = open; i < s.length(); i++) {
                if (s.charAt(i) == '(') depth++;
                else if (s.charAt(i) == ')' && --depth == 0) return i;
            }
            throw new IllegalStateException("unclosed EXISTS in " + s);
        }

        boolean atGroupEnd() {
            ws();
            return p >= s.length() || s.charAt(p) == ')';
        }
        int balanceAt(int pos) {
            int depth = 0;
            for (int i = 0; i < pos; i++) {
                char c = s.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') depth--;
            }
            return depth;
        }
        boolean parseOr() {
            boolean v = parseAnd();
            while (!atGroupEnd() && eat("OR")) v |= parseAnd();
            return v;
        }
        boolean parseAnd() {
            boolean v = parseTerm();
            while (!atGroupEnd() && eat("AND")) v &= parseTerm();
            return v;
        }
        boolean parseTerm() {
            if (eat("NOT")) return !parseTerm();
            if (eat("(")) {
                int opened = balanceAt(p);
                boolean v = parseOr();
                // parseAtom may already have consumed the parentheses of a
                // scalar expression; only close a group that is still open.
                if (balanceAt(p) == opened && p < s.length() && s.charAt(p) == ')') p++;
                return v;
            }
            return parseAtom();
        }
        boolean parseAtom() {
            ws();
            if (eat("EXISTS (SELECT 1 FROM jodoo_record ")) {
                int aliasStart = p;
                while (p < s.length() && s.charAt(p) != ' ') p++;
                String alias = s.substring(aliasStart, p);
                if (!alias.matches("r[1-9][0-9]*"))
                    throw new IllegalStateException("invalid EXISTS alias: " + alias);
                if (!eat("WHERE " + alias + ".model = "))
                    throw new IllegalStateException("expected correlated model in " + s);
                String model = str(param());
                if (!eat("AND " + alias + ".id::text = ("))
                    throw new IllegalStateException("expected correlated id in " + s);
                int arrowAt = s.indexOf(" ->> ?) AND ", p);
                if (arrowAt < 0) throw new IllegalStateException("expected hop field in " + s);
                String sourceCol = s.substring(p, arrowAt);
                p = arrowAt + " ->> ".length();
                String hopField = str(param());
                eat(") AND");
                int openParen = aliasStart - "SELECT 1 FROM jodoo_record (".length();
                int close = matchingClose(s, openParen);
                String inner = s.substring(p, close);
                p = close + 1;
                String sourceAlias = sourceCol.endsWith(".data::jsonb")
                        ? sourceCol.substring(0, sourceCol.length() - ".data::jsonb".length()) : "";
                Map<String, Object> sourceRow = sourceAlias.isEmpty()
                        ? row : aliases.getOrDefault(sourceAlias, row);
                Object hopVal = sourceRow.get(hopField);
                if (hopVal == null) return false;
                String idText = hopVal instanceof Number n ? Long.toString(n.longValue())
                        : textValue(hopVal);
                Map<String, Object> targetRow = null;
                for (Map.Entry<Integer, String> e : visibleTable(db, tx, model).entrySet()) {
                    if (String.valueOf(e.getKey()).equals(idText)) {
                        targetRow = jodoo.core.store.Json.object(e.getValue());
                        break;
                    }
                }
                if (targetRow == null) return false;
                Map<String, Map<String, Object>> nextAliases = new java.util.LinkedHashMap<>(aliases);
                nextAliases.put(alias, targetRow);
                Expr nested = new Expr(inner, params, pi, targetRow, db, tx, nextAliases,
                        alias + ".data::jsonb");
                boolean ok = nested.parseOr() && nested.p >= nested.s.length();
                pi = nested.pi;
                return ok;
            }
            if (s.startsWith("1=1", p)) { p += 3; return true; }
            if (s.startsWith("1=0", p)) { p += 3; return false; }
            boolean insensitive = eat("LOWER(");
            String typeof = "jsonb_typeof(" + col + " -> ";
            if (s.startsWith(typeof, p)) {
                p += typeof.length();
                String field = str(param());
                eat(") = ");
                return quoted().equals(jsonType(row.get(field)));
            }
            String notNull = col + " -> ";
            if (s.startsWith(notNull, p)) {
                p += notNull.length();
                String field = str(param());
                if (eat(") IS NULL")) return row.get(field) == null;
                if (eat(") IS NOT NULL")) return row.get(field) != null;
            }
            String boolBranch = "CASE WHEN (" + col + " ->> ";
            if (s.startsWith(boolBranch, p)) {
                p += boolBranch.length();
                String field = str(param());
                eat(") = 'true' THEN 1.0 ELSE 0.0 END ");
                String op = op();
                double expected = jodoo.core.expr.Values.num(param());
                Object v = row.get(field);
                if (!"boolean".equals(jsonType(v))) return false;
                return compareNum(Boolean.TRUE.equals(v) ? 1.0 : 0.0, op, expected);
            }
            String cast = "regexp_replace(" + col + " ->> ";
            if (s.startsWith(cast, p)) {
                p += cast.length();
                String field = str(param());
                eat(", '[dDfF]$', '')::double precision ");
                String op = op();
                double expected = jodoo.core.expr.Values.num(param());
                Object v = row.get(field);
                if (!"string".equals(jsonType(v))) return false;
                String text = textValue(v);
                if (!java.util.regex.Pattern.compile(
                        "^\\s*[-+]?([0-9]*\\.?[0-9]+([eE][-+]?[0-9]+)?[dDfF]?|NaN|Infinity)\\s*$")
                        .matcher(text).find()) return false;
                return compareNum(Double.parseDouble(text.replaceAll("[dDfF]$", "")), op, expected);
            }
            String numExpr = "CASE jsonb_typeof(" + col + " -> ";
            if (s.startsWith(numExpr, p)) {
                p += numExpr.length();
                param(); // JSONB field for the outer type switch
                eat(") WHEN 'number' THEN (");
                eat(col + " ->> "); param();
                eat(")::double precision WHEN 'boolean' THEN CASE WHEN (");
                eat(col + " ->> "); param();
                eat(") = 'true' THEN 1.0 ELSE 0.0 END WHEN 'string' THEN CASE WHEN (");
                eat(col + " ->> "); param();
                eat(") ~ "); param(); // numeric regex pattern
                eat("THEN regexp_replace(");
                eat(col + " ->> "); String field = str(param());
                eat(", '[dDfF]$', '')::double precision ELSE 0.0 END ELSE 0.0 END)");
                String op = op();
                double expected = jodoo.core.expr.Values.num(param());
                return compareNum(jodoo.core.expr.Values.num(row.get(field)), op, expected);
            }
            String arrow = col + " ->> ";
            if (s.startsWith(arrow, p)) {
                p += arrow.length();
                String field = str(param());
                if (insensitive) eat(")");
                if (eat("IS NULL")) return row.get(field) == null;
                if (eat("IS NOT NULL")) return row.get(field) != null;
                if (eat("LIKE ")) {
                    String pattern = str(param());
                    eat("ESCAPE '!'");
                    String v = textValue(row.get(field));
                    if (v == null) return false;
                    return likeMatch(insensitive ? v.toLowerCase(java.util.Locale.ROOT) : v, pattern);
                }
                if (eat("NOT LIKE ")) {
                    String pattern = str(param());
                    eat("ESCAPE '!'");
                    String v = textValue(row.get(field));
                    if (v == null) return true;
                    return !likeMatch(insensitive ? v.toLowerCase(java.util.Locale.ROOT) : v, pattern);
                }
                if (eat(")::double precision ")) {
                    String op = op();
                    double expected = jodoo.core.expr.Values.num(param());
                    Object v = row.get(field);
                    return "number".equals(jsonType(v))
                            && compareNum(Double.parseDouble(textValue(v)), op, expected);
                }
                if (eat(") ~ ")) {
                    String pattern = str(param());
                    String v = textValue(row.get(field));
                    return v != null && java.util.regex.Pattern.compile(pattern).matcher(v).find();
                }
                eat("= ");
                String expected = str(param());
                return expected.equals(textValue(row.get(field)));
            }
            throw new IllegalStateException("unsupported candidate predicate at " + p
                    + " after: " + s.substring(Math.max(0, p - 60), p)
                    + " remaining: " + s.substring(p));
        }
    }

    private static boolean matchesFakeIndexSql(String sql, Object[] params, Object val) {
        if (sql.contains("ORDER BY id") || params.length < 2) return true;
        if (sql.contains("IN (")) {
            List<Double> expected = new ArrayList<>();
            for (Object p : params) if (p instanceof Number n) expected.add(n.doubleValue());
            boolean match = val instanceof Number || val instanceof Boolean || val instanceof String;
            if (match) {
                double actual = jodoo.core.expr.Values.num(val);
                match = expected.stream().anyMatch(v -> Double.compare(actual, v) == 0);
            }
            return match;
        }
        if (sql.contains("regexp_replace")) {
            double expected = ((Number) params[3]).doubleValue();
            boolean match = val instanceof Number || val instanceof Boolean || val instanceof String;
            return match && Double.compare(jodoo.core.expr.Values.num(val), expected) == 0;
        }
        if (sql.contains("IS NULL")) return val == null;
        return val instanceof String && val.equals(str(params[3]));
    }

    private static int run(Database db, String sql, Object[] params, TxState tx) throws SQLException {
        String suffix = " ON CONFLICT DO NOTHING";
        String cmd = sql.endsWith(suffix) ? sql.substring(0, sql.length() - suffix.length()) : sql;
        if (cmd.startsWith("CREATE TABLE")) return 0;
        if (cmd.startsWith("SAVEPOINT ")) {
            if (tx != null)
                tx.savepoints.add(new Snapshot(cmd.substring("SAVEPOINT ".length()).trim(), tx));
            return 0;
        }
        if (cmd.startsWith("ROLLBACK TO SAVEPOINT ") || cmd.startsWith("RELEASE SAVEPOINT ")) {
            boolean rollback = cmd.startsWith("ROLLBACK TO");
            String prefix = rollback ? "ROLLBACK TO SAVEPOINT " : "RELEASE SAVEPOINT ";
            String name = cmd.substring(prefix.length()).trim();
            if (tx != null) {
                for (int i = tx.savepoints.size() - 1; i >= 0; i--) {
                    if (!tx.savepoints.get(i).name.equals(name)) continue;
                    if (rollback) tx.savepoints.get(i).restore(tx);
                    while (tx.savepoints.size() > i)
                        tx.savepoints.remove(tx.savepoints.size() - 1);
                    break;
                }
            }
            return 0;
        }
        if (cmd.startsWith("UPDATE jodoo_record SET data=?")) {
            String model = str(params[1]);
            int id = num(params[2]);
            if (visibleCell(db, tx, model, id) == null) return 0;
            writeCell(db, tx, model, id, str(params[0]));
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_record (model, id, data) VALUES (?, ?, ?) "
                + "ON CONFLICT (model, id) DO UPDATE SET data = excluded.data, "
                + "rev = jodoo_record.rev + 1")) {
            writeCell(db, tx, str(params[0]), num(params[1]), str(params[2]));
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_seq (model, last_id) VALUES (?, ?) "
                + "ON CONFLICT (model) DO UPDATE SET last_id = CASE")) {
            String model = str(params[0]);
            int candidate = num(params[1]);
            if (candidate > visibleSeq(db, tx, model)) writeSeq(db, tx, model, candidate);
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_record")) {
            writeCell(db, tx, str(params[0]), num(params[1]), str(params[2]));
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_seq")) {
            writeSeq(db, tx, str(params[0]), num(params[1]));
            return 1;
        }
        if (cmd.startsWith("UPDATE jodoo_seq SET last_id=?")) {
            String model = str(params[1]);
            if (visibleSeq(db, tx, model) == 0) return 0;
            writeSeq(db, tx, model, num(params[0]));
            return 1;
        }
        if (cmd.startsWith("DELETE FROM jodoo_record")) {
            String model = str(params[0]);
            int count = 0;
            for (int i = 1; i < params.length; i++) {
                int id = num(params[i]);
                if (visibleCell(db, tx, model, id) != null) {
                    writeCell(db, tx, model, id, null);
                    count++;
                }
            }
            return count;
        }
        if (cmd.equals("SELECT 1")) return 0;
        throw new SQLException("unsupported statement: " + sql);
    }

    private static String visibleCell(Database db, TxState tx, String model, int id) {
        if (tx != null) {
            Map<Integer, String> staged = tx.records.get(model);
            if (staged != null && staged.containsKey(id)) return staged.get(id);
        }
        Map<Integer, String> table = db.records.get(model);
        return table == null ? null : table.get(id);
    }

    private static Map<Integer, String> visibleTable(Database db, TxState tx, String model) {
        Map<Integer, String> committed = db.records.get(model);
        Map<Integer, String> out = new LinkedHashMap<>();
        if (committed != null) out.putAll(committed);
        if (tx != null) {
            Map<Integer, String> staged = tx.records.get(model);
            if (staged != null)
                for (Map.Entry<Integer, String> e : staged.entrySet())
                    if (e.getValue() == null) out.remove(e.getKey());
                    else out.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static int visibleSeq(Database db, TxState tx, String model) {
        if (tx != null && tx.seq.containsKey(model)) return tx.seq.get(model);
        AtomicInteger v = db.seq.get(model);
        return v == null ? 0 : v.get();
    }

    private static int allocateSeq(Database db, String model) {
        AtomicInteger cur = db.seq.computeIfAbsent(model, k -> new AtomicInteger(0));
        synchronized (cur) { return cur.incrementAndGet(); }
    }

    private static String revKey(String model, int id) { return model + "#" + id; }

    private static long visibleRev(Database db, TxState tx, String model, int id) {
        if (visibleCell(db, tx, model, id) == null) return 0;
        String key = revKey(model, id);
        if (tx != null && tx.revs.containsKey(key)) return tx.revs.get(key);
        return db.revs.getOrDefault(key, 1L);
    }

    private static void writeCell(Database db, TxState tx, String model, int id, String data) {
        String key = revKey(model, id);
        if (tx == null) {
            writeCommittedCell(db, model, id, data);
            if (data == null) db.revs.remove(key);
            else db.revs.merge(key, 1L, Long::sum);
        } else {
            tx.records.computeIfAbsent(model, k -> new java.util.HashMap<>()).put(id, data);
            tx.revs.merge(key, 1L, Long::sum);
        }
    }

    private static void writeCommittedCell(Database db, String model, int id, String data) {
        if (data == null) {
            Map<Integer, String> table = db.records.get(model);
            if (table != null) table.remove(id);
        } else {
            db.records.computeIfAbsent(model, k -> new LinkedHashMap<>()).put(id, data);
        }
    }

    private static void writeSeq(Database db, TxState tx, String model, int value) {
        if (tx == null) db.seq.put(model, new AtomicInteger(value));
        else tx.seq.put(model, value);
    }

    private static void acquireRowLocks(Database db, TxState tx, String model,
                                        List<Integer> ids, boolean nowait) throws SQLException {
        if (tx == null) return;
        List<String> keys = new ArrayList<>();
        for (int id : ids) keys.add(revKey(model, id));
        Collections.sort(keys);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (String key : keys) {
            RowLock lock = db.locks.computeIfAbsent(key, k -> new RowLock());
            synchronized (lock) {
                while (lock.owner != null && lock.owner != tx) {
                    if (nowait) throw new SQLException("could not obtain lock on row " + key, "55P03");
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) throw new SQLException("lock timeout on row " + key, "55P03");
                    try {
                        lock.wait(Math.min(remaining / 1_000_000L, 100));
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("lock wait interrupted on row " + key, "55P03", ie);
                    }
                }
                lock.owner = tx;
                tx.locks.add(key);
            }
        }
    }

    private static void releaseRowLocks(Database db, TxState tx) {
        if (tx == null) return;
        for (String key : tx.locks) {
            RowLock lock = db.locks.get(key);
            if (lock == null) continue;
            synchronized (lock) {
                if (lock.owner == tx) { lock.owner = null; lock.notifyAll(); }
            }
        }
        tx.locks.clear();
    }

    /** Stable 64-bit FNV-1a key mirroring {@code JdbcStore.advisoryKey}. */
    private static long advisoryKey(String text) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < text.length(); i++) {
            hash ^= text.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    /** Blocks like PostgreSQL {@code pg_advisory_xact_lock} until the owning tx commits or rolls back. */
    private static void acquireAdvisoryLock(Database db, TxState tx, long key) throws SQLException {        if (tx == null) return;
        Object monitor = db.advisoryLocks;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        synchronized (monitor) {
            while (true) {
                Object owner = db.advisoryLocks.get(key);
                if (owner == null || owner == tx) {
                    db.advisoryLocks.put(key, tx);
                    tx.advisoryLocks.add(key);
                    return;
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new SQLException("advisory lock timeout on " + key, "55P03");
                try {
                    monitor.wait(Math.min(remaining / 1_000_000L, 100));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("advisory lock wait interrupted on " + key, "55P03", ie);
                }
            }
        }
    }

    private static void releaseAdvisoryLocks(Database db, TxState tx) {
        if (tx == null || tx.advisoryLocks.isEmpty()) return;
        Object monitor = db.advisoryLocks;
        synchronized (monitor) {
            for (Long key : tx.advisoryLocks)
                if (db.advisoryLocks.get(key) == tx) db.advisoryLocks.remove(key);
            tx.advisoryLocks.clear();
            monitor.notifyAll();
        }
    }

    private static void commit(Database db, TxState tx) {
        if (tx == null) return;
        releaseRowLocks(db, tx);
        db.commits.incrementAndGet();
        for (Map.Entry<String, Map<Integer, String>> e : tx.records.entrySet())
            for (Map.Entry<Integer, String> row : e.getValue().entrySet())
                writeCommittedCell(db, e.getKey(), row.getKey(), row.getValue());
        for (Map.Entry<String, Long> e : tx.revs.entrySet()) {
            long rev = e.getValue();
            if (db.records.getOrDefault(e.getKey().split("#", 2)[0], Map.of())
                    .containsKey(Integer.parseInt(e.getKey().split("#", 2)[1])))
                db.revs.merge(e.getKey(), rev, Long::sum);
            else db.revs.remove(e.getKey());
        }
        for (Map.Entry<String, Integer> e : tx.seq.entrySet()) {
            AtomicInteger cur = db.seq.get(e.getKey());
            if (cur == null || cur.get() < e.getValue()) writeSeq(db, null, e.getKey(), e.getValue());
        }
        tx.records.clear();
        tx.revs.clear();
        tx.seq.clear();
        releaseAdvisoryLocks(db, tx);
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) { return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o)); }

    /** Cursor-facing fixed query returning labeled model, id and data columns. */
    private static ResultSet cursorQuery(Database db, String sql, Object[] params, TxState tx)
            throws SQLException {
        String model = str(params[0]);
        List<List<String>> out = new ArrayList<>();
        Map<Integer, String> table = visibleTable(db, tx, model);
        for (Map.Entry<Integer, String> e : new java.util.TreeMap<>(table).entrySet())
            out.add(List.of(model, String.valueOf(e.getKey()), e.getValue()));
        return result(out, List.of("model", "id", "data"));
    }

    private static ResultSet result(List<List<String>> rows) {
        return result(rows, List.of());
    }

    private static ResultSet result(List<List<String>> rows, List<String> labels) {
        int[] idx = {-1};
        List<String> cols = labels.isEmpty() && !rows.isEmpty()
                ? java.util.stream.IntStream.rangeClosed(1, rows.get(0).size())
                        .mapToObj(i -> "c" + i).toList()
                : labels;
        return proxy(ResultSet.class, (p, m, args) -> {
            switch (m.getName()) {
                case "next": return ++idx[0] < rows.size();
                case "getString":
                case "getObject":
                case "getInt":
                case "getLong": {
                    if (idx[0] < 0 || idx[0] >= rows.size())
                        return m.getName().equals("getString") ? null
                                : m.getName().equals("getLong") ? 0L : 0;
                    List<String> row = rows.get(idx[0]);
                    int col = args != null && args.length > 0 && args[0] instanceof Number n ? n.intValue() : 1;
                    String value = col >= 1 && col <= row.size() ? row.get(col - 1) : null;
                    return switch (m.getName()) {
                        case "getInt" -> value == null ? 0 : Integer.parseInt(value);
                        case "getLong" -> value == null ? 0L : Long.parseLong(value);
                        default -> value;
                    };
                }
                case "getMetaData": return metadata(cols);
                case "close": return null;
                default: return stub(m);
            }
        });
    }

    private static java.sql.DatabaseMetaData databaseMetadata() {
        return proxy(java.sql.DatabaseMetaData.class, (p, m, args) -> {
            if ("getDatabaseProductName".equals(m.getName())) return "PostgreSQL";
            return stub(m);
        });
    }

    private static ResultSetMetaData metadata(List<String> labels) {
        return proxy(ResultSetMetaData.class, (p, m, args) -> {
            switch (m.getName()) {
                case "getColumnCount": return labels.size();
                case "getColumnLabel":
                case "getColumnName": {
                    int col = args != null && args.length > 0 && args[0] instanceof Number n
                            ? n.intValue() : 1;
                    return col >= 1 && col <= labels.size() ? labels.get(col - 1) : "c" + col;
                }
                default: return stub(m);
            }
        });
    }

    private static <T> T proxy(Class<T> iface, InvocationHandler handler) {
        return iface.cast(Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler));
    }

    private static Object stub(Method m) {
        Class<?> r = m.getReturnType();
        if (r == boolean.class) return false;
        if (r == int.class) return 0;
        if (r == long.class) return 0L;
        return null;
    }
}
