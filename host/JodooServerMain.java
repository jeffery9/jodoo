package jodoo.host;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.store.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.ir.AclService;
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
            if ("--set".equals(arg)) {
                if (++i >= args.length) throw new IllegalArgumentException("--set requires key=value");
                set(args[i]);
                continue;
            }
            if (arg.startsWith("--set=")) {
                set(arg.substring("--set=".length()));
                continue;
            }
            throw new IllegalArgumentException("unknown argument: " + arg);
        }

        String source = configPath == null ? DEFAULT_CONFIG : configPath;
        JodooConfig config = configPath == null
                ? JodooConfig.loadIfExists(Path.of(DEFAULT_CONFIG))
                : JodooConfig.load(Path.of(configPath));
        if (!config.server().httpEnabled() && !config.worker().enabled())
            throw new IllegalArgumentException(
                    "both http and cron roles are disabled; enable server.httpEnabled or worker.enabled");

        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        if (checkOnly) {
            printCheck(config, manager);
            return;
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
        WebApp webApp = new WebApp(manager, store, modules, acl);
        RpcServer rpc = new RpcServer(manager, store, modules, true, true, true, sync, acl, webApp);
        WorkerSupervisor supervisor = new WorkerSupervisor(config, manager, store, rpc, sync);
        Runtime.getRuntime().addShutdownHook(new Thread(supervisor::stop, "jodoo-shutdown"));

        supervisor.start();
        System.out.println("jodoo started (generation=" + manager.generation()
                + ", models=" + manager.current().models.size() + ")");
        System.out.println("  roles: " + String.join(", ",
                supervisor.roles().stream().map(r -> r.kind()).toList()));
        System.out.println("  config: " + source);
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
        System.out.println("  Press Ctrl+C or send SIGTERM to drain and stop.");
        System.out.flush();

        new CountDownLatch(1).await();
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
        Properties effective = config.toProperties();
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
                  --config <file>        Load an explicit UTF-8 .properties file (required if present)
                  --store-dir <dir>      Share a pure-JDK file-backed Store across OS processes
                  --jdbc-url <url>       Share a JDBC database Store (e.g. PostgreSQL)
                  --jdbc-user <user>     JDBC user (or JODOO_JDBC_USER)
                  --jdbc-password <pwd>  JDBC password (or JODOO_JDBC_PASSWORD)
                  --set <key=value>      Override one of the 29 JodooConfig keys (highest precedence)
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
