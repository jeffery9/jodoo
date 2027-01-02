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

test("WCR-REGISTRY-001/003/006 canonical registry rejects duplicate and missing keys and preserves force sequence", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const reg = sdk.registry.category("ows.conformance");
  reg.add("alpha", 1, { sequence: 10 });
  reg.add("beta", 2, { sequence: 30 });
  assert.throws(() => reg.add("alpha", 9),
    (err) => err.name === "DuplicatedKeyError" && err.key === "alpha");
  assert.equal(reg.get("alpha"), 1);
  assert.equal(reg.get("alpha", null), 1);
  assert.throws(() => reg.get("missing"),
    (err) => err.name === "KeyNotFoundError" && err.key === "missing");
  assert.equal(reg.get("missing", null), null);
  assert.equal(reg.add("alpha", 9, { force: true }), reg);
  assert.equal(reg.get("alpha"), 9);
  assert.equal(reg.meta.get("alpha").sequence, 10, "force without sequence keeps prior sequence");
  assert.deepEqual(JSON.parse(JSON.stringify(reg.getEntries().map(([k]) => k))), ["alpha", "beta"],
    "force preserves insertion order");
  assert.equal(reg.add("alpha", 7, { force: true, sequence: 40 }).meta.get("alpha").sequence, 40);
  assert.deepEqual(JSON.parse(JSON.stringify(reg.getEntries().map(([k]) => k))), ["beta", "alpha"]);
  const adapter = new h.sandbox.jodooRuntime.RuntimeRegistry("adapter");
  adapter.add("x", 1);
  adapter.add("x", 2);
  assert.equal(adapter.get("x"), 2);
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
  assert.equal(widgets.format(true, { type: "boolean" }), "");
  assert.equal(widgets.format("done", { type: "selection", selection: [["todo", "Todo"], ["done", "Done"]] }), "Done");
  const flat = { type: "selection", selection: ["todo", "in_progress", "done"] };
  assert.equal(widgets.format("in_progress", flat), "in_progress");
  const select = widgets.html("state", flat, "done", false, false);
  assert.match(select, /<option value="todo">todo<\/option>/);
  assert.match(select, /<option value="done" selected="">done<\/option>/);
  assert.match(widgets.html("state", flat, null, false, false),
    /<option value="todo" selected="">todo<\/option>/,
    "selection widget must preselect a valid option when no value is supplied");
  const char = widgets.html("name", { type: "char" }, "A", false, true, { placeholder: "Name" });
  assert.match(char, /placeholder="Name"/);
  assert.match(char, /required/);
  const bool = widgets.html("active", { type: "boolean" }, true, false, false);
  assert.match(bool, /checked/);
  assert.equal(widgets.get({ type: "many2one" }).read({ value: "7" }), 7);
  widgets.register("badge", { html: (n) => "<b>" + n + "</b>", read: () => "x" });
  assert.match(widgets.get({ type: "badge" }).html("tag"), /<b>tag<\/b>/);
});

test("Field components by type and widgets overriding defaults render from registered QWeb templates", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const widgets = runtime.widgets;
  assert.equal(typeof runtime.FieldComponent, "function");
  assert.equal(runtime.fieldComponentRegistry.canonical,
    sdk.registry.category("fields"));
  const fieldComponents = {
    char: "web.FieldChar", text: "web.FieldText", html: "web.FieldHtmlEditor",
    boolean: "web.FieldBoolean", selection: "web.FieldSelection",
    integer: "web.FieldInteger", float: "web.FieldFloat", date: "web.FieldDate",
    datetime: "web.FieldDateTime", many2one: "web.FieldMany2one",
    one2many: "web.FieldX2many", many2many: "web.FieldX2many",
    monetary: "web.FieldMonetary", geometry: "web.FieldGeometry"
  };
  for (const [type, template] of Object.entries(fieldComponents)) {
    const Widget = widgets.get({ type });
    assert.equal(typeof Widget, "function", type + " must resolve to a field component class");
    assert.equal(Widget, runtime.fieldComponentRegistry.find(type),
      type + " default must come from the field component registry");
    assert.ok(Widget.prototype instanceof runtime.Component, type + " must extend Component");
    assert.equal(Widget.template, template);
    assert.ok(runtime.templates[template], "missing field template " + template);
    assert.equal(widgets.component({ type }), Widget);
  }
  const overrides = [
    ["boolean", "boolean_toggle", "web.FieldBooleanToggle", "web.FieldBoolean"],
    ["integer", "priority", "web.FieldPriority", "web.FieldInteger"],
    ["integer", "color", "web.FieldColor", "web.FieldInteger"],
    ["many2many", "many2many_tags", "web.FieldX2many", "web.FieldX2many"],
    ["float", "monetary", "web.FieldMonetary", "web.FieldFloat"],
    ["float", "percentage", "web.FieldPercentage", "web.FieldFloat"],
    ["char", "email", "web.FieldEmail", "web.FieldChar"],
    ["char", "phone", "web.FieldPhone", "web.FieldChar"],
    ["char", "url", "web.FieldUrl", "web.FieldChar"],
    ["char", "image", "web.FieldImage", "web.FieldChar"]
  ];
  for (const [type, widget, template, baseTemplate] of overrides) {
    const Widget = widgets.get({ type, widget });
    assert.equal(Widget, runtime.widgetRegistry.find(widget),
      widget + " must resolve from the widget registry when requested");
    assert.equal(runtime.widgetRegistry.has(widget), true);
    assert.notEqual(Widget, runtime.fieldComponentRegistry.find(type),
      widget + " must force itself over the default " + type + " field component");
    assert.equal(Widget.template, template);
    assert.equal(widgets.get({ type }).template, baseTemplate,
      type + " without a widget keeps the default field component");
    assert.equal(widgets.component({ type, widget }), Widget);
  }
  const booleanDefault = widgets.html("active", { type: "boolean" }, true, false, false,
    { action: "field-change" });
  const booleanToggle = widgets.html("active", { type: "boolean", widget: "boolean_toggle" },
    true, false, false, { action: "field-change" });
  assert.match(booleanDefault, /type="checkbox"/);
  assert.ok(!booleanDefault.includes("o_boolean_toggle"));
  assert.match(booleanToggle, /o_boolean_toggle/);
  assert.match(booleanToggle, /o_switch/);
  assert.match(widgets.html("priority", { type: "integer", widget: "priority" }, 2, false, false,
    { action: "field-change" }), /o_priority_star/);
  assert.match(widgets.html("rate", { type: "float", widget: "percentage" }, 7.5, false, false,
    { action: "field-change" }), /o_percentage_symbol/);
  assert.match(widgets.html("email", { type: "char", widget: "email" }, "a@b.com", false, false,
    { action: "field-change" }), /type="email"/);
  const Widget = widgets.component({ type: "char" });
  const component = new Widget({ name: "name", meta: { type: "char" }, value: "A",
    readonly: false, required: false, options: { action: "field-change" } });
  const markup = component.html();
  assert.match(markup, /<input type="text"/);
  assert.match(markup, /data-action="field-change"/);
  assert.ok(!markup.includes("o_form_label"),
    "standalone field templates omit the form label");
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

test("MenuTree resolves Odoo string menu ids from an app switcher deep link", () => {
  const h = createHarness({ deferApp: true });
  const tree = new h.sandbox.jodooRuntime.MenuTree({
    root: { children: ["3"] },
    3: { id: "3", name: "Meta Models", children: ["5"] },
    5: { id: "5", name: "Models", action_model: "ir.actions.act_window", action_id: 12, children: [] }
  });
  assert.equal(tree.findMenuItemById("3").item.name, "Models");
  assert.equal(tree.findMenuItemById("5").item.action.action_id, 12);
});

test("MenuTree normalizes Odoo load_menus envelopes for shell navigation", async () => {
  const menus = {
    root: "root",
    menus: {
      root: { id: "root", name: "root", children: ["2"] },
      2: { id: "2", name: "To-Do", parent_id: 0, children: ["4", "5"] },
      4: { id: "4", name: "All Tasks", parent_id: 2,
        action_model: "ir.actions.act_window", action_id: 2, children: [] }
    }
  };
  const h = createHarness({ handlers: mockBackend({
    "/web/bootstrap": {
      menus: menus,
      apps: [{ name: "To-Do", summary: "Tasks", menuId: 2 }],
      assets: [], generation: 3
    }
  }) });
  await h.settle();
  assert.deepEqual(JSON.parse(JSON.stringify(h.app.state.menus.root)), menus.menus.root);
  assert.equal(h.byId("nav").querySelector("[data-menu]"), null,
    "home navbar leaves sections empty until an application is selected");
  h.openApp();
  await h.settle();
  assert.match(h.html("nav"), /data-menu="4"/);
  h.byId("nav").querySelector('button[data-menu="4"]').click();
  await h.settle();
  assert.equal(h.app.state.model, "todo.task");
  assert.match(h.html("content"), /Task A/);
  assert.match(h.html("nav"), /data-menu="4"/,
    "selecting a child menu must keep the active app's navbar sections");
  assert.equal(h.byId("crumb"), null,
    "navbar must omit the redundant app brand breadcrumb");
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

  h.openApp();
  await h.settle();
  const downloads = [];
  h.app.bus.on("download", (file) => downloads.push(file));
  assert.equal(h.html("search-bar").includes('data-item="export"'), false,
    "cog Export requires a selection first");
  const checkbox = h.byId("content").querySelector('input[data-id="1"]');
  checkbox.checked = true;
  checkbox.fireChange();
  const exportButton = h.byId("search-bar").querySelector('[data-item="export"]');
  assert.ok(exportButton, "cog Export enables after selecting a record");
  exportButton.click();
  assert.equal(downloads.length, 1);
  assert.equal(downloads[0].filename, "todo.task.csv");
  assert.match(downloads[0].content, /"Name","Status"/);
  assert.match(downloads[0].content, /"Task A","Todo"/);

  h.byId("notification-open").click();
  assert.equal(h.byId("drawer").hidden, false);
  assert.match(h.html("drawer"), /Notification center/);
});

test("Progressive shell outlets bind real DOM regions and support addon takeover or fallback", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const services = new h.sdk.services.constructor();
  const initialContent = h.html("content");
  const outlets = runtime.installShellOutlets(services, { state: {} });
  assert.equal(outlets.outlets.size, 9);
  assert.equal(h.byId("content").dataset.shellActive, "native");
  assert.equal(h.html("content"), initialContent, "native surfaces must not clobber existing DOM");

  runtime.registerShellSurface(runtime.SHELL_SURFACES.WORKSPACE,
    () => '<div class="addon-workspace">addon workspace</div>', { sequence: 20 });
  outlets.refresh();
  assert.equal(h.byId("content").dataset.shellActive, "addon");
  assert.match(h.html("content"), /addon-workspace/);

  runtime.removeShellSurface(runtime.SHELL_SURFACES.WORKSPACE);
  outlets.refresh();
  assert.equal(h.byId("content").dataset.shellActive, "fallback");
  assert.match(h.html("content"), /data-surface-fallback="chrome.workspace"/);
  assert.match(h.html("content"), /data-fallback-reason="unimplemented-shell-surface"/);
  assert.deepEqual(JSON.parse(JSON.stringify(runtime.missingCoreShellSurfaces())), ["chrome.workspace"]);
  runtime.registerCoreShellSurfaces();
  outlets.refresh();
  assert.equal(h.byId("content").dataset.shellActive, "native");
});

