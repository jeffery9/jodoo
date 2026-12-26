package jodoo.core.bdd;

import jodoo.core.store.MemoryStore;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.config.JodooConfig;
import jodoo.core.http.JodooServer;
import jodoo.core.config.ServerConfig;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.worker.Worker;
import jodoo.core.config.WorkerConfig;
import jodoo.core.http.RegistryPresets;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/configuration.feature. */
public class ConfigurationBddTest {
    private final Map<String, String> savedSystem = new HashMap<>();
    private Path tempFile;

    @Before
    public void setUp() {
        for (String key : JodooConfig.KEYS) {
            String old = System.getProperty(key);
            if (old != null) {
                savedSystem.put(key, old);
                System.clearProperty(key);
            }
        }
    }

    @After
    public void tearDown() throws Exception {
        for (String key : JodooConfig.KEYS) System.clearProperty(key);
        savedSystem.forEach(System::setProperty);
        if (tempFile != null) {
            Files.deleteIfExists(tempFile);
            tempFile = null;
        }
    }

    private Properties source(String... pairs) {
        Properties p = new Properties();
        for (int i = 0; i < pairs.length; i += 2) p.setProperty(pairs[i], pairs[i + 1]);
        return p;
    }

    @Test("Given a configuration loader; when I resolve pure defaults; then all 51 keys are present and match the builder defaults")
    public void defaultsMatchBuilders() {
        JodooConfig cfg = JodooConfig.defaults();
        eq(cfg.toProperties().size(), 52);
        eq(cfg.server().host(), ServerConfig.DEFAULT_HOST);
        eq(cfg.server().port(), ServerConfig.DEFAULT_PORT);
        numEq(cfg.server().maxConnections(), ServerConfig.DEFAULT_MAX_CONNECTIONS);
        numEq(cfg.server().maxRequests(), ServerConfig.DEFAULT_MAX_REQUESTS);
        eq(cfg.server().permitWaitMillis(), ServerConfig.DEFAULT_PERMIT_WAIT_MILLIS);
        eq(cfg.server().requestTimeoutMillis(), ServerConfig.DEFAULT_REQUEST_TIMEOUT_MILLIS);
        eq(cfg.server().drainTimeoutMillis(), ServerConfig.DEFAULT_DRAIN_TIMEOUT_MILLIS);
        numEq(cfg.server().maxBodyBytes(), ServerConfig.DEFAULT_MAX_BODY_BYTES);
        numEq(cfg.server().workers(), ServerConfig.defaults().workers());
        isFalse(cfg.server().directDispatch());
        isTrue(cfg.server().httpEnabled());
        isTrue(cfg.worker().enabled());
        numEq(cfg.worker().instances(), WorkerConfig.DEFAULT_INSTANCES);
        numEq(cfg.worker().maxWorkers(), WorkerConfig.DEFAULT_MAX_WORKERS);
        numEq(cfg.worker().maxPerKind(), WorkerConfig.DEFAULT_MAX_PER_KIND);
        numEq(cfg.worker().pollIntervalMillis(), WorkerConfig.DEFAULT_POLL_INTERVAL_MILLIS);
        eq(cfg.worker().leaseMillis(), WorkerConfig.DEFAULT_LEASE_MILLIS);
        numEq(cfg.worker().maxAttempts(), WorkerConfig.DEFAULT_MAX_ATTEMPTS);
        eq(cfg.worker().backoffBaseMillis(), WorkerConfig.DEFAULT_BACKOFF_BASE_MILLIS);
        eq(cfg.worker().drainTimeoutMillis(), WorkerConfig.DEFAULT_DRAIN_TIMEOUT_MILLIS);
        numEq(cfg.worker().maxJobsPerPoll(), WorkerConfig.DEFAULT_MAX_JOBS_PER_POLL);
        isTrue(cfg.worker().cronEnabled());
        notNull(cfg.worker().ownerId());
    }

