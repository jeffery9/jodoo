package jodoo.core.db;

import jodoo.core.store.ConnectionPool;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** R19/R20: bounded PostgreSQL database catalog with strict identifier allowlist. */
public interface DatabaseCatalog {
    /** Odoo-compatible database identifiers: lowercase letters, digits and underscore, <= 63 chars. */
    Pattern NAME = Pattern.compile("^[a-z][a-z0-9_]{0,62}$");

    static void validate(String name) {
        if (name == null || !NAME.matcher(name).matches())
            throw new IllegalArgumentException("invalid database name: " + name);
    }

    List<String> list() throws Exception;
    boolean exists(String name) throws Exception;
    void create(String name, String template) throws Exception;
    void drop(String name) throws Exception;

    /** Rewrites the database segment of a PostgreSQL JDBC URL for a per-database pool. */
    static String jdbcUrlFor(String baseUrl, String dbName) {
        validate(dbName);
        int query = baseUrl.indexOf('?');
        String path = query < 0 ? baseUrl : baseUrl.substring(0, query);
        String suffix = query < 0 ? "" : baseUrl.substring(query);
        int slash = path.lastIndexOf('/');
        if (slash < 0 || !path.startsWith("jdbc:postgresql://"))
            throw new IllegalArgumentException("unsupported PostgreSQL JDBC URL: " + baseUrl);
        return path.substring(0, slash + 1) + dbName + suffix;
    }

    /** In-memory catalog for loopback tests and non-JDBC stores. */
    final class Memory implements DatabaseCatalog {
        private final Set<String> names = new LinkedHashSet<>();

        public Memory(String... initial) {
            for (String n : initial) { validate(n); names.add(n); }
        }

        @Override public synchronized List<String> list() { return List.copyOf(names); }
        @Override public synchronized boolean exists(String name) {
            validate(name);
            return names.contains(name);
        }
        @Override public synchronized void create(String name, String template) {
            validate(name);
            if (template != null && !template.isBlank()) {
                validate(template);
                if (!names.contains(template))
                    throw new IllegalArgumentException("missing template database: " + template);
            }
            if (!names.add(name)) throw new IllegalArgumentException("database already exists: " + name);
        }
        @Override public synchronized void drop(String name) {
            validate(name);
            if (!names.remove(name)) throw new IllegalArgumentException("missing database: " + name);
        }
    }

    /** PostgreSQL pg_database-backed catalog using bound parameters and validated identifiers. */
    final class Jdbc implements DatabaseCatalog {
        private final ConnectionPool pool;

        public Jdbc(ConnectionPool pool) { this.pool = pool; }

        @Override public List<String> list() throws Exception {
            List<String> out = new ArrayList<>();
            try (Connection c = pool.borrow();
                 PreparedStatement st = c.prepareStatement(
                         "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY datname");
                 ResultSet rs = st.executeQuery()) {
                while (rs.next()) out.add(rs.getString(1));
            }
            return out;
        }

        @Override public boolean exists(String name) throws Exception {
            validate(name);
            try (Connection c = pool.borrow();
                 PreparedStatement st = c.prepareStatement(
                         "SELECT 1 FROM pg_database WHERE datname = ?")) {
                st.setString(1, name);
                try (ResultSet rs = st.executeQuery()) { return rs.next(); }
            }
        }

        @Override public void create(String name, String template) throws Exception {
            validate(name);
            if (template != null && !template.isBlank()) validate(template);
            if (exists(name)) throw new IllegalArgumentException("database already exists: " + name);
            String sql = "CREATE DATABASE \"" + name + "\""
                    + (template == null || template.isBlank() ? "" : " TEMPLATE \"" + template + "\"");
            try (Connection c = pool.borrow(); Statement st = c.createStatement()) {
                st.execute(sql);
            }
        }

        @Override public void drop(String name) throws Exception {
            validate(name);
            try (Connection c = pool.borrow();
                 PreparedStatement st = c.prepareStatement("SELECT current_database()");
                 ResultSet rs = st.executeQuery()) {
                if (rs.next() && name.equals(rs.getString(1)))
                    throw new IllegalArgumentException("cannot drop the current database: " + name);
            }
            String sql = "DROP DATABASE IF EXISTS \"" + name + "\"";
            try (Connection c = pool.borrow(); Statement st = c.createStatement()) {
                st.execute(sql);
            }
        }
    }
}