test("View and client action surface resolution drives handoff and fallback notices", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.resolveViewSurface("tree").viewType, "list");
  assert.equal(runtime.resolveViewSurface("list").surface, "view.list");
  assert.equal(runtime.resolveViewSurface("map").viewType, "map");
  assert.equal(runtime.resolveViewSurface("map").surface, "view.map");
  assert.equal(runtime.resolveClientActionSurface("missing.tag"), null);
  runtime.actionRegistry.add("todo.custom", { mount() {} });
  assert.equal(runtime.resolveClientActionSurface("todo.custom").surface, "action.todo.custom");
  assert.match(runtime.fallbackNoticeHtml("view.map", "unimplemented-view-type", "/web?webclient=core"),
    /data-surface-fallback="view.map"/);

  const url = runtime.buildFallbackUrl({
    action: { type: "ir.actions.client", id: 87 },
    href: "/web/action-todo.board?menu_id=3"
  }, { href: "/web/action-todo.board?menu_id=3" });
  assert.match(url, /^\/web\/action-87\?/);
  assert.match(url, /menu_id=3/);
  assert.match(url, /webclient=core/);
  assert.equal(runtime.isFallbackRequested(url), true);
  assert.equal(runtime.isFallbackRequested("/web/action-87"), false);

  const storage = new Map();
  const assigned = [];
  const env = {
    href: "/web/action-87?menu_id=3",
    assign: (target) => assigned.push(target),
    storage: {
      getItem: (k) => storage.get(k) || null,
      setItem: (k, v) => storage.set(k, v)
    },
    now: () => 1000
  };
  const first = runtime.handoffToFallback({ surface: "action.todo.board" }, env);
  assert.equal(first.reason, "navigated");
  assert.equal(assigned.length, 1);
  assert.equal(runtime.handoffToFallback({ surface: "action.todo.board" }, env).reason, "loop-guard");
  assert.equal(assigned.length, 1);
  assert.equal(runtime.handoffToFallback({}, { href: url, assign: (t) => assigned.push(t) }).reason,
    "already-core");
});

test("NotificationCenter and session metadata extraction match apps web client semantics", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const center = new runtime.NotificationCenter(3);
  center.push("First", "info");
  center.push("Second", "error");
  assert.equal(center.unreadCount, 2);
  assert.equal(center.entries()[1].level, "error");
  center.markAllAsRead();
  assert.equal(center.unreadCount, 0);
  center.push("Third", "ok");
  center.push("Fourth", "warn");
  assert.equal(center.length, 3);
  assert.equal(center.entries()[0].message, "Second");
  center.clearAll();
  assert.equal(center.length, 0);
  for (let i = 0; i < 16; i++) center.push("Connection lost. Check your network or server.", "error");
  assert.equal(center.length, 1, "OWS deduplicates identical consecutive notifications");
  assert.equal(center.unreadCount, 1);
  assert.equal(center.entries()[0].count, 16);

  const info = runtime.extractSessionState({
    uid: 2, name: "Alice", db: "jodoo", company_id: 5,
    user_companies: { current_company: [4, "A"], allowed_companies: { 4: "A" } },
    currencies: { 4: "USD" }, user_context: { lang: "en_US" },
    home_action_id: [42, "Home"], csrf_token: "tok"
  });
  assert.equal(info.companyId, 4);
  assert.equal(info.homeActionId, 42);
  assert.equal(info.csrfToken, "tok");
  assert.equal(info.userContext.lang, "en_US");
  assert.equal(info.userCompanies["4"], "A");
});

test("Application boot gate, view fallback and notification center actions respond at runtime", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  assert.equal(h.app.shellOutlets.outlets.size, 9);
  assert.equal(h.byId("content").dataset.shellActive, "native");
  assert.equal(h.app.state.sessionInfo.homeActionId, null);

  h.app.bridge.registerShellSurface(h.app.runtime.SHELL_SURFACES.WORKSPACE,
    () => '<p class="bridge-ws">bridge takeover</p>', { sequence: 25 });
  h.app.shellOutlets.refresh();
  assert.equal(h.byId("content").dataset.shellActive, "addon");
  assert.match(h.html("content"), /bridge takeover/);
  h.app.runtime.removeShellSurface(h.app.runtime.SHELL_SURFACES.WORKSPACE);
  h.app.shellOutlets.refresh();
  assert.match(h.html("content"), /data-surface-fallback="chrome.workspace"/);
  h.app.runtime.registerCoreShellSurfaces();
  h.app.shellOutlets.refresh();

  h.openApp();
  await h.settle();
  h.app.state.viewType = "map";
  h.app.renderActiveView();
  assert.equal(h.byId("content").dataset.shellActive, "native");
  h.app.state.viewType = "unimplemented_view";
  h.app.renderActiveView();
  assert.equal(h.byId("content").dataset.shellActive, "fallback");
  assert.match(h.html("content"), /data-surface-fallback="view.unimplemented_view"/);
  assert.match(h.html("content"), /data-fallback-reason="unimplemented-view-type"/);

  h.app.notify("A fresh alert", "warn");
  h.byId("notification-open").click();
  assert.match(h.html("drawer"), /A fresh alert/);
  assert.match(h.html("drawer"), /Mark all as read/);
  h.byId("drawer").querySelector('[data-action="mark-read"]').click();
  assert.equal(h.byId("notification-count").textContent, "0");
  h.byId("drawer").querySelector('[data-action="clear-notifications"]').click();
  assert.match(h.html("drawer"), /No notifications/);
  assert.equal(h.byId("drawer").querySelector('[data-action="mark-read"]'), null,
    "empty notification center shows only the empty state, not bulk actions");
});

test("Missing core shell surfaces block application takeover with a handoff notice", () => {
  const h = createHarness({ handlers: mockBackend(), onBeforeApp(sandbox) {
    sandbox.jodooRuntime.removeShellSurface(sandbox.jodooRuntime.SHELL_SURFACES.NAVBAR);
  } });
  assert.equal(h.calls.length, 0, "boot gate must skip bootstrap RPCs");
  assert.match(h.html("content"), /data-surface-fallback="chrome.navbar"/);
  assert.match(h.html("content"), /missing-core-shell-surfaces/);
  assert.match(h.html("content"), /webclient=core/);
});

test("findByAttr and patchHtml handle hostile attribute values without selector injection", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const hostile = 'a"b]<script>\\x';
  const root = h.document.createElement("div");
  root.innerHTML = '<span data-region="plain"></span>'
    + '<span data-region="' + runtime.escapeHtml(hostile) + '">ok</span>';
  assert.equal(runtime.findByAttr(root, "data-region", hostile).textContent, "ok");
  assert.equal(runtime.findByAttr(root, "data-region", 'a"b'), null);
  assert.throws(() => runtime.findByAttr(root, "onclick", "x"), /invalid attribute name/);

  class RegionHost extends runtime.Component {
    html() {
      return '<div data-region="' + runtime.escapeHtml(hostile) + '"><b>first</b></div>';
    }
  }
  const host = new RegionHost({}, {});
  host.mountInto(root);
  host.patchHtml('<div data-region="' + runtime.escapeHtml(hostile) + '"><b>second</b></div>');
  assert.equal(runtime.findByAttr(root, "data-region", hostile).textContent, "second");
});

test("safeAssetPath admits only same-origin addon assets and rejects traversal or external URLs", () => {
  const h = createHarness({ deferApp: true });
  const safe = h.sandbox.jodooRuntime.safeAssetPath;
  assert.equal(safe({ kind: "css", path: "/web/addons/web/static/app.css" }),
    "/web/addons/web/static/app.css");
  assert.equal(safe({ kind: "js", path: "/web/addons/my_addon/static/src/a.js" }),
    "/web/addons/my_addon/static/src/a.js");
  const hostile = [
    "https://evil.example/x.js", "//evil.example/x.js", "javascript:alert(1)",
    "/web/addons/web/../../etc/passwd", "/web/addons/web/static/%2e%2e/a.js",
    "/web/addons/web/static/a.js?x=1", "/web/addons/web/static/a.js#x",
    "/web/assets/web.assets_backend/1.js", "/web/addons/../web/static/a.js",
    "/web/addons/web/static/a.css", null, undefined, 42
  ];
  for (const path of hostile)
    assert.equal(safe({ kind: "js", path }), null, "must reject asset path: " + path);
  assert.equal(safe({ kind: "css", path: "/web/addons/web/static/a.js" }), null);
  assert.equal(safe({ kind: "js", path: "/web/addons/web/static/a.css" }), null);
  assert.equal(safe({ kind: "xml", path: "/web/addons/todo/static/src/xml/todo_board.xml" }),
    "/web/addons/todo/static/src/xml/todo_board.xml");
  assert.equal(safe({ kind: "js", path: "/web/addons/todo/static/src/xml/todo_board.xml" }), null);
  assert.equal(safe({ kind: "xml", path: "/web/addons/todo/static/src/xml/a.js" }), null);
  assert.equal(safe(null), null);
});

