package jodoo.core.bdd;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.http.RpcServer;
import jodoo.core.runtime.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.runtime.PgRegistrySignal;
import jodoo.core.runtime.RegistryJournal;
import jodoo.core.runtime.RegistrySignal;
import jodoo.core.runtime.RegistrySignal.Notification;
import jodoo.core.runtime.RegistrySync;
import jodoo.core.test.Assert;
import jodoo.core.test.Before;
import jodoo.core.test.After;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static jodoo.core.test.Assert.*;

/** 1:1 implementation of features/registry_sync.feature. */
public class RegistrySyncBddTest {
    private Store store;
    private RegistryManager nodeA;
    private RegistryManager nodeB;
    private RegistrySync syncA;
    private RegistrySync syncB;

    @Before
    public void setUp() {
        store = new MemoryStore();
        nodeA = new RegistryManager(Fixtures.baseModels());
        nodeB = new RegistryManager(Fixtures.baseModels());
        syncA = new RegistrySync(nodeA, store, cfg("node-a", 500));
        syncB = new RegistrySync(nodeB, store, cfg("node-b", 500));
    }

    @After
    public void tearDown() {
        syncA.stop();
        syncB.stop();
    }

    private static RegistrySyncConfig cfg(String node, int poll) {
        return RegistrySyncConfig.builder().enabled(true).nodeId(node).pollIntervalMillis(poll).build();
    }

    private static FieldDef field(String name) {
        return FieldDef.of(name, FieldType.CHAR).required(true).build();
    }

    private RegistryJournal.Entry journalHead(long generation) {
        RegistryJournal.Entry e = syncA.journal().entry(generation);
        notNull(e);
        return e;
    }

    /** Deterministic in-JVM signal bus using the same payload format as PgRegistrySignal. */
    private static final class TestSignalBus implements RegistrySignal {
        final List<Consumer<Notification>> listeners = new CopyOnWriteArrayList<>();
        final List<Notification> published = new CopyOnWriteArrayList<>();
        volatile boolean failPublish;

        @Override public String channel() { return "jodoo_registry"; }
        @Override public String mode() { return "test"; }
        @Override public void publish(long generation, String node) {
            if (failPublish) throw new IllegalStateException("simulated notify failure");
            Notification n = new Notification(generation, node, System.currentTimeMillis());
            published.add(n);
            listeners.forEach(l -> l.accept(n));
        }
        @Override public void listen(Consumer<Notification> listener) { listeners.add(listener); }
        @Override public void close() { listeners.clear(); }

        void emit(String payload) {
            Notification n = PgRegistrySignal.parse(payload);
            if (n != null) listeners.forEach(l -> l.accept(n));
        }
    }

    @Test("Given two registry nodes sharing one Store; when node A publishes a declarative extension and node B syncs; then node B reaches the journal head and composes the field")
    public void explicitSyncCatchesUp() {
        nodeA.addField("res.partner", field("ext_field"));
        eq(syncA.journal().head(), 2L);
        eq(nodeB.generation(), 1L);
        numEq(syncB.sync(), 1);
        eq(nodeB.generation(), syncA.journal().head());
        notNull(nodeB.current().model("res.partner").fields.get("ext_field"));
        isTrue(nodeB.current().model("res.partner").fields.get("ext_field").required);
    }

    @Test("Given two nodes; when node A adds a dynamic model with a required field; then the journal advances with node A as publisher and node B composes the same model")
    public void localEvolutionPublishedAndApplied() {
        nodeA.addModel("sync.order", List.of(field("name")));
        RegistryJournal.Entry e = journalHead(2);
        eq(e.node(), "node-a");
        numEq(syncB.sync(), 1);
        eq(nodeB.generation(), nodeA.generation());
        notNull(nodeB.current().model("sync.order"));
        isTrue(nodeB.current().model("sync.order").fields.get("name").required);
    }

    @Test("Given two nodes; when both publish alternating dynamic fields; then journal generations are consecutive and both nodes converge")
    public void alternatingMutationsConverge() {
        nodeA.addField("res.partner", field("a_field"));
        nodeB.addField("res.partner", field("b_field"));
        eq(syncA.journal().head(), 3L);
        notNull(syncA.journal().entry(2));
        notNull(syncA.journal().entry(3));
        eq(syncB.sync(), 0);
        numEq(syncA.sync(), 1);
        eq(nodeA.generation(), nodeB.generation());
        notNull(nodeA.current().model("res.partner").fields.get("a_field"));
        notNull(nodeA.current().model("res.partner").fields.get("b_field"));
        notNull(nodeB.current().model("res.partner").fields.get("a_field"));
        notNull(nodeB.current().model("res.partner").fields.get("b_field"));
    }

