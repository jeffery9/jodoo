package jodoo.core.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Odoo-style {@code sql_db.Cursor} facade over a pooled JDBC connection.
 * Only one parameterized statement is allowed per call; values are always bound
 * as parameters and never interpolated into executed SQL. A cursor bound to a
 * {@link Store.Tx} shares that transaction's connection and never commits or
 * rolls back outside {@code Env}'s undo boundary.
 */
public final class Cursor implements AutoCloseable {
    private final Connection conn;
    private final boolean ownsConnection;
    private final Runnable onWrite;
    private PreparedStatement current;
    private List<String> columns = List.of();
    private List<List<Object>> rows = List.of();
    private int index;
    private int rowcount;
    private boolean closed;

    /** Wraps a borrowed JDBC connection; callers own its close lifecycle. */
    public static Cursor of(Connection conn, boolean ownsConnection, Runnable onWrite) {
        if (conn == null) throw new IllegalArgumentException("connection is required");
        return new Cursor(conn, ownsConnection, onWrite);
    }

    Cursor(Connection conn, boolean ownsConnection, Runnable onWrite) {
        this.conn = conn;
        this.ownsConnection = ownsConnection;
        this.onWrite = onWrite;
    }

    /** Executes one parameterized statement and returns its affected/result row count. */
    public int execute(String sql, Object... params) throws SQLException {
        ensureOpen();
        String statement = validate(sql, params == null ? 0 : params.length);
        String verb = firstWord(statement);
        closeStatement();
        try {
            PreparedStatement st = conn.prepareStatement(statement);
            current = st;
            if (params != null)
                for (int i = 0; i < params.length; i++) st.setObject(i + 1, params[i]);
            if ("SELECT".equals(verb) || "WITH".equals(verb)) {
                try (ResultSet rs = st.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int count = meta.getColumnCount();
                    List<String> labels = new ArrayList<>(count);
                    for (int i = 1; i <= count; i++) labels.add(meta.getColumnLabel(i));
                    List<List<Object>> fetched = new ArrayList<>();
                    while (rs.next()) {
                        List<Object> row = new ArrayList<>(count);
                        for (int i = 1; i <= count; i++) row.add(rs.getObject(i));
                        fetched.add(List.copyOf(row));
                    }
                    columns = List.copyOf(labels);
                    rows = List.copyOf(fetched);
                }
                rowcount = rows.size();
            } else {
                rowcount = st.executeUpdate();
                columns = List.of();
                rows = List.of();
                if (onWrite != null) onWrite.run();
            }
            index = 0;
            return rowcount;
        } catch (SQLException e) {
            closeStatement();
            throw e;
        }
    }

    /** Returns the next row as a positional list, or {@code null} when exhausted. */
    public List<Object> fetchone() throws SQLException {
        ensureOpen();
        return index < rows.size() ? rows.get(index++) : null;
    }

    /** Returns all remaining rows as positional lists. */
    public List<List<Object>> fetchall() throws SQLException {
        ensureOpen();
        List<List<Object>> out = new ArrayList<>(rows.subList(index, rows.size()));
        index = rows.size();
        return List.copyOf(out);
    }

    /** Returns all remaining rows as maps keyed by column label. */
    public List<Map<String, Object>> dictfetchall() throws SQLException {
        ensureOpen();
        List<Map<String, Object>> out = new ArrayList<>();
        while (index < rows.size()) {
            List<Object> row = rows.get(index++);
            Map<String, Object> dict = new LinkedHashMap<>();
            for (int i = 0; i < row.size(); i++) {
                String label = i < columns.size() ? columns.get(i) : "c" + (i + 1);
                dict.put(label, row.get(i));
            }
            out.add(dict);
        }
        return List.copyOf(out);
    }

    /** Formats bound parameters as escaped SQL literals for inspection only; never executes. */
    public String mogrify(String sql, Object... params) {
        int count = params == null ? 0 : params.length;
        String statement = validate(sql, count);
        StringBuilder out = new StringBuilder();
        int p = 0;
        boolean quoted = false;
        for (int i = 0; i < statement.length(); i++) {
            char c = statement.charAt(i);
            if (c == '\'') {
                quoted = !quoted;
                out.append(c);
            } else if (c == '?' && !quoted) {
                out.append(literal(params[p++]));
            } else out.append(c);
        }
        return out.toString();
    }

    public int rowcount() { return rowcount; }

    public boolean autocommit() throws SQLException {
        ensureOpen();
        return conn.getAutoCommit();
    }

    /** Changes autocommit only on standalone cursors; Env-bound cursors reject it. */
    public void autocommit(boolean value) throws SQLException {
        ensureOpen();
        if (!ownsConnection)
            throw new IllegalStateException("autocommit cannot be changed inside an Env transaction");
        conn.setAutoCommit(value);
    }

    /** Returns the JDBC driver's database product name, or empty when unavailable. */
    public String productName() {
        try {
            return conn.getMetaData() == null ? ""
                    : String.valueOf(conn.getMetaData().getDatabaseProductName());
        } catch (SQLException e) {
            return "";
        }
    }

    @Override
    public void close() throws SQLException {
        if (closed) return;
        closed = true;
        try {
            closeStatement();
        } finally {
            if (ownsConnection) conn.close();
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("cursor is closed");
    }

    private void closeStatement() throws SQLException {
        if (current != null) {
            try { current.close(); }
            finally { current = null; }
        }
    }

    /** Rejects stacked statements, comments, unsupported verbs and placeholder mismatches. */
    public static String validate(String sql, int paramCount) {
        if (sql == null || sql.isBlank())
            throw new IllegalArgumentException("SQL statement is required");
        String s = sql.trim();
        if (s.endsWith(";")) s = s.substring(0, s.length() - 1).trim();
        if (s.isEmpty() || s.indexOf(';') >= 0 || s.contains("--")
                || s.contains("/*") || s.contains("*/"))
            throw new IllegalArgumentException("only a single plain SQL statement is allowed");
        switch (firstWord(s)) {
            case "SELECT", "WITH", "INSERT", "UPDATE", "DELETE" -> { }
            default -> throw new IllegalArgumentException("unsupported SQL statement: " + firstWord(s));
        }
        int placeholders = 0;
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'') quoted = !quoted;
            else if (c == '?' && !quoted) placeholders++;
        }
        if (quoted) throw new IllegalArgumentException("unterminated SQL string literal");
        if (placeholders != paramCount)
            throw new IllegalArgumentException("parameter count mismatch: expected "
                    + placeholders + ", got " + paramCount);
        return s;
    }

    private static String firstWord(String sql) {
        int i = 0;
        while (i < sql.length() && Character.isWhitespace(sql.charAt(i))) i++;
        int start = i;
        while (i < sql.length() && Character.isLetterOrDigit(sql.charAt(i))) i++;
        return sql.substring(start, i).toUpperCase(Locale.ROOT);
    }

    private static String literal(Object v) {
        if (v == null) return "NULL";
        if (v instanceof Boolean b) return b ? "TRUE" : "FALSE";
        if (v instanceof Number n) return n.toString();
        return "'" + String.valueOf(v).replace("'", "''") + "'";
    }
}