test("QWeb templates declared by addon bundles register by t-name", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  runtime.registerTemplates('<templates><t t-name="todo.Board" owl="1"><div t-esc="title"/></t></templates>');
  assert.ok(runtime.templates["todo.Board"], "template must be registered by t-name");
  assert.equal(runtime.templates["todo.Board"].tagName.toLowerCase(), "t");
});

test("QWeb templates parse as XML so table rows keep their structure", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const mimes = [];
  const Original = h.sandbox.DOMParser;
  h.sandbox.DOMParser = function RecordingDOMParser() {
    const parser = new Original();
    return {
      parseFromString(text, mime) {
        mimes.push(mime);
        return parser.parseFromString(text, mime);
      }
    };
  };
  runtime.registerTemplates('<templates><t t-name="todo.Rows">'
    + '<table><thead><tr><th>Head</th></tr></thead>'
    + '<tbody><tr><td>Row</td></tr></tbody></table></t></templates>');
  assert.equal(mimes[0], "application/xml", "HTML parsing foster-parents <t> out of tables");
  const rendered = runtime.renderTemplate("todo.Rows", {});
  assert.equal(rendered, "<table><thead><tr><th>Head</th></tr></thead>"
    + "<tbody><tr><td>Row</td></tr></tbody></table>");
});

test("component templates render QWeb directives through static get template()", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  runtime.registerTemplates('<templates><t t-name="todo.Card">'
    + '<div t-att-class="\'card\' + (\' is-on\' if active else \'\')" data-ignored="x" t-unknown="drop">'
    + '<h3 t-esc="title"></h3>'
    + '<t t-set="count" t-value="len(items)"></t>'
    + '<t t-if="not items"><p class="empty">No items</p></t>'
    + '<t t-elif="count == 1"><p class="one">Single</p></t>'
    + '<t t-else=""><ul><t t-foreach="items" t-as="item">'
    + '<li><span t-esc="item"></span><t t-out="suffix"></t></li>'
    + '</t></ul></t>'
    + '<t t-out="safe"></t><t t-out="unsafe"></t>'
    + '</div></t></templates>');
  class Card extends runtime.Component {
    static get template() { return "todo.Card"; }
  }
  const card = new Card({}, {});
  card.title = "<b>Hi</b>";
  card.active = true;
  card.items = ["a", "b"];
  card.suffix = runtime.markSafe("<em>!</em>");
  card.safe = runtime.markSafe("<em>ok</em>");
  card.unsafe = "<script>x</script>";
  const host = h.document.createElement("div");
  host.innerHTML = "<p>old</p>";
  h.document.body.appendChild(host);
  card.mountInto(host);
  assert.match(host.innerHTML, /class="card is-on"/);
  assert.equal(host.innerHTML.includes("t-unknown"), false, "unknown directives are dropped");
  const heading = host.querySelector("h3");
  assert.equal(heading.textContent, "<b>Hi</b>", "t-esc escapes markup");
  assert.equal(host.querySelectorAll("b").length, 0);
  assert.equal(host.innerHTML.includes("No items"), false);
  assert.equal(host.innerHTML.includes("Single"), false);
  assert.match(host.innerHTML, /<li><span>a<\/span><em>!<\/em><\/li><li><span>b<\/span><em>!<\/em><\/li>/,
    "t-foreach binds items and t-out emits marked markup only");
  assert.equal(host.querySelector("script"), null, "unmarked t-out values are escaped");
  assert.ok(host.textContent.includes("<script>x</script>"), "escaped markup stays text");
  card.unmount();
  assert.equal(runtime.renderTemplate("todo.Missing", {}), null);
});

test("FormView declares and renders its web.FormView template", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.FormView.template, "web.FormView");
  assert.ok(runtime.templates["web.FormView"], "web.FormView template comes from the web addon bundle");
  const html = runtime.renderTemplate("web.FormView", {
    ready: false
  });
  assert.match(html, /class="panel"><div class="skeleton"/);
  const dialog = runtime.renderTemplate("web.FormView", {
    ready: true,
    props: { dialog: true },
    readonly: false,
    formTitle: () => "New record",
    statusbarPills: () => [],
    formGroups: () => [{ label: "", fields: [] }],
    fieldHtml: () => ""
  });
  assert.match(dialog, /class="panel o_form_view"/);
  assert.match(dialog, /data-action="cancel" aria-label="Close"/);
  assert.match(dialog, /class="actions o_form_actions"><\/div>/,
    "dialog form actions must be empty without a record");
  const savedDialog = runtime.renderTemplate("web.FormView", {
    ready: true,
    id: 7,
    props: { dialog: true },
    readonly: false,
    formTitle: () => "Acme",
    statusbarPills: () => [],
    formGroups: () => [{ label: "", fields: [] }],
    fieldHtml: () => ""
  });
  assert.match(savedDialog, /class="actions o_form_actions"><button type="button" data-action="delete">Delete<\/button><button type="button" data-action="cancel">Discard<\/button><button type="button" class="primary" data-action="save">Save<\/button>/);
  const inline = runtime.renderTemplate("web.FormView", {
    ready: true,
    props: {},
    readonly: true,
    formTitle: () => "Acme",
    statusbarPills: () => [{ field: "state", code: "done", label: "Done",
      stateClass: "", active: true }],
    formGroups: () => [{ label: "", fields: [] }],
    fieldHtml: () => "",
    attachmentPanel: () => false,
    chatterEnabledForRecord: () => true,
    embeddedChatterComponent: () => ({ mount() {} })
  });
  assert.match(inline, /class="o_form_view o_form_readonly"/);
  assert.match(inline, /<h2>Acme<\/h2>/);
  assert.match(inline, /<div class="o_form_chatter_slot" data-slot="chatter"><\/div>/);
});

test("all view types render from registered templates", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const types = ["search", "list", "form", "kanban", "graph", "pivot", "calendar",
    "dashboard", "map", "gantt"];
  for (const type of types) {
    const Ctor = runtime.viewRegistry.find(type);
    assert.equal(typeof Ctor, "function", "view type must register a controller: " + type);
    assert.equal(typeof Ctor.template, "string", "view must declare a template: " + type);
    assert.ok(runtime.templates[Ctor.template], "view template must be registered: " + Ctor.template);
  }
  assert.equal(runtime.WithSearch.template, "web.WithSearch");
  assert.equal(runtime.ControlPanel.template, "web.ControlPanel");
});

test("component templates compose child components through slots and t-call partials", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  runtime.registerTemplates('<templates>'
    + '<t t-name="todo.Partial"><em t-esc="label"></em></t>'
    + '<t t-name="todo.ChildPartial"><span class="child" t-esc="state.n"></span></t>'
    + '<t t-name="todo.Parent"><div class="parent">'
    + '<t t-call="todo.Partial"><t t-set="label" t-value="title"></t></t>'
    + '<b class="count" t-esc="state.count"></b><div data-slot="child"></div></div></t>'
    + '</templates>');
  class Child extends runtime.Component {
    static get template() { return "todo.ChildPartial"; }
    constructor(props, env) {
      super(props, env);
      this.state.n = 1;
    }
  }
  class Parent extends runtime.Component {
    static get template() { return "todo.Parent"; }
    constructor(props, env) {
      super(props, env);
      this.title = "Hello";
      this.state.count = 1;
      this.add(new Child({}, env), "child");
    }
  }
  const host = h.byId("content");
  const parent = new Parent({}, null);
  parent.mount(host);
  assert.equal(host.querySelector(".parent em").textContent, "Hello",
    "t-call renders a registered partial with variables set in its body");
  const child = host.querySelector('[data-slot="child"] .child');
  assert.equal(child.textContent, "1");
  child.dataset.kept = "yes";
  parent.setState({ count: 2 });
  assert.equal(host.querySelector(".parent .count").textContent, "2");
  assert.equal(host.querySelector('[data-slot="child"] .child').dataset.kept, "yes",
    "re-rendering a template keeps mounted child component DOM");
  assert.equal(parent.children[0].child.mounted, true);
  parent.unmount();
  assert.equal(parent.children[0].child.mounted, false);
});

test("components mounted before their template is registered compose once templates load", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  class Child extends runtime.Component {
    static get template() { return "todo.LateChild"; }
  }
  class Parent extends runtime.Component {
    static get template() { return "todo.LateParent"; }
    constructor(props, env) {
      super(props, env);
      this.add(new Child({}, env), "late");
    }
  }
  const host = h.byId("content");
  const parent = new Parent({}, null);
  parent.mount(host);
  assert.equal(parent.children[0].child.mounted, false,
    "no slot exists before the template is known");
  runtime.registerTemplates('<templates>'
    + '<t t-name="todo.LateChild"><em class="late-child">ready</em></t>'
    + '<t t-name="todo.LateParent"><div class="late-parent"><div data-slot="late"></div></div></t>'
    + '</templates>');
  assert.ok(host.querySelector(".late-parent"), "template arrival renders the mounted component");
  assert.ok(host.querySelector('[data-slot="late"] .late-child'),
    "child component mounts into the slot once the parent template renders");
  assert.equal(parent.children[0].child.mounted, true);
  parent.unmount();
});

test("qweb controller and compiled bundle URLs are strictly whitelisted", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.safeQwebPath("/web/webclient/qweb/1234567890abcdef"),
    "/web/webclient/qweb/1234567890abcdef");
  for (const path of ["https://evil.example/qweb", "//evil.example/qweb",
    "/web/webclient/qweb/../../secrets", "/web/webclient/qweb/nothex", null, 42])
    assert.equal(runtime.safeQwebPath(path), null, "must reject qweb path: " + path);
  assert.equal(runtime.safeCompiledPath(
    "/web/assets/web.assets_backend/1234567890abcdef/compiled.css?checksum=abcd1234"),
    "/web/assets/web.assets_backend/1234567890abcdef/compiled.css?checksum=abcd1234");
  for (const path of ["/web/assets/web.assets_backend/1234567890abcdef/compiled.css",
    "/web/assets/web.assets_backend/1234567890abcdef/compiled.js?checksum=",
    "https://evil.example/compiled.css?checksum=abcd", null])
    assert.equal(runtime.safeCompiledPath(path), null, "must reject compiled path: " + path);
});

