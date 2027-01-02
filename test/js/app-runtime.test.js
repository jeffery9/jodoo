"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");
const { mockBackend } = require("./mocks");

test("app boots from the real index.html shell and renders applications", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  assert.equal(h.app.state.generation, 3);
  assert.equal(h.byId("status").textContent, "Active");
  assert.match(h.html("apps"), /Todo/);
  assert.equal(h.byId("nav").querySelector("[data-menu]"), null,
    "Odoo CE home shows no root application sections in the navbar");
  assert.equal(h.calls.some((c) => c.route === "/web/session/get_session_info"), true);
  assert.equal(h.calls.some((c) => c.route === "/web/bootstrap"), true);
});

test("an app deep link activates its root menu as the current app", async () => {
  const backend = mockBackend({
    "/web/bootstrap": {
      menus: {
        root: { children: [1, 2] },
        1: { id: 1, name: "Todo", xmlid: "todo.menu_todo", children: [] },
        2: { id: 2, name: "Meta Models", xmlid: "base.menu_meta_model", children: [3] },
        3: { id: 3, name: "Models", action_model: "ir.actions.act_window", action_id: 11, children: [] }
      },
      apps: [
        { id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" },
        { id: "2", name: "Meta Models", menuId: 2, xmlid: "base.menu_meta_model" }
      ],
      assets: [], generation: 3
    }
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=2" } });
  await h.settle();
  assert.equal(h.app.state.activeApp.name, "Meta Models");
  assert.equal(h.byId("crumb"), null, "navbar must omit the redundant app title");
  assert.equal(h.byId("apps").hidden, true, "Odoo closes the home menu after app selection");
  assert.match(h.html("nav"), /data-menu="3"/);
});

test("the app switcher lists top-level menus and selecting a card activates that menu", async () => {
  const backend = mockBackend({
    "/web/bootstrap": {
      menus: {
        root: { children: [1, 2] },
        1: { id: 1, name: "Todo", xmlid: "todo.menu_todo", children: [] },
        2: { id: 2, name: "Meta Models", xmlid: "base.menu_meta_model", children: [] }
      },
      apps: [
        { id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" },
        { id: "2", name: "Meta Models", menuId: 2, xmlid: "base.menu_meta_model" }
      ],
      assets: [], generation: 3
    }
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  const cards = h.byId("apps").querySelectorAll('[data-action="select-app"]');
  assert.equal(cards.length, 2, "one card per root menu");
  assert.deepEqual(Array.from(cards).map((c) => c.querySelector(".o_app_name").textContent),
    ["Todo", "Meta Models"]);
  assert.equal(cards[1].getAttribute("data-menu-xmlid"), "base.menu_meta_model");
  cards[1].click();
  await h.settle();
  assert.equal(h.app.state.activeApp.name, "Meta Models");
  assert.equal(String(h.app.state.activeApp.menuId), "2");
  assert.equal(h.byId("crumb"), null, "navbar must omit the redundant app title");
});

test("app mounts ir.actions.client by tag with dict params and Odoo target semantics", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const mounted = [];
  h.sandbox.jodooComponents.register("web.client_test", {
    mount(root, action) {
      mounted.push(action);
      root.textContent = "Client " + action.params.panel;
    }
  });
  h.byId("content").innerHTML = '<div class="empty-state" role="status">Select an application</div>';
  await h.app.actions.doAction({ type: "ir.actions.client", tag: "web.client_test",
    name: "Client Test", target: "current",
    context: '{"active_test": false}', params: '{"panel": "sales"}' });
  await h.settle();
  assert.equal(mounted.length, 1);
  assert.equal(JSON.stringify(mounted[0].params), '{"panel":"sales"}');
  assert.equal(JSON.stringify(mounted[0].context), '{"active_test":false}');
  assert.match(h.html("content"), /Client sales/);
  assert.equal(h.html("content").includes("Select an application"), false,
    "client action replaces the launcher empty state");

  await h.app.actions.doAction({ type: "ir.actions.client", tag: "web.client_test",
    name: "Dialog Test", target: "new", params: { panel: "dialog" } });
  assert.equal(h.byId("modal").hidden, false);
  assert.match(h.html("modal"), /Client dialog/);
  h.byId("modal").querySelector(".o_dialog_close").click();
  assert.equal(h.byId("modal").hidden, true);

  await h.app.actions.doAction({ type: "ir.actions.client", tag: "web.client_test",
    name: "Full Test", target: "fullscreen", params: { panel: "full" } });
  assert.equal(h.sandbox.document.body.classList.contains("o_client_fullscreen"), true);
  assert.match(h.html("content"), /Client full/);
  assert.equal(h.html("content").includes("Client sales"), false,
    "client action replaces the previous view");

  await h.app.actions.doAction({ type: "ir.actions.client", tag: "web.client_test",
    name: "Main Test", target: "main", params: { panel: "main" } });
  assert.equal(h.sandbox.document.body.classList.contains("o_client_fullscreen"), false);
  assert.equal(h.app.state.breadcrumbs.length, 1);
  assert.match(h.html("content"), /Client main/);
});

test("app opens a menu action, loads views and renders list records", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.equal(h.app.state.model, "todo.task");
  assert.match(h.html("content"), /Task A/);
  assert.match(h.html("content"), /Task B/);
  assert.equal(h.html("content").includes("skeleton"), false, "loading skeleton must be replaced by the view");
  assert.match(h.html("view-switcher"), /data-view="list"/);
  assert.match(h.html("search-bar"), /data-filter="todo"/);
  assert.equal(h.calls.some((c) => c.route === "/web/dataset/load_views"), true);
});

test("app opens a form and saves edited values through dataset call_kw", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, true, "standard forms render inline, not in a modal");
  assert.equal(h.byId("content").classList.contains("o_form_sheet_container"), true);
  assert.match(h.html("content"), /o_form_view o_form_readonly/);
  assert.match(h.html("search-bar"), /data-action="cp-edit"/);
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  assert.match(h.html("content"), /o_form_view o_form_editable/);
  assert.match(h.html("content"), /o_form_sheet_bg/);
  assert.match(h.html("content"), /o_form_sheet/);
  assert.match(h.html("search-bar"), /o_breadcrumb_link/);
  const nameInput = h.byId("content").querySelector('[name="name"]');
  assert.equal(nameInput.value, "Task A");
  nameInput.value = "Task A updated";
  nameInput.fireInput();
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_list_view/);
  assert.equal(h.byId("content").classList.contains("o_form_sheet_container"), false);
  const writes = h.calls.filter((c) => c.route.startsWith("/web/dataset/call_kw/")
    && c.body.method === "write");
  assert.equal(writes.length, 1);
  assert.equal(writes[0].body.args[1].name, "Task A updated");
});

test("form edits trigger onchange and update dependent controls without recursion", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  const nameInput = h.byId("content").querySelector('[name="name"]');
  nameInput.value = "Renamed";
  nameInput.fireInput();
  await h.settle();
  const calls = h.calls.filter((c) => c.route.startsWith("/web/dataset/call_kw/")
    && c.body.method === "onchange");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].body.args[2][0], "name");
  assert.equal(h.byId("content").querySelector('[name="state"]').value, "done");
  assert.match(h.html("notifications"), /State updated/);
});

test("form fields are two-way bound between DOM controls and the record proxy", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const form = h.app.formBuilder.current();
  assert.ok(form && form.binder && form.record, "form must install a FieldBinder");
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Bound via input";
  name.fireInput();
  assert.equal(form.record.get("name"), "Bound via input", "DOM input updates the record");

  form.record.set("name", "Bound from model");
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="name"]').value, "Bound from model",
    "record.set updates the control through reactive effects without manual syncControls");
  form.record.setSilent("name", "Bound from server");
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="name"]').value, "Bound from server",
    "server onchange diffs update the control reactively");
  form.record.discard();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="name"]').value, "Task A",
    "discard restores the pristine control value reactively");
  await h.settle();
});

test("unsaved edits prompt consistently on action, Home and breadcrumb navigation", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Unsaved draft";
  name.fireInput();
  assert.equal(h.app.formBuilder.current().record.isDirty, true);

  h.app.actions.doAction({ type: "ir.actions.act_window", res_model: "todo.task", name: "Tasks" });
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "dirty guard must show a confirmation dialog");
  assert.match(h.html("modal"), /Unsaved changes/);
  assert.ok(h.byId("modal").querySelector('[data-leave="save"]'));
  assert.ok(h.byId("modal").querySelector('[data-leave="discard"]'));
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, true);
  assert.equal(h.app.formBuilder.current().record.isDirty, true, "Stay keeps the unsaved record");
  assert.match(h.html("content"), /o_form_view o_form_editable/);

  const crumb = h.byId("search-bar").querySelector('[data-action="cp-breadcrumb"]');
  assert.ok(crumb, "inline form exposes a clickable breadcrumb");
  crumb.click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "breadcrumb navigation must use the same dirty guard");
  assert.match(h.html("content"), /o_form_view o_form_editable/);
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();

  h.byId("apps-toggle").click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "Home navigation must use the same dirty guard");
  assert.equal(h.byId("apps").hidden, true,
    "Home must not open while the confirmation is pending");
  h.byId("modal").querySelector('[data-leave="discard"]').click();
  await h.settle();
  assert.equal(h.byId("apps").hidden, false, "Discard lets Home navigation proceed");
  assert.equal(h.app.state.breadcrumbs.length, 0);
});

