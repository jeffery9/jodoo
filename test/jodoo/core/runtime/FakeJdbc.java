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
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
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
        final Map<String, AtomicInteger> seq = new ConcurrentHashMap<>();
        final List<SqlCall> calls = new CopyOnWriteArrayList<>();
        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final AtomicInteger active = new AtomicInteger();
        volatile boolean valid = true;
        volatile String fatalMessage;

        public List<SqlCall> calls() { return calls; }
        public Map<String, Map<Integer, String>> records() { return records; }

        void reset() {
            records.clear();
            seq.clear();
            calls.clear();
            created.set(0);
            closed.set(0);
            active.set(0);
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

    private static Connection connection(Database db) {
        AtomicBoolean isClosed = new AtomicBoolean();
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
                case "unwrap": return m.getReturnType().cast(p);
                case "isWrapperFor": return false;
                case "prepareStatement":
                    ensure(db, isClosed);
                    return prepared(db, (String) args[0], isClosed);
                case "createStatement": return statement(db, isClosed);
                case "toString": return "FakeConnection[" + db.created.get() + "]";
                default: return stub(m);
            }
        });
    }

    private static Statement statement(Database db, AtomicBoolean closed) {
        return proxy(Statement.class, (p, m, args) -> {
            switch (m.getName()) {
                case "execute":
                    ensure(db, closed);
                    invalidValidation(db, (String) args[0]);
                    db.calls.add(new SqlCall((String) args[0], new Object[0]));
                    run(db, (String) args[0], new Object[0]);
                    return false;
                case "executeUpdate":
                    ensure(db, closed);
                    invalidValidation(db, (String) args[0]);
                    db.calls.add(new SqlCall((String) args[0], new Object[0]));
                    return run(db, (String) args[0], new Object[0]);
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

    private static PreparedStatement prepared(Database db, String sql, AtomicBoolean closed) {
        List<Object> params = new ArrayList<>();
        return proxy(PreparedStatement.class, (p, m, args) -> {
            switch (m.getName()) {
                case "setString":
                case "setInt":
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
                    return run(db, sql, bound);
                case "executeQuery":
                    ensure(db, closed);
                    Object[] queryBound = params.toArray();
                    db.calls.add(new SqlCall(sql, queryBound));
                    return result(query(db, sql, queryBound));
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

    private static List<List<String>> query(Database db, String sql, Object[] params) throws SQLException {
        invalidValidation(db, sql);
        if (sql.startsWith("SELECT data FROM jodoo_record")) {
            String data = db.records.getOrDefault(str(params[0]), new LinkedHashMap<>()).get(num(params[1]));
            return data == null ? List.of() : List.of(List.of(data));
        }
        if (sql.startsWith("SELECT id, data FROM jodoo_record WHERE model=? AND id IN (")) {
            Map<Integer, String> table = db.records.get(str(params[0]));
            List<List<String>> out = new ArrayList<>();
            if (table != null)
                for (int i = 1; i < params.length; i++) {
                    String data = table.get(num(params[i]));
                    if (data != null) out.add(List.of(str(params[i]), data));
                }
            return out;
        }
        if (sql.startsWith("SELECT last_id FROM jodoo_seq")) {
            AtomicInteger v = db.seq.get(str(params[0]));
            return v == null ? List.of() : List.of(List.of(String.valueOf(v.get())));
        }
        if (sql.startsWith("SELECT id FROM jodoo_record")) {
            Map<Integer, String> table = db.records.get(str(params[0]));
            List<List<String>> out = new ArrayList<>();
            if (table == null) return out;
            for (Map.Entry<Integer, String> e : table.entrySet()) {
                if (sql.contains("ORDER BY id") || params.length < 2) {
                    out.add(List.of(String.valueOf(e.getKey())));
                    continue;
                }
                String field = str(params[1]);
                Object val = jodoo.core.Json.object(e.getValue()).get(field);
                boolean match;
                if (sql.contains("regexp_replace")) {
                    double expected = ((Number) params[3]).doubleValue();
                    match = val instanceof Number || val instanceof Boolean || val instanceof String;
                    if (match) match = Double.compare(jodoo.core.Values.num(val), expected) == 0;
                } else if (sql.contains("IS NULL")) {
                    match = val == null;
                } else {
                    match = val instanceof String && val.equals(str(params[3]));
                }
                if (match) out.add(List.of(String.valueOf(e.getKey())));
            }
            return out;
        }
        if (sql.equals("SELECT 1")) return List.of(List.of("1"));
        throw new SQLException("unsupported query: " + sql);
    }

    private static int run(Database db, String sql, Object[] params) throws SQLException {
        String suffix = " ON CONFLICT DO NOTHING";
        String cmd = sql.endsWith(suffix) ? sql.substring(0, sql.length() - suffix.length()) : sql;
        if (cmd.startsWith("CREATE TABLE")) return 0;
        if (cmd.startsWith("UPDATE jodoo_record SET data=?")) {
            Map<Integer, String> table = db.records.get(str(params[1]));
            if (table == null || !table.containsKey(num(params[2]))) return 0;
            table.put(num(params[2]), str(params[0]));
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_record")) {
            db.records.computeIfAbsent(str(params[0]), k -> new LinkedHashMap<>())
                    .put(num(params[1]), str(params[2]));
            return 1;
        }
        if (cmd.startsWith("INSERT INTO jodoo_seq")) {
            db.seq.put(str(params[0]), new AtomicInteger(num(params[1])));
            return 1;
        }
        if (cmd.startsWith("UPDATE jodoo_seq SET last_id=?")) {
            AtomicInteger v = db.seq.get(str(params[1]));
            if (v == null) return 0;
            v.set(num(params[0]));
            return 1;
        }
        if (cmd.startsWith("DELETE FROM jodoo_record")) {
            Map<Integer, String> table = db.records.get(str(params[0]));
            return table == null || table.remove(num(params[1])) == null ? 0 : 1;
        }
        if (cmd.equals("SELECT 1")) return 0;
        throw new SQLException("unsupported statement: " + sql);
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static int num(Object o) { return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o)); }

    private static ResultSet result(List<List<String>> rows) {
        int[] idx = {-1};
        return proxy(ResultSet.class, (p, m, args) -> {
            switch (m.getName()) {
                case "next": return ++idx[0] < rows.size();
                case "getString":
                case "getInt": {
                    if (idx[0] < 0 || idx[0] >= rows.size()) return m.getName().equals("getInt") ? 0 : null;
                    List<String> row = rows.get(idx[0]);
                    int col = args != null && args.length > 0 && args[0] instanceof Number n ? n.intValue() : 1;
                    String value = col >= 1 && col <= row.size() ? row.get(col - 1) : null;
                    return m.getName().equals("getInt") ? (value == null ? 0 : Integer.parseInt(value)) : value;
                }
                case "close": return null;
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
