"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { createHarness } = require("./dom-harness");
const { mockBackend } = require("./mocks");

test("Store, ComposedStore, ViewStore and AsyncGate provide composable state and generation", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const shell = new runtime.Store({ menu: "Todo" });
  const changes = [];
  const off = shell.subscribe((patch) => changes.push(patch));
  shell.patch({ menu: "Sales", generation: 4 });
  assert.equal(shell.get("menu"), "Sales");
  assert.deepEqual(JSON.parse(JSON.stringify(changes)), [{ menu: "Sales", generation: 4 }]);
  off();
  shell.set("menu", "CRM");
  assert.equal(changes.length, 1);

  const view = new runtime.ViewStore();
  view.patch({ records: [{ id: 1 }], total: 1 });
  const composed = runtime.Store.compose(shell, view);
  assert.equal(composed.get("menu"), "CRM");
  assert.equal(composed.get("total"), 1);
  assert.equal(composed.snapshot().records.length, 1);
  let fanIn = 0;
  const offAll = composed.subscribe(() => fanIn++);
  shell.set("generation", 5);
  view.patch({ total: 2 });
  assert.equal(fanIn, 2);
  offAll();
  composed.dispose();

  const gate = new runtime.AsyncGate();
  const first = gate.next("view");
  const onchange = gate.next("onchange");
  assert.equal(first, 1);
  assert.equal(onchange, 1);
  assert.equal(gate.isCurrent("view", first), true);
  assert.equal(gate.next("view"), 2);
  assert.equal(gate.isCurrent("view", first), false);
  assert.equal(gate.isCurrent("onchange", onchange), true, "scopes must not interfere");
  gate.reset("view");
  assert.equal(gate.current("view"), 0);
});

test("Component composes child components, declarative delegates and region-wise updates", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  let parentRenders = 0;
  class Child extends runtime.Component {
    static get viewType() { return "child"; }
    html() { return '<span data-region="child-label">' + this.props.label + "</span>"; }
  }
  class Parent extends runtime.Component {
    static get viewType() { return "parent"; }
    constructor(props, env) {
      super(props, env);
      this.add(new Child({ label: "A" }, env), "slot-a");
      this.delegate("click", "button[data-ping]", () => this.setState({ pings: (this.state.pings || 0) + 1 }));
    }
    html() {
      parentRenders++;
      return '<div data-region="status">pings:' + (this.state.pings || 0) + '</div>'
        + '<div data-slot="slot-a"></div><button type="button" data-ping>Ping</button>';
    }
  }
  const parent = new Parent({}, null);
  parent.mount(host);
  assert.match(h.html("content"), /pings:0/);
  assert.match(h.html("content"), /<span data-region="child-label">A<\/span>/);
  const childEl = host.querySelector('[data-slot="slot-a"] span');
  childEl.dataset.focused = "kept";
  host.querySelector("button[data-ping]").click();
  assert.match(h.html("content"), /pings:1/);
  assert.equal(host.querySelector('[data-slot="slot-a"] span').dataset.focused, "kept",
    "region-wise patch must preserve child component DOM");
  assert.equal(parentRenders, 2);
  parent.unmount();
  assert.equal(parent.mounted, false);
  assert.equal(parent.children[0].child.mounted, false, "unmount must cascade to children");
});

test("ShellChrome child components render and drive core shell regions from the store", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const chrome = h.app.chrome;
  assert.equal(chrome.mounted, true);
  assert.equal(chrome.children.length, 3);
  assert.match(h.html("apps"), /Todo/);
  assert.equal(h.byId("nav").querySelector("[data-menu]"), null,
    "home has no navbar sections before an application is selected");
  assert.match(h.html("view-switcher"), /data-region="view-switcher"/);

  const selectApp = chrome.props.onSelectApp;
  let selected = null;
  chrome.updateProps({ onSelectApp: (app) => { selected = app; } });
  h.byId("apps").querySelector('[data-action="select-app"]').click();
  assert.equal(selected && selected.name, "Todo");

  chrome.updateProps({ onSelectApp: selectApp });
  h.openApp();
  await h.settle();
  assert.match(h.html("nav"), /data-menu="1"/);
  assert.equal(h.app.state.model, "todo.task");
  assert.match(h.html("view-switcher"), /data-view="form"/);
  assert.match(h.html("view-switcher"), /data-view="list"/);

  h.byId("view-switcher").querySelector('[data-view="list"]').click();
  assert.equal(h.app.state.viewType, "list");
  assert.match(h.html("content"), /Task A/);

  assert.equal(h.app.state.breadcrumbs.length, 1);
  const crumbs = h.byId("search-bar").querySelectorAll(".o_breadcrumb_link");
  assert.equal(crumbs.length, 0, "a single opened action has no parent breadcrumb link");
  assert.equal(h.byId("search-bar").querySelector(".o_breadcrumb_current").textContent.trim(), "Tasks",
    "breadcrumb trail must not include Home or the top menu");
  assert.equal(h.sandbox.document.querySelector("#tabs"), null, "multi-tab strip must be removed");
});

test("ViewSwitcher stays mounted inside the control panel across renders and view switches", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const switcher = h.app.chrome.regions.viewSwitcher;
  assert.equal(h.byId("view-switcher").querySelectorAll("[data-view]").length, 0,
    "Home has no view modes to switch before an action is open");
  assert.equal(h.byId("search-bar").querySelectorAll("#view-switcher").length, 1,
    "control panel must have a single view switcher host");
  h.app.controlPanel.render();
  h.app.chrome.refresh();
  assert.equal(h.byId("view-switcher").querySelectorAll("[data-view]").length, 0,
    "re-rendering the control panel must not duplicate the view switcher");
  assert.equal(h.byId("search-bar").querySelectorAll("#view-switcher").length, 1,
    "re-rendering the control panel must keep a single view switcher host");
  assert.equal(switcher.el, h.byId("view-switcher"),
    "view switcher component must stay bound to the live control panel host");
  h.openApp();
  await h.settle();
  assert.equal(h.byId("view-switcher").querySelectorAll("[data-view]").length, 2,
    "opening an action renders the switchable view modes");
  assert.equal(switcher.el, h.byId("view-switcher"),
    "switching applications must preserve the view switcher binding");
  h.byId("view-switcher").querySelector('[data-view="list"]').click();
  assert.equal(h.app.state.viewType, "list");
  assert.equal(h.byId("view-switcher").querySelector('[data-view="list"]').classList.contains("active"), true);
});

test("Chrome region components render from QWeb templates with escaped store data", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  for (const [name, template] of [
    ["AppsGrid", "web.AppsGrid"], ["ViewSwitcher", "web.ViewSwitcher"]
  ]) {
    assert.ok(runtime.templates[template], template + " template must be registered");
    assert.equal(Object.prototype.hasOwnProperty.call(runtime[name].prototype, "html"), false,
      name + " must render through its template, not an html() override");
  }
  const store = new runtime.Store({
    menus: {
      root: { children: ["3"] },
      "3": { id: "3", name: "Apps", xmlid: "todo.menu_root", children: ["5"] },
      "5": { id: "5", name: "Tasks", children: ["6"] },
      "6": { id: "6", name: "All Tasks",
        action: { action_model: "ir.actions.act_window", action_id: 3 } }
    },
    activeApp: { id: "3", name: "Apps", menuId: "3" },
    activeMenuId: "6",
    apps: [
      { id: "3", name: "<b>Todo</b>", shortDesc: "<b>T</b>", summary: "Work <items>",
        webIcon: "fa-database" },
      { id: "4", name: "Sales", summary: "Orders" }
    ],
    breadcrumbs: [{ title: "<b>Tasks</b>", icon: "" }, { title: "Second", icon: "fa fa-list" }],
    activeBreadcrumb: 1,
    views: { list: {}, form: {} }, viewType: "list"
  });
  const apps = new runtime.AppsGrid({ store: store, onSelectApp: () => {} }, {});
  const appsMarkup = apps.html();
  assert.match(appsMarkup, /data-region="apps-search"/);
  assert.match(appsMarkup, /data-region="apps"/);
  assert.match(appsMarkup, /data-app="0"/);
  assert.match(appsMarkup, /&lt;b&gt;T&lt;\/b&gt;/);
  assert.match(appsMarkup, /Work &lt;items&gt;/);
  assert.ok(!appsMarkup.includes("<b>T</b>"));
  assert.match(appsMarkup, /<i class="fa fa-database" aria-hidden="true"><\/i>/);
  assert.match(appsMarkup, /data-menu-xmlid="todo.menu_root"/);
  assert.match(appsMarkup, /data-section="3"/);

  const trail = runtime.ControlPanel.prototype.breadcrumbLinks.call({
    props: { store: store, state: store.data, title: "Second" }
  });
  assert.equal(trail.links.length, 1);
  assert.equal(trail.links[0].label, "<b>Tasks</b>");
  assert.equal(trail.links[0].index, 0);
  assert.equal(trail.current, "Second");

  const switcher = new runtime.ViewSwitcher({ store: store, onSwitchView: () => {} }, {});
  const switcherMarkup = switcher.html();
  assert.match(switcherMarkup, /data-view="list"/);
  assert.match(switcherMarkup, /data-view="form"/);
  assert.match(switcherMarkup, /o_view_switcher_button active/);
  assert.match(switcherMarkup, /aria-label="list"/);
});

test("MenuNav opens dropdowns on click and ViewSwitcher renders Odoo icon buttons", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const store = new runtime.Store({
    menus: {
      root: { children: ["3"] },
      "3": { id: "3", name: "To-Do", children: ["5", "9"] },
      "5": { id: "5", name: "Tasks", children: ["6"] },
      "6": { id: "6", name: "All Tasks",
        action: { action_model: "ir.actions.act_window", action_id: 3 } },
      "9": { id: "9", name: "Projects",
        action: { action_model: "ir.actions.act_window", action_id: 4 } }
    },
    activeApp: { id: "3", name: "To-Do", menuId: "3" },
    views: { list: {}, form: {} }, viewType: "list"
  });
  const opened = [];
  const nav = new runtime.MenuNav({ store: store, onOpenMenu: (m) => opened.push(m.name) }, {});
  nav.mount(h.byId("content"));
  const emptyHome = new runtime.MenuNav({
    store: new runtime.Store({ menus: store.get("menus"), activeApp: null }, {}),
    onOpenMenu: () => {}
  }, {});
  emptyHome.mount(h.byId("apps"));
  assert.equal(h.byId("apps").querySelector("[data-menu]"), null,
    "Odoo CE home has no app sections in the navbar");
  const toggle = h.byId("content").querySelector('button[data-action="toggle-menu"]');
  assert.ok(toggle, "parent app section must toggle its dropdown on click");
  toggle.click();
  let fresh = h.byId("content").querySelector('button[data-action="toggle-menu"]');
  assert.equal(fresh.closest(".o_menu_section_item").classList.contains("open"), true);
  assert.equal(fresh.getAttribute("aria-expanded"), "true");
  assert.deepEqual(opened, []);
  nav.render();
  fresh = h.byId("content").querySelector('button[data-action="toggle-menu"]');
  assert.equal(fresh.getAttribute("aria-expanded"), "true",
    "re-rendering the shell chrome preserves the open dropdown");
  h.byId("content").querySelector('[data-action="open-menu"][data-menu="6"]').click();
  assert.deepEqual(opened, ["All Tasks"]);
  assert.equal(h.byId("content").querySelector(".o_menu_section_item.open"), null);

  const switches = [];
  const switcher = new runtime.ViewSwitcher({ store: store, onSwitchView: (m) => switches.push(m) }, {});
  switcher.mount(h.byId("content"));
  assert.match(h.html("content"), /o_view_switcher_button active/);
  assert.match(h.html("content"), /aria-label="list"/);
  h.byId("content").querySelector('[data-view="form"]').click();
  assert.deepEqual(switches, ["form"]);
});

test("Odoo shell navigation marks active menu, renders nested submenus, closes on Escape and filters app drawer", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const store = new runtime.Store({
    menus: {
      root: { children: ["3"] },
      "3": { id: "3", name: "Sales", children: ["5"] },
      "5": { id: "5", name: "Orders", children: ["7"] },
      "7": { id: "7", name: "Sales Orders", children: ["6"] },
      "6": { id: "6", name: "Quotations",
        action: { action_model: "ir.actions.act_window", action_id: 1 } }
    },
    activeMenuId: "6",
    activeApp: { id: "3", name: "Sales", menuId: "3" },
    apps: [
      { name: "Sales", summary: "Quotations and orders" },
      { name: "Inventory", summary: "Warehouse movements" }
    ]
  });
  const nav = new runtime.MenuNav({ store: store, onOpenMenu: () => {} }, {});
  nav.mount(h.byId("content"));
  assert.equal(h.byId("content").querySelectorAll("[style]").length, 0,
    "menu markup under strict CSP must not use inline style attributes");
  const nestedLink = h.byId("content").querySelector(".o_menu_section_link[data-depth]");
  assert.ok(nestedLink && nestedLink.dataset.depth,
    "menu indentation must be driven by data-depth stylesheet attributes");
  const active = h.byId("content").querySelector('[aria-current="page"]');
  assert.ok(active, "active menu item carries aria-current");
  assert.equal(active.dataset.menu, "6");
  assert.equal(active.classList.contains("active"), true);
  assert.ok(h.byId("content").querySelector(".o_menu_section_dropdown .o_menu_section_dropdown"),
    "nested submenus render recursively");
  const toggle = h.byId("content").querySelector('button[data-action="toggle-menu"]');
  toggle.click();
  const opened = h.byId("content").querySelector('button[data-action="toggle-menu"]');
  assert.equal(opened.getAttribute("aria-expanded"), "true");
  h.sandbox.document.dispatch("click", {
    target: h.sandbox.document, composedPath: () => [nav.el]
  });
  assert.equal(h.byId("content").querySelector('button[data-action="toggle-menu"]')
    .getAttribute("aria-expanded"), "true",
    "same-click bubbling must not close a dropdown opened by re-rendering");
  h.sandbox.document.dispatch("keydown", { key: "Escape" });
  assert.equal(h.byId("content").querySelector('button[data-action="toggle-menu"]')
    .getAttribute("aria-expanded"), "false",
    "Escape closes the open menu dropdown");

  const apps = new runtime.AppsGrid({ store: store, onSelectApp: () => {} }, {});
  apps.mountInto(h.byId("apps"));
  assert.equal(h.byId("apps").querySelectorAll(".o_app_card").length, 2);
  const input = h.byId("apps").querySelector('input.o_app_drawer_search');
  assert.ok(input, "Odoo app drawer exposes a search input");
  input.value = "warehouse";
  input.fireInput();
  await h.settle();
  const cards = h.byId("apps").querySelectorAll(".o_app_card");
  assert.equal(cards.length, 1);
  assert.match(cards[0].textContent, /Inventory/);
});

test("nested menu dropdowns keep ancestor sections open when a submenu is expanded", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const store = new runtime.Store({
    menus: {
      root: { children: ["3"] },
      "3": { id: "3", name: "Sales", children: ["5"], parent_id: 0 },
      "5": { id: "5", name: "Orders", children: ["7"], parent_id: "3" },
      "7": { id: "7", name: "Sales Orders", children: ["6"], parent_id: "5" },
      "6": { id: "6", name: "Quotations", parent_id: "7",
        action: { action_model: "ir.actions.act_window", action_id: 1 } }
    },
    activeApp: { id: "3", name: "Sales", menuId: "3" }
  });
  const nav = new runtime.MenuNav({ store: store, onOpenMenu: () => {} }, {});
  nav.mount(h.byId("content"));
  const byMenu = (id) => h.byId("content").querySelector('button[data-menu="' + id + '"]');
  assert.equal(byMenu("5").getAttribute("aria-expanded"), "false");
  byMenu("5").click();
  assert.equal(byMenu("5").getAttribute("aria-expanded"), "true",
    "top-level section opens");
  assert.equal(byMenu("7").getAttribute("aria-expanded"), "false");
  byMenu("7").click();
  assert.equal(byMenu("7").getAttribute("aria-expanded"), "true",
    "nested submenu opens its own flyout");
  assert.equal(byMenu("5").getAttribute("aria-expanded"), "true",
    "ancestor section stays open so the nested flyout is visible");
  assert.equal(byMenu("5").parentNode.classList.contains("open"), true);
  assert.equal(byMenu("7").parentNode.classList.contains("open"), true);
  assert.ok(h.byId("content").querySelector('a[data-menu="6"]'),
    "leaf menu item remains reachable in the nested flyout");
  h.sandbox.document.dispatch("keydown", { key: "Escape" });
  assert.equal(byMenu("5").getAttribute("aria-expanded"), "false");
  assert.equal(byMenu("7").getAttribute("aria-expanded"), "false");
});

