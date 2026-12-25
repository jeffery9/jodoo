package jodoo.core.http;

import jodoo.core.db.DatabaseCatalog;
import jodoo.core.ir.AclService;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.store.Json;
import jodoo.core.store.Store;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * R19/R20: per-database runtime holders, catalog operations and dbfilter routing.
 * Lives in {@code http} so it can compose RpcServer without creating a package cycle.
 */
public final class DatabaseManager {
    /** One isolated runtime per database: no shared RegistryManager or Store. */
    public record Holder(String name, Store store, RegistryManager manager,
                         ModuleManager modules, AclService acl, RpcServer rpc) {}

    private final DatabaseCatalog catalog;
    private final Pattern filter;
    private final String pinnedDb;
    private final Set<String> staticList;
    private final int maxDatabases;
    private final Function<String, Holder> factory;
    private Function<String, String> sessionDb;
    private Function<String, Integer> sessionUid;
    private final ConcurrentHashMap<String, Holder> holders = new ConcurrentHashMap<>();

    public DatabaseManager(DatabaseCatalog catalog, String dbFilter, String pinnedDb,
                           String dbList, int maxDatabases, Function<String, Holder> factory,
                           Function<String, String> sessionDb, Function<String, Integer> sessionUid) {
        if (catalog == null || factory == null) throw new IllegalArgumentException("catalog and factory are required");
        this.catalog = catalog;
        this.filter = Pattern.compile(dbFilter == null || dbFilter.isBlank() ? "^.*$" : dbFilter);
        this.pinnedDb = pinnedDb == null ? "" : pinnedDb.trim();
        if (!this.pinnedDb.isEmpty()) DatabaseCatalog.validate(this.pinnedDb);
        this.staticList = new LinkedHashSet<>();
        if (dbList != null && !dbList.isBlank())
            for (String part : dbList.split(",")) {
                String name = part.trim();
                if (!name.isEmpty()) { DatabaseCatalog.validate(name); staticList.add(name); }
            }
        if (maxDatabases < 1 || maxDatabases > 256)
            throw new IllegalArgumentException("invalid maxDatabases: " + maxDatabases);
        this.maxDatabases = maxDatabases;
        this.factory = factory;
        this.sessionDb = sessionDb == null ? c -> null : sessionDb;
        this.sessionUid = sessionUid == null ? c -> null : sessionUid;
    }

    /** Databases visible to this process under dbfilter, dbList and the identifier allowlist. */
    public List<String> list() throws Exception {
        List<String> out = new ArrayList<>();
        for (String name : catalog.list()) {
            if (!DatabaseCatalog.NAME.matcher(name).matches()) continue;
            if (!staticList.isEmpty() && !staticList.contains(name)) continue;
            if (!filter.matcher(name).matches()) continue;
            out.add(name);
        }
        java.util.Collections.sort(out);
        return out;
    }

    public boolean exists(String name) throws Exception { return catalog.exists(name); }

    /** Activates and returns an isolated holder for one database. */
    public synchronized Holder resolve(String requested) throws Exception {
        String db = requested == null || requested.isBlank() ? null : requested.trim();
        if (!pinnedDb.isEmpty()) {
            if (db != null && !pinnedDb.equals(db))
                throw new IllegalArgumentException("database is pinned to " + pinnedDb);
            return holderFor(pinnedDb);
        }
        if (db == null) {
            List<String> visible = list();
            if (visible.size() != 1)
                throw new IllegalArgumentException("database selection required");
            return holderFor(visible.get(0));
        }
        DatabaseCatalog.validate(db);
        if (!filter.matcher(db).matches())
            throw new IllegalArgumentException("database rejected by dbfilter: " + db);
        if (!staticList.isEmpty() && !staticList.contains(db))
            throw new IllegalArgumentException("database rejected by dbList: " + db);
        if (!catalog.exists(db)) throw new IllegalArgumentException("unknown database: " + db);
        return holderFor(db);
    }

    public synchronized Holder create(String name, String template) throws Exception {
        DatabaseCatalog.validate(name);
        if (!pinnedDb.isEmpty()) throw new IllegalArgumentException("database is pinned to " + pinnedDb);
        catalog.create(name, template);
        return holderFor(name);
    }

