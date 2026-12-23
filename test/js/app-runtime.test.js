"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");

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
      apps: [{ name: "Todo", summary: "Tasks", menuId: 1 }],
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

test("app boots from the real index.html shell and renders applications", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  assert.equal(h.app.state.generation, 3);
  assert.equal(h.byId("status").textContent, "UID 1 / generation 3");
  assert.match(h.html("apps"), /Todo/);
  assert.match(h.html("nav"), /data-menu="1"/);
  assert.equal(h.calls.some((c) => c.route === "/web/session"), true);
  assert.equal(h.calls.some((c) => c.route === "/web/bootstrap"), true);
});

test("app opens a menu action, loads views and renders list records", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.byId("nav").querySelector('button[data-menu="1"]').click();
  await h.settle();
  assert.equal(h.app.state.model, "todo.task");
  assert.match(h.html("content"), /Task A/);
  assert.match(h.html("content"), /Task B/);
  assert.match(h.html("view-switcher"), /data-view="list"/);
  assert.match(h.html("search-bar"), /data-filter="todo"/);
  assert.equal(h.calls.some((c) => c.route === "/web/dataset/load_views"), true);
});

test("app opens a form and saves edited values through dataset call_kw", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.byId("nav").querySelector('button[data-menu="1"]').click();
  await h.settle();
  h.byId("content").querySelector('button[data-edit="1"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false);
  const nameInput = h.byId("modal").querySelector('[name="name"]');
  assert.equal(nameInput.value, "Task A");
  nameInput.value = "Task A updated";
  nameInput.fireInput();
  h.byId("save-record").click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, true);
  const writes = h.calls.filter((c) => c.route === "/web/dataset/call_kw" && c.body.method === "write");
  assert.equal(writes.length, 1);
  assert.equal(writes[0].body.args[1].name, "Task A updated");
});

test("form edits trigger onchange and update dependent controls without recursion", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.byId("nav").querySelector('button[data-menu="1"]').click();
  await h.settle();
  h.byId("content").querySelector('button[data-edit="1"]').click();
  await h.settle();
  const nameInput = h.byId("modal").querySelector('[name="name"]');
  nameInput.value = "Renamed";
  nameInput.fireInput();
  await h.settle();
  const calls = h.calls.filter((c) => c.route === "/web/dataset/onchange");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].body.field_name, "name");
  assert.equal(h.byId("modal").querySelector('[name="state"]').value, "done");
  assert.match(h.html("notifications"), /State updated/);
});

test("app hydrates from the SSR payload without bootstrap RPC", async () => {
  const dom = createHarness({ deferApp: true });
  const script = dom.document.createElement("script");
  script.attributes.id = "jodoo-hydration";
  script.attributes.type = "application/json";
  script.textContent = JSON.stringify({
    ssr: true, uid: 1, generation: 7,
    menus: { root: { children: [1] }, 1: { id: 1, name: "Todo", action_model: "ir.actions.act_window", action_id: 10 } },
    apps: [{ name: "Todo", summary: "Tasks", menuId: 1 }],
    model: "todo.task", viewType: "list",
    views: mockBackend()["/web/dataset/load_views"].views,
    fields: mockBackend()["/web/dataset/load_views"].fields,
    records: [{ id: 1, name: "Task A", state: "todo" }],
    total: 1, assets: []
  });
  dom.document.body.appendChild(script);
  dom.byId("content").dataset.ssr = "1";
  dom.byId("content").innerHTML = '<table><tbody><tr><td>Task A</td>'
    + '<td><button type="button" data-detail="1">Details</button></td></tr></tbody></table>';
  const h = createHarness({ document: dom.document, handlers: mockBackend() });
  await h.settle();
  assert.equal(h.app.state.generation, 7);
  assert.equal(h.calls.some((c) => c.route === "/web/bootstrap"), false);
  assert.equal(h.calls.some((c) => c.route === "/web/session"), false);
  assert.equal(h.byId("content").dataset.ssr, "1");
  assert.match(h.html("content"), /Task A/);
  h.byId("content").querySelector('button[data-detail="1"]').click();
  assert.equal(h.byId("drawer").hidden, false);
  assert.match(h.html("drawer"), /Task A/);
});
