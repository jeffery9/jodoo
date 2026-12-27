package jodoo.addons.contacts;

import jodoo.core.bdd.BddSupport;
import jodoo.core.http.RegistryPresets;
import jodoo.core.ir.AclService;
import jodoo.core.ir.MenuService;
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
import jodoo.core.web.WebBackend;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from addons/contacts/tests/features/contacts_directory.feature. */
public class ContactsBddTest {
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

    private static Runtime installContacts() throws Exception {
        RegistryManager manager = RegistryPresets.withResModels(List.of());
        Store memory = new MemoryStore();
        new MetaAdmin(manager, memory, EnvRecordOps.factory(manager, memory));
        ModuleManager modules = new ModuleManager(manager, memory);
        new ModuleMetaAdmin(manager, memory, modules);
        WebBackend.installAuto(modules);
        AddonPackage.registerAll(modules);
        modules.install("contacts");
        Env installed = new Env(manager.current(), memory);
        WebApp app = new WebApp(manager, memory, modules, new AclService());
        return new Runtime(manager, memory, modules, installed, app);
    }

    private static void createFixtures(Env env) throws Exception {
        int currency = BddSupport.resCurrency(env, "USD", "$");
        int company = BddSupport.resCompany(env, "Alpha", currency);
        int group = BddSupport.resGroup(env, "Internal User", null);
        BddSupport.resUser(env, "admin", "Admin", company, List.of(group));
        int country = env.create("res.country",
                Map.of("name", "Wonderland", "code", "WL"));
        int state = env.create("res.country.state", Map.of("name", "West",
                "code", "WS", "country_id", country));
        int tag = env.create("res.partner.category",
                Map.of("name", "VIP <tag>", "color", 3));
        int industry = env.create("res.partner.industry",
                Map.of("name", "Aerospace", "full_name", "Aerospace & Defense"));
        int bank = env.create("res.bank", Map.of("name", "Bank of Wonder",
                "bic", "WNDRWL22", "country", country, "city", "Capital"));
        Map<String, Object> partnerVals = new LinkedHashMap<>();
        partnerVals.put("name", "Alice Partner");
        partnerVals.put("email", "alice@example.com");
        partnerVals.put("phone", "+1-555-0100");
        partnerVals.put("function", "Buyer");
        partnerVals.put("company_type", "company");
        partnerVals.put("type", "invoice");
        partnerVals.put("is_company", true);
        partnerVals.put("city", "Capital");
        partnerVals.put("zip", "12345");
        partnerVals.put("street", "Main 1");
        partnerVals.put("country_id", country);
        partnerVals.put("state_id", state);
        partnerVals.put("company_id", company);
        partnerVals.put("category_id", List.of(tag));
        partnerVals.put("industry_id", industry);
        partnerVals.put("vat", "WL123");
        int partner = env.create("res.partner", partnerVals);
        env.create("res.partner", Map.of(
                "name", "Bob Person", "company_type", "person",
                "type", "contact", "email", "bob@example.com"));
        env.create("res.partner.bank", Map.of(
                "acc_number", "WL00 1234", "partner_id", partner,
                "bank_id", bank, "company_id", company));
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

    private static int intOf(Object value) { return ((Number) value).intValue(); }

    private static String query(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    @Test("Given the contacts addon package is installed with its data files and web; when I load the contacts views, window and client actions, menus and declared addon assets; then the partner kanban view selects the partner board renderer and list, form and search views cover res.partner and its related models, the contacts directory client action and nested contacts menus resolve, declared CSS and JavaScript assets are served while tests and traversal paths return 404, and uninstalling the contacts addon withdraws its views, actions and menus")
    public void viewsMenusAssetsAndDirectory() throws Exception {
        isTrue(AddonPackage.discover().contains("contacts"));
        ModuleManifest manifest = AddonPackage.manifest("contacts");
        eq(manifest.depends, List.of("base", "web"));
        eq(manifest.sequence, 45);
        isTrue(manifest.installable);
        isFalse(manifest.application);
        isFalse(manifest.autoInstall);
        AddonPackage.TestPaths tests = AddonPackage.tests("contacts");
        eq(tests.java(), List.of("tests/java/jodoo/addons/contacts/ContactsBddTest.java"));
        eq(tests.js(), List.of("tests/js/contacts.test.js"));
        eq(tests.features(), List.of("tests/features/contacts_directory.feature"));

        Runtime rt = installContacts();
        Env installed = rt.installed;
        WebApp app = rt.app;

        for (String xmlid : List.of(
                "contacts.view_contacts_partner_list", "contacts.view_contacts_partner_form",
                "contacts.view_contacts_partner_search", "contacts.view_contacts_partner_kanban",
                "contacts.view_contacts_partner_category_list",
                "contacts.view_contacts_partner_category_form",
                "contacts.view_contacts_partner_category_search",
                "contacts.view_contacts_partner_industry_list",
                "contacts.view_contacts_partner_industry_form",
                "contacts.view_contacts_partner_industry_search",
                "contacts.view_contacts_partner_bank_list",
                "contacts.view_contacts_partner_bank_form",
                "contacts.view_contacts_partner_bank_search",
                "contacts.view_contacts_bank_list", "contacts.view_contacts_bank_form",
                "contacts.view_contacts_bank_search",
                "contacts.view_contacts_country_list", "contacts.view_contacts_country_form",
                "contacts.view_contacts_country_search",
                "contacts.view_contacts_country_state_list",
                "contacts.view_contacts_country_state_form",
                "contacts.view_contacts_country_state_search",
                "contacts.view_contacts_country_group_list",
                "contacts.view_contacts_country_group_form",
                "contacts.view_contacts_country_group_search",
                "contacts.view_contacts_company_list", "contacts.view_contacts_company_form",
                "contacts.view_contacts_company_search",
                "contacts.view_contacts_user_list", "contacts.view_contacts_user_form",
                "contacts.view_contacts_user_search"))
            notNull(XmlIds.find(installed, xmlid), "missing contacts view xmlid: " + xmlid);

        Map<String, Object> partnerBody = loadViews(app, "res.partner",
                "list,kanban,form,search");
        @SuppressWarnings("unchecked")
        Map<String, Object> partnerViews =
                (Map<String, Object>) partnerBody.get("views");
        String kanbanArch = String.valueOf(
                ((Map<?, ?>) partnerViews.get("kanban")).get("arch"));
        isTrue(kanbanArch.contains("js_class=\"contacts_partner_board\"")
                        && kanbanArch.contains("default_group_by=\"company_type\""),
                "partner kanban must select the contacts board renderer and group by company type");
        String formArch = String.valueOf(((Map<?, ?>) partnerViews.get("form")).get("arch"));
        for (String field : List.of("name", "company_type", "type", "is_company", "email",
                "phone", "mobile", "category_id", "industry_id", "bank_ids", "company_id",
                "country_id", "state_id", "commercial_partner_id"))
            isTrue(formArch.contains("name=\"" + field + "\""),
                    "partner form must expose field " + field);
        String searchArch = String.valueOf(((Map<?, ?>) partnerViews.get("search")).get("arch"));
        for (String filter : List.of("companies", "persons", "contacts", "invoices",
                "deliveries"))
            isTrue(searchArch.contains("name=\"" + filter + "\""),
                    "partner search must expose filter " + filter);

        Map<String, String> modelViews = new LinkedHashMap<>();
        modelViews.put("res.partner.category", "list,form,search");
        modelViews.put("res.partner.industry", "list,form,search");
        modelViews.put("res.partner.bank", "list,form,search");
        modelViews.put("res.bank", "list,form,search");
        modelViews.put("res.country", "list,form,search");
        modelViews.put("res.country.state", "list,form,search");
        modelViews.put("res.country.group", "list,form,search");
        modelViews.put("res.company", "list,form,search");
        modelViews.put("res.users", "list,form,search");
        for (Map.Entry<String, String> entry : modelViews.entrySet())
            loadViews(app, entry.getKey(), entry.getValue());

        WebApp.Response directoryLoader = app.handle("GET", "/web/action/load",
                "xmlid=contacts.action_contacts_directory");
        eq(directoryLoader.status(), 200);
        Map<String, Object> directory = Json.object(directoryLoader.body());
        eq(directory.get("type"), "ir.actions.client");
        eq(directory.get("tag"), "contacts.directory");
        eq(directory.get("res_model"), "res.partner");
        eq(directory.get("executable"), true);
        int directoryId = intOf(directory.get("id"));

        Map<String, String> windowActions = new LinkedHashMap<>();
        windowActions.put("action_contacts_partner", "res.partner");
        windowActions.put("action_contacts_partner_category", "res.partner.category");
        windowActions.put("action_contacts_partner_industry", "res.partner.industry");
        windowActions.put("action_contacts_partner_bank", "res.partner.bank");
        windowActions.put("action_contacts_bank", "res.bank");
        windowActions.put("action_contacts_country", "res.country");
        windowActions.put("action_contacts_country_state", "res.country.state");
        windowActions.put("action_contacts_country_group", "res.country.group");
        windowActions.put("action_contacts_company", "res.company");
        windowActions.put("action_contacts_user", "res.users");
        Map<String, Integer> actionIds = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : windowActions.entrySet()) {
            WebApp.Response loaded = app.handle("GET", "/web/action/load",
                    "xmlid=contacts." + entry.getKey());
            eq(entry.getKey(), loaded.status(), 200);
            Map<String, Object> descriptor = Json.object(loaded.body());
            eq(descriptor.get("type"), "ir.actions.act_window");
            eq(descriptor.get("res_model"), entry.getValue());
            eq(descriptor.get("executable"), true);
            isTrue(!String.valueOf(descriptor.get("view_mode")).isBlank(), entry.getKey());
            actionIds.put(entry.getKey(), intOf(descriptor.get("id")));
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(installed)
                .get("menus");
        Map<String, Map<?, ?>> byXmlid = new LinkedHashMap<>();
        for (Object node : menus.values())
            byXmlid.put(String.valueOf(((Map<?, ?>) node).get("xmlid")), (Map<?, ?>) node);
        for (String xmlid : List.of(
                "contacts.menu_contacts", "contacts.menu_contacts_directory",
                "contacts.menu_contacts_partners", "contacts.menu_contacts_categories",
                "contacts.menu_contacts_industries", "contacts.menu_contacts_partner_banks",
                "contacts.menu_contacts_banks", "contacts.menu_contacts_countries",
                "contacts.menu_contacts_country_states", "contacts.menu_contacts_country_groups",
                "contacts.menu_contacts_companies", "contacts.menu_contacts_users"))
            isTrue(byXmlid.containsKey(xmlid), "missing contacts menu xmlid: " + xmlid);
        eq(byXmlid.get("contacts.menu_contacts").get("web_icon"), "lucide:users");
        eq(byXmlid.get("contacts.menu_contacts_directory").get("action_model"),
                "ir.actions.client");
        eq(byXmlid.get("contacts.menu_contacts_directory").get("action_id"), directoryId);
        eq(byXmlid.get("contacts.menu_contacts_partners").get("action_model"),
                "ir.actions.act_window");
        eq(byXmlid.get("contacts.menu_contacts_partners").get("action_id"),
                actionIds.get("action_contacts_partner"));
        eq(byXmlid.get("contacts.menu_contacts_companies").get("action_id"),
                actionIds.get("action_contacts_company"));

        WebApp.Response bootstrap = app.handle("GET", "/web/bootstrap", "uid=1");
        eq(bootstrap.status(), 200);
        List<?> assets = (List<?>) Json.object(bootstrap.body()).get("assets");
        for (String path : List.of(
                "/web/addons/contacts/static/src/css/contacts.css",
                "/web/addons/contacts/static/src/js/contacts.js"))
            isTrue(assets.stream().anyMatch((a) ->
                            path.equals(((Map<?, ?>) a).get("path"))),
                    "bootstrap must advertise " + path);
        WebApp.Response js = app.handle("GET",
                "/web/addons/contacts/static/src/js/contacts.js", null);
        eq(js.status(), 200);
        isTrue(js.contentType().startsWith("application/javascript"));
        eq(js.body(), AddonPackage.text("contacts", "static/src/js/contacts.js"));
        isTrue(js.body().contains("contacts_partner_board")
                && js.body().contains("contacts.directory"));
        WebApp.Response css = app.handle("GET",
                "/web/addons/contacts/static/src/css/contacts.css", null);
        eq(css.status(), 200);
        isTrue(css.contentType().startsWith("text/css"));
        isTrue(css.body().contains(".o_contacts_directory")
                && css.body().contains(".o_contacts_partner_card"));
        eq(app.handle("POST", "/web/addons/contacts/static/src/js/contacts.js", null)
                .status(), 405);
        eq(app.handle("GET", "/web/addons/contacts/tests/js/contacts.test.js", null)
                .status(), 404);
        eq(app.handle("GET", "/web/addons/contacts/tests/features/contacts_directory.feature",
                null).status(), 404);
        eq(app.handle("GET", "/web/addons/contacts/static/../manifest.toml", null)
                .status(), 404);

        rt.modules.uninstall("contacts");
        Env after = new Env(rt.manager.current(), rt.memory);
        isNull("contacts views withdrawn on uninstall",
                XmlIds.find(after, "contacts.view_contacts_partner_form"));
        isNull("contacts actions withdrawn on uninstall",
                XmlIds.find(after, "contacts.action_contacts_partner"));
        isNull("contacts menu withdrawn on uninstall",
                XmlIds.find(after, "contacts.menu_contacts"));
        @SuppressWarnings("unchecked")
        Map<String, Object> menusAfter = (Map<String, Object>) MenuService.loadMenus(after)
                .get("menus");
        isFalse(menusAfter.values().stream().anyMatch((node) -> node instanceof Map<?, ?> m
                        && "contacts.menu_contacts".equals(String.valueOf(m.get("xmlid")))),
                "contacts menu no longer resolves after uninstall");
    }

    @Test("Given country, state, company, tag, industry, bank and partner records; when I load the partner directory views and search stored contacts through the web client; then the partner views expose selection labels and real fields for list, form, search and kanban, and stored partner, tag, industry, bank and country search results match the contacts directory")
    public void partnerViewsAndDirectoryData() throws Exception {
        Runtime rt = installContacts();
        createFixtures(rt.installed);
        WebApp app = rt.app;

        Map<String, Object> partnerBody = loadViews(app, "res.partner",
                "list,kanban,form,search");
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = (Map<String, Object>) partnerBody.get("fields");
        @SuppressWarnings("unchecked")
        Map<String, Object> companyType = (Map<String, Object>) fields.get("company_type");
        eq(companyType.get("selection"),
                List.of(List.of("person", "Person"), List.of("company", "Company")));
        @SuppressWarnings("unchecked")
        Map<String, Object> partnerType = (Map<String, Object>) fields.get("type");
        eq(partnerType.get("selection"), List.of(List.of("contact", "Contact"),
                List.of("invoice", "Invoice"), List.of("delivery", "Delivery"),
                List.of("other", "Other")));
        @SuppressWarnings("unchecked")
        Map<String, Object> categoryField = (Map<String, Object>) fields.get("category_id");
        eq(categoryField.get("type"), "many2many");
        eq(categoryField.get("comodel"), "res.partner.category");

        String domain = query("[[\"name\",\"=\",\"Alice Partner\"]]");
        WebApp.Response partners = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner&domain=" + domain
                        + "&fields=name,email,phone,function,company_type,type,is_company,"
                        + "city,zip,street,country_id,state_id,company_id,category_id,"
                        + "industry_id,vat&uid=1");
        eq(partners.status(), 200);
        Map<String, Object> partnerPayload = Json.object(partners.body());
        eq(intOf(partnerPayload.get("total")), 1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> partnerRows =
                (List<Map<String, Object>>) partnerPayload.get("records");
        eq(partnerRows.size(), 1);
        Map<String, Object> alice = partnerRows.get(0);
        eq(alice.get("name"), "Alice Partner");
        eq(alice.get("company_type"), "company");
        eq(alice.get("type"), "invoice");
        eq(alice.get("email"), "alice@example.com");
        eq(alice.get("phone"), "+1-555-0100");
        eq(alice.get("city"), "Capital");
        eq(alice.get("vat"), "WL123");
        eq(alice.get("is_company"), true);

        WebApp.Response grouped = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner&domain=" + query("[[\"name\",\"in\","
                        + "[\"Alice Partner\",\"Bob Person\"]]]")
                        + "&fields=name,company_type,type,email&sort=name asc&uid=1");
        eq(grouped.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> people =
                (List<Map<String, Object>>) Json.object(grouped.body()).get("records");
        eq(people.size(), 2);
        eq(people.get(0).get("name"), "Alice Partner");
        eq(people.get(0).get("company_type"), "company");
        eq(people.get(1).get("name"), "Bob Person");
        eq(people.get(1).get("company_type"), "person");

        WebApp.Response tags = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner.category&fields=name,color,active&uid=1");
        eq(tags.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tagRows =
                (List<Map<String, Object>>) Json.object(tags.body()).get("records");
        isTrue(tagRows.stream().anyMatch((row) ->
                "VIP <tag>".equals(row.get("name")) && intOf(row.get("color")) == 3),
                "stored partner tag must be readable");

        WebApp.Response industries = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner.industry&fields=name,full_name,active&uid=1");
        eq(industries.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> industryRows =
                (List<Map<String, Object>>) Json.object(industries.body()).get("records");
        isTrue(industryRows.stream().anyMatch((row) ->
                "Aerospace".equals(row.get("name"))
                        && "Aerospace & Defense".equals(row.get("full_name"))),
                "stored partner industry must be readable");

        WebApp.Response accounts = app.handle("GET", "/web/dataset/search_read",
                "model=res.partner.bank&fields=acc_number,acc_holder_name,bank_id,bank_name,"
                        + "bank_bic,partner_id,country_code,active&uid=1");
        eq(accounts.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> accountRows =
                (List<Map<String, Object>>) Json.object(accounts.body()).get("records");
        eq(accountRows.size(), 1);
        eq(accountRows.get(0).get("acc_number"), "WL00 1234");
        eq(accountRows.get(0).get("bank_name"), "Bank of Wonder");
        eq(accountRows.get(0).get("bank_bic"), "WNDRWL22");
        eq(accountRows.get(0).get("country_code"), "WL");

        WebApp.Response countries = app.handle("GET", "/web/dataset/search_read",
                "model=res.country&domain=" + query("[[\"code\",\"=\",\"WL\"]]")
                        + "&fields=name,code,phone_code,vat_label&uid=1");
        eq(countries.status(), 200);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> countryRows =
                (List<Map<String, Object>>) Json.object(countries.body()).get("records");
        eq(countryRows.size(), 1);
        eq(countryRows.get(0).get("name"), "Wonderland");
        eq(countryRows.get(0).get("code"), "WL");

        WebApp.Response directoryLoader = app.handle("GET", "/web/action/load",
                "xmlid=contacts.action_contacts_directory");
        eq(directoryLoader.status(), 200);
        eq(Json.object(directoryLoader.body()).get("tag"), "contacts.directory");
    }
}
