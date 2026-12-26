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
  return Object.assign({
    "/web/session": { uid: 1, generation: 3, context: { lang: "en_US" } },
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
    "/web/dataset/call_kw": { result: true, generation: 3 }
  }, overrides || {});
}

module.exports = { mockBackend };