    @Test("Given a properties source with server.port=8080 and worker.maxWorkers=7; when I resolve it without external overrides; then both values take effect")
    public void propertiesOverrideDefaults() {
        JodooConfig cfg = JodooConfig.plain(source("server.port", "8080", "worker.maxWorkers", "7"));
        numEq(cfg.server().port(), 8080);
        numEq(cfg.worker().maxWorkers(), 7);
    }

    @Test("Given a properties source with an unknown key; when I resolve it; then resolution fails with a message containing unknown properties config key")
    public void unknownKeyRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("server.unknownKey", "1")));
        isTrue(t.getMessage().contains("unknown properties config key"), t.getMessage());
    }

    @Test("Given a properties source with a blank value; when I resolve it; then resolution fails with a message containing blank properties config value")
    public void blankValueRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("server.host", "   ")));
        isTrue(t.getMessage().contains("blank properties config value"), t.getMessage());
    }

    @Test("Given a properties source with a malformed integer; when I resolve it; then resolution fails with the key name")
    public void malformedIntegerRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("server.maxRequests", "many")));
        isTrue(t.getMessage().contains("server.maxRequests"), t.getMessage());
    }

    @Test("Given a properties source with a malformed boolean; when I resolve it; then resolution fails with the key name")
    public void malformedBooleanRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("worker.cronEnabled", "yes")));
        isTrue(t.getMessage().contains("worker.cronEnabled"), t.getMessage());
    }

    @Test("Given a properties source with an out-of-range port; when I resolve it; then builder validation rejects it")
    public void builderRangeValidationApplies() {
        throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("server.port", "70000")));
    }

    @Test("Given a properties source and an environment lookup; when I resolve with external overrides; then the environment wins")
    public void environmentOverridesSource() {
        JodooConfig cfg = JodooConfig.resolve(source("server.port", "8080"), true,
                key -> "JODOO_SERVER_PORT".equals(key) ? "9090" : null);
        numEq(cfg.server().port(), 9090);
    }

    @Test("Given a properties source, environment and system property; when I resolve with external overrides; then the system property wins")
    public void systemPropertyOverridesEnvironment() {
        System.setProperty("server.port", "7070");
        JodooConfig cfg = JodooConfig.resolve(source("server.port", "8080"), true,
                key -> "JODOO_SERVER_PORT".equals(key) ? "9090" : null);
        numEq(cfg.server().port(), 7070);
    }

    @Test("Given a properties source and external overrides; when I resolve plainly; then external overrides are ignored")
    public void plainIgnoresExternalOverrides() {
        System.setProperty("server.port", "7070");
        JodooConfig cfg = JodooConfig.resolve(source("server.port", "8080"), false,
                key -> "JODOO_SERVER_PORT".equals(key) ? "9090" : null);
        numEq(cfg.server().port(), 8080);
    }

    @Test("Given a configuration loader; when I load a non-existent config file; then loading fails with config file not found")
    public void missingFileRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.load(Path.of("/tmp/jodoo-missing-config.properties")));
        isTrue(t.getMessage().contains("config file not found"), t.getMessage());
    }

    @Test("Given a configuration loader; when I load a non-existent config file optionally; then builder defaults are used")
    public void loadIfExistsFallsBack() throws Exception {
        JodooConfig cfg = JodooConfig.loadIfExists(Path.of("/tmp/jodoo-missing-config.properties"));
        eq(cfg.server().port(), ServerConfig.DEFAULT_PORT);
        eq(cfg.server().host(), ServerConfig.DEFAULT_HOST);
    }

    @Test("Given a UTF-8 properties file overriding server.host and worker.ownerId; when I load it and round-trip; then the effective config is reproduced")
    public void utf8FileAndRoundTrip() throws Exception {
        tempFile = Files.createTempFile("jodoo-config-", ".properties");
        try (Writer w = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
            w.write("server.host = 0.0.0.0\nworker.ownerId = host-α\n");
        }
        JodooConfig loaded = JodooConfig.load(tempFile);
        eq(loaded.server().host(), "0.0.0.0");
        eq(loaded.worker().ownerId(), "host-α");
        JodooConfig round = JodooConfig.plain(loaded.toProperties());
        eq(round.server().host(), loaded.server().host());
        eq(round.worker().ownerId(), loaded.worker().ownerId());
        eq(round.toProperties(), loaded.toProperties());
    }

    @Test("Given a UTF-8 properties file overriding server.maxRequests and worker.maxWorkers; when I load it and start a server with the attached worker; then both report the configured limits")
    public void effectiveConfigBootsServerAndWorker() throws Exception {
        tempFile = Files.createTempFile("jodoo-config-", ".properties");
        Files.writeString(tempFile, "server.maxRequests=3\nworker.maxWorkers=2\n", StandardCharsets.UTF_8);
        JodooConfig cfg = JodooConfig.load(tempFile);
        RegistryManager mgr = RegistryPresets.withWorkerModels(Fixtures.baseModels());
        MemoryStore store = new MemoryStore();
        RpcServer rpc = new RpcServer(mgr, store);
        Worker worker = new Worker(mgr, store, cfg.worker());
        JodooServer server = new JodooServer(rpc, cfg.server(), worker);
        try {
            server.start();
            numEq(server.config().maxRequests(), 3);
            numEq(worker.stats().get("maxWorkers"), 2);
        } finally {
            server.stop();
        }
    }

    @Test("Given a UTF-8 properties file overriding registry.syncEnabled and registry.syncPollIntervalMillis; when I load it; then sync is enabled and invalid intervals are rejected")
    public void registrySyncSettings() throws Exception {
        tempFile = Files.createTempFile("jodoo-config-", ".properties");
        Files.writeString(tempFile,
                "registry.syncEnabled=true\nregistry.syncPollIntervalMillis=250\nregistry.nodeId=node-a\n",
                StandardCharsets.UTF_8);
        JodooConfig cfg = JodooConfig.load(tempFile);
        isTrue(cfg.registry().enabled());
        numEq(cfg.registry().pollIntervalMillis(), 250);
        eq(cfg.registry().nodeId(), "node-a");
        Throwable t = throwsOf(IllegalArgumentException.class, () -> JodooConfig.plain(source(
                "registry.syncPollIntervalMillis", "10")));
        isTrue(t.getMessage().contains("registry.syncPollIntervalMillis"), t.getMessage());
    }

    @Test("Given a UTF-8 properties file overriding registry notify settings; when I load it; then the mode, channel and poll interval are applied and invalid values are rejected")
    public void registryNotifySettings() throws Exception {
        tempFile = Files.createTempFile("jodoo-notify-", ".properties");
        Files.writeString(tempFile,
                "registry.notifyMode=pg_notify\nregistry.notifyChannel=vm_registry\n"
                        + "registry.notifyPollMillis=80\n",
                StandardCharsets.UTF_8);
        JodooConfig cfg = JodooConfig.load(tempFile);
        eq(cfg.registry().notifyMode(), jodoo.core.config.RegistrySyncConfig.NotifyMode.PG_NOTIFY);
        eq(cfg.registry().notifyChannel(), "vm_registry");
        numEq(cfg.registry().notifyPollMillis(), 80);
        Throwable mode = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("registry.notifyMode", "kafka")));
        isTrue(mode.getMessage().contains("registry.notifyMode"), mode.getMessage());
        Throwable channel = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("registry.notifyChannel", "Bad-Channel")));
        isTrue(channel.getMessage().contains("registry.notifyChannel"), channel.getMessage());
        Throwable poll = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("registry.notifyPollMillis", "5")));
        isTrue(poll.getMessage().contains("registry.notifyPollMillis"), poll.getMessage());
    }
}
