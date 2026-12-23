"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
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
  assert.equal(chrome.children.length, 4);
  assert.match(h.html("apps"), /Todo/);
  assert.match(h.html("nav"), /data-menu="1"/);
  assert.match(h.html("view-switcher"), /data-region="view-switcher"/);

  let selected = null;
  chrome.props.onSelectApp = (app) => { selected = app; };
  h.byId("apps").querySelector('[data-action="select-app"]').click();
  assert.equal(selected && selected.name, "Todo");

  h.byId("nav").querySelector('button[data-menu="1"]').click();
  await h.settle();
  assert.equal(h.app.state.model, "todo.task");
  assert.match(h.html("view-switcher"), /data-view="form"/);
  assert.match(h.html("view-switcher"), /data-view="list"/);

  h.byId("view-switcher").querySelector('[data-view="list"]').click();
  assert.equal(h.app.state.viewType, "list");
  assert.match(h.html("content"), /Task A/);

  const tabsBefore = h.app.state.tabs.length;
  h.byId("tabs").querySelector('.close[data-close="0"]').click();
  assert.equal(h.app.state.tabs.length, tabsBefore - 1);
  assert.equal(h.app.viewBuilder.current(), null);
});

test("ViewBuilder isolates per-view records and shares one async gate with onchange", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  h.byId("nav").querySelector('button[data-menu="1"]').click();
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
  assert.equal(runtime.widgetRegistry.canonical, sdk.registry.category("fields"));
  assert.equal(runtime.actionRegistry.canonical, sdk.registry.category("actions"));
  assert.equal(runtime.rendererRegistry.canonical, sdk.registry.category("renderers"));
  assert.equal(runtime.errorHandlerRegistry.canonical, sdk.registry.category("error_handlers"));
  assert.equal(runtime.shellSurfaceRegistry.canonical, sdk.registry.category("shell_surfaces"));
  assert.equal(runtime.cogRegistry.canonical, sdk.registry.category("cog_actions"));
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
  const cog = new runtime.Cog({
    model: "todo.task",
    getSelectedIds: () => [],
    dataset: { callKw: () => Promise.resolve(true) }
  }, env);
  cog.mount(h.byId("content"));
  assert.equal(cog.html().includes('data-item="duplicate"'), false);
  assert.equal(cog.html().includes('data-item="delete"'), false);
  assert.match(cog.html(), /data-item="new"/);
  cog.runItem("missing:item");
  assert.equal(notes.length, 1);
  assert.match(notes[0].message, /unknown cog action/);
});
