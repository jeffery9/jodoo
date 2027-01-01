package jodoo.addons.mail;

import jodoo.addons.mail.models.MailDefs;
import jodoo.addons.mail.models.MailInboundRouter;
import jodoo.addons.mail.models.MailModels;
import jodoo.addons.mail.models.MailService;
import jodoo.addons.mail.models.MailTrackHook;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.IrDefs;
import jodoo.core.message.DeliveryReceipt;
import jodoo.core.message.MessageChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MetaModelCodec;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.res.ResDefs;
import jodoo.core.security.MaskingService;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebBackend;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios for R26 mail.thread chatter and inbound email routing. */
public class MailThreadBddTest {
    private static final String TICKET = "doc.ticket";

    private static Fixtures.Runtime runtime() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(MailDefs.defs());
        defs.add(ModelDef.define("doc", TICKET)
                .inherit(MailDefs.THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").defaultValue("open").build())
                .build());
        RegistryManager mgr = RegistryPresets.withResModels(defs);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    private static int user(Env root, String login, int partnerId) throws Exception {
        int company = BddSupport.resCompany(root, "Alpha", BddSupport.resCurrency(root, "USD", "$"));
        int group = BddSupport.resGroup(root, "Internal User", null);
        int uid = BddSupport.resUser(root, login, login, company, List.of(group));
        root.write(ResDefs.RES_USERS, List.of(uid), Map.of("partner_id", partnerId));
        return uid;
    }

    @Test("Given a mail.thread model; when message_post is called with a subtype; then a message with author is created")
    public void messagePostWithSubtype() throws Exception {
        Fixtures.Runtime r = runtime();
        Env root = r.env();
        int partner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Alice"));
        int uid = user(root, "alice", partner);
        Env env = new Env(r.reg(), r.store(), uid);
        int ticket = env.create(TICKET, Map.of("name", "Printer down"));
        Object ids = env.invoke(TICKET, List.of(ticket), "message_post", "We are on it",
                "mail.mt_comment", "Printer down");
        int mid = ((Number) ((List<?>) ids).get(0)).intValue();
        eq(env.read(MailDefs.MESSAGE, mid, "body"), "We are on it");
        eq(env.read(MailDefs.MESSAGE, mid, "subtype"), "mail.mt_comment");
        eq(env.read(MailDefs.MESSAGE, mid, "subject"), "Printer down");
        eq(env.read(MailDefs.MESSAGE, mid, "model"), TICKET);
        eq(env.read(MailDefs.MESSAGE, mid, "res_id"), ticket);
        eq(env.read(MailDefs.MESSAGE, mid, "author_id"), partner);
    }

    @Test("Given tracked fields; when message_track records a diff inside an aborted transaction; then messages roll back")
    public void trackedDiffsAndRollback() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int ticket = env.create(TICKET, Map.of("name", "Old", "state", "open"));
        Map<String, Object> before = env.read(TICKET, List.of(ticket), List.of()).get(0);
        env.write(TICKET, List.of(ticket), Map.of("name", "New", "state", "done"));
        Object ids = env.invoke(TICKET, List.of(ticket), "message_track",
                before, List.of("name", "state"));
        eq(((List<?>) ids).size(), 2);
        eq(env.searchCount(MailDefs.MESSAGE, Query.of().domain(
                List.of(List.of("model", "=", TICKET), List.of("res_id", "=", ticket)))), 2);
        List<Integer> notifications = env.search(MailDefs.MESSAGE, List.of(
                List.of("tracked_field", "=", "state")));
        eq(env.read(MailDefs.MESSAGE, notifications.get(0), "old_value"), "open");
        eq(env.read(MailDefs.MESSAGE, notifications.get(0), "new_value"), "done");

        throwsOf(IllegalStateException.class, () -> env.inTransaction(() -> {
            Map<String, Object> snapshot = env.read(TICKET, List.of(ticket), List.of()).get(0);
            env.write(TICKET, List.of(ticket), Map.of("name", "Rolled back"));
            MailService.track(env, TICKET, List.of(ticket), snapshot, List.of("name"));
            throw new IllegalStateException("abort");
        }));
        eq(env.searchCount(MailDefs.MESSAGE, Query.of().domain(
                List.of(List.of("model", "=", TICKET), List.of("res_id", "=", ticket)))), 2);
    }

