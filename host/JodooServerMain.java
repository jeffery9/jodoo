package jodoo.host;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.config.ConfigCodec;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.db.DatabaseCatalog;
import jodoo.core.http.DatabaseManager;
import jodoo.core.ir.AclService;
import jodoo.core.ir.AttachmentFilestore;
import jodoo.core.message.WebhookEventSource;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.store.ConnectionPool;
import jodoo.core.store.PoolConfig;
import jodoo.core.store.JdbcStore;
import jodoo.core.runtime.PgRegistrySignal;
import jodoo.core.runtime.PollRegistrySignal;
import jodoo.core.runtime.RegistrySignal;
import jodoo.core.runtime.RegistrySync;
import jodoo.core.http.WorkerSupervisor;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;
import jodoo.core.worker.WorkerDefs;
import jodoo.core.http.RegistryPresets;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;

/**
 * Host-side startup entry point for jodoo's {@code http} and {@code cron} worker roles.
 *
 * <p>This launcher lives outside production {@code src/}: the core ships no {@code main}
 * method, and the host owns process startup, shutdown and composition. It loads
 * {@link JodooConfig}, composes the full opt-in model family (meta-model, IR, Odoo base
 * {@code res.*}, and worker models), and supervises both roles through
 * {@link WorkerSupervisor}. A JVM shutdown hook drains HTTP requests and jobs on
 * {@code SIGINT}/{@code SIGTERM}.</p>
 */
public final class JodooServerMain {
    private static final String DEFAULT_CONFIG = "jodoo.properties";