test("open menus close with a delay when the pointer or focus leaves the navbar", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const store = new runtime.Store({
    menus: {
      root: { children: ["3"] },
      "3": { id: "3", name: "Sales", children: ["5"], parent_id: 0 },
      "5": { id: "5", name: "Orders", children: ["7"], parent_id: "3" },
      "7": { id: "7", name: "Sales Orders", parent_id: "5",
        action: { action_model: "ir.actions.act_window", action_id: 1 } }
    },
    activeApp: { id: "3", name: "Sales", menuId: "3" }
  });
  const nav = new runtime.MenuNav({ store: store, onOpenMenu: () => {} }, {});
  nav.mount(h.byId("content"));
  const button = () => h.byId("content").querySelector('button[data-menu="5"]');
  const waitClosed = async () => {
    for (let i = 0; i < 100 && button().getAttribute("aria-expanded") === "true"; i++)
      await new Promise((r) => setTimeout(r, 20));
  };
  button().click();
  assert.equal(button().getAttribute("aria-expanded"), "true");
  nav.el.dispatch("mouseleave");
  assert.equal(button().getAttribute("aria-expanded"), "true",
    "leaving the navbar must not close the menu immediately");
  nav.el.dispatch("mouseenter");
  await new Promise((r) => setTimeout(r, 320));
  assert.equal(button().getAttribute("aria-expanded"), "true",
    "re-entering the navbar cancels the pending close");
  nav.el.dispatch("focusout", { relatedTarget: h.sandbox.document.body });
  assert.equal(button().getAttribute("aria-expanded"), "true",
    "moving focus outside the navbar must not close immediately");
  await waitClosed();
  assert.equal(button().getAttribute("aria-expanded"), "false",
    "the menu closes after the delay");

  button().click();
  nav.el.dispatch("mouseleave");
  await waitClosed();
  assert.equal(button().getAttribute("aria-expanded"), "false",
    "pointer leave closes the menu after the delay");
  await h.finishTimers();
});

test("Odoo CE Home Menu toggles and restores app state, exposes hotkeys, active app metadata and More Menu", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const doc = h.document;
  assert.equal(h.byId("apps-toggle").getAttribute("data-hotkey"), "h");
  assert.equal(h.byId("crumb"), null, "brand breadcrumb is removed");

  h.openApp();
  await h.settle();
  assert.equal(h.byId("crumb"), null, "no redundant brand breadcrumb after opening an app");
  assert.equal(h.app.state.model, "todo.task");

  h.byId("apps-toggle").click();
  assert.equal(doc.querySelector(".o_web_client.o_app_drawer_open") !== null, true);
  const focused = h.byId("apps").querySelector(".o_app_card.focus");
  assert.ok(focused, "Home Menu marks the current application");
  assert.equal(focused.getAttribute("aria-current"), "page");

  h.sandbox.document.dispatch("keydown", { key: "Escape" });
  assert.equal(doc.querySelector(".o_web_client.o_app_drawer_open"), null,
    "Escape closes the Home Menu like Odoo CE");
  assert.equal(h.app.state.model, "todo.task", "closing Home Menu restores the active action");

  h.sandbox.document.dispatch("keydown", { altKey: true, key: "Alt" });
  assert.equal(doc.body.classList.contains("o_alt_hotkeys"), true);
  h.sandbox.document.dispatch("keydown", { altKey: true, key: "h" });
  assert.equal(doc.querySelector(".o_web_client.o_app_drawer_open") !== null, true,
    "Alt+h opens the Home Menu");
  h.sandbox.document.dispatch("keyup", { key: "Alt" });
  assert.equal(doc.body.classList.contains("o_alt_hotkeys"), false);

  const runtime = h.sandbox.jodooRuntime;
  const manyMenus = { root: { children: ["100"] }, "100": { id: "100", name: "Big App", children: [] } };
  for (let i = 1; i <= 12; i++) {
    manyMenus[String(i)] = { id: String(i), name: "Section " + i, children: [] };
    manyMenus["100"].children.push(String(i));
  }
  const nav = new runtime.MenuNav({
    store: new runtime.Store({ menus: manyMenus, activeApp: { id: "100", menuId: "100" } },
      {}), onOpenMenu: () => {}
  }, {});
  nav.mount(h.byId("content"));
  const entries = h.byId("content").querySelectorAll(".o_menu_section_entries > .o_menu_section_item > .o_nav_entry");
  assert.equal(entries.length, 12, "all second-level menu sections must be flattened in the navbar");
  assert.equal(h.byId("content").querySelector('button[data-action="toggle-more"]'), null,
    "second-level menu sections must not be hidden behind More Menu");
});

test("ViewBuilder isolates per-view records and shares one async gate with onchange", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const shellState = h.app.state;
  const viewStore = h.app.viewStore;
  const current = h.app.viewBuilder.current();
  assert.equal(current.store, viewStore);
  assert.equal(shellState.records.length, 2, "legacy read facade stays available");
  assert.equal(viewStore.data.records.length, 2);
  assert.equal(current.gate, h.app.gate);
  assert.equal(h.app.onchangeManager.gate, h.app.gate);

  // A second tab's view receives its own isolated ViewStore by default.
  const other = h.app.viewBuilder.build("list", { model: "todo.task", state: {} });
  assert.notEqual(other.store, viewStore);
  assert.deepEqual(JSON.parse(JSON.stringify(other.store.get("records"))), []);
  assert.equal(viewStore.get("records").length, 2, "isolated stores must not share records");

  const token = h.app.gate.current("view");
  assert.equal(h.app.viewBuilder.isCurrent(token), true);
  h.app.renderActiveView();
  assert.equal(h.app.viewBuilder.isCurrent(token), false);
  assert.equal(h.app.viewBuilder.isCurrent(h.app.gate.current("view")), true);
});

test("Field widgets declare delegated change actions without string patching", () => {
  const h = createHarness({ deferApp: true });
  const widgets = h.sandbox.jodooRuntime.widgets;
  const options = { action: "field-change", placeholder: "Name" };
  for (const meta of [{ type: "char" }, { type: "text" }, { type: "boolean" },
    { type: "selection", selection: [["todo", "Todo"]] }, { type: "integer" },
    { type: "float" }, { type: "date" }, { type: "datetime" },
    { type: "many2one", comodel: "res.partner" }]) {
    const markup = widgets.html("field", meta, "x", false, false, options);
    assert.match(markup, /data-action="field-change"/, "widget " + meta.type + " lacks action");
  }
  const form = require("node:fs").readFileSync(
    require("node:path").join(__dirname, "../../addons/web/static/runtime/form-view.js"), "utf8");
  assert.ok(!form.includes(".replace(/<(input|select|textarea)"),
    "form must not patch widget markup by string replacement");
});

test("FormView composes field components as mounted children in slot hosts", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const dataset = {
    searchRead: () => Promise.resolve({
      records: [{ id: 7, name: "Task A", state: "todo", active: true }], total: 1
    })
  };
  const form = new runtime.FormView({
    model: "todo.task", resId: 7, inline: true, dialog: false,
    fields: {
      name: { type: "char", string: "Name" },
      state: { type: "selection", string: "State", selection: [["todo", "Todo"]] },
      active: { type: "boolean", string: "Active" }
    },
    irByType: { form: sdk.ArchCompiler.compile(
      '<form><group><field name="name"/><field name="state"/><field name="active"/></group></form>', null) },
    dataset, client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} });
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  for (const name of ["name", "state", "active"]) {
    const component = form._fieldComponents[name];
    assert.ok(component instanceof runtime.FieldComponent, name + " must be a field component");
    assert.equal(component.mounted, true, name + " component must be mounted");
    assert.ok(component.el && component.el.getAttribute("data-slot") === "field:" + name,
      name + " component must live in its form slot host");
    assert.ok(root.querySelector('[data-field-wrap="' + name + '"] [name="' + name + '"]'),
      name + " control must render inside the field wrapper");
  }
  assert.ok(root.querySelector('[data-slot="field:name"] .o_form_label'),
    "composed field component templates render the form label");
});

test("§10.4 arch <widget name> renders via view_widgets and warns on missing widget", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const mounted = [];
  class TestArchWidget extends runtime.Component {
    static template = "web.EmptyState";
    mountInto(host) {
      host.textContent = "Custom widget ready";
      mounted.push({ name: this.props.name, host: host });
      this.el = host;
      this.mounted = true;
      return this;
    }
  }
  sdk.registry.category("view_widgets").add("test.banner", TestArchWidget, { force: true });
  sdk.registry.category("view_widgets").add("test.plain", {
    mount: (host, props) => { host.textContent = "Plain " + props.name; return host; }
  }, { force: true });
  sdk.registry.category("view_widgets").add("test.render", {
    render: () => "Rendered widget"
  }, { force: true });
  const warnings = [];
  const originalWarn = h.sandbox.console.warn;
  h.sandbox.console.warn = (msg) => warnings.push(String(msg));
  const form = new runtime.FormView({
    model: "todo.task", resId: 7, inline: true, dialog: false,
    fields: { name: { type: "char", string: "Name" } },
    irByType: { form: sdk.ArchCompiler.compile(
      '<form><widget name="test.banner"/><widget name="test.plain"/>'
        + '<widget name="test.render"/><widget name="missing.widget"/><field name="name"/></form>') },
    dataset: { searchRead: () => Promise.resolve({ records: [{ id: 7, name: "Task A" }], total: 1 }) },
    client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} });
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  h.sandbox.console.warn = originalWarn;
  const root = h.byId("content");
  const partial = runtime.renderTemplate("web.FormArchWidgets", {
    archWidgets: () => [
      { name: "test.banner", missing: false, label: "Banner" },
      { name: "missing.widget", missing: true, label: "missing.widget" }
    ]
  });
  assert.match(partial, /data-widget="test.banner"/);
  assert.match(partial, /o_arch_widget_missing/);
  assert.equal(root.querySelector('[data-widget="test.banner"]').textContent, "Custom widget ready");
  assert.equal(root.querySelector('[data-widget="test.plain"]').textContent, "Plain test.plain");
  assert.equal(root.querySelector('[data-widget="test.render"]').textContent, "Rendered widget");
  assert.equal(mounted.length, 1);
  assert.equal(mounted[0].name, "test.banner");
  assert.ok(root.querySelector('[data-widget="missing.widget"].o_arch_widget_missing'));
  assert.ok(warnings.some((w) => w.includes("Missing arch widget: missing.widget")));
  for (const name of ["test.banner", "test.plain", "test.render"])
    sdk.registry.category("view_widgets").remove(name);
});

test("ActionContainer, ControlPanel and Cog compose the Odoo action chrome", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(typeof runtime.Cog, "function");
  assert.equal(typeof runtime.ControlPanel, "function");
  assert.equal(typeof runtime.ActionContainer, "function");
  assert.ok(runtime.cogRegistry instanceof runtime.RuntimeRegistry);

  const calls = [];
  runtime.cogRegistry.add("custom:audit", {
    label: "Audit", sequence: 20,
    run(ctx) { calls.push(["audit", ctx.ids]); }
  });
  assert.deepEqual(Array.from(runtime.cogRegistry.getEntries(), ([k]) => k), ["custom:audit"]);

  const notes = [];
  const env = { bus: { emit: (name, payload) => {
    if (name === "notify") notes.push(payload);
  }, on: () => () => {} } };
  const cog = new runtime.Cog({
    model: "todo.task",
    store: new runtime.Store({ total: 2 }),
    search: { offset: 0, limit: 20 },
    getSelectedIds: () => [1],
    onNew: () => calls.push(["new", null]),
    onExport: () => calls.push(["export", null]),
    dataset: { callKw: (model, method, args) => {
      calls.push([method, args]);
      return Promise.resolve(true);
    } }
  }, env);
  cog.mount(h.byId("content"));
  assert.match(h.html("content"), /o_cog_button/);
  assert.match(h.html("content"), /o_action_menu/);
  assert.match(h.html("content"), /data-item="custom:audit"/);
  assert.match(h.html("content"), /data-item="duplicate"/);
  cog.runItem("custom:audit");
  assert.deepEqual(calls[0], ["audit", [1]]);

  const panel = new runtime.ControlPanel({
    store: new runtime.Store({ total: 2 }),
    search: { offset: 0, limit: 20 }, title: "Tasks"
  }, env);
  assert.match(panel.html(), /o_control_panel_breadcrumb/);
  assert.match(panel.html(), /o_control_panel_pager/);
  assert.match(panel.html(), /data-slot="cog"/);
  assert.match(panel.html(), /data-slot="search"/);

  const container = new runtime.ActionContainer({
    store: new runtime.Store({}), viewBuilder: { current: () => null }
  }, env);
  for (const method of ["openView", "switchView", "renderActiveView", "close"])
    assert.equal(typeof container[method], "function", "ActionContainer must provide " + method);
});

test("Runtime registries are canonical registry adapters with one source of truth", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.formatterRegistry.canonical, sdk.registry.category("formatters"));
  assert.equal(runtime.fieldComponentRegistry.canonical, sdk.registry.category("fields"));
  assert.equal(runtime.widgetRegistry, runtime.fieldComponentRegistry,
    "JWC-FIELD-001: widgetRegistry and fieldComponentRegistry must be one canonical fields alias");
  assert.equal(runtime.widgetRegistry.canonical, sdk.registry.fields);
  assert.equal(runtime.actionRegistry.canonical, sdk.registry.category("actions"));
  assert.equal(runtime.errorHandlerRegistry.canonical, sdk.registry.category("error_handlers"));
  assert.equal(runtime.shellSurfaceRegistry.canonical, sdk.registry.category("shell_surfaces"));
  assert.equal(runtime.cogRegistry.canonical, sdk.registry.category("cogMenu"));
  assert.equal(sdk.registry.favoriteMenu, sdk.registry.category("favoriteMenu"));
  const before = runtime.formatterRegistry.version;
  sdk.registry.category("formatters").add("custom_fmt", () => "CUSTOM", { sequence: 5 });
  assert.equal(runtime.formatterRegistry.find("custom_fmt")(), "CUSTOM");
  assert.equal(runtime.formatterRegistry.keys()[0], "custom_fmt");
  assert.equal(runtime.formatterRegistry.version, before + 1);
  runtime.widgetRegistry.add("custom_widget", { html: () => "w" }, { sequence: 1 });
  assert.equal(sdk.registry.category("fields").get("custom_widget").html(), "w");
  assert.equal(runtime.actionRegistry.has("web.dashboard"), false);
  sdk.registry.category("actions").add("custom.action", { mount() {} });
  assert.equal(runtime.actionRegistry.find("custom.action").mount instanceof Function, true);
  assert.equal(runtime.formatterRegistry.sequenceOf("custom_fmt"), 5);
});

test("JWC-COMP-003 canonical categories and getFieldFromRegistry prefix chain", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(Object.prototype.hasOwnProperty.call(sdk.registry, "field_components"), false);
  assert.equal(Object.prototype.hasOwnProperty.call(sdk.registry, "fieldComponents"), false);
  assert.equal(Object.prototype.hasOwnProperty.call(sdk.registry, "renderers"), false);
  assert.equal(Object.prototype.hasOwnProperty.call(sdk.registry, "actionHandlers"), false);
  assert.equal(runtime.fieldComponentRegistry.canonical, sdk.registry.category("fields"));
  assert.equal(runtime.widgetRegistry.canonical, sdk.registry.category("fields"));
  assert.equal(runtime.formCompilerRegistry.canonical, sdk.registry.category("form_compilers"));
  assert.equal(runtime.viewWidgetRegistry.canonical, sdk.registry.category("view_widgets"));
  assert.equal(new sdk.ActionManager().actionHandlersRegistry,
    sdk.registry.category("action_handlers"));

  const fields = sdk.registry.category("fields");
  fields.add("ows.char", { component: { id: "base-owschar" } });
  fields.add("list.ows.char", { component: { id: "list-owschar" } });
  fields.add("custom.special", { component: { id: "custom-special" }, supportedTypes: ["ows.char"] });
  fields.add("custom.badtype", { component: { id: "bad-type" }, supportedTypes: ["many2one"] });
  assert.equal(runtime.getFieldFromRegistry("ows.char", "special", "list", "custom").component.id,
    "custom-special");
  assert.equal(runtime.getFieldFromRegistry("ows.char", "missing", "list", "custom").component.id,
    "list-owschar", "missing widget falls through to field type on the prefix chain");
  assert.equal(runtime.getFieldFromRegistry("ows.char", null, "kanban", "custom").component.id,
    "base-owschar");
  assert.equal(runtime.getFieldFromRegistry("ows.char", "badtype", "kanban", "custom").component.id,
    "bad-type", "JWC-FIELD-002: supportedTypes mismatch warns and returns the resolved widget");
  assert.ok(runtime.getFieldFromRegistry("unknown.type", null, "kanban", "custom").component,
    "unresolved field type falls back to the default field component");
});

