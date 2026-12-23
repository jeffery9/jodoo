package jodoo.core.config;

import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import static jodoo.core.test.Assert.*;

/** Strict key/value validation, precedence layers, and serialization tests for JodooConfig. */
public class ConfigTest {
    private final Map<String, String> savedSystem = new HashMap<>();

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
    public void tearDown() {
        for (String key : JodooConfig.KEYS) System.clearProperty(key);
        savedSystem.forEach(System::setProperty);
    }

    private static Properties source(String... pairs) {
        Properties p = new Properties();
        for (int i = 0; i < pairs.length; i += 2) p.setProperty(pairs[i], pairs[i + 1]);
        return p;
    }

    @Test("known key set and environment name mapping are exact")
    public void keySetAndEnvNames() {
        eq(JodooConfig.KEYS.size(), 29);
        eq(JodooConfig.envKey("server.port"), "JODOO_SERVER_PORT");
        eq(JodooConfig.envKey("worker.cronEnabled"), "JODOO_WORKER_CRONENABLED");
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.envKey("server.other"));
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.envKey(null));
    }

    @Test("an input stream is decoded as UTF-8 and validated")
    public void loadInputStream() throws Exception {
        byte[] bytes = "server.host=127.0.0.1\nworker.ownerId=worker-β\n"
                .getBytes(StandardCharsets.UTF_8);
        JodooConfig cfg = JodooConfig.load(new ByteArrayInputStream(bytes));
        eq(cfg.server().host(), "127.0.0.1");
        eq(cfg.worker().ownerId(), "worker-β");
    }

    @Test("values are trimmed before parsing")
    public void trimmedValues() {
        JodooConfig cfg = JodooConfig.plain(source("server.port", " 8080 ", "worker.cronEnabled", " FALSE "));
        numEq(cfg.server().port(), 8080);
        isFalse(cfg.worker().cronEnabled());
    }

    @Test("long overflow is rejected with the key name")
    public void longOverflowRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("server.requestTimeoutMillis", "999999999999999999999")));
        isTrue(t.getMessage().contains("server.requestTimeoutMillis"), t.getMessage());
    }

    @Test("blank ownerId is rejected by the worker builder")
    public void blankOwnerIdRejected() {
        throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.plain(source("worker.ownerId", "  ")));
    }

    @Test("unknown environment or system keys are never read")
    public void unknownExternalKeysIgnored() {
        System.setProperty("server.port", "6060");
        System.setProperty("server.unrelated", "ignored");
        JodooConfig cfg = JodooConfig.resolve(new Properties(), true,
                key -> "JODOO_SERVER_UNRELATED".equals(key) ? "ignored" : null);
        numEq(cfg.server().port(), 6060);
    }

    @Test("invalid environment value fails with the environment layer label")
    public void invalidEnvironmentValueRejected() {
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.resolve(new Properties(), true,
                        key -> "JODOO_WORKER_MAXWORKERS".equals(key) ? "zero" : null));
        isTrue(t.getMessage().contains("invalid integer for worker.maxWorkers"), t.getMessage());
    }

    @Test("invalid system property value fails with the system properties layer label")
    public void invalidSystemPropertyRejected() {
        System.setProperty("worker.cronEnabled", "maybe");
        Throwable t = throwsOf(IllegalArgumentException.class,
                () -> JodooConfig.fromEnvironment());
        isTrue(t.getMessage().contains("invalid boolean for worker.cronEnabled"), t.getMessage());
    }

    @Test("null arguments are rejected")
    public void nullArgumentsRejected() {
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.load((java.nio.file.Path) null));
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.loadIfExists(null));
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.load((java.io.InputStream) null));
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.resolve(null, false));
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.resolve(new Properties(), true, null));
    }

    @Test("serialization contains only known keys and round-trips deterministically")
    public void serializationRoundTrip() {
        JodooConfig cfg = JodooConfig.plain(source("server.port", "8081", "worker.maxPerKind", "5"));
        Properties p = cfg.toProperties();
        eq(p.size(), 29);
        for (String name : p.stringPropertyNames()) isTrue(JodooConfig.KEYS.contains(name), name);
        JodooConfig again = JodooConfig.plain(p);
        eq(again.server().port(), 8081);
        numEq(again.worker().maxPerKind(), 5);
        eq(again.toProperties(), p);
    }
}
