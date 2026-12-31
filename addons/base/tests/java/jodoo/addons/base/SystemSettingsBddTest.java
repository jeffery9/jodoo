package jodoo.addons.base;

import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.module.ModuleManifest;
import jodoo.core.module.ModuleMetaAdmin;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.store.Json;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;
import jodoo.core.web.WebApp;
import jodoo.core.worker.WorkerDefs;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/base/tests/features/system_settings.feature. */
public class SystemSettingsBddTest {
    private static final Pattern FIELD_REF = Pattern.compile("<field\\s+name=\"([a-z0-9_]+)\"");

    private static final class Runtime {
        final RegistryManager manager;
        final Store memory;
        final ModuleManager modules;
        final Env installed;
        final WebApp app;

        Runtime(RegistryManager manager, Store memory, ModuleManager modules,
                Env installed, WebApp app) {
            this.manager = manager;
            this.memory = memory;
            this.modules = modules;
            this.installed = installed;
            this.app = app;
        }
    }

    private static Runtime installBase() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(WorkerDefs.defs());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        AddonPackage.installAuto(modules);
        Env installed = new Env(manager.current(), memory);
        WebApp app = new WebApp(manager, memory, modules, new AclService());
        return new Runtime(manager, memory, modules, installed, app);
    }

    private static Map<String, String> modelViews() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("res.config.settings", "form");
        out.put("ir.config_parameter", "list,form,search");
        out.put("ir.sequence", "list,form,search");
        out.put("ir.sequence.date_range", "list,form");
        out.put("ir.cron", "list,form,search");
        out.put("ir.attachment", "list,form,search");
        out.put("ir.asset", "list,form,search");
        out.put("report.paperformat", "list,form,search");
        out.put("ir.mail_server", "list,form,search");
        out.put("fetchmail.server", "list,form,search");
        out.put("ir.neutralization.log", "list,form");
        out.put("ir.module.module", "list,form,search");
        out.put("ir.module.category", "list,form,search");
        out.put("ir.module.module.dependency", "list,form");
        out.put("ir.module.module.exclusion", "list,form");
        out.put("ir.ui.view", "list,form,search");
        out.put("ir.ui.menu", "list,form,search");
        out.put("ir.actions.actions", "list,form,search");
        out.put("ir.actions.act_window", "list,form,search");
        out.put("ir.actions.act_window.view", "list,form");
        out.put("ir.actions.act_window_close", "list,form,search");
        out.put("ir.actions.act_url", "list,form,search");
        out.put("ir.actions.client", "list,form,search");
        out.put("ir.actions.server", "list,form,search");
        out.put("ir.actions.report", "list,form,search");
        out.put("ir.actions.todo", "list,form");
        return out;
    }

    private static String viewPrefix(String model) {
        return switch (model) {
            case "res.config.settings" -> "res_config_settings_view";
            case "report.paperformat" -> "view_report_paperformat";
            case "fetchmail.server" -> "view_fetchmail_server";
            case "ir.module.module.dependency" -> "view_ir_module_dependency";
            case "ir.module.module.exclusion" -> "view_ir_module_exclusion";
            default -> "view_" + model.replace('.', '_');
        };
    }

    private static String actionPrefix(String model) {
        return model.equals("res.config.settings")
                ? "action_res_config_settings"
                : viewPrefix(model).replaceFirst("^view_", "action_");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> loadViews(WebApp app, String model, String views) {
        WebApp.Response r = app.handle("GET", "/web/dataset/load_views",
                "model=" + model + "&views=" + views + "&uid=1");
        eq(model + " load_views status", r.status(), 200);
        Map<String, Object> body = Json.object(r.body());
        Map<String, Object> descriptors = (Map<String, Object>) body.get("views");
        Map<String, Object> fields = (Map<String, Object>) body.get("fields");
        for (String type : views.split(",")) {
            Map<String, Object> descriptor = (Map<String, Object>) descriptors.get(type);
            notNull(descriptor, model + " missing primary view " + type);
            String arch = String.valueOf(descriptor.get("arch"));
            isFalse(arch.isBlank(), model + " blank arch for " + type);
            Matcher refs = FIELD_REF.matcher(arch);
            while (refs.find()) {
                String field = refs.group(1);
                isTrue(fields != null && fields.containsKey(field),
                        model + " " + type + " references unknown field " + field);
            }
        }
        return body;
    }

    private static boolean selectionHas(Object field, String value) {
        if (!(field instanceof Map<?, ?> map)) return false;
        if (!(map.get("selection") instanceof List<?> pairs)) return false;
        for (Object pair : pairs)
            if (pair instanceof List<?> p && !p.isEmpty()
                    && value.equals(String.valueOf(p.get(0)))) return true;
        return false;
    }

    private static String query(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> searchRead(WebApp app, String model,
                                                        String domain, String fields) {
        WebApp.Response r = app.handle("GET", "/web/dataset/search_read",
                "model=" + model + "&domain=" + query(domain)
                        + "&fields=" + query(fields) + "&uid=1");
        eq(model + " search_read status", r.status(), 200);
        Map<String, Object> body = Json.object(r.body());
        eq(model + " search_read total", ((Number) body.get("total")).intValue(), 1);
        return (List<Map<String, Object>>) body.get("records");
    }

    private static int intOf(Object value) { return ((Number) value).intValue(); }

    @Test("Given the base addon package is installed with its data files and web; when I load the settings views, window actions and nested menus and uninstall the base addon; then primary list, form and search views for res.config.settings and the ir.* models resolve with real fields, the Settings root menu is a top-level application with General Settings and ir action menu groups, and uninstalling the base addon withdraws the settings views, actions and menus")
    public void settingsAppViewsActionsMenusAndUninstall() throws Exception {
        isTrue(AddonPackage.discover().contains("base"));
        ModuleManifest manifest = AddonPackage.manifest("base");
        isTrue(manifest.installable);
        isTrue(manifest.autoInstall);
        isFalse(manifest.application);
        isFalse(manifest.data.isEmpty());
        AddonPackage.TestPaths tests = AddonPackage.tests("base");
        eq(tests.java(), List.of("tests/java/jodoo/addons/base/SystemSettingsBddTest.java"));
        eq(tests.features(), List.of("tests/features/system_settings.feature"));

        Runtime rt = installBase();
        Env installed = rt.installed;
        WebApp app = rt.app;
        isTrue(rt.modules.installed().contains("base"));

        Map<String, String> modelViews = modelViews();
        for (Map.Entry<String, String> entry : modelViews.entrySet()) {
            String model = entry.getKey();
            for (String type : entry.getValue().split(","))
                notNull(XmlIds.find(installed, "base." + viewPrefix(model) + "_" + type),
                        "missing base view xmlid for " + model + " " + type);
            loadViews(app, model, entry.getValue());
        }

        Map<String, Integer> actionIds = new LinkedHashMap<>();
        for (String model : modelViews.keySet()) {
            String xmlid = "base." + actionPrefix(model);
            notNull(XmlIds.find(installed, xmlid), "missing base action xmlid: " + xmlid);
            WebApp.Response loaded = app.handle("GET", "/web/action/load", "xmlid=" + xmlid);
            eq(xmlid + " action load status", loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), model);
            notNull(descriptor.get("type"));
            actionIds.put(xmlid, intOf(descriptor.get("id")));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(installed)
                .get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String menu : List.of(
                "base.menu_system_settings", "base.menu_res_config_settings",
                "base.menu_ir_config_parameter", "base.menu_ir_sequence",
                "base.menu_ir_sequence_date_range", "base.menu_ir_cron",
                "base.menu_ir_attachment", "base.menu_ir_asset",
                "base.menu_report_paperformat", "base.menu_ir_mail_server",
                "base.menu_fetchmail_server", "base.menu_ir_neutralization_log",
                "base.menu_settings_applications", "base.menu_ir_module_module",
                "base.menu_ir_module_category", "base.menu_ir_module_dependency",
                "base.menu_ir_module_exclusion", "base.menu_settings_technical",
                "base.menu_ir_ui_view", "base.menu_ir_ui_menu",
                "base.menu_ir_actions_act_window", "base.menu_ir_actions_act_window_view",
                "base.menu_ir_actions_act_window_close", "base.menu_ir_actions_act_url",
                "base.menu_ir_actions_client", "base.menu_ir_actions_server",
                "base.menu_ir_actions_report", "base.menu_ir_actions_actions",
                "base.menu_ir_actions_todo"))
            isTrue(byXmlid.containsKey(menu), "missing base menu xmlid: " + menu);
        Map<?, ?> settingsRoot = byXmlid.get("base.menu_system_settings");
        eq(settingsRoot.get("name"), "Settings");
        eq(settingsRoot.get("web_icon"), "lucide:settings");
        isNull(settingsRoot.get("parent_id"));

        List<String> rootChildren = new ArrayList<>();
        for (Object id : (List<?>) settingsRoot.get("children"))
            rootChildren.add(String.valueOf(((Map<?, ?>) menus.get(String.valueOf(id))).get("name")));
        eq(rootChildren, List.of("General Settings", "System Parameters", "Sequences",
                "Sequence Date Ranges", "Scheduled Actions", "Attachments", "Assets",
                "Paper Formats", "Mail Servers", "Incoming Mail Servers",
                "Neutralization Logs", "Applications", "Technical"));
        List<String> appChildren = new ArrayList<>();
        for (Object id : (List<?>) byXmlid.get("base.menu_settings_applications")
                .get("children"))
            appChildren.add(String.valueOf(((Map<?, ?>) menus.get(String.valueOf(id))).get("name")));
        eq(appChildren, List.of("Modules", "Module Categories", "Module Dependencies",
                "Module Exclusions"));
        List<String> technicalChildren = new ArrayList<>();
        for (Object id : (List<?>) byXmlid.get("base.menu_settings_technical")
                .get("children"))
            technicalChildren.add(String.valueOf(((Map<?, ?>) menus.get(String.valueOf(id))).get("name")));
        eq(technicalChildren, List.of("Views", "Menus", "Window Actions",
                "Window Action Views", "Window Close Actions", "URL Actions",
                "Client Actions", "Server Actions", "Report Actions", "Actions",
                "To-Do Actions"));
        Map<?, ?> viewsMenu = byXmlid.get("base.menu_ir_ui_view");
        eq(viewsMenu.get("action_model"), "ir.actions.act_window");
        eq(viewsMenu.get("action_id"), actionIds.get("base.action_ir_ui_view"));
        eq(byXmlid.get("base.menu_ir_config_parameter").get("action_id"),
                actionIds.get("base.action_ir_config_parameter"));
        eq(byXmlid.get("base.menu_ir_actions_server").get("action_id"),
                actionIds.get("base.action_ir_actions_server"));

        WebApp.Response appsResponse = app.handle("GET", "/web/apps", null);
        eq(appsResponse.status(), 200);
        List<?> apps = (List<?>) Json.object(appsResponse.body()).get("apps");
        Map<?, ?> settingsApp = null;
        for (Object candidate : apps) {
            Map<?, ?> entry = (Map<?, ?>) candidate;
            if ("base.menu_system_settings".equals(String.valueOf(entry.get("xmlid")))) {
                settingsApp = entry;
                break;
            }
        }
        notNull(settingsApp, "Settings root menu must be exposed as an app");
        eq(settingsApp.get("name"), "Settings");
        eq(settingsApp.get("webIcon"), "lucide:settings");
        eq(String.valueOf(settingsApp.get("id")), String.valueOf(settingsRoot.get("id")));
        eq(String.valueOf(settingsApp.get("menuId")), String.valueOf(settingsRoot.get("id")));
        isTrue(apps.stream().anyMatch(a -> "Meta Models".equals(
                        String.valueOf(((Map<?, ?>) a).get("name")))),
                "Meta Models root app remains listed beside Settings");

        throwsOf(IllegalStateException.class, () -> rt.modules.uninstall("base"));
        rt.modules.uninstall("resource");
        rt.modules.uninstall("base");
        Env after = new Env(rt.manager.current(), rt.memory);
        isNull("base settings view withdrawn on uninstall",
                XmlIds.find(after, "base.view_ir_ui_view_list"));
        isNull("base settings form withdrawn on uninstall",
                XmlIds.find(after, "base.res_config_settings_view_form"));
        isNull("base settings action withdrawn on uninstall",
                XmlIds.find(after, "base.action_ir_ui_view"));
        isNull("base settings menu withdrawn on uninstall",
                XmlIds.find(after, "base.menu_system_settings"));
        @SuppressWarnings("unchecked")
        Map<String, Object> menusAfter = (Map<String, Object>) MenuService.loadMenus(after)
                .get("menus");
        isFalse(menusAfter.values().stream().anyMatch((node) -> node instanceof Map<?, ?> m
                        && "base.menu_system_settings".equals(
                                String.valueOf(m.get("xmlid")))),
                "Settings menu no longer resolves after uninstall");
        WebApp.Response appsAfter = app.handle("GET", "/web/apps", null);
        eq(appsAfter.status(), 200);
        List<?> appsLeft = (List<?>) Json.object(appsAfter.body()).get("apps");
        isTrue(appsLeft.stream().noneMatch(a -> "Settings".equals(
                        String.valueOf(((Map<?, ?>) a).get("name")))),
                "Settings app no longer listed after base uninstall");
    }

    @Test("Given system parameter, sequence, mail server, asset and module category records; when I load the settings views metadata and search stored ir records through the web client; then the settings views expose selections, comodels and field metadata for the ir models, and stored parameter, sequence, mail server, asset and category search results match the settings views")
    public void settingsViewsExposeMetadataAndQueryRecords() throws Exception {
        Runtime rt = installBase();
        Env installed = rt.installed;
        WebApp app = rt.app;

        int param = installed.create(IrDefs.IR_CONFIG_PARAMETER, Map.of(
                "key", "settings.test.key", "value", "hello world"));
        int sequence = installed.create("ir.sequence", Map.of(
                "name", "Settings Test Sequence", "code", "settings.test.seq",
                "prefix", "ST/", "padding", 4));
        int mailServer = installed.create(IrDefs.IR_MAIL_SERVER, Map.of(
                "name", "Settings Test SMTP", "smtp_host", "smtp.example.test",
                "smtp_port", 587, "email_from", "noreply@example.test"));
        int asset = installed.create(IrDefs.IR_ASSET, Map.of(
                "name", "Settings Test Asset", "bundle", "web.assets_backend",
                "path", "static/src/css/settings_test.css"));
        int category = installed.create("ir.module.category", Map.of(
                "name", "Settings Test Category", "sequence", 15));
        isTrue(param > 0 && sequence > 0 && mailServer > 0 && asset > 0 && category > 0,
                "created settings records must have ids");

        @SuppressWarnings("unchecked")
        Map<String, Object> cronFields = (Map<String, Object>) loadViews(app,
                "ir.cron", "list,form,search").get("fields");
        isTrue(selectionHas(cronFields.get("interval_type"), "minutes"),
                "ir.cron interval_type exposes its selection");
        isTrue(selectionHas(cronFields.get("state"), "code"),
                "ir.cron state exposes its selection");

        @SuppressWarnings("unchecked")
        Map<String, Object> rangeFields = (Map<String, Object>) loadViews(app,
                "ir.sequence.date_range", "list,form").get("fields");
        eq(((Map<?, ?>) rangeFields.get("sequence_id")).get("comodel"), "ir.sequence");

        @SuppressWarnings("unchecked")
        Map<String, Object> windowViewFields = (Map<String, Object>) loadViews(app,
                "ir.actions.act_window.view", "list,form").get("fields");
        eq(((Map<?, ?>) windowViewFields.get("act_window_id")).get("comodel"),
                "ir.actions.act_window");
        eq(((Map<?, ?>) windowViewFields.get("view_id")).get("comodel"), "ir.ui.view");
        isTrue(selectionHas(windowViewFields.get("view_mode"), "form"),
                "ir.actions.act_window.view view_mode exposes its selection");

        @SuppressWarnings("unchecked")
        Map<String, Object> reportFields = (Map<String, Object>) loadViews(app,
                "ir.actions.report", "list,form,search").get("fields");
        eq(((Map<?, ?>) reportFields.get("paperformat_id")).get("comodel"),
                "report.paperformat");
        isTrue(selectionHas(reportFields.get("report_type"), "qweb-pdf"),
                "ir.actions.report report_type exposes its selection");

        @SuppressWarnings("unchecked")
        Map<String, Object> attachmentFields = (Map<String, Object>) loadViews(app,
                "ir.attachment", "list,form,search").get("fields");
        isTrue(selectionHas(attachmentFields.get("type"), "binary"),
                "ir.attachment type exposes its selection");
        notNull(attachmentFields.get("res_model"));

        @SuppressWarnings("unchecked")
        Map<String, Object> moduleFields = (Map<String, Object>) loadViews(app,
                "ir.module.module", "list,form,search").get("fields");
        eq(((Map<?, ?>) moduleFields.get("category_id")).get("comodel"),
                "ir.module.category");
        isTrue(selectionHas(moduleFields.get("state"), "installed"),
                "ir.module.module state exposes its selection");

        @SuppressWarnings("unchecked")
        Map<String, Object> settingsFields = (Map<String, Object>) loadViews(app,
                "res.config.settings", "form").get("fields");
        eq(((Map<?, ?>) settingsFields.get("company_id")).get("comodel"), "res.company");
        eq(((Map<?, ?>) settingsFields.get("currency_id")).get("comodel"), "res.currency");

        int moduleListViewId = XmlIds.find(installed, "base.view_ir_module_module_list").resId();
        String moduleListArch = String.valueOf(ViewService.getView(installed,
                "ir.module.module", "list", moduleListViewId).get("arch"));
        isTrue(moduleListArch.contains("shortdesc") && moduleListArch.contains("auto_install"),
                "base module list view exposes module catalog fields: " + moduleListArch);
        int settingsFormId = XmlIds.find(installed,
                "base.res_config_settings_view_form").resId();
        String settingsFormArch = String.valueOf(ViewService.getView(installed,
                "res.config.settings", "form", settingsFormId).get("arch"));
        for (String field : List.of("company_id", "currency_id", "lang", "tz"))
            isTrue(settingsFormArch.contains("name=\"" + field + "\""),
                    "settings form must expose field " + field);
        for (String group : List.of("Company", "Localization"))
            isTrue(settingsFormArch.contains("string=\"" + group + "\""),
                    "settings form must expose " + group + " group");

        List<Map<String, Object>> params = searchRead(app, "ir.config_parameter",
                "[[\"key\",\"=\",\"settings.test.key\"]]", "key,value");
        eq(params.get(0).get("key"), "settings.test.key");
        eq(params.get(0).get("value"), "hello world");

        List<Map<String, Object>> sequences = searchRead(app, "ir.sequence",
                "[[\"code\",\"=\",\"settings.test.seq\"]]",
                "name,code,prefix,padding,implementation,active");
        eq(sequences.get(0).get("name"), "Settings Test Sequence");
        eq(sequences.get(0).get("prefix"), "ST/");
        eq(intOf(sequences.get(0).get("padding")), 4);
        eq(sequences.get(0).get("implementation"), "standard");
        eq(sequences.get(0).get("active"), true);

        List<Map<String, Object>> servers = searchRead(app, "ir.mail_server",
                "[[\"name\",\"=\",\"Settings Test SMTP\"]]",
                "name,smtp_host,smtp_port,email_from,active");
        eq(servers.get(0).get("smtp_host"), "smtp.example.test");
        eq(intOf(servers.get(0).get("smtp_port")), 587);
        eq(servers.get(0).get("email_from"), "noreply@example.test");
        eq(servers.get(0).get("active"), true);

        List<Map<String, Object>> assets = searchRead(app, "ir.asset",
                "[[\"name\",\"=\",\"Settings Test Asset\"]]",
                "name,bundle,directive,path,active");
        eq(assets.get(0).get("bundle"), "web.assets_backend");
        eq(assets.get(0).get("directive"), "append");
        eq(assets.get(0).get("path"), "static/src/css/settings_test.css");
        eq(assets.get(0).get("active"), true);

        List<Map<String, Object>> categories = searchRead(app, "ir.module.category",
                "[[\"name\",\"=\",\"Settings Test Category\"]]",
                "name,sequence,visible");
        eq(intOf(categories.get(0).get("sequence")), 15);
        eq(categories.get(0).get("visible"), true);
    }
}