test("JWC-CA-014 canonical component selector and Odoo widget adapter share the fields registry", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const fields = sdk.registry.category("fields");
  fields.add("ows.char", { component: { id: "default-ows-char" } });
  fields.add("canonical.PartnerPicker", { component: { id: "canonical-picker" }, supportedTypes: ["ows.char"] });
  fields.add("many2one_avatar", { component: { id: "legacy-avatar" }, supportedTypes: ["ows.char"] });

  const ir = sdk.ArchCompiler.compile('<form><field name="partner_id" component="canonical.PartnerPicker"/>'
    + '<field name="other_id" widget="many2one_avatar"/></form>');
  const specs = sdk.ArchCompiler.layout(ir, "form").fields;
  assert.equal(specs[0].component, "canonical.PartnerPicker");
  assert.equal(specs[0].widget, "", "canonical component and Odoo widget selectors stay distinct");
  assert.equal(specs[1].component, "");
  assert.equal(specs[1].widget, "many2one_avatar");
  assert.equal(runtime.widgets.get(Object.assign({ type: "ows.char" }, specs[0])).id, "canonical-picker");
  assert.equal(runtime.widgets.get(Object.assign({ type: "ows.char" }, specs[1])).id, "legacy-avatar");

  const both = sdk.ArchCompiler.compile('<form><field name="partner_id" widget="many2one_avatar"'
    + ' component="canonical.PartnerPicker"/></form>');
  const bothSpec = sdk.ArchCompiler.layout(both, "form").fields[0];
  assert.equal(bothSpec.component, "canonical.PartnerPicker");
  assert.equal(bothSpec.widget, "many2one_avatar");
  assert.equal(runtime.widgets.get(Object.assign({ type: "ows.char" }, bothSpec)).id,
    "canonical-picker", "canonical component takes precedence over the legacy widget adapter");
});

test("JWC-FIELD-002 Odoo warning text, prefix chain and undefined field diagnosis", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const warnings = [];
  const warn = console.warn;
  console.warn = (message) => warnings.push(String(message));
  try {
    const fields = sdk.registry.category("fields");
    fields.add("ows.char", { component: { id: "base-owschar" } }, { force: true });
    fields.add("mismatch", { component: { id: "mismatch" }, supportedTypes: ["many2one"] }, { force: true });
    assert.equal(runtime.getFieldFromRegistry("ows.char", "mismatch", "list", "custom").component.id,
      "mismatch");
    assert.ok(warnings.includes("The widget: mismatch don't support the type ows.char"),
      "Odoo 20.0 supportedTypes warning text is required: " + warnings.join(" | "));
    assert.equal(runtime.getFieldFromRegistry("ows.char", "missing", "list", "custom").component.id,
      "base-owschar");
    assert.ok(warnings.includes("Missing widget: missing for field of type ows.char"));
  } finally {
    console.warn = warn;
  }

  const form = new runtime.FormView({
    model: "res.partner", fields: { name: { name: "name", type: "char" } },
    arch: '<form><field name="ghost"/></form>', dataset: null, client: null
  }, {});
  assert.throws(() => form.fieldMeta({ name: "ghost" }),
    /"res\.partner"\."ghost" field is undefined\./);
});

test("JWC-SURF-001 ActionContainer subscribes to ACTION_MANAGER:UPDATE and JWC-SURF-004 cogMenu honours isDisplayed", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const bus = new sdk.EventBus();
  const store = new runtime.Store({ action: null, actionName: "" });
  new runtime.ActionContainer({ store: store }, { bus: bus });
  bus.emit("ACTION_MANAGER:UPDATE", { action: { name: "Partners" }, title: "Partners" });
  assert.equal(store.get("action").name, "Partners");
  assert.equal(store.get("actionName"), "Partners");

  runtime.cogRegistry.add("tierA.hidden", {
    label: "Hidden", sequence: 90, isDisplayed: () => false
  }, { force: true });
  runtime.cogRegistry.add("tierA.visible", {
    label: "Visible", sequence: 91, contextAction: true,
    isDisplayed: (env) => !!(env && env.allowed)
  }, { force: true });
  try {
    const cog = new runtime.Cog({ model: "res.partner" }, { bus: bus, allowed: false });
    const ids = cog.items(cog.context()).map((item) => item.id);
    assert.equal(ids.includes("tierA.hidden"), false);
    assert.equal(ids.includes("tierA.visible"), false);
    const allowedCog = new runtime.Cog({ model: "res.partner" }, { bus: bus, allowed: true });
    assert.equal(allowedCog.items(allowedCog.context()).map((item) => item.id).includes("tierA.visible"),
      true);
  } finally {
    runtime.cogRegistry.remove("tierA.hidden");
    runtime.cogRegistry.remove("tierA.visible");
  }
});

test("JWC-SURF-003 ControlPanel and ViewSwitcher coordinate state with action and search", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const bus = new sdk.EventBus();
  const store = new runtime.Store({
    total: 40, views: { list: { arch: "<list/>" }, form: { arch: "<form/>" } },
    viewType: "list", model: "res.partner"
  });
  const search = new sdk.SearchManager(bus, { uid: 1, storage: null });
  const switched = [];
  const panel = new runtime.ControlPanel({
    store: store, search: search, total: 40, model: "res.partner",
    onSwitchView: (mode) => switched.push(mode)
  }, { bus: bus });
  assert.deepEqual(Array.from(panel.viewSwitcherState().modes), ["list", "form"]);
  assert.equal(panel.viewSwitcherState().active, "list");
  assert.equal(panel.pagerState().total, 40);
  assert.equal(panel._panelState.sync, 0);
  search.setOffset(20);
  assert.equal(panel._panelState.sync, 1, "search:changed must invalidate control panel state");
  assert.equal(panel.pagerState().from, 21);
  bus.emit("ACTION_MANAGER:UPDATE", { action: { name: "Partners" } });
  assert.equal(panel._panelState.sync, 2, "action updates must invalidate control panel state");
  panel.onAction("cp-switch-view", null, { dataset: { view: "form" } });
  assert.deepEqual(switched, ["form"]);

  const viewSwitcher = new runtime.ViewSwitcher({
    store: store, onSwitchView: (mode) => switched.push(mode)
  }, { bus: bus });
  assert.equal(viewSwitcher._switcherState.version, 0);
  bus.emit("ACTION_MANAGER:UPDATE", { action: { name: "Partners" } });
  assert.equal(viewSwitcher._switcherState.version, 1);
  assert.equal(viewSwitcher.onKeydown({
    altKey: true, key: "2", ctrlKey: false, metaKey: false, preventDefault() {}
  }), true);
  assert.deepEqual(switched, ["form", "form"]);
  assert.equal(viewSwitcher.onKeydown({ altKey: true, key: "9" }), false);
});

test("CommandPalette ranks registered commands and executes selection", () => {
  const h = createHarness({ deferApp: true });
  const palette = new h.sandbox.jodooRuntime.CommandPalette({ root: h.byId("command-palette") });
  const executed = [];
  palette.register({ id: "todo", title: "Open To-Do", category: "Apps", keywords: ["tasks"], run: () => executed.push("todo") });
  palette.register({ id: "theme", title: "Toggle Theme", category: "Settings", keywords: ["dark"], run: () => executed.push("theme") });
  assert.deepEqual(JSON.parse(JSON.stringify(palette.query("dark").map((c) => c.id))), ["theme"]);
  assert.deepEqual(JSON.parse(JSON.stringify(palette.query("open").map((c) => c.id))), ["todo"]);
  assert.equal(palette.query("nonexistent").length, 0);
  palette.open();
  assert.equal(palette.isOpen(), true);
  assert.match(h.html("command-palette"), /data-command="todo"/);
  palette.execute("todo");
  assert.deepEqual(executed, ["todo"]);
  palette.close();
  assert.equal(palette.isOpen(), false);
  assert.throws(() => palette.register({ id: "bad" }), /invalid command/);
});

test("CommandPalette keeps the focused input node across searches", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const palette = h.app.ui.cfg.palette;
  palette.register({ id: "todo", title: "Open To-Do", category: "Apps", run: () => {} });
  palette.register({ id: "theme", title: "Toggle Theme", category: "Settings", run: () => {} });
  palette.open();
  const input = h.byId("command-palette").querySelector(".palette-input");
  input.value = "dark";
  input.dispatch("input", { bubbles: true });
  assert.equal(h.byId("command-palette").querySelector(".palette-input"), input,
    "typing must not replace the focused input node");
  assert.equal(palette.queryText, "dark", "palette query must follow the typed value");
  assert.match(h.html("command-palette"), /data-command="shell:theme"/);
  palette.search("open");
  assert.equal(h.byId("command-palette").querySelector(".palette-input"), input,
    "re-rendering options must keep the same input node");
  assert.equal(input.value, "open");
  palette.close();
});

test("Theme persists selection in runtime and Drawer renders escaped accessible content", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const theme = new runtime.Theme();
  assert.equal(theme.current(), "light");
  theme.toggle();
  assert.equal(theme.current(), "dark");
  assert.equal(h.sandbox.localStorage.getItem("jodoo_theme"), "dark");
  theme.set("light");
  assert.equal(theme.current(), "light");
  const drawer = new runtime.Drawer({ root: h.byId("drawer") });
  drawer.open("<Details>", "<p>Safe body</p>");
  assert.equal(drawer.isOpen(), true);
  assert.equal(h.byId("drawer").querySelector("h3").textContent, "<Details>");
  assert.equal(h.byId("drawer").querySelector("details"), null,
    "drawer title must be escaped text, not parsed markup");
  assert.match(h.html("drawer"), /drawer-close/);
  drawer.close();
  assert.equal(drawer.isOpen(), false);
});

test("Cog hides selection-dependent items and warns on unknown items", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const notes = [];
  const env = { bus: { emit: (name, payload) => {
    if (name === "notify") notes.push(payload);
  }, on: () => () => {} } };
  runtime.cogRegistry.add("custom:context_only", {
    label: "Global Search", sequence: 85, contextAction: true,
    run: () => undefined
  });
  const cog = new runtime.Cog({
    model: "todo.task",
    getSelectedIds: () => [],
    onExport: () => undefined,
    dataset: { callKw: () => Promise.resolve(true) }
  }, env);
  cog.mount(h.byId("content"));
  const markup = cog.html();
  for (const id of ["duplicate", "print", "export", "unlink"])
    assert.equal(markup.includes('data-item="' + id + '"'), false,
      "no record action may be offered before selection: " + id);
  assert.equal(markup.includes('data-item="custom:context_only"'), true,
    "context-only extensions resolve their own domain without a selection");
  assert.match(markup, /data-group="print"/);
  assert.match(markup, /data-group="actions"/);
  cog.runItem("missing:item");
  assert.equal(notes.length, 1);
  assert.match(notes[0].message, /unknown cog action/);
  runtime.cogRegistry.remove("custom:context_only");
});

test("Odoo cog groups print and actions and dispatches multi-record and context-bound actions", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const calls = [];
  runtime.cogRegistry.add("custom:archive_all", {
    label: "Bulk Audit", sequence: 90, multi: true,
    run: (ctx) => calls.push(["audit", ctx.ids])
  });
  runtime.cogRegistry.add("custom:single_only", {
    label: "Open", sequence: 95, multi: false,
    run: (ctx) => calls.push(["open", ctx.ids])
  });
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const cog = new runtime.Cog({
    model: "todo.task",
    store: new runtime.Store({
      fields: { active: { type: "boolean" } },
      records: [{ id: 1, active: true }, { id: 2, active: true }]
    }),
    getSelectedIds: () => [1, 2],
    onPrint: (ctx) => calls.push(["print", ctx.ids]),
    onExport: (ctx) => calls.push(["export", ctx.ids]),
    onBoundAction: (action, ctx) => calls.push(["bound", action.id, ctx.ids]),
    dataset: { callKw: (model, method, args) => {
      calls.push([method, args]);
      return Promise.resolve(true);
    } },
    boundActions: [{ id: 7, type: "ir.actions.server", name: "Escalate",
      binding_model_id: 1, model_name: "todo.task" }]
  }, env);
  cog.mount(h.byId("content"));
  const markup = cog.html();
  assert.match(markup, /data-group="print"/);
  assert.match(markup, /data-item="print"/);
  assert.match(markup, /data-group="actions"/);
  for (const id of ["duplicate", "unlink", "archive", "unarchive", "export", "custom:archive_all", "bound:ir.actions.server:7"])
    assert.equal(markup.includes('data-item="' + id + '"'),
      !["duplicate", "unarchive"].includes(id), "cog visibility for " + id);
  assert.equal(markup.includes("o_cog_selection_count"), true);
  cog.runItem("print");
  cog.runItem("unlink");
  cog.runItem("archive");
  cog.runItem("custom:archive_all");
  cog.runItem("bound:ir.actions.server:7");
  assert.deepEqual(JSON.parse(JSON.stringify(calls)), [
    ["print", [1, 2]],
    ["unlink", [[1, 2]]],
    ["write", [[1, 2], { active: false }]],
    ["audit", [1, 2]],
    ["bound", 7, [1, 2]]
  ]);
  const archived = new runtime.Cog({
    model: "todo.task",
    store: new runtime.Store({
      fields: { active: { type: "boolean" } },
      records: [{ id: 1, active: false }, { id: 2, active: false }]
    }),
    getSelectedIds: () => [1, 2],
    dataset: { callKw: (model, method, args) => { calls.push([method, args]); return Promise.resolve(true); } }
  }, env);
  const archivedMarkup = archived.html();
  assert.equal(archivedMarkup.includes('data-item="unarchive"'), true);
  assert.equal(archivedMarkup.includes('data-item="archive"'), false);
  archived.runItem("unarchive");
  assert.deepEqual(JSON.parse(JSON.stringify(calls.slice(-1))), [
    ["write", [[1, 2], { active: true }]]
  ]);
  const mixed = new runtime.Cog({
    model: "todo.task",
    store: new runtime.Store({
      fields: { active: { type: "boolean" } },
      records: [{ id: 1, active: true }, { id: 2, active: false }]
    }),
    getSelectedIds: () => [1, 2]
  }, env);
  const mixedMarkup = mixed.html();
  assert.equal(mixedMarkup.includes('data-item="archive"'), false);
  assert.equal(mixedMarkup.includes('data-item="unarchive"'), false);
  runtime.cogRegistry.remove("custom:archive_all");
  runtime.cogRegistry.remove("custom:single_only");
});

test("ControlPanel switches create/edit buttons for read mode and save/discard for edit mode", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const calls = [];
  const panel = new runtime.ControlPanel({
    store: new runtime.Store({ total: 2 }),
    search: { offset: 0, limit: 20 },
    model: "todo.task",
    getSelectedIds: () => [3],
    onNew: () => calls.push("create"),
    onEdit: (id) => calls.push(["edit", id]),
    onSave: () => calls.push("save"),
    onDiscard: () => calls.push("discard")
  }, env);
  panel.mount(h.byId("search-bar"));
  assert.match(panel.html(), /data-action="cp-create"/);
  assert.match(panel.html(), /data-action="cp-edit"/);
  assert.equal(panel.html().includes('data-action="cp-save"'), false);
  panel.onAction("cp-create");
  panel.onAction("cp-edit");
  panel.update({ mode: "edit" });
  assert.equal(panel.html().includes('data-action="cp-edit"'), false);
  assert.match(panel.html(), /data-action="cp-save"/);
  assert.match(panel.html(), /data-action="cp-discard"/);
  panel.onAction("cp-save");
  panel.onAction("cp-discard");
  assert.deepEqual(calls, ["create", ["edit", 3], "save", "discard"]);
});

test("SearchView favorites saves, applies and removes user searches", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const search = new sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  search.setSearchIR(sdk.ArchCompiler.compile('<search><favorites>'
    + '<filter name="urgent" string="Urgent" domain="[(\'priority\',\'=\',\'high\')]" group_by="state"/>'
    + '</favorites><filter name="done" string="Done" domain="[(\'state\',\'=\',\'done\')]"/>'
    + '<field name="name"/></search>', null));
  assert.equal(search.spec.favorites.length, 1);
  assert.equal(search.favorites.length, 1);
  const refreshed = [];
  const view = new runtime.SearchView({
    search, renderActiveView: () => { refreshed.push(1); view.render(); }
  }, { bus: { emit: () => {}, on: () => () => {} } });
  view.mount(h.byId("search-bar"));
  assert.match(view.html(), /o_favorites_menu/);
  assert.match(view.html(), /data-favorite="arch:urgent"/);
  search.toggleFilter("done");
  search.setText("report");
  const input = h.byId("search-bar").querySelector(".o_favorite_name");
  input.value = "My Report";
  view.onAction("favorite-save", {}, h.byId("search-bar").querySelector('[data-action="favorite-save"]'));
  const saved = search.favorites.find((f) => !f.arch);
  assert.equal(saved.name, "My Report");
  assert.deepEqual(Array.from(saved.state.filters), ["done"]);
  assert.equal(saved.state.text, "report");
  search.reset();
  const favoriteButton = Array.from(h.byId("search-bar").querySelectorAll('[data-action="favorite"]'))
    .find((el) => el.dataset.favorite === saved.id);
  assert.ok(favoriteButton, "saved favorite must render a menu item");
  view.onAction("favorite", {}, favoriteButton);
  assert.equal(search.text, "report");
  assert.deepEqual(Array.from(search.activeFilters), ["done"]);
  const reloaded = new sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  reloaded.setModel("todo.task");
  assert.equal(reloaded.favorites.some((f) => f.name === "My Report"), true);
  view.onAction("favorite-remove", {}, h.byId("search-bar").querySelector('[data-action="favorite-remove"]'));
  assert.equal(search.favorites.some((f) => !f.arch), false);
});

