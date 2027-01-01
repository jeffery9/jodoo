package jodoo.core.ir;

import jodoo.core.orm.Env;
import jodoo.core.meta.FieldDef;
import jodoo.core.meta.FieldType;
import jodoo.core.meta.ModelDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Declarative Odoo IR infrastructure models: ir.ui.view, ir.ui.menu and the
 * ir.actions* family. Like ir.model*, these are core ORM infrastructure rather
 * than business models; they are opt-in via {@code jodoo.core.http.RegistryPresets.withIrModels}.
 */
public final class IrDefs {
    public static final String IR_UI_VIEW = "ir.ui.view";
    public static final String IR_UI_MENU = "ir.ui.menu";
    public static final String IR_ACTIONS_ACTIONS = "ir.actions.actions";
    public static final String IR_ACTIONS_ACT_WINDOW = "ir.actions.act_window";
    public static final String IR_ACTIONS_ACT_WINDOW_VIEW = "ir.actions.act_window.view";
    public static final String IR_ACTIONS_ACT_WINDOW_CLOSE = "ir.actions.act_window_close";
    public static final String IR_ACTIONS_ACT_URL = "ir.actions.act_url";
    public static final String IR_ACTIONS_CLIENT = "ir.actions.client";
    public static final String IR_ACTIONS_SERVER = "ir.actions.server";
    public static final String IR_ACTIONS_REPORT = "ir.actions.report";
    public static final String REPORT_PAPERFORMAT = "report.paperformat";
    public static final String IR_ACTIONS_TODO = "ir.actions.todo";
    public static final String IR_ATTACHMENT = "ir.attachment";
    public static final String IR_ASSET = "ir.asset";
    public static final String IR_CONFIG_PARAMETER = "ir.config_parameter";
    public static final String IR_NEUTRALIZATION_LOG = "ir.neutralization.log";
    public static final String IR_MESSAGE_DELIVERY = "message.delivery";
    public static final String IR_MAIL_SERVER = "ir.mail_server";
    public static final String FETCHMAIL_SERVER = "fetchmail.server";

    /** Odoo 19 view modes; 'tree' is retained as the legacy alias of 'list'. */
    public static final List<String> VIEW_TYPES = List.of(
            "list", "tree", "form", "graph", "pivot", "calendar", "kanban", "search", "qweb", "card", "map", "gantt");
    public static final List<String> TARGETS = List.of("current", "new", "fullscreen", "main");
    public static final List<String> ACTION_MODELS = List.of(
            IR_ACTIONS_ACT_WINDOW, IR_ACTIONS_ACT_WINDOW_CLOSE, IR_ACTIONS_ACT_URL,
            IR_ACTIONS_CLIENT, IR_ACTIONS_SERVER, IR_ACTIONS_REPORT);

    private IrDefs() {}

    public static List<String> names() {
        return List.of(IR_UI_VIEW, IR_UI_MENU, IR_ACTIONS_ACTIONS, IR_ACTIONS_ACT_WINDOW,
                IR_ACTIONS_ACT_WINDOW_VIEW, IR_ACTIONS_ACT_WINDOW_CLOSE, IR_ACTIONS_ACT_URL,
                IR_ACTIONS_CLIENT, IR_ACTIONS_SERVER, IR_ACTIONS_REPORT, REPORT_PAPERFORMAT,
                IR_ACTIONS_TODO,
                IR_ATTACHMENT, IR_ASSET, IR_CONFIG_PARAMETER, IR_NEUTRALIZATION_LOG, IR_MESSAGE_DELIVERY,
                IR_MAIL_SERVER, FETCHMAIL_SERVER);
    }

    public static boolean isIrModel(String name) { return name != null && names().contains(name); }

    public static List<ModelDef> defs() {
        List<ModelDef> out = new ArrayList<>();
        out.add(view());
        out.add(menu());
        out.add(actions());
        out.add(actWindow());
        out.add(actWindowView());
        out.add(actWindowClose());
        out.add(actUrl());
        out.add(client());
        out.add(server());
        out.add(report());
        out.add(paperformat());
        out.add(todo());
        out.add(attachment());
        out.add(asset());
        out.add(configParameter());
        out.add(neutralizationLog());
        out.add(messageDelivery());
        out.add(mailServer());
        out.add(fetchmailServer());
        return out;
    }

