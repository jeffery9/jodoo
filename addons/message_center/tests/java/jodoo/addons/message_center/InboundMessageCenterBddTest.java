package jodoo.addons.message_center;

import jodoo.addons.hr.models.HrDefs;
import jodoo.addons.hr.models.HrOrgService;
import jodoo.addons.mail.models.InboundMessageService;
import jodoo.addons.mail.models.MailDefs;
import jodoo.addons.mail.models.MailInboundRouter;
import jodoo.addons.message_center.models.MessageCenterDefs;
import jodoo.addons.message_center.models.MessageCenterModels;
import jodoo.addons.message_center.models.MessageCenterService;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.ir.MenuService;
import jodoo.core.integration.Neutralization;
import jodoo.core.message.HttpGatewayChannel;
import jodoo.core.message.MessageEnvelope;
import jodoo.core.message.MessageService;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.MethodKind;
import jodoo.core.meta.Model;
import jodoo.core.meta.ModelDef;
import jodoo.core.meta.Registry;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.AccessControl;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.After;
import jodoo.core.test.Before;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/message_center/tests/features/inbound_message_center.feature. */
public class InboundMessageCenterBddTest {
    private static final String TICKET = "doc.ticket";

    private RegistryManager mgr;
    private Store store;
    private Env env;
    private int currencyId;
    private int companyId;
    private int groupId;
    private int unitSeq;
    private int employeeSeq;

    @Before
    public void setup() throws Exception {
        Neutralization.setConfigOverride(null);
        List<ModelDef> defs = new ArrayList<>(Fixtures.resCompatibleModels());
        defs.addAll(MailDefs.defs());
        defs.addAll(HrDefs.defs());
        defs.addAll(MessageCenterDefs.defs());
        defs.add(MessageCenterDefs.messageExtension());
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
        currencyId = BddSupport.resCurrency(env, "USD", "$");
        companyId = BddSupport.resCompany(env, "Alpha", currencyId);
        groupId = BddSupport.resGroup(env, "Internal User", null);
        // uid 1 is Odoo's SUPERUSER_ID; reserve it before creating test users.
        BddSupport.resUser(env, "admin", "Admin", companyId, List.of(groupId));
    }

    @After
    public void teardown() { Neutralization.setConfigOverride(null); }

    private Env as(int uid) { return new Env(mgr.current(), store, uid); }

    private int user(String login) throws Exception {
        int partner = env.create(ResDefs.RES_PARTNER, Map.of("name", login));
        int uid = BddSupport.resUser(env, login, login, companyId, List.of(groupId));
        env.write(ResDefs.RES_USERS, List.of(uid), Map.of("partner_id", partner));
        return uid;
    }

    private int unit(String name, Integer parentId) throws Exception {
        Map<String, Object> vals = new LinkedHashMap<>();
        vals.put("name", name);
        vals.put("code", "UNIT-" + (++unitSeq));
        if (parentId != null) vals.put("parent_id", parentId);
        return HrOrgService.createUnit(env, vals);
    }

    private int member(int unitId, int uid) throws Exception {
        return HrOrgService.hire(env, Map.of("name", "Employee " + uid,
                "employee_no", "EMP-" + (++employeeSeq), "user_id", uid),
                unitId, "member", "message center membership");
    }

    private int alias(String local, String defaults) throws Exception {
        return env.create(MailDefs.ALIAS, Map.of(
                "alias_name", local, "alias_model", TICKET, "alias_defaults", defaults));
    }