test("Odoo UX semantics: Archived filter, breadcrumb return and select-all indeterminate", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const search = new h.sandbox.jodooSDK.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  runtime.enrichSearchSpec(search, { active: { type: "boolean", string: "Active" } });
  const archived = search.spec.filters.find((f) => f.name === "archived");
  assert.ok(archived, "models with active expose the Archived filter");
  assert.match(archived.domain, /'active','=',False/);
  assert.equal(search.context.active_test, undefined);
  search.toggleFilter("archived");
  assert.equal(search.context.active_test, false);

  const calls = [];
  const panel = new runtime.ControlPanel({
    title: "Tasks / Task A", model: "todo.task", mode: "edit",
    onBreadcrumb: (index) => calls.push(["breadcrumb", index])
  }, { bus: { emit: () => {}, on: () => () => {} } });
  panel.mount(h.byId("content"));
  const crumbs = h.byId("content").querySelectorAll('[data-action="cp-breadcrumb"]');
  const parent = crumbs[crumbs.length - 1];
  assert.ok(parent, "breadcrumb parents are navigable");
  panel.onAction("cp-breadcrumb", {}, parent);
  assert.deepEqual(calls, [["breadcrumb", -2]]);

  const records = [{ id: 1, name: "Task A" }, { id: 2, name: "Task B" }, { id: 3, name: "Task C" }];
  const list = new runtime.ListView({
    state: { records: records, total: records.length },
    search, ir: { fields: [] }, fields: { name: { type: "char" } },
    names: new h.sandbox.jodooSDK.DisplayNames(null),
    dataset: { searchRead: () => Promise.resolve({ records: records, total: records.length }) }
  }, { bus: { emit: () => {}, on: () => () => {} } });
  list.mount(h.byId("content"));
  const box = list.el.querySelector('input[data-id="1"]');
  box.checked = true;
  list.syncToolbar();
  const all = list.el.querySelector('input[data-action="select-all"]');
  assert.equal(all.checked, false);
  assert.equal(all.indeterminate, true);
  list.el.querySelectorAll('input[data-id]').forEach((el) => { el.checked = true; });
  list.syncToolbar();
  assert.equal(all.checked, true);
  assert.equal(all.indeterminate, false);
});

test("FormView edits one2many and many2many fields as inline Odoo relation lists", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const lines = [
    { id: 1, display_name: "Line A" },
    { id: 2, display_name: "Line B" },
    { id: 3, display_name: "Line C" }
  ];
  const writes = [];
  const dataset = {
    searchRead: (model) => Promise.resolve({
      records: model === "sale.order" ? [{ id: 7, line_ids: [1, 2] }] : lines,
      total: model === "sale.order" ? 1 : lines.length
    }),
    callKw: (model, method, args) => { writes.push([model, method, args]); return Promise.resolve(true); }
  };
  const client = {
    callKw: dataset.callKw,
    searchRead: () => Promise.resolve([])
  };
  const names = new sdk.DisplayNames({
    callKw: () => Promise.resolve(lines.map((l) => [l.id, l.display_name]))
  });
  const env = {
    session: { uid: 1, context: () => ({}) },
    onchange: { run: () => Promise.resolve(null) },
    notify: () => {}
  };
  const form = new runtime.FormView({
    model: "sale.order", resId: 7, inline: true, dialog: false,
    fields: { line_ids: { type: "one2many", comodel: "sale.order.line", string: "Lines" } },
    irByType: { form: sdk.ArchCompiler.compile('<form><group><field name="line_ids"/></group></form>', null) },
    names, dataset, client
  }, env);
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const box = h.byId("content").querySelector('[data-x2many="line_ids"]');
  assert.ok(box, "one2many renders an inline relation widget");
  assert.equal(box.querySelectorAll(".o_x2many_row").length, 2);
  assert.match(box.textContent, /Line A/);
  assert.match(box.textContent, /Line B/);
  const hidden = box.querySelector('input[type="hidden"][name="line_ids"]');
  assert.equal(hidden.value, "[1,2]");

  const add = box.querySelector("select.o_x2many_add");
  assert.ok(add, "editable x2many exposes an add-line selector");
  add.value = "3";
  add.fireChange();
  const afterAdd = h.byId("content").querySelector('[data-x2many="line_ids"]');
  assert.equal(afterAdd.querySelector('input[type="hidden"][name="line_ids"]').value, "[1,2,3]");
  assert.equal(afterAdd.querySelectorAll(".o_x2many_row").length, 3);

  const remove = afterAdd.querySelector('button.o_x2many_remove[data-id="2"]');
  assert.ok(remove, "editable x2many exposes per-row remove buttons");
  remove.click();
  const afterRemove = h.byId("content").querySelector('[data-x2many="line_ids"]');
  assert.equal(afterRemove.querySelector('input[type="hidden"][name="line_ids"]').value, "[1,3]");
  assert.equal(afterRemove.querySelectorAll(".o_x2many_row").length, 2);

  const moveDown = afterRemove.querySelector('.o_x2many_move[data-direction="down"][data-id="1"]');
  assert.ok(moveDown, "one2many rows expose Odoo handle controls for reordering");
  moveDown.click();
  const afterMove = h.byId("content").querySelector('[data-x2many="line_ids"]');
  assert.equal(afterMove.querySelector('input[type="hidden"][name="line_ids"]').value, "[3,1]",
    "handle controls reorder lines while preserving ids");

  form.save();
  await new Promise((resolve) => setTimeout(resolve, 20));
  const update = writes.find((w) => w[1] === "write");
  assert.ok(update, "saving the form writes the parent record");
  assert.equal(JSON.stringify(update[2][1].line_ids), "[3,1]",
    "x2many values are saved as integer id lists, not strings");
});

test("Form arch widget attribute selects the Odoo many2many_tags chip widget", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const tags = [{ id: 4, display_name: "Urgent" }, { id: 5, display_name: "Billing" }];
  const dataset = {
    searchRead: (model) => Promise.resolve({
      records: model === "todo.task" ? [{ id: 7, tag_ids: [4, 5] }] : tags,
      total: model === "todo.task" ? 1 : tags.length
    })
  };
  const names = new sdk.DisplayNames({
    callKw: () => Promise.resolve(tags.map((t) => [t.id, t.display_name]))
  });
  const env = { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} };
  const form = new runtime.FormView({
    model: "todo.task", resId: 7, inline: true, dialog: false,
    fields: { tag_ids: { type: "many2many", comodel: "todo.tag", string: "Tags" } },
    irByType: { form: sdk.ArchCompiler.compile(
      '<form><group><field name="tag_ids" widget="many2many_tags"/></group></form>', null) },
    names, dataset, client: { callKw: () => Promise.resolve(true) }
  }, env);
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const box = h.byId("content").querySelector('[data-x2many="tag_ids"]');
  assert.ok(box && box.classList.contains("o_x2many_tags"),
    "arch widget attribute must select the many2many_tags widget");
  assert.equal(box.querySelectorAll(".o_tag").length, 2);
  assert.match(box.textContent, /Urgent/);
  assert.equal(box.querySelector('input[type="hidden"]').value, "[4,5]");
});

test("Odoo form widgets expose boolean_toggle, priority and color pickers with saved values", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const writes = [];
  const dataset = {
    searchRead: () => Promise.resolve({
      records: [{ id: 7, active: true, priority: 2, color: 3 }], total: 1
    }),
    callKw: (model, method, args) => { writes.push([model, method, args]); return Promise.resolve(true); }
  };
  const env = {
    session: { uid: 1, context: () => ({}) },
    onchange: { run: () => Promise.resolve(null) }, notify: () => {}
  };
  const arch = '<form><group><field name="active" widget="boolean_toggle"/>'
    + '<field name="priority" widget="priority"/><field name="color" widget="color"/></group></form>';
  const form = new runtime.FormView({
    model: "todo.task", resId: 7, inline: true, dialog: false,
    fields: {
      active: { type: "boolean", string: "Active" },
      priority: { type: "integer", string: "Priority" },
      color: { type: "integer", string: "Color" }
    },
    irByType: { form: sdk.ArchCompiler.compile(arch, null) },
    dataset, client: { callKw: dataset.callKw }
  }, env);
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  const toggle = root.querySelector(".o_boolean_toggle input");
  assert.ok(toggle && toggle.checked, "boolean_toggle renders a checked Odoo switch");
  assert.ok(root.querySelector(".o_boolean_toggle .o_switch"), "boolean_toggle renders the switch track");
  assert.equal(root.querySelectorAll(".o_priority_star").length, 4, "priority defaults to four stars");
  assert.equal(root.querySelectorAll(".o_priority_star.active").length, 2);
  assert.equal(root.querySelectorAll(".o_color_dot").length, 12, "color renders the Odoo 12-color palette");
  assert.equal(root.querySelectorAll(".o_color_dot[style]").length, 0,
    "color palette dots must not use inline styles under strict CSP");
  assert.equal(root.querySelector('.o_color_dot[data-value="3"]').getAttribute("aria-pressed"), "true");

  root.querySelector('.o_priority_star[data-value="3"]').click();
  assert.equal(root.querySelector('input[type="hidden"][name="priority"]').value, "3",
    "clicking a star updates the hidden priority value");
  root.querySelector('.o_color_dot[data-value="5"]').click();
  assert.equal(root.querySelector('input[type="hidden"][name="color"]').value, "5",
    "clicking a color dot updates the hidden color value");
  form.save();
  await new Promise((resolve) => setTimeout(resolve, 20));
  const update = writes.find((w) => w[1] === "write");
  assert.ok(update, "saving the form writes the parent record");
  assert.equal(update[2][1].priority, 3);
  assert.equal(update[2][1].color, 5);
});

test("Control panel pager provides Odoo first, previous, next and last page controls", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const search = { offset: 0, limit: 20, setOffset: (v) => { search.offset = v; } };
  const panel = new runtime.ControlPanel({
    store: new runtime.Store({ total: 45 }), search, title: "Tasks",
    renderActiveView: () => panel.render()
  }, env);
  panel.mount(h.byId("content"));
  assert.match(h.html("content"), /o_pager_value">1-20 \/ 45/);
  const last = h.byId("content").querySelector('[data-action="cp-page-last"]');
  assert.ok(last, "pager exposes a last-page control");
  last.click();
  assert.equal(search.offset, 40, "last page aligns to the page stride");
  assert.match(h.html("content"), /o_pager_value">41-45 \/ 45/);
  assert.notEqual(h.byId("content").querySelector('[data-action="cp-page-next"]').getAttribute("disabled"), null);
  h.byId("content").querySelector('[data-action="cp-page-first"]').click();
  assert.equal(search.offset, 0, "first page returns to the first record");
});

test("Odoo typed form widgets render safe monetary, percentage, contact, url and image controls", () => {
  const h = createHarness({ deferApp: true });
  const widgets = h.sandbox.jodooRuntime.widgets;
  const options = { action: "field-change" };
  const monetaryMeta = { type: "float", widget: "monetary", symbol: "$" };
  const monetary = widgets.html("price", monetaryMeta, "12.5", false, false, options);
  assert.match(monetary, /o_field_monetary/);
  assert.match(monetary, /o_currency_symbol">\$</);
  assert.equal(widgets.read({ value: "12.5" }, monetaryMeta), 12.5);
  const percentageMeta = { type: "float", widget: "percentage" };
  const percentage = widgets.html("rate", percentageMeta, "7.5", false, false, options);
  assert.match(percentage, /o_field_percentage/);
  assert.match(percentage, /o_percentage_symbol/);
  assert.equal(widgets.read({ value: "7.5" }, percentageMeta), 7.5);
  assert.match(widgets.html("email", { type: "char", widget: "email" }, "a@b.com", false, false, options),
    /type="email" class="o_field_email"/);
  assert.match(widgets.html("phone", { type: "char", widget: "phone" }, "+1", false, false, options),
    /type="tel" class="o_field_phone"/);
  const urlMeta = { type: "char", widget: "url" };
  const url = widgets.html("website", urlMeta, "https://example.com", false, false, options);
  assert.match(url, /o_field_url_link" href="https:\/\/example\.com"/);
  assert.match(url, /rel="noopener noreferrer"/);
  assert.ok(!widgets.html("website", urlMeta, "javascript:alert(1)", false, false, options)
    .includes("<a"), "url widget must not turn unsafe protocols into links");
  const imageMeta = { type: "char", widget: "image" };
  const image = widgets.html("avatar", imageMeta, "/web/content/7", false, false, options);
  assert.match(image, /<img src="\/web\/content\/7"/);
  assert.ok(!widgets.html("avatar", imageMeta, '"><script>alert(1)</script>', false, false, options)
    .includes("<img"), "image widget must only render same-origin attachment URLs");
});

test("Form arch widgets force widget behavior and appearance over default field components", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const writes = [];
  const dataset = {
    searchRead: () => Promise.resolve({
      records: [{ id: 9, active: false, flag: true, rating: 3, amount: 12.5, email: "a@b.com" }],
      total: 1
    }),
    callKw: (model, method, args) => { writes.push([model, method, args]); return Promise.resolve(true); }
  };
  const env = {
    session: { uid: 1, context: () => ({}) },
    onchange: { run: () => Promise.resolve(null) }, notify: () => {}
  };
  const arch = '<form><group><field name="active"/><field name="flag" widget="boolean_toggle"/>'
    + '<field name="rating" widget="priority"/><field name="amount" widget="percentage"/>'
    + '<field name="email" widget="email"/></group></form>';
  const form = new runtime.FormView({
    model: "todo.task", resId: 9, inline: true, dialog: false,
    fields: {
      active: { type: "boolean", string: "Active" },
      flag: { type: "boolean", string: "Flag" },
      rating: { type: "integer", string: "Rating" },
      amount: { type: "float", string: "Amount" },
      email: { type: "char", string: "Email" }
    },
    irByType: { form: sdk.ArchCompiler.compile(arch, null) },
    dataset, client: { callKw: dataset.callKw }
  }, env);
  form.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  const active = root.querySelector('[data-field-wrap="active"]');
  assert.ok(active.querySelector('input[type="checkbox"]'), "boolean default renders a checkbox");
  assert.ok(!active.querySelector(".o_boolean_toggle"), "boolean default is not the toggle widget");
  const flag = root.querySelector('[data-field-wrap="flag"]');
  assert.ok(flag.querySelector(".o_boolean_toggle .o_switch"),
    "widget boolean_toggle forces the switch appearance over the boolean default");
  assert.equal(flag.querySelector('input[type="checkbox"]').checked, true);
  assert.equal(root.querySelectorAll('[data-field-wrap="rating"] .o_priority_star').length, 4);
  assert.equal(root.querySelectorAll('[data-field-wrap="rating"] .o_priority_star.active').length, 3);
  assert.ok(root.querySelector('[data-field-wrap="amount"] .o_percentage_symbol'));
  assert.ok(root.querySelector('[data-field-wrap="email"] input[type="email"]'));
  assert.equal(form.binder.fields.rating.widget, "priority",
    "the binder must read and write fields through their arch widget override");
  root.querySelector('[data-field-wrap="rating"] .o_priority_star[data-value="4"]').click();
  const email = root.querySelector('[data-field-wrap="email"] input[name="email"]');
  email.value = "updated@example.com";
  email.fireInput();
  assert.equal(form.record.get("rating"), 4);
  assert.equal(form.record.get("email"), "updated@example.com");
  form.save();
  await new Promise((resolve) => setTimeout(resolve, 20));
  const update = writes.find((w) => w[1] === "write");
  assert.ok(update, "saving the form writes the parent record");
  assert.equal(update[2][1].rating, 4);
  assert.equal(update[2][1].email, "updated@example.com");
  assert.equal(form.record.get("amount"), 12.5,
    "untouched widget fields keep their typed value");
});

test("Kanban view renders Odoo group counters, colour strips and priority stars", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const records = [
    { id: 1, display_name: "Alpha", stage: "todo", color: 2, priority: 3 },
    { id: 2, display_name: "Beta", stage: "todo", color: 5, priority: 0 }
  ];
  const env = { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} };
  const store = new runtime.Store({});
  const view = new runtime.KanbanView({
    model: "todo.task",
    state: store.data, store,
    names: new sdk.DisplayNames(null),
    search: { groupby: "stage", aggregate: "__count", limit: 20, offset: 0 },
    fields: {
      display_name: { type: "char", string: "Task" },
      stage: { type: "selection", string: "Stage", selection: [["todo", "Todo"]] },
      color: { type: "integer", string: "Color" },
      priority: { type: "integer", string: "Priority" }
    },
    irByType: { kanban: sdk.ArchCompiler.compile('<kanban><field name="display_name"/></kanban>', null) },
    dataset: { searchRead: () => Promise.resolve({ records, total: records.length }) },
    client: { callKw: () => Promise.resolve(true) }
  }, env);
  view.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  assert.equal(root.querySelectorAll(".o_kanban_counter")[0].textContent, "2",
    "Odoo kanban groups show a record counter");
  assert.ok(root.querySelector(".o_kanban_card.o_kanban_record.o_kanban_color_2"),
    "kanban cards carry the Odoo colour-strip class");
  assert.equal(root.querySelector(".o_kanban_priority").textContent, "\u2605\u2605\u2605",
    "kanban cards expose Odoo priority stars");
});

