package jodoo.core.web;

import jodoo.core.store.Json;
import jodoo.core.expr.Values;
import jodoo.core.ir.IrDefs;
import jodoo.core.ir.ViewService;
import jodoo.core.meta.ModelIntrospector;
import jodoo.core.module.AddonPackage;
import jodoo.core.orm.AccessError;
import jodoo.core.orm.Env;
import jodoo.core.orm.Query;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure JDK 17 server-side rendering of the first browser screen.
 *
 * <p>{@link WebApp} serves server-rendered HTML for {@code /web}: the launcher,
 * menu tree and optional model list are emitted as ACL-filtered DOM on the
 * server, together with an inert {@code application/json} hydration payload.
 * The browser SDK hydrates its state from that payload and reuses the SSR DOM;
 * no inline JavaScript or external asset is introduced and the strict CSP
 * stays intact.</p>
 */
public final class SsrRenderer {
    private static final String APPS_OPEN = "<div id=\"apps\" class=\"apps o_app_drawer\" aria-label=\"Applications\" data-shell-surface=\"chrome.app_switcher\"></div>";
    private static final String NAV_OPEN = "<nav id=\"nav\" class=\"o_menu_sections_list\" aria-label=\"Application menus\"></nav>";
    private static final String CONTENT_OPEN = "<div id=\"content\" class=\"content o_content\" aria-live=\"polite\" data-shell-surface=\"chrome.workspace\"></div>";
    private static final String CRUMB = "<span id=\"crumb\" class=\"crumb o_breadcrumb o_menu_brand\">Applications</span>";
    private static final String STATUS = "<span id=\"status\" class=\"status\" role=\"status\" aria-live=\"polite\" data-shell-surface=\"chrome.status_bar\"></span>";
    private static final String SDK_START = "<script src=\"/web/sdk/bus.js\" defer></script>";
    private static final String HYDRATION_OPEN =
            "<script type=\"application/json\" id=\"jodoo-hydration\">";

    private SsrRenderer() {}

    /** Renders the complete shell with SSR fragments and the hydration payload. */
    public static String render(WebApp app, String query) {
        Map<String, String> q = WebApp.parseQuery(query);
        int uid = WebApp.uid(query);
        String html = WebBackend.html();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ssr", true);
        payload.put("uid", uid);
        payload.put("generation", app.manager.generation());
        payload.put("version", WebClientProtocol.VERSION);
        String model = q.get("model");
        try {
            Env env = app.env(uid);
            Env root = app.env(Env.SUPERUSER_ID);
            // System IR descriptors (apps, menus, assets) are read as root; model
            // and field access for the requested business model is enforced below.
            Map<String, Object> boot = app.bootstrap(root);
            if (boot.get("esm") instanceof Map<?, ?> esm
                    && esm.get("bundles") instanceof Map<?, ?> bundles
                    && bundles.get("web.app") instanceof Map<?, ?> appRef
                    && appRef.get("url") instanceof String url)
                html = html.replace(SDK_START,
                        "<script type=\"module\" src=\"" + escape(url) + "\"></script>\n" + SDK_START);
            payload.put("session", Map.of("uid", uid, "generation", app.manager.generation()));
            payload.put("apps", boot.get("apps") == null ? List.of() : boot.get("apps"));
            payload.put("menus", boot.get("menus") == null ? Map.of() : boot.get("menus"));
            payload.put("assets", boot.get("assets") == null ? List.of() : boot.get("assets"));
            payload.put("esm", boot.get("esm") == null ? Map.of() : boot.get("esm"));

            if (model != null && !model.isBlank() && app.manager.current().model(model) != null) {
                if (app.acl != null && uid != Env.SUPERUSER_ID)
                    app.acl.checkModel(env, model, "read");
                Map<String, Object> all = ModelIntrospector.fieldsGet(env.reg, model);
                Set<String> visible = app.acl != null && uid != Env.SUPERUSER_ID
                        ? app.acl.visibleFields(env, model) : all.keySet();
                Map<String, Object> fields = new LinkedHashMap<>();
                for (String key : all.keySet())
                    if (visible.contains(key)) fields.put(key, all.get(key));
                List<String> cols = new ArrayList<>();
                for (String key : fields.keySet()) {
                    if (!"id".equals(key)) cols.add(key);
                    if (cols.size() >= 6) break;
                }
                List<Map<String, Object>> records = new ArrayList<>();
                for (Map<String, Object> row : env.searchRead(model, Query.of().limit(20), cols)) {
                    Map<String, Object> filtered = new LinkedHashMap<>();
                    filtered.put("id", row.get("id"));
                    for (String col : cols)
                        if (visible.contains(col)) filtered.put(col, row.get(col));
                    records.add(filtered);
                }
                int total = env.searchCount(model, Query.of());
                payload.put("model", model);
                payload.put("viewType", "list");
                payload.put("fields", fields);
                payload.put("columns", cols);
                payload.put("records", records);
                payload.put("total", total);
                payload.put("views", mergedViews(root, model));
                html = inject(html, "crumb", "Web");
                html = inject(html, "status", escape("UID " + uid + " / generation " + app.manager.generation()));
                html = inject(html, "apps", renderApps(payload.get("apps"), true));
                html = inject(html, "nav", renderNav(payload.get("menus"), true));
                html = inject(html, "content", renderContent(model, fields, cols, records, total));
            } else {
                html = inject(html, "status", escape("UID " + uid + " / generation " + app.manager.generation()));
                html = inject(html, "apps", renderApps(payload.get("apps"), true));
                html = inject(html, "nav", renderNav(payload.get("menus"), true));
                html = inject(html, "content", emptyState("Select an application",
                        "Choose an application from the launcher or open a model link."));
            }
        } catch (AccessError denied) {
            payload.put("error", denied.getMessage());
            payload.put("model", null);
            html = inject(html, "status", escape("UID " + uid + " / generation " + app.manager.generation()));
            html = inject(html, "apps", renderApps(payload.get("apps"), true));
            html = inject(html, "nav", renderNav(payload.get("menus"), true));
            html = inject(html, "content", emptyState("Access denied", denied.getMessage()));
        } catch (Exception fallback) {
            payload.put("ssr", false);
            payload.put("error", String.valueOf(fallback.getMessage()));
        }
        String json = safeJson(Json.stringify(payload));
        return html.replace(SDK_START, HYDRATION_OPEN + json + "</script>\n" + SDK_START);
    }