    private static Fixtures.Runtime trackingRuntime() throws Exception {
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(MailDefs.defs());
        defs.add(ModelDef.define("doc", TICKET)
                .inherit(MailDefs.THREAD)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").defaultValue("open").track(true).build())
                .field(FieldDef.of("card", FieldType.CHAR).mask("card").track(true).build())
                .field(FieldDef.of("secret", FieldType.CHAR)
                        .protect("encrypt", "track-key").track(true).build())
                .field(FieldDef.of("note", FieldType.TEXT).build())
                .build());
        RegistryManager mgr = RegistryPresets.withResModels(defs)
                .trackHook(MailTrackHook.INSTANCE);
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        return new Fixtures.Runtime(mgr, store, new Env(mgr.current(), store));
    }

    @Test("Given a mail.thread model with tracked, masked, protected and untracked fields; when Env.write changes values; then only tracked diffs are posted with masked values")
    public void automaticTrackedDiffsOnEnvWrite() throws Exception {
        MaskingService.setKey("track-key", "rotation-secret");
        Fixtures.Runtime r = trackingRuntime();
        Env root = r.env();
        int partner = root.create(ResDefs.RES_PARTNER, Map.of("name", "Bob"));
        user(root, "system", partner); // id 1 (SUPERUSER_ID); bob gets a non-superuser id
        int uid = user(root, "bob", partner);
        Env writer = new Env(r.reg(), r.store(), uid);
        int ticket = root.create(TICKET, Map.of("name", "Printer down", "state", "open",
                "card", "4111111111111111", "secret", "alpha", "note", "n1"));

        writer.write(TICKET, List.of(ticket), Map.of("state", "done",
                "secret", "beta", "note", "n2"));
        List<Integer> messages = writer.search(MailDefs.MESSAGE, List.of(
                List.of("model", "=", TICKET), List.of("res_id", "=", ticket)));
        eq(messages.size(), 1);
        eq(writer.read(MailDefs.MESSAGE, messages.get(0), "message_type"), "notification");
        eq(writer.read(MailDefs.MESSAGE, messages.get(0), "tracked_field"), "state");
        eq(writer.read(MailDefs.MESSAGE, messages.get(0), "old_value"), "open");
        eq(writer.read(MailDefs.MESSAGE, messages.get(0), "new_value"), "done");
        isTrue(!String.valueOf(writer.read(MailDefs.MESSAGE, messages.get(0), "body"))
                .contains("alpha"));

        writer.write(TICKET, List.of(ticket), Map.of("card", "4111222233334444"));
        messages = writer.search(MailDefs.MESSAGE, List.of(
                List.of("model", "=", TICKET), List.of("res_id", "=", ticket)));
        eq(messages.size(), 2);
        List<Integer> cardMsgs = writer.search(MailDefs.MESSAGE, List.of(
                List.of("tracked_field", "=", "card")));
        eq(cardMsgs.size(), 1);
        eq(r.reg().model(TICKET).fields.get("card").maskPolicy, "card");
        eq(writer.read(MailDefs.MESSAGE, cardMsgs.get(0), "old_value"), "****-****-****-1111");
        eq(writer.read(MailDefs.MESSAGE, cardMsgs.get(0), "new_value"), "****-****-****-4444");
        isTrue(!String.valueOf(writer.read(MailDefs.MESSAGE, cardMsgs.get(0), "body"))
                .contains("4111"));

        // Unchanged writes and skip_automation produce no new tracked messages.
        writer.write(TICKET, List.of(ticket), Map.of("state", "done"));
        writer.withContext(Map.of("skip_automation", true))
                .write(TICKET, List.of(ticket), Map.of("state", "open"));
        eq(writer.searchCount(MailDefs.MESSAGE, Query.of().domain(List.of(
                List.of("model", "=", TICKET), List.of("res_id", "=", ticket)))), 2);

        // A tracked change inside an aborted transaction rolls back its chatter message.
        throwsOf(IllegalStateException.class, () -> writer.inTransaction(() -> {
            writer.write(TICKET, List.of(ticket), Map.of("state", "done"));
            throw new IllegalStateException("abort");
        }));
        eq(writer.searchCount(MailDefs.MESSAGE, Query.of().domain(List.of(
                List.of("model", "=", TICKET), List.of("res_id", "=", ticket)))), 2);
        eq(writer.read(TICKET, ticket, "state"), "open");

        FieldDef tracked = FieldDef.of("state", FieldType.SELECTION)
                .selection("open", "done").track(true).build();
        Map<String, Object> encoded = MetaModelCodec.encodeFieldRow(tracked, 1, null);
        eq(encoded.get("track"), true);
        isTrue(MetaModelCodec.decodeField(encoded, Map.of()).track);
    }