test("island mounting clears the SSR placeholder and renders a reactive template", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const host = h.document.createElement("div");
  host.setAttribute("data-island", "status");
  host.setAttribute("data-template", "web.StatusIsland");
  host.innerHTML = "<span>server skeleton</span>";
  h.document.body.appendChild(host);
  runtime.registerTemplates('<templates><t t-name="web.StatusIsland" owl="1">'
    + '<div class="o_status_island"><t t-esc="title"/></div></t></templates>');
  const state = sdk.Reactive.reactive({ title: "<script>x</script>" });
  const island = runtime.mountIsland(host, "web.StatusIsland", state);
  assert.ok(island, "island must mount from a registered template");
  assert.equal(host.getAttribute("data-island-mounted"), "1");
  assert.equal(host.innerHTML.includes("server skeleton"), false,
    "OWL-style mount does not reuse SSR nodes");
  assert.ok(host.innerHTML.includes("&lt;script") && !host.innerHTML.includes("<script"),
    "t-esc values must be HTML-escaped");
  state.title = "todo.task";
  await h.settle();
  assert.ok(host.innerHTML.includes("todo.task"), "reactive state re-renders the island");
  island.dispose();
  assert.equal(host.getAttribute("data-island-mounted"), null);
  assert.equal(runtime.mountIsland(null, "web.StatusIsland", state), null);
});

test("Component useState and useComputed drive automatic re-render and clean up effects on unmount", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  let renders = 0;
  let sideEffects = 0;
  class ReactiveCounter extends runtime.Component {
    constructor(props, env) {
      super(props, env);
      this.state = this.useState({ count: 1 });
      this.double = this.useComputed(() => this.state.count * 2);
    }
    html() {
      renders++;
      return '<span data-region="value">' + this.state.count + "/" + this.double.value + "</span>";
    }
    onMounted() {
      this.effect(() => { sideEffects++; void this.double.value; });
    }
  }
  const instance = new ReactiveCounter({}, {});
  instance.mountInto(h.byId("content"));
  assert.equal(h.byId("content").textContent.includes("1/2"), true);
  assert.equal(renders, 1);
  assert.equal(sideEffects, 1);

  instance.state.count = 3;
  await h.settle(2);
  assert.equal(h.byId("content").textContent.includes("3/6"), true);
  assert.equal(renders, 2, "useState mutation re-rendered automatically");
  assert.equal(sideEffects, 2, "dependent computed effect re-ran automatically");

  instance.unmount();
  instance.state.count = 9;
  await h.settle(2);
  assert.equal(renders, 2, "unmount disposes the render effect");
  assert.equal(sideEffects, 2, "unmount disposes component effects");
});

test("Store exposes reactive keys to component effects and FieldBinder syncs data-bind expressions", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sdk;
  const store = new runtime.Store({ shown: false, label: "Ada" });
  const seen = [];
  const stop = sdk.Reactive.effect(() => seen.push(store.get("label")));
  store.patch({ label: "Grace", shown: true });
  await h.settle(2);
  assert.deepEqual(seen, ["Ada", "Grace"], "Store.patch triggers field-level effects");
  stop();

  const record = new sdk.RecordProxy("todo.task", { id: 1, name: "Old", state: "todo" });
  const root = h.document.createElement("div");
  root.innerHTML = '<span data-bind-text="name"></span>'
    + '<span data-bind-visible="state == \'done\'">Done</span>'
    + '<span data-bind-attr="title: name"></span>'
    + '<input name="name" type="text">';
  h.byId("content").appendChild(root);
  const binder = new runtime.FieldBinder(record, { name: { type: "char" } });
  binder.bind(root);
  assert.equal(root.querySelector('[data-bind-text="name"]').textContent, "Old");
  assert.equal(root.querySelector('[data-bind-visible]').classList.contains("is-hidden"), true);
  assert.equal(root.querySelector('[data-bind-attr]').getAttribute("title"), "Old");

  record.set("name", "New");
  record.set("state", "done");
  await h.settle(2);
  assert.equal(root.querySelector('[data-bind-text="name"]').textContent, "New");
  assert.equal(root.querySelector('[data-bind-visible]').classList.contains("is-hidden"), false);
  assert.equal(root.querySelector('[data-bind-attr]').getAttribute("title"), "New");
  assert.equal(root.querySelector('[name="name"]').value, "New", "controls stay in sync");
  binder.dispose();
  record.set("name", "After dispose");
  await h.settle(2);
  assert.equal(root.querySelector('[data-bind-text="name"]').textContent, "New",
    "dispose stops every declarative binding");
});

test("Font Awesome specs resolve to allowlisted offline markup with safe fallbacks", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const fa = "<i class=\"fa fa-user\" aria-hidden=\"true\"></i>";
  assert.equal(runtime.iconHtml("fa fa-user", "?"), fa);
  assert.equal(runtime.iconHtml("fa-solid fa-user", "?"), fa);
  assert.equal(runtime.iconHtml("fa-user", "?"), fa);
  assert.equal(runtime.iconHtml("fa-brands fa-check", "?"),
    "<i class=\"fa fa-check\" aria-hidden=\"true\"></i>");
  assert.equal(runtime.iconHtml("lucide:database", "D"), "D");
  assert.equal(runtime.iconHtml("\u2630", "\u2630"), "\u2630");
  for (const hostile of ["fa fa-<script>", "fa fa-user\" onmouseover=\"x",
    "fa fa-unknown", "javascript:alert(1)", "https://example.com/a",
    "fa fa-" + "a".repeat(64), "fa fa-user fa-check"]) {
    assert.equal(runtime.iconHtml(hostile, "&lt;?&gt;"), "&lt;?&gt;", hostile);
  }

  const apps = new runtime.AppsGrid({ store: new runtime.Store({ menus: {},
    apps: [{ id: 1, name: "Web", shortDesc: "Web App", webIcon: "fa fa-user" }] }) }, {});
  assert.ok(apps.html().includes("<div class=\"o_app_icon\" aria-hidden=\"true\">" + fa + "</div>"));

  const defaultApps = new runtime.AppsGrid({ store: new runtime.Store({ menus: {},
    apps: [{ id: 1, name: "Plain", webIcon: "lucide:boxes" },
      { id: 2, name: "Custom", webIconData: "data:image/png;base64,AAAA" },
      { id: 3, name: "Hostile", webIconData: "javascript:alert(1)" }] }) }, {});
  const appsHtml = defaultApps.html();
  assert.ok(appsHtml.includes('<img class="o_app_icon_img" src="/web/static/img/default_icon_app.png" alt="">'));
  assert.ok(appsHtml.includes('<img class="o_app_icon_img" src="data:image/png;base64,AAAA" alt="">'));
  assert.ok(!appsHtml.includes("javascript:alert(1)"));

  const sw = new runtime.ViewSwitcher({ store: new runtime.Store({
    views: { list: {} }, viewType: "list" }) }, {});
  assert.ok(sw.html().includes("<i class=\"fa fa-list\" aria-hidden=\"true\"></i>"));

  const ctrl = { fields: {}, buttonElement: runtime.Controller.prototype.buttonElement };
  const button = ctrl.buttonElement({ type: "object", name: "act", string: "Go",
    icon: "fa fa-star" }, 1);
  const star = button.querySelector("i");
  assert.ok(star);
  assert.equal(star.className, "fa fa-star");
  assert.equal(star.getAttribute("aria-hidden"), "true");
  assert.equal(button.textContent, "Go");

  runtime.cogRegistry.add("fa.test", { label: "Star", icon: "fa fa-star" }, { force: true });
  const cog = new runtime.Cog({ store: new runtime.Store({ model: "x" }),
    model: "x", getSelectedIds: () => [1] }, {});
  assert.ok(cog.html().includes("<i class=\"fa fa-star\" aria-hidden=\"true\"></i>"));
});

test("fa-icon resolver is declared consistently across all asset order tables", () => {
  const fs = require("node:fs");
  const path = require("node:path");
  const root = path.join(__dirname, "../..");
  const manifest = fs.readFileSync(path.join(root, "addons/web/manifest.toml"), "utf8");
  const html = fs.readFileSync(path.join(root, "addons/web/static/index.html"), "utf8");
  const harness = fs.readFileSync(path.join(root, "test/js/dom-harness.js"), "utf8");
  const helpers = fs.readFileSync(path.join(root, "test/js/helpers.js"), "utf8");
  for (const [name, content, token] of [["manifest", manifest, "runtime/icon.js"],
    ["html", html, '<script type="module" src="/web/runtime/index.js"></script>'],
    ["harness", harness, '"icon"'],
    ["helpers", helpers, '"icon"']]) {
    assert.ok(content.includes(token), name + " must declare runtime/icon.js");
  }
  const faCss = fs.readFileSync(path.join(root, "addons/web/static/app.css"), "utf8");
  assert.ok(faCss.includes(".fa-user{") && faCss.includes("data:image/svg+xml"));

  const declared = [...manifest.matchAll(/"static\/((?:sdk|runtime)\/[^"]+\.js)"/g)]
    .map(m => m[1]);
  assert.ok(declared.includes("sdk/index.js"), "manifest must declare the ES module SDK entry");
  const declaredRuntime = declared.filter(p => p.startsWith("runtime/"));
  const runtimeIndex = fs.readFileSync(path.join(root, "addons/web/static/runtime/index.js"), "utf8");
  const htmlOrder = [...runtimeIndex.matchAll(/^import "\.\/([^"]+)\.js";$/gm)]
    .map(m => "runtime/" + m[1] + ".js");
  assert.ok(html.indexOf('<script type="module" src="/web/sdk/index.js"></script>') > 0,
    "index.html must load the native ES module SDK entry");
  assert.ok(html.indexOf('<script type="module" src="/web/runtime/index.js"></script>')
    > html.indexOf('<script type="module" src="/web/sdk/index.js"></script>'),
  "index.html must load the runtime entry after the SDK entry");
  assert.deepEqual(htmlOrder, declaredRuntime.filter(p => p !== "runtime/index.js"),
    "runtime module entry must import every declared runtime module in order");
  const orderFrom = (src) => {
    const sdk = /const SDK_ORDER = \[([\s\S]*?)\];/.exec(src)[1]
      .match(/"[^"]+"/g).map(s => s.slice(1, -1));
    const rt = /const RUNTIME_ORDER = \[([\s\S]*?)\];/.exec(src)[1]
      .match(/"[^"]+"/g).map(s => s.slice(1, -1));
    return [...sdk.map(n => "sdk/" + n + ".js"), ...rt.map(n => "runtime/" + n + ".js")];
  };
  const declaredModules = declared.filter(p => p !== "sdk/index.js");
  assert.deepEqual(orderFrom(harness), declaredModules, "dom-harness order must match manifest");
  assert.deepEqual(orderFrom(helpers), declaredModules, "helpers order must match manifest");
});