test("staying in a dirty form keeps the navbar brand, menus and active app unchanged", async () => {
  const backend = mockBackend({
    "/web/bootstrap": {
      menus: {
        root: { children: [1, 2] },
        1: { id: 1, name: "Todo", xmlid: "todo.menu_todo", children: [4, 5] },
        2: { id: 2, name: "Meta Models", xmlid: "base.menu_meta_model", children: [3] },
        3: { id: 3, name: "Models", xmlid: "base.menu_models",
          actionID: 11, actionModel: "ir.actions.act_window", children: [] },
        4: { id: 4, name: "Tasks", xmlid: "todo.menu_tasks",
          actionID: 10, actionModel: "ir.actions.act_window", children: [] },
        5: { id: 5, name: "Reports", xmlid: "todo.menu_reports",
          actionID: 12, actionModel: "ir.actions.act_window", children: [] }
      },
      apps: [
        { id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" },
        { id: "2", name: "Meta Models", menuId: 2, xmlid: "base.menu_meta_model" }
      ],
      assets: [], generation: 3
    }
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp(0);
  await h.settle();
  assert.equal(h.byId("menu-brand").textContent.trim(), "Todo");

  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Unsaved draft";
  name.fireInput();
  assert.equal(h.app.formBuilder.current().record.isDirty, true);

  h.byId("apps-toggle").click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "app switch must use the unified dirty guard");
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();
  assert.equal(h.byId("menu-brand").textContent.trim(), "Todo",
    "Stay must keep the active application brand");
  assert.equal(h.app.state.activeApp.name, "Todo");
  assert.equal(h.app.formBuilder.current().record.isDirty, true,
    "Stay must keep the unsaved record");

  h.byId("apps-toggle").click();
  await h.settle();
  h.byId("apps").querySelectorAll('[data-action="select-app"]')[1].click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "selecting another app must ask before leaving");
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();
  assert.equal(h.byId("menu-brand").textContent.trim(), "Todo",
    "Stay after app card selection must not switch navbar brand");
  assert.equal(h.app.state.activeApp.name, "Todo");
  assert.equal(h.app.formBuilder.current().record.isDirty, true);

  const reports = Array.from(h.byId("nav").querySelectorAll("[data-menu]"))
    .find((el) => el.textContent.includes("Reports"));
  assert.ok(reports, "navbar lists sibling menus of the active app");
  const beforeMenu = String(h.app.state.activeMenuId);
  reports.click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "navbar menu selection must ask before leaving");
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();
  assert.equal(String(h.app.state.activeMenuId), beforeMenu,
    "Stay must not switch the active menu in the navbar");
  assert.match(h.html("content"), /o_form_view o_form_editable/);
  assert.equal(h.app.formBuilder.current().record.isDirty, true);

  const hashBefore = String(h.sandbox.location.hash);
  h.sandbox.location.hash = "#model=todo.task&view=list";
  h.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "hash navigation must ask before leaving");
  h.byId("modal").querySelector('[data-leave="cancel"]').click();
  await h.settle();
  assert.equal(String(h.sandbox.location.hash), hashBefore,
    "Stay must restore the URL of the unsaved record");
  assert.equal(h.app.state.activeApp.name, "Todo");
  const dirtyRecord = h.app.formBuilder.current().record;
  assert.equal(dirtyRecord.isDirty, true);

  h.sandbox.location.hash = "#model=todo.task&view=list";
  h.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.byId("modal").hidden, false);
  h.byId("modal").querySelector('[data-leave="discard"]').click();
  await h.settle();
  assert.equal(dirtyRecord.isDirty, false,
    "Discard changes must clear the unsaved record so downstream guards do not re-prompt");
  assert.equal(h.byId("modal").hidden, true, "no second confirmation dialog");
  assert.equal(h.app.state.model, "todo.task");
});

test("leaving an inline form through the breadcrumb restores the active list instead of blank content", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Unsaved draft";
  name.fireInput();
  h.byId("search-bar").querySelector('[data-action="cp-breadcrumb"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false, "leaving a dirty form asks for confirmation");
  h.byId("modal").querySelector('[data-leave="discard"]').click();
  await h.settle();
  assert.equal(h.app.actionContainer.inlineForm, false);
  assert.match(h.html("content"), /o_list_view/, "content must be restored after closing the inline form");
  assert.match(h.html("content"), /o_data_row/);
  assert.equal(h.byId("content").classList.contains("o_form_sheet_container"), false);
  assert.equal(h.app.viewStore.get("total"), 2);
});

test("rapid view switching leaves the active view rendered without stale async overwrites", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("view-switcher").querySelector('[data-view="form"]').click();
  h.byId("view-switcher").querySelector('[data-view="list"]').click();
  await h.settle();
  assert.equal(h.app.state.viewType, "list");
  assert.match(h.html("content"), /o_list_view/);
  assert.equal(h.html("content").includes("skeleton"), false);
});

test("form modifiers invalidate automatically from record changes without manual refresh", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const form = h.app.formBuilder.current();
  const spec = form.layout.fields.find((f) => f.name === "state");
  spec.modifiers = h.sdk.Modifier.compile({ invisible: "name == 'Hide state'" });
  form.bindModifiers();
  const wrap = () => h.byId("content").querySelector('[data-field-wrap="state"]');
  assert.equal(wrap().classList.contains("is-hidden"), false);

  form.record.set("name", "Hide state");
  await h.settle();
  assert.equal(wrap().classList.contains("is-hidden"), true,
    "invisible modifier reacts to a referenced field change");

  form.record.set("name", "Show state");
  await h.settle();
  assert.equal(wrap().classList.contains("is-hidden"), false,
    "modifier effect recomputes and clears invisibility");
});

