package jodoo.core.config;

import jodoo.core.config.ServerConfig;
import jodoo.core.config.WorkerConfig;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Immutable startup configuration for the HTTP server and background worker,
 * loaded from UTF-8 Java {@code .properties} sources with strict key and value validation.
 *
 * <p>Precedence (lowest to highest): {@code ServerConfig}/{@code WorkerConfig} builder defaults,
 * properties file, environment variables ({@code JODOO_<UPPER_SNAKE_KEY>}), system properties
 * ({@code -Dserver.port=...}). All resulting values are revalidated by the existing builders.</p>
 */
public final class JodooConfig {
    public static final String ENV_PREFIX = "JODOO_";

    public static final Set<String> KEYS = Set.of(
            "server.host", "server.port", "server.maxConnections", "server.maxRequests",
            "server.permitWaitMillis", "server.requestTimeoutMillis", "server.drainTimeoutMillis",
            "server.maxBodyBytes", "server.workers", "server.directDispatch", "server.httpEnabled",
            "server.authMode", "server.sessionTimeoutMillis", "server.tlsEnabled", "server.apiTokensEnabled",
            "server.webhooksEnabled",
            "server.tlsKeystore", "server.tlsKeystorePassword",
            "bus.enabled", "bus.port", "bus.maxConnections", "bus.maxFrameBytes",
            "bus.pingIntervalMillis", "bus.longPollTimeoutMillis",
            "server.dbName", "server.dbFilter", "server.dbList", "database.maxDatabases",
            "server.filestoreDir",
            "ai.enabled", "ai.provider.endpoint", "ai.provider.model", "ai.provider.apiKey",
            "ai.provider.timeoutMillis", "ai.maxIterations",
            "worker.ownerId", "worker.instances", "worker.maxWorkers", "worker.maxPerKind",
            "worker.pollIntervalMillis",
            "worker.leaseMillis", "worker.maxAttempts", "worker.backoffBaseMillis",
            "worker.drainTimeoutMillis", "worker.maxJobsPerPoll", "worker.cronEnabled", "worker.enabled",
            "registry.syncEnabled", "registry.syncPollIntervalMillis", "registry.nodeId",
            "registry.notifyMode", "registry.notifyChannel", "registry.notifyPollMillis");

    private final ServerConfig server;
    private final WorkerConfig worker;
    private final RegistrySyncConfig registry;

    private JodooConfig(ServerConfig server, WorkerConfig worker, RegistrySyncConfig registry) {
        this.server = server;
        this.worker = worker;
        this.registry = registry;
    }

    public ServerConfig server() { return server; }
    public WorkerConfig worker() { return worker; }
    public RegistrySyncConfig registry() { return registry; }

    /** Pure defaults with no file, environment, or system-property layer. */
    public static JodooConfig defaults() {
        return resolve(new Properties(), false);
    }

    /** Defaults overlaid with environment variables and system properties. */
    public static JodooConfig fromEnvironment() {
        return resolve(new Properties(), true);
    }

    /** Loads a required UTF-8 properties, JSON, TOML or YAML file, then applies env and system overrides. */
    public static JodooConfig load(Path path) throws IOException {
        return resolve(loadFile(path), true);
    }