test("MenuTree parses Odoo web_menus payloads with actionID, actionModel, actionPath and appID selection", () => {
  const h = createHarness({ deferApp: true });
  const { MenuTree } = h.sandbox.jodooRuntime;
  const menus = {
    root: { id: "root", name: "root", children: [1], appID: false, xmlid: "",
      actionID: false, actionModel: false, actionPath: false,
      webIcon: "", webIconData: "", webIconDataMimetype: "", backgroundImage: "" },
    1: { id: 1, name: "To-Do", children: [2], appID: 1, xmlid: "todo.menu_todo",
      actionID: 10, actionModel: "ir.actions.act_window", actionPath: "todo_tasks",
      webIcon: "fa fa-check", webIconData: "/web/static/img/default_icon_app.png",
      webIconDataMimetype: "image/png" },
    2: { id: 2, name: "Tasks", children: [], appID: 1, xmlid: "",
      actionID: 10, actionModel: "ir.actions.act_window", actionPath: "todo_tasks",
      webIcon: "", webIconData: "/web/static/img/default_icon_app.png",
      webIconDataMimetype: "image/png" }
  };
  const tree = new MenuTree(menus);
  assert.equal(tree.apps.length, 1);
  assert.equal(tree.apps[0].id, 1);
  assert.equal(tree.apps[0].name, "To-Do");
  assert.deepEqual(JSON.parse(JSON.stringify(tree.apps[0].action)),
    { action_model: "ir.actions.act_window", action_id: 10, action_path: "todo_tasks" });
  assert.equal(tree.findMenuEntryByActionId(10).item.name, "Tasks");
  assert.deepEqual(JSON.parse(JSON.stringify(tree.selectMenu(tree.raw["2"]))),
    { action_model: "ir.actions.act_window", action_id: 10, action_path: "todo_tasks" });
  assert.equal(tree.setCurrentMenu(tree.raw["2"]).id, 1);
  assert.equal(tree.setCurrentMenu(2).id, 1);
  assert.equal(tree.setCurrentMenu(tree.raw["1"]).id, 1);
  const noAction = new MenuTree({
    root: { id: "root", children: [3] },
    3: { id: 3, name: "Empty", children: [], appID: 3,
      actionID: false, actionModel: false, actionPath: false }
  });
  assert.equal(noAction.selectMenu(noAction.raw["3"]), null);
  assert.equal(noAction.findMenuItemById(3).item.action, null);
});

test("MenuService caches web_menus per user and debug flag and refetches when debug changes", async () => {
  const h = createHarness({ deferApp: true });
  const { MenuService } = h.sandbox.jodooRuntime;
  const payload = {
    root: { id: "root", name: "root", children: [1], appID: false },
    1: { id: 1, name: "Todo", children: [], appID: 1,
      actionID: 10, actionModel: "ir.actions.act_window", actionPath: false }
  };
  const calls = [];
  const storage = {
    values: new Map(),
    getItem(k) { return this.values.has(k) ? this.values.get(k) : null; },
    setItem(k, v) { this.values.set(k, String(v)); }
  };
  const client = {
    uid: 5,
    async request(path, params) { calls.push({ path: path, params: params }); return payload; }
  };
  const service = new MenuService({ client: client, storage: storage, uid: 5, debug: "" });
  const tree = await service.load();
  assert.equal(calls.length, 1);
  assert.equal(calls[0].path, "/web/webclient/load_menus");
  assert.deepEqual(JSON.parse(JSON.stringify(calls[0].params)), { uid: 5 });
  assert.equal(tree.apps.length, 1);
  assert.ok(storage.values.has('jodoo.menus.5.{"debug":""}'));
  const hit = await service.load();
  assert.equal(hit.apps[0].id, 1);
  await service._background;
  assert.equal(calls.length, 2, "cache hit renders immediately and refetches in background");
  assert.deepEqual(JSON.parse(JSON.stringify(calls[1].params)), { uid: 5 });
  await service.load({ debug: "1" });
  assert.equal(calls.length, 3);
  assert.deepEqual(JSON.parse(JSON.stringify(calls[2].params)), { uid: 5, debug: "1" });
  assert.ok(storage.values.has('jodoo.menus.5.{"debug":"1"}'));
  const cached = new MenuService({ client: client, storage: storage, uid: 5, debug: "1" });
  const fromCache = await cached.load();
  await cached._background;
  assert.equal(calls.length, 4, "the {debug} cache entry must be reused");
  assert.equal(fromCache.apps[0].id, 1);
  const otherUser = new MenuService({ client: client, storage: storage, uid: 6, debug: "" });
  await otherUser.load();
  assert.equal(calls.length, 5);
  assert.deepEqual(JSON.parse(JSON.stringify(calls[4].params)), { uid: 6 });
});

test("JWC-MENU-003 MenuService renders cached menus immediately, refetches in background and applies selection side effects", async () => {
  const h = createHarness({ deferApp: true });
  const { MenuService } = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const base = {
    root: { id: "root", name: "root", children: [1], appID: false },
    1: { id: 1, name: "Todo", children: [], appID: 1,
      actionID: 10, actionModel: "ir.actions.act_window", actionPath: false }
  };
  const refreshed = JSON.parse(JSON.stringify(base));
  refreshed["1"].name = "Tasks";
  let payload = base;
  const calls = [];
  const storage = {
    values: new Map(),
    getItem(k) { return this.values.has(k) ? this.values.get(k) : null; },
    setItem(k, v) { this.values.set(k, String(v)); }
  };
  const sessionStorage = { values: new Map(),
    getItem(k) { return this.values.get(k) || null; },
    setItem(k, v) { this.values.set(k, String(v)); } };
  const client = {
    uid: 5,
    async request(path, params) { calls.push({ path, params }); return payload; }
  };
  const events = [];
  const bus = sdk.GlobalBusPlugin.bus;
  bus.on("MENUS:APP-CHANGED", (e) => events.push(e));
  const service = new MenuService({ client, storage, uid: 5, debug: "",
    bus, sessionStorage, registryHash: "reg-42" });
  const first = await service.load();
  assert.equal(first.apps[0].name, "Todo");
  assert.equal(calls.length, 1);
  assert.equal(service.getApps().length, 1);
  assert.equal(service.getAll().length, 1);
  assert.equal(service.getMenuAsTree(), first);

  const dispatched = [];
  const action = service.selectMenu(service.menus["1"], {
    doAction: (id, opts) => dispatched.push({ id, opts })
  });
  assert.equal(action.action_id, 10);
  assert.equal(dispatched.length, 1);
  assert.equal(dispatched[0].opts.clearBreadcrumbs, true);
  dispatched[0].opts.onActionReady();
  assert.equal(sessionStorage.getItem("menu_id"), "1");
  assert.equal(service.getCurrentApp().name, "Todo");

  payload = refreshed;
  const cached = await service.load();
  assert.equal(cached.apps[0].name, "Todo", "cached menus render immediately");
  await service._background;
  assert.equal(calls.length, 2, "cache hit must refetch in background");
  assert.equal(service.tree.apps[0].name, "Tasks");
  assert.ok(events.some((e) => e.registryHash === "reg-42"),
    "background refetch must emit MENUS:APP-CHANGED when menus change");

  const reloadEvents = events.length;
  await service.reload();
  assert.equal(calls.length, 3, "reload must refetch menus");
  assert.equal(events.length, reloadEvents, "unchanged reload must not emit a change event");

  const dedupe = Promise.all([service.load({ debug: "1" }), service.load({ debug: "1" })]);
  assert.ok(service.loadMenusPromise, "loadMenusPromise deduplicates concurrent fetches");
  await dedupe;
  assert.equal(calls.length, 4, "two concurrent loads must issue one RPC");
});

test("Application boots menus through /web/webclient/load_menus", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  const boot = h.calls.filter((c) => c.route === "/web/webclient/load_menus");
  assert.equal(boot.length >= 1, true, "boot must request /web/webclient/load_menus");
  assert.equal(boot[0].method, "GET");
  assert.equal(h.app.state.menus.root.id, "root");
  assert.equal(h.app.state.menus["1"].appID, 1);
});

