"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");
const { mockBackend } = require("./mocks");

test("Component base supports props, state, delegated actions and subscription cleanup", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const bus = new sdk.EventBus();
  const services = new sdk.services.constructor();
  services.register("bus", () => bus);
  let rendered = 0;
  class Counter extends runtime.Component {
    static get viewType() { return "counter"; }
    constructor(props, env) {
      super(props, env);
      this.state.count = 0;
    }
    html() {
      rendered++;
      return '<button type="button" data-action="inc">' + this.props.label + ":"
        + this.state.count + "</button>";
    }
    onAction(action) { if (action === "inc") this.setState({ count: (this.state.count || 0) + 1 }); }
  }
  const instance = new Counter({ label: "Hits" }, services);
  const off = instance.on("ping", () => {});
  instance.mount(h.byId("content"));
  assert.equal(h.byId("content").textContent.includes("Hits:0"), true);
  h.byId("content").querySelector('[data-action="inc"]').click();
  assert.equal(h.byId("content").textContent.includes("Hits:1"), true);
  assert.equal(rendered, 2);
  assert.equal(bus.emit("ping"), 1);
  instance.unmount();
  assert.equal(bus.emit("ping"), 0, "subscriptions must be cleaned on unmount");
  assert.equal(typeof off, "function");
});

test("RuntimeRegistry orders entries by sequence and ViewBuilder constructs registered views", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const registry = new runtime.RuntimeRegistry("test");
  registry.add("late", 3, { sequence: 90 });
  registry.add("early", 1, { sequence: 10 });
  registry.add("middle", 2, { sequence: 50 });
  assert.deepEqual(JSON.parse(JSON.stringify(registry.keys())), ["early", "middle", "late"]);
  assert.equal(registry.add("early", 9, { force: false }).get("early"), 1);
  assert.equal(registry.remove("middle"), true);

  const builder = new runtime.ViewBuilder(h.sdk.services);
  assert.equal(builder.available().includes("list"), true);
  assert.equal(builder.available().includes("form"), true);
  assert.equal(builder.available().includes("search"), true);
  assert.equal(builder.available().includes("kanban"), true);
  assert.equal(builder.available().includes("graph"), true);
  assert.equal(builder.available().includes("pivot"), true);
  assert.equal(builder.available().includes("calendar"), true);
  assert.equal(builder.available().includes("dashboard"), true);
  class Custom extends runtime.ViewComponent {
    static get viewType() { return "custom"; }
    html() { return "<p>custom-view</p>"; }
  }
  builder.register("custom", Custom, { sequence: 99 });
  const view = builder.mount("custom", { state: {}, search: {} }, h.byId("content"));
  assert.equal(view.mounted, true);
  assert.equal(h.byId("content").textContent.includes("custom-view"), true);
  assert.equal(builder.isCurrent(view.renderToken), true);
  builder.destroy();
  assert.equal(view.mounted, false);
  assert.throws(() => builder.build("unknown"), /unknown view type/);
});

test("Field widgets render and read typed controls", () => {
  const h = createHarness({ deferApp: true });
  const widgets = h.sandbox.jodooRuntime.widgets;
  assert.equal(widgets.format(true, { type: "boolean" }), "Yes");
  assert.equal(widgets.format("done", { type: "selection", selection: [["todo", "Todo"], ["done", "Done"]] }), "Done");
  const char = widgets.html("name", { type: "char" }, "A", false, true, { placeholder: "Name" });
  assert.match(char, /placeholder="Name"/);
  assert.match(char, /required/);
  const bool = widgets.html("active", { type: "boolean" }, true, false, false);
  assert.match(bool, /checked/);
  assert.equal(widgets.get({ type: "many2one" }).read({ value: "7" }), 7);
  widgets.register("badge", { html: (n) => "<b>" + n + "</b>", read: () => "x" });
  assert.match(widgets.get({ type: "badge" }).html("tag"), /<b>tag<\/b>/);
});

test("MenuTree parses hierarchical menus and resolves app and action targets", () => {
  const h = createHarness({ deferApp: true });
  const MenuTree = h.sandbox.jodooRuntime.MenuTree;
  const tree = new MenuTree({
    root: { children: [1] },
    1: { id: 1, name: "Todo", children: [2, 3] },
    2: { id: 2, name: "Tasks", action_model: "ir.actions.act_window", action_id: "ir.actions.act_window,10" },
    3: { id: 3, name: "Config", children: [4] },
    4: { id: 4, name: "Settings", action_model: "ir.actions.act_window", action_id: 11 }
  });
  assert.equal(tree.apps.length, 1);
  assert.equal(tree.apps[0].subsections.length, 2);
  const first = tree.firstActionableItem(tree.apps[0]);
  assert.equal(first.name, "Tasks");
  assert.deepEqual(JSON.parse(JSON.stringify(first.action)), { action_model: "ir.actions.act_window", action_id: 10 });
  assert.equal(tree.findMenuItemById(4).item.action.action_id, 11);
  assert.equal(tree.findMenuEntryByActionId(10).item.name, "Tasks");
});

test("Shell surfaces use progressive takeover gate and addon bridge flushes queued registrations", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.deepEqual(JSON.parse(JSON.stringify(runtime.missingCoreShellSurfaces())), []);
  assert.equal(runtime.isShellSurfaceImplemented(runtime.SHELL_SURFACES.WORKSPACE), true);
  runtime.registerShellSurface(runtime.SHELL_SURFACES.WORKSPACE, () => "custom-workspace", { sequence: 10 });
  assert.equal(runtime.renderSurface(runtime.SHELL_SURFACES.WORKSPACE, {}), "custom-workspace");

  h.sandbox.jodooBridge = {
    _queue: [
      { kind: "register", args: ["formatter", "money", (v) => "$" + v] },
      { kind: "bus", args: ["addon:ready", () => {}] }
    ]
  };
  const bridge = runtime.installAddonBridge(h.sandbox, {
    bus: new h.sdk.EventBus(), client: null, actions: new h.sdk.ActionManager()
  });
  assert.equal(bridge._ready, true);
  assert.equal(bridge._queue.length, 0);
  assert.equal(runtime.formatterRegistry.get("money")(5), "$5");
  assert.equal(bridge.shell.has(runtime.SHELL_SURFACES.NAVBAR), true);
  assert.equal(bridge.registerField("progress", { html: () => "", read: () => null }), true);
  assert.equal(runtime.widgetRegistry.has("progress"), true);
});

test("Application installs the bridge, exports CSV and renders notification center", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  assert.equal(h.sandbox.jodooBridge._ready, true);
  assert.equal(h.app.bridge.shell.missingCore().length, 0);

  h.byId("nav").querySelector('button[data-menu="1"]').click();
  await h.settle();
  const downloads = [];
  h.app.bus.on("download", (file) => downloads.push(file));
  h.byId("content").querySelector('[data-action="export-csv"]').click();
  assert.equal(downloads.length, 1);
  assert.equal(downloads[0].filename, "todo.task.csv");
  assert.match(downloads[0].content, /"Name","Status"/);
  assert.match(downloads[0].content, /"Task A","Todo"/);

  h.byId("notification-open").click();
  assert.equal(h.byId("drawer").hidden, false);
  assert.match(h.html("drawer"), /Notification center/);
});