test("Kanban columns come from server selection metadata and honour arch default_group_by", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const records = [
    { id: 1, display_name: "Alpha", state: "todo" },
    { id: 2, display_name: "Beta", state: "in_progress" }
  ];
  const env = { session: { uid: 1 }, notify: () => {} };
  const store = new runtime.Store({});
  const view = new runtime.KanbanView({
    model: "todo.task",
    state: store.data, store,
    names: new sdk.DisplayNames(null),
    search: { aggregate: "__count", limit: 20, offset: 0 },
    fields: {
      display_name: { type: "char", string: "Task" },
      priority: { type: "selection", string: "Priority",
        selection: [["low", "Low"], ["normal", "Normal"], ["high", "High"]] },
      state: { type: "selection", string: "Status", selection: [
        ["todo", "To Do"], ["in_progress", "In Progress"], ["done", "Done"],
        ["cancelled", "Cancelled"]] }
    },
    irByType: { kanban: sdk.ArchCompiler.compile(
      '<kanban default_group_by="state"><field name="display_name"/><field name="state"/></kanban>',
      null) },
    dataset: { searchRead: () => Promise.resolve({ records, total: records.length }) },
    client: { callKw: () => Promise.resolve(true) }
  }, env);
  view.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  assert.deepEqual(
    Array.from(root.querySelectorAll(".o_kanban_header h4")).map((n) => n.textContent),
    ["To Do", "In Progress", "Done", "Cancelled"],
    "arch default_group_by wins over the first selection field and every declared value is a column");
  assert.deepEqual(
    Array.from(root.querySelectorAll(".o_kanban_counter")).map((n) => n.textContent),
    ["1", "1", "0", "0"], "empty selection columns still render with a zero counter");
});

test("project addon ships a js_class kanban renderer that decorates cards from field metadata", async () => {
  const fs = require("node:fs");
  const path = require("node:path");
  const vm = require("node:vm");
  const { ROOT } = require("./dom-harness");
  const source = fs.readFileSync(
    path.join(ROOT, "addons/project/static/src/js/project_board.js"), "utf8");
  for (const banned of ["COLUMNS", "PRIORITIES", "STATES", "To Do", "In Progress",
    "Cancelled", "jodooComponents", "project-columns", "project-modal"])
    assert.equal(source.includes(banned), false,
      "the project asset must not redefine the page or hardcode selection lists: " + banned);

  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  vm.runInContext(source, h.sandbox, { filename: "project_board.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("project_board"), true, "project registers a js_class view description");
  assert.equal(views.contains("kanban"), true, "the generic kanban description stays intact");
  const arch = '<kanban js_class="project_board" default_group_by="state">'
    + '<field name="display_name"/><field name="state"/><field name="priority"/>'
    + '<field name="project_id"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView, "js_class resolves the addon renderer");
  assert.equal(descr.type, "kanban");

  const records = [{ id: 1, display_name: "Alpha", state: "todo", priority: "high", project_id: 7 }];
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "project.task",
    state: store.data, store,
    names: new sdk.DisplayNames(null),
    search: { aggregate: "__count", limit: 20, offset: 0 },
    fields: {
      display_name: { type: "char", string: "Task" },
      state: { type: "selection", string: "Status",
        selection: [["todo", "To Do"], ["done", "Done"]] },
      priority: { type: "selection", string: "Priority",
        selection: [["low", "Low"], ["normal", "Normal"], ["high", "High"]] },
      project_id: { type: "many2one", string: "Project", comodel: "project.project" }
    },
    irByType: { kanban: sdk.ArchCompiler.compile(arch, null) },
    dataset: { searchRead: () => Promise.resolve({ records, total: records.length }) },
    client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, notify: () => {} });
  view.mount(h.byId("content"));
  await new Promise((resolve) => setTimeout(resolve, 20));
  const root = h.byId("content");
  assert.deepEqual(
    Array.from(root.querySelectorAll(".o_kanban_header h4")).map((n) => n.textContent),
    ["To Do", "Done"], "the addon renderer inherits selection-driven columns");
  const badges = Array.from(root.querySelectorAll(".o_project_badge")).map((n) => n.textContent);
  assert.ok(badges.includes("High"), "card decoration uses the server selection label");
  assert.ok(root.querySelector(".o_kanban_card"), "the generic kanban card layout is preserved");
});

test("Cog archive semantics treat a missing active field as active", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const cog = new runtime.Cog({
    model: "todo.task",
    store: new runtime.Store({
      fields: { active: { type: "boolean" } }, records: [{ id: 1 }]
    }),
    getSelectedIds: () => [1],
    dataset: { callKw: () => Promise.resolve(true) }
  }, env);
  const markup = cog.html();
  assert.equal(markup.includes('data-item="archive"'), true,
    "records without an explicit active field default to active");
  assert.equal(markup.includes('data-item="unarchive"'), false);
});

test("web.Cog renders its dropdown from a QWeb template with escaped item data", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  assert.ok(runtime.templates["web.Cog"], "web.Cog template must be registered");
  assert.equal(Object.prototype.hasOwnProperty.call(runtime.Cog.prototype, "html"), false,
    "Cog must render through its template, not an html() override");
  runtime.cogRegistry.add("custom:hostile", {
    label: "<b>Run</b>", icon: "fa-cog", cls: 'x" y', sequence: 15,
    run: () => undefined
  });
  const cog = new runtime.Cog({
    model: "todo.task",
    getSelectedIds: () => [1, 2],
    dataset: { callKw: () => Promise.resolve(true) }
  }, env);
  const markup = cog.html();
  assert.match(markup, /class="o_dropdown o_cog"/);
  assert.match(markup, /data-group="print"/);
  assert.match(markup, /data-group="actions"/);
  assert.match(markup, /data-item="custom:hostile"/);
  assert.match(markup, /o_cog_selection_count/);
  assert.match(markup, /o_dropdown_divider/);
  assert.match(markup, /&lt;b&gt;Run&lt;\/b&gt;/);
  assert.ok(!markup.includes("<b>Run</b>"));
  assert.match(markup, /class="o_menu_item x&quot; y"/);
  assert.match(markup, /<i class="fa fa-cog" aria-hidden="true"><\/i>/);
  cog.open = true;
  assert.match(cog.html(), /<details class="o_dropdown o_cog" open/);
  const empty = new runtime.Cog({
    model: "todo.task",
    getSelectedIds: () => [],
    dataset: { callKw: () => Promise.resolve(true) }
  }, env);
  assert.match(empty.html(), /<div class="o_cog_empty">No actions<\/div>/);
  runtime.cogRegistry.remove("custom:hostile");
});

test("Component.updateProps runs onWillUpdateProps before re-render and skips unchanged props", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  const order = [];
  let renders = 0;
  class Child extends runtime.Component {
    static get viewType() { return "child"; }
    constructor(props, env) {
      super(props, env);
      this.state.count = 7;
    }
    onWillUpdateProps(next, prev) {
      order.push(["hook", next.label, prev.label, this.props.label]);
    }
    html() {
      renders++;
      order.push(["render", this.props.label, this.state.count]);
      return '<span data-region="label">' + this.props.label + "</span>";
    }
  }
  const initial = { label: "A" };
  const child = new Child(initial, null);
  child.mount(host);
  assert.equal(renders, 1);
  child.updateProps({ label: "B" });
  assert.deepEqual(JSON.parse(JSON.stringify(order)), [
    ["render", "A", 7],
    ["hook", "B", "A", "A"],
    ["render", "B", 7]
  ]);
  assert.equal(child.props.label, "B");
  assert.equal(initial.label, "A", "previous props object must not be mutated");
  assert.equal(host.querySelector('[data-region="label"]').textContent, "B");
  assert.equal(child.state.count, 7, "props update must preserve local state");
  child.updateProps({ label: "B" });
  assert.equal(renders, 2, "identical props must not trigger a re-render");
  assert.equal(order.length, 3);
});

test("Component error boundary renders escaped fallback and keeps sibling components interactive", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  const errors = [];
  const originalConsole = h.sandbox.console;
  h.sandbox.console = { error: (...args) => errors.push(args.map(String).join(" ")),
    warn() {}, log() {} };
  try {
    let brokenRenders = 0;
    class Broken extends runtime.Component {
      static get viewType() { return "broken"; }
      html() { brokenRenders++; throw new Error("bad <b>"); }
    }
    class Good extends runtime.Component {
      static get viewType() { return "good"; }
      constructor(props, env) { super(props, env); this.state.n = 0; }
      html() {
        return '<button type="button" data-action="inc">n:' + this.state.n + "</button>";
      }
      onAction(action) {
        if (action === "inc") this.setState({ n: this.state.n + 1 });
      }
    }
    class Parent extends runtime.Component {
      static get viewType() { return "parent"; }
      constructor(props, env) {
        super(props, env);
        this.add(new Broken({}, env), "broken");
        this.add(new Good({}, env), "good");
      }
      html() {
        return '<div data-slot="broken"></div><div data-slot="good"></div>';
      }
    }
    const parent = new Parent({}, null);
    parent.mount(host);
    assert.equal(brokenRenders, 1);
    const fallback = host.querySelector(".o_component_error");
    assert.ok(fallback, "default error boundary must render a contained fallback");
    assert.match(h.html("content"), /bad &lt;b>/,
      "fallback error text must be escaped");
    assert.equal(errors.length, 1);
    assert.match(errors[0], /broken/);
    assert.match(errors[0], /render/);
    host.querySelector("[data-action=inc]").click();
    assert.equal(host.querySelector("[data-action=inc]").textContent, "n:1",
      "sibling components must remain interactive after a render failure");
    assert.equal(brokenRenders, 1, "a failed component must not re-render endlessly");
    parent.unmount();
  } finally {
    h.sandbox.console = originalConsole;
  }
});

test("Component custom onError renders its fallback and recovers on a later props update", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  const errors = [];
  const originalConsole = h.sandbox.console;
  h.sandbox.console = { error: (...args) => errors.push(args.map(String).join(" ")),
    warn() {}, log() {} };
  try {
    let infos = [];
    class Faulty extends runtime.Component {
      static get viewType() { return "faulty"; }
      html() {
        if (this.props.fail) throw new Error("boom");
        return '<p data-region="ok">ok</p>';
      }
      onError(error, info) {
        infos.push(info);
        return '<p data-error="faulty">' + error.message + "</p>";
      }
    }
    const faulty = new Faulty({ fail: true }, null);
    faulty.mount(host);
    assert.equal(host.querySelector('[data-error="faulty"]').textContent, "boom");
    assert.equal(infos.length, 1);
    assert.equal(infos[0].phase, "render");
    assert.equal(infos[0].component, "faulty");
    assert.equal(errors.length, 1);
    assert.ok(faulty.lastError, "the contained error is retained for inspection");
    faulty.updateProps({ fail: false });
    assert.equal(host.querySelector('[data-region="ok"]').textContent, "ok");
    assert.equal(faulty.lastError, null, "a successful render clears the retained error");
    faulty.unmount();
  } finally {
    h.sandbox.console = originalConsole;
  }
});

test("patchHtml reconciles data-slot hosts and regions across template changes", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  let childA;
  let childB;
  class Leaf extends runtime.Component {
    static get viewType() { return "leaf"; }
    html() { return '<span data-region="leaf">' + this.props.name + "</span>"; }
  }
  class Shell extends runtime.Component {
    static get viewType() { return "shell"; }
    constructor(props, env) {
      super(props, env);
      this.state = Object.assign({ mode: "a", status: "one", extra: false }, props);
      childA = new Leaf({ name: "A" }, env);
      childB = new Leaf({ name: "B" }, env);
      this.add(childA, "slot-a");
      this.add(childB, "slot-b");
    }
    html() {
      let markup = '<div data-region="status">' + this.state.status + "</div>";
      if (this.state.extra) markup += '<div data-region="extra">extra</div>';
      if (this.state.mode === "a") markup += '<div data-slot="slot-a"></div>';
      if (this.state.mode === "b") markup += '<div data-slot="slot-b"></div>';
      return markup;
    }
  }
  const shell = new Shell({}, null);
  shell.mount(host);
  assert.equal(childA.mounted, true);
  assert.equal(childB.mounted, false);
  const hostA = host.querySelector('[data-slot="slot-a"]');
  hostA.setAttribute("data-kept", "1");
  const leafNode = hostA.querySelector('[data-region="leaf"]');
  shell.setState({ status: "two" });
  assert.equal(host.querySelector('[data-region="status"]').textContent, "two");
  assert.equal(host.querySelector('[data-region="extra"]'), null);
  assert.equal(host.querySelector('[data-slot="slot-a"]').getAttribute("data-kept"), "1",
    "unchanged slot hosts stay live across a region-only patch");
  assert.equal(host.querySelector('[data-slot="slot-a"] [data-region="leaf"]'), leafNode);
  shell.setState({ mode: "b", extra: true });
  assert.equal(childA.mounted, false, "removing a slot host unmounts its child");
  assert.equal(childB.mounted, true, "adding a slot host mounts its child");
  assert.equal(host.querySelector('[data-slot="slot-a"]'), null);
  assert.equal(host.querySelector('[data-region="extra"]').textContent, "extra",
    "a template-added region appears on the next patch");
  assert.equal(host.querySelector('[data-slot="slot-b"] [data-region="leaf"]').textContent, "B");
  shell.setState({ mode: "none" });
  assert.equal(childB.mounted, false, "the last removed slot unmounts its child");
  assert.equal(host.querySelector('[data-slot="slot-b"]'), null);
  shell.unmount();
});

test("Component routes effect and event failures to onError", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  const errors = [];
  const originalConsole = h.sandbox.console;
  h.sandbox.console = { error: (...args) => errors.push(args.map(String).join(" ")),
    warn() {}, log() {} };
  try {
    const phases = [];
    class EffectFragile extends runtime.Component {
      static get viewType() { return "effect-fragile"; }
      constructor(props, env) {
        super(props, env);
        this.flag = this.useState({ v: 0 });
      }
      html() { return '<p data-region="ok">ok</p>'; }
      onMounted() {
        this.effect(() => {
          if (this.flag.v > 0) throw new Error("fx boom");
        });
      }
      onError(error, info) {
        phases.push([info.phase, error.message]);
        return '<p data-error="effect">contained</p>';
      }
    }
    const effectFragile = new EffectFragile({}, null);
    effectFragile.mount(host);
    await h.settle(2);
    assert.deepEqual(JSON.parse(JSON.stringify(phases)), []);
    effectFragile.flag.v = 1;
    await h.settle(2);
    assert.deepEqual(JSON.parse(JSON.stringify(phases)), [["effect", "fx boom"]]);
    assert.equal(host.querySelector('[data-error="effect"]').textContent, "contained");

    class ClickFragile extends runtime.Component {
      static get viewType() { return "click-fragile"; }
      html() { return '<button type="button" data-action="explode">boom</button>'; }
      onAction(action) { if (action === "explode") throw new Error("click boom"); }
      onError(error, info) {
        phases.push([info.phase, error.message]);
        return '<p data-error="click">contained</p>';
      }
    }
    const clickFragile = new ClickFragile({}, null);
    clickFragile.mount(host);
    host.querySelector('[data-action="explode"]').click();
    assert.deepEqual(JSON.parse(JSON.stringify(phases)), [
      ["effect", "fx boom"], ["event", "click boom"]
    ]);
    assert.equal(host.querySelector('[data-error="click"]').textContent, "contained");
    assert.equal(errors.length, 2);

    class PropsFragile extends runtime.Component {
      static get viewType() { return "props-fragile"; }
      html() { return '<p data-region="label">' + this.props.label + "</p>"; }
      onWillUpdateProps() { throw new Error("hook boom"); }
      onError(error, info) {
        phases.push([info.phase, error.message]);
        return '<p data-error="props">contained</p>';
      }
    }
    const propsFragile = new PropsFragile({ label: "A" }, null);
    propsFragile.mount(host);
    assert.doesNotThrow(() => propsFragile.updateProps({ label: "B" }));
    assert.deepEqual(JSON.parse(JSON.stringify(phases)), [
      ["effect", "fx boom"], ["event", "click boom"], ["props", "hook boom"]
    ]);
    assert.equal(host.querySelector('[data-region="label"]').textContent, "B");
    assert.equal(errors.length, 3);
    propsFragile.unmount();
    clickFragile.unmount();
    effectFragile.unmount();
  } finally {
    h.sandbox.console = originalConsole;
  }
});