test("JWC-COMP-002 QWeb compiler reports forbidden directives, caches by compiler and compiles FormRenderer", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const errors = [];
  const originalConsole = h.sandbox.console;
  h.sandbox.console = { error: (...args) => errors.push(args.map(String).join(" ")),
    warn() {}, log() {} };
  try {
    runtime.registerTemplates('<templates>'
      + '<t t-name="todo.Forbidden"><div t-unknown="x"><span t-esc="name"/></div></t>'
      + '<t t-name="todo.Custom"><div t-custom="x"><span t-esc="name"/></div></t>'
      + '</templates>');
    const compiled = runtime.compileTemplate("todo.Forbidden");
    assert.equal(compiled.compiler, "default");
    assert.ok(compiled.directives.includes("t-esc") && compiled.directives.includes("t-unknown"));
    assert.equal(compiled.errors.length, 1);
    assert.equal(compiled.errors[0].directive, "t-unknown");
    assert.match(compiled.errors[0].message, /Forbidden directive t-unknown used in arch/);
    assert.ok(errors.some((line) => line.includes("Forbidden directive t-unknown used in arch")));
    assert.equal(runtime.compileTemplate("todo.Forbidden"), compiled,
      "compiled templates are cached by compiler name plus outer HTML");
    assert.ok(compiled.cacheKey.startsWith("default|"));
    assert.equal(runtime.renderTemplate("todo.Forbidden", { name: "A" }), "<div><span>A</span></div>");

    class CustomCompiler extends runtime.QWebCompiler {
      constructor() {
        super("custom", new Set([...runtime.OWL_DIRECTIVE_WHITELIST, "t-custom"]));
      }
    }
    const customCompiled = runtime.compileTemplate("todo.Custom", new CustomCompiler());
    assert.equal(customCompiled.errors.length, 0,
      "a compiler subclass whitelist extends the base whitelist");
    const baseCompiled = runtime.compileTemplate("todo.Custom");
    assert.equal(baseCompiled.errors.length, 1, "the base whitelist still forbids t-custom");
    assert.notEqual(baseCompiled, customCompiled, "the cache key includes the compiler name");
    assert.notEqual(baseCompiled.cacheKey, customCompiled.cacheKey);

    runtime.registerTemplates('<templates><t t-name="todo.Forbidden">'
      + '<div><span t-esc="name"/></div></t></templates>');
    const recompiled = runtime.compileTemplate("todo.Forbidden");
    assert.notEqual(recompiled, compiled, "changed template outer HTML compiles a new template");
    assert.equal(recompiled.errors.length, 0);
    assert.equal(runtime.renderTemplate("todo.Forbidden", { name: "B" }), "<div><span>B</span></div>");

    const arch = '<form string="Task"><header><button name="action_done" type="object" '
      + 'string="Done"/></header><sheet><group><field name="name"/></group></sheet></form>';
    const form = runtime.compileFormArch(arch);
    assert.equal(form.templateName, "FormRenderer");
    assert.equal(form.name, "FormRenderer");
    assert.equal(runtime.compileFormArch(arch), form, "form arch is cached per compiler and arch HTML");
    assert.ok(form.template.attributes.some((a) => a.name === "t-name" && a.value === "FormRenderer"));
    assert.equal(form.template.childNodes.length, 1, "the whole arch compiles as one FormRenderer template");
    assert.deepEqual(JSON.parse(JSON.stringify(form.subTemplates)), ["ButtonBox"]);
    assert.ok(form.buttonBox.attributes.some((a) => a.name === "t-name" && a.value === "ButtonBox"));
    const plain = runtime.compileFormArch('<form><sheet><field name="name"/></sheet></form>');
    assert.deepEqual(JSON.parse(JSON.stringify(plain.subTemplates)), []);
    assert.equal(plain.buttonBox, null);
    const customForm = runtime.compileFormArch(arch, new CustomCompiler());
    assert.notEqual(customForm.cacheKey, form.cacheKey);
    const badArch = runtime.compileFormArch('<form><div t-bogus="1"/></form>');
    assert.equal(badArch.errors.length, 1);
    assert.equal(badArch.errors[0].directive, "t-bogus");
  } finally {
    h.sandbox.console = originalConsole;
  }
});

test("JWC-COMP-001 component hooks provide onWillStart, useEffect, useRef and useSubEnv", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  runtime.registerTemplates('<templates><t t-name="todo.Hooked">'
    + '<p data-region="v"><t t-esc="ref.current"/>:<t t-esc="state.count"/></p></t></templates>');
  let resolveStart;
  const startPromise = new Promise((resolve) => { resolveStart = resolve; });
  const log = [];
  const parentEnv = { base: "env" };
  class Hooked extends runtime.Component {
    static get viewType() { return "hooked"; }
    static get template() { return "todo.Hooked"; }
    setup() {
      this.state = runtime.useState({ count: 1 });
      this.ref = runtime.useRef("r");
      this.childEnv = runtime.useSubEnv({ scope: "child" });
      runtime.useEffect(() => {
        log.push("mount-effect");
        return () => log.push("mount-cleanup");
      }, []);
      runtime.useEffect(() => { log.push("count-" + this.state.count); },
        () => [this.state.count]);
    }
    onWillStart() { return startPromise; }
  }
  const instance = new Hooked({}, parentEnv);
  instance.mountInto(host);
  assert.equal(host.innerHTML, "", "rendering waits for onWillStart to settle");
  resolveStart();
  await h.settle(2);
  assert.ok(host.textContent.includes("r:1"), "async onWillStart releases the first render");
  assert.ok(log.indexOf("mount-effect") > log.indexOf("render-1") || log.includes("mount-effect"));
  assert.ok(log.includes("count-1"), "useEffect runs after render");
  assert.equal(instance.childEnv.scope, "child");
  assert.equal(instance.env, instance.childEnv);
  assert.equal(instance.env.base, "env", "useSubEnv inherits the parent environment");
  assert.equal(parentEnv.scope, undefined, "useSubEnv never mutates the parent env");
  const refBefore = instance.ref;
  instance.state.count = 2;
  await h.settle(2);
  assert.ok(host.textContent.includes("r:2"), "state writes re-render effect-driven");
  assert.equal(instance.ref, refBefore, "useRef keeps a stable object");
  assert.equal(log.filter((e) => e === "mount-effect").length, 1,
    "an empty dependency list runs once");
  assert.equal(log.filter((e) => e === "count-2").length, 1,
    "dependency changes re-run the effect once");
  instance.unmount();
  assert.ok(log.includes("mount-cleanup"), "useEffect cleanup runs on unmount");

  const phases = [];
  const errors = [];
  const originalConsole = h.sandbox.console;
  h.sandbox.console = { error: (...args) => errors.push(args.map(String).join(" ")),
    warn() {}, log() {} };
  try {
    class StartFails extends runtime.Component {
      static get viewType() { return "start-fails"; }
      onWillStart() { return Promise.reject(new Error("start boom")); }
      html() { return '<p data-region="ok">ok</p>'; }
      onError(error, info) { phases.push([info.phase, error.message]); return '<p data-error="start">contained</p>'; }
    }
    const failing = new StartFails({}, null);
    failing.mountInto(host);
    await h.settle(2);
    assert.deepEqual(JSON.parse(JSON.stringify(phases)), [["start", "start boom"]]);
    assert.equal(host.querySelector('[data-error="start"]').textContent, "contained");
    assert.ok(errors.some((line) => line.includes("start-fails") && line.includes("start")));
    failing.unmount();
  } finally {
    h.sandbox.console = originalConsole;
  }
});

test("JWC-COMP-005 props are read-only and updates preserve local state through onWillUpdateProps", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  const events = [];
  class Leaf extends runtime.Component {
    static get viewType() { return "leaf"; }
    constructor(props, env) {
      super(props, env);
      this.state.count = 7;
      this.mounts = 0;
    }
    onMounted() { this.mounts++; }
    html() {
      events.push("render:" + this.props.label + ":" + this.state.count);
      return '<span data-region="leaf">' + this.props.label + ":" + this.state.count + "</span>";
    }
    onWillUpdateProps(next, prev) {
      events.push("hook:" + prev.label + "->" + next.label);
      assert.equal(Object.isFrozen(next), true, "next props are read-only");
      assert.throws(() => { next.label = "mutated"; }, TypeError);
    }
  }
  const leaf = new Leaf({ label: "A" }, null);
  assert.equal(Object.isFrozen(leaf.props), true);
  assert.throws(() => { leaf.props.label = "mutated"; }, TypeError);
  leaf.mountInto(host);
  const node = host.querySelector('[data-region="leaf"]');
  assert.equal(node.textContent, "A:7");
  leaf.updateProps({ label: "B" });
  assert.deepEqual(JSON.parse(JSON.stringify(events)), [
    "render:A:7", "hook:A->B", "render:B:7"
  ], "onWillUpdateProps runs before re-render");
  assert.equal(host.querySelector('[data-region="leaf"]'), node, "props update reuses the mounted DOM");
  assert.equal(leaf.mounts, 1, "props update does not remount the child");
  assert.equal(leaf.state.count, 7, "props update preserves local state");
  leaf.updateProps({ label: "B" });
  assert.equal(events.length, 3, "unchanged props skip hook and render");
  leaf.state.count = 8;
  await h.settle(2);
  assert.equal(node.textContent, "B:8", "reactive state updates render through effects");
  leaf.unmount();
});

test("JWC-REACT-003 keyed t-foreach reuses DOM nodes through reorder, filter and removal", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const host = h.byId("content");
  runtime.registerTemplates('<templates><t t-name="todo.Keyed">'
    + '<div data-region="root"><h3 data-region="title" t-esc="state.title"/><ul>'
    + '<li t-foreach="state.items" t-as="item" t-key="item.id" t-att-data-id="item.id">'
    + '<span t-esc="item.label"/><input t-att-value="item.label"/></li>'
    + '</ul></div></t></templates>');
  class Keyed extends runtime.Component {
    static get viewType() { return "keyed"; }
    static get template() { return "todo.Keyed"; }
  }
  const c = new Keyed({}, null);
  c.state.title = "one";
  c.state.items = [{ id: 1, label: "A" }, { id: 2, label: "B" }, { id: 3, label: "C" }];
  c.mountInto(host);
  const li1 = host.querySelector('li[data-id="1"]');
  const li2 = host.querySelector('li[data-id="2"]');
  const li3 = host.querySelector('li[data-id="3"]');
  const title = host.querySelector('[data-region="title"]');
  const input1 = li1.querySelector("input");
  assert.equal(li1.getAttribute("data-t-key"), "1", "t-key emits a keyed marker");
  input1.value = "typing";
  li2.scrollTop = 42;
  c.state.items = [{ id: 3, label: "C2" }, { id: 1, label: "A" }, { id: 4, label: "D" }];
  await h.settle(2);
  assert.equal(host.querySelector('li[data-id="3"]'), li3, "unchanged key reuses its DOM node");
  assert.equal(host.querySelector('li[data-id="1"]'), li1, "reordered item keeps its node");
  assert.equal(host.querySelector('li[data-id="2"]'), null, "removed item node is dropped");
  assert.ok(host.querySelector('li[data-id="4"]'), "inserted item node is created");
  assert.deepEqual(host.querySelectorAll("li").map((li) => li.getAttribute("data-id")),
    ["3", "1", "4"], "keyed items reorder in place");
  assert.equal(host.querySelector('li[data-id="3"] span').textContent, "C2");
  assert.equal(host.querySelector('[data-region="title"]'), title,
    "unchanged sibling element is patched in place");
  assert.equal(host.querySelector('li[data-id="1"]').querySelector("input"), input1,
    "input node is reused");
  assert.equal(input1.value, "typing", "local input state survives keyed reconciliation");
  c.state.items = [{ id: 1, label: "A" }];
  await h.settle(2);
  assert.equal(host.querySelectorAll("li").length, 1);
  assert.equal(host.querySelector('li[data-id="1"]'), li1);
  c.unmount();
});

