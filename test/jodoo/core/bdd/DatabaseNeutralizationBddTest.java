package jodoo.core.bdd;

import jodoo.core.agent.AgentLoop;
import jodoo.core.agent.ModelProvider;
import jodoo.core.config.JodooConfig;
import jodoo.core.http.RegistryPresets;
import jodoo.core.http.RpcServer;
import jodoo.core.integration.Neutralization;
import jodoo.core.ir.IrDefs;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.runtime.PgRegistrySignal;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/database_neutralization.feature. */
public class DatabaseNeutralizationBddTest {
    private RegistryManager mgr;
    private Store store;
    private Env root;

    @Before
    public void setup() {
        Neutralization.setConfigOverride(null);
        mgr = RegistryPresets.withIrModels(Fixtures.baseModels());
        store = new MemoryStore();
        new MetaAdmin(mgr, store, jodoo.core.orm.EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        root = new Env(mgr.current(), store);
    }

    @After
    public void teardown() { Neutralization.setConfigOverride(null); }

    @Test("Given a database with IR config parameters installed; when I neutralize the database with actor \"admin\"; then is_neutralized is true and outbound and inbound assertions fail with a clear diagnostic while local ORM reads and writes continue to work")
    public void neutralizationBlocksEgressAndInbound() throws Exception {
        isFalse(Neutralization.isNeutralized(root));
        Neutralization.assertEgressAllowed(root, "message.channel");
        Neutralization.assertInboundAllowed(root, "message.webhook");

        isFalse(Neutralization.setNeutralized(root, true, "admin"));
        isTrue(Neutralization.isNeutralized(root));
        Throwable egress = throwsOf(Neutralization.NeutralizedException.class,
                () -> Neutralization.assertEgressAllowed(root, "message.channel"));
        isTrue(egress.getMessage().contains("external egress blocked")
                && egress.getMessage().contains("message.channel"), egress.getMessage());
        Throwable inbound = throwsOf(Neutralization.NeutralizedException.class,
                () -> Neutralization.assertInboundAllowed(root, "message.webhook"));
        isTrue(inbound.getMessage().contains("inbound external request blocked"), inbound.getMessage());

        int id = root.create("res.partner", Map.of("name", "Local Partner"));
        eq(root.read("res.partner", id, "name"), "Local Partner");
        eq(root.searchCount("res.partner", jodoo.core.orm.Query.of()), 1);
    }

    @Test("Given a neutralized database; when I restore the database with actor \"admin\"; then is_neutralized is false and integration assertions succeed and the audit log records actor, previous state, new state and timestamp")
    public void restorationReenablesIntegrationsAndAudits() throws Exception {
        Neutralization.setNeutralized(root, true, "admin");
        isTrue(Neutralization.setNeutralized(root, false, "admin"));
        isFalse(Neutralization.isNeutralized(root));
        Neutralization.assertEgressAllowed(root, "message.channel");
        Neutralization.assertInboundAllowed(root, "message.webhook");

        List<Map<String, Object>> log = root.searchRead(IrDefs.IR_NEUTRALIZATION_LOG,
                List.of(), List.of("actor", "previous_state", "new_state", "timestamp"));
        eq(log.size(), 2);
        eq(log.get(0).get("actor"), "admin");
        eq(log.get(0).get("previous_state"), false);
        eq(log.get(0).get("new_state"), true);
        isTrue(String.valueOf(log.get(0).get("timestamp")).length() > 10);
        eq(log.get(1).get("previous_state"), true);
        eq(log.get(1).get("new_state"), false);
    }

    @Test("Given a neutralized database; when a superuser calls the shared integration choke point; then the egress is still blocked and /health reports is_neutralized true")
    public void sudoCannotBypassAndHealthReportsState() throws Exception {
        Neutralization.setNeutralized(root, true, "admin");
        Env sudo = root.sudo();
        throwsOf(Neutralization.NeutralizedException.class,
                () -> Neutralization.assertEgressAllowed(sudo, "ai.provider"));
        RpcServer srv = new RpcServer(mgr, store, new ModuleManager(mgr, store), true, true);
        String body = srv.handleHealth().json();
        isTrue(body.contains("\"is_neutralized\":true"), body);

        RpcServer.Reply read = srv.handleAdmin("{\"action\":\"get_neutralization\"}");
        eq(read.status(), 200);
        isTrue(read.json().contains("\"is_neutralized\":true"), read.json());
        RpcServer.Reply restore = srv.handleAdmin(
                "{\"action\":\"set_neutralization\",\"neutralized\":false,\"actor\":\"dba\"}");
        eq(restore.status(), 200);
        isTrue(restore.json().contains("\"is_neutralized\":false"), restore.json());
        isTrue(srv.handleHealth().json().contains("\"is_neutralized\":false"));
    }

    @Test("Given a startup config override setting neutralization; then AI provider egress and registry signal publication are blocked and R31 live config reload rejects database.is_neutralized")
    public void startupOverrideBlocksEnvFreeProvidersAndLiveReloadRejectsFlag() throws Exception {
        Neutralization.setConfigOverride(true);
        AtomicInteger calls = new AtomicInteger();
        ModelProvider provider = (system, messages, tools) -> {
            calls.incrementAndGet();
            return ModelProvider.text("should not run");
        };
        throwsOf(Neutralization.NeutralizedException.class,
                () -> AgentLoop.run(root, "hello", provider,
                        new jodoo.core.agent.ToolRegistry(mgr.current()), 2, 1000));
        eq(calls.get(), 0);
        PgRegistrySignal signal = new PgRegistrySignal(() -> {
            throw new AssertionError("neutralized database must not open a connection");
        }, "jodoo_registry", 100);
        throwsOf(Neutralization.NeutralizedException.class, () -> signal.publish(1, "node"));

        isFalse(JodooConfig.KEYS.contains(Neutralization.PARAM));
        Path file = Files.createTempFile("jodoo-neutralized-", ".properties");
        Files.writeString(file, "database.is_neutralized=true\n", StandardCharsets.UTF_8);
        try {
            Throwable rejected = throwsOf(IllegalArgumentException.class,
                    () -> JodooConfig.reloadable(file));
            isTrue(rejected.getMessage().contains("unknown properties config key"), rejected.getMessage());
        } finally { Files.deleteIfExists(file); }
    }
}