test("Mail activities, discuss and chatter render from QWeb templates without JS-built structural markup", () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/mail/static/src/js/mail_components.js"), "utf8");
  const sections = [
    ["MailActivities", "class MailActivities extends MailComponent",
      "class MailDiscuss extends MailComponent", "mail.Activities",
      ["mail.Activities", "mail.ActivityScheduleForm", "mail.ActivityList",
        "mail.ActivityCard"]],
    ["MailDiscuss", "class MailDiscuss extends MailComponent",
      "class MailActivityBoard extends runtime.KanbanView", "mail.Discuss",
      ["mail.Discuss", "mail.DiscussCreateForm", "mail.DiscussChannels",
        "mail.DiscussChannel", "mail.DiscussMessages", "mail.DiscussMessage",
        "mail.DiscussComposer"]],
    ["MailChatter", "class MailChatter extends MailComponent",
      "class MailActivities extends MailComponent", "mail.Chatter",
      ["mail.Chatter", "mail.ChatterMessages", "mail.ChatterMessage",
        "mail.ChatterComposer", "mail.ChatterFollowers", "mail.ChatterActivities",
        "mail.ChatterScheduleForm"]]
  ];
  const xml = fs.readFileSync(
    path.join(__dirname, "../../addons/mail/static/src/xml/mail_views.xml"), "utf8");
  for (const [label, from, to, templateName, templates] of sections) {
    const start = source.indexOf(from);
    const end = source.indexOf(to);
    assert.ok(start > 0 && end > start, label + " section must exist");
    const section = source.slice(start, end);
    assert.ok(section.includes('static get template() { return "' + templateName + '"; }'),
      label + " must declare its template");
    assert.equal(/html\(\)\s*\{/.test(section), false,
      label + " must not override html()");
    assert.equal(/escapeHtml\(/.test(section), false,
      label + " must not build structural markup or escaping in JavaScript");
    for (const name of templates)
      assert.ok(xml.includes('t-name="' + name + '"'), "missing template " + name);
  }
});

test("ActionContainer renders from a QWeb template and mounts children through data-slot hosts", () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/action-container.js"), "utf8");
  assert.ok(source.includes('static get template() { return "web.ActionContainer"; }'),
    "ActionContainer must declare its QWeb template");
  assert.equal(/html\(\)\s*\{/.test(source), false,
    "ActionContainer must not override html()");
  assert.equal(/escapeHtml\(/.test(source), false,
    "ActionContainer must not build structural markup or escaping in JavaScript");
  assert.equal(/innerHTML/.test(source), false,
    "ActionContainer must not write raw innerHTML");
  const xml = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/src/xml/web_views.xml"), "utf8");
  const start = xml.indexOf('<t t-name="web.ActionContainer">');
  const end = xml.indexOf('<t t-name="web.WithSearch">');
  assert.ok(start > 0 && end > start, "web.ActionContainer template must exist");
  const template = xml.slice(start, end);
  for (const token of ['data-slot="controlPanel"', 'data-slot="content"',
    'id="search-bar"', 'id="content"', 'data-shell-surface="chrome.control_panel"',
    'data-shell-surface="chrome.workspace"'])
    assert.ok(template.includes(token), "web.ActionContainer missing " + token);
  const shell = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/index.html"), "utf8");
  assert.ok(shell.includes('class="o_action_container"'),
    "shell must provide the action container region");
  const hosts = shell.slice(shell.indexOf('class="o_action_container"'),
    shell.indexOf('id="modal"'));
  assert.ok(hosts.includes('data-slot="controlPanel"') && hosts.includes('data-slot="content"'),
    "shell action container must declare its [data-slot] hosts");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const root = h.byId("action-container");
  assert.ok(root, "shell must expose the action container root");
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const panel = new runtime.ControlPanel({
    store: new runtime.Store({ total: 2 }),
    search: { offset: 0, limit: 20 }, title: "Tasks"
  }, env);
  const container = new runtime.ActionContainer({
    store: new runtime.Store({}), viewBuilder: { current: () => null, destroy() {} },
    controlPanel: panel
  }, env);
  container.mount(root);
  const controlHost = root.querySelector('[data-slot="controlPanel"]');
  const contentHost = root.querySelector('[data-slot="content"]');
  assert.equal(container.el, root, "ActionContainer must own the template root");
  assert.equal(container.hosts.controlPanel, controlHost, "controlPanel host must come from data-slot");
  assert.equal(container.hosts.content, contentHost, "content host must come from data-slot");
  assert.ok(controlHost.querySelector(".o_control_panel_breadcrumb"),
    "ControlPanel must be composed into its [data-slot] host");
  assert.ok(container.children.some((entry) => entry.slot === "controlPanel" && entry.child === panel),
    "ControlPanel must be registered as a named child");
  container.render();
  assert.equal(root.querySelector('[data-slot="controlPanel"]'), controlHost,
    "re-render must preserve live slot hosts");
  assert.ok(controlHost.querySelector(".o_control_panel_breadcrumb"),
    "re-render must preserve mounted children");
  assert.equal(container.html(), runtime.renderTemplate("web.ActionContainer", container.templateScope()),
    "ActionContainer must render its template");
  container.unmount();
  assert.equal(h.byId("action-container"), root, "unmount must keep the shell root in the DOM");
  assert.equal(panel.mounted, false, "unmount must unmount composed children");
});

test("List, kanban empty states and selection options render from QWeb partials", () => {
  const staticDir = path.join(__dirname, "../../addons/web/static");
  const xml = fs.readFileSync(path.join(staticDir, "src/xml/web_views.xml"), "utf8");
  assert.ok(xml.includes('<t t-name="web.EmptyState">'), "missing web.EmptyState partial");
  assert.ok(xml.includes('<t t-name="web.FieldSelectionOptions">'),
    "missing web.FieldSelectionOptions partial");
  const listTemplate = xml.slice(xml.indexOf('<t t-name="web.ListView">'),
    xml.indexOf('<t t-name="web.KanbanView">'));
  const kanbanTemplate = xml.slice(xml.indexOf('<t t-name="web.KanbanView">'),
    xml.indexOf('<t t-name="web.GraphView">'));
  const selectionTemplate = xml.slice(xml.indexOf('<t t-name="web.FieldSelection">'),
    xml.indexOf('<t t-name="web.FieldInteger">'));
  assert.ok(listTemplate.includes('t-call="web.EmptyState"'),
    "web.ListView must invoke the EmptyState partial");
  assert.ok(kanbanTemplate.includes('t-call="web.EmptyState"'),
    "web.KanbanView must invoke the EmptyState partial");
  assert.ok(selectionTemplate.includes('t-call="web.FieldSelectionOptions"'),
    "web.FieldSelection must invoke the options partial");
  assert.equal(/emptyHtml\(\)/.test(fs.readFileSync(
    path.join(staticDir, "runtime/list-view.js"), "utf8")), false,
    "ListView must not build its empty state in JavaScript");
  assert.equal(/emptyStateHtml\(\)/.test(fs.readFileSync(
    path.join(staticDir, "runtime/kanban-view.js"), "utf8")), false,
    "KanbanView must not build its empty state in JavaScript");
  assert.equal(/optionsHtml\(\)/.test(fs.readFileSync(
    path.join(staticDir, "runtime/fields.js"), "utf8")), false,
    "FieldSelection must not build options in JavaScript");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const escaped = runtime.renderTemplate("web.EmptyState", {
    title: "<img src=x>", message: "<script>alert(1)</script>"
  });
  assert.match(escaped, /class="empty-state"/);
  assert.match(escaped, /&lt;img src=x&gt;/);
  assert.equal(escaped.includes("<script>"), false);
  assert.match(escaped, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/);

  const FieldSelection = runtime.fieldComponentRegistry.get("selection");
  const field = new FieldSelection({
    name: "state", value: "<done>",
    meta: { selection: [["draft", "Draft"], ["<done>", "<Done> & Co"]] }
  }, {});
  const markup = field.html();
  assert.match(markup, /<option value="draft">Draft<\/option>/);
  assert.match(markup, /<option value="&lt;done&gt;" selected="">&lt;Done&gt; &amp; Co<\/option>/);
  assert.equal((markup.match(/selected/g) || []).length, 1,
    "only the matching selection option may be selected");
});

test("FormView renders statusbar, buttons, groups, attachments and chatter from QWeb partials", () => {
  const staticDir = path.join(__dirname, "../../addons/web/static");
  const source = fs.readFileSync(path.join(staticDir, "runtime/form-view.js"), "utf8");
  for (const method of ["statusbarPillsHtml", "statusbarHtml", "formButtonsHtml",
    "formGroupsHtml", "attachmentsHtml", "chatterMessagesHtml", "chatterHtml"])
    assert.equal(new RegExp(method + "\\(\\)").test(source), false,
      "FormView must not build " + method + " in JavaScript");
  const xml = fs.readFileSync(path.join(staticDir, "src/xml/web_views.xml"), "utf8");
  const form = xml.slice(xml.indexOf('<t t-name="web.FormView">'),
    xml.indexOf('<t t-name="web.ListView">'));
  assert.equal(/t-out="(statusbar|formButtons|formGroups|attachments|chatter)Html\(\)"/.test(form),
    false, "web.FormView must call QWeb partials instead of *Html() fragments");
  for (const partial of ["web.FormStatusbar", "web.FormButtons", "web.FormGroup",
    "web.FormField", "web.FormAttachments", "web.FormChatter"])
    assert.ok(xml.includes('<t t-name="' + partial + '">'), "missing partial " + partial);
  assert.ok(form.includes('t-call="web.FormStatusbar"')
    && form.includes('t-call="web.FormButtons"')
    && form.includes('t-call="web.FormGroup"')
    && form.includes('t-call="web.FormAttachments"')
    && form.includes('t-call="web.FormChatter"'),
    "web.FormView must use the Form partials");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const statusbar = runtime.renderTemplate("web.FormStatusbar", {
    statusbarPills: () => [{ field: "state", code: "done", label: "<Done>",
      stateClass: " o_state_done", active: true }]
  });
  assert.match(statusbar, /class="o_form_statusbar"/);
  assert.ok(statusbar.indexOf('class="o_statusbar_buttons"')
    < statusbar.indexOf('class="o_statusbar_status"'),
    "form header buttons must precede the status bar");
  assert.match(statusbar, /data-action="statusbar"/);
  assert.match(statusbar, /class="o_statusbar_pill active o_state_done"/);
  assert.match(statusbar, /data-field="state" data-value="done"/);
  assert.match(statusbar, /&lt;Done&gt;</);
  const buttons = runtime.renderTemplate("web.FormButtons", { id: 7 });
  assert.match(buttons, /data-action="delete"/);
  assert.match(buttons, /data-action="save"/);
  const attachments = runtime.renderTemplate("web.FormAttachments", {
    attachmentPanel: () => true,
    attachmentLinks: () => [{ url: "/web/content/1?download=true", name: "<spec>.pdf" }]
  });
  assert.match(attachments, /&lt;spec&gt;\.pdf/);
  assert.match(attachments, /data-action="attachment-upload"/);
  const chatter = runtime.renderTemplate("web.FormChatter", {
    chatterEnabledForRecord: () => true,
    embeddedChatterComponent: () => null,
    chatterMessageDescriptors: () => [{ kind: "comment", subject: "<Subject>",
      body: "Hello & welcome", tracked_field: null, trackedText: "" }]
  });
  assert.match(chatter, /&lt;Subject&gt;/);
  assert.match(chatter, /Hello &amp; welcome/);
  assert.match(chatter, /data-action="chatter-post"/);
});

test("Form buttons render only when a record exists", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const fields = {
    name: { type: "char", string: "Name" },
    state: { type: "selection", string: "State", selection: [["todo", "Todo"], ["done", "Done"]] }
  };
  const ir = sdk.ArchCompiler.compile(
    '<form><header><button name="action_done" string="Done" type="object"/></header>'
      + '<group><field name="name"/><field name="state" widget="statusbar"/></group></form>', null);
  const dataset = {
    searchRead: () => Promise.resolve({ records: [{ id: 7, name: "Task A", state: "todo" }], total: 1 })
  };
  const env = { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} };
  const makeForm = (resId) => new runtime.FormView({
    model: "todo.task", resId, inline: true, dialog: false,
    fields, irByType: { form: ir }, dataset, client: { callKw: () => Promise.resolve(true) }
  }, env);
  const root = h.byId("content");
  const empty = makeForm(null);
  empty.mount(root);
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.equal(root.querySelector(".o_statusbar_buttons").querySelectorAll("button").length, 0,
    "form header buttons must not render without a record");
  assert.equal(runtime.renderTemplate("web.FormButtons", { id: null }).includes("data-action="), false,
    "form action buttons must not render without a record");

  while (root.firstChild) root.removeChild(root.firstChild);
  const existing = makeForm(7);
  existing.mount(root);
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.ok(root.querySelector(".o_statusbar_buttons").querySelectorAll("button").length > 0,
    "form header buttons must render when a record exists");
  assert.match(runtime.renderTemplate("web.FormButtons", { id: 7 }), /data-action="save"/);
});

test("§10.4.3 form button_box renders statinfo buttons and evaluates button context on click", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const calls = [];
  const ir = sdk.ArchCompiler.compile(
    '<form><div name="button_box" class="oe_button_box">'
      + '<button class="oe_stat_button o_res_partner_tip_opp" type="object"'
      + ' name="action_view_opportunity" icon="fa-star"'
      + " context=\"{'default_partner_id': active_id, 'default_type':'opportunity'}\">"
      + '<field string="Opportunities" name="opportunity_count" widget="statinfo"/>'
      + '</button></div><field name="name"/></form>', null);
  const form = new runtime.FormView({
    model: "res.partner", resId: 7, inline: true, dialog: false,
    fields: {
      name: { type: "char", string: "Name" },
      opportunity_count: { type: "integer", string: "Opportunities" }
    },
    irByType: { form: ir },
    dataset: {
      searchRead: () => Promise.resolve({
        records: [{ id: 7, name: "Acme", opportunity_count: 12 }], total: 1
      }),
      callButton: (model, name, args, kw) => {
        calls.push({ model, name, args, kw });
        return Promise.resolve(false);
      }
    },
    client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} });
  const root = h.byId("content");
  form.mount(root);
  await new Promise((resolve) => setTimeout(resolve, 20));
  const box = root.querySelector(".o_form_button_box");
  assert.ok(box && box.classList.contains("oe_button_box"));
  const stat = box.querySelector("button.oe_stat_button");
  assert.ok(stat, "button_box must render stat buttons");
  assert.equal(stat.querySelector(".o_stat_value").textContent, "12");
  assert.equal(stat.querySelector(".o_stat_text").textContent, "Opportunities");
  assert.ok(stat.querySelector(".fa-star"));
  assert.equal(stat.getAttribute("data-object-button"), "action_view_opportunity");
  assert.equal(root.querySelectorAll('[data-field-wrap="opportunity_count"]').length, 0,
    "statinfo field must not render as an editable form field");
  stat.click();
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(calls.length, 1);
  assert.equal(calls[0].name, "action_view_opportunity");
  assert.deepEqual(Array.from(calls[0].args[0]), [7]);
  assert.equal(calls[0].kw.context.default_partner_id, 7);
  assert.equal(calls[0].kw.context.default_type, "opportunity");
});

test("§10.4.3 form button_box stat buttons honor arch invisibility modifiers", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  const ir = sdk.ArchCompiler.compile(
    '<form><div name="button_box" class="oe_button_box">'
      + '<button class="oe_stat_button" type="object" name="action_revoke"'
      + ' attrs="{&#39;invisible&#39;: [(&#39;revoked&#39;, &#39;=&#39;, True)]}"'
      + ' icon="fa-unlink"><field name="revoked" widget="statinfo"/></button>'
      + '</div><field name="name"/></form>', null);
  const fields = {
    name: { type: "char", string: "Name" },
    revoked: { type: "boolean", string: "Revoked" }
  };
  const makeForm = (revoked) => new runtime.FormView({
    model: "document.share", resId: 7, inline: true, dialog: false,
    fields: fields,
    irByType: { form: ir },
    dataset: {
      searchRead: () => Promise.resolve({
        records: [{ id: 7, name: "Share", revoked: revoked }], total: 1
      }),
      callButton: () => Promise.resolve(false)
    },
    client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, onchange: { run: () => Promise.resolve(null) }, notify: () => {} });
  const activeRoot = h.byId("content");
  makeForm(false).mount(activeRoot);
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.equal(activeRoot.querySelectorAll(".o_form_button_box button.oe_stat_button").length, 1,
    "button_box stat button must render when its invisibility modifier is false");
  const revokedRoot = h.sandbox.document.createElement("div");
  h.sandbox.document.body.appendChild(revokedRoot);
  makeForm(true).mount(revokedRoot);
  await new Promise((resolve) => setTimeout(resolve, 20));
  assert.equal(revokedRoot.querySelectorAll(".o_form_button_box button.oe_stat_button").length, 0,
    "button_box stat button must honor attrs invisible modifier");
});