test("app hydrates from the SSR payload without bootstrap RPC", async () => {
  const dom = createHarness({ deferApp: true });
  const script = dom.document.createElement("script");
  script.attributes.id = "jodoo-hydration";
  script.attributes.type = "application/json";
  script.textContent = JSON.stringify({
    ssr: true, uid: 1, generation: 7,
    menus: { root: { children: [1] }, 1: { id: 1, name: "Todo", action_model: "ir.actions.act_window", action_id: 10 } },
    apps: [{ id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" }],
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

test("app reads the qweb controller and mounts islands from the SSR initial state", async () => {
  const dom = createHarness({ deferApp: true });
  const script = dom.document.createElement("script");
  script.attributes.id = "jodoo-hydration";
  script.attributes.type = "application/json";
  script.textContent = JSON.stringify({
    ssr: true, uid: 1, generation: 7,
    menus: { root: { children: [1] }, 1: { id: 1, name: "Todo", action_model: "ir.actions.act_window", action_id: 10 } },
    apps: [{ id: "1", name: "Todo", menuId: 1, xmlid: "todo.menu_todo" }],
    model: "todo.task", viewType: "list",
    views: mockBackend()["/web/dataset/load_views"].views,
    fields: mockBackend()["/web/dataset/load_views"].fields,
    records: [{ id: 1, name: "Task A", state: "todo" }], total: 1,
    qweb: "/web/webclient/qweb/1234567890abcdef",
    compiled: { css: "/web/assets/web.assets_backend/1234567890abcdef/compiled.css?checksum=abcd1234" },
    islands: [{ name: "status", template: "web.StatusIsland" }],
    assets: []
  });
  dom.document.body.appendChild(script);
  const islandHost = dom.document.createElement("div");
  islandHost.setAttribute("data-island", "status");
  islandHost.setAttribute("data-template", "web.StatusIsland");
  islandHost.innerHTML = "<span>server skeleton</span>";
  dom.document.body.appendChild(islandHost);
  dom.byId("content").dataset.ssr = "1";
  dom.byId("content").innerHTML = '<table><tbody><tr><td>Task A</td></tr></tbody></table>';
  let qwebCalls = 0;
  const h = createHarness({ document: dom.document, handlers: mockBackend(), onFetch: (entry) => {
    if (entry.route === "/web/webclient/qweb/1234567890abcdef") {
      qwebCalls++;
      return { ok: true, text: () => Promise.resolve(
        '<templates><t t-name="web.StatusIsland"><t t-esc="title"/> <t t-esc="generation"/></t></templates>') };
    }
    return null;
  } });
  await h.settle();
  assert.equal(qwebCalls, 1, "client must pull the merged qweb template bundle");
  assert.ok(h.sandbox.jodooRuntime.templates["web.StatusIsland"], "templates must be registered");
  assert.equal(islandHost.getAttribute("data-island-mounted"), "1");
  assert.ok(islandHost.innerHTML.includes("todo.task"),
    "island renders a fresh subtree instead of hydrating SSR nodes");
  assert.ok(islandHost.innerHTML.includes("7"),
    "island state reads the app's reactive generation, not a shadowed value");
  h.app.shellStore.set("generation", 9);
  h.sandbox.jodooSDK.Reactive.flush();
  assert.ok(islandHost.innerHTML.includes("9"),
    "island re-renders when the registry generation changes");
  assert.ok(dom.document.head.querySelectorAll("*").some(
    (el) => el.attributes.href === "/web/assets/web.assets_backend/1234567890abcdef/compiled.css?checksum=abcd1234"),
    "compiled CSS with checksum must be linked");
  assert.equal(h.byId("content").dataset.ssr, "1", "static SSR regions stay in the DOM");
  assert.match(h.html("content"), /Task A/);
  assert.equal(h.calls.some((c) => c.route === "/web/bootstrap"), false);
});

test("app applies field defaults when opening a new record form", async () => {
  const backend = mockBackend();
  backend["/web/dataset/load_views"] = Object.assign({}, backend["/web/dataset/load_views"], {
    fields: {
      name: { type: "char", string: "Name", required: true },
      state: { type: "selection", string: "Status", selection: ["todo", "done"], default: "done" }
    }
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-create"]').click();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="state"]').value, "done");
});

test("required field validation marks the invalid control and clears on input", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const createsBefore = h.calls.filter((c) => c.body && c.body.method === "create").length;
  h.byId("search-bar").querySelector('[data-action="cp-create"]').click();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  const wrap = h.byId("content").querySelector('[data-field-wrap="name"]');
  assert.ok(wrap && wrap.classList.contains("o_field_invalid"),
    "missing required field must be marked at the field level");
  const input = wrap.querySelector('[name="name"]');
  assert.equal(input.getAttribute("aria-invalid"), "true");
  assert.equal(h.calls.filter((c) => c.body && c.body.method === "create").length, createsBefore,
    "invalid required field must not be sent to the backend");
  assert.match(h.html("notifications"), /is required/);
  input.value = "Valid task";
  input.fireInput();
  await h.settle();
  assert.equal(input.getAttribute("aria-invalid"), null, "field error clears when the value is entered");
  assert.equal(wrap.classList.contains("o_field_invalid"), false);
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.equal(h.calls.filter((c) => c.body && c.body.method === "create").length, createsBefore + 1);
});

test("saving a newly created inline form returns to the list view", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-create"]').click();
  await h.settle();
  assert.ok(h.byId("content").querySelector(".o_form_sheet_bg"));
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Fresh Inline Task";
  name.fireInput();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.equal(h.byId("content").querySelector(".o_form_sheet_bg"), null,
    "inline form closes after creating the record");
  assert.match(h.html("content"), /o_list_view/);
  const created = h.calls.filter((c) => c.body && c.body.method === "create");
  assert.equal(created.length, 1);
  assert.equal(created[0].body.args[0].name, "Fresh Inline Task");
});

test("deep link to a menu without an action informs the user and highlights the section", async () => {
  const backend = mockBackend({
    "/web/bootstrap": {
      generation: 3,
      menus: {
        root: { children: [77] },
        77: { id: 77, name: "Technical", children: [1] },
        1: { id: 1, name: "Settings", children: [] }
      },
      apps: [{ id: "77", name: "Technical", menuId: 77 }]
    }
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=77" } });
  await h.settle();
  assert.equal(h.app.state.activeMenuId, "77");
  assert.equal(h.app.state.breadcrumbs.length, 0, "no action must be opened for a section menu");
  assert.match(h.html("notifications"), /has no direct action/);
  assert.equal(h.calls.some((c) => c.route === "/web/action/load"), false);
});

test("Odoo-consistent shell chrome renders navbar, app drawer, sections, facets and view sheets", async () => {
  const backend = mockBackend();
  backend["/web/dataset/load_views"] = Object.assign({}, backend["/web/dataset/load_views"], {
    views: Object.assign({}, backend["/web/dataset/load_views"].views, {
      kanban: { arch: "<kanban/>", ir: { tag: "kanban", attrs: {} } }
    })
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  const doc = h.document;
  assert.ok(doc.querySelector(".o_main_navbar .o_app_switcher_dots"));
  assert.ok(!doc.querySelector("#crumb") && !doc.querySelector("#navbar-breadcrumbs"));
  const navbarOrder = doc.querySelector(".o_main_navbar").children.map((el) => el.id);
  assert.ok(navbarOrder.indexOf("apps-toggle") < navbarOrder.indexOf("nav"),
    "the Home Menu switcher must precede menu sections");
  assert.ok(navbarOrder.indexOf("menu-brand") > navbarOrder.indexOf("apps-toggle")
    && navbarOrder.indexOf("menu-brand") < navbarOrder.indexOf("nav"),
    "the active application brand must sit between the app switcher and menu sections");
  assert.equal(h.byId("menu-brand").hidden, true,
    "Home hides the navbar application brand");
  assert.ok(doc.querySelector("#apps.o_app_drawer"));
  assert.ok(doc.querySelector("#apps input.o_app_drawer_search"));
  assert.ok(doc.querySelector(".o_main_navbar > #nav.o_menu_sections_list"));
  assert.equal(doc.querySelector("#sidebar"), null, "app menu must live in the navbar, not a sidebar");
  assert.ok(doc.querySelector("#search-bar.o_control_panel"));
  assert.ok(doc.querySelector("#view-switcher.o_view_switcher"));
  assert.ok(doc.querySelector("#modal.o_dialog"));
  assert.match(h.html("apps"), /o_app_icon/);
  assert.match(h.html("nav"), /o_menu_section/);

  assert.ok(doc.querySelector(".o_web_client.o_app_drawer_open"));
  assert.ok(doc.body.classList.contains("o_home_menu"), "Home is a distinct shell state");
  assert.equal(h.byId("apps").getAttribute("aria-label"), "Home");
  assert.equal(h.byId("apps-toggle").getAttribute("title"), "Home Menu");
  assert.ok(doc.querySelector(".o_menu_systray #systray"),
    "Home keeps the systray while hiding navbar menus");
  assert.equal(h.byId("apps-toggle").getAttribute("aria-expanded"), "true");
  assert.equal(h.byId("apps-toggle").getAttribute("data-hotkey"), "h");
  assert.equal(h.byId("crumb"), null, "navbar must omit the redundant app title");
  h.byId("apps-toggle").click();
  assert.equal(doc.querySelector(".o_web_client.o_app_drawer_open"), null,
    "Home Menu toggle closes the app drawer like Odoo CE");
  assert.equal(doc.body.classList.contains("o_home_menu"), false);
  h.byId("apps-toggle").click();
  assert.ok(doc.querySelector(".o_web_client.o_app_drawer_open"));
  assert.ok(doc.body.classList.contains("o_home_menu"));
  assert.equal(h.byId("apps-toggle").getAttribute("aria-expanded"), "true");
  assert.equal(h.byId("apps").querySelector("button[data-menu]"), null,
    "app switcher must open the app drawer without popping up the app menu");
  assert.ok(doc.querySelector(".o_main_navbar > #nav.o_menu_sections_list"));
  h.openApp();
  await h.settle();
  assert.equal(doc.querySelector(".o_web_client.o_app_drawer_open"), null);
  assert.equal(h.byId("apps-toggle").getAttribute("aria-expanded"), "false");
  assert.equal(h.byId("crumb"), null,
    "navbar must omit the redundant submenu breadcrumb");
  assert.equal(h.byId("menu-brand").hidden, false,
    "entering an application shows the current app in the navbar");
  assert.equal(h.byId("menu-brand").textContent.trim(), "Todo");
  assert.ok(h.byId("nav").querySelector('button[data-menu="1"].active[aria-current="page"]'),
    "active menu section must be marked like Odoo");
  assert.equal(h.byId("search-bar").contains(h.byId("view-switcher")), true,
    "view switcher must live inside the control panel");
  assert.match(h.html("view-switcher"), /o_view_switcher_button active/);
  assert.equal(h.html("search-bar").includes('id="search-apply"'), false,
    "live search must not render a redundant Search button");
  assert.match(h.html("search-bar"), /data-action="cp-create"/);
  assert.match(h.html("search-bar"), /data-action="cp-edit"/);
  assert.match(h.html("search-bar"), /o_favorites_menu/);
  assert.match(h.html("search-bar"), /o_searchview_facets/);
  assert.match(h.html("search-bar"), /o_dropdown_menu/);
  assert.match(h.html("content"), /o_list_view/);
  assert.match(h.html("content"), /o_list_table/);
  assert.match(h.html("content"), /o_data_row/);
  assert.match(h.html("content"), /o_list_record_selector/);
  assert.match(h.html("content"), /o_list_record_actions/);

  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, true);
  assert.equal(h.html("modal"), "");
  assert.match(h.html("content"), /o_form_view o_form_readonly/);
  assert.match(h.html("content"), /o_form_sheet_bg/);
  assert.match(h.html("content"), /o_form_sheet_title/);
  assert.match(h.html("content"), /o_form_statusbar/);
  assert.match(h.html("content"), /o_statusbar_pill/);
  assert.equal(h.html("content").includes('data-action="save"'), false,
    "inline form statusbar does not duplicate control panel Save/Discard");
  assert.match(h.html("search-bar"), /data-action="cp-edit"/);
  assert.equal(h.html("search-bar").includes("o_control_panel_pager_value"), false,
    "pager is hidden while the inline form sheet is active");
  assert.equal(h.html("search-bar").includes("o_searchview_facets"), false,
    "search view is hidden while the inline form sheet is active");
  assert.equal(h.html("search-bar").includes("o_favorites_menu"), false,
    "search filters and favorites are hidden while the inline form sheet is active");
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  assert.match(h.html("content"), /o_form_view o_form_editable/);
  assert.equal(h.byId("content").querySelector('[name="state"]').disabled, false);
  h.byId("content").querySelector('.o_statusbar_pill[data-value="done"]').click();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="state"]').value, "done");
  const header = h.byId("content").querySelector(".o_form_statusbar");
  assert.ok(header.children[0].classList.contains("o_statusbar_buttons")
    && header.children[1].classList.contains("o_statusbar_status"),
    "statusbar click must keep buttons left and status pills right");
  assert.ok(header.querySelector(".o_statusbar_status").querySelectorAll("button").length > 0,
    "statusbar click must keep status pills right");
  h.byId("search-bar").querySelector('[data-action="cp-discard"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_list_view/);
  assert.match(h.html("search-bar"), /o_searchview_facets/,
    "search view returns after leaving the form sheet");

  h.byId("view-switcher").querySelector('[data-view="kanban"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_kanban_view/);
  assert.match(h.html("content"), /o_kanban_card/);
  assert.match(h.html("search-bar"), /o_searchview_facets/);
  assert.ok(h.byId("view-switcher").querySelector('[data-view="form"]'));
  h.byId("view-switcher").querySelector('[data-view="form"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_form_view/);
  assert.equal(h.html("search-bar").includes("o_searchview_facets"), false,
    "search view is hidden in form view mode");
});

test("control panel derives Odoo-style filters and group-bys from field metadata", async () => {
  const backend = mockBackend();
  backend["/web/dataset/load_views"] = Object.assign({}, backend["/web/dataset/load_views"], {
    views: Object.assign({}, backend["/web/dataset/load_views"].views, {
      search: { arch: '<search><field name="name"/><field name="state"/></search>',
        ir: { tag: "search", attrs: {}, children: [
          { tag: "field", attrs: { name: "name" } },
          { tag: "field", attrs: { name: "state" } }
        ] } }
    })
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  const filters = h.byId("search-bar").querySelectorAll('[data-action="filter"]');
  assert.equal(filters.length, 2);
  assert.equal(filters[0].dataset.filter, "filter_state_todo");
  const groups = h.byId("search-bar").querySelectorAll('[data-action="group-by"]');
  assert.equal(groups.length, 1);
  assert.equal(groups[0].dataset.value, "state");
  filters[0].click();
  await h.settle();
  assert.match(h.html("search-bar"), /o_searchview_facet/);
  assert.equal(h.app.search.domain[0][0], "state");
});

test("Group By menu renders each group-by option once without a duplicate group-by2 section", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const menu = h.byId("search-bar").querySelector(".o_group_by_menu");
  assert.ok(menu, "search bar exposes the Group By menu");
  const buttons = menu.querySelectorAll('[data-action="group-by"]');
  assert.equal(buttons.length, 1);
  assert.equal(buttons[0].dataset.value, "state");
  assert.equal(menu.querySelectorAll('[data-action="group-by2"]').length, 0,
    "Group By must not repeat options in a second group-by2 block");
  assert.equal(menu.querySelectorAll(".o_dropdown_divider").length, 1,
    "only the divider before Add custom group by is rendered");
  assert.ok(menu.querySelector('[data-action="add-custom-group-by"]'));
});

test("Add custom filter dialog validates input, applies a domain leaf and removes its facet", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const modal = h.byId("modal");
  h.byId("search-bar").querySelector('.o_filters_menu [data-action="add-custom-filter"]').click();
  assert.equal(modal.hidden, false);
  assert.equal(modal.querySelector('[data-action="custom-filter-apply"]').textContent, "Add");
  const field = modal.querySelector('select[name="field"]');
  const operator = modal.querySelector('select[name="operator"]');
  const value = () => modal.querySelector('[name="value"]');
  assert.deepEqual(Array.from(field.querySelectorAll("option"), (o) => o.value), ["name", "state"]);
  const optionByValue = (select, val) => Array.from(select.querySelectorAll("option"))
    .find((o) => o.value === val);
  assert.equal(optionByValue(operator, "ilike").textContent, "contains");
  assert.equal(optionByValue(operator, "not ilike").textContent, "does not contain");

  field.value = "state";
  field.fireChange();
  assert.deepEqual(Array.from(operator.querySelectorAll("option"), (o) => o.value),
    ["=", "!=", "in", "not in"]);
  operator.value = "in";
  operator.fireChange();
  assert.equal(value().tagName, "INPUT", "list operators accept comma-separated text values");
  value().value = "Invalid Status";
  value().fireInput();
  modal.querySelector('[data-action="custom-filter-apply"]').click();
  assert.equal(modal.hidden, false, "invalid custom filter value keeps the dialog open");
  assert.match(h.html("notifications"), /Invalid custom filter value/);

  operator.value = "=";
  operator.fireChange();
  assert.equal(value().tagName, "SELECT", "selection fields expose choice values");
  assert.deepEqual(Array.from(value().querySelectorAll("option"), (o) => o.value),
    ["", "todo", "done"]);
  assert.deepEqual(Array.from(value().querySelectorAll("option"), (o) => o.textContent),
    ["Select a value", "Todo", "Done"]);
  value().value = "done";
  value().fireChange();
  modal.querySelector('[data-action="custom-filter-apply"]').click();
  await h.settle();
  assert.equal(modal.hidden, true);
  assert.equal(JSON.stringify(h.app.search.extraDomain), JSON.stringify([["state", "=", "done"]]));
  assert.match(h.html("search-bar"), /Status = Done/);
  const read = h.calls.filter((c) => c.route === "/web/dataset/search_read").pop();
  const readDomain = read && (read.params && read.params.domain || read.body && read.body.domain);
  assert.ok(readDomain && String(readDomain).includes('"state","=","done"'));
  const facet = h.byId("search-bar").querySelector('[data-action="remove-custom-filter"]');
  assert.ok(facet);
  facet.click();
  await h.settle();
  assert.equal(JSON.stringify(h.app.search.extraDomain), "[]");
  assert.equal(h.byId("search-bar").querySelector('[data-action="remove-custom-filter"]'), null);
});

test("Add custom group by dialog adds a menu entry, facet and active grouping", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const modal = h.byId("modal");
  h.byId("search-bar").querySelector('.o_group_by_menu [data-action="add-custom-group-by"]').click();
  assert.equal(modal.hidden, false);
  assert.equal(modal.querySelector('[data-action="custom-groupby-apply"]').textContent, "Apply");
  const field = modal.querySelector('select[name="groupby"]');
  assert.deepEqual(Array.from(field.querySelectorAll("option"), (o) => o.value), ["name", "state"]);
  field.value = "name";
  field.fireChange();
  modal.querySelector('[data-action="custom-groupby-apply"]').click();
  await h.settle();
  assert.equal(modal.hidden, true);
  assert.equal(h.app.search.groupby, "name");
  const menu = h.byId("search-bar").querySelector(".o_group_by_menu");
  assert.equal(menu.querySelectorAll('[data-action="group-by"][data-value="name"]').length, 1);
  assert.ok(menu.querySelector('[data-action="group-by"][data-value="name"].active'));
  assert.match(h.html("search-bar"), /<span class="o_facet_label">Group By<\/span><span class="o_facet_value">Name<\/span>/);
  assert.ok(h.calls.some((c) => c.route === "/web/dataset/read_group"));
});

test("app routes actions through the action container, control panel and cog menu", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const { actionContainer, controlPanel, cog, runtime } = h.app;
  assert.ok(actionContainer && controlPanel && cog);
  h.openApp();
  await h.settle();
  assert.equal(h.app.state.model, "todo.task");
  assert.equal(actionContainer.current().viewType, "list");
  assert.match(h.html("search-bar"), /o_control_panel_main/);
  assert.match(h.html("search-bar"), /o_control_panel_breadcrumb/);
  assert.match(h.html("search-bar"), /o_control_panel_pager/);
  assert.match(h.html("search-bar"), /o_cog_button/);
  assert.equal(controlPanel.children.length, 3, "control panel composes cog, search and view switcher");

  const calls = [];
  runtime.cogRegistry.add("custom:smoke", { label: "Smoke", sequence: 80,
    run(ctx) { calls.push(ctx.ids); } });
  controlPanel.render();
  const cb = h.byId("content").querySelector('input[data-id="1"]');
  cb.checked = true;
  cb.fireChange();
  h.byId("search-bar").querySelector('[data-item="custom:smoke"]').click();
  assert.deepEqual(Array.from(calls, (ids) => Array.from(ids)), [[1]]);

  h.byId("search-bar").querySelector('[data-item="duplicate"]').click();
  await h.settle();
  const dupes = h.calls.filter((c) => c.route.startsWith("/web/dataset/call_kw/")
    && c.body.method === "copy");
  assert.equal(dupes.length, 1);
  assert.deepEqual(dupes[0].body.args[0], [1]);

  actionContainer.switchView("form");
  await h.settle();
  assert.equal(actionContainer.current().viewType, "form");
  actionContainer.close();
  assert.equal(actionContainer.current(), null);
  assert.equal(h.html("content").includes("o_list_view"), false);
});

test("select-then-act gates control panel edit and cog without a duplicate list toolbar", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const content = h.byId("content");
  assert.equal(content.querySelector(".o_list_buttons"), null,
    "record actions live in the control panel, not a second list toolbar");
  assert.equal(content.querySelectorAll(".o_pager").length, 0,
    "paging is owned by the control panel");
  const editDisabled = () => h.byId("search-bar")
    .querySelector('[data-action="cp-edit"]').disabled;
  assert.equal(editDisabled(), true, "Edit requires one selected record");
  assert.equal(h.html("search-bar").includes('data-item="print"'), false);
  assert.equal(h.html("search-bar").includes('data-item="export"'), false);

  const first = content.querySelector('input[data-id="1"]');
  first.checked = true;
  first.fireChange();
  assert.equal(editDisabled(), false);
  assert.equal(content.querySelector('tr[data-id="1"]').classList.contains("selected"), true);
  assert.match(h.html("search-bar"), /data-item="print"/);
  assert.match(h.html("search-bar"), /data-item="export"/);

  const second = content.querySelector('input[data-id="2"]');
  second.checked = true;
  second.fireChange();
  assert.equal(editDisabled(), true, "Edit requires exactly one selected record");
  assert.match(h.html("search-bar"), /o_cog_selection_count/);

  first.checked = false;
  first.fireChange();
  const downloads = [];
  h.app.bus.on("download", (file) => downloads.push(file));
  h.byId("search-bar").querySelector('[data-item="export"]').click();
  assert.equal(downloads.length, 1);
  assert.match(downloads[0].content, /"Task B"/);
  assert.equal(downloads[0].content.includes('"Task A"'), false,
    "CSV export must contain only the selected records");
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  await h.settle();
  assert.ok(content.querySelector(".o_form_view.o_form_editable"),
    "choosing Edit from the list opens the inline form editable");
  assert.ok(h.byId("search-bar").querySelector('[data-action="cp-save"]'),
    "edit mode exposes Save in the control panel");
});

test("cog Delete asks for confirmation before unlinking records", async () => {
  const backend = mockBackend();
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  const first = h.byId("content").querySelector('input[data-id="1"]');
  first.checked = true;
  first.fireChange();
  assert.ok(h.byId("search-bar").querySelector('[data-item="unlink"]'));
  h.byId("search-bar").querySelector('[data-item="unlink"]').click();
  assert.equal(h.byId("modal").hidden, false, "Delete must open a confirmation dialog");
  assert.match(h.html("modal"), /Delete 1 record/);
  assert.equal(h.calls.filter((c) => c.body && c.body.method === "unlink").length, 0,
    "no unlink RPC before confirmation");
  h.byId("modal").querySelector('[data-delete="cancel"]').click();
  assert.equal(h.byId("modal").hidden, true);
  assert.equal(h.calls.filter((c) => c.body && c.body.method === "unlink").length, 0,
    "Cancel must not unlink");
  h.byId("search-bar").querySelector('[data-item="unlink"]').click();
  h.byId("modal").querySelector('[data-delete="confirm"]').click();
  await h.settle();
  const unlinks = h.calls.filter((c) => c.body && c.body.method === "unlink");
  assert.equal(unlinks.length, 1, "Confirm must unlink once");
  assert.deepEqual(unlinks[0].body.args[0], [1]);
});

test("computed fields are read-only and react to onchange", async () => {
  const backend = mockBackend();
  const views = backend["/web/dataset/load_views"];
  const form = views.views.form;
  form.arch = '<form><group><field name="name"/><field name="summary"/></group></form>';
  form.ir.children[0].children.push({ tag: "field", attrs: { name: "summary" } });
  views.fields.summary = {
    type: "char", string: "Summary", compute: true, store: true,
    readonly: true, depends: ["name"]
  };
  backend["/web/dataset/search_read"] = (entry) => ({
    records: [{ id: 1, name: "Task A", summary: "Task A (computed)" }], total: 1, generation: 3
  });
  const baseCallKw = backend["/web/dataset/call_kw"];
  backend["/web/dataset/call_kw"] = (entry) => {
    if (entry.body.method === "onchange") return {
      result: { value: { summary: entry.body.args[1].name + " (computed)" }, warning: null }, generation: 3
    };
    return baseCallKw(entry);
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  const computed = h.byId("content").querySelector('[name="summary"]');
  assert.ok(computed, "computed field must be rendered in the form");
  assert.equal(computed.disabled, true, "computed field must be read-only");
  assert.equal(computed.value, "Task A (computed)");
  const name = h.byId("content").querySelector('[name="name"]');
  name.value = "Renamed";
  name.fireInput();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="summary"]').value, "Renamed (computed)");
  assert.equal(h.byId("content").querySelector('[name="summary"]').disabled, true,
    "computed field must stay read-only after onchange");
});

test("form save displays backend-computed values returned by search_read", async () => {
  const backend = mockBackend();
  const views = backend["/web/dataset/load_views"];
  views.views.form.arch = '<form><group><field name="name"/><field name="summary"/></group></form>';
  views.views.form.ir.children[0].children.push({ tag: "field", attrs: { name: "summary" } });
  views.fields.summary = {
    type: "char", string: "Summary", compute: true, store: true,
    readonly: true, depends: ["name"]
  };
  let name = "Task A";
  backend["/web/dataset/search_read"] = (entry) => ({
    records: [{ id: 1, name, summary: name + " (server)" }], total: 1, generation: 3
  });
  backend["/web/dataset/call_kw"] = (entry) => {
    if (entry.body.method === "onchange") return {
      result: { value: { summary: "Stale Preview" } }, warning: null, generation: 3
    };
    if (entry.body.method === "write") name = entry.body.args[1].name;
    return { result: true, generation: 3 };
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  const input = h.byId("content").querySelector('[name="name"]');
  assert.equal(input.disabled, true, "inline form opens readonly before Edit is chosen");
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const editable = h.byId("content").querySelector('[name="name"]');
  editable.value = "Saved";
  editable.fireInput();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="summary"]').value, "Stale Preview");
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  const writes = h.calls.filter((c) => c.route.startsWith("/web/dataset/call_kw/")
    && c.body.method === "write");
  assert.equal(writes.length, 1);
  assert.equal(writes[0].body.args[1].summary, undefined, "computed fields are not written back");
  const computedReads = h.calls.filter((c) => c.route === "/web/dataset/search_read"
    && String(c.params.fields || "") === "summary");
  assert.equal(computedReads.length, 1, "save must read backend-computed values back");
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  assert.equal(h.byId("content").querySelector('[name="summary"]').value, "Saved (server)",
    "form must display the backend-computed value");
});

test("My Profile menu opens and saves the current user's profile", async () => {
  const backend = mockBackend();
  let profile = {
    uid: 1, id: 1, name: "Administrator", login: "admin", email: "admin@example.com",
    phone: "", company_id: 1, lang: "en_US", tz: "UTC",
    arch: '<form><group><field name="name"/><field name="email"/></group></form>',
    fields: {
      name: { type: "char", string: "Name", required: true },
      email: { type: "char", string: "Email" }
    }
  };
  backend["/web/profile"] = (entry) => {
    if (entry.method === "POST") {
      profile = Object.assign({}, profile, entry.body.values || {});
      return Object.assign({ generation: 3 }, profile);
    }
    return profile;
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  const trigger = h.byId("user-menu").querySelector('[data-action="my-profile"]');
  assert.ok(trigger, "navbar user menu must expose My Profile");
  trigger.click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, false);
  const name = h.byId("modal").querySelector('[name="name"]');
  assert.equal(name.value, "Administrator");
  name.value = "Admin Profile";
  name.fireInput();
  h.byId("modal").querySelector('[data-action="save"]').click();
  await h.settle();
  const posts = h.calls.filter((c) => c.route === "/web/profile" && c.method === "POST");
  assert.equal(posts.length, 1);
  assert.equal(posts[0].body.values.name, "Admin Profile");
  assert.equal(h.byId("user-name").textContent, "Admin Profile",
    "saving a profile refreshes the navbar user name");
  assert.equal(h.byId("user-avatar-initial").textContent, "A",
    "saving a profile refreshes the avatar initial");
  assert.equal(h.calls.some((c) => c.route.startsWith("/web/dataset/call_kw/")
    && c.body.method === "onchange"), false,
    "profile form must not invoke model onchange RPCs");
});

test("My Profile save omits disabled fields and surfaces server errors", async () => {
  const backend = mockBackend();
  const editable = new Set(["name", "email", "phone", "lang", "tz", "function", "signature"]);
  let failNext = false;
  backend["/web/profile"] = (entry) => {
    if (entry.method === "POST") {
      for (const key of Object.keys(entry.body.values || {}))
        if (!editable.has(key)) return { error: "profile field not allowed: " + key };
      if (failNext) return { error: "profile save rejected by server" };
      return { ok: true };
    }
    return {
      uid: 1, id: 1, name: "Administrator", login: "admin", email: "", phone: "",
      company_id: "", lang: "en_US", tz: "UTC", function: "",
      arch: '<form><group><field name="name"/><field name="login"/>'
        + '<field name="company_id"/><field name="function"/></group></form>',
      fields: {
        name: { type: "char", string: "Name", required: true },
        login: { type: "char", string: "Login", readonly: true },
        company_id: { type: "many2one", string: "Company", readonly: true },
        function: { type: "char", string: "Job Position" }
      }
    };
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.byId("user-menu").querySelector('[data-action="my-profile"]').click();
  await h.settle();
  const job = h.byId("modal").querySelector('[name="function"]');
  assert.ok(job);
  job.value = "QA Lead";
  job.fireInput();
  h.byId("modal").querySelector('[data-action="save"]').click();
  await h.settle();
  const posts = h.calls.filter((c) => c.route === "/web/profile" && c.method === "POST");
  assert.equal(posts.length, 1);
  assert.equal(posts[0].body.values["function"], "QA Lead");
  assert.equal(posts[0].body.values.company_id, undefined, "disabled company_id must not be posted");
  assert.equal(posts[0].body.values.login, undefined, "readonly login must not be posted");
  failNext = true;
  job.value = "Another Role";
  job.fireInput();
  h.byId("modal").querySelector('[data-action="save"]').click();
  await h.settle();
  assert.match(h.html("notifications"), /profile save rejected by server/,
    "profile save errors must be visible to the user");
});

test("view switching excludes the search view", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const modes = Array.from(h.byId("view-switcher").querySelectorAll("[data-view]"))
    .map((el) => el.dataset.view);
  assert.equal(modes.includes("search"), false, "search must not be a switchable main view");
  assert.ok(modes.includes("list") && modes.includes("form"));
  assert.ok(h.byId("search-bar").querySelectorAll('[data-action="filter"]').length > 0,
    "search view must still configure control panel filters");
  const before = h.app.state.viewType;
  h.app.actionContainer.switchView("search");
  await h.settle();
  assert.equal(h.app.state.viewType, before, "switching to search must be rejected");
  assert.equal(h.app.viewBuilder.current() && h.app.viewBuilder.current().viewType, before);
});

test("navigating from an inline form sheet to another action clears inline form state", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  assert.equal(h.app.actionContainer.inlineForm, true);
  h.app.actionContainer.openView("todo.project", "list,form");
  await h.settle();
  assert.equal(h.app.actionContainer.inlineForm, false);
  assert.equal(h.byId("content").classList.contains("o_form_sheet_container"), false);
  assert.match(h.html("content"), /o_list_view/);
});

test("openView honours the first requested view_mode instead of always preferring list", async () => {
  const backend = mockBackend();
  const loaded = backend["/web/dataset/load_views"];
  backend["/web/dataset/load_views"] = {
    views: Object.assign({
      kanban: { arch: '<kanban default_group_by="state"><field name="name"/>'
        + '<field name="state"/></kanban>' }
    }, loaded.views),
    fields: loaded.fields,
    generation: 3
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.equal(h.app.state.viewType, "list", "a list-first action still opens the list");
  h.app.actionContainer.openView("todo.task", "kanban,list,form");
  await h.settle();
  assert.equal(h.app.state.viewType, "kanban", "the first requested view_mode wins");
  assert.match(h.html("content"), /o_kanban_view/);
});

test("a deep link honours the linked action view_mode instead of a hardcoded view order", async () => {
  const backend = mockBackend();
  const loaded = backend["/web/dataset/load_views"];
  backend["/web/dataset/load_views"] = {
    views: Object.assign({
      kanban: { arch: '<kanban default_group_by="state"><field name="name"/>'
        + '<field name="state"/></kanban>' }
    }, loaded.views),
    fields: loaded.fields,
    generation: 3
  };
  backend["/web/action/load"] = {
    type: "ir.actions.act_window", name: "Task Board", res_model: "todo.task",
    view_mode: "kanban,list,form"
  };
  const h = createHarness({ handlers: backend,
    location: { hash: "#action=todo.action_todo_board&model=todo.task" } });
  await h.settle();
  assert.equal(h.app.state.viewType, "kanban",
    "the deep-linked action opens its first view_mode");
  assert.match(h.html("content"), /o_kanban_view/);
});

test("a numeric action deep link loads by action_id instead of xmlid", async () => {
  const backend = mockBackend();
  const loaded = backend["/web/dataset/load_views"];
  backend["/web/dataset/load_views"] = {
    views: Object.assign({
      kanban: { arch: '<kanban default_group_by="state"><field name="name"/>'
        + '<field name="state"/></kanban>' }
    }, loaded.views),
    fields: loaded.fields,
    generation: 3
  };
  backend["/web/action/load"] = (entry) => {
    if (entry.params.xmlid) return { error: "external ID not found: " + entry.params.xmlid };
    return { type: "ir.actions.act_window", id: 37, name: "Task Board",
      res_model: "todo.task", view_mode: "kanban,list,form" };
  };
  const h = createHarness({ handlers: backend,
    location: { hash: "#action=37&model=todo.task&view=kanban" } });
  await h.settle();
  const loads = h.calls.filter((c) => c.route === "/web/action/load");
  assert.ok(loads.length > 0, "the numeric action hash must load the action");
  assert.equal(loads[0].params.action_id, "37");
  assert.equal(loads[0].params.xmlid, undefined, "a numeric id is not an external xmlid");
  assert.equal(h.app.state.actionName, "Task Board");
  assert.match(h.html("content"), /o_kanban_view/);
});

test("control panel create/edit and save/discard follow the form mode and favorites persist", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const panel = () => h.byId("search-bar");
  assert.equal(panel().querySelector('[data-action="cp-save"]'), null);
  assert.equal(panel().querySelector('[data-action="cp-discard"]'), null);
  panel().querySelector('[data-action="cp-create"]').click();
  await h.settle();
  assert.equal(h.byId("modal").hidden, true);
  assert.match(h.html("content"), /o_form_sheet_bg/);
  assert.ok(panel().querySelector('[data-action="cp-save"]'));
  assert.ok(panel().querySelector('[data-action="cp-discard"]'));
  assert.equal(panel().querySelector('[data-action="cp-edit"]'), null);
  panel().querySelector('[data-action="cp-discard"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_list_view/);
  assert.ok(panel().querySelector('[data-action="cp-create"]'));
  assert.ok(panel().querySelector('[data-action="cp-edit"]'));

  panel().querySelector('[data-action="filter"][data-filter="todo"]').click();
  await h.settle();
  panel().querySelector(".o_favorite_name").value = "Todo only";
  panel().querySelector('[data-action="favorite-save"]').click();
  await h.settle();
  const favorites = h.app.search.favorites.filter((f) => !f.arch);
  assert.equal(favorites.length, 1);
  assert.equal(favorites[0].name, "Todo only");
  assert.deepEqual(Array.from(favorites[0].state.filters), ["todo"]);
  h.app.search.reset();
  panel().querySelector('[data-action="favorite"]').click();
  await h.settle();
  assert.deepEqual(Array.from(h.app.search.activeFilters), ["todo"]);
  assert.ok(panel().querySelector('[data-action="favorite-remove"]'));
});

test("Hostile menu, record and notification strings render as escaped text only", async () => {
  const payload = "</script><img src=x onerror=alert(1)>";
  const backend = mockBackend({
    "/web/bootstrap": {
      menus: {
        root: { children: [1] },
        1: { id: 1, name: payload, action_model: "ir.actions.act_window", action_id: 10, children: [] }
      },
      apps: [{ id: "1", name: payload, menuId: 1 }],
      assets: [],
      generation: 3
    },
    "/web/dataset/search_read": {
      records: [{ id: 1, name: payload, state: "todo" }],
      total: 1,
      generation: 3
    }
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  const baseline = Object.fromEntries(["nav", "content", "notifications", "apps"]
    .map((region) => [region, h.byId(region).querySelectorAll("img").length]));
  h.app.notify(payload, "warn");
  await h.settle();
  for (const region of ["nav", "content", "notifications", "apps"]) {
    const el = h.byId(region);
    assert.equal(el.querySelectorAll("img").length, baseline[region],
      region + " must not inject elements from untrusted text");
    assert.equal(el.querySelectorAll("script").length, 0,
      region + " must not inject script elements from untrusted text");
    assert.ok(el.textContent.includes(payload),
      region + " must render hostile text literally, not as markup");
  }
});

test("JWC-LAYOUT-004 app boot publishes viewport mode and pointer modality", async () => {
  const wide = createHarness({ handlers: mockBackend() });
  await wide.settle();
  assert.equal(wide.document.documentElement.getAttribute("data-viewport"), "wide");
  assert.equal(wide.document.documentElement.getAttribute("data-pointer"), null);
  const compact = createHarness({
    handlers: mockBackend(),
    onBeforeApp: (sandbox) => {
      sandbox.innerWidth = 360;
      sandbox.matchMedia = (query) => ({
        matches: query === "(pointer: coarse)",
        addEventListener() {},
        removeEventListener() {}
      });
    }
  });
  await compact.settle();
  assert.equal(compact.document.documentElement.getAttribute("data-viewport"), "compact");
  assert.equal(compact.document.documentElement.getAttribute("data-pointer"), "coarse");
});

test("form pager steps through the current search results without showing the search view", async () => {
  const rows = [
    { id: 1, name: "Task A", state: "todo" },
    { id: 2, name: "Task B", state: "done" },
    { id: 3, name: "Task C", state: "todo" }
  ];
  const backend = mockBackend({
    "/web/dataset/search_read": (entry) => {
      const body = entry.body || {};
      const offset = Number(body.offset) || 0;
      const limit = Number(body.limit) || rows.length;
      return { records: rows.slice(offset, offset + limit), total: rows.length, generation: 3 };
    }
  });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.match(h.html("content"), /Task C/);
  h.byId("content").querySelector('tr[data-action="edit"][data-id="2"]').click();
  await h.settle();
  assert.match(h.html("content"), /o_form_view/);
  assert.equal(h.byId("search-bar").querySelector(".o_pager_value").textContent.trim(), "2 / 3");
  assert.equal(h.byId("search-bar").querySelector('[data-action="cp-page-prev"]').disabled, false);
  h.byId("search-bar").querySelector('[data-action="cp-page-next"]').click();
  await h.settle();
  assert.match(h.html("content"), /Task C/);
  assert.equal(h.byId("search-bar").querySelector(".o_pager_value").textContent.trim(), "3 / 3");
  assert.equal(h.byId("search-bar").querySelector('[data-action="cp-page-next"]').disabled, true);
  h.byId("search-bar").querySelector('[data-action="cp-page-prev"]').click();
  await h.settle();
  assert.match(h.html("content"), /Task B/);
  assert.equal(h.html("search-bar").includes("o_searchview_facets"), false,
    "search view stays hidden while stepping through form records");
});

test("notification badge tracks plugin alerts and model-only hash clears stale menu context", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.equal(String(h.app.state.activeMenuId), "1");
  const close = h.app.notification.add("Plugin alert", { type: "info", autocloseDelay: 0 });
  assert.equal(h.byId("notification-count").textContent, "1");
  close();
  assert.equal(h.byId("notification-count").textContent, "0");

  h.sandbox.location.hash = "#model=todo.task&view=list";
  h.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.app.state.activeMenuId, null,
    "a model-only deep link must not keep the previous menu id");
  assert.equal(h.app.state.activeApp, null,
    "a model-only deep link must not keep the previous application");
  assert.equal(h.sandbox.location.hash.includes("menu_id="), false,
    "encodeHash must not reintroduce a stale menu_id");
});

test("§10.4 search URL sharing applies domain and reports malformed parameters", async () => {
  const domain = encodeURIComponent('[["state","=","done"]]');
  const h = createHarness({
    location: { hash: "model=todo.task&domain=" + domain + "&groupby=state" },
    handlers: mockBackend()
  });
  await h.settle();
  assert.equal(h.app.search.groupby, "state");
  assert.ok(JSON.stringify(h.app.search.domain).includes('"state","=","done"'));
  assert.match(h.html("search-bar"), /data-action="remove-extra-domain"/,
    "a shared domain must be visible as a removable facet");
  assert.ok(h.byId("search-bar").querySelector("#clear-filters"));
  h.byId("search-bar").querySelector('[data-action="remove-extra-domain"]').click();
  await h.settle();
  assert.equal(JSON.stringify(h.app.search.extraDomain), "[]");
  const bad = createHarness({
    location: { hash: "model=todo.task&domain=" + encodeURIComponent("not-a-domain") },
    handlers: mockBackend()
  });
  await bad.settle();
  assert.match(bad.html("notifications"), /malformed/i);
  const unknownGroup = createHarness({
    location: { hash: "model=todo.task&view=list&groupby=nonexistent_field" },
    handlers: mockBackend()
  });
  await unknownGroup.settle();
  assert.equal(unknownGroup.app.search.groupby, null,
    "unknown group-by deep link parameters must be ignored");
  assert.match(unknownGroup.html("notifications"), /shared search filters were ignored/i);
});

test("shared groupby deep link creates a custom group by for a valid non-arch field", async () => {
  const h = createHarness({
    location: { hash: "model=todo.task&view=list&groupby=name" },
    handlers: mockBackend()
  });
  await h.settle();
  assert.equal(h.app.search.groupby, "name");
  assert.ok(h.app.search.spec.groupbys.some((g) => g.name === "name" && g.custom));
  assert.equal(h.html("notifications").includes("Some shared search filters were ignored"), false);
});

test("§10.4.5 app wires state callback recorders, session persistence, export/import and dirty guards", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  await h.app.actions.doAction({ type: "ir.actions.act_window", xmlid: "todo.action_task",
    res_model: "todo.task", name: "Tasks" });
  await h.settle();
  const vsm = h.app.viewState;
  assert.ok(vsm, "app exposes the view state manager");
  for (const name of Array.from(h.sdk.STATE_CALLBACKS))
    assert.ok(vsm.callbacks(name).length > 0, "mounted components register " + name);
  assert.equal(h.sandbox.sessionStorage.getItem("current_lang"), "en_US");
  assert.ok(h.sandbox.sessionStorage.getItem("current_action"));
  assert.ok(h.sandbox.sessionStorage.getItem("current_state"));
  const exported = h.app.actionContainer.exportState();
  assert.ok(exported.global.searchModel, "global state exports the search model");
  assert.ok(typeof exported.global.searchPanel === "string", "global state exports search panel JSON");
  assert.equal(h.app.actionContainer.importState({ resId: 7 }, exported.global).resId, 7);
  const collected = [];
  h.app.bus.emit("CLEAR-UNCOMMITTED-CHANGES", { onCallbacks: (list) => collected.push(list.length) });
  assert.ok(collected[0] > 0, "CLEAR-UNCOMMITTED-CHANGES collects leave callbacks");

  const root = { isDirty: true, saves: [], save(opts) { this.saves.push(opts); } };
  h.app.viewState.beforeVisibilityChange(true, { root: root });
  assert.deepEqual(root.saves.map((s) => s.reload), [false]);
  h.app.viewState.autoSaveDisabled = false;
  h.app.viewBuilder.current().record = { isDirty: true };
  h.sandbox.document.hidden = true;
  h.sandbox.document.dispatch("visibilitychange", {});
  const unload = h.sandbox.document.dispatch("beforeunload", {});
  assert.equal(unload.defaultPrevented, true);
  assert.equal(unload.returnValue, "Unsaved changes");
});

test("§10.4.5 persisted view state is cleared when the session language changes", async () => {
  const h = createHarness({
    handlers: mockBackend(),
    onBeforeApp(sandbox) {
      sandbox.sessionStorage.setItem("current_lang", "fr_FR");
      sandbox.sessionStorage.setItem("current_action", "todo.action");
      sandbox.sessionStorage.setItem("current_state", '{"local":{"resId":7},"global":{}}');
    }
  });
  await h.settle();
  assert.equal(h.sandbox.sessionStorage.getItem("current_state"), null);
  assert.equal(h.sandbox.sessionStorage.getItem("current_action"), null);
  assert.equal(h.sandbox.sessionStorage.getItem("current_lang"), "en_US");
});

test("inline form object buttons reload the record after a successful call", async () => {
  const overrides = mockBackend({
    "/web/dataset/load_views": () => ({
      views: {
        list: { arch: '<list><field name="name"/><field name="state"/></list>',
          ir: { tag: "list", attrs: {}, children: [
            { tag: "field", attrs: { name: "name" } }, { tag: "field", attrs: { name: "state" } }
          ] } },
        form: { arch: '<form><header><button name="action_done" string="Done" type="object"/></header>'
          + '<group><field name="name"/><field name="state"/></group></form>',
          ir: { tag: "form", attrs: {}, children: [
            { tag: "header", attrs: {}, children: [
              { tag: "button", attrs: { name: "action_done", string: "Done", type: "object" } }
            ] },
            { tag: "group", attrs: {}, children: [
              { tag: "field", attrs: { name: "name" } }, { tag: "field", attrs: { name: "state" } }
            ] }
          ] } },
        search: { arch: "<search/>", ir: { tag: "search", attrs: {}, children: [] } }
      },
      fields: {
        name: { type: "char", string: "Name", required: true },
        state: { type: "selection", string: "Status", selection: [["todo", "Todo"], ["done", "Done"]] }
      },
      generation: 3
    }),
    "/web/dataset/call_button/todo.task/action_done": () => false
  });
  const formReads = [];
  const original = overrides["/web/dataset/search_read"];
  overrides["/web/dataset/search_read"] = (entry) => {
    const raw = entry.params && entry.params.domain
      ? entry.params.domain : (entry.body && entry.body.domain ? entry.body.domain : []);
    const domain = typeof raw === "string" ? JSON.parse(raw) : raw;
    if (JSON.stringify(domain).includes('"id","=",1'))
      formReads.push(entry);
    const result = typeof original === "function" ? original(entry) : original;
    return formReads.length > 1
      ? Object.assign({}, result, { records: [{ id: 1, name: "Task A", state: "done" }] })
      : result;
  };
  const h = createHarness({ handlers: overrides });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("content").querySelector('tr[data-action="edit"][data-id="1"]').click();
  await h.settle();
  assert.equal(formReads.length, 1);
  assert.equal(h.app.actionContainer.inlineForm, true);
  h.byId("content").querySelector('[data-object-button="action_done"]').click();
  await h.settle();
  assert.equal(formReads.length, 2,
    "a successful inline form object button must reload the opened record");
  assert.match(h.html("content"), /value="done"/,
    "the reloaded form must display the updated record state");
});

test("direct form actions show Save/Discard and save through the live form", async () => {
  const backend = mockBackend({
    "/web/action/load": () => ({ type: "ir.actions.act_window", name: "General Settings",
      res_model: "res.config.settings", view_mode: "form" })
  });
  const h = createHarness({ handlers: backend,
    location: { hash: "action=base.action_res_config_settings&model=res.config.settings&view=form" } });
  await h.settle();
  assert.match(h.html("content"), /o_form_editable/,
    "a direct form-only action renders an editable form");
  assert.ok(h.byId("search-bar").querySelector('[data-action="cp-save"]'),
    "an editable direct form must offer Save in the control panel");
  assert.ok(h.byId("search-bar").querySelector('[data-action="cp-discard"]'),
    "an editable direct form must offer Discard in the control panel");
  assert.equal(h.byId("search-bar").querySelector('[data-action="cp-create"]'), null,
    "Create must not appear while the sheet is directly editable");
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.equal(h.html("notifications").includes("No active form to save"), false,
    "Save must reach the active form view, not report that no form exists");
  assert.equal(h.calls.some((c) => c.route.startsWith("/web/dataset/call_kw/")), true,
    "Save on a direct form must persist through the dataset");
});

test("saving a new direct form binds the created record instead of creating again", async () => {
  const writes = [];
  let seq = 40;
  const backend = mockBackend({
    "/web/action/load": () => ({ type: "ir.actions.act_window", name: "General Settings",
      res_model: "res.config.settings", view_mode: "form" }),
    "/web/dataset/search_read": (entry) => {
      const payload = Object.assign({}, entry.params || {}, entry.body || {});
      let domain = payload.domain || [];
      if (typeof domain === "string") {
        try { domain = JSON.parse(domain); } catch (e) { domain = []; }
      }
      const idLeaf = Array.isArray(domain) && domain.find((t) =>
        Array.isArray(t) && t[0] === "id" && t[1] === "=");
      return idLeaf
        ? { records: [{ id: idLeaf[2], name: "New settings", state: "todo" }], total: 1, generation: 3 }
        : { records: [], total: 0, generation: 3 };
    },
    "/web/dataset/call_kw": (entry) => {
      const body = entry.body || {};
      if (body.method === "create") return { result: ++seq, generation: 3 };
      if (body.method === "write") { writes.push(body.args); return { result: true, generation: 3 }; }
      return { result: true, generation: 3 };
    }
  });
  const h = createHarness({ handlers: backend,
    location: { hash: "action=base.action_res_config_settings&model=res.config.settings&view=form" } });
  await h.settle();
  const nameInput = h.byId("content").querySelector('[name="name"]');
  nameInput.value = "New settings";
  nameInput.fireInput();
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.equal(h.app.actionContainer.formResId, 41,
    "the created record must remain bound to the form");
  assert.equal(h.byId("search-bar").querySelector('[data-action="cp-save"]'), null,
    "a saved record opens in readonly mode instead of an editable create form");
  h.byId("search-bar").querySelector('[data-action="cp-edit"]').click();
  const edited = h.byId("content").querySelector('[name="name"]');
  edited.value = "Updated settings";
  edited.fireInput();
  h.byId("search-bar").querySelector('[data-action="cp-save"]').click();
  await h.settle();
  assert.equal(h.calls.filter((c) => c.body && c.body.method === "create").length, 1,
    "a later Save must write the bound record instead of creating a duplicate");
  assert.deepEqual(writes[0][0], [41], "the later Save must target the created id");
});

test("search Clear resets the visible input value along with the domain", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const input = h.byId("search-bar").querySelector("#search-input");
  input.value = "zzz-no-match";
  input.dispatch("input", { bubbles: true });
  await h.finishTimers();
  assert.equal(h.app.search.text, "zzz-no-match");
  h.byId("search-bar").querySelector("#clear-search").click();
  await h.settle();
  assert.equal(h.app.search.text, "");
  assert.equal(h.byId("search-bar").querySelector("#search-input").value, "",
    "Clear must empty the visible search input, not only the underlying search model");
});

test("a server disconnect blocks cached pages and clears the stale action view", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.match(h.html("content"), /Task A/);
  const sdk = h.app.sdk;
  sdk.rpc.setCache(new sdk.RPCCache({ storage: "ram", update: "once" }));
  const cachedUrl = "/web/dataset/load_views?model=todo.task&views=list&uid=1";
  await sdk.rpc(cachedUrl, {}, { cache: { type: "ram" } });
  assert.equal(sdk.rpc.offline, false);

  const realFetch = h.sandbox.fetch;
  let reloaded = 0;
  h.sandbox.location.reload = () => { reloaded += 1; };
  h.sandbox.fetch = () => Promise.reject(new TypeError("Failed to fetch"));
  await assert.rejects(() => sdk.rpc("/web/webclient/version_info", {}),
    /connection lost|unreachable|fetch/i,
    "a failed server request must mark the connection lost");
  await assert.rejects(() => sdk.rpc(cachedUrl, {}, { cache: { type: "ram" } }),
    /connection lost|unreachable|fetch/i,
    "cached RPC responses must not be served once the connection is lost");
  await h.settle();
  assert.equal(h.html("content").includes("Task A"), false,
    "cached records must not remain visible after a disconnect");
  assert.match(h.html("content"), /Server disconnected/);
  assert.equal(h.byId("nav").textContent.trim(), "", "menus must be cleared while disconnected");
  assert.equal(h.byId("apps").hidden, true, "app launcher must be closed while disconnected");
  h.document.dispatch("hashchange");
  await h.settle();
  assert.match(h.html("content"), /Server disconnected/,
    "hash navigation must not reopen a cached action while disconnected");

  h.sandbox.fetch = realFetch;
  h.app.bus.emit("session:connection", false);
  assert.equal(reloaded, 1, "reconnecting reloads from the server instead of serving cache");
});

test("a failed menu action load clears stale content instead of leaving the previous view", async () => {
  const backend = mockBackend();
  backend["/web/action/load"] = (entry) => {
    const params = Object.assign({}, entry.params || {}, entry.body || {});
    if (String(params.action_id) === "3")
      return { ok: false, status: 400, error: "missing action: 3" };
    return { type: "ir.actions.act_window", name: "Tasks", res_model: "todo.task",
      view_mode: "list,form,search" };
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  assert.match(h.html("content"), /Task A/);
  h.app.ui.openMenu({ id: 3, name: "Models", action_model: "ir.actions.act_window", action_id: 3 });
  await h.settle();
  assert.equal(h.html("content").includes("Task A"), false,
    "a failed action load must not leave the previous action's records on screen");
  assert.match(h.html("content"), /Action unavailable/);
});

test("opening and closing an inline form preserves expanded group state", async () => {
  const backend = mockBackend();
  const views = backend["/web/dataset/load_views"].views;
  views.search.arch = '<search><groupby name="state" string="Status"/></search>';
  views.search.ir = { tag: "search", attrs: {}, children: [
    { tag: "groupby", attrs: { name: "state", string: "Status" } }
  ] };
  backend["/web/dataset/read_group"] = () => ({
    groups: [{ state: "todo", __count: 1, __domain: [["state", "=", "todo"]] }], generation: 3
  });
  backend["/web/dataset/search_read"] = (entry) => {
    const body = entry.body || {};
    const domain = body.domain || [];
    const text = JSON.stringify(domain);
    const records = text.includes('"todo"')
      ? [{ id: 1, name: "Task A", state: "todo" }]
      : [{ id: 1, name: "Task A", state: "todo" }, { id: 2, name: "Task B", state: "done" }];
    return { records: records, total: records.length, generation: 3 };
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="group-by"][data-value="state"]').click();
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll("tr.o_group_row").length, 1);
  h.byId("content").querySelector(".o_group_toggle").click();
  await h.settle();
  assert.match(h.html("content"), /Task A/, "expanded group loads its records");
  h.byId("content").querySelector('.inner-table tr[data-action="edit"]').click();
  await h.settle();
  assert.equal(h.app.actionContainer.inlineForm, true);
  h.byId("search-bar").querySelector('[data-action="cp-breadcrumb"]').click();
  await h.settle();
  assert.equal(h.app.actionContainer.inlineForm, false);
  assert.equal(h.byId("content").querySelectorAll("tr.o_group_row").length, 1);
  assert.match(h.html("content"), /Task A/,
    "closing the inline form restores the expanded group and its records");
});

test("selecting a row inside an expanded group keeps reactive effects alive and enables Edit", async () => {
  const backend = mockBackend();
  const views = backend["/web/dataset/load_views"].views;
  views.search.arch = '<search><groupby name="state" string="Status"/></search>';
  views.search.ir = { tag: "search", attrs: {}, children: [
    { tag: "groupby", attrs: { name: "state", string: "Status" } }
  ] };
  backend["/web/dataset/read_group"] = () => ({
    groups: [{ state: "todo", __count: 1, __domain: [["state", "=", "todo"]] }], generation: 3
  });
  backend["/web/dataset/search_read"] = (entry) => {
    const domain = JSON.stringify((entry.body || {}).domain || []);
    const records = domain.includes('"todo"')
      ? [{ id: 1, name: "Task A", state: "todo" }]
      : [{ id: 1, name: "Task A", state: "todo" }, { id: 2, name: "Task B", state: "done" }];
    return { records: records, total: records.length, generation: 3 };
  };
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.openApp();
  await h.settle();
  h.byId("search-bar").querySelector('[data-action="group-by"][data-value="state"]').click();
  await h.settle();
  h.byId("content").querySelector(".o_group_toggle").click();
  await h.settle();
  const rowCheck = h.byId("content").querySelector('.inner-table input[data-action="select-row"]');
  rowCheck.checked = true;
  rowCheck.fireChange();
  await h.settle();
  assert.equal(h.byId("search-bar").querySelector('[data-action="cp-edit"]').disabled, false,
    "a single grouped selection enables Edit");
  assert.equal(h.app.cog.context().ids.length, 1);
  const selectAll = h.byId("content").querySelector('input[data-action="select-all"]');
  selectAll.checked = true;
  selectAll.fireChange();
  await h.settle();
  assert.equal(h.app.cog.context().ids.length, 2,
    "select-all in grouped mode selects every loaded record");
  assert.equal(h.app.controlPanel.selectedIds().length, 2,
    "control panel stays reactive after grouped selection");
});

test("custom filter dialog closes on Escape and applies on Enter in the value input", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const modal = h.byId("modal");
  const open = () => h.byId("search-bar")
    .querySelector('.o_filters_menu [data-action="add-custom-filter"]').click();
  open();
  assert.equal(modal.hidden, false);
  modal.dispatch("keydown", { key: "Escape" });
  assert.equal(modal.hidden, true, "Escape dismisses the custom filter dialog");

  open();
  const value = modal.querySelector('[name="value"]');
  value.value = "Alpha";
  value.dispatch("keydown", { key: "Enter" });
  await h.settle();
  assert.equal(modal.hidden, true, "Enter applies the custom filter dialog");
  assert.equal(JSON.stringify(h.app.search.extraDomain),
    JSON.stringify([["name", "ilike", "Alpha"]]));
});
