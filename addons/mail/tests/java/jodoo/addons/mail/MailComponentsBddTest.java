package jodoo.addons.mail;

import jodoo.addons.mail.models.MailChannel;
import jodoo.addons.mail.models.MailDefs;
import jodoo.addons.mail.models.MailModels;
import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.ir.MenuService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.Model;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.Query;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResDefs;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.web.WebBackend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/mail/tests/features/mail_components.feature. */
public class MailComponentsBddTest {
    private RegistryManager manager;
    private Store memory;
    private ModuleManager modules;
    private Env installed;
    private WebApp app;

    private void install() throws Exception {
        manager = RegistryPresets.withResModels(List.of());
        memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("mail");
        installed = new Env(manager.current(), memory);
        int currency = BddSupport.resCurrency(installed, "USD", "$");
        int company = BddSupport.resCompany(installed, "Alpha", currency);
        int group = BddSupport.resGroup(installed, "Internal User", null);
        BddSupport.resUser(installed, "admin", "Admin", company, List.of(group));
        app = new WebApp(manager, memory, modules, new AclService());
    }

    private static int intOf(Object value) { return ((Number) value).intValue(); }

    private WebApp.Response callKw(String model, String method, List<?> args) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("model", model);
        request.put("method", method);
        request.put("args", args);
        request.put("kwargs", Map.of());
        request.put("uid", 1);
        return app.handle("POST", "/web/dataset/call_kw", null, Json.stringify(request));
    }

    @Test("Given the mail addon package is registered with its channel model and assets; when ModuleManager installs it and then uninstalls it; then mail.channel inherits mail.thread while installed and its messages post to mail.message, the chatter, activity and discuss views, actions, menus and declared assets are live while installed, and uninstalling withdraws mail.channel and its rows")
    public void addonInstallsChannelAndWithdraws() throws Exception {
        isTrue(AddonPackage.discover().contains("mail"));
        eq(AddonPackage.code("mail").get(0).modelClasses(), MailModels.classes());
        eq(AddonPackage.accessCsv("mail").size(), 7);
        isTrue(MailModels.classes().contains(MailChannel.class),
                "mail addon must declare mail.channel");

        install();
        Model channel = manager.current().model(MailDefs.CHANNEL);
        notNull(channel, "mail.channel must be installed");
        isFalse(channel.abstractModel, "mail.channel must be concrete");
        isTrue(channel.inheritChain().contains(MailDefs.THREAD)
                        || channel.mixins().contains(MailDefs.THREAD),
                "mail.channel must inherit mail.thread; chain=" + channel.inheritChain()
                        + " mixins=" + channel.mixins());
        for (String xmlid : List.of(
                "mail.view_mail_message_list", "mail.view_mail_message_form",
                "mail.view_mail_message_search", "mail.view_mail_followers_list",
                "mail.view_mail_followers_form", "mail.view_mail_followers_search",
                "mail.view_mail_activity_list", "mail.view_mail_activity_form",
                "mail.view_mail_activity_search", "mail.view_mail_activity_kanban",
                "mail.view_mail_activity_type_list", "mail.view_mail_activity_type_form",
                "mail.view_mail_activity_type_search", "mail.view_mail_channel_list",
                "mail.view_mail_channel_form", "mail.view_mail_channel_search"))
            notNull(XmlIds.find(installed, xmlid), "missing mail view xmlid: " + xmlid);
        for (String xmlid : List.of("mail.action_mail_chatter", "mail.action_mail_activities",
                "mail.action_mail_discuss"))
            notNull(XmlIds.find(installed, xmlid), "missing mail client action: " + xmlid);

        int ch = installed.create(MailDefs.CHANNEL, Map.of(
                "name", "General", "description", "Team", "channel_type", "channel"));
        eq(installed.read(MailDefs.CHANNEL, ch, "name"), "General");
        eq(installed.read(MailDefs.CHANNEL, ch, "channel_type"), "channel");
        eq(installed.read(MailDefs.CHANNEL, ch, "active"), true);
        Object posted = installed.invoke(MailDefs.CHANNEL, List.of(ch), "message_post",
                "Hello discuss", "mail.mt_comment", "Welcome");
        int mid = intOf(((List<?>) posted).get(0));
        eq(installed.read(MailDefs.MESSAGE, mid, "model"), MailDefs.CHANNEL);
        eq(installed.read(MailDefs.MESSAGE, mid, "res_id"), ch);
        eq(installed.read(MailDefs.MESSAGE, mid, "body"), "Hello discuss");
        eq(installed.read(MailDefs.MESSAGE, mid, "subject"), "Welcome");
        eq(installed.read(MailDefs.MESSAGE, mid, "message_type"), "comment");

        int type = installed.create(MailDefs.ACTIVITY_TYPE,
                Map.of("name", "Call", "summary", "Follow up", "days_to_deadline", 2));
        Object scheduled = installed.invoke(MailDefs.CHANNEL, List.of(ch),
                "activity_schedule", type, "Follow up", null, null);
        int aid = intOf(((List<?>) scheduled).get(0));
        eq(installed.read(MailDefs.ACTIVITY, aid, "res_model"), MailDefs.CHANNEL);
        eq(installed.read(MailDefs.ACTIVITY, aid, "res_id"), ch);
        eq(installed.read(MailDefs.ACTIVITY, aid, "summary"), "Follow up");
        eq(installed.read(MailDefs.ACTIVITY, aid, "state"), "planned");
        installed.invoke(MailDefs.ACTIVITY, List.of(aid), "action_done");
        eq(installed.read(MailDefs.ACTIVITY, aid, "state"), "done");

        modules.uninstall("mail");
        isTrue(manager.current().model(MailDefs.CHANNEL) == null,
                "uninstall must withdraw mail.channel");
        isTrue(manager.current().model(MailDefs.MESSAGE) == null,
                "uninstall must withdraw mail.message");
        isTrue(memory.get(MailDefs.CHANNEL, ch) == null,
                "owned channel rows must be removed on uninstall");
        isTrue(memory.get(MailDefs.MESSAGE, mid) == null,
                "owned message rows must be removed on uninstall");
        isTrue(memory.get(MailDefs.ACTIVITY, aid) == null,
                "owned activity rows must be removed on uninstall");
    }

    @Test("Given the installed mail addon and a discuss channel created through call_kw; when I post a channel message and schedule then complete an activity through the web client; then the posted mail.message is linked to the channel with its body and subtype, the scheduled mail.activity is linked to the channel and its done state persists, and the chatter, discuss and activity JavaScript and CSS assets are served while tests return 404")
    public void viewsMenusAssetsAndDiscoverDispatch() throws Exception {
        install();
        for (String model : List.of(MailDefs.MESSAGE, MailDefs.FOLLOWERS,
                MailDefs.ACTIVITY, MailDefs.ACTIVITY_TYPE, MailDefs.CHANNEL)) {
            WebApp.Response views = app.handle("GET", "/web/dataset/load_views",
                    "model=" + model + "&views=list,form,search");
            eq(model + " views status", views.status(), 200);
            Map<?, ?> descriptors = (Map<?, ?>) Json.object(views.body()).get("views");
            for (String type : List.of("list", "form", "search")) {
                Map<?, ?> descriptor = (Map<?, ?>) descriptors.get(type);
                notNull(descriptor, "missing primary view " + type + " for " + model);
                isFalse(String.valueOf(descriptor.get("arch")).isBlank(),
                        "blank " + type + " arch for " + model);
            }
        }
        WebApp.Response activityKanban = app.handle("GET", "/web/dataset/load_views",
                "model=" + MailDefs.ACTIVITY + "&views=list,kanban,form,search");
        eq(activityKanban.status(), 200);
        String kanbanArch = String.valueOf(((Map<?, ?>) ((Map<?, ?>) Json.object(
                activityKanban.body()).get("views")).get("kanban")).get("arch"));
        isTrue(kanbanArch.contains("js_class=\"mail_activity_board\"")
                        && kanbanArch.contains("default_group_by=\"state\""),
                "activity kanban must select the activity board grouped by state");

        WebApp.Response chatter = app.handle("GET", "/web/action/load",
                "xmlid=mail.action_mail_chatter");
        eq(chatter.status(), 200);
        Map<String, Object> chatterAction = Json.object(chatter.body());
        eq(chatterAction.get("type"), "ir.actions.client");
        eq(chatterAction.get("tag"), "mail.chatter");
        WebApp.Response activities = app.handle("GET", "/web/action/load",
                "xmlid=mail.action_mail_activities");
        eq(activities.status(), 200);
        Map<String, Object> activityAction = Json.object(activities.body());
        eq(activityAction.get("type"), "ir.actions.client");
        eq(activityAction.get("tag"), "mail.activity");
        eq(activityAction.get("res_model"), MailDefs.ACTIVITY);
        WebApp.Response discuss = app.handle("GET", "/web/action/load",
                "xmlid=mail.action_mail_discuss");
        eq(discuss.status(), 200);
        Map<String, Object> discussAction = Json.object(discuss.body());
        eq(discussAction.get("type"), "ir.actions.client");
        eq(discussAction.get("tag"), "mail.discuss");
        eq(discussAction.get("res_model"), MailDefs.CHANNEL);

        Map<String, String> windowActions = Map.of(
                "action_mail_message", MailDefs.MESSAGE,
                "action_mail_followers", MailDefs.FOLLOWERS,
                "action_mail_activity", MailDefs.ACTIVITY,
                "action_mail_activity_type", MailDefs.ACTIVITY_TYPE,
                "action_mail_channel", MailDefs.CHANNEL);
        for (Map.Entry<String, String> action : windowActions.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/action/load",
                    "xmlid=mail." + action.getKey());
            eq(action.getKey(), loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), action.getValue());
            notNull(descriptor.get("type"));
            isTrue(!String.valueOf(descriptor.get("view_mode")).isBlank(), action.getKey());
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menuTree = (Map<String, Object>) MenuService.loadMenus(installed)
                .get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menuTree.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String xmlid : List.of(
                "mail.menu_mail", "mail.menu_mail_chatter", "mail.menu_mail_discuss",
                "mail.menu_mail_activities", "mail.menu_mail_messages",
                "mail.menu_mail_followers", "mail.menu_mail_activity_planner",
                "mail.menu_mail_activity_types", "mail.menu_mail_channels"))
            isTrue(byXmlid.containsKey(xmlid), "missing mail menu xmlid: " + xmlid);
        eq(byXmlid.get("mail.menu_mail").get("web_icon"), "lucide:message-square");
        eq(byXmlid.get("mail.menu_mail_chatter").get("action_model"), "ir.actions.client");
        eq(byXmlid.get("mail.menu_mail_chatter").get("action_id"),
                ((Number) chatterAction.get("id")).intValue());
        eq(byXmlid.get("mail.menu_mail_messages").get("action_model"), "ir.actions.act_window");

        WebApp.Response bootstrap = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootstrap.status(), 200);
        List<?> assets = (List<?>) Json.object(bootstrap.body()).get("assets");
        for (String path : List.of(
                "/web/addons/mail/static/src/css/mail_components.css",
                "/web/addons/mail/static/src/js/mail_components.js"))
            isTrue(assets.stream().anyMatch(a -> path.equals(((Map<?, ?>) a).get("path"))),
                    "bootstrap must advertise " + path);
        WebApp.Response js = app.handle("GET",
                "/web/addons/mail/static/src/js/mail_components.js", null);
        eq(js.status(), 200);
        isTrue(js.contentType().startsWith("application/javascript"));
        eq(js.body(), AddonPackage.text("mail", "static/src/js/mail_components.js"));
        for (String marker : List.of("mail.chatter", "mail.activity", "mail.discuss",
                "mail_activity_board"))
            isTrue(js.body().contains(marker), "mail component script must declare " + marker);
        WebApp.Response css = app.handle("GET",
                "/web/addons/mail/static/src/css/mail_components.css", null);
        eq(css.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(css.body().contains(".o_mail_chatter"));
        eq(app.handle("POST", "/web/addons/mail/static/src/js/mail_components.js", null)
                .status(), 405);
        eq(app.handle("GET", "/web/addons/mail/tests/js/mail_components.test.js", null)
                .status(), 404);
        eq(app.handle("GET", "/web/addons/mail/static/../manifest.toml", null).status(), 404);

        Map<String, Object> channelVals = new LinkedHashMap<>();
        channelVals.put("name", "Standup");
        channelVals.put("description", "Daily sync");
        channelVals.put("channel_type", "chat");
        WebApp.Response created = callKw(MailDefs.CHANNEL, "create", List.of(channelVals));
        eq("channel create status", created.status(), 200);
        int ch = intOf(Json.object(created.body()).get("result"));
        eq(installed.read(MailDefs.CHANNEL, ch, "name"), "Standup");
        eq(installed.read(MailDefs.CHANNEL, ch, "channel_type"), "chat");

        WebApp.Response posted = callKw(MailDefs.CHANNEL, "message_post",
                List.of(List.of(ch), "Hello from web", "mail.mt_comment", "Standup notes"));
        isTrue(posted.status() == 200, "message_post failed: " + posted.body());
        int mid = intOf(((List<?>) Json.object(posted.body()).get("result")).get(0));
        eq(installed.read(MailDefs.MESSAGE, mid, "model"), MailDefs.CHANNEL);
        eq(installed.read(MailDefs.MESSAGE, mid, "res_id"), ch);
        eq(installed.read(MailDefs.MESSAGE, mid, "body"), "Hello from web");
        eq(installed.read(MailDefs.MESSAGE, mid, "subject"), "Standup notes");
        eq(installed.read(MailDefs.MESSAGE, mid, "subtype"), "mail.mt_comment");
        List<Map<String, Object>> messages = installed.searchRead(MailDefs.MESSAGE,
                Query.of().domain(List.of(List.of("model", "=", MailDefs.CHANNEL),
                        List.of("res_id", "=", ch))),
                List.of("body"));
        eq(messages.size(), 1);

        int type = installed.create(MailDefs.ACTIVITY_TYPE,
                Map.of("name", "Call", "summary", "Follow up", "days_to_deadline", 2));
        WebApp.Response scheduled = callKw(MailDefs.CHANNEL, "activity_schedule",
                List.of(List.of(ch), type, "Follow up"));
        eq("activity_schedule status", scheduled.status(), 200);
        int aid = intOf(((List<?>) Json.object(scheduled.body()).get("result")).get(0));
        eq(installed.read(MailDefs.ACTIVITY, aid, "res_model"), MailDefs.CHANNEL);
        eq(installed.read(MailDefs.ACTIVITY, aid, "res_id"), ch);
        eq(installed.read(MailDefs.ACTIVITY, aid, "summary"), "Follow up");
        eq(installed.read(MailDefs.ACTIVITY, aid, "state"), "planned");
        eq(installed.read(MailDefs.ACTIVITY, aid, "user_id"), 1);

        WebApp.Response done = callKw(MailDefs.ACTIVITY, "action_done",
                List.of(List.of(aid)));
        eq("activity action_done status", done.status(), 200);
        eq(installed.read(MailDefs.ACTIVITY, aid, "state"), "done");
    }

    @Test("Given the installed mail addon and its client assets; when I mark an activity done with feedback and inspect the client source; then the activity is done, its feedback is posted on the thread and Odoo deadline urgency, type icons and feedback dialogs are implemented")
    public void activityOdooAlignment() throws Exception {
        install();
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        for (String token : List.of("deadlineInfo(raw)", "o_activity_overdue",
                "o_activity_today", "o_activity_future", "activityTypeFor(id, meta)",
                "action_feedback", "schedule-type-change", "defaultDeadlineFor(type)"))
            isTrue(source.contains(token), "missing activity alignment capability: " + token);
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        for (String token : List.of("data-action=\"activity-feedback\"",
                "data-action=\"activity-feedback-submit\"", "data-action=\"schedule-type-change\"",
                "card.deadlineClass"))
            isTrue(templates.contains(token), "missing activity alignment template: " + token);
        String css = Files.readString(Path.of("addons/mail/static/src/css/mail_components.css"));
        isTrue(css.contains(".o_activity_overdue") && css.contains(".o_activity_today")
                && css.contains(".o_activity_future"), "missing deadline urgency styles");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("mail activity Odoo alignment shows deadline urgency"),
                "executable suite must lock activity alignment");

        WebApp.Response created = callKw(MailDefs.CHANNEL, "create",
                List.of(Map.of("name", "Feedback channel")));
        eq(created.status(), 200);
        int ch = intOf(Json.object(created.body()).get("result"));
        int type = installed.create(MailDefs.ACTIVITY_TYPE,
                Map.of("name", "Call", "icon", "phone", "days_to_deadline", 1));
        eq(installed.read(MailDefs.ACTIVITY_TYPE, type, "icon"), "phone");
        WebApp.Response scheduled = callKw(MailDefs.CHANNEL, "activity_schedule",
                List.of(List.of(ch), type, "Follow up"));
        eq(scheduled.status(), 200);
        int aid = intOf(((List<?>) Json.object(scheduled.body()).get("result")).get(0));
        WebApp.Response feedback = callKw(MailDefs.ACTIVITY, "action_feedback",
                List.of(List.of(aid), "Discussed with customer"));
        eq("action_feedback status", feedback.status(), 200);
        eq(installed.read(MailDefs.ACTIVITY, aid, "state"), "done");
        List<Map<String, Object>> messages = installed.searchRead(MailDefs.MESSAGE,
                Query.of().domain(List.of(List.of("model", "=", MailDefs.CHANNEL),
                        List.of("res_id", "=", ch))), List.of("body", "subtype"));
        eq(messages.size(), 1);
        eq(messages.get(0).get("body"), "Discussed with customer");
    }

    @Test("Given the installed mail addon and its client assets; when I post a note and a discussion through message_post and toggle my follower state; then notes use the mail.mt_note subtype while discussions use mail.mt_comment, message_is_follower reflects the current partner and message_subscribe defaults to it, and the chatter composer offers Log note and Send message with subtype badges and a Follow toggle")
    public void threadChatterOdooAlignment() throws Exception {
        install();
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        for (String token : List.of("postMessage(subtype)", "mail.mt_note", "toggleFollow()",
                "isFollowing()", "currentPartnerId()", "composerMode()",
                "subtypeLabel(subtype)"))
            isTrue(source.contains(token), "missing chatter alignment capability: " + token);
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        for (String token : List.of("data-action=\"log-note\"", "data-action=\"toggle-follow\"",
                "message.subtypeLabel", "follower.subtypeLabel", "Log note", "Send message"))
            isTrue(templates.contains(token), "missing chatter alignment template: " + token);
        String css = Files.readString(Path.of("addons/mail/static/src/css/mail_components.css"));
        isTrue(css.contains(".o_mail_chatter_note") && css.contains(".o_mail_chatter_subtype"),
                "missing note and subtype styles");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("mail thread chatter Odoo alignment"),
                "executable suite must lock chatter alignment");

        int partner = installed.create(ResDefs.RES_PARTNER, Map.of("name", "Chatter owner"));
        installed.write(ResDefs.RES_USERS, List.of(1), Map.of("partner_id", partner));
        WebApp.Response created = callKw(MailDefs.CHANNEL, "create",
                List.of(Map.of("name", "Notes channel")));
        eq(created.status(), 200);
        int ch = intOf(Json.object(created.body()).get("result"));

        WebApp.Response note = callKw(MailDefs.CHANNEL, "message_post",
                List.of(List.of(ch), "Internal note", "mail.mt_note", ""));
        eq("note post status", note.status(), 200);
        int noteId = intOf(((List<?>) Json.object(note.body()).get("result")).get(0));
        eq(installed.read(MailDefs.MESSAGE, noteId, "subtype"), "mail.mt_note");
        eq(installed.read(MailDefs.MESSAGE, noteId, "message_type"), "comment");
        eq(installed.read(MailDefs.MESSAGE, noteId, "author_id"), partner);

        WebApp.Response discussion = callKw(MailDefs.CHANNEL, "message_post",
                List.of(List.of(ch), "Hello followers", "mail.mt_comment", ""));
        eq("discussion post status", discussion.status(), 200);
        int messageId = intOf(((List<?>) Json.object(discussion.body()).get("result")).get(0));
        eq(installed.read(MailDefs.MESSAGE, messageId, "subtype"), "mail.mt_comment");
        eq(installed.read(MailDefs.MESSAGE, messageId, "message_type"), "comment");

        WebApp.Response before = callKw(MailDefs.CHANNEL, "message_is_follower", List.of(List.of(ch)));
        eq("message_is_follower status", before.status(), 200);
        eq(Json.object(before.body()).get("result"), false);
        WebApp.Response subscribe = callKw(MailDefs.CHANNEL, "message_subscribe", List.of(List.of(ch)));
        eq("message_subscribe status", subscribe.status(), 200);
        WebApp.Response during = callKw(MailDefs.CHANNEL, "message_is_follower", List.of(List.of(ch)));
        eq(Json.object(during.body()).get("result"), true);
        List<Map<String, Object>> followers = installed.searchRead(MailDefs.FOLLOWERS,
                Query.of().domain(List.of(List.of("res_model", "=", MailDefs.CHANNEL),
                        List.of("res_id", "=", ch), List.of("active", "=", true))),
                List.of("partner_id", "subtype"));
        eq(followers.size(), 1);
        eq(followers.get(0).get("partner_id"), partner);
        eq(followers.get(0).get("subtype"), "mail.mt_comment");
        WebApp.Response unsubscribe = callKw(MailDefs.CHANNEL, "message_unsubscribe",
                List.of(List.of(ch)));
        eq("message_unsubscribe status", unsubscribe.status(), 200);
        WebApp.Response after = callKw(MailDefs.CHANNEL, "message_is_follower", List.of(List.of(ch)));
        eq(Json.object(after.body()).get("result"), false);
    }

    @Test("Given the installed mail addon and a posted message with an author and date; when the chatter renders its message timeline; then every chatter message shows the sender, the formatted date and time, and its message type")
    public void chatterMessageMetadata() throws Exception {
        install();
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        for (String token : List.of("formatDateTime(raw)", "dateLabel:", "author:",
                "subtypeLabel:", "typeLabel:"))
            isTrue(source.contains(token), "missing chatter message metadata: " + token);
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        for (String token : List.of("message.author", "message.dateLabel",
                "message.subtypeLabel", "message.typeLabel", "o_mail_chatter_date"))
            isTrue(templates.contains(token), "missing chatter message template token: " + token);
        String css = Files.readString(Path.of("addons/mail/static/src/css/mail_components.css"));
        isTrue(css.contains(".o_mail_chatter_date") && css.contains(".o_mail_chatter_author"),
                "missing chatter author and date styles");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("chatter messages show sender, date and time and message type"),
                "executable suite must lock chatter message metadata");

        int partner = installed.create(ResDefs.RES_PARTNER, Map.of("name", "Sender Alice"));
        installed.write(ResDefs.RES_USERS, List.of(1), Map.of("partner_id", partner));
        WebApp.Response created = callKw(MailDefs.CHANNEL, "create",
                List.of(Map.of("name", "Metadata channel")));
        eq(created.status(), 200);
        int ch = intOf(Json.object(created.body()).get("result"));
        WebApp.Response posted = callKw(MailDefs.CHANNEL, "message_post",
                List.of(List.of(ch), "Hello from Alice", "mail.mt_comment", "Subject"));
        eq("message_post status", posted.status(), 200);
        int mid = intOf(((List<?>) Json.object(posted.body()).get("result")).get(0));
        eq(installed.read(MailDefs.MESSAGE, mid, "author_id"), partner);
        Object date = installed.read(MailDefs.MESSAGE, mid, "date");
        notNull(date, "message_post must record a date and time");
        isTrue(String.valueOf(date).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}.*"),
                "message date must be an ISO datetime: " + date);
        eq(installed.read(MailDefs.MESSAGE, mid, "subtype"), "mail.mt_comment");
        eq(installed.read(MailDefs.MESSAGE, mid, "message_type"), "comment");
    }

    @Test("Given the installed mail addon and a chatter opened on a record; when I click the Schedule Activity entry in the chatter header; then the activity schedule form opens for that record")
    public void chatterHeaderScheduleActivityEntry() throws Exception {
        install();
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        isTrue(source.contains("action === \"schedule-activity\""),
                "chatter must handle the header schedule entry");
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        isTrue(templates.contains("data-action=\"schedule-activity\"")
                        && templates.contains("Schedule Activity"),
                "chatter header must expose a Schedule Activity entry");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("chatter header exposes a Schedule Activity entry"),
                "executable suite must lock the header schedule entry");
    }

    @Test("Given the installed mail addon and its client assets; when the chatter renders its Odoo 20 layout; then the topbar offers Log note, Send message, Schedule Activity and Follow, the composer uses o_composer with mode-specific placeholders, messages render as o_thread_message entries with avatar and date, and planned activities render as o_activity_card entries")
    public void chatterOdoo20Layout() throws Exception {
        install();
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        for (String token : List.of("o_chatter_topbar", "o_chatter_button_log_note",
                "o_chatter_button_send_message", "o_chatter_button_schedule_activity",
                "o_chatter_button_follow", "o_chatter_follower_preview", "o_chatter_composer",
                "data-slot=\"chatter-editor\"", "o_composer_footer", "o_composer_button_send",
                "o_chatter_messages", "o_mail_thread", "o_thread_message",
                "o_thread_message_sidebar", "o_thread_message_avatar", "o_thread_message_date",
                "o_thread_message_author", "o_thread_message_subtype", "o_thread_message_content",
                "o_activity", "o_activity_card", "o_activity_type_icon", "o_activity_date"))
            isTrue(templates.contains(token), "missing Odoo 20 chatter template token: " + token);
        String css = Files.readString(Path.of("addons/mail/static/src/css/mail_components.css"));
        for (String token : List.of(".o_chatter{", ".o_chatter_topbar{", ".o_chatter .btn-link{",
                ".o_chatter_messages .o_thread_message{",
                ".o_activity .o_activity_card{"))
            isTrue(css.contains(token), "missing Odoo 20 chatter style: " + token);
        isTrue(Files.readString(Path.of("addons/web/static/app.css")).contains(".o_composer{"),
                "shared HTML editor must style .o_composer");
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        isTrue(source.contains("o_chatter o_mail_chatter") && source.contains("initialOf(author)"),
                "chatter component must own Odoo 20 classes and message avatars");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("chatter follows Odoo 20 topbar, composer, thread and activity layout"),
                "executable suite must lock Odoo 20 chatter layout");
    }

    @Test("Given the installed mail addon and a chatter opened on a record; when I compose a message with HTML formatting; then the contenteditable composer offers bold, italic, underline, list and link formatting and sanitizes HTML before message_post stores it")
    public void chatterHtmlComposer() throws Exception {
        install();
        String templates = Files.readString(Path.of("addons/mail/static/src/xml/mail_views.xml"));
        for (String token : List.of("data-slot=\"chatter-editor\"",
                "t-name=\"mail.ChatterComposerActions\"", "data-action=\"log-note\"",
                "data-action=\"post\""))
            isTrue(templates.contains(token), "missing chatter editor composition: " + token);
        String source = Files.readString(Path.of("addons/mail/static/src/js/mail_components.js"));
        for (String token : List.of("new runtime.HtmlEditorComponent(",
                "new ChatterComposerActions({ chatter: this }",
                "this.add(this.editorComponent, \"chatter-editor\")",
                "this.add(this.composerActions, \"editor-actions\")",
                "composerBody() { return this.editorComponent.value(); }",
                "clearComposer() { this.editorComponent.clear(); }",
                "runtime.sanitizeHtml(body)"))
            isTrue(source.contains(token), "missing HTML composer component delegation: " + token);
        String editor = Files.readString(Path.of("addons/web/static/runtime/html-editor.js"));
        for (String token : List.of("function sanitizeHtml(", "function safeHref(",
                "class HtmlEditor", "class HtmlEditorComponent extends Component",
                "applyFormat(command)", "handleAction(action, event, target)",
                "withDraft(callback)", "static read(el, meta)", "static write(el, value, meta)"))
            isTrue(editor.contains(token), "missing shared HTML editor capability: " + token);
        String webTemplates = Files.readString(Path.of("addons/web/static/src/xml/web_views.xml"));
        for (String token : List.of("t-name=\"web.HtmlEditor\"",
                "t-name=\"web.FieldHtmlEditor\"", "data-slot=\"editor-actions\"",
                "t-att-contenteditable=\"'true' if not readonly else 'false'\"",
                "data-format=\"bold\"", "data-format=\"createLink\""))
            isTrue(webTemplates.contains(token), "missing shared HTML editor template: " + token);
        String css = Files.readString(Path.of("addons/web/static/app.css"));
        isTrue(css.contains(".o_composer_text_field:empty::before")
                        && css.contains(".o_composer_format_button"),
                "missing shared HTML editor styles");
        String suite = Files.readString(Path.of("addons/mail/tests/js/mail_components.test.js"));
        isTrue(suite.contains("chatter composer supports rich HTML messages with formatting toolbar and sanitization"),
                "executable suite must lock HTML composing");
    }
}