    @Test("Given node B holds a pinned Env; when node A publishes and node B syncs; then the pinned Env stays on the old generation while fresh Envs see the new field")
    public void pinnedEnvSurvivesRemoteSync() {
        Env pinned = new Env(nodeB.current(), store);
        nodeA.addField("res.partner", field("ext_field"));
        syncB.sync();
        eq(pinned.reg.generation, 1L);
        isNull(pinned.reg.model("res.partner").fields.get("ext_field"));
        Env fresh = new Env(nodeB.current(), store);
        eq(fresh.reg.generation, 2L);
        notNull(fresh.reg.model("res.partner").fields.get("ext_field"));
    }

    @Test("Given node A has a Java method layer; when the model is published and node B syncs; then fields and constraints replicate but Java method layers stay node-local")
    public void declarativeOnlyReplication() {
        nodeA.addModel("sync.svc", List.of(field("name")));
        nodeA.addConstraint("sync.svc", List.of("name"), "check_name");
        nodeA.addMethod("sync.svc", "ping", (c, a) -> "pong");
        numEq(syncB.sync(), 3);
        eq(nodeB.current().model("sync.svc").fields.size(),
                nodeA.current().model("sync.svc").fields.size());
        eq(nodeB.current().model("sync.svc").constraints().size(), 1);
        isTrue(nodeA.current().model("sync.svc").methodNames().contains("ping"));
        isFalse(nodeB.current().model("sync.svc").methodNames().contains("ping"));
    }

    @Test("Given node A has published two generations; when node C starts its sync; then node C catches up to the journal head at startup")
    public void startupCatchUp() {
        nodeA.addField("res.partner", field("f1"));
        nodeA.addField("res.partner", field("f2"));
        RegistryManager nodeC = new RegistryManager(Fixtures.baseModels());
        RegistrySync syncC = new RegistrySync(nodeC, store, cfg("node-c", 500));
        try {
            syncC.start();
            eq(nodeC.generation(), syncA.journal().head());
            numEq(syncC.stats().get("applied"), 2);
            notNull(nodeC.current().model("res.partner").fields.get("f1"));
            notNull(nodeC.current().model("res.partner").fields.get("f2"));
        } finally {
            syncC.stop();
        }
    }

