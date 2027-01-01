package jodoo.addons.mail;

import jodoo.addons.mail.models.InboundMessageService;
import jodoo.addons.mail.models.MailDefs;
import jodoo.addons.mail.models.MailInboundMessage;
import jodoo.addons.mail.models.MailInboundRouter;
import jodoo.core.http.RegistryPresets;
import jodoo.core.integration.Neutralization;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/mail/tests/features/inbound_messages.feature. */
public class InboundMessagesBddTest {
    private static final String TICKET = "doc.ticket";
    private RegistryManager mgr;
    private Store store;
    private Env env;
    private MessageService messages;

    @Before
    public void setup() throws Exception {
        Neutralization.setConfigOverride(null);
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(MailDefs.defs());
        defs.add(ModelDef.define("doc", TICKET)
                .inherit(MailDefs.THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").defaultValue("open").build())
                .build());
        mgr = RegistryPresets.withResModels(defs);
        store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        env = new Env(mgr.current(), store);
        messages = new MessageService(0, 0);
        messages.addRouter(InboundMessageService.asRouter(new MailInboundRouter()));
    }

    @After
    public void teardown() { Neutralization.setConfigOverride(null); }

    private static MessageEnvelope inbound(String id, String key, String recipient,
                                           String subject, String body) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("to", recipient);
        metadata.put("message_id", id + "@local");
        return new MessageEnvelope(id, MessageEnvelope.Direction.INBOUND, "email",
                List.of(recipient), "alice@example.com", subject, body, metadata, key, "corr-1");
    }

    private int alias(String local, String defaults) throws Exception {
        return env.create(MailDefs.ALIAS, Map.of(
                "alias_name", local, "alias_model", TICKET, "alias_defaults", defaults));
    }

    private List<Integer> tickets() {
        return env.search(TICKET, Query.of().domain(List.of()));
    }

    @Test("Given a mail alias bound to a thread model and a MessageService with the mail inbound router; when I ingest one inbound envelope through MessageService; then one inbound message row is stored as routed with its model, record and envelope fields and the thread and its email chatter message exist")
    public void inboundAliasIsPersistedAndRoutedThroughMessageService() throws Exception {
        alias("support", "{\"state\":\"open\"}");
        DeliveryReceipt receipt = messages.ingestInternal(env,
                inbound("env-1", "idem-1", "support@example.com", "Printer down", "Please help"));
        eq(receipt.status(), DeliveryReceipt.Status.RECEIVED);
        List<Integer> rows = env.search(MailDefs.INBOUND, Query.of().domain(
                List.of(List.of("idempotency_key", "=", "idem-1"))));
        eq(rows.size(), 1);
        int row = rows.get(0);
        eq(env.read(MailDefs.INBOUND, row, "state"), "routed");
        eq(env.read(MailDefs.INBOUND, row, "envelope_id"), "env-1");
        eq(env.read(MailDefs.INBOUND, row, "channel"), "email");
        eq(env.read(MailDefs.INBOUND, row, "sender"), "alice@example.com");
        eq(env.read(MailDefs.INBOUND, row, "route_model"), TICKET);
        int resId = ((Number) env.read(MailDefs.INBOUND, row, "route_res_id")).intValue();
        eq(env.read(TICKET, resId, "name"), "Printer down");
        eq(env.read(TICKET, resId, "state"), "open");
        eq(tickets().size(), 1);

        List<Map<String, Object>> chatter = env.searchRead(MailDefs.MESSAGE,
                Query.of().domain(List.of(
                        List.of("model", "=", TICKET),
                        List.of("res_id", "=", resId))),
                List.of("body", "message_type", "message_id"));
        eq(chatter.size(), 1);
        eq(chatter.get(0).get("body"), "Please help");
        eq(chatter.get(0).get("message_type"), "email");
    }

    @Test("Given an alias and an inbound envelope with an idempotency key; when the same logical envelope is processed twice outside the in-memory receipt cache; then the same inbound row is returned and only one thread and one email message exist")
    public void duplicateInboundEnvelopesAreIdempotent() throws Exception {
        alias("support", "{}");
        MailInboundRouter router = new MailInboundRouter();
        int first = InboundMessageService.process(env,
                inbound("env-A", "idem-dup", "support@example.com", "First", "first body"), router);
        int second = InboundMessageService.process(env,
                inbound("env-B", "idem-dup", "support@example.com", "Second", "second body"), router);
        eq(second, first);
        eq(env.search(MailDefs.INBOUND, Query.of().domain(List.of())).size(), 1);
        eq(env.read(MailDefs.INBOUND, first, "envelope_id"), "env-A");
        eq(env.read(MailDefs.INBOUND, first, "body"), "first body");
        eq(tickets().size(), 1);
        eq(env.search(MailDefs.MESSAGE, Query.of().domain(
                List.of(List.of("model", "=", TICKET)))).size(), 1);
    }