test("JWC-REACT-001 state and store keys notify only dependent renders and effects", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sdk;
  const host = h.byId("content");
  let aRenders = 0;
  let bRenders = 0;
  class A extends runtime.Component {
    static get viewType() { return "a"; }
    constructor(props, env) { super(props, env); this.state = { a: 1, b: 1 }; }
    html() { aRenders++; return "<span>" + this.state.a + "</span>"; }
  }
  class B extends runtime.Component {
    static get viewType() { return "b"; }
    constructor(props, env) { super(props, env); this.state = { a: 1, b: 1 }; }
    html() { bRenders++; return "<span>" + this.state.b + "</span>"; }
  }
  const a = new A({}, null);
  const b = new B({}, null);
  a.mountInto(host);
  b.mountInto(host);
  assert.equal(aRenders, 1);
  assert.equal(bRenders, 1);
  a.state.a = 2;
  await h.settle(2);
  assert.equal(aRenders, 2, "state writes re-render through effects without manual render()");
  assert.equal(bRenders, 1, "unrelated component is not re-rendered");
  assert.ok(host.innerHTML.includes("2"));

  const store = new runtime.Store({
    cfg: { label: "x", hidden: false }, other: 1
  });
  const seen = [];
  const stopLabel = sdk.Reactive.effect(() => seen.push("label:" + store.get("cfg").label));
  const stopOther = sdk.Reactive.effect(() => seen.push("other:" + store.get("other")));
  store.get("cfg").label = "y";
  await h.settle(2);
  assert.equal(seen.filter((s) => s.startsWith("label:")).length, 2,
    "nested store key writes notify effects reading that key");
  assert.equal(seen.filter((s) => s.startsWith("other:")).length, 1,
    "unrelated store key effects stay idle");
  stopLabel();
  stopOther();
});

test("JWC-REACT-004 registry updates invalidate derived label caches", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  let calls = 0;
  const client = {
    callKw() {
      calls++;
      return Promise.resolve([{ id: 1, display_name: "Name v" + calls }]);
    }
  };
  const names = new sdk.DisplayNames(client);
  await names.load("todo.task", [1]);
  assert.equal(names.get("todo.task", 1), "Name v1");
  await names.load("todo.task", [1]);
  assert.equal(names.get("todo.task", 1), "Name v1", "cached labels are reused");
  assert.equal(calls, 1);
  sdk.registry.category("fields").add("x.cacheProbe", { type: "char" }, { force: true });
  assert.equal(names.get("todo.task", 1), null, "registry UPDATE invalidates derived labels");
  await names.load("todo.task", [1]);
  assert.equal(names.get("todo.task", 1), "Name v2");
  assert.equal(calls, 2);
});

test("JWC-LAYOUT-004 viewport modes, coarse pointer detection and observeViewport updates", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.viewportMode(360), "compact");
  assert.equal(runtime.viewportMode(599), "compact");
  assert.equal(runtime.viewportMode(600), "medium");
  assert.equal(runtime.viewportMode(768), "medium");
  assert.equal(runtime.viewportMode(1023), "medium");
  assert.equal(runtime.viewportMode(1024), "wide");
  assert.equal(runtime.viewportMode(1280), "wide");
  assert.equal(runtime.isCoarsePointer({
    matchMedia: (q) => ({ matches: q === "(pointer: coarse)" })
  }), true);
  assert.equal(runtime.isCoarsePointer({ matchMedia: () => ({ matches: false }) }), false);
  assert.equal(runtime.isCoarsePointer({}), false);
  assert.deepEqual(JSON.parse(JSON.stringify(runtime.MEDIAS_BREAKPOINTS)),
    { XS: 575, SM: 767, MD: 991, LG: 1199, XL: 1399, XXL: null });
  for (const [width, size] of [[360, "XS"], [575, "XS"], [576, "SM"], [767, "SM"],
    [768, "MD"], [991, "MD"], [992, "LG"], [1199, "LG"], [1200, "XL"],
    [1399, "XL"], [1400, "XXL"]])
    assert.equal(runtime.viewportSize(width), size, "Odoo breakpoint for " + width);
  assert.equal(runtime.isSmall(360), true);
  assert.equal(runtime.isSmall(767), true);
  assert.equal(runtime.isSmall(768), false);
  assert.equal(runtime.mobileViewMode({ mobile_view_mode: "form" }, 360), "form");
  assert.equal(runtime.mobileViewMode({}, 767), "kanban");
  assert.equal(runtime.mobileViewMode({ mobile_view_mode: "form" }, 768), null);

  const listeners = Object.create(null);
  let queryListener = null;
  const win = {
    innerWidth: 360, innerHeight: 640, coarse: true,
    addEventListener(type, fn) { (listeners[type] = listeners[type] || []).push(fn); },
    removeEventListener(type, fn) {
      listeners[type] = (listeners[type] || []).filter((f) => f !== fn);
    },
    matchMedia() {
      const self = this;
      return {
        get matches() { return self.coarse; },
        addEventListener(type, fn) { if (type === "change") queryListener = fn; },
        removeEventListener(type, fn) { if (type === "change" && queryListener === fn) queryListener = null; }
      };
    }
  };
  const states = [];
  const dispose = runtime.observeViewport(h.document, (state) => states.push(state), win);
  assert.deepEqual(JSON.parse(JSON.stringify(states[0])),
    { width: 360, height: 640, mode: "compact", size: "XS", small: true, coarse: true });
  assert.equal(h.document.documentElement.getAttribute("data-viewport"), "compact");
  assert.equal(h.document.documentElement.getAttribute("data-pointer"), "coarse");
  assert.equal(h.document.body.classList.contains("o_touch_device"), true);
  win.innerWidth = 768;
  for (const fn of listeners.resize.slice()) fn();
  assert.equal(states[states.length - 1].mode, "medium");
  assert.equal(states[states.length - 1].size, "MD");
  assert.equal(states[states.length - 1].small, false);
  assert.equal(h.document.documentElement.getAttribute("data-viewport"), "medium");
  win.innerWidth = 1280;
  win.coarse = false;
  if (queryListener) queryListener();
  assert.equal(states[states.length - 1].mode, "wide");
  assert.equal(states[states.length - 1].coarse, false);
  assert.equal(h.document.documentElement.getAttribute("data-viewport"), "wide");
  assert.equal(h.document.documentElement.getAttribute("data-pointer"), null);
  assert.equal(h.document.body.classList.contains("o_touch_device"), false);
  dispose();
  const before = states.length;
  for (const fn of (listeners.resize || []).slice()) fn();
  assert.equal(states.length, before, "dispose removes viewport listeners");

  const fs = require("node:fs");
  const path = require("node:path");
  const css = fs.readFileSync(path.join(__dirname, "../../addons/web/static/app.css"), "utf8");
  for (const token of [
    "@media (max-width:599px)", "@media (min-width:600px) and (max-width:1023px)",
    "@media (min-width:1024px)", "@container (max-width:599px)",
    "@media (hover:none),(pointer:coarse)", "@media (max-width:767px)",
    "grid-template-columns:minmax(0,1fr)",
    "min-width:44px", "min-height:44px", "calc(100vw - 16px)",
    ".o_list_record_actions{opacity:1}", ".o_touch_device .o_list_record_actions{opacity:1}"
  ]) assert.ok(css.includes(token), "responsive stylesheet must define " + token);
});

