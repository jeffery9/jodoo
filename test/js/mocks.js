"use strict";

function mockBackend(overrides) {
  const views = {
    list: {
      arch: '<list><field name="name"/><field name="state"/></list>',
      ir: { tag: "list", attrs: {}, children: [
        { tag: "field", attrs: { name: "name" } },
        { tag: "field", attrs: { name: "state" } }
      ] }
    },
    form: {
      arch: '<form><group><field name="name"/><field name="state"/></group></form>',
      ir: { tag: "form", attrs: {}, children: [
        { tag: "group", attrs: {}, children: [
          { tag: "field", attrs: { name: "name" } },
          { tag: "field", attrs: { name: "state" } }
        ] }
      ] }
    },
    search: {
      arch: '<search><filter name="todo" string="Todo" domain="[(\'state\',\'=\',\'todo\')]"/>'
        + '<filter name="done" string="Done" domain="[(\'state\',\'=\',\'done\')]"/>'
        + '<group expand="1"><filter name="by_state" string="Status" context="{\'group_by\':\'state\'}"/></group></search>',
      ir: { tag: "search", attrs: {}, children: [
        { tag: "filter", attrs: { name: "todo", string: "Todo", domain: "[('state','=','todo')]" } },
        { tag: "filter", attrs: { name: "done", string: "Done", domain: "[('state','=','done')]" } },
        { tag: "group", attrs: { expand: "1" }, children: [
          { tag: "filter", attrs: { name: "by_state", string: "Status", context: "{'group_by':'state'}" } }
        ] }
      ] }
    }
  };
  const fields = {
    name: { type: "char", string: "Name", required: true },
    state: { type: "selection", string: "Status", selection: [["todo", "Todo"], ["done", "Done"]] }
  };
  const records = [
    { id: 1, name: "Task A", state: "todo" },
    { id: 2, name: "Task B", state: "done" }
  ];
  const webMenus = {
    root: {
      id: "root", name: "root", children: [1], appID: false, xmlid: "",
      actionID: false, actionModel: false, actionPath: false,
      webIcon: "", webIconData: "", webIconDataMimetype: "", backgroundImage: ""
    },
    1: {
      id: 1, name: "Todo", children: [], appID: 1, xmlid: "todo.menu_todo",
      actionID: 10, actionModel: "ir.actions.act_window", actionPath: false,
      webIcon: "", webIconData: "/web/static/img/default_icon_app.png",
      webIconDataMimetype: "image/png"
    }
  };
  const base = Object.assign({
    "/web/session": { uid: 1, generation: 3, context: { lang: "en_US" } },
    "/web/session/get_session_info": {
      uid: 1, generation: 3, context: { lang: "en_US" }, user_context: { lang: "en_US" },
      db: "jodoo", is_system: true, is_admin: true, is_public: false, is_internal_user: true,
      name: "Administrator", username: "admin", partner_id: null,
      active_ids_limit: 20000, max_file_upload_size: 134217728, home_action_id: null,
      view_info: { list: { multi_record: true }, form: { multi_record: false } },
      groups: { "base.group_user": true, "base.group_system": true },
      currencies: {}, user_settings: {}, bundle_params: { lang: "en_US" },
      server_version: "1.0", server_version_info: [1, 0, 0, "final", 0], server_serie: "1.0",
      user_companies: { current_company: 1, allowed_companies: { 1: { name: "Acme" } } }
    },
    "/web/webclient/version_info": {
      server_version: "1.0", server_version_info: [1, 0, 0, "final", 0], server_serie: "1.0"
    },
    "/web/bootstrap": {
      menus: {
        root: { children: [1] },
        1: { id: 1, name: "Todo", action_model: "ir.actions.act_window", action_id: 10, children: [] }
      },
      apps: [{ id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" }],
      assets: [],
      generation: 3
    },
    "/web/action/load": {
      type: "ir.actions.act_window", name: "Tasks", res_model: "todo.task",
      view_mode: "list,form,search"
    },
    "/web/dataset/load_views": { views: views, fields: fields, generation: 3 },
    "/web/dataset/search_read": { records: records, total: records.length, generation: 3 },
    "/web/dataset/read_group": { groups: [], generation: 3 },
    "/web/dataset/onchange": (entry) => ({ result: {
      value: entry.body.field_name === "name" ? { state: "done" } : {},
      warning: entry.body.field_name === "name" ? { title: "Changed", message: "State updated" } : null
    }, generation: 3 }),
    "/web/dataset/call_kw": (entry) => {
      const body = entry.body || {};
      if (body.method === "onchange") {
        const fieldName = body.args && Array.isArray(body.args[1]) ? body.args[1][0] : "";
        return { result: {
          value: fieldName === "name" ? { state: "done" } : {},
          warning: fieldName === "name" ? { title: "Changed", message: "State updated" } : null
        }, generation: 3 };
      }
      if (body.method === "web_read") {
        const ids = body.args && Array.isArray(body.args[0]) ? body.args[0] : [];
        return { result: ids.map((id) => ({ id: id, display_name: "Record #" + id })), generation: 3 };
      }
      return { result: true, generation: 3 };
    }
  }, overrides || {});
  const customBootstrap = overrides && overrides["/web/bootstrap"] && overrides["/web/bootstrap"].menus;
  if (!overrides || !overrides["/web/webclient/load_menus"])
    base["/web/webclient/load_menus"] = customBootstrap || webMenus;
  if (!overrides || !overrides["/web/dataset/call_button"])
    base["/web/dataset/call_button"] = () => false;
  return base;
}

module.exports = { mockBackend };