    private static ModelDef view() {
        return ModelDef.define("base", IR_UI_VIEW)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("model", FieldType.CHAR).build())
                .field(FieldDef.of("key", FieldType.CHAR).build())
                .field(FieldDef.of("priority", FieldType.INTEGER).required(true).defaultValue(16).build())
                .field(FieldDef.of("type", FieldType.SELECTION).selection(viewTypes()).build())
                .field(FieldDef.of("arch", FieldType.TEXT).build())
                .field(FieldDef.of("arch_db", FieldType.TEXT).build())
                .field(FieldDef.of("arch_fs", FieldType.CHAR).build())
                .field(FieldDef.of("arch_prev", FieldType.TEXT).build())
                .field(FieldDef.of("postprocess", FieldType.BOOLEAN)
                        .required(true).defaultValue(true).build())
                .field(FieldDef.of("inherit_id", FieldType.MANY2ONE)
                        .comodel(IR_UI_VIEW).ondelete("restrict").build())
                .field(FieldDef.of("inherit_children_ids", FieldType.ONE2MANY)
                        .comodel(IR_UI_VIEW).inverse("inherit_id").ondelete("restrict").build())
                .field(FieldDef.of("mode", FieldType.SELECTION)
                        .selection("primary", "extension").required(true)
                        .defaultValue("extension").build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .method("get_view", (c, a) -> ViewService.getView(Env.of(c.env),
                        a.length > 0 ? String.valueOf(a[0]) : null,
                        a.length > 1 ? String.valueOf(a[1]) : "form",
                        a.length > 2 && a[2] instanceof Number n ? n.intValue() : null))
                .method("combined_arch", (c, a) -> ViewService.combinedArch(Env.of(c.env), c.ids.get(0)))
                .method("_get_view_info", (c, a) -> ViewService.getViewInfoTypes(Env.of(c.env)),
                        jodoo.core.meta.MethodKind.MODEL)
                .method("get_view_info", (c, a) -> ViewService.viewInfo(Env.of(c.env)),
                        jodoo.core.meta.MethodKind.MODEL)
                .build();
    }