    public synchronized boolean drop(String name) throws Exception {
        DatabaseCatalog.validate(name);
        if (!pinnedDb.isEmpty()) throw new IllegalArgumentException("database is pinned to " + pinnedDb);
        catalog.drop(name);
        return holders.remove(name) != null;
    }

    public int holderCount() { return holders.size(); }
    public String pinnedDb() { return pinnedDb; }
    public Pattern filter() { return filter; }

    /** Attaches session-derived db binding and uid checks (called by JodooServer). */
    public DatabaseManager withSessionAccess(Function<String, String> sessionDb,
                                             Function<String, Integer> sessionUid) {
        if (sessionDb != null) this.sessionDb = sessionDb;
        if (sessionUid != null) this.sessionUid = sessionUid;
        return this;
    }

    private Holder holderFor(String name) {
        Holder existing = holders.get(name);
        if (existing != null) return existing;
        if (holders.size() >= maxDatabases)
            throw new IllegalArgumentException("maxDatabases reached: " + maxDatabases);
        return holders.computeIfAbsent(name, factory);
    }

    /** Resolves the request's database and delegates to that database's RpcServer. */
    public RpcServer.Reply dispatch(String method, String path, String query, String body,
                                    String cookie, Function<RpcServer, RpcServer.Reply> handler) {
        try {
            if (path.startsWith("/web/database/")) return databaseRoute(method, path, body, cookie);
            String requested = requestDb(query, body, cookie);
            return handler.apply(resolve(requested).rpc());
        } catch (IllegalArgumentException e) {
            return new RpcServer.Reply(400, Json.stringify(Map.of("error", e.getMessage())));
        } catch (Exception e) {
            return new RpcServer.Reply(500, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private String requestDb(String query, String body, String cookie) {
        String fromQuery = queryParam(query, "db");
        if (fromQuery != null && !fromQuery.isBlank()) return fromQuery.trim();
        try {
            if (body != null && !body.isBlank()) {
                Object params = Json.object(body).get("params");
                if (params instanceof Map<?, ?> m && m.get("db") != null)
                    return String.valueOf(m.get("db")).trim();
            }
        } catch (RuntimeException ignored) {
            // non-JSON body: fall through to session binding
        }
        String fromSession = sessionDb.apply(cookie);
        return fromSession == null || fromSession.isBlank() ? null : fromSession.trim();
    }

    private RpcServer.Reply databaseRoute(String method, String path, String body, String cookie) {
        try {
            switch (path) {
                case "/web/database/list" -> {
                    return new RpcServer.Reply(200, Json.stringify(
                            Map.of("jsonrpc", "2.0", "result", list())));
                }
                case "/web/database/selector" -> {
                    return new RpcServer.Reply(200, Json.stringify(
                            Map.of("jsonrpc", "2.0", "result",
                                    Map.of("databases", list(), "db", pinnedDb))));
                }
                case "/web/database/create", "/web/database/drop" -> {
                    Integer uid = sessionUid.apply(cookie);
                    if (uid != null && (uid < 0 || uid != Env.SUPERUSER_ID))
                        return new RpcServer.Reply(401, Json.stringify(Map.of("error", "authentication required")));
                    Map<String, Object> params = asMap(Json.object(body == null ? "{}" : body).get("params"));
                    String name = str(params.get("name"));
                    if (path.endsWith("/create")) {
                        Holder created = create(name, str(params.get("template")));
                        return new RpcServer.Reply(200, Json.stringify(
                                Map.of("jsonrpc", "2.0", "result", created.name())));
                    }
                    boolean removed = drop(name);
                    return new RpcServer.Reply(200, Json.stringify(
                            Map.of("jsonrpc", "2.0", "result", removed)));
                }
                default -> {
                    return new RpcServer.Reply(404, Json.stringify(Map.of("error", "unknown database route")));
                }
            }
        } catch (IllegalArgumentException e) {
            return new RpcServer.Reply(400, Json.stringify(Map.of("error", e.getMessage())));
        } catch (Exception e) {
            return new RpcServer.Reply(500, Json.stringify(Map.of("error", String.valueOf(e.getMessage()))));
        }
    }

    private static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return null;
        for (String part : query.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && key.equals(part.substring(0, eq)))
                return java.net.URLDecoder.decode(part.substring(eq + 1), java.nio.charset.StandardCharsets.UTF_8);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