    @Test("Given the mail addon; when ModuleManager installs and uninstalls it; then the generation-scoped tracked-diff hook is wired and withdrawn")
    public void mailAddonInstallWiresTrackHook() throws Exception {
        isTrue(AddonPackage.discover().contains("mail"));
        eq(MailDefs.defs().stream().mapToInt(d -> d.methods.size()).sum(), 9);

        RegistryManager mgr = RegistryPresets.withResModels(List.of());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        isNull(mgr.current().trackHook);
        modules.install("mail");
        isTrue(mgr.current().trackHook == MailTrackHook.INSTANCE);
        mgr.addModel("dyn.tracked", List.of(FieldDef.of("name", FieldType.CHAR).build()));
        isTrue(mgr.current().trackHook == MailTrackHook.INSTANCE);
        modules.uninstall("mail");
        isNull(mgr.current().trackHook);
    }

    @Test("Given partners; when message_subscribe and message_unsubscribe run; then follower rows are tombstoned and reactivated")
    public void followerSubscribeUnsubscribe() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int p1 = env.create(ResDefs.RES_PARTNER, Map.of("name", "P1"));
        int p2 = env.create(ResDefs.RES_PARTNER, Map.of("name", "P2"));
        int ticket = env.create(TICKET, Map.of("name", "Follow me"));
        env.invoke(TICKET, List.of(ticket), "message_subscribe", List.of(p1, p2));
        eq(env.searchCount(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                List.of("res_model", "=", TICKET), List.of("res_id", "=", ticket),
                List.of("active", "=", true)))), 2);
        Object count = env.invoke(TICKET, List.of(ticket), "message_unsubscribe", List.of(p1));
        eq(count, 1);
        eq(env.searchCount(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                List.of("res_model", "=", TICKET), List.of("res_id", "=", ticket),
                List.of("active", "=", true)))), 1);
        env.invoke(TICKET, List.of(ticket), "message_subscribe", List.of(p1));
        eq(env.searchCount(MailDefs.FOLLOWERS, Query.of().domain(List.of(
                List.of("res_model", "=", TICKET), List.of("res_id", "=", ticket),
                List.of("active", "=", true)))), 2);
    }

    @Test("Given an activity type; when activity_schedule, action_done and action_cancel run; then state transitions persist")
    public void activityScheduleAndCompletion() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int partner = env.create(ResDefs.RES_PARTNER, Map.of("name", "Owner"));
        int uid = user(env, "owner", partner);
        int type = env.create(MailDefs.ACTIVITY_TYPE, Map.of(
                "name", "Call", "days_to_deadline", 3));
        int ticket = env.create(TICKET, Map.of("name", "Callback"));
        Object scheduled = new Env(r.reg(), r.store(), uid).invoke(TICKET, List.of(ticket),
                "activity_schedule", type, "Call customer", null, uid);
        int aid = ((Number) ((List<?>) scheduled).get(0)).intValue();
        eq(env.read(MailDefs.ACTIVITY, aid, "state"), "planned");
        eq(env.read(MailDefs.ACTIVITY, aid, "date_deadline"),
                java.time.LocalDate.now().plusDays(3).toString());
        env.invoke(MailDefs.ACTIVITY, List.of(aid), "action_done");
        eq(env.read(MailDefs.ACTIVITY, aid, "state"), "done");
        env.invoke(MailDefs.ACTIVITY, List.of(aid), "action_cancel");
        eq(env.read(MailDefs.ACTIVITY, aid, "state"), "cancelled");
    }

    @Test("Given an activity type with an icon; when action_feedback records a note; then the activity is done and the feedback is posted on the target thread")
    public void activityFeedbackAndTypeIcon() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int partner = env.create(ResDefs.RES_PARTNER, Map.of("name", "Feedback owner"));
        int uid = user(env, "feedback", partner);
        Env caller = new Env(r.reg(), r.store(), uid);
        int type = env.create(MailDefs.ACTIVITY_TYPE, Map.of(
                "name", "Call", "icon", "phone", "days_to_deadline", 1));
        eq(env.read(MailDefs.ACTIVITY_TYPE, type, "icon"), "phone");
        int ticket = env.create(TICKET, Map.of("name", "Callback"));
        Object scheduled = caller.invoke(TICKET, List.of(ticket),
                "activity_schedule", type, "Call customer", null, uid);
        int aid = ((Number) ((List<?>) scheduled).get(0)).intValue();
        caller.invoke(MailDefs.ACTIVITY, List.of(aid), "action_feedback", "Customer asked for Monday");
        eq(env.read(MailDefs.ACTIVITY, aid, "state"), "done");
        List<Map<String, Object>> messages = env.searchRead(MailDefs.MESSAGE,
                Query.of().domain(List.of(List.of("model", "=", TICKET),
                        List.of("res_id", "=", ticket))), List.of("body", "subtype"));
        eq(messages.size(), 1);
        eq(messages.get(0).get("body"), "Customer asked for Monday");
        eq(messages.get(0).get("subtype"), "mail.mt_comment");
    }

    @Test("Given the mail addon package; when ModuleManager installs it; then mail.thread, chatter models, methods and ACL declarations are live")
    public void mailAddonInstallsThroughModuleManager() throws Exception {
        isTrue(AddonPackage.discover().contains("mail"));
        eq(AddonPackage.code("mail").get(0).modelClasses(), MailModels.classes());
        eq(MailDefs.defs().stream().mapToInt(d -> d.methods.size()).sum(), 9);
        eq(AddonPackage.accessCsv("mail").size(), 7);

        RegistryManager mgr = RegistryPresets.withResModels(List.of());
        Store store = new MemoryStore();
        new MetaAdmin(mgr, store, EnvRecordOps.factory(mgr, store));
        ModuleManager modules = new ModuleManager(mgr, store);
        new ModuleMetaAdmin(mgr, store, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        isTrue(mgr.current().model(MailDefs.MESSAGE) == null);
        modules.install("mail");
        isTrue(mgr.current().model(MailDefs.THREAD).abstractModel);
        for (String m : List.of(MailDefs.MESSAGE, MailDefs.FOLLOWERS, MailDefs.ALIAS,
                MailDefs.ACTIVITY, MailDefs.ACTIVITY_TYPE))
            notNull(mgr.current().model(m));
        for (String method : List.of("message_post", "message_subscribe",
                "message_unsubscribe", "message_is_follower", "activity_schedule",
                "message_track"))
            isTrue(mgr.current().defs().stream()
                    .filter(d -> MailDefs.THREAD.equals(d.target()))
                    .anyMatch(d -> d.methods.containsKey(method)));
        isTrue(mgr.current().defs().stream()
                .filter(d -> MailDefs.ACTIVITY.equals(d.target()))
                .anyMatch(d -> d.methods.containsKey("action_done")
                        && d.methods.containsKey("action_cancel")));

        Env env = new Env(mgr.current(), store);
        int partner = env.create(ResDefs.RES_PARTNER, Map.of("name", "Via addon"));
        List<Integer> ids = MailService.post(env, ResDefs.RES_PARTNER, List.of(partner),
                "Installed", "comment", "Hello");
        eq(env.read(MailDefs.MESSAGE, ids.get(0), "body"), "Installed");
        modules.uninstall("mail");
        isTrue(mgr.current().model(MailDefs.MESSAGE) == null);
    }

    @Test("Given a mail.alias bound to a mail.thread model; when an inbound envelope arrives at the alias; then message_new creates a record with defaults and posts an email message")
    public void inboundAliasCreatesThread() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        env.create(MailDefs.ALIAS, Map.of("alias_name", "support", "alias_model", TICKET,
                "alias_defaults", "{\"state\":\"open\"}"));
        MailInboundRouter.Route route = new MailInboundRouter().route(env,
                inbound("mail-1", "alice@example.com", "Printer down", "Please help",
                        Map.of("to", "support@example.com", "message_id", "mail-1@local")));
        eq(route.disposition(), MailInboundRouter.Disposition.NEW);
        eq(route.model(), TICKET);
        eq(env.read(TICKET, route.resId(), "name"), "Printer down");
        eq(env.read(TICKET, route.resId(), "state"), "open");
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "body"), "Please help");
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "message_type"), "email");
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "message_id"), "mail-1@local");
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "model"), TICKET);
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "res_id"), route.resId());
    }

    @Test("Given an existing chatter message; when a reply arrives at the catchall address with an In-Reply-To header; then message_route updates the same thread")
    public void inboundReplyUpdatesExistingThread() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        config(env, MailInboundRouter.CATCHALL_DOMAIN_PARAM, "example.com");
        config(env, MailInboundRouter.CATCHALL_ALIAS_PARAM, "catchall");
        int ticket = env.create(TICKET, Map.of("name", "Original"));
        MailService.postEmail(env, TICKET, ticket, "First", "Original", "root@local", null);
        MailInboundRouter.Route route = new MailInboundRouter().route(env,
                inbound("mail-2", "alice@example.com", "Re: Original", "Follow up",
                        Map.of("delivered_to", "catchall@example.com",
                                "in_reply_to", "<root@local>",
                                "references", "<unknown@local> <root@local>",
                                "message_id", "mail-2@local")));
        eq(route.disposition(), MailInboundRouter.Disposition.UPDATE);
        eq(route.model(), TICKET);
        eq(route.resId(), ticket);
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "body"), "Follow up");
        eq(env.searchCount(MailDefs.MESSAGE,
                Query.of().domain(List.of(List.of("model", "=", TICKET)))), 2);
    }

    @Test("Given an alias restricted to partners; when an unknown sender writes to it; then the message is rejected and no record is created")
    public void inboundAliasEnforcesContactPolicy() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        int partner = env.create(ResDefs.RES_PARTNER,
                Map.of("name", "Alice", "email", "alice@example.com"));
        env.create(MailDefs.ALIAS, Map.of("alias_name", "partners", "alias_model", TICKET,
                "alias_contact", "partners"));
        MailInboundRouter router = new MailInboundRouter();
        eq(router.route(env, inbound("mail-3", "stranger@example.com", "Hi", "Body",
                Map.of("to", "partners@example.com"))).disposition(),
                MailInboundRouter.Disposition.REJECTED);
        eq(env.searchCount(TICKET, Query.of()), 0);
        MailInboundRouter.Route route = router.route(env,
                inbound("mail-4", "alice@example.com", "Hi", "Body",
                        Map.of("to", "partners@example.com")));
        eq(route.disposition(), MailInboundRouter.Disposition.NEW);
        eq(env.read(MailDefs.MESSAGE, route.messageId(), "author_id"), partner);
    }

    @Test("Given the R33 inbound router chain; when a scripted channel delivers an envelope; then the mail router posts it on the aliased thread")
    public void inboundChannelDeliversThroughRouterChain() throws Exception {
        Fixtures.Runtime r = runtime();
        Env env = r.env();
        env.create(MailDefs.ALIAS, Map.of("alias_name", "support", "alias_model", TICKET));
        MessageEnvelope envelope = inbound("mail-5", "alice@example.com", "New ticket", "Body",
                Map.of("to", "support@example.com", "message_id", "mail-5@local"));
        MessageService messages = new MessageService();
        messages.register(new ScriptedChannel(envelope));
        messages.addRouter(new MailInboundRouter().asRouter());
        eq(messages.receive(env, "mailbox", 10).size(), 1);
        List<Map<String, Object>> rows = env.searchRead(MailDefs.MESSAGE,
                List.of(List.of("message_id", "=", "mail-5@local")), List.of("body", "model"));
        eq(rows.size(), 1);
        eq(rows.get(0).get("body"), "Body");
        eq(rows.get(0).get("model"), TICKET);
    }

    private static void config(Env env, String key, String value) throws Exception {
        env.create(IrDefs.IR_CONFIG_PARAMETER, Map.of("key", key, "value", value));
    }

    private static MessageEnvelope inbound(String id, String sender, String subject,
                                           String body, Map<String, Object> meta) {
        return new MessageEnvelope(id, MessageEnvelope.Direction.INBOUND, "mailbox", List.of(),
                sender, subject, body, meta, "inbound:" + id, null);
    }

    private static final class ScriptedChannel implements MessageChannel {
        private final MessageEnvelope envelope;

        ScriptedChannel(MessageEnvelope envelope) { this.envelope = envelope; }

        @Override public String id() { return "mailbox"; }
        @Override public String kind() { return "email"; }

        @Override public DeliveryReceipt send(Env env, MessageEnvelope e) {
            throw new IllegalArgumentException("inbound-only test channel");
        }

        @Override public List<MessageEnvelope> receive(Env env, int limit) {
            return List.of(envelope);
        }
    }
}