    @Test("Given node B polling every 50ms; when node A publishes; then node B applies the generation without an explicit sync call")
    public void periodicPollingAppliesRemoteGeneration() {
        syncB.stop();
        syncB = new RegistrySync(nodeB, store, cfg("node-b", 50));
        syncB.start();
        nodeA.addField("res.partner", field("polled"));
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (nodeB.generation() < 2 && System.nanoTime() < deadline) {
            try { Thread.sleep(15); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        eq(nodeB.generation(), 2L);
        notNull(nodeB.current().model("res.partner").fields.get("polled"));
    }

    @Test("Given node A published a generation while node B is behind; when node B mutates locally; then node B publishes the merged declaration at the next generation and node A converges")
    public void concurrentLocalMutationConverges() {
        nodeA.addField("res.partner", field("a_field"));
        nodeB.addField("res.partner", field("b_field"));
        eq(syncA.journal().head(), 3L);
        eq(journalHead(3).node(), "node-b");
        isTrue(((Number) syncB.stats().get("conflicts")).intValue() >= 1);
        numEq(syncA.sync(), 1);
        notNull(nodeA.current().model("res.partner").fields.get("a_field"));
        notNull(nodeA.current().model("res.partner").fields.get("b_field"));
        notNull(nodeB.current().model("res.partner").fields.get("a_field"));
        notNull(nodeB.current().model("res.partner").fields.get("b_field"));
    }

    @Test("Given the journal contains a corrupt payload at a newer generation; when node B syncs; then its generation stays unchanged and stats report the error")
    public void corruptJournalEntryRejected() {
        store.put(RegistryJournal.MODEL, 2,
                Map.of("generation", 2L, "node", "node-a", "defs", "{not json"));
        numEq(syncB.sync(), 0);
        eq(nodeB.generation(), 1L);
        notNull(syncB.stats().get("lastError"));
    }

    @Test("Given an empty or already-current journal; when a node syncs; then zero generations are applied and the head is unchanged")
    public void syncWhenCurrentIsNoop() {
        numEq(syncB.sync(), 0);
        eq(syncA.journal().head(), 0L);
        nodeA.addField("res.partner", field("f1"));
        numEq(syncB.sync(), 1);
        numEq(syncB.sync(), 0);
        eq(syncA.journal().head(), 2L);
    }

    @Test("Given node A published a generation; when node B handles registry_sync_status and registry_sync_now; then status reports the node and now catches up")
    public void adminActionsReportAndSync() {
        nodeA.addField("res.partner", field("ext_field"));
        RpcServer rpc = new RpcServer(nodeB, store, new ModuleManager(nodeB, store),
                false, false, false, syncB);
        RpcServer.Reply status = rpc.handleAdmin("{\"action\":\"registry_sync_status\"}");
        eq(status.status(), 200);
        Map<String, Object> statusMap = jodoo.core.runtime.Json.object(status.json());
        eq(statusMap.get("nodeId"), "node-b");
        numEq(statusMap.get("generation"), 1);
        RpcServer.Reply now = rpc.handleAdmin("{\"action\":\"registry_sync_now\"}");
        eq(now.status(), 200);
        Map<String, Object> nowMap = jodoo.core.runtime.Json.object(now.json());
        numEq(nowMap.get("appliedNow"), 1);
        eq(nodeB.generation(), syncA.journal().head());
    }

    @Test("Given startup config sets registry sync keys; when resolved; then the values are applied and invalid values are rejected")
    public void startupConfigValidation() {
        Properties p = new Properties();
        p.setProperty("registry.syncEnabled", "true");
        p.setProperty("registry.syncPollIntervalMillis", "250");
        JodooConfig cfg = JodooConfig.plain(p);
        isTrue(cfg.registry().enabled());
        numEq(cfg.registry().pollIntervalMillis(), 250);
        Properties bad = new Properties();
        bad.setProperty("registry.unknown", "true");
        Throwable t = Assert.throwsOf(IllegalArgumentException.class, () -> JodooConfig.plain(bad));
        isTrue(t.getMessage().contains("registry.unknown"), t.getMessage());
    }

    @Test("Given node B has a long poll interval and a shared signal bus; when node A publishes; then node B converges from the wakeup signal before the poll cycle")
    public void signalDrivesImmediateConvergence() {
        TestSignalBus bus = new TestSignalBus();
        RegistryManager a = new RegistryManager(Fixtures.baseModels());
        RegistryManager b = new RegistryManager(Fixtures.baseModels());
        RegistrySync sa = new RegistrySync(a, store, cfg("node-a", 60000), bus);
        RegistrySync sb = new RegistrySync(b, store, cfg("node-b", 60000), bus);
        sb.start();
        try {
            a.addField("res.partner", field("signaled"));
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (b.generation() < 2 && System.nanoTime() < deadline) {
                try { Thread.sleep(10); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
            eq(b.generation(), 2L);
            eq(sb.journal().head(), 2L);
            notNull(b.current().model("res.partner").fields.get("signaled"));
            numEq(bus.published.size(), 1);
            isTrue(((Number) sb.stats().get("signalsReceived")).intValue() >= 1);
            eq(sb.stats().get("notifyMode"), "poll");
        } finally {
            sb.stop();
        }
    }

    @Test("Given node A signal publish fails; when node A publishes a declarative extension; then the journal advances and node B still converges")
    public void signalPublishFailureDoesNotBlockCommit() {
        TestSignalBus bus = new TestSignalBus();
        bus.failPublish = true;
        RegistryManager a = new RegistryManager(Fixtures.baseModels());
        RegistrySync sa = new RegistrySync(a, store, cfg("node-a", 500), bus);
        a.addField("res.partner", field("durable"));
        eq(sa.journal().head(), 2L);
        notNull(sa.stats().get("lastSignalError"));
        numEq(syncB.sync(), 1);
        notNull(nodeB.current().model("res.partner").fields.get("durable"));
    }

    @Test("Given node B listens on a signal bus; when malformed and repeated hints arrive; then its generation stays unchanged")
    public void malformedAndStaleSignalsAreIgnored() {
        TestSignalBus bus = new TestSignalBus();
        RegistryManager b = new RegistryManager(Fixtures.baseModels());
        RegistrySync sb = new RegistrySync(b, store, cfg("node-b", 60000), bus);
        sb.start();
        try {
            bus.emit("not-a-generation");
            bus.emit("9:node-a");
            bus.emit("2:node-a");
            bus.emit("2:node-a");
            try { Thread.sleep(80); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            eq(b.generation(), 1L);
            isTrue(((Number) sb.stats().get("signalsReceived")).intValue() >= 3);
        } finally {
            sb.stop();
        }
    }
}