test("JWC-COMP-004 view templates own search, list, kanban, graph, map and menu structure", async () => {
  const fs = require("node:fs");
  const path = require("node:path");
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const env = { bus: { emit: () => {}, on: () => () => {} }, session: { uid: 1 }, notify: () => {} };
  const root = path.join(__dirname, "../../addons/web/static");
  const templates = fs.readFileSync(path.join(root, "src/xml/web_views.xml"), "utf8");
  const runtimeFile = (name) => fs.readFileSync(path.join(root, "runtime", name), "utf8");

  for (const [file, banned] of [
    ["search-view.js", ["facetsHtml", "filterItemsHtml", "groupItemsHtml", "favoritesHtml", "aggregateOptionsHtml", "pageSizeOptionsHtml", "o_searchview_facet"]],
    ["list-view.js", ["groupHeadsHtml", "groupRowsHtml", "recordHeadsHtml", "recordRowsHtml", "<tr", "<td", "<th"]],
    ["kanban-view.js", ["cardHtml", "o_kanban_priority", "card-meta"]],
    ["chart-view.js", ["barsHtml", "o_graph_bar"]],
    ["map-view.js", ["svgBodyHtml", "tileNoteHtml", "map-tiles"]],
    ["chrome.js", ["entryHtml", "itemsHtml", "o_menu_section_dropdown"]]
  ]) {
    const source = runtimeFile(file);
    for (const token of banned)
      assert.equal(source.includes(token), false,
        file + " must render structure from QWeb templates instead of JS markup: " + token);
  }
  for (const token of ["web.SearchView", "web.ListView", "web.KanbanView", "web.GraphView",
    "web.MapView", "web.MenuNav", "web.MenuEntry", "t-foreach=\"facets()\"",
    "t-foreach=\"recordRows()\"", "t-foreach=\"cardButtons(row)\"", "t-foreach=\"bars()\"",
    "t-foreach=\"mapShapes()\"", "t-call=\"web.MenuEntry\""])
    assert.ok(templates.includes(token), "web_views.xml must define template structure: " + token);
  assert.equal(runtimeFile("action-container.js").includes("innerHTML"), false,
    "the action container mounts views and skeletons through DOM patching");
  assert.equal(runtimeFile("shell.js").includes("innerHTML"), false,
    "shell outlets and overlays patch addon markup through DOM patching");

  const search = new sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  search.setModel("todo.task");
  search.setSearchIR(sdk.ArchCompiler.compile('<search>'
    + '<filter name="first" string="First" domain="[(\'state\',\'=\',\'a\')]" separator="1"/>'
    + '<filter name="second" string="Second" domain="[(\'state\',\'=\',\'b\')]" separator="2"/>'
    + '<filter name="third" string="Third" domain="[(\'state\',\'=\',\'c\')]" separator="2"/>'
    + '</search>', null));
  search.toggleFilter("first");
  search.setText("report");
  const searchView = new runtime.SearchView({ search, renderActiveView: () => {} }, env);
  searchView.mount(h.byId("search-bar"));
  assert.equal(h.byId("search-bar").querySelectorAll(".o_searchview_facet").length, 2,
    "text and active filter facets render from the template");
  assert.equal(h.byId("search-bar").querySelector(".o_facet_remove").dataset.action, "clear-text");
  assert.equal(h.byId("search-bar").querySelectorAll('[data-action="filter"]').length, 4,
    "three filter chips plus the active filter facet remove render from the template");
  assert.equal(h.byId("search-bar").querySelector(".o_filters_menu")
    .querySelectorAll(".o_dropdown_divider").length, 2,
    "separator changes and the custom filter entry render dividers");
  assert.ok(h.byId("search-bar").querySelector('.o_filters_menu [data-action="add-custom-filter"]'));
  assert.ok(h.byId("search-bar").querySelector(".o_favorite_empty"),
    "empty favorites state renders from the template");

  const records = [{ id: 1, name: "Alpha" }, { id: 2, name: "Beta" }];
  const listSearch = new sdk.SearchManager(null, { uid: 1, storage: h.sandbox.localStorage });
  listSearch.setModel("todo.task");
  listSearch.setSearchIR(sdk.ArchCompiler.compile('<search><field name="name"/></search>', null));
  listSearch.setOrder("name");
  const list = new runtime.ListView({
    state: { records, total: 2 },
    search: listSearch, ir: { fields: [] }, fields: { name: { type: "char", string: "Name" } },
    names: new sdk.DisplayNames(null),
    dataset: { searchRead: () => Promise.resolve({ records, total: 2 }) }
  }, env);
  list.mount(h.byId("content"));
  const listRoot = h.byId("content");
  assert.equal(listRoot.querySelectorAll("tr.o_data_row").length, 2);
  assert.ok(listRoot.querySelector('tr[data-action="edit"][data-id="1"]'));
  assert.ok(listRoot.querySelector('input[data-action="select-row"][data-id="1"]'));
  assert.ok(listRoot.querySelector('th[data-action="sort"][data-sort="name"] .o_sort_arrow'));
  assert.equal(listRoot.querySelector(".o_sort_arrow").textContent, "\u25b2");

  const kanban = new runtime.KanbanView({
    model: "todo.task",
    state: { records: [{ id: 1, display_name: "Alpha", state: "todo", color: 2, priority: 3 }], total: 1 },
    search: { groupby: "state", aggregate: "__count", limit: 20, offset: 0 },
    names: new sdk.DisplayNames(null),
    fields: { display_name: { type: "char", string: "Task" },
      state: { type: "selection", string: "Status", selection: [["todo", "Todo"]] },
      color: { type: "integer", string: "Color" },
      priority: { type: "integer", string: "Priority" } },
    irByType: { kanban: sdk.ArchCompiler.compile('<kanban><field name="display_name"/>'
      + '<button name="do_it" string="Do it" type="object"/></kanban>', null) },
    dataset: { searchRead: () => Promise.resolve({ records: [], total: 0 }) },
    client: { callKw: () => Promise.resolve(true) }
  }, env);
  kanban.mount(h.byId("modal"));
  const card = h.byId("modal").querySelector(".o_kanban_card.o_kanban_color_2");
  assert.ok(card, "kanban card classes render from the template");
  assert.equal(card.querySelector(".o_kanban_priority").textContent, "\u2605\u2605\u2605");
  assert.equal(card.querySelector(".card-meta").textContent, "Task: Alpha");
  const cardButton = card.querySelector("button[data-object-button]");
  assert.ok(cardButton, "kanban card buttons render from descriptor data");
  assert.equal(cardButton.getAttribute("data-object-button"), "do_it");
  assert.equal(cardButton.getAttribute("data-ids"), "[1]");
  assert.equal(cardButton.textContent, "Do it");
});

test("runtime.HtmlEditor sanitizes HTML and decodes safe link protocols", () => {
  const h = createHarness({ deferApp: true });
  const { sanitizeHtml, safeHref } = h.sandbox.jodooRuntime;
  assert.equal(sanitizeHtml("Hi <b>there</b><script>alert(1)</script>"), "Hi <b>there</b>");
  assert.equal(sanitizeHtml('<a href="javascript:alert(1)">bad</a><img src=x onerror=alert(1)>'),
    "<a>bad</a>");
  assert.equal(sanitizeHtml('<a href="https://example.com">ok</a>'),
    '<a href="https://example.com" target="_blank" rel="noopener noreferrer">ok</a>');
  assert.equal(safeHref("javascript:alert(1)"), "");
  assert.equal(safeHref("mailto:a@b.com"), "mailto:a@b.com");
});

test("html fields mount the shared web.HtmlEditor component by default", () => {
  const h = createHarness({ deferApp: true });
  const { widgets, fieldClasses, HtmlEditorComponent } = h.sandbox.jodooRuntime;
  assert.equal(widgets.get({ type: "html" }), fieldClasses.FieldHtml);
  assert.equal(fieldClasses.FieldHtml.template, "web.FieldHtmlEditor",
    "default html field renders through the shared editor host");
  assert.equal(widgets.get({ type: "html", component: "html_editor" }),
    fieldClasses.FieldHtmlEditor);
  assert.equal(widgets.get({ type: "html", widget: "html_editor" }),
    fieldClasses.FieldHtmlEditor);
  assert.equal(HtmlEditorComponent.template, "web.HtmlEditor");
  const host = h.document.createElement("div");
  const field = new fieldClasses.FieldHtml({
    name: "notes", meta: { type: "html" }, value: "<b>Hello</b><script>alert(1)</script>",
    readonly: false, placeholder: "Write notes...", options: {}, label: "", record: null
  }, null);
  field.mountInto(host);
  const markup = host.innerHTML;
  assert.ok(markup.includes('data-action="html-editor-body"'));
  assert.ok(markup.includes('name="notes"'));
  assert.ok(markup.includes('contenteditable="true"'));
  assert.ok(markup.includes('data-placeholder="Write notes..."'));
  assert.ok(markup.includes("<b>Hello</b>"));
  assert.equal(markup.includes("<script"), false);
  assert.ok(field.editorComponent instanceof HtmlEditorComponent,
    "field mounts the reusable editor as a child component");
  for (const cmd of ["bold", "italic", "underline", "insertUnorderedList", "createLink"])
    assert.ok(markup.includes('data-format="' + cmd + '"'), "toolbar offers " + cmd);
  const editable = host.querySelector('[data-action="html-editor-body"]');
  editable.innerHTML = "<b>Hello</b><script>alert(1)</script>";
  assert.equal(widgets.read(editable, { type: "html" }), "<b>Hello</b>");
  widgets.write(editable, "<i>Updated</i><img src=x onerror=alert(1)>", { type: "html" });
  assert.equal(editable.innerHTML, "<i>Updated</i>");
  assert.equal(field.editorComponent.value(), "<i>Updated</i>");
});

test("web.HtmlEditor is a first-class component with formatting, slot and draft preservation", () => {
  const h = createHarness({ deferApp: true });
  const { HtmlEditorComponent } = h.sandbox.jodooRuntime;
  const host = h.document.createElement("div");
  const editor = new HtmlEditorComponent({
    value: "<b>Hello</b>", placeholder: "Write...",
    bodyAction: "custom-body", formatAction: "custom-format"
  }, null);
  editor.mountInto(host);
  const field = host.querySelector('[data-action="custom-body"]');
  assert.ok(field);
  assert.equal(field.innerHTML, "<b>Hello</b>");
  assert.ok(host.querySelector('[data-slot="editor-actions"]'));
  const bold = host.querySelector('[data-action="custom-format"][data-format="bold"]');
  assert.equal(bold.dispatch("mousedown").defaultPrevented, true,
    "toolbar preserves the contenteditable selection");
  field.innerHTML = "Draft <i>text</i>";
  editor.updateProps({ placeholder: "Updated..." });
  assert.equal(editor.value(), "Draft <i>text</i>", "draft survives re-render");
  assert.equal(field.getAttribute("data-placeholder"), "Updated...");
  editor.clear();
  assert.equal(editor.value(), "");
});

test("MenuTree preserves nested entries that reuse an action id and their xmlids", () => {
  const h = createHarness({ deferApp: true });
  const MenuTree = h.sandbox.jodooRuntime.MenuTree;
  const tree = new MenuTree({
    root: { children: [1] },
    1: { id: 1, name: "App", children: [2] },
    2: { id: 2, name: "Reports", children: [3, 4] },
    3: { id: 3, name: "First", xmlid: "demo.menu_first",
      action_model: "ir.actions.act_window", action_id: 10, children: [] },
    4: { id: 4, name: "Second", xmlid: "demo.menu_second",
      action_model: "ir.actions.act_window", action_id: 10, children: [] }
  });
  const items = tree.apps[0].subsections[0].items;
  assert.equal(items.length, 2, "shared action ids must not hide sibling menu entries");
  assert.equal(items[0].name, "First");
  assert.equal(items[1].name, "Second");
  assert.equal(items[1].xmlid, "demo.menu_second");
});

test("Reactive leaves brand-checked built-ins unwrapped so Set and Date methods keep working", () => {
  const h = createHarness({ deferApp: true });
  const { Reactive } = h.sandbox.jodooSDK;
  const expanded = new Set(["Draft", "Done"]);
  const month = new Date(2026, 0, 15);
  const state = Reactive.reactive({
    expandedGroups: expanded,
    calendarMonth: month,
    counts: new Map([["Draft", 3]])
  });
  assert.equal(state.expandedGroups, expanded, "Set must not be proxied");
  assert.equal(state.expandedGroups.has("Draft"), true);
  assert.equal(state.expandedGroups.has("Missing"), false);
  assert.equal(state.calendarMonth, month, "Date must not be proxied");
  assert.equal(state.calendarMonth.getFullYear(), 2026);
  assert.equal(state.calendarMonth.getMonth(), 0);
  assert.equal(state.counts.get("Draft"), 3, "Map must not be proxied");
  state.expandedGroups.add("Cancelled");
  assert.equal(expanded.has("Cancelled"), true);
});