test("XML object buttons declare state-dependent visibility modifiers", () => {
  const fs = require("node:fs");
  const path = require("node:path");
  const root = path.join(__dirname, "../..");
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const buttonNames = (file, viewId, viewType, record) => {
    const text = fs.readFileSync(path.join(root, file), "utf8");
    const start = text.indexOf('<record id="' + viewId + '"');
    assert.ok(start >= 0, viewId + " must exist in " + file);
    const block = text.slice(start, text.indexOf("</record>", start));
    const match = block.match(/<field name="arch"[^>]*>([\s\S]*?)<\/field>/);
    assert.ok(match, viewId + " must declare an arch");
    const ir = sdk.ArchCompiler.compile(match[1], null);
    return sdk.ArchCompiler.buttons(ir, viewType)
      .filter((b) => !b.modifiers
        || !sdk.Modifier.evaluate(b.modifiers, record, {}).invisible)
      .map((b) => b.name).filter(Boolean);
  };
  const draft = buttonNames("addons/sale/views/sale_views.xml",
    "view_sale_order_form", "form", { state: "draft", invoice_state: "none" });
  const confirmed = buttonNames("addons/sale/views/sale_views.xml",
    "view_sale_order_form", "form", { state: "confirmed", invoice_state: "none" });
  assert.ok(draft.includes("action_confirm") && !draft.includes("action_deliver"),
    "draft sale order must only offer Confirm");
  assert.ok(!confirmed.includes("action_confirm") && confirmed.includes("action_deliver")
    && confirmed.includes("action_create_invoice"),
  "confirmed sale order must offer Deliver and Create Invoice but not Confirm");
  const posted = buttonNames("addons/account/views/account_views.xml",
    "view_move_form", "form", { state: "posted" });
  assert.ok(posted.includes("action_reverse") && !posted.includes("action_post"),
    "posted account move must offer Reverse but not Post");
});

test("Cog uses useState reactive state for effect-driven re-renders", async () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/cog.js"), "utf8");
  assert.ok(source.includes("this.useState("), "Cog must adopt useState");
  assert.equal(/this\.render\(\)/.test(source), false,
    "Cog must not call render() manually");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} } };
  const requests = [];
  const cog = new runtime.Cog({
    store: new runtime.Store({ total: 1, model: "todo.task" }),
    search: { offset: 0, limit: 20 },
    getSelectedIds: () => [1],
    client: { request: (url, params) => {
      requests.push([url, params]);
      return Promise.resolve({ actions: [{ id: 42, name: "Custom Action",
        type: "ir.actions.server", model_name: "todo.task" }] });
    } }
  }, env);
  cog.mount(h.byId("content"));
  assert.match(h.html("content"), /data-item="duplicate"/);
  assert.equal(h.html("content").includes('data-item="bound:ir.actions.server:42"'), false);
  await cog.setModel("todo.task");
  await h.settle();
  assert.equal(requests.length, 2, "setModel must load bound actions and reports");
  assert.match(h.html("content"), /data-item="bound:ir.actions.server:42"/,
    "reactive state update must re-render the template without manual render()");
  cog.closeDropdown(null);
  assert.equal(cog.open, false);
  cog.unmount();
});

test("AppsGrid filters through useState and useComputed without manual render", async () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/chrome.js"), "utf8");
  const section = source.slice(source.indexOf("class AppsGrid extends"),
    source.indexOf("class MenuNav extends"));
  assert.ok(section.includes("this.useState("), "AppsGrid must adopt useState");
  assert.ok(section.includes("this.useComputed("), "AppsGrid must adopt useComputed");
  assert.equal(/this\.render\(\)/.test(section), false,
    "AppsGrid must not call render() manually");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const store = new runtime.Store({
    apps: [{ name: "Todo", shortDesc: "Todo", summary: "Tasks" },
      { name: "Inventory", shortDesc: "Inventory", summary: "Warehouse" }],
    menus: {}, activeApp: null
  });
  const apps = new runtime.AppsGrid({ store: store, onSelectApp: () => {} }, {});
  apps.mountInto(h.byId("apps"));
  const input = h.byId("apps").querySelector('input.o_app_drawer_search');
  input.value = "warehouse";
  input.fireInput();
  await h.settle();
  assert.equal(apps.query, "warehouse", "query must live in reactive state");
  assert.equal(apps._queryKey.value, "warehouse", "computed query key must derive from state");
  assert.equal(h.byId("apps").querySelectorAll(".o_app_card").length, 1);
  assert.match(h.byId("apps").querySelector(".o_app_card").textContent, /Inventory/);
  apps.unmount();
});

test("ControlPanel and Cog follow selection changes through reactive state", async () => {
  const panelSource = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/control-panel.js"), "utf8");
  const cogSource = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/cog.js"), "utf8");
  assert.ok(panelSource.includes("this.useState("), "ControlPanel must adopt useState");
  assert.equal(/this\.render\(\)/.test(panelSource), false,
    "ControlPanel must not call render() manually on selection changes");
  assert.equal(/this\.cog\.render\(\)/.test(panelSource), false,
    "ControlPanel must not push renders into Cog manually");
  assert.ok(cogSource.includes("this.useState("), "Cog must keep reactive state");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const bus = new h.sdk.EventBus();
  const env = { bus: bus };
  const getSelectedIds = () => [];
  const cog = new runtime.Cog({ model: "todo.task", getSelectedIds: getSelectedIds }, env);
  const panel = new runtime.ControlPanel({
    model: "todo.task", title: "Tasks", getSelectedIds: getSelectedIds, cog: cog
  }, env);
  panel.mount(h.byId("search-bar"));
  const editButton = () => h.byId("search-bar").querySelector('[data-action="cp-edit"]');
  const countBadge = () => h.byId("search-bar").querySelector(".o_cog_selection_count");
  assert.equal(editButton().disabled, true);
  assert.equal(countBadge(), null);

  bus.emit("selection-change", { ids: [1, 2] });
  await h.settle();
  assert.equal(editButton().disabled, true, "multi-selection keeps Edit disabled");
  assert.equal(countBadge() && countBadge().textContent, "2");

  bus.emit("selection-change", { ids: [7] });
  await h.settle();
  assert.equal(editButton().disabled, false, "single selection enables Edit");
  assert.equal(countBadge(), null, "single selection hides the cog count badge");

  bus.emit("selection-change", { ids: [] });
  await h.settle();
  assert.equal(editButton().disabled, true);
  assert.equal(countBadge(), null);

  panel.unmount();
});

test("Chart, pivot, calendar and dashboard views render from reactive useState updates", async () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/chart-view.js"), "utf8");
  assert.equal((source.match(/this\.useState\(/g) || []).length, 4,
    "each chart component must adopt useState");
  assert.equal(/this\.render\(\)/.test(source), false,
    "chart components must not call render() manually");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: new h.sdk.EventBus() };
  const search = new h.sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  let groups = [{ name: "A", __count: 2 }, { name: "B", __count: 5 }];
  let records = [{ id: 1, name: "One", due_date: "2026-01-05" }];
  const base = {
    model: "todo.task",
    fields: { name: { type: "char" }, amount: { type: "integer" }, due_date: { type: "date" } },
    ir: { fields: [] }, search: search, domain: [],
    names: new h.sdk.DisplayNames(null), state: {},
    dataset: {
      readGroup: () => Promise.resolve({ groups: groups }),
      searchRead: () => Promise.resolve({ total: records.length, records: records })
    }
  };

  const graph = new runtime.GraphView(base, env);
  graph.mount(h.byId("content"));
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".o_graph_bar").length, 2);
  groups = groups.concat([{ name: "C", __count: 1 }]);
  graph.load();
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".o_graph_bar").length, 3);
  graph.unmount();

  const pivot = new runtime.PivotView(base, env);
  pivot.mount(h.byId("content"));
  await h.settle();
  assert.equal(h.byId("content").querySelector("tbody").children.length, 3);
  groups = groups.slice(0, 2);
  pivot.load();
  await h.settle();
  assert.equal(h.byId("content").querySelector("tbody").children.length, 2);
  pivot.unmount();

  const calendar = new runtime.CalendarView(Object.assign({}, base, {
    state: { calendarMonth: { year: 2026, month: 0 } }
  }), env);
  calendar.mount(h.byId("content"));
  await h.settle();
  const day0 = () => Array.from(h.byId("content").querySelectorAll(".calendar .day"))
    .find((d) => d.querySelector("span").textContent === "5");
  assert.equal(day0() && day0().querySelectorAll("p").length, 1);
  records = [{ id: 1, name: "One", due_date: "2026-01-12" },
    { id: 2, name: "Two", due_date: "2026-01-12" }];
  calendar.load();
  await h.settle();
  assert.equal(day0() && day0().querySelectorAll("p").length, 0);
  calendar.unmount();

  const reactiveState = new runtime.ViewStore({ calendarMonth: { year: 2026, month: 0 } });
  const reactiveCalendar = new runtime.CalendarView(Object.assign({}, base, {
    store: reactiveState, state: reactiveState.data
  }), env);
  reactiveCalendar.mount(h.byId("content"));
  await h.settle();
  h.byId("content").querySelector('[data-action="next"]').click();
  await h.settle();
  assert.equal(h.byId("content").textContent.trim(), "Calendar (due_date)Prev2026-02Next12345678910111213141516171819202122232425262728",
    "calendar next month must render through a reactive ViewStore without a Date proxy error");
  reactiveCalendar.unmount();

  const dashboard = new runtime.DashboardView(base, env);
  dashboard.mount(h.byId("content"));
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".apps .card").length, 3);
  records = records.concat([{ id: 3, name: "Three", due_date: "2026-01-12" }]);
  dashboard.load();
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".apps .card").length, 4);
  dashboard.unmount();
});

test("ListView renders grouped and expanded state from reactive useState", async () => {
  const source = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/list-view.js"), "utf8");
  assert.ok(source.includes("this.useState("), "ListView must adopt useState");
  assert.ok(source.includes("afterRender()"), "ListView must sync the toolbar from afterRender");
  assert.equal(/this\.render\(\)/.test(source), false,
    "ListView must not call render() manually");

  const h = createHarness({ deferApp: true });
  const reactiveErrors = [];
  h.sdk.Reactive.setErrorHandler((err) => reactiveErrors.push(err));
  const runtime = h.sandbox.jodooRuntime;
  const search = new h.sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  search.setSearchIR(h.sdk.ArchCompiler.compile(
    '<search><groupby name="stage" string="Stage"/></search>', null));
  search.setGroupBy("stage");
  const env = { bus: new h.sdk.EventBus() };
  const state = {
    records: [{ id: 1, name: "A", stage: "todo" }],
    total: 1, expandedGroups: new Set(), calendarMonth: null
  };
  const props = {
    model: "todo.task", fields: { name: { type: "char" }, stage: { type: "selection", string: "Stage" } },
    ir: { fields: [] }, search: search, domain: [], state: state,
    names: new h.sdk.DisplayNames(null),
    dataset: {
      readGroup: () => Promise.resolve({ groups: [{ stage: "todo", __count: 1, __domain: [["stage", "=", "todo"]] }] }),
      searchRead: () => Promise.resolve({
        records: [{ id: 7, name: "Expanded", stage: "todo" }], total: 1
      })
    },
    openForm: () => {}
  };
  const list = new runtime.ListView(props, env);
  list.mount(h.byId("content"));
  await h.settle();
  const groups = () => h.byId("content").querySelectorAll("tr.o_group_row");
  const expandedRows = () => h.byId("content").querySelectorAll("tr.group-items");
  assert.equal(groups().length, 1, "grouped rows render after async readGroup");
  assert.equal(expandedRows().length, 0, "collapsed group has no expanded row");
  const headerCells = () => h.byId("content").querySelectorAll("thead th");
  assert.equal(headerCells().length, groups()[0].querySelectorAll("td").length,
    "grouped header must have the same column count as a group row");
  assert.deepEqual(Array.from(headerCells(), (th) => th.textContent.trim()),
    ["", "Stage", "Count", ""],
    "grouped header must render group fields instead of list arch columns");
  assert.equal(list.groupValue("stage", ""), "Undefined");
  assert.equal(list.groupValue("stage", "todo"), "todo");

  const toggle = () => groups()[0].querySelector(".o_group_toggle");
  list.onAction("expand", {}, toggle());
  await h.settle();
  assert.equal(state.expandedGroups.size, 1, "expansion stays in shared view state");
  assert.equal(expandedRows().length, 1, "expanded group renders its items row");
  assert.equal(Number(expandedRows()[0].querySelector("td").getAttribute("colspan")),
    headerCells().length, "expanded group items must span every header column");
  assert.match(h.byId("content").querySelector(".inner-table").textContent, /Expanded/);
  assert.ok(h.byId("content").querySelector('input[data-action="select-all"]'),
    "grouped list must expose the select-all checkbox");
  const selection = [];
  env.bus.on("selection-change", (payload) => selection.push(payload.ids.slice()));
  const rowCheck = h.byId("content").querySelector('.inner-table input[data-action="select-row"]');
  assert.ok(rowCheck, "expanded group rows must expose record checkboxes");
  rowCheck.checked = true;
  rowCheck.fireChange();
  assert.deepEqual(Array.from(selection[selection.length - 1]), [7],
    "checking a grouped row publishes selected ids to the shell");
  assert.equal(h.byId("content").querySelector('input[data-action="select-all"]').checked, true,
    "select-all reflects the grouped selection");
  const downloads = [];
  list.on("download", (payload) => downloads.push(payload));
  list.exportCsv([7]);
  assert.equal(downloads.length, 1);
  assert.match(downloads[0].content, /Expanded/,
    "Export of a grouped selection includes the selected group record");

  assert.equal(reactiveErrors.length, 0,
    "grouped expansion must not trigger reactive effect cycles");
  assert.ok(selection.length <= 2,
    "unchanged selection must not broadcast selection-change on every render");

  list.onAction("expand", {}, toggle());
  await h.settle();
  assert.equal(state.expandedGroups.size, 0, "collapse clears shared view state");
  assert.equal(h.byId("content").querySelector(".inner-table"), null);

  list.unmount();
});

test("KanbanView and MapView refresh from reactive useState state", async () => {
  const kanbanSource = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/kanban-view.js"), "utf8");
  const mapSource = fs.readFileSync(
    path.join(__dirname, "../../addons/web/static/runtime/map-view.js"), "utf8");
  assert.ok(kanbanSource.includes("this.useState("), "KanbanView must adopt useState");
  assert.equal(/this\.render\(\)/.test(kanbanSource), false,
    "KanbanView must not call render() manually");
  assert.ok(mapSource.includes("this.useState("), "MapView must adopt useState");
  assert.equal(/this\.render\(\)/.test(mapSource), false,
    "MapView must not call render() manually");

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const search = new h.sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  const env = { bus: new h.sdk.EventBus() };
  let kanbanRows = [{ id: 1, name: "Card A", stage: "todo" }];
  const kanbanState = { records: [], total: 0, expandedGroups: new Set(), calendarMonth: null };
  const kanban = new runtime.KanbanView({
    model: "todo.task",
    fields: { name: { type: "char" }, stage: { type: "selection", selection: [["todo", "Todo"]] } },
    ir: { attrs: { default_group_by: "stage" } },
    search: search, domain: [], state: kanbanState,
    names: new h.sdk.DisplayNames(null),
    dataset: { searchRead: () => Promise.resolve({ records: kanbanRows, total: kanbanRows.length }) },
    openForm: () => {}
  }, env);
  kanban.mount(h.byId("content"));
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".o_kanban_card").length, 1);
  kanbanRows = kanbanRows.concat([{ id: 2, name: "Card B", stage: "todo" }]);
  kanban.load();
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".o_kanban_card").length, 2);
  kanban.unmount();

  let mapRecords = [{ id: 1, name: "HQ", location: "POINT(1 2)" }];
  const mapState = { records: [], total: 0, expandedGroups: new Set(), calendarMonth: null };
  const map = new runtime.MapView({
    model: "todo.task",
    fields: { name: { type: "char" }, location: { type: "geometry" } },
    ir: { arch: '<map geo_field="location" name_field="name"/>' },
    search: search, domain: [], state: mapState,
    names: new h.sdk.DisplayNames(null),
    dataset: { searchRead: () => Promise.resolve({ records: mapRecords, total: mapRecords.length }) }
  }, env);
  map.mount(h.byId("content"));
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".map-view title").length, 1);
  assert.equal(h.byId("content").querySelector(".map-view title").textContent, "HQ");
  mapRecords = mapRecords.concat([{ id: 2, name: "Depot", location: "POINT(3 4)" }]);
  map.load();
  await h.settle();
  assert.equal(h.byId("content").querySelectorAll(".map-view title").length, 2);
  map.unmount();
});

