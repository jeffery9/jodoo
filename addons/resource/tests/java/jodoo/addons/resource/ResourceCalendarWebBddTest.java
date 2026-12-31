package jodoo.addons.resource;

import jodoo.core.http.RegistryPresets;
import jodoo.core.meta.MetaAdmin;
import jodoo.core.meta.RegistryManager;
import jodoo.core.module.AddonPackage;
import jodoo.core.module.ModuleManager;
import jodoo.core.orm.Env;
import jodoo.core.orm.EnvRecordOps;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.ResourceCalendarDefs;
import jodoo.core.store.MemoryStore;
import jodoo.core.store.Store;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from tests/features/resource_calendar_web.feature. */
public class ResourceCalendarWebBddTest {
    private static final class Runtime {
        final RegistryManager manager;
        final Store store;
        final ModuleManager modules;
        final Env env;

        Runtime() throws Exception {
            manager = RegistryPresets.withResModels(List.of());
            store = new MemoryStore();
            new MetaAdmin(manager, store, EnvRecordOps.factory(manager, store));
            modules = new ModuleManager(manager, store);
            AddonPackage.registerAll(modules);
            modules.install("resource");
            env = new Env(manager.current(), store);
        }
    }

    private static Map<String, Object> view(Runtime rt, String xmlid) {
        XmlIds.Ref ref = XmlIds.find(rt.env, "resource." + xmlid);
        notNull(ref, "missing xmlid: " + xmlid);
        List<Map<String, Object>> rows = rt.env.read("ir.ui.view", List.of(ref.resId()), List.of());
        eq(1, rows.size());
        return rows.get(0);
    }

    @Test("Given a runtime with the resource addon installed; Then list, form and search views exist for calendar, attendance, leave and resource models; And a calendar view for leaves uses date_from as its calendar date field; And window actions and a root menu with four entries expose those views")
    public void viewsActionsAndMenus() throws Exception {
        Runtime rt = new Runtime();
        for (String prefix : List.of("view_resource_calendar", "view_resource_attendance",
                "view_resource_leave", "view_resource_resource")) {
            for (String type : List.of("list", "form", "search")) {
                Map<String, Object> row = view(rt, prefix + "_" + type);
                eq(type, row.get("type"));
            }
        }
        Map<String, Object> calendarView = view(rt, "view_resource_leave_calendar");
        eq("calendar", calendarView.get("type"));
        isTrue(String.valueOf(calendarView.get("arch")).contains("date_field=\"date_from\""));

        Map<String, Object> action = rt.env.read("ir.actions.act_window",
                List.of(XmlIds.find(rt.env, "resource.action_resource_leave").resId()), List.of()).get(0);
        isTrue(String.valueOf(action.get("view_mode")).startsWith("calendar,"));

        XmlIds.Ref root = XmlIds.find(rt.env, "resource.menu_resource");
        notNull(root);
        Map<String, Object> rootRow = rt.env.read("ir.ui.menu", List.of(root.resId()), List.of()).get(0);
        eq("Resource Calendar", rootRow.get("name"));
        eq("lucide:calendar", rootRow.get("web_icon"));
        List<Integer> children = rt.env.search("ir.ui.menu",
                List.of(List.of("parent_id", "=", root.resId())));
        eq(4, children.size());
        for (String name : List.of("Calendars", "Working Hours", "Leaves & Holidays", "Resources"))
            isTrue(rt.env.read("ir.ui.menu", children, List.of("name")).stream()
                    .anyMatch(r -> name.equals(r.get("name"))), name);
    }

    @Test("Given a runtime with the resource addon installed; Then the calendar form arch selects the resource_calendar widget; And the addon assets include a QWeb template with a composition slot and token-only styles")
    public void firstClassQWebComponent() throws Exception {
        Runtime rt = new Runtime();
        String arch = String.valueOf(view(rt, "view_resource_calendar_form").get("arch"));
        isTrue(arch.contains("widget=\"resource_calendar\""));
        String js = AddonPackage.text("resource", "static/src/js/resource_calendar.js");
        String xml = AddonPackage.text("resource", "static/src/xml/resource_calendar.xml");
        String css = AddonPackage.text("resource", "static/src/css/resource_calendar.css");
        isTrue(js.contains("extends runtime.Component"));
        isTrue(js.contains("this.add(this.panel, \"calendar\")"));
        isTrue(js.contains("window.jodooComponents.register(\"resource.calendar.panel\""));
        isTrue(xml.contains("t-name=\"resource.CalendarPanel\""));
        isTrue(xml.contains("data-slot=\"calendar\""));
        isTrue(css.contains("var(--surface)") && css.contains("var(--border)"));
        isFalse(css.contains("#FFF") && css.contains("#000"));
        isTrue(AddonPackage.assets("resource").stream()
                .anyMatch(a -> a.path().endsWith("resource_calendar.js")));
        eq(4, ResourceCalendarDefs.defs().size());
    }
}