    private JodooServerMain() {}

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            usage();
            System.exit(2);
        } catch (IOException e) {
            System.err.println("error: " + e.getMessage());
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException, InterruptedException {
        String configPath = null;
        String storeDir = null;
        String jdbcUrl = null;
        String jdbcUser = null;
        String jdbcPassword = null;
        boolean checkOnly = false;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("-h".equals(arg) || "--help".equals(arg)) { usage(); return; }
            if ("--check".equals(arg)) { checkOnly = true; continue; }
            if ("--config".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--config requires a path");
                configPath = args[i];
                continue;
            }
            if (arg.startsWith("--config=")) {
                configPath = arg.substring("--config=".length());
                continue;
            }
            if ("--store-dir".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--store-dir requires a path");
                storeDir = args[i];
                continue;
            }
            if (arg.startsWith("--store-dir=")) {
                storeDir = arg.substring("--store-dir=".length());
                continue;
            }
            if ("--jdbc-url".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--jdbc-url requires a JDBC URL");
                jdbcUrl = args[i];
                continue;
            }
            if (arg.startsWith("--jdbc-url=")) { jdbcUrl = arg.substring("--jdbc-url=".length()); continue; }
            if ("--jdbc-user".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--jdbc-user requires a user");
                jdbcUser = args[i];
                continue;
            }
            if (arg.startsWith("--jdbc-user=")) { jdbcUser = arg.substring("--jdbc-user=".length()); continue; }
            if ("--jdbc-password".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--jdbc-password requires a password");
                jdbcPassword = args[i];
                continue;
            }
            if (arg.startsWith("--jdbc-password=")) { jdbcPassword = arg.substring("--jdbc-password=".length()); continue; }
            if ("--db-name".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--db-name requires a name");
                System.setProperty("server.dbName", args[i]);
                continue;
            }
            if (arg.startsWith("--db-name=")) { System.setProperty("server.dbName", arg.substring("--db-name=".length())); continue; }
            if ("--db-filter".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--db-filter requires a regex");
                System.setProperty("server.dbFilter", args[i]);
                continue;
            }
            if (arg.startsWith("--db-filter=")) { System.setProperty("server.dbFilter", arg.substring("--db-filter=".length())); continue; }
            if ("--db-list".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--db-list requires a comma-separated list");
                System.setProperty("server.dbList", args[i]);
                continue;
            }
            if (arg.startsWith("--db-list=")) { System.setProperty("server.dbList", arg.substring("--db-list=".length())); continue; }
            if ("--set".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--set requires key=value");
                set(args[i]);
                continue;
            }
            if (arg.startsWith("--set=")) {
                set(arg.substring("--set=".length()));
                continue;
            }
            if (arg.startsWith("--") && arg.indexOf('=') > 2) {
                int eq = arg.indexOf('=');
                String key = arg.substring(2, eq).trim();
                if (JodooConfig.KEYS.contains(key)) {
                    System.setProperty(key, arg.substring(eq + 1).trim());
                    continue;
                }
            }
            throw new IllegalArgumentException("unknown argument: " + arg);
        }

        JodooConfig.Reloadable reloadable = configPath == null ? null
                : JodooConfig.reloadable(Path.of(configPath));
        JodooConfig config = reloadable == null
                ? JodooConfig.loadIfExists(Path.of(DEFAULT_CONFIG))
                : reloadable.current();
        if (!config.server().httpEnabled() && !config.worker().enabled())
            throw new IllegalArgumentException(
                    "both http and cron roles are disabled; enable server.httpEnabled or worker.enabled");

        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        if (checkOnly) {
            printCheck(config, manager);
            return;
        }
        try {
            AiProviderComposition.registerKey(null);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("cannot register AI provider masking key", e);
        }

        String effectiveJdbcUrl = firstNonBlank(jdbcUrl, System.getenv("JODOO_JDBC_URL"));
        String effectiveJdbcUser = firstNonBlank(jdbcUser, System.getenv("JODOO_JDBC_USER"));
        String effectiveJdbcPassword = firstNonBlank(jdbcPassword, System.getenv("JODOO_JDBC_PASSWORD"));
        PoolConfig.Builder poolConfig = PoolConfig.builder();
        if ("true".equalsIgnoreCase(System.getenv("JODOO_POOL_TEST_ON_BORROW")))
            poolConfig.testOnBorrow(true);
        ConnectionPool pool = effectiveJdbcUrl == null ? null
                : new ConnectionPool(effectiveJdbcUrl, effectiveJdbcUser == null ? "" : effectiveJdbcUser,
                        effectiveJdbcPassword == null ? "" : effectiveJdbcPassword, poolConfig.build());
        Store store = pool != null ? new JdbcStore(pool)
                : (storeDir == null ? new MemoryStore() : new FileStore(Path.of(storeDir)));
        RegistrySignal signal = config.registry().notifyMode() == RegistrySyncConfig.NotifyMode.PG_NOTIFY
                ? pgSignal(config, pool)
                : new PollRegistrySignal(config.registry().notifyChannel());
        RegistrySync sync = config.registry().enabled()
                ? new RegistrySync(manager, store, config.registry(), signal) : null;
        ModuleManager modules = new ModuleManager(manager, store);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.restore(store);
        AclService acl = new AclService();
        AttachmentFilestore filestore = filestore(config);
        WebApp webApp = new WebApp(manager, store, modules, acl, filestore);
        RpcServer rpc = new RpcServer(manager, store, modules, true, true, true, sync, acl, webApp)
                .withAi(config.server());
        DbSettings db = new DbSettings(config, effectiveJdbcUrl, effectiveJdbcUser,
                effectiveJdbcPassword, storeDir);
        DatabaseManager databases = db.active
                ? databases(config, db, poolConfig.build(), manager, store, modules, acl, rpc,
                        filestore)
                : null;
        WorkerSupervisor supervisor = new WorkerSupervisor(config, manager, store, rpc, sync, databases);
        WebhookComposition.Composition webhooks = null;
        if (config.server().webhooksEnabled()) {
            try {
                webhooks = WebhookComposition.compose(manager, store, null, config.server());
            } catch (Exception e) {
                throw new IllegalStateException("cannot compose persisted webhooks", e);
            }
            if (supervisor.http() != null)
                supervisor.http().withWebhookIngestor(webhooks.ingestor());
        }
        if (reloadable != null && supervisor.http() != null)
            supervisor.http().withReloadable(reloadable);
        Runtime.getRuntime().addShutdownHook(new Thread(supervisor::stop, "jodoo-shutdown"));

        supervisor.start();
        System.out.println("jodoo started (generation=" + manager.generation()
                + ", models=" + manager.current().models.size() + ")");
        System.out.println("  roles: " + String.join(", ",
                supervisor.roles().stream().map(r -> r.kind()).toList()));
        System.out.println("  config: " + (configPath == null ? DEFAULT_CONFIG : configPath));
        if (storeDir != null) System.out.println("  store: " + storeDir);
        if (effectiveJdbcUrl != null) System.out.println("  store: jdbc (JdbcStore)");
        if (sync != null) {
            System.out.println("  registrySync: node=" + sync.nodeId()
                    + ", poll=" + config.registry().pollIntervalMillis() + "ms"
                    + ", notify=" + config.registry().notifyMode().key());
        }
        if (supervisor.http() != null) {
            System.out.println("  http: http://" + config.server().host() + ":"
                    + supervisor.http().port()
                    + " (/web, /jsonrpc, /admin, /health, /health/live, /health/ready)");
        }
        if (webhooks != null) {
            System.out.println("  webhooks: enabled (endpoints="
                    + webhooks.hooks().describe().size() + ")");
        }
        System.out.println("  Press Ctrl+C or send SIGTERM to drain and stop.");
        System.out.flush();

        new CountDownLatch(1).await();
    }

    private record DbSettings(boolean active, String pinned, String filter,
                              String list, int maxDatabases,
                              String jdbcUrl, String jdbcUser, String jdbcPassword,
                              String storeDir) {
        DbSettings(JodooConfig config, String jdbcUrl, String jdbcUser,
                   String jdbcPassword, String storeDir) {
            this(!config.server().dbName().isBlank() || !"^.*$".equals(config.server().dbFilter())
                    || !config.server().dbList().isBlank(),
                    config.server().dbName(), config.server().dbFilter(),
                    config.server().dbList(), config.server().maxDatabases(),
                    jdbcUrl, jdbcUser, jdbcPassword, storeDir);
        }
    }

    private static DatabaseManager databases(JodooConfig config, DbSettings db, PoolConfig poolConfig,
                                             RegistryManager manager, Store store,
                                             ModuleManager modules, AclService acl, RpcServer rpc,
                                             AttachmentFilestore filestore) {
        DatabaseCatalog catalog = db.jdbcUrl() == null
                ? new DatabaseCatalog.Memory(initialDbNames(db))
                : new DatabaseCatalog.Jdbc(new ConnectionPool(db.jdbcUrl(),
                        db.jdbcUser() == null ? "" : db.jdbcUser(),
                        db.jdbcPassword() == null ? "" : db.jdbcPassword(), poolConfig));
        String webhookKey = config.server().webhooksEnabled()
                ? WebhookComposition.keyMaterial(null) : null;
        return new DatabaseManager(catalog, db.filter(), db.pinned(), db.list(), db.maxDatabases(),
                name -> {
                    if (db.pinned().equals(name))
                        return composeWebhooks(new DatabaseManager.Holder(
                                name, store, manager, modules, acl, rpc), webhookKey, config.server());
                    Store dbStore = dbStore(name, db, poolConfig);
                    RegistryManager dbMgr = RegistryPresets.withResModels(WorkerDefs.defs());
                    new jodoo.core.meta.MetaAdmin(dbMgr, dbStore,
                            jodoo.core.orm.EnvRecordOps.factory(dbMgr, dbStore));
                    ModuleManager dbModules = new ModuleManager(dbMgr, dbStore);
                    WebBackend.installAuto(dbModules);
                    AddonPackage.registerAll(dbModules);
                    dbModules.restore(dbStore);
                    AclService dbAcl = new AclService();
                    WebApp dbWeb = new WebApp(dbMgr, dbStore, dbModules, dbAcl,
                            filestore == null ? null : filestore.forDatabase(name));
                    RpcServer dbRpc = new RpcServer(dbMgr, dbStore, dbModules, true, true, true,
                            null, dbAcl, dbWeb).withAi(config.server())
                            .withApiTokens(config.server().apiTokensEnabled());
                    return composeWebhooks(new DatabaseManager.Holder(
                            name, dbStore, dbMgr, dbModules, dbAcl, dbRpc), webhookKey, config.server());
                }, c -> null, c -> null);
    }

    /** Composes the webhook event sources on one database view's isolated runtime. */
    private static DatabaseManager.Holder composeWebhooks(DatabaseManager.Holder holder,
                                                          String keyMaterial,
                                                          jodoo.core.config.ServerConfig server) {
        if (keyMaterial == null) return holder;
        try {
            if (!(holder.manager().current().automationHook instanceof WebhookEventSource))
                WebhookComposition.compose(holder.manager(), holder.store(), keyMaterial, server);
        } catch (Exception e) {
            throw new IllegalStateException("cannot compose webhooks for database "
                    + holder.name(), e);
        }
        return holder;
    }

    private static AttachmentFilestore filestore(JodooConfig config) {
        String dir = config.server().filestoreDir();
        if (dir == null || dir.isBlank()) return null;
        String db = config.server().dbName();
        AttachmentFilestore root = new AttachmentFilestore(Path.of(dir));
        return db == null || db.isBlank() ? root : root.forDatabase(db);
    }

    private static String[] initialDbNames(DbSettings db) {
        if (!db.list().isBlank()) return db.list().split(",");
        return new String[] { db.pinned().isEmpty() ? "default" : db.pinned() };
    }

    private static Store dbStore(String name, DbSettings db, PoolConfig poolConfig) {
        if (db.jdbcUrl() != null) {
            ConnectionPool pool = new ConnectionPool(DatabaseCatalog.jdbcUrlFor(db.jdbcUrl(), name),
                    db.jdbcUser() == null ? "" : db.jdbcUser(),
                    db.jdbcPassword() == null ? "" : db.jdbcPassword(), poolConfig);
            return new JdbcStore(pool);
        }
        if (db.storeDir() != null) {
            try { return new FileStore(Path.of(db.storeDir(), name)); }
            catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        }
        return new MemoryStore();
    }

    private static void printCheck(JodooConfig config, RegistryManager manager) {
        List<String> roles = new ArrayList<>();
        if (config.server().httpEnabled()) roles.add("http");
        if (config.worker().enabled()) roles.add("cron");
        System.out.println("roles: " + String.join(", ", roles));
        System.out.println("registrySync: " + (config.registry().enabled()
                ? "enabled (node=" + config.registry().nodeId()
                + ", notify=" + config.registry().notifyMode().key()
                + ", channel=" + config.registry().notifyChannel() + ")" : "disabled"));
        System.out.println("generation: " + manager.generation()
                + ", models: " + manager.current().models.size());
        Properties effective = ConfigCodec.mask(config.toProperties());
        for (String key : new TreeSet<>(effective.stringPropertyNames()))
            System.out.println("  " + key + "=" + effective.getProperty(key));
    }

    private static PgRegistrySignal pgSignal(JodooConfig config, ConnectionPool pool) {
        if (pool == null)
            throw new IllegalArgumentException(
                    "registry.notifyMode=pg_notify requires --jdbc-url or JODOO_JDBC_URL");
        return new PgRegistrySignal(pool::borrow, config.registry().notifyChannel(),
                config.registry().notifyPollMillis());
    }

    private static String firstNonBlank(String primary, String fallback) {
        return primary != null && !primary.isBlank() ? primary
                : (fallback != null && !fallback.isBlank() ? fallback : null);
    }

    private static void set(String kv) {
        int eq = kv.indexOf('=');
        if (eq <= 0) throw new IllegalArgumentException("--set requires key=value");
        String key = kv.substring(0, eq).trim();
        String value = kv.substring(eq + 1).trim();
        if (!JodooConfig.KEYS.contains(key))
            throw new IllegalArgumentException("unknown config key: " + key);
        System.setProperty(key, value);
    }

    private static void usage() {
        System.out.println("""
                Usage: ./run-server.sh [options]

                Starts the jodoo bounded HTTP server and durable cron worker pool from
                JodooConfig (defaults -> jodoo.properties -> JODOO_* env -> -D system props).

                Options:
                  --config <file>        Load an explicit .properties, .json, .toml or .yaml file (required if present)
                  --store-dir <dir>      Share a pure-JDK file-backed Store across OS processes
                  --jdbc-url <url>       Share a JDBC database Store (e.g. PostgreSQL)
                  --jdbc-user <user>     JDBC user (or JODOO_JDBC_USER)
                  --jdbc-password <pwd>  JDBC password (or JODOO_JDBC_PASSWORD)
                  --set <key=value>      Override one of the 51 JodooConfig keys (highest precedence)
                  --<key>=<value>        Override any JodooConfig key directly, e.g. --server.port=8069
                  --check                Print effective configuration and roles, then exit
                  --no-compile           Skip javac of src/ (script option)
                  -h, --help             Show this help

                Examples:
                  ./run-server.sh
                  ./run-server.sh --config jodoo.properties --set server.port=8069
                  JODOO_SERVER_PORT=8070 ./run-server.sh --check
                  ./run-server.sh --store-dir /tmp/jodoo-store --set registry.syncEnabled=true --set server.port=8069
                  ./run-server.sh --jdbc-url jdbc:postgresql://db:5432/jodoo --set registry.syncEnabled=true --set registry.notifyMode=pg_notify
                """);
    }
}
