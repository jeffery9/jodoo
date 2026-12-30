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
    /** Odoo default application icon served when a menu carries no icon data. */
    public static final String DEFAULT_ICON_PATH = "/web/static/img/default_icon_app.png";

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

    /** Active, group-filtered menu rows plus their sorted child index. */
    private static Tree tree(Env env) {
        boolean groupFilter = env.reg.model(IrDefs.IR_UI_MENU).fields.containsKey("groups_id")
                && env.reg.model(ResDefs.RES_USERS) != null;
        Set<Integer> userGroups = groupFilter && env.uid != Env.SUPERUSER_ID
                ? visibleGroups(env) : Set.of();
        Set<String> blacklist = blacklist(env);
        List<Map<String, Object>> active = new ArrayList<>();
        for (Map<String, Object> row : env.searchRead(IrDefs.IR_UI_MENU, List.of(), List.of())) {
            if (!Values.bool(row.get("active"))) continue;
            if (groupFilter && env.uid != Env.SUPERUSER_ID && !menuVisible(row, userGroups)) continue;
            if (isBlacklisted(env, row, blacklist)) continue;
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

        Tree out = new Tree();
        out.children = children;
        out.byId = byId;
        out.appIds = appIds;
        out.hasXmlIds = env.reg.model(XmlIds.MODEL) != null;
        return out;
    }

    private static final class Tree {
        Map<Integer, List<Integer>> children;
        Map<Integer, Map<String, Object>> byId;
        Map<Integer, Integer> appIds;
        boolean hasXmlIds;
    }

    /** Optional {@code web.menu_blacklist} config parameter: comma-separated menu ids or xmlids. */
    private static Set<String> blacklist(Env env) {
        Set<String> out = new HashSet<>();
        if (env.reg.model(IrDefs.IR_CONFIG_PARAMETER) == null) return out;
        try {
            List<Map<String, Object>> rows = env.searchRead(IrDefs.IR_CONFIG_PARAMETER,
                    List.of(List.of("key", "=", "web.menu_blacklist")), List.of("value"));
            for (Map<String, Object> row : rows) {
                String raw = str(row.get("value"));
                if (raw == null) continue;
                for (String part : raw.split(",")) {
                    String item = part.trim();
                    if (!item.isEmpty()) out.add(item);
                }
            }
        } catch (RuntimeException ignored) {
            /* missing or unreadable config never breaks menu loading */
        }
        return out;
    }

    private static boolean isBlacklisted(Env env, Map<String, Object> row, Set<String> blacklist) {
        if (blacklist.isEmpty()) return false;
        int id = num(row.get("id"));
        if (blacklist.contains(String.valueOf(id))) return true;
        if (env.reg.model(XmlIds.MODEL) == null) return false;
        String xmlid = XmlIds.externalId(env, IrDefs.IR_UI_MENU, id);
        return xmlid != null && blacklist.contains(xmlid);
    }

    /** Builds the legacy Odoo load_menus tree: root, children, app_id, action, xmlid and icon data. */
    public static Map<String, Object> loadMenus(Env env) {
        Tree tree = tree(env);
        Map<String, Object> menus = new LinkedHashMap<>();
        Map<String, Object> root = node("root", "root", 0, 0, null, null, null, null, null,
                tree.children.getOrDefault(0, List.of()).stream().map(String::valueOf).toList());
        menus.put("root", root);
        for (Map.Entry<Integer, Map<String, Object>> e : tree.byId.entrySet()) {
            int id = e.getKey();
            if (!tree.appIds.containsKey(id)) continue; // orphaned by an inactive ancestor
            Map<String, Object> row = e.getValue();
            String[] ref = row.get("action") == null ? null : Values.parseReference(row.get("action"));
            String xmlid = tree.hasXmlIds ? XmlIds.externalId(env, IrDefs.IR_UI_MENU, id) : null;
            List<String> kids = tree.children.getOrDefault(id, List.of()).stream()
                    .map(String::valueOf).toList();
            String iconData = str(row.get("web_icon_data"));
            if (iconData == null || iconData.isBlank()) iconData = DEFAULT_ICON_PATH;
            menus.put(String.valueOf(id), node(String.valueOf(id), str(row.get("name")),
                    row.get("parent_id") == null ? 0 : num(row.get("parent_id")),
                    tree.appIds.getOrDefault(id, 0), ref == null ? null : ref[0],
                    ref == null ? null : Integer.parseInt(ref[1]), xmlid,
                    str(row.get("web_icon")), iconData, kids));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", "root");
        out.put("menus", menus);
        return out;
    }

    /**
     * Odoo 20 {@code web_menus} payload keyed by menu id plus the synthetic {@code root}
     * key: appID, inherited app actions, actionPath, icon data and backgroundImage.
     */
    public static Map<String, Object> loadWebMenus(Env env, boolean debug) {
        Tree tree = tree(env);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("id", "root");
        root.put("name", "root");
        root.put("children", new ArrayList<>(tree.children.getOrDefault(0, List.of())));
        root.put("appID", false);
        root.put("xmlid", "");
        root.put("actionID", false);
        root.put("actionModel", false);
        root.put("actionPath", false);
        root.put("webIcon", "");
        root.put("webIconData", "");
        root.put("webIconDataMimetype", "");
        root.put("backgroundImage", "");
        out.put("root", root);
        for (Map.Entry<Integer, Map<String, Object>> e : tree.byId.entrySet()) {
            int id = e.getKey();
            if (!tree.appIds.containsKey(id)) continue; // orphaned by an inactive ancestor
            Map<String, Object> row = e.getValue();
            Object parentRaw = row.get("parent_id");
            boolean isApp = parentRaw == null || num(parentRaw) == 0;
            String[] own = row.get("action") == null ? null : Values.parseReference(row.get("action"));
            String actionModel = own == null ? null : own[0];
            Integer actionId = own == null ? null : Integer.parseInt(own[1]);
            if (isApp && actionId == null) {
                String[] lifted = firstActionable(env, tree, id, new HashSet<>());
                if (lifted != null) {
                    actionModel = lifted[0];
                    actionId = Integer.parseInt(lifted[1]);
                }
            }
            String xmlid = tree.hasXmlIds ? XmlIds.externalId(env, IrDefs.IR_UI_MENU, id) : null;
            if (xmlid == null) xmlid = "";
            String webIcon = str(row.get("web_icon"));
            if (webIcon == null) webIcon = "";
            String iconData = str(row.get("web_icon_data"));
            String mimetype = "image/png";
            String webIconData;
            if (iconData != null && !iconData.isBlank()) {
                webIconData = iconData.startsWith("data:") ? iconData : "data:image/png;base64," + iconData;
                int semi = webIconData.indexOf(';');
                if (webIconData.startsWith("data:") && semi > 5)
                    mimetype = webIconData.substring(5, semi);
            } else {
                webIconData = DEFAULT_ICON_PATH;
            }
            if (webIcon.isEmpty() && DEFAULT_ICON_PATH.equals(webIconData)) {
                webIconData = DEFAULT_ICON_PATH;
            }
            Map<String, Object> node = new LinkedHashMap<>();
            node.put("id", id);
            node.put("name", str(row.get("name")));
            node.put("children", new ArrayList<>(tree.children.getOrDefault(id, List.of())));
            node.put("appID", tree.appIds.getOrDefault(id, id));
            node.put("xmlid", xmlid);
            node.put("actionID", actionId == null ? false : actionId);
            node.put("actionModel", actionModel == null ? false : actionModel);
            node.put("actionPath", actionPath(env, actionModel, actionId));
            node.put("webIcon", webIcon);
            node.put("webIconData", webIconData);
            node.put("webIconDataMimetype", mimetype);
            out.put(String.valueOf(id), node);
        }
        return out;
    }

    /** First actionable descendant action in (sequence, id) order, lifting app action semantics. */
    private static String[] firstActionable(Env env, Tree tree, int menuId, Set<Integer> seen) {
        if (!seen.add(menuId)) return null;
        for (int child : tree.children.getOrDefault(menuId, List.of())) {
            Map<String, Object> row = tree.byId.get(child);
            if (row == null) continue;
            if (row.get("action") != null) {
                String[] ref = Values.parseReference(row.get("action"));
                if (ref != null && ref.length >= 2) return ref;
            }
            String[] nested = firstActionable(env, tree, child, seen);
            if (nested != null) return nested;
        }
        return null;
    }

    private static Object actionPath(Env env, String actionModel, Integer actionId) {
        if (actionModel == null || actionId == null || env.reg.model(actionModel) == null) return false;
        Map<String, Object> row = env.store.get(actionModel, actionId);
        if (row == null) return false;
        String path = str(row.get("path"));
        return path == null || path.isBlank() ? false : path;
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