test("ActionContainer honours mobile_view_mode when selecting the initial view", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: new h.sdk.EventBus() };
  const store = new runtime.Store({});
  const search = new h.sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  const dataset = {
    loadViews: () => Promise.resolve({
      fields: { name: { type: "char" } },
      views: {
        list: { arch: '<list><field name="name"/></list>' },
        form: { arch: '<form><group><field name="name"/></group></form>' },
        kanban: { arch: '<kanban><field name="name"/></kanban>' }
      }
    })
  };
  const container = new runtime.ActionContainer({
    store: store, viewBuilder: { current: () => null, destroy() {} },
    viewStore: new runtime.ViewStore(), gate: new runtime.AsyncGate(),
    search: search, dataset: dataset, sdk: h.sdk,
    resolveViewSurface: () => null, viewSurfaceId: (type) => type,
    fallback: () => {}
  }, env);
  await container.openView("todo.task", "list,form,kanban", [],
    { mobileViewMode: runtime.mobileViewMode({ mobile_view_mode: "kanban" }, 360) });
  assert.equal(store.get("viewType"), "kanban", "small screens prefer mobile_view_mode");
  await container.openView("todo.task", "list,form,kanban", [],
    { mobileViewMode: "kanban", hash: { view: "list" } });
  assert.equal(store.get("viewType"), "list", "deep-link view wins over mobile_view_mode");
  await container.openView("todo.task", "list,form,kanban", [],
    { mobileViewMode: "kanban", resId: 7 });
  assert.equal(store.get("viewType"), "form", "res_id form wins over mobile_view_mode");
});

test("Addon components follow the composition pattern with external QWeb templates and data-slot hosts", () => {
  const addons = path.join(__dirname, "../../addons");
  const files = fs.readdirSync(addons).sort();
  for (const addon of files) {
    const jsDir = path.join(addons, addon, "static/src/js");
    if (!fs.existsSync(jsDir)) continue;
    const manifest = fs.readFileSync(path.join(addons, addon, "manifest.toml"), "utf8");
    const templateXml = fs.readdirSync(path.join(addons, addon, "static/src/xml"))
      .map((name) => fs.readFileSync(path.join(addons, addon, "static/src/xml", name), "utf8"))
      .join("\n") + "\n"
      + fs.readFileSync(path.join(addons, "web", "static/src/xml/web_views.xml"), "utf8");
    for (const name of fs.readdirSync(jsDir).filter((entry) => entry.endsWith(".js")).sort()) {
      const source = fs.readFileSync(path.join(jsDir, name), "utf8");
      assert.equal(/^\s{4}html\(\) \{/m.test(source), false,
        addon + "/" + name + " must render from QWeb templates instead of html() overrides");
      assert.equal(source.includes("innerHTML"), false,
        addon + "/" + name + " must not write raw innerHTML");
      assert.equal(/jodooComponents\.register\("[^"]+",\s*[a-z][A-Za-z0-9_]*\)/.test(source), false,
        addon + "/" + name + " must register Component subclasses directly, not mount adapters");
      const classes = source.match(/class [A-Za-z0-9_]+ extends runtime\.Component/g) || [];
      for (const declaration of classes)
        assert.ok(source.includes("static get template()"),
          addon + "/" + name + " component must declare a QWeb template");
      const slots = Array.from(source.matchAll(/this\.add\([^,]+,\s*"([^"]+)"\)/g))
        .map((match) => match[1]);
      for (const slot of slots) {
        assert.ok(templateXml.includes('data-slot="' + slot + '"')
          || templateXml.includes("'section:' + key"),
          addon + "/" + name + " missing template host for slot " + slot);
      }
    }
    for (const match of manifest.matchAll(/"(static\/src\/xml\/[^"]+\.xml)"/g)) {
      if (match[1].includes("*")) continue;
      assert.ok(fs.existsSync(path.join(addons, addon, match[1])),
        "missing declared template asset " + addon + "/" + match[1]);
    }
  }
});

test("Component subclasses mount directly as client action surfaces", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  h.sandbox.jodooRuntime.registerTemplates(
    '<templates><t t-name="test.ClientAction"><div class="o_test_action" t-esc="props.payload.name"/></t></templates>');
  class TestClientAction extends runtime.Component {
    static get template() { return "test.ClientAction"; }
  }
  const root = h.byId("content");
  const instance = TestClientAction.mount(root, { name: "Direct" }, { name: "jodoo" });
  assert.equal(instance.mounted, true);
  assert.equal(instance.props.jodoo.name, "jodoo");
  assert.equal(root.querySelector(".o_test_action").textContent, "Direct");
  instance.unmount();
});

test("§10.4 SearchView exposes clearFilters, private/shared favorite groups and compare extension", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const menu = sdk.registry.category("favoriteMenu");
  if (!menu.contains("compare_extension"))
    menu.add("compare_extension", { name: "compare_extension", label: "Compare",
      sequence: 30, section: "compare",
      isDisplayed: (env) => Array.isArray(env.searchMenuTypes)
        && env.searchMenuTypes.includes("compare") });
  const model = new sdk.SearchModel({ uid: 2, storage: h.sandbox.localStorage });
  model.setModel("todo.task");
  model.setSearchIR(sdk.ArchCompiler.compile('<search>'
    + '<filter name="done" string="Done" domain="[(\'state\',\'=\',\'done\')]"/>'
    + '<groupby name="state" string="State"/><field name="name"/></search>'));
  model.loadIrFilters([
    { id: 31, name: "Personal", domain: "[]", context: "{}", user_ids: [2] },
    { id: 32, name: "Team", domain: "[]", context: "{}", user_ids: [2, 5] }
  ]);
  const view = new runtime.SearchView({ search: model, renderActiveView: () => view.render() }, {});
  view.mount(h.byId("search-bar"));
  assert.match(view.html(), /o_favorite_group_private/);
  assert.match(view.html(), /o_favorite_group_shared/);
  model.toggleFilter("done");
  model.setGroupBy("state");
  view.render();
  const clear = h.byId("search-bar").querySelector('[data-action="clear-filters"]');
  assert.ok(clear, "clearFilters facet must render when non-groupBy facets are active");
  view.onAction("clear-filters", {}, clear);
  assert.deepEqual(Array.from(model.activeFilters), []);
  assert.equal(model.groupby, "state");
  view.env = { searchMenuTypes: ["compare"] };
  view.render();
  assert.match(view.html(), /o_compare_menu/);
  assert.match(view.html(), /data-action="compare-menu"/);
});

test("selectApp resolves the exact menu id before app name when duplicate apps exist", async () => {
  const menus = {
    root: { children: ["41", "185"] },
    41: { id: "41", name: "Project Management", app_id: "41", children: ["42"] },
    42: { id: "42", name: "Old Board", parent_id: 41, app_id: "41",
      action_model: "ir.actions.act_window", action_id: 37, children: [] },
    185: { id: "185", name: "Project Management", app_id: "185", children: ["186", "187"] },
    186: { id: "186", name: "Task Board", parent_id: 185, app_id: "185",
      action_model: "ir.actions.act_window", action_id: 166, children: [] },
    187: { id: "187", name: "Projects", parent_id: 185, app_id: "185",
      action_model: "ir.actions.act_window", action_id: 167, children: [] }
  };
  const apps = [
    { id: "41", menuId: "41", name: "Project Management" },
    { id: "185", menuId: "185", name: "Project Management" }
  ];
  const backend = mockBackend({ "/web/bootstrap": {
    menus: menus, apps: apps, assets: [], generation: 3
  } });
  const h = createHarness({ handlers: backend });
  await h.settle();
  h.app.ui.selectApp(apps[1]);
  await h.settle();
  assert.equal(h.app.state.activeMenuId, "186",
    "selecting app #185 must resolve its own first submenu, not the first same-named app");
  assert.match(h.html("nav"), /data-menu="186"/);
  assert.match(h.html("nav"), /data-menu="187"/);
  assert.doesNotMatch(h.html("nav"), /data-menu="42"/);
});

test("applyHash opens the exact deep-linked child menu action", async () => {
  const menus = {
    root: { children: ["41"] },
    41: { id: "41", name: "Projects App", appID: "41", children: ["42", "45"] },
    42: { id: "42", name: "Board", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 37, children: [] },
    45: { id: "45", name: "Projects", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 40, children: [] }
  };
  const apps = [{ id: "41", menuId: "41", name: "Projects App" }];
  const loads = [];
  const backend = mockBackend({
    "/web/bootstrap": { menus: menus, apps: apps, assets: [], generation: 3 },
    "/web/action/load": (entry) => {
      loads.push(entry.params && entry.params.action_id);
      return { type: "ir.actions.act_window", name: "Projects",
        res_model: "project.project", view_mode: "list,form,search" };
    }
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=45" } });
  await h.settle();
  assert.ok(loads.includes("40") || loads.includes(40),
    "deep link #menu_id=45 must load its own action 40, not the app's first action 37: " + loads);
  assert.equal(h.app.state.activeMenuId, "45");
});

test("encodeHash preserves the active child menu id for reload", async () => {
  const menus = {
    root: { children: ["41"] },
    41: { id: "41", name: "Projects App", appID: "41", children: ["42", "45"] },
    42: { id: "42", name: "Board", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 37, children: [] },
    45: { id: "45", name: "Tasks", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 40, children: [] }
  };
  const apps = [{ id: "41", menuId: "41", name: "Projects App" }];
  const backend = mockBackend({
    "/web/bootstrap": { menus: menus, apps: apps, assets: [], generation: 3 },
    "/web/action/load": () => ({ type: "ir.actions.act_window", name: "Tasks",
      res_model: "project.task", view_mode: "list,form,search" })
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=45" } });
  await h.settle();
  const params = new URLSearchParams(h.sandbox.location.hash.replace(/^#/, ""));
  assert.equal(params.get("menu_id"), "45",
    "a child menu deep link must not be rewritten to the application root menu id");
  assert.equal(h.app.state.activeMenuId, "45");
});

test("hash deep links reset the breadcrumb stack and restore the app context", async () => {
  const menus = {
    root: { children: ["41", "7"] },
    41: { id: "41", name: "Projects", appID: "41", children: ["42", "45"] },
    42: { id: "42", name: "Board", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 37, children: [] },
    45: { id: "45", name: "Tasks", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 40, children: [] },
    7: { id: "7", name: "Settings", appID: "7", children: ["8"] },
    8: { id: "8", name: "General Settings", parent_id: 7, appID: "7",
      action_model: "ir.actions.act_window", action_id: 11, children: [] }
  };
  const apps = [
    { id: "41", menuId: "41", name: "Projects" },
    { id: "7", menuId: "7", name: "Settings" }
  ];
  const backend = mockBackend({
    "/web/bootstrap": { menus: menus, apps: apps, assets: [], generation: 3 },
    "/web/action/load": () => ({
      type: "ir.actions.act_window", name: "Opened", res_model: "project.task",
      view_mode: "list,form,search"
    })
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=45" } });
  await h.settle();
  h.sandbox.location.hash = "action=other.action&model=project.task&menu_id=41";
  h.sandbox.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.app.state.breadcrumbs.length, 2,
    "action hash navigation must push one breadcrumb entry");
  h.sandbox.location.hash = "menu_id=8";
  h.sandbox.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.app.state.breadcrumbs.length, 1,
    "switching app through a hash deep link must not keep stale breadcrumbs");
  assert.equal(h.app.state.activeApp.name, "Settings");
  h.app.state.breadcrumbs = [];
  h.app.state.activeApp = null;
  h.sandbox.location.hash = "action=base.general&model=res.config.settings&menu_id=8";
  h.sandbox.document.dispatch("hashchange");
  await h.settle();
  assert.equal(h.app.state.activeApp && h.app.state.activeApp.name, "Settings",
    "a model hash carrying menu_id must restore the active application on reload");
  assert.equal(h.app.state.breadcrumbs.length, 1);
});

test("breadcrumbs do not duplicate the same action and clear across app hash switches", async () => {
  const menus = {
    root: { children: ["41", "7"] },
    41: { id: "41", name: "Projects", appID: "41", children: ["42", "45"] },
    42: { id: "42", name: "Board", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 37, children: [] },
    45: { id: "45", name: "Tasks", parent_id: 41, appID: "41",
      action_model: "ir.actions.act_window", action_id: 40, children: [] },
    7: { id: "7", name: "Settings", appID: "7", children: ["8"] },
    8: { id: "8", name: "General Settings", parent_id: 7, appID: "7",
      action_model: "ir.actions.act_window", action_id: 11, children: [] }
  };
  const apps = [
    { id: "41", menuId: "41", name: "Projects" },
    { id: "7", menuId: "7", name: "Settings" }
  ];
  const backend = mockBackend({
    "/web/bootstrap": { menus: menus, apps: apps, assets: [], generation: 3 },
    "/web/action/load": (entry) => ({ type: "ir.actions.act_window",
      name: entry.params && entry.params.action_id ? "General Settings" : "Tasks",
      res_model: "project.task", view_mode: "list,form,search" })
  });
  const h = createHarness({ handlers: backend, location: { hash: "menu_id=8" } });
  await h.settle();
  const nav = () => h.byId("nav").querySelector('[data-menu="8"]');
  nav().click();
  await h.settle();
  assert.equal(JSON.stringify(h.app.state.breadcrumbs.map((b) => b.title)), '["General Settings"]',
    "reopening the active menu must not push a duplicate breadcrumb");
  h.sandbox.location.hash = "action=project.action_project_task&model=project.task&menu_id=45";
  h.sandbox.document.dispatch("hashchange");
  await h.settle();
  assert.equal(JSON.stringify(h.app.state.breadcrumbs.map((b) => b.title)), '["Tasks"]',
    "switching to another application through a hash must drop stale breadcrumbs");
});

test("MENUS:APP-CHANGED background refresh updates the Home applications list", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const tree = await h.app.loadMenusPromise;
  const flat = tree.raw;
  flat["77"] = { id: "77", name: "New App", appID: "77", actionID: false,
    actionModel: false, children: [], xmlid: "test.menu_new_app", webIcon: "", webIconData: "" };
  flat.root.children.push("77");
  h.app.bus.emit("MENUS:APP-CHANGED", { reason: "background" });
  assert.ok(h.app.state.apps.some((a) => String(a.menuId) === "77" || String(a.id) === "77"),
    "Home applications must reflect refreshed web_menus root children");
});

test("MenuNav nests third-level entries under second-level and fourth-level under third-level", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const menus = {
    root: { children: ["100"] },
    100: { id: "100", name: "App", children: ["101", "102"] },
    101: { id: "101", name: "Second A", parent_id: 100, appID: "100", children: ["201"] },
    102: { id: "102", name: "Second B", parent_id: 100, appID: "100",
      action_model: "ir.actions.act_window", action_id: 10, children: [] },
    201: { id: "201", name: "Third A", parent_id: 101, appID: "100", children: ["301"] },
    301: { id: "301", name: "Fourth A", parent_id: 201, appID: "100",
      action_model: "ir.actions.act_window", action_id: 11, children: [] }
  };
  const nav = new runtime.MenuNav({
    store: new runtime.Store({ menus: menus, activeApp: { id: "100", menuId: "100" } }, {}),
    onOpenMenu: () => {}
  }, {});
  nav.mount(h.byId("content"));
  const top = h.byId("content").querySelectorAll(".o_menu_section_entries > .o_menu_section_item > .o_nav_entry");
  assert.equal(top.length, 2, "second-level sections must be flat");
  assert.equal(top[0].textContent.trim(), "Second A");
  assert.equal(top[0].dataset.action, "toggle-menu");
  const third = h.byId("content").querySelector('[data-menu="201"]');
  assert.ok(third, "third-level entry must render inside the second-level dropdown");
  assert.equal(third.dataset.action, "toggle-menu");
  assert.equal(third.closest(".o_menu_section_dropdown").parentNode, top[0].parentNode,
    "third-level entry must render inside the second-level dropdown");
  const fourth = h.byId("content").querySelector('[data-menu="301"]');
  assert.ok(fourth, "fourth-level entry must render under the third-level entry");
  assert.equal(fourth.dataset.action, "open-menu");
  assert.equal(fourth.closest(".o_menu_section_dropdown").parentNode, third.parentNode,
    "fourth-level dropdown must be nested inside the third-level item, not flattened as a group header");
  assert.equal(third.parentNode.querySelector('[data-menu="301"]'), fourth);
});