    private static Map<String, Object> mergedViews(Env root, String model) {
        Map<String, Object> views = new LinkedHashMap<>();
        if (root.reg.model(IrDefs.IR_UI_VIEW) == null) return views;
        for (String type : List.of("list", "form", "search")) {
            try {
                views.put(type, ViewService.getView(root, model, type, null));
            } catch (IllegalArgumentException noView) {
                views.put(type, Map.of("model", model, "type", type, "arch", ""));
            }
        }
        return views;
    }

    private static String injectRegion(String html, String emptyTag, String fragment, String closeTag) {
        int end = emptyTag.indexOf('>');
        if (end < 0) return html;
        String openTag = emptyTag.substring(0, end) + " data-ssr=\"1\">";
        return html.replace(emptyTag, openTag + fragment + closeTag);
    }

    private static String inject(String html, String region, String fragment) {
        return switch (region) {
            case "apps" -> injectRegion(html, APPS_OPEN, fragment, "</div>");
            case "nav" -> injectRegion(html, NAV_OPEN, fragment, "</nav>");
            case "content" -> injectRegion(html, CONTENT_OPEN, fragment, "</div>");
            case "crumb" -> html.replace(CRUMB,
                    "<span id=\"crumb\" class=\"crumb o_breadcrumb o_menu_brand\">" + fragment + "</span>");
            case "status" -> html.replace(STATUS,
                    "<span id=\"status\" class=\"status\" role=\"status\" aria-live=\"polite\""
                            + " data-shell-surface=\"chrome.status_bar\">" + fragment + "</span>");
            default -> html;
        };
    }