    private static MessageEnvelope inbound(String id, String key, String recipient,
                                           String sender, String subject, String body) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("to", recipient);
        metadata.put("message_id", id + "@local");
        return new MessageEnvelope(id, MessageEnvelope.Direction.INBOUND, "email",
                List.of(recipient), sender, subject, body, metadata, key, "corr-" + key);
    }

    private int ingest(Env who, String recipient, String id, String key,
                       String subject, String body) throws Exception {
        return InboundMessageService.process(who,
                inbound(id, key, recipient, "client@example.com", subject, body),
                new MailInboundRouter());
    }

    private int ingest(Env who, String id, String key, String subject) throws Exception {
        return ingest(who, "support@example.com", id, key, subject, "body-" + key);
    }

    private int rowByEnvelope(String envelopeId) throws Exception {
        List<Integer> ids = env.search(MailDefs.INBOUND, Query.of().domain(
                List.of(List.of("envelope_id", "=", envelopeId))));
        eq(ids.size(), 1);
        return ids.get(0);
    }

    private static int intOf(Object value) { return ((Number) value).intValue(); }

    private static AccessControl denyRead(String deniedModel) {
        return new AccessControl() {
            @Override
            public void checkModel(Env env, String model, String mode) {
                if (deniedModel.equals(model) && "read".equals(mode))
                    throw new AccessError(model, mode, env.uid, List.of());
            }

            @Override
            public void checkFields(Env env, String model, Collection<String> fields,
                                    String mode) { }

            @Override
            public Set<String> visibleFields(Env env, String model) {
                Model m = env.reg.model(model);
                return m == null ? Set.of() : new LinkedHashSet<>(m.fields.keySet());
            }

            @Override
            public void checkRecords(Env env, String model, Collection<Integer> ids,
                                     String mode) { }

            @Override
            public void checkCreate(Env env, String model, int id) { }

            @Override
            public List<Object> ruleDomain(Env env, String model, String mode) {
                return List.of();
            }
        };
    }

    @Test("Given the message_center addon package is registered; when ModuleManager installs it and then uninstalls it; then mail.inbound.message exposes owner, unit and access scope fields while installed, the inbound access grant model and its single access row are live, and uninstall withdraws the extension fields and access rows while inbound messages survive")
    public void addonInstallsExtensionAndAccessModel() throws Exception {
        isTrue(AddonPackage.discover().contains("message_center"));
        eq(AddonPackage.code("message_center").get(0).modelClasses(), MessageCenterModels.classes());
        eq(AddonPackage.accessCsv("message_center").size(), 1);

        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        isTrue(manager.current().model(MailDefs.INBOUND) == null);
        modules.install("message_center");
        Registry reg = manager.current();
        notNull(reg.model(MailDefs.INBOUND), "mail dependency must be installed");
        notNull(reg.model(HrDefs.ORG_UNIT), "hr dependency must be installed");
        Model message = reg.model(MailDefs.INBOUND);
        for (String field : List.of("owner_id", "assigned_unit_id", "access_scope"))
            isTrue(message.fields.containsKey(field), "missing extension field " + field);
        for (String method : List.of("open_message", "set_access_scope", "assign_unit",
                "assign_owner", "grant_access"))
            isTrue(message.methodNames().contains(method), "missing message method " + method);
        Model access = reg.model(MessageCenterDefs.ACCESS);
        notNull(access, "grant model must be installed");
        isTrue(access.methodNames().contains("action_revoke"), "missing grant revoke method");

        Env installed = new Env(reg, memory);
        int row = installed.create(MailDefs.INBOUND, Map.of(
                "envelope_id", "e1", "idempotency_key", "k1", "channel", "email",
                "subject", "Installed subject"));
        eq(installed.read(MailDefs.INBOUND, row, "access_scope"), "private");
        installed.invoke(MailDefs.INBOUND, List.of(row), "set_access_scope", "public");
        eq(installed.read(MailDefs.INBOUND, row, "access_scope"), "public");
        @SuppressWarnings("unchecked")
        Map<String, Object> opened = (Map<String, Object>) installed.invoke(
                MailDefs.INBOUND, List.of(row), "open_message");
        eq(opened.get("subject"), "Installed subject");
        Map<String, Object> grantVals = new LinkedHashMap<>();
        grantVals.put("message_id", row);
        grantVals.put("level", "read");
        int grant = installed.create(MessageCenterDefs.ACCESS, grantVals);

        modules.uninstall("message_center");
        Registry after = manager.current();
        isTrue(after.model(MessageCenterDefs.ACCESS) == null, "grant model must be withdrawn");
        notNull(after.model(MailDefs.INBOUND), "mail model must survive uninstall");
        notNull(after.model(HrDefs.ORG_UNIT), "hr dependency must survive uninstall");
        for (String field : List.of("owner_id", "assigned_unit_id", "access_scope"))
            isFalse(after.model(MailDefs.INBOUND).fields.containsKey(field),
                    "extension field must be withdrawn: " + field);
        isTrue(memory.get(MailDefs.INBOUND, row) != null, "inbound rows must survive uninstall");
        isTrue(memory.get(MessageCenterDefs.ACCESS, grant) == null,
                "owned grant rows must be removed on uninstall");
    }

    @Test("Given the message_center addon package is installed with its data files and web; when I load message center views, window and client actions, menus and declared addon assets; then the inbound message kanban view selects the inbox board renderer and the list, form and search views plus window actions cover inbound messages and access grants, the message center inbox client action and nested menus resolve, declared CSS and JavaScript assets are served while tests and traversal paths return 404, and calling center_list and open_message model methods through the web client lists safe summaries and opens the message body")
    public void viewsMenusAssetsAndInboxDispatch() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("message_center");
        Env installed = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(installed, "USD", "$");
        int company = BddSupport.resCompany(installed, "Alpha", currency);
        int group = BddSupport.resGroup(installed, "Internal User", null);
        BddSupport.resUser(installed, "admin", "Admin", company, List.of(group));
        WebApp app = new WebApp(manager, memory, modules, new AclService());

        eq("center_list method kind", installed.reg.model(MailDefs.INBOUND).methodKind("center_list"),
                MethodKind.MODEL);
        for (String xmlid : List.of(
                "message_center.view_inbound_message_list",
                "message_center.view_inbound_message_form",
                "message_center.view_inbound_message_search",
                "message_center.view_inbound_message_kanban",
                "message_center.view_inbound_message_access_list",
                "message_center.view_inbound_message_access_form",
                "message_center.view_inbound_message_access_search"))
            notNull(XmlIds.find(installed, xmlid), "missing message center view xmlid: " + xmlid);

        WebApp.Response views = app.handle("GET", "/web/dataset/load_views",
                "model=mail.inbound.message&views=list,kanban,form,search");
        eq("load_views status", views.status(), 200);
        eq("load_views error", views.body().contains("\"views\""), true);
        Map<?, ?> descriptors = (Map<?, ?>) Json.object(views.body()).get("views");
        for (String type : List.of("list", "kanban", "form", "search")) {
            Map<?, ?> descriptor = (Map<?, ?>) descriptors.get(type);
            notNull(descriptor, "missing primary view " + type);
            isFalse(String.valueOf(descriptor.get("arch")).isBlank(), "blank arch for " + type);
        }
        String kanban = String.valueOf(((Map<?, ?>) descriptors.get("kanban")).get("arch"));
        isTrue(kanban.contains("js_class=\"message_inbox_board\"")
                        && kanban.contains("default_group_by=\"state\""),
                "message kanban must select the inbox board and group by state");
        String form = String.valueOf(((Map<?, ?>) descriptors.get("form")).get("arch"));
        for (String field : List.of("body", "access_scope", "owner_id", "assigned_unit_id"))
            isTrue(form.contains("name=\"" + field + "\""),
                    "message form must expose field " + field);

        WebApp.Response inbox = app.handle("GET", "/web/action/load",
                "xmlid=message_center.action_message_center_inbox");
        eq(inbox.status(), 200);
        Map<String, Object> client = Json.object(inbox.body());
        eq(client.get("type"), "ir.actions.client");
        eq(client.get("tag"), "message_center.inbox");
        eq(client.get("res_model"), MailDefs.INBOUND);
        eq(client.get("xmlid"), "message_center.action_message_center_inbox");
        notNull(client.get("type"));
        Map<String, String> windowActions = Map.of(
                "action_inbound_message", MailDefs.INBOUND,
                "action_inbound_message_access", MessageCenterDefs.ACCESS);
        for (Map.Entry<String, String> action : windowActions.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/action/load",
                    "xmlid=message_center." + action.getKey());
            eq(action.getKey(), loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), action.getValue());
            notNull(descriptor.get("type"));
            isTrue(!String.valueOf(descriptor.get("view_mode")).isBlank(), action.getKey());
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(installed).get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String xmlid : List.of("message_center.menu_message_center",
                "message_center.menu_message_center_inbox",
                "message_center.menu_message_center_all",
                "message_center.menu_message_center_access"))
            isTrue(byXmlid.containsKey(xmlid), "missing message center menu xmlid: " + xmlid);
        eq(byXmlid.get("message_center.menu_message_center").get("web_icon"), "lucide:envelope");
        eq(byXmlid.get("message_center.menu_message_center_inbox").get("action_model"),
                "ir.actions.client");
        eq(byXmlid.get("message_center.menu_message_center_inbox").get("action_id"),
                ((Number) client.get("id")).intValue());
        eq(byXmlid.get("message_center.menu_message_center_all").get("action_model"),
                "ir.actions.act_window");

        WebApp.Response bootstrap = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootstrap.status(), 200);
        List<?> assets = (List<?>) Json.object(bootstrap.body()).get("assets");
        for (String path : List.of(
                "/web/addons/message_center/static/src/css/message_center.css",
                "/web/addons/message_center/static/src/js/message_center.js"))
            isTrue(assets.stream().anyMatch(a -> path.equals(((Map<?, ?>) a).get("path"))),
                    "bootstrap must advertise " + path);
        WebApp.Response js = app.handle("GET",
                "/web/addons/message_center/static/src/js/message_center.js", null);
        eq(js.status(), 200);
        isTrue(js.contentType().startsWith("application/javascript"));
        eq(js.body(), AddonPackage.text("message_center", "static/src/js/message_center.js"));
        isTrue(js.body().contains("message_inbox_board")
                && js.body().contains("message_center.inbox"));
        WebApp.Response css = app.handle("GET",
                "/web/addons/message_center/static/src/css/message_center.css", null);
        eq(css.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(css.body().contains(".o_message_center"));
        eq(app.handle("POST", "/web/addons/message_center/static/src/js/message_center.js", null)
                .status(), 405);
        eq(app.handle("GET", "/web/addons/message_center/tests/js/message_center.test.js", null)
                .status(), 404);
        eq(app.handle("GET", "/web/addons/message_center/static/../manifest.toml", null).status(),
                404);

        Map<String, Object> rowVals = new LinkedHashMap<>();
        rowVals.put("envelope_id", "env-ui-1");
        rowVals.put("idempotency_key", "key-ui-1");
        rowVals.put("channel", "email");
        rowVals.put("sender", "sender@example.com");
        rowVals.put("recipients", "owner@example.com");
        rowVals.put("subject", "UI inbox subject");
        rowVals.put("body", "UI inbox body");
        rowVals.put("metadata", "{\"secret\":true}");
        rowVals.put("access_scope", "public");
        rowVals.put("owner_id", 1);
        int row = installed.create(MailDefs.INBOUND, rowVals);

        WebApp.Response listed = app.handle("POST", "/web/dataset/call_kw", null,
                Json.stringify(Map.of("model", MailDefs.INBOUND, "method", "center_list",
                        "args", List.of("email", "received", 100), "kwargs", Map.of(), "uid", 1)));
        eq("center_list status", listed.status(), 200);
        eq("center_list error", listed.body().contains("\"result\""), true);
        List<?> summaries = (List<?>) Json.object(listed.body()).get("result");
        eq(summaries.size(), 1);
        Map<?, ?> summary = (Map<?, ?>) summaries.get(0);
        eq(summary.get("id"), row);
        eq(summary.get("subject"), "UI inbox subject");
        isFalse(summary.containsKey("body"), "center_list must omit body");
        isFalse(summary.containsKey("metadata"), "center_list must omit metadata");
        isFalse(summary.containsKey("recipients"), "center_list must omit recipients");
        WebApp.Response filtered = app.handle("POST", "/web/dataset/call_kw", null,
                Json.stringify(Map.of("model", MailDefs.INBOUND, "method", "center_list",
                        "args", List.of("sms", "", 100), "kwargs", Map.of(), "uid", 1)));
        eq(filtered.status(), 200);
        eq(((List<?>) Json.object(filtered.body()).get("result")).size(), 0);

        WebApp.Response opened = app.handle("POST", "/web/dataset/call_kw", null,
                Json.stringify(Map.of("model", MailDefs.INBOUND, "method", "open_message",
                        "args", List.of(List.of(row)), "kwargs", Map.of(), "uid", 1)));
        eq("open_message status", opened.status(), 200);
        eq("open_message error", opened.body().contains("\"result\""), true);
        Map<?, ?> detail = (Map<?, ?>) Json.object(opened.body()).get("result");
        eq(detail.get("subject"), "UI inbox subject");
        eq(detail.get("body"), "UI inbox body");
        notNull(detail.get("linked_records"));
    }

    @Test("Given inbound email, SMS and HTTP messages in the runtime; when the message center lists all messages and filters by channel, state and limit; then all three messages appear once with their channel, sender, subject and state, and summaries omit body, metadata and recipients while opening returns the message body")
    public void centerListsChannelsSafely() throws Exception {
        alias("support", "{}");
        int emailRow = ingest(env, "env-email", "key-email", "Email subject");

        MessageService messages = new MessageService(0, 0);
        HttpGatewayChannel sms = new HttpGatewayChannel("sms", "sms",
                "https://gateway.example/sms", "", null, Map.of(), 1000);
        HttpGatewayChannel http = new HttpGatewayChannel("http", "webhook",
                "https://gateway.example/hook", "", null, Map.of(), 1000);
        messages.register(sms);
        messages.register(http);
        messages.addRouter(InboundMessageService.asRouter(new MailInboundRouter()));
        sms.ingestWebhook(env, messages, Json.stringify(Map.of(
                "from", "+15550001", "to", "support@example.com",
                "subject", "SMS subject", "body", "sms body",
                "idempotency_key", "key-sms", "id", "env-sms")), "");
        http.ingestWebhook(env, messages, Json.stringify(Map.of(
                "from", "device@example.com", "to", "support@example.com",
                "subject", "HTTP subject", "body", "http body",
                "idempotency_key", "key-http", "id", "env-http")), "");
        int smsRow = rowByEnvelope("env-sms");
        int httpRow = rowByEnvelope("env-http");

        List<Map<String, Object>> all = MessageCenterService.list(env, null, null, 0);
        eq(all.size(), 3);
        Set<String> expectedSummary = Set.of("id", "envelope_id", "channel", "sender",
                "subject", "state", "access_scope", "owner_id", "assigned_unit_id",
                "linked_model", "linked_res_id");
        Map<String, Map<String, Object>> byChannel = new LinkedHashMap<>();
        for (Map<String, Object> summary : all) {
            eq(Set.copyOf(summary.keySet()), expectedSummary);
            isFalse(summary.containsKey("body"), "summary must not expose body");
            isFalse(summary.containsKey("metadata"), "summary must not expose metadata");
            isFalse(summary.containsKey("recipients"), "summary must not expose recipients");
            byChannel.put(String.valueOf(summary.get("channel")), summary);
        }
        eq(Set.copyOf(byChannel.keySet()), Set.of("email", "sms", "http"));
        eq(byChannel.get("email").get("envelope_id"), "env-email");
        eq(byChannel.get("email").get("sender"), "client@example.com");
        eq(byChannel.get("email").get("subject"), "Email subject");
        eq(byChannel.get("email").get("state"), "routed");
        eq(byChannel.get("sms").get("envelope_id"), "env-sms");
        eq(byChannel.get("sms").get("sender"), "+15550001");
        eq(byChannel.get("sms").get("subject"), "SMS subject");
        eq(byChannel.get("sms").get("state"), "dead_letter");
        eq(byChannel.get("http").get("envelope_id"), "env-http");
        eq(byChannel.get("http").get("sender"), "device@example.com");
        eq(byChannel.get("http").get("subject"), "HTTP subject");
        eq(byChannel.get("http").get("state"), "dead_letter");

        List<Map<String, Object>> smsOnly = MessageCenterService.list(env, "sms", null, 0);
        eq(smsOnly.size(), 1);
        eq(smsOnly.get(0).get("id"), smsRow);
        List<Map<String, Object>> routed = MessageCenterService.list(env, null, "routed", 0);
        eq(routed.size(), 1);
        eq(routed.get(0).get("id"), emailRow);
        List<Map<String, Object>> httpDead = MessageCenterService.list(
                env, "http", "dead_letter", 0);
        eq(httpDead.size(), 1);
        eq(httpDead.get(0).get("id"), httpRow);
        eq(MessageCenterService.list(env, null, null, 1).size(), 1);

        Map<String, Object> detail = MessageCenterService.open(env, emailRow);
        eq(detail.get("subject"), "Email subject");
        eq(detail.get("body"), "body-key-email");
        eq(detail.get("channel"), "email");
        eq(detail.get("state"), "routed");
        isTrue(detail.get("linked_records") instanceof List<?>, "open must include linked_records");
    }

    @Test("Given inbound messages routed to readable, forbidden and removed business tickets; when the owner opens each message; then a readable linked ticket shows its model, id and name, a forbidden linked ticket is marked inaccessible without leaking its name, and a removed linked ticket is marked missing")
    public void openShowsLinkedBusinessRecordsWithAccessChecks() throws Exception {
        alias("support", "{}");
        alias("secret", "{\"name\":\"Confidential Ticket\"}");
        int alice = user("alice");
        int bob = user("bob");

        int readable = ingest(as(alice), "support@example.com", "env-read", "key-read",
                "Printer down", "Please help");
        int ticketId = intOf(env.read(MailDefs.INBOUND, readable, "route_res_id"));
        eq(env.read(TICKET, ticketId, "name"), "Printer down");
        Map<String, Object> readableDetail = MessageCenterService.open(as(alice), readable);
        List<?> readableLinks = (List<?>) readableDetail.get("linked_records");
        eq(readableLinks.size(), 1);
        Map<?, ?> link = (Map<?, ?>) readableLinks.get(0);
        eq(link.get("model"), TICKET);
        eq(link.get("res_id"), ticketId);
        eq(link.get("name"), "Printer down");
        eq(link.get("accessible"), true);
        eq(link.get("missing"), false);

        int removedMessage = ingest(as(alice), "support@example.com", "env-removed", "key-removed",
                "Removed ticket", "body");
        int removedTicket = intOf(env.read(MailDefs.INBOUND, removedMessage, "route_res_id"));
        env.unlink(TICKET, List.of(removedTicket));
        Map<String, Object> removedDetail = MessageCenterService.open(as(alice), removedMessage);
        List<?> removedLinks = (List<?>) removedDetail.get("linked_records");
        eq(removedLinks.size(), 1);
        Map<?, ?> removedLink = (Map<?, ?>) removedLinks.get(0);
        eq(removedLink.get("model"), TICKET);
        eq(removedLink.get("res_id"), removedTicket);
        eq(removedLink.get("accessible"), false);
        eq(removedLink.get("missing"), true);
        isNull(removedLink.get("name"));

        int secretMessage = ingest(as(bob), "secret@example.com", "env-secret", "key-secret",
                "Bob inquiry", "Bob message");
        int secretTicket = intOf(env.read(MailDefs.INBOUND, secretMessage, "route_res_id"));
        eq(env.read(TICKET, secretTicket, "name"), "Confidential Ticket");
        Env restrictedBob = new Env(mgr.current(), store, bob, denyRead(TICKET));
        Map<String, Object> secretDetail = MessageCenterService.open(restrictedBob, secretMessage);
        List<?> secretLinks = (List<?>) secretDetail.get("linked_records");
        eq(secretLinks.size(), 1);
        Map<?, ?> secretLink = (Map<?, ?>) secretLinks.get(0);
        eq(secretLink.get("model"), TICKET);
        eq(secretLink.get("res_id"), secretTicket);
        eq(secretLink.get("accessible"), false);
        eq(secretLink.get("missing"), false);
        isNull(secretLink.get("name"));
        isFalse(Json.stringify(secretDetail).contains("Confidential Ticket"),
                "inaccessible linked record name must not leak");
    }

    @Test("Given users in related organization units and a private inbound message owned by one user; when the owner assigns a unit, changes the scope and grants or revokes unit and user access; then only users allowed by the scope or grants can list or open the message, invalid scopes, levels, targets and clearing a unit under unit scope are rejected, and non-managers cannot change scope, unit, owner or grants")
    public void scopesUnitsAndGrantsControlAccess() throws Exception {
        int hq = unit("HQ", null);
        int unitA = unit("Unit A", hq);
        int unitB = unit("Unit B", hq);
        int unitAChild = unit("Unit A Child", unitA);
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int dave = user("dave");
        member(unitA, bob);
        member(unitB, carol);
        member(unitAChild, dave);
        alias("support", "{}");

        int msg = ingest(as(alice), "env-scope", "key-scope", "Scope subject");
        eq(env.read(MailDefs.INBOUND, msg, "access_scope"), "private");
        eq(intOf(env.read(MailDefs.INBOUND, msg, "owner_id")), alice);
        eq(MessageCenterService.list(as(alice), null, null, 0).size(), 1);
        MessageCenterService.open(as(alice), msg);
        eq(MessageCenterService.list(as(bob), null, null, 0).size(), 0);
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(bob), msg));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.setAccessScope(as(alice), msg, "unit"));

        isTrue(MessageCenterService.assignUnit(as(alice), msg, unitA));
        eq(intOf(env.read(MailDefs.INBOUND, msg, "assigned_unit_id")), unitA);
        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "unit"));
        eq(env.read(MailDefs.INBOUND, msg, "access_scope"), "unit");
        MessageCenterService.open(as(bob), msg);
        MessageCenterService.open(as(dave), msg);
        eq(MessageCenterService.list(as(dave), null, null, 0).size(), 1);
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(carol), msg));

        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "restricted"));
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(bob), msg));
        int unitGrant = MessageCenterService.grantAccess(as(alice), msg, unitA, 0, null);
        isTrue(unitGrant > 0);
        eq(MessageCenterService.grantAccess(as(alice), msg, unitA, 0, "read"), unitGrant);
        MessageCenterService.open(as(bob), msg);
        MessageCenterService.open(as(dave), msg);
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(carol), msg));

        int userGrant = MessageCenterService.grantAccess(as(alice), msg, 0, carol, "read");
        MessageCenterService.open(as(carol), msg);
        eq(MessageCenterService.list(as(carol), null, null, 0).size(), 1);
        isTrue(MessageCenterService.revokeAccess(as(alice), userGrant));
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(carol), msg));

        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.setAccessScope(as(alice), msg, "bogus"));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.grantAccess(as(alice), msg, unitA, carol, "read"));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.grantAccess(as(alice), msg, 0, 0, "read"));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.grantAccess(as(alice), msg, 0, carol, "execute"));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.grantAccess(as(alice), msg, 99999, 0, "read"));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.setAccessScope(as(bob), msg, "public"));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.assignUnit(as(bob), msg, unitB));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.assignOwner(as(bob), msg, bob));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.grantAccess(as(bob), msg, 0, bob, "read"));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.revokeAccess(as(bob), unitGrant));

        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "unit"));
        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.assignUnit(as(alice), msg, 0));
        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "restricted"));
        MessageCenterService.open(as(bob), msg);
        isTrue(MessageCenterService.revokeAccess(as(alice), unitGrant));
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(bob), msg));

        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "public"));
        MessageCenterService.open(as(carol), msg);
        eq(MessageCenterService.list(as(carol), null, null, 0).size(), 1);
        isTrue(MessageCenterService.setAccessScope(as(alice), msg, "private"));
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(carol), msg));
    }

    @Test("Given a private inbound message owned by one user with a manage grant for another user; when the owner transfers ownership to a third user and the new owner revokes the manage grant; then the manage grantee can open, list and delegate access before revocation, the previous owner is denied until the new owner grants access, and the revoked manage grantee and invalid owner assignments are rejected")
    public void ownershipTransferAndManageGrantDelegate() throws Exception {
        alias("support", "{}");
        int alice = user("alice");
        int bob = user("bob");
        int carol = user("carol");
        int msg = ingest(as(alice), "env-owner", "key-owner", "Owner subject");

        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(bob), msg));
        int bobManage = MessageCenterService.grantAccess(as(alice), msg, 0, bob, "manage");
        isTrue(bobManage > 0);
        MessageCenterService.open(as(bob), msg);
        eq(MessageCenterService.list(as(bob), null, null, 0).size(), 1);
        isTrue(MessageCenterService.setAccessScope(as(bob), msg, "restricted"));
        eq(env.read(MailDefs.INBOUND, msg, "access_scope"), "restricted");
        int carolGrant = MessageCenterService.grantAccess(as(bob), msg, 0, carol, "read");
        MessageCenterService.open(as(carol), msg);

        isTrue(MessageCenterService.assignOwner(as(alice), msg, carol));
        eq(intOf(env.read(MailDefs.INBOUND, msg, "owner_id")), carol);
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(alice), msg));
        eq(MessageCenterService.list(as(alice), null, null, 0).size(), 0);
        MessageCenterService.open(as(carol), msg);
        isTrue(MessageCenterService.revokeAccess(as(carol), bobManage));
        throwsOf(IllegalStateException.class, () -> MessageCenterService.open(as(bob), msg));
        eq(MessageCenterService.list(as(bob), null, null, 0).size(), 0);
        isTrue(MessageCenterService.revokeAccess(as(carol), carolGrant));
        MessageCenterService.open(as(carol), msg);

        throwsOf(IllegalStateException.class,
                () -> MessageCenterService.assignOwner(as(alice), msg, bob));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.assignOwner(as(carol), msg, 0));
        throwsOf(IllegalArgumentException.class,
                () -> MessageCenterService.assignOwner(as(carol), msg, 99999));

        int aliceRead = MessageCenterService.grantAccess(as(carol), msg, 0, alice, "read");
        isTrue(aliceRead > 0);
        MessageCenterService.open(as(alice), msg);
        eq(MessageCenterService.list(as(alice), null, null, 0).size(), 1);
    }
}
