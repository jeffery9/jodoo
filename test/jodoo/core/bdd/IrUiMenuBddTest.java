package jodoo.core.bdd;

import jodoo.core.ir.IrAdmin;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.MenuService;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.test.Fixtures;
import jodoo.core.test.Test;

import java.util.List;
import java.util.Map;

import static jodoo.core.bdd.BddSupport.*;
import static jodoo.core.test.Assert.*;

/** Gherkin BDD scenarios from features/ir_ui_menu.feature. */
public class IrUiMenuBddTest {
    @Test("Given a parent menu Sales and child Orders; when I read complete_name; then Sales / Orders")
    public void irUiMenuCompleteName() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        int orders = irMenu(e, "Orders", sales, null);
        eq(MenuService.completeName(e, orders), "Sales / Orders");
    }

    @Test("Given active and inactive menus; when I load menus; then app_id, action and xmlid are present")
    public void irUiMenuLoadMenus() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int act = irActWindow(e, "Partners", "res.partner", "list,form", null);
        int sales = irMenu(e, "Sales", null, null);
        XmlIds.register(e, "base.menu_sales", IrDefs.IR_UI_MENU, sales, false);
        int orders = irMenu(e, "Orders", sales, IrDefs.IR_ACTIONS_ACT_WINDOW + "," + act);
        int archived = irMenu(e, "Archived", sales, null);
        e.write(IrDefs.IR_UI_MENU, List.of(archived), Map.of("active", false));
        @SuppressWarnings("unchecked")
        Map<String, Object> menus = (Map<String, Object>) MenuService.loadMenus(e).get("menus");
        @SuppressWarnings("unchecked")
        Map<String, Object> o = (Map<String, Object>) menus.get(String.valueOf(orders));
        eq(o.get("app_id"), String.valueOf(sales));
        eq(o.get("action_id"), act);
        @SuppressWarnings("unchecked")
        Map<String, Object> s = (Map<String, Object>) menus.get(String.valueOf(sales));
        eq(s.get("xmlid"), "base.menu_sales");
        isFalse(menus.containsKey(String.valueOf(archived)));
    }

    @Test("Given a menu hierarchy; when I set a cyclic parent or missing action; then both fail")
    public void irUiMenuCycleAndReference() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        int orders = irMenu(e, "Orders", sales, null);
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndWrite(e,
                IrDefs.IR_UI_MENU, List.of(sales), Map.of("parent_id", orders)))
                .getMessage().contains("cyclic"));
        isTrue(throwsOf(IllegalArgumentException.class, () -> IrAdmin.validateAndCreate(e,
                IrDefs.IR_UI_MENU, Map.of("name", "Broken", "action", "ir.actions.act_window,999")))
                .getMessage().contains("reference"));
    }

    @Test("Given a parent menu with a child; when I unlink the parent; then restrict rejects")
    public void irUiMenuParentRestrict() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int sales = irMenu(e, "Sales", null, null);
        irMenu(e, "Orders", sales, null);
        Throwable err = throwsOf(IllegalArgumentException.class,
                () -> e.unlink(IrDefs.IR_UI_MENU, List.of(sales)));
        isTrue(err.getMessage().contains("restricted") || err.getMessage().contains("children"));
    }

    @Test("Given a res-enabled runtime with a group-restricted menu hierarchy and web_icon_data; when I load menus for different users; then groups filter the tree, web_icon_data is exposed and superuser sees all")
    public void irUiMenuGroupsAndIconData() throws Exception {
        Fixtures.Runtime r = res();
        Env e = r.env();
        int company = resCompany(e, "Acme", resCurrency(e, "USD", "$"));
        int group = resGroup(e, "Sales User", null);
        jodoo.core.res.GroupService.sync(e);
        BddSupport.resUser(e, "admin", "Admin", company, List.of(group));
        int allowed = BddSupport.resUser(e, "alice", "Alice", company, List.of(group));
        int denied = BddSupport.resUser(e, "bob", "Bob", company, List.of());
        int sales = irMenu(e, "Sales", null, null);
        e.write(IrDefs.IR_UI_MENU, List.of(sales),
                Map.of("web_icon_data", java.util.Base64.getEncoder().encodeToString("icon".getBytes())));
        int restricted = irMenu(e, "Restricted", sales, null);
        e.write(IrDefs.IR_UI_MENU, List.of(restricted), Map.of("groups_id", List.of(group)));
        int hiddenChild = irMenu(e, "Deep", restricted, null);
        int publicChild = irMenu(e, "Public", sales, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> allowedMenus = (Map<String, Object>)
                MenuService.loadMenus(e.withUser(allowed)).get("menus");
        isTrue(allowedMenus.containsKey(String.valueOf(restricted))
                && allowedMenus.containsKey(String.valueOf(hiddenChild))
                && allowedMenus.containsKey(String.valueOf(publicChild)));
        @SuppressWarnings("unchecked")
        Map<String, Object> salesNode = (Map<String, Object>) allowedMenus.get(String.valueOf(sales));
        eq(salesNode.get("web_icon_data"),
                java.util.Base64.getEncoder().encodeToString("icon".getBytes()));
        @SuppressWarnings("unchecked")
        Map<String, Object> deniedMenus = (Map<String, Object>)
                MenuService.loadMenus(e.withUser(denied)).get("menus");
        isFalse(deniedMenus.containsKey(String.valueOf(restricted)));
        isFalse(deniedMenus.containsKey(String.valueOf(hiddenChild)));
        isTrue(deniedMenus.containsKey(String.valueOf(publicChild)));
        @SuppressWarnings("unchecked")
        Map<String, Object> suMenus = (Map<String, Object>)
                MenuService.loadMenus(e.withUser(Env.SUPERUSER_ID)).get("menus");
        isTrue(suMenus.containsKey(String.valueOf(restricted))
                && suMenus.containsKey(String.valueOf(hiddenChild)));
    }

    @Test("Given a menu hierarchy with an app without action, child action, icon data and a blacklisted menu; when I load web menus; then the root and menu nodes carry the Odoo web_menus payload with lifted app action, default icon, data URI, actionPath, int children and excluded hidden, orphan and blacklisted nodes")
    @SuppressWarnings("unchecked")
    public void irUiMenuWebMenusPayload() throws Exception {
        Fixtures.Runtime r = ir();
        Env e = irEnv(r);
        int act = irActWindow(e, "Partners", "res.partner", "list,form", null);
        e.write(IrDefs.IR_ACTIONS_ACT_WINDOW, List.of(act), Map.of("path", "partner_action"));
        int client = IrAdmin.validateAndCreate(e, IrDefs.IR_ACTIONS_CLIENT,
                Map.of("name", "Board", "tag", "project.board"));
        String icon = java.util.Base64.getEncoder().encodeToString("icon".getBytes());
        int sales = irMenu(e, "Sales", null, null);
        XmlIds.register(e, "base.menu_sales", IrDefs.IR_UI_MENU, sales, false);
        e.write(IrDefs.IR_UI_MENU, List.of(sales), Map.of("web_icon_data", icon));
        int orders = irMenu(e, "Orders", sales, IrDefs.IR_ACTIONS_ACT_WINDOW + "," + act);
        e.write(IrDefs.IR_UI_MENU, List.of(orders), Map.of("web_icon", "fa fa-users"));
        int reports = irMenu(e, "Reports", null, IrDefs.IR_ACTIONS_CLIENT + "," + client);
        int hidden = irMenu(e, "Hidden", sales, null);
        e.write(IrDefs.IR_UI_MENU, List.of(hidden), Map.of("active", false));
        int archivedParent = irMenu(e, "Archived Parent", null, null);
        int orphan = irMenu(e, "Orphan", archivedParent, null);
        e.write(IrDefs.IR_UI_MENU, List.of(archivedParent), Map.of("active", false));
        int blocked = irMenu(e, "Blocked", sales, null);
        XmlIds.register(e, "base.menu_blocked", IrDefs.IR_UI_MENU, blocked, false);
        int blockedByNumber = irMenu(e, "Blocked Number", sales, null);
        e.create(IrDefs.IR_CONFIG_PARAMETER, Map.of("key", "web.menu_blacklist",
                "value", "base.menu_blocked," + blockedByNumber));

        Map<String, Object> menus = MenuService.loadWebMenus(e, false);
        Map<String, Object> root = (Map<String, Object>) menus.get("root");
        eq(root.get("id"), "root");
        eq(root.get("name"), "root");
        eq(root.get("appID"), false);
        eq(root.get("xmlid"), "");
        eq(root.get("actionID"), false);
        eq(root.get("actionModel"), false);
        eq(root.get("actionPath"), false);
        eq(root.get("webIcon"), "");
        eq(root.get("webIconData"), "");
        eq(root.get("webIconDataMimetype"), "");
        eq(root.get("backgroundImage"), "");
        List<Object> rootChildren = (List<Object>) root.get("children");
        eq(rootChildren.size(), 2);
        isTrue(rootChildren.contains(sales) && rootChildren.contains(reports),
                "root children must be integer menu ids: " + rootChildren);

        Map<String, Object> salesNode = (Map<String, Object>) menus.get(String.valueOf(sales));
        eq(salesNode.get("id"), sales);
        eq(salesNode.get("name"), "Sales");
        eq(salesNode.get("appID"), sales);
        eq(salesNode.get("xmlid"), "base.menu_sales");
        eq(salesNode.get("actionID"), act);
        eq(salesNode.get("actionModel"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(salesNode.get("actionPath"), "partner_action");
        eq(salesNode.get("webIcon"), "");
        eq(salesNode.get("webIconData"), "data:image/png;base64," + icon);
        eq(salesNode.get("webIconDataMimetype"), "image/png");
        List<Object> salesChildren = (List<Object>) salesNode.get("children");
        eq("hidden, orphan and blacklisted menus must be excluded", salesChildren.size(), 1);
        eq(salesChildren.get(0), orders);

        Map<String, Object> ordersNode = (Map<String, Object>) menus.get(String.valueOf(orders));
        eq(ordersNode.get("appID"), sales);
        eq(ordersNode.get("actionID"), act);
        eq(ordersNode.get("actionModel"), IrDefs.IR_ACTIONS_ACT_WINDOW);
        eq(ordersNode.get("actionPath"), "partner_action");
        eq(ordersNode.get("webIcon"), "fa fa-users");
        eq(ordersNode.get("webIconData"), MenuService.DEFAULT_ICON_PATH);
        eq(ordersNode.get("webIconDataMimetype"), "image/png");

        Map<String, Object> reportsNode = (Map<String, Object>) menus.get(String.valueOf(reports));
        eq(reportsNode.get("appID"), reports);
        eq(reportsNode.get("actionID"), client);
        eq(reportsNode.get("actionModel"), IrDefs.IR_ACTIONS_CLIENT);
        eq(reportsNode.get("actionPath"), false);
        eq(reportsNode.get("webIconData"), MenuService.DEFAULT_ICON_PATH);

        isFalse(menus.containsKey(String.valueOf(hidden)));
        isFalse(menus.containsKey(String.valueOf(archivedParent)));
        isFalse(menus.containsKey(String.valueOf(orphan)));
        isFalse(menus.containsKey(String.valueOf(blocked)));
        isFalse(menus.containsKey(String.valueOf(blockedByNumber)));
        isTrue(!MenuService.loadWebMenus(e, true).isEmpty());
    }

    @Test("Given group-restricted menus and implied groups; when I load web menus for a user whose group implies the required group; then implied groups expose the menu and unrelated users hide it")
    @SuppressWarnings("unchecked")
    public void irUiMenuWebMenusImpliedGroups() throws Exception {
        Fixtures.Runtime r = res();
        Env e = r.env();
        int company = resCompany(e, "Acme", resCurrency(e, "USD", "$"));
        int salesGroup = resGroup(e, "Sales User", null);
        int managerGroup = resGroup(e, "Sales Manager", List.of(salesGroup));
        jodoo.core.res.GroupService.sync(e);
        BddSupport.resUser(e, "admin", "Admin", company, List.of(managerGroup));
        int alice = BddSupport.resUser(e, "alice", "Alice", company, List.of(managerGroup));
        int bob = BddSupport.resUser(e, "bob", "Bob", company, List.of());
        int app = irMenu(e, "Sales", null, null);
        int restricted = irMenu(e, "Restricted", app, null);
        e.write(IrDefs.IR_UI_MENU, List.of(restricted), Map.of("groups_id", List.of(salesGroup)));
        int action = irActWindow(e, "Orders", "res.partner", "list,form", null);
        int orders = irMenu(e, "Orders", restricted, IrDefs.IR_ACTIONS_ACT_WINDOW + "," + action);
        Map<String, Object> aliceMenus = MenuService.loadWebMenus(e.withUser(alice), false);
        isTrue(aliceMenus.containsKey(String.valueOf(restricted))
                && aliceMenus.containsKey(String.valueOf(orders)),
                "implied groups must expose the restricted menu chain");
        Map<String, Object> bobMenus = MenuService.loadWebMenus(e.withUser(bob), false);
        isFalse(bobMenus.containsKey(String.valueOf(restricted)));
        isFalse(bobMenus.containsKey(String.valueOf(orders)));
        isTrue(bobMenus.containsKey(String.valueOf(app)));
        isTrue(((Map<String, Object>) bobMenus.get(String.valueOf(app))).get("actionID").equals(false),
                "an app without visible actionable children has no lifted action");
    }
}