    @SuppressWarnings("unchecked")
    private static String renderApps(Object raw, boolean ssr) {
        List<Object> apps = raw instanceof List<?> l ? (List<Object>) l : List.of();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < apps.size(); i++) {
            if (!(apps.get(i) instanceof Map<?, ?> m)) continue;
            String name = String.valueOf(m.get("name"));
            String desc = m.get("summary") == null
                    ? String.valueOf(m.get("category") == null ? "" : m.get("category"))
                    : String.valueOf(m.get("summary"));
            String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
            sb.append("<div class=\"card o_app_card\" data-app=\"").append(i).append("\">")
                    .append("<div class=\"o_app_icon\" aria-hidden=\"true\">").append(escape(initial))
                    .append("</div><div class=\"o_app_meta\"><h3 class=\"o_app_name\">")
                    .append(escape(name)).append("</h3><p class=\"o_app_summary\">")
                    .append(escape(desc)).append("</p></div></div>");
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static String renderNav(Object raw, boolean ssr) {
        Map<String, Object> menus = raw instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        if (menus.get("root") instanceof String && menus.get("menus") instanceof Map<?, ?> nested)
            menus = (Map<String, Object>) nested;
        Map<String, Object> root = menus.get("root") instanceof Map<?, ?> r
                ? (Map<String, Object>) r : Map.of();
        List<Object> children = root.get("children") instanceof List<?> l ? (List<Object>) l : List.of();
        StringBuilder sb = new StringBuilder("<section class=\"o_menu_section\">"
                + "<div class=\"o_menu_section_entries\">");
        for (Object cid : children) {
            Map<String, Object> node = menus.get(String.valueOf(cid)) instanceof Map<?, ?> m
                    ? (Map<String, Object>) m : null;
            if (node == null) continue;
            sb.append("<div class=\"o_menu_section_item\">")
                    .append("<button type=\"button\" class=\"o_menu_section_link\" data-menu=\"")
                    .append(escape(String.valueOf(node.get("id"))))
                    .append("\">").append(escape(String.valueOf(node.get("name")))).append("</button>");
            if (node.get("children") instanceof List<?> subs && !subs.isEmpty()) {
                sb.append("<div class=\"o_menu_section_dropdown\">");
                for (Object subId : subs) {
                    Map<String, Object> sub = menus.get(String.valueOf(subId)) instanceof Map<?, ?> m
                            ? (Map<String, Object>) m : null;
                    if (sub == null) continue;
                    sb.append("<button type=\"button\" data-menu=\"")
                            .append(escape(String.valueOf(sub.get("id"))))
                            .append("\" class=\"o_menu_section_link sub\">")
                            .append(escape(String.valueOf(sub.get("name")))).append("</button>");
                }
                sb.append("</div>");
            }
            sb.append("</div>");
        }
        return sb.append("</div></section>").toString();
    }

    private static String renderContent(String model, Map<String, Object> fields,
                                        List<String> cols, List<Map<String, Object>> records, int total) {
        StringBuilder head = new StringBuilder();
        for (String col : cols) {
            Object meta = fields.get(col);
            String label = meta instanceof Map<?, ?> m && m.get("string") != null
                    ? String.valueOf(m.get("string")) : col;
            head.append("<th data-sort=\"").append(escape(col)).append("\">")
                    .append(escape(label)).append("</th>");
        }
        StringBuilder body = new StringBuilder();
        for (Map<String, Object> row : records) {
            String id = String.valueOf(row.get("id"));
            body.append("<tr class=\"o_data_row\"><td class=\"o_list_record_selector\">"
                    + "<input type=\"checkbox\" data-id=\"").append(escape(id)).append("\"></td>");
            for (String col : cols)
                body.append("<td>").append(escape(display(row.get(col)))).append("</td>");
            body.append("<td class=\"o_list_record_actions\"><button type=\"button\" data-detail=\"")
                    .append(escape(id))
                    .append("\">Details</button><button type=\"button\" data-edit=\"")
                    .append(escape(id)).append("\">Edit</button></td></tr>");
        }
        String rows = records.isEmpty()
                ? "<tr><td colspan=\"" + (cols.size() + 2) + "\">"
                    + emptyState("No records", "Adjust search filters or create a new record.")
                    + "</td></tr>"
                : body.toString();
        int from = total > 0 ? 1 : 0;
        return "<div class=\"o_list_view\"><div class=\"toolbar o_list_buttons\">"
                + "<button type=\"button\" class=\"primary\" id=\"new-record\">New</button>"
                + "<span class=\"pager\">" + from + "-" + records.size() + " / " + total + "</span>"
                + "</div><table class=\"o_list_table\"><thead><tr>"
                + "<th class=\"o_list_record_selector\"><input type=\"checkbox\" id=\"select-all\"></th>"
                + head + "<th class=\"o_list_record_actions\"></th></tr></thead><tbody>" + rows
                + "</tbody></table></div>";
    }

    private static String display(Object value) {
        if (value == null) return "";
        if (value instanceof Boolean b) return b ? "Yes" : "No";
        if (value instanceof List<?> l) return l.size() + " records";
        if (value instanceof Map<?, ?> m) return m.get("value") == null ? "" : String.valueOf(m.get("value"));
        return String.valueOf(value);
    }

    private static String emptyState(String title, String message) {
        return "<div class=\"empty-state\" role=\"status\"><strong>" + escape(title)
                + "</strong><p>" + escape(message) + "</p></div>";
    }

    /** Escapes JSON for embedding inside an inert script data block. */
    static String safeJson(String json) {
        return json.replace("&", "\\u0026")
                .replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029");
    }

    private static String escape(Object value) {
        return String.valueOf(value == null ? "" : value)
                .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
