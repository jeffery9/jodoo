package jodoo.core.ir;

import jodoo.core.expr.Values;
import jodoo.core.orm.Env;
import jodoo.core.orm.XmlIds;
import jodoo.core.res.GroupService;
import jodoo.core.res.ResDefs;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Odoo ir.ui.menu semantics: recursive complete_name, parent integrity and
 * webclient menu tree loading with action references and external identifiers.
 */
public final class MenuService {
    private MenuService() {}

    /** Computed ancestor path of a menu item (shared by the field compute). */
    public static String completeName(Env env, int menuId) {
        Object v = env.read(IrDefs.IR_UI_MENU, menuId, "complete_name");
        return v == null ? null : String.valueOf(v);
    }

    /** Resolves the Odoo Reference field {@code action} into [action_model, action_id]. */
    public static String[] action(Env env, int menuId) {
        Object v = env.read(IrDefs.IR_UI_MENU, menuId, "action");
        return v == null ? null : Values.parseReference(v);
    }

    /** Rejects parent cycles on menu create/write. */
    public static void checkParent(Env env, Integer parentId, Integer selfId) {
        if (parentId == null) return;
        Set<Integer> seen = new HashSet<>();
        if (selfId != null) seen.add(selfId);
        int cur = parentId;
        while (true) {
            if (!seen.add(cur)) throw new IllegalArgumentException("cyclic menu parent at #" + cur);
            Map<String, Object> row = env.store.get(IrDefs.IR_UI_MENU, cur);
            if (row == null) return; // Env.create will report the missing link
            if (row.get("parent_id") == null) return;
            cur = num(row.get("parent_id"));
        }
    }

    /** Builds Odoo's load_menus tree: root, children, app_id, action, xmlid and icon data. */
    public static Map<String, Object> loadMenus(Env env) {
        boolean groupFilter = env.reg.model(IrDefs.IR_UI_MENU).fields.containsKey("groups_id")
                && env.reg.model(ResDefs.RES_USERS) != null;
        Set<Integer> userGroups = groupFilter && env.uid != Env.SUPERUSER_ID
                ? visibleGroups(env) : Set.of();
        List<Map<String, Object>> active = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_MENU, List.of(), List.of())) {
            if (!Values.bool(row.get("active"))) continue;
            if (groupFilter && env.uid != Env.SUPERUSER_ID && !menuVisible(row, userGroups)) continue;
            active.add(row);
        }
        active.sort(Comparator.comparingInt((Map<String, Object> r) -> num(r.get("sequence")))
                .thenComparingInt(r -> num(r.get("id"))));

        Map<Integer, List<Integer>> children = new LinkedHashMap<>();
        Map<Integer, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> row : active) {
            int id = num(row.get("id"));
            byId.put(id, row);
            Object p = row.get("parent_id");
            int parent = p == null ? 0 : num(p);
            children.computeIfAbsent(parent, k -> new ArrayList<>()).add(id);
        }
        Map<Integer, Integer> appIds = new LinkedHashMap<>();
        for (int rootId : children.getOrDefault(0, List.of())) assignApp(appIds, children, rootId, rootId);

        boolean hasXmlIds = env.reg.model(XmlIds.MODEL) != null;
        Map<String, Object> menus = new LinkedHashMap<>();
        Map<String, Object> root = node("root", "root", 0, 0, null, null, null, null, null,
                children.getOrDefault(0, List.of()).stream().map(String::valueOf).toList());
        menus.put("root", root);
        for (Map.Entry<Integer, Map<String, Object>> e : byId.entrySet()) {
            int id = e.getKey();
            if (!appIds.containsKey(id)) continue; // orphaned by an inactive ancestor
            Map<String, Object> row = e.getValue();
            String[] ref = row.get("action") == null ? null : Values.parseReference(row.get("action"));
            String xmlid = hasXmlIds ? XmlIds.externalId(env, IrDefs.IR_UI_MENU, id) : null;
            List<String> kids = children.getOrDefault(id, List.of()).stream()
                    .map(String::valueOf).toList();
            menus.put(String.valueOf(id), node(String.valueOf(id), str(row.get("name")),
                    row.get("parent_id") == null ? 0 : num(row.get("parent_id")),
                    appIds.getOrDefault(id, 0), ref == null ? null : ref[0],
                    ref == null ? null : Integer.parseInt(ref[1]), xmlid,
                    str(row.get("web_icon")), str(row.get("web_icon_data")), kids));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", "root");
        out.put("menus", menus);
        return out;
    }

    private static Set<Integer> visibleGroups(Env env) {
        Set<Integer> out = new HashSet<>();
        for (int gid : Values.idsOf(env.read(ResDefs.RES_USERS, env.uid, "group_ids"))) {
            out.add(gid);
            out.addAll(GroupService.allImplied(env, gid));
        }
        return out;
    }

    private static boolean menuVisible(Map<String, Object> row, Set<Integer> userGroups) {
        List<Integer> required = Values.idsOf(row.get("groups_id"));
        if (required.isEmpty()) return true;
        for (int gid : required) if (userGroups.contains(gid)) return true;
        return false;
    }

    private static void assignApp(Map<Integer, Integer> appIds, Map<Integer, List<Integer>> children,
                                  int appId, int menuId) {
        appIds.put(menuId, appId);
        for (int child : children.getOrDefault(menuId, List.of())) assignApp(appIds, children, appId, child);
    }

    private static Map<String, Object> node(String id, String name, int parentId, int appId,
                                            String actionModel, Integer actionId, String xmlid,
                                            String webIcon, String webIconData,
                                            List<String> children) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", name);
        out.put("parent_id", parentId == 0 ? null : parentId);
        out.put("app_id", appId == 0 ? null : String.valueOf(appId));
        out.put("action_model", actionModel);
        out.put("action_id", actionId);
        out.put("xmlid", xmlid);
        out.put("web_icon", webIcon);
        out.put("web_icon_data", webIconData);
        out.put("children", children);
        return out;
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
}