    @Test("Given an inbound envelope with no matching alias; when it is processed and then replayed after the alias is created; then the first attempt stores a dead-letter row without business records, replay routes the same row through the alias and increments its retry count, and replaying an already routed row is refused")
    public void unroutableInboundDeadLettersAndReplays() throws Exception {
        MailInboundRouter router = new MailInboundRouter();
        int row = InboundMessageService.process(env,
                inbound("env-dead", "idem-dead", "support@example.com", "No alias", "body"), router);
        eq(env.read(MailDefs.INBOUND, row, "state"), "dead_letter");
        isTrue(!String.valueOf(env.read(MailDefs.INBOUND, row, "reason")).isBlank(),
                "dead-letter reason is required");
        eq(tickets().size(), 0);

        alias("support", "{}");
        isTrue(InboundMessageService.replay(env, row, router), "replay must route after alias creation");
        eq(env.read(MailDefs.INBOUND, row, "state"), "routed");
        eq(env.read(MailDefs.INBOUND, row, "route_model"), TICKET);
        eq(env.read(MailDefs.INBOUND, row, "retry_count"), 1);
        eq(tickets().size(), 1);
        throwsOf(IllegalStateException.class, () -> InboundMessageService.replay(env, row, router));
    }

    @Test("Given an alias whose routing fails and a neutralized database; when I process the failing envelope and then process an envelope while neutralized; then the failure stores a dead-letter row with a bounded reason and no partially created record and neutralization rejects before any inbound row is stored")
    public void failingRoutingDeadLettersAtomicallyAndNeutralizationBlocks() throws Exception {
        alias("broken", "{\"missing_field\":1}");
        int row = InboundMessageService.process(env,
                inbound("env-fail", "idem-fail", "broken@example.com", "Broken", "body"),
                new MailInboundRouter());
        eq(env.read(MailDefs.INBOUND, row, "state"), "dead_letter");
        String reason = String.valueOf(env.read(MailDefs.INBOUND, row, "reason"));
        isTrue(!reason.isBlank() && reason.length() <= 200, "reason must be bounded and non-empty");
        eq(tickets().size(), 0);

        int before = env.search(MailDefs.INBOUND, Query.of().domain(List.of())).size();
        Neutralization.setConfigOverride(true);
        try {
            throwsOf(Neutralization.NeutralizedException.class,
                    () -> InboundMessageService.process(env,
                            inbound("env-n", "idem-n", "broken@example.com", "Neutral", "body"),
                            new MailInboundRouter()));
            eq(env.search(MailDefs.INBOUND, Query.of().domain(List.of())).size(), before);
        } finally {
            Neutralization.setConfigOverride(null);
        }
    }

    @Test("Given a dead-letter inbound message whose route keeps failing; when I replay it up to the bound and then once more; then the replay count stops at the declared bound and the next replay is rejected and the dead-letter listing contains only envelope id, channel, sender, reason and retry count")
    public void replayIsBoundedAndListingIsSafe() throws Exception {
        alias("broken", "{\"missing_field\":1}");
        int row = InboundMessageService.process(env,
                inbound("env-loop", "idem-loop", "broken@example.com", "Loop", "secret body"),
                new MailInboundRouter());
        eq(env.read(MailDefs.INBOUND, row, "state"), "dead_letter");
        for (int i = 1; i <= InboundMessageService.MAX_REPLAYS; i++) {
            InboundMessageService.replay(env, row, new MailInboundRouter());
            eq(env.read(MailDefs.INBOUND, row, "retry_count"), i);
            eq(env.read(MailDefs.INBOUND, row, "state"), "dead_letter");
        }
        throwsOf(IllegalStateException.class,
                () -> InboundMessageService.replay(env, row, new MailInboundRouter()));
        eq(env.read(MailDefs.INBOUND, row, "retry_count"), InboundMessageService.MAX_REPLAYS);

        List<Map<String, Object>> dead = InboundMessageService.deadLetters(env);
        eq(dead.size(), 1);
        eq(Set.copyOf(dead.get(0).keySet()),
                Set.of("id", "envelope_id", "channel", "sender", "reason", "retry_count"));
        isFalse(dead.get(0).containsKey("body"), "dead-letter listing must not expose the body");
        eq(dead.get(0).get("envelope_id"), "env-loop");
    }

    @Test("Given the mail addon package is registered; when ModuleManager installs it and then uninstalls it; then mail.inbound.message is live with document-free inbound fields while installed and the model is withdrawn after uninstall")
    public void mailAddonInstallsPersistentInboundModel() throws Exception {
        isTrue(AddonPackage.discover().contains("mail"));
        isTrue(AddonPackage.code("mail").get(0).modelClasses().contains(MailInboundMessage.class),
                "mail addon must declare inbound model");
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("mail");
        notNull(manager.current().model(MailDefs.INBOUND));
        Env installed = new Env(manager.current(), memory);
        int id = installed.create(MailDefs.INBOUND, Map.of(
                "envelope_id", "e1", "idempotency_key", "k1", "channel", "email"));
        eq(installed.read(MailDefs.INBOUND, id, "state"), "received");
        modules.uninstall("mail");
        isTrue(manager.current().model(MailDefs.INBOUND) == null);
    }
}
