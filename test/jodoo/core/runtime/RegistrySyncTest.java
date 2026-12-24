package jodoo.core.runtime;

import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.runtime.MemoryStore;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.runtime.Store;
import jodoo.core.config.JodooConfig;
import jodoo.core.config.RegistrySyncConfig;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static jodoo.core.test.Assert.*;

/** Unit coverage for RegistryJournal, RegistrySync and RegistrySyncConfig. */
public class RegistrySyncTest {
    private static ModelDef ext(String field) {
        return ModelDef.define("dyn", "").inherit("res.partner")
                .field(FieldDef.of(field, FieldType.CHAR).build()).build();
    }

    @Test("Journal head, entry and entriesAfter are ordered and minGeneration never moves backwards")
    public void journalOrdering() {
        Store store = new MemoryStore();
        RegistryJournal journal = new RegistryJournal(store);
        eq(journal.head(), 0L);
        eq(journal.entry(1), null);
        eq(journal.publish("n1", List.of(ext("f1")), 1), 1L);
        eq(journal.publish("n2", List.of(ext("f2")), 1), 2L);
        eq(journal.publish("n3", List.of(ext("f3")), 5), 5L);
        eq(journal.head(), 5L);
        eq(journal.entry(2).node(), "n2");
        eq(journal.entriesAfter(0).size(), 3);
        eq(journal.entriesAfter(0).get(2).generation(), 5L);
        eq(journal.entriesAfter(2).size(), 1);
        eq(journal.entriesAfter(5).size(), 0);
    }

    @Test("RegistryManager listeners fire on local publishes and are bypassed by applySynced")
    public void listenerAndApplySynced() {
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        AtomicInteger events = new AtomicInteger();
        mgr.onGeneration(r -> events.incrementAndGet());
        mgr.addField("res.partner", FieldDef.of("a", FieldType.CHAR).build());
        eq(events.get(), 1);
        eq(mgr.generation(), 2L);
        mgr.applySynced(7, List.of(ext("b")));
        eq(events.get(), 1);
        eq(mgr.generation(), 7L);
        notNull(mgr.current().model("res.partner").fields.get("b"));
        Registry stale = mgr.current();
        mgr.applySynced(3, List.of(ext("c")));
        same(mgr.current(), stale);
        eq(mgr.generation(), 7L);
    }

    @Test("RegistrySyncConfig validates nodeId and poll interval and supports toBuilder copy")
    public void syncConfigValidation() {
        RegistrySyncConfig cfg = RegistrySyncConfig.builder()
                .enabled(true).nodeId("n1").pollIntervalMillis(250).syncOnStart(false).build();
        isTrue(cfg.enabled());
        eq(cfg.nodeId(), "n1");
        numEq(cfg.pollIntervalMillis(), 250);
        isFalse(cfg.syncOnStart());
        eq(cfg.toBuilder().nodeId("n2").build().nodeId(), "n2");
        throwsOf(IllegalArgumentException.class, () -> RegistrySyncConfig.builder().nodeId(" ").build());
        throwsOf(IllegalArgumentException.class,
                () -> RegistrySyncConfig.builder().pollIntervalMillis(49).build());
        throwsOf(IllegalArgumentException.class,
                () -> RegistrySyncConfig.builder().pollIntervalMillis(60001).build());
    }

    @Test("JodooConfig loads registry sync overrides and rejects invalid values")
    public void configLoaderIntegration() {
        Properties p = new Properties();
        p.setProperty("registry.syncEnabled", "true");
        p.setProperty("registry.nodeId", "node-x");
        p.setProperty("registry.syncPollIntervalMillis", "120");
        JodooConfig cfg = JodooConfig.plain(p);
        isTrue(cfg.registry().enabled());
        eq(cfg.registry().nodeId(), "node-x");
        numEq(cfg.registry().pollIntervalMillis(), 120);
        eq(JodooConfig.envKey("registry.syncEnabled"), "JODOO_REGISTRY_SYNCENABLED");
        throwsOf(IllegalArgumentException.class, () -> JodooConfig.plain(new Properties() {{
            setProperty("registry.syncEnabled", "yes");
        }}));
    }

    @Test("Disabled sync never writes to the journal")
    public void disabledSyncIsPassive() {
        Store store = new MemoryStore();
        RegistryManager mgr = new RegistryManager(Fixtures.baseModels());
        new RegistrySync(mgr, store, RegistrySyncConfig.builder().enabled(false).build());
        mgr.addField("res.partner", FieldDef.of("local", FieldType.CHAR).build());
        eq(new RegistryJournal(store).head(), 0L);
        eq(mgr.generation(), 2L);
    }
}
