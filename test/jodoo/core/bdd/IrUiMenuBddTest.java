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
}