    /** Reads a configuration file strictly as UTF-8 properties, JSON, TOML or YAML. */
    private static Properties loadFile(Path path) throws IOException {
        if (path == null) throw new IllegalArgumentException("path is required");
        if (!Files.isRegularFile(path))
            throw new IllegalArgumentException("config file not found: " + path);
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".json") || name.endsWith(".toml")
                || name.endsWith(".yaml") || name.endsWith(".yml"))
            return ConfigCodec.load(path);
        Properties p = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            p.load(reader);
        }
        return p;
    }

    /** Creates an atomic reloadable snapshot watching a UTF-8 configuration file. */
    public static Reloadable reloadable(Path path) throws IOException {
        return new Reloadable(path, load(path), null, fingerprint(path));
    }

    /** Like {@link #load(Path)}, but falls back to defaults when the file does not exist. */
    public static JodooConfig loadIfExists(Path path) throws IOException {
        if (path == null) throw new IllegalArgumentException("path is required");
        if (!Files.isRegularFile(path)) return fromEnvironment();
        return load(path);
    }

    /** Loads UTF-8 properties from a stream, then applies environment and system overrides. */
    public static JodooConfig load(InputStream in) throws IOException {
        if (in == null) throw new IllegalArgumentException("input stream is required");
        return fromReader(new InputStreamReader(in, StandardCharsets.UTF_8), "input stream");
    }

    /** Resolves an in-memory properties source, then applies environment and system overrides. */
    public static JodooConfig fromProperties(Properties props) {
        return resolve(props, true);
    }

    /**
     * Resolves a properties source without environment or system overrides.
     * Used for deterministic round-trip checks and host code that manages overrides itself.
     */
    public static JodooConfig plain(Properties props) {
        return resolve(props, false);
    }

    /** Serializes the effective values of all known keys. */
    public Properties toProperties() {
        Properties p = new Properties();
        p.setProperty("server.host", server.host());
        p.setProperty("server.port", String.valueOf(server.port()));
        p.setProperty("server.maxConnections", String.valueOf(server.maxConnections()));
        p.setProperty("server.maxRequests", String.valueOf(server.maxRequests()));
        p.setProperty("server.permitWaitMillis", String.valueOf(server.permitWaitMillis()));
        p.setProperty("server.requestTimeoutMillis", String.valueOf(server.requestTimeoutMillis()));
        p.setProperty("server.drainTimeoutMillis", String.valueOf(server.drainTimeoutMillis()));
        p.setProperty("server.maxBodyBytes", String.valueOf(server.maxBodyBytes()));
        p.setProperty("server.workers", String.valueOf(server.workers()));
        p.setProperty("server.directDispatch", String.valueOf(server.directDispatch()));
        p.setProperty("server.httpEnabled", String.valueOf(server.httpEnabled()));
        p.setProperty("server.authMode", server.authMode());
        p.setProperty("server.sessionTimeoutMillis", String.valueOf(server.sessionTimeoutMillis()));
        p.setProperty("server.tlsEnabled", String.valueOf(server.tlsEnabled()));
        p.setProperty("server.apiTokensEnabled", String.valueOf(server.apiTokensEnabled()));
        p.setProperty("server.webhooksEnabled", String.valueOf(server.webhooksEnabled()));
        p.setProperty("server.tlsKeystore", server.tlsKeystore());
        p.setProperty("server.tlsKeystorePassword", server.tlsKeystorePassword());
        p.setProperty("bus.enabled", String.valueOf(server.busEnabled()));
        p.setProperty("bus.port", String.valueOf(server.busPort()));
        p.setProperty("bus.maxConnections", String.valueOf(server.busMaxConnections()));
        p.setProperty("bus.maxFrameBytes", String.valueOf(server.busMaxFrameBytes()));
        p.setProperty("bus.pingIntervalMillis", String.valueOf(server.busPingIntervalMillis()));
        p.setProperty("bus.longPollTimeoutMillis", String.valueOf(server.busLongPollTimeoutMillis()));
        p.setProperty("server.dbName", server.dbName());
        p.setProperty("server.dbFilter", server.dbFilter());
        p.setProperty("server.dbList", server.dbList());
        p.setProperty("database.maxDatabases", String.valueOf(server.maxDatabases()));
        p.setProperty("server.filestoreDir", server.filestoreDir());
        p.setProperty("ai.enabled", String.valueOf(server.aiEnabled()));
        p.setProperty("ai.provider.endpoint", server.aiEndpoint());
        p.setProperty("ai.provider.model", server.aiModel());
        p.setProperty("ai.provider.apiKey", server.aiApiKey());
        p.setProperty("ai.provider.timeoutMillis", String.valueOf(server.aiTimeoutMillis()));
        p.setProperty("ai.maxIterations", String.valueOf(server.aiMaxIterations()));
        p.setProperty("worker.ownerId", worker.ownerId());
        p.setProperty("worker.instances", String.valueOf(worker.instances()));
        p.setProperty("worker.maxWorkers", String.valueOf(worker.maxWorkers()));
        p.setProperty("worker.maxPerKind", String.valueOf(worker.maxPerKind()));
        p.setProperty("worker.pollIntervalMillis", String.valueOf(worker.pollIntervalMillis()));
        p.setProperty("worker.leaseMillis", String.valueOf(worker.leaseMillis()));
        p.setProperty("worker.maxAttempts", String.valueOf(worker.maxAttempts()));
        p.setProperty("worker.backoffBaseMillis", String.valueOf(worker.backoffBaseMillis()));
        p.setProperty("worker.drainTimeoutMillis", String.valueOf(worker.drainTimeoutMillis()));
        p.setProperty("worker.maxJobsPerPoll", String.valueOf(worker.maxJobsPerPoll()));
        p.setProperty("worker.cronEnabled", String.valueOf(worker.cronEnabled()));
        p.setProperty("worker.enabled", String.valueOf(worker.enabled()));
        p.setProperty("registry.syncEnabled", String.valueOf(registry.enabled()));
        p.setProperty("registry.syncPollIntervalMillis", String.valueOf(registry.pollIntervalMillis()));
        p.setProperty("registry.nodeId", registry.nodeId());
        p.setProperty("registry.notifyMode", registry.notifyMode().key());
        p.setProperty("registry.notifyChannel", registry.notifyChannel());
        p.setProperty("registry.notifyPollMillis", String.valueOf(registry.notifyPollMillis()));
        return p;
    }

    private static JodooConfig fromReader(Reader reader, String source) throws IOException {
        Properties p = new Properties();
        p.load(reader);
        return resolve(p, true);
    }

    /** Maps a dotted config key to its environment variable name. */
    public static String envKey(String key) {
        if (key == null || !KEYS.contains(key))
            throw new IllegalArgumentException("unknown config key: " + key);
        return ENV_PREFIX + key.replace('.', '_').toUpperCase(Locale.ROOT);
    }

    /** Core resolution with the process environment; defaults -> source -> env -> system. */
    public static JodooConfig resolve(Properties source, boolean applyOverrides) {
        return resolve(source, applyOverrides, System::getenv);
    }

    /**
     * Core resolution with an injectable environment lookup, allowing deterministic precedence tests.
     * The system-property layer always wins over the environment layer.
     */
    public static JodooConfig resolve(Properties source, boolean applyOverrides,
                                      Function<String, String> envLookup) {
        if (source == null) throw new IllegalArgumentException("properties source is required");
        if (applyOverrides && envLookup == null) throw new IllegalArgumentException("env lookup is required");
        Properties merged = new JodooConfig(ServerConfig.defaults(), WorkerConfig.defaults(),
                RegistrySyncConfig.builder().nodeId("registry-" + UUID.randomUUID()).build()).toProperties();
        merged.putAll(validated(source, "properties"));
        if (applyOverrides) {
            Properties env = new Properties();
            for (String key : KEYS) {
                String value = envLookup.apply(envKey(key));
                if (value != null) env.setProperty(key, value);
            }
            merged.putAll(validated(env, "environment"));
            merged.putAll(validated(systemOverrides(), "system properties"));
        }
        ServerConfig server = ServerConfig.builder()
                .host(str(merged, "server.host"))
                .port(intVal(merged, "server.port"))
                .maxConnections(intVal(merged, "server.maxConnections"))
                .maxRequests(intVal(merged, "server.maxRequests"))
                .permitWaitMillis(longVal(merged, "server.permitWaitMillis"))
                .requestTimeoutMillis(longVal(merged, "server.requestTimeoutMillis"))
                .drainTimeoutMillis(longVal(merged, "server.drainTimeoutMillis"))
                .maxBodyBytes(intVal(merged, "server.maxBodyBytes"))
                .workers(intVal(merged, "server.workers"))
                .directDispatch(boolVal(merged, "server.directDispatch"))
                .httpEnabled(boolVal(merged, "server.httpEnabled"))
                .authMode(str(merged, "server.authMode"))
                .sessionTimeoutMillis(longVal(merged, "server.sessionTimeoutMillis"))
                .tlsEnabled(boolVal(merged, "server.tlsEnabled"))
                .apiTokensEnabled(boolVal(merged, "server.apiTokensEnabled"))
                .webhooksEnabled(boolVal(merged, "server.webhooksEnabled"))
                .tlsKeystore(str(merged, "server.tlsKeystore"))
                .tlsKeystorePassword(str(merged, "server.tlsKeystorePassword"))
                .busEnabled(boolVal(merged, "bus.enabled"))
                .busPort(intVal(merged, "bus.port"))
                .busMaxConnections(intVal(merged, "bus.maxConnections"))
                .busMaxFrameBytes(intVal(merged, "bus.maxFrameBytes"))
                .busPingIntervalMillis(longVal(merged, "bus.pingIntervalMillis"))
                .busLongPollTimeoutMillis(longVal(merged, "bus.longPollTimeoutMillis"))
                .dbName(str(merged, "server.dbName"))
                .dbFilter(str(merged, "server.dbFilter"))
                .dbList(str(merged, "server.dbList"))
                .maxDatabases(intVal(merged, "database.maxDatabases"))
                .filestoreDir(str(merged, "server.filestoreDir"))
                .aiEnabled(boolVal(merged, "ai.enabled"))
                .aiEndpoint(str(merged, "ai.provider.endpoint"))
                .aiModel(str(merged, "ai.provider.model"))
                .aiApiKey(str(merged, "ai.provider.apiKey"))
                .aiTimeoutMillis(longVal(merged, "ai.provider.timeoutMillis"))
                .aiMaxIterations(intVal(merged, "ai.maxIterations"))
                .build();
        WorkerConfig worker = WorkerConfig.builder()
                .ownerId(str(merged, "worker.ownerId"))
                .instances(intVal(merged, "worker.instances"))
                .maxWorkers(intVal(merged, "worker.maxWorkers"))
                .maxPerKind(intVal(merged, "worker.maxPerKind"))
                .pollIntervalMillis(intVal(merged, "worker.pollIntervalMillis"))
                .leaseMillis(longVal(merged, "worker.leaseMillis"))
                .maxAttempts(intVal(merged, "worker.maxAttempts"))
                .backoffBaseMillis(longVal(merged, "worker.backoffBaseMillis"))
                .drainTimeoutMillis(longVal(merged, "worker.drainTimeoutMillis"))
                .maxJobsPerPoll(intVal(merged, "worker.maxJobsPerPoll"))
                .cronEnabled(boolVal(merged, "worker.cronEnabled"))
                .enabled(boolVal(merged, "worker.enabled"))
                .build();
        RegistrySyncConfig registry = RegistrySyncConfig.builder()
                .enabled(boolVal(merged, "registry.syncEnabled"))
                .pollIntervalMillis(intVal(merged, "registry.syncPollIntervalMillis"))
                .nodeId(str(merged, "registry.nodeId"))
                .notifyMode(RegistrySyncConfig.NotifyMode.parse(str(merged, "registry.notifyMode")))
                .notifyChannel(str(merged, "registry.notifyChannel"))
                .notifyPollMillis(longVal(merged, "registry.notifyPollMillis"))
                .build();
        return new JodooConfig(server, worker, registry);
    }

    private static Properties systemOverrides() {
        Properties p = new Properties();
        for (String key : KEYS) {
            String value = System.getProperty(key);
            if (value != null) p.setProperty(key, value);
        }
        return p;
    }

    private static Properties validated(Properties source, String layer) {
        Properties out = new Properties();
        Set<String> names = new LinkedHashSet<>(source.stringPropertyNames());
        for (String name : names) {
            if (!KEYS.contains(name))
                throw new IllegalArgumentException("unknown " + layer + " config key: " + name);
            String v = source.getProperty(name);
            boolean optional = "server.tlsKeystore".equals(name)
                    || "server.tlsKeystorePassword".equals(name)
                    || "server.dbName".equals(name)
                    || "server.dbList".equals(name)
                    || "server.filestoreDir".equals(name)
                    || "ai.provider.endpoint".equals(name)
                    || "ai.provider.model".equals(name)
                    || "ai.provider.apiKey".equals(name);
            if ((v == null || v.isBlank()) && !optional)
                throw new IllegalArgumentException("blank " + layer + " config value for: " + name);
            out.setProperty(name, v == null ? "" : v.trim());
        }
        return out;
    }

    private static byte[] fingerprint(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) return null;
        try {
            return MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    /**
     * Atomic, validated hot-reload holder for a file-backed {@link JodooConfig}.
     *
     * <p>Each reload revalidates the complete strict key set and value types by
     * rebuilding {@link ServerConfig}, {@link WorkerConfig} and {@link RegistrySyncConfig}.
     * A failing parse, unknown key or rejected structural change never publishes a
     * partial configuration: {@link #current()} keeps returning the last valid snapshot.
     * Environment variables and system properties remain on top of the file layer.</p>
     */
    public static final class Reloadable {
        public enum Status { UNCHANGED, RELOADED, REJECTED, FAILED }
        public record Result(Status status, JodooConfig config, String message) {}

        private final Path path;
        private volatile JodooConfig current;
        private volatile byte[] fingerprint;
        private final BiPredicate<JodooConfig, JodooConfig> validator;

        private Reloadable(Path path, JodooConfig current,
                           BiPredicate<JodooConfig, JodooConfig> validator, byte[] fingerprint) {
            if (path == null || current == null) throw new IllegalArgumentException("path and config are required");
            this.path = path;
            this.current = current;
            this.validator = validator;
            this.fingerprint = fingerprint == null ? null : Arrays.copyOf(fingerprint, fingerprint.length);
        }

        public Path path() { return path; }
        public JodooConfig current() { return current; }

        /** Returns a copy of this holder with an additional candidate-vs-current approval gate. */
        public Reloadable withValidator(BiPredicate<JodooConfig, JodooConfig> validator) {
            return new Reloadable(path, current, validator, fingerprint);
        }

        /** Reloads only when the file bytes changed since the last successful snapshot. */
        public synchronized Result reloadIfChanged() {
            byte[] now;
            try { now = fingerprint(path); }
            catch (IOException e) {
                return new Result(Status.FAILED, current, "cannot read config file: " + path);
            }
            if (now != null && Arrays.equals(now, fingerprint)) {
                String message = now == null ? "config file missing" : "config unchanged";
                Status status = now == null ? Status.FAILED : Status.UNCHANGED;
                return new Result(status, current, message);
            }
            return reload(now);
        }

        /** Forces a re-read and validation of the file; keeps the prior snapshot on failure. */
        public synchronized Result reload() {
            byte[] now;
            try { now = fingerprint(path); }
            catch (IOException e) {
                return new Result(Status.FAILED, current, "cannot read config file: " + path);
            }
            return reload(now);
        }

        private Result reload(byte[] now) {
            if (now == null)
                return new Result(Status.FAILED, current, "config file not found: " + path);
            JodooConfig previous = current;
            JodooConfig candidate;
            try {
                Properties source = loadFile(path);
                // Keep process-local identities stable across file reloads;
                // environment and system overrides still take precedence over these defaults.
                if (previous != null) {
                    source.setProperty("registry.nodeId", previous.registry().nodeId());
                    source.setProperty("worker.ownerId", previous.worker().ownerId());
                }
                candidate = resolve(source, true);
            } catch (Exception e) {
                return new Result(Status.FAILED, current,
                        "config rejected: " + (e.getMessage() == null ? "invalid configuration" : e.getMessage()));
            }
            if (validator != null) {
                try {
                    if (!validator.test(candidate, previous))
                        return new Result(Status.REJECTED, previous,
                                "config rejected: structural keys require a restart");
                } catch (Exception e) {
                    return new Result(Status.REJECTED, previous,
                            "config rejected: structural keys require a restart");
                }
            }
            current = candidate;
            fingerprint = Arrays.copyOf(now, now.length);
            return new Result(Status.RELOADED, current, "config reloaded");
        }
    }

    private static String str(Properties p, String key) { return p.getProperty(key); }

    private static int intVal(Properties p, String key) {
        String v = p.getProperty(key);
        try { return Integer.parseInt(v); }
        catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid integer for " + key + ": " + v, e);
        }
    }

    private static long longVal(Properties p, String key) {
        String v = p.getProperty(key);
        try { return Long.parseLong(v); }
        catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid long for " + key + ": " + v, e);
        }
    }

    private static boolean boolVal(Properties p, String key) {
        String v = p.getProperty(key);
        if ("true".equalsIgnoreCase(v)) return true;
        if ("false".equalsIgnoreCase(v)) return false;
        throw new IllegalArgumentException("invalid boolean for " + key + ": " + v);
    }
}