    private static ModelDef menu() {
        return ModelDef.define("base", IR_UI_MENU)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(IR_UI_MENU).ondelete("restrict").build())
                .field(FieldDef.of("child_id", FieldType.ONE2MANY)
                        .comodel(IR_UI_MENU).inverse("parent_id").ondelete("restrict").build())
                .field(FieldDef.of("complete_name", FieldType.CHAR)
                        .compute("if(parent_id, parent_id.complete_name + ' / ' + name, name)")
                        .store(false).build())
                .field(FieldDef.of("web_icon", FieldType.CHAR).build())
                .field(FieldDef.of("web_icon_data", FieldType.BINARY).build())
                .field(FieldDef.of("action", FieldType.REFERENCE).build())
                .method("load_menus", (c, a) -> MenuService.loadMenus(Env.of(c.env)))
                .method("load_web_menus", (c, a) -> MenuService.loadWebMenus(Env.of(c.env),
                        a.length > 0 && jodoo.core.expr.Values.bool(a[0])))
                .build();
    }

    private static ModelDef actions() {
        return ModelDef.define("base", IR_ACTIONS_ACTIONS)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("icon", FieldType.CHAR).build())
                .field(FieldDef.of("type", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("path", FieldType.CHAR).build())
                .field(FieldDef.of("help", FieldType.TEXT).build())
                .field(FieldDef.of("binding_model_id", FieldType.MANY2ONE)
                        .comodel("ir.model").ondelete("cascade").build())
                .field(FieldDef.of("binding_type", FieldType.SELECTION)
                        .selection("action", "report").required(true).defaultValue("action").build())
                .field(FieldDef.of("binding_view_types", FieldType.CHAR)
                        .defaultValue("list,form").build())
                .method("get_bindings", (c, a) -> ActionService.bindings(Env.of(c.env),
                        a.length > 0 ? String.valueOf(a[0]) : null,
                        a.length > 1 ? String.valueOf(a[1]) : "action"))
                .build();
    }

    private static ModelDef actWindow() {
        return ModelDef.define("base", IR_ACTIONS_ACT_WINDOW)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR)
                        .defaultValue(IR_ACTIONS_ACT_WINDOW).build())
                .field(FieldDef.of("res_model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("view_mode", FieldType.CHAR).required(true)
                        .defaultValue("list,form").build())
                .field(FieldDef.of("mobile_view_mode", FieldType.CHAR).defaultValue("kanban").build())
                .field(FieldDef.of("view_id", FieldType.MANY2ONE)
                        .comodel(IR_UI_VIEW).ondelete("set_null").build())
                .field(FieldDef.of("search_view_id", FieldType.MANY2ONE)
                        .comodel(IR_UI_VIEW).ondelete("set_null").build())
                .field(FieldDef.of("domain", FieldType.TEXT).build())
                .field(FieldDef.of("context", FieldType.CHAR).required(true).defaultValue("{}").build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).build())
                .field(FieldDef.of("target", FieldType.SELECTION)
                        .selection(targets()).defaultValue("current").build())
                .field(FieldDef.of("view_ids", FieldType.ONE2MANY)
                        .comodel(IR_ACTIONS_ACT_WINDOW_VIEW).inverse("act_window_id").build())
                .field(FieldDef.of("limit", FieldType.INTEGER).defaultValue(80).build())
                .field(FieldDef.of("usage", FieldType.CHAR).build())
                .field(FieldDef.of("filter", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("cache", FieldType.BOOLEAN).defaultValue(true).build())
                .method("get_views", (c, a) -> ActionService.views(Env.of(c.env), c.ids.get(0)))
                .build();
    }

    private static ModelDef actWindowView() {
        return ModelDef.define("base", IR_ACTIONS_ACT_WINDOW_VIEW)
                .recName("view_mode")
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("view_id", FieldType.MANY2ONE)
                        .comodel(IR_UI_VIEW).ondelete("set_null").build())
                .field(FieldDef.of("view_mode", FieldType.SELECTION)
                        .selection(viewTypes()).required(true).build())
                .field(FieldDef.of("act_window_id", FieldType.MANY2ONE)
                        .comodel(IR_ACTIONS_ACT_WINDOW).required(true).ondelete("cascade").build())
                .field(FieldDef.of("multi", FieldType.BOOLEAN).defaultValue(false).build())
                .build();
    }

    private static ModelDef actWindowClose() {
        return ModelDef.define("base", IR_ACTIONS_ACT_WINDOW_CLOSE)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR)
                        .defaultValue(IR_ACTIONS_ACT_WINDOW_CLOSE).build())
                .build();
    }

    private static ModelDef actUrl() {
        return ModelDef.define("base", IR_ACTIONS_ACT_URL)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR).defaultValue(IR_ACTIONS_ACT_URL).build())
                .field(FieldDef.of("url", FieldType.TEXT).required(true).build())
                .field(FieldDef.of("target", FieldType.SELECTION)
                        .selection("new", "self", "download").defaultValue("new").build())
                .build();
    }

    private static ModelDef client() {
        return ModelDef.define("base", IR_ACTIONS_CLIENT)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR).defaultValue(IR_ACTIONS_CLIENT).build())
                .field(FieldDef.of("tag", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("target", FieldType.SELECTION).selection(targets()).defaultValue("current").build())
                .field(FieldDef.of("res_model", FieldType.CHAR).build())
                .field(FieldDef.of("context", FieldType.CHAR).required(true).defaultValue("{}").build())
                .field(FieldDef.of("params", FieldType.TEXT).build())
                .build();
    }

    private static ModelDef server() {
        return ModelDef.define("base", IR_ACTIONS_SERVER)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR).defaultValue(IR_ACTIONS_SERVER).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(5).build())
                .field(FieldDef.of("usage", FieldType.CHAR).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("code", "object", "formula", "multi", "email")
                        .defaultValue("code").build())
                .field(FieldDef.of("model_id", FieldType.MANY2ONE)
                        .comodel("ir.model").required(true).ondelete("cascade").build())
                .field(FieldDef.of("model_name", FieldType.CHAR)
                        .compute("model_id.model").store(false).build())
                .field(FieldDef.of("code", FieldType.TEXT).build())
                .field(FieldDef.of("code_lang", FieldType.SELECTION)
                        .selection(ServerActionLanguage.LANGUAGE_IDS)
                        .defaultValue("jodoo-script").build())
                .field(FieldDef.of("method", FieldType.CHAR).build())
                .field(FieldDef.of("value", FieldType.TEXT).build())
                .field(FieldDef.of("parent_id", FieldType.MANY2ONE)
                        .comodel(IR_ACTIONS_SERVER).ondelete("cascade").build())
                .field(FieldDef.of("child_ids", FieldType.ONE2MANY)
                        .comodel(IR_ACTIONS_SERVER).inverse("parent_id").build())
                .method("run", (c, a) -> ServerActionService.execute(Env.of(c.env),
                        c.ids.isEmpty() ? 0 : c.ids.get(0),
                        a.length > 0 && a[0] instanceof Map<?, ?> m
                                ? (Map<String, Object>) m : Map.of()))
                .build();
    }

    private static ModelDef report() {
        return ModelDef.define("base", IR_ACTIONS_REPORT)
                .inherit(IR_ACTIONS_ACTIONS)
                .field(FieldDef.of("type", FieldType.CHAR).defaultValue(IR_ACTIONS_REPORT).build())
                .field(FieldDef.of("binding_type", FieldType.SELECTION)
                        .selection("action", "report").defaultValue("report").build())
                .field(FieldDef.of("model", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("report_name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("report_type", FieldType.SELECTION)
                        .selection("qweb-pdf", "qweb-html", "qweb-text")
                        .defaultValue("qweb-pdf").build())
                .field(FieldDef.of("print_report_name", FieldType.CHAR).build())
                .field(FieldDef.of("attachment", FieldType.CHAR).build())
                .field(FieldDef.of("attachment_use", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("multi", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("domain", FieldType.TEXT).build())
                .field(FieldDef.of("paperformat_id", FieldType.MANY2ONE)
                        .comodel(REPORT_PAPERFORMAT).build())
                .build();
    }

    /** Odoo-style {@code report.paperformat}: page geometry and header/footer for PDF output. */
    private static ModelDef paperformat() {
        return ModelDef.define("base", REPORT_PAPERFORMAT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("format", FieldType.SELECTION)
                        .selection("A3", "A4", "A5", "Letter", "Legal", "Tabloid")
                        .defaultValue("A4").build())
                .field(FieldDef.of("orientation", FieldType.SELECTION)
                        .selection("Portrait", "Landscape").defaultValue("Portrait").build())
                .field(FieldDef.of("margin_top", FieldType.FLOAT).defaultValue(10.0).build())
                .field(FieldDef.of("margin_bottom", FieldType.FLOAT).defaultValue(10.0).build())
                .field(FieldDef.of("margin_left", FieldType.FLOAT).defaultValue(10.0).build())
                .field(FieldDef.of("margin_right", FieldType.FLOAT).defaultValue(10.0).build())
                .field(FieldDef.of("header_spacing", FieldType.FLOAT).defaultValue(3.0).build())
                .field(FieldDef.of("display_header", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("display_footer", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("header", FieldType.CHAR).build())
                .field(FieldDef.of("footer", FieldType.CHAR).build())
                .field(FieldDef.of("print_background", FieldType.BOOLEAN).defaultValue(false).build())
                .build();
    }

    private static ModelDef todo() {
        return ModelDef.define("base", IR_ACTIONS_TODO)
                .recName("name")
                .field(FieldDef.of("action", FieldType.REFERENCE).required(true).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("state", FieldType.SELECTION)
                        .selection("open", "done").required(true).defaultValue("open").build())
                .field(FieldDef.of("name", FieldType.CHAR).build())
                .build();
    }

    private static ModelDef attachment() {
        return ModelDef.define("base", IR_ATTACHMENT)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("description", FieldType.TEXT).build())
                .field(FieldDef.of("res_name", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("res_model", FieldType.CHAR).build())
                .field(FieldDef.of("res_field", FieldType.CHAR).build())
                .field(FieldDef.of("res_id", FieldType.INTEGER).build())
                .field(FieldDef.of("type", FieldType.SELECTION)
                        .selection("url", "binary").required(true).defaultValue("binary").build())
                .field(FieldDef.of("url", FieldType.CHAR).build())
                .field(FieldDef.of("public", FieldType.BOOLEAN).defaultValue(false).build())
                .field(FieldDef.of("access_token", FieldType.CHAR).build())
                .field(FieldDef.of("datas", FieldType.BINARY).build())
                .field(FieldDef.of("db_datas", FieldType.BINARY).build())
                .field(FieldDef.of("store_fname", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("file_size", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("checksum", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("mimetype", FieldType.CHAR).readonly(true).build())
                .field(FieldDef.of("image_width", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("image_height", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("index_content", FieldType.TEXT).readonly(true).build())
                .method("generate_access_token", (c, a) -> AttachmentService.generateAccessTokens(
                        Env.of(c.env), a.length > 0 ? jodoo.core.expr.Values.idsOf(a[0]) : c.ids))
                .method("create_unique", (c, a) -> AttachmentService.createUnique(
                        Env.of(c.env), a.length > 0 ? asMap(a[0]) : java.util.Map.of()))
                .build();
    }

    /** Odoo 19 asset directives applied to a bundle's declared file queue. */
    public static final List<String> ASSET_DIRECTIVES = List.of(
            "append", "prepend", "before", "after", "include", "remove", "replace");

    private static ModelDef asset() {
        return ModelDef.define("base", IR_ASSET)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("bundle", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("directive", FieldType.SELECTION)
                        .selection(ASSET_DIRECTIVES.toArray(String[]::new))
                        .defaultValue("append").build())
                .field(FieldDef.of("path", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("target", FieldType.CHAR).build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    private static ModelDef configParameter() {
        return ModelDef.define("base", IR_CONFIG_PARAMETER)
                .recName("key")
                .field(FieldDef.of("key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("value", FieldType.TEXT).build())
                .field(FieldDef.of("write_uid", FieldType.INTEGER).readonly(true).build())
                .field(FieldDef.of("write_date", FieldType.CHAR).readonly(true).build())
                .build();
    }

    private static ModelDef neutralizationLog() {
        return ModelDef.define("base", IR_NEUTRALIZATION_LOG)
                .recName("actor")
                .field(FieldDef.of("actor", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("previous_state", FieldType.BOOLEAN).required(true).build())
                .field(FieldDef.of("new_state", FieldType.BOOLEAN).required(true).build())
                .field(FieldDef.of("timestamp", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("boundary", FieldType.CHAR).build())
                .build();
    }

    private static ModelDef messageDelivery() {
        return ModelDef.define("base", IR_MESSAGE_DELIVERY)
                .recName("envelope_id")
                .field(FieldDef.of("envelope_id", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("channel", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("direction", FieldType.SELECTION)
                        .selection("outbound", "inbound").required(true).build())
                .field(FieldDef.of("status", FieldType.SELECTION)
                        .selection("queued", "sent", "delivered", "failed", "received")
                        .required(true).build())
                .field(FieldDef.of("detail", FieldType.TEXT).build())
                .field(FieldDef.of("idempotency_key", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("correlation_id", FieldType.CHAR).build())
                .field(FieldDef.of("timestamp", FieldType.CHAR).required(true).build())
                .build();
    }

    /** Odoo-style outgoing SMTP host, ordered by sequence like ir.mail_server. */
    private static ModelDef mailServer() {
        return ModelDef.define("base", IR_MAIL_SERVER)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("smtp_host", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("smtp_port", FieldType.INTEGER).defaultValue(25).build())
                .field(FieldDef.of("smtp_encryption", FieldType.SELECTION)
                        .selection("none", "ssl").defaultValue("none").build())
                .field(FieldDef.of("email_from", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("smtp_user", FieldType.CHAR).build())
                .field(FieldDef.of("smtp_pass", FieldType.CHAR).mask("full").build())
                .field(FieldDef.of("sequence", FieldType.INTEGER).defaultValue(10).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    /** Odoo-style incoming mailbox (POP3/IMAP), stored as fetchmail.server. */
    private static ModelDef fetchmailServer() {
        return ModelDef.define("base", FETCHMAIL_SERVER)
                .recName("name")
                .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("type", FieldType.SELECTION)
                        .selection("pop3", "imap").required(true).build())
                .field(FieldDef.of("server", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("port", FieldType.INTEGER).build())
                .field(FieldDef.of("is_ssl", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("user", FieldType.CHAR).required(true).build())
                .field(FieldDef.of("password", FieldType.CHAR).mask("full").build())
                .field(FieldDef.of("mailbox", FieldType.CHAR).defaultValue("INBOX").build())
                .field(FieldDef.of("keep", FieldType.BOOLEAN).defaultValue(true).build())
                .field(FieldDef.of("active", FieldType.BOOLEAN).defaultValue(true).build())
                .build();
    }

    @SuppressWarnings("unchecked")
    private static java.util.Map<String, Object> asMap(Object o) {
        return o instanceof java.util.Map<?, ?> m
                ? (java.util.Map<String, Object>) m : java.util.Map.of();
    }

    private static String[] viewTypes() { return VIEW_TYPES.toArray(String[]::new); }
    private static String[] targets() { return TARGETS.toArray(String[]::new); }
}
