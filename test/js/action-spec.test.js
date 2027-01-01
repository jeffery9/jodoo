"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

function makeManager(overrides) {
  const sdk = loadSdk();
  const calls = [];
  const client = Object.assign({
    async action() { return { type: "ir.actions.act_window", name: "Loaded" }; },
    async runAction() { return { type: "ir.actions.act_window", name: "Server Result" }; }
  }, overrides || {});
  const manager = new sdk.ActionManager(client, { services: {}, name: "test-env" });
  manager.setDispatcher((act, index, ctx) => { calls.push({ act, index, ctx }); });
  return { sdk, manager, calls, client };
}

test("OWS WCR-ACTION-001 last request wins across concurrent doAction calls", async () => {
  const { manager, calls } = makeManager();
  let releaseSlow;
  let slowPending = false;
  manager.setUncommittedChangesCheck(() => {
    if (slowPending) return new Promise((resolve) => { releaseSlow = resolve; });
    return true;
  });
  slowPending = true;
  const first = manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task", name: "Slow" });
  await Promise.resolve();
  slowPending = false;
  const second = await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task", name: "Fast" });
  assert.equal(second.name, "Fast");
  releaseSlow(true);
  await first;
  assert.equal(calls.length, 1, "only the most recent doAction result may be adopted");
  assert.equal(calls[0].act.name, "Fast");
});

test("OWS WCR-ACTION-002 unknown action type throws and is never silently ignored", async () => {
  const { manager, calls } = makeManager();
  await assert.rejects(() => manager.doAction({ type: "ir.actions.unknown" }), /unknown action type/);
  await assert.rejects(() => manager.doAction({}), /unknown action type/);
  assert.equal(calls.length, 0);
});

test("OWS WCR-ACTION-003 all six built-in action types dispatch to their executors", async () => {
  const { sdk, manager, calls } = makeManager();
  assert.deepEqual(Array.from(sdk.BUILTIN_ACTION_TYPES), [
    "ir.actions.act_url", "ir.actions.act_window", "ir.actions.act_window_close",
    "ir.actions.client", "ir.actions.server", "ir.actions.report"
  ]);
  sdk.registry.category("actions").add("web.dashboard", { mount() {} });
  const executed = [];
  for (const type of ["act_url", "act_window", "client", "report"])
    manager.executors["ir.actions." + type] = ((orig) => (action, options, id) => {
      executed.push(type);
      return orig.call(manager, action, options, id);
    })(manager.executors["ir.actions." + type]);

  await manager.doAction({ type: "ir.actions.act_url", url: "/web", name: "URL" });
  await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task", name: "Window" });
  await manager.doAction({ type: "ir.actions.client", tag: "web.dashboard", name: "Client" });
  await manager.doAction({ type: "ir.actions.report", report_name: "sale.report", name: "Report" });
  assert.deepEqual(executed, ["act_url", "act_window", "client", "report"]);
  assert.equal(calls.length, 4);
  assert.equal(manager.stack.length, 4);

  await manager.doAction({ type: "ir.actions.server", id: 9, model_name: "todo.task" });
  assert.equal(calls.length, 5, "server action result dispatches to its resulting action");
  await manager.doAction({ type: "ir.actions.act_window_close" });
  assert.equal(manager.stack.length, 4, "act_window_close pops the action stack");
});

test("OWS WCR-ACTION-003 ir.actions.report generates a document and invokes the host report handler", async () => {
  const sdk = loadSdk();
  const requests = [];
  const client = {
    async request(path, payload, method) {
      requests.push({ path, payload, method });
      return {
        url: "/report/pdf/todo.report_task?ids=1,2",
        filename: "Task - Prepare release notes.pdf",
        mimetype: "application/pdf", size: 912
      };
    }
  };
  const manager = new sdk.ActionManager(client, {});
  const opened = [];
  const shown = [];
  manager.setDispatcher((act, index, ctx) => opened.push(ctx));
  manager.setReportHandler((result, action, options) => shown.push({ result, action, options }));
  await manager.doAction({
    type: "ir.actions.report", id: 7, name: "Task Report",
    report_name: "todo.report_task", report_type: "qweb-pdf"
  }, { active_ids: [1, 2], download: true });
  assert.equal(requests.length, 1);
  assert.equal(requests[0].path, "/web/action/report");
  assert.equal(requests[0].method, "POST");
  assert.equal(requests[0].payload.action_id, 7);
  assert.equal(requests[0].payload.format, "pdf");
  assert.equal(requests[0].payload.report_name, null);
  assert.deepEqual(requests[0].payload.active_ids, [1, 2]);
  assert.equal(shown.length, 1);
  assert.equal(shown[0].result.url, "/report/pdf/todo.report_task?ids=1,2");
  assert.equal(opened.length, 1);
  assert.equal(opened[0].kind, "report");
  assert.equal(opened[0].report.filename, "Task - Prepare release notes.pdf");

  const bare = manager.reportRequest({ type: "ir.actions.report", report_name: "todo.report_task" },
    { active_ids: [3] });
  assert.equal(bare.report_name, "todo.report_task");
  assert.equal(bare.format, null);
  assert.deepEqual(bare.active_ids, [3]);
});

test("OWS WCR-ACTION-004 uncommitted changes block act_window navigation unless forced or target=new", async () => {
  const { manager, calls } = makeManager();
  let allow = false;
  manager.setUncommittedChangesCheck(() => allow);
  const blocked = await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task", name: "Blocked" });
  assert.equal(blocked, null, "navigation must abort when changes are uncommitted");
  assert.equal(calls.length, 0);

  const allowed = await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task",
    name: "Forced" }, { forceLeave: true });
  assert.equal(allowed.name, "Forced");
  await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task",
    name: "Dialog" }, { newWindow: true });
  await manager.doAction({ type: "ir.actions.act_window", res_model: "todo.task",
    name: "Popup", target: "new" });
  assert.equal(calls.length, 3);
});

test("OWS WCR-ACTION-005 client actions resolve their tag through the actions registry", async () => {
  const { sdk, manager, calls } = makeManager();
  const component = { mount() {} };
  sdk.registry.category("actions").add("todo.board", component);
  await manager.doAction({ type: "ir.actions.client", tag: "todo.board", name: "Board" });
  assert.equal(calls[0].ctx.component, component);
  await assert.rejects(() => manager.doAction({ type: "ir.actions.client", tag: "missing.tag" }),
    /unknown client action tag/);
});

test("ir.actions.client normalizes context and params dicts through the actions registry", async () => {
  const { sdk, manager, calls } = makeManager();
  const component = { mount() {} };
  sdk.registry.category("actions").add("web.dashboard", component);
  await manager.doAction({ type: "ir.actions.client", tag: "web.dashboard",
    name: "Dashboard", context: '{"active_test": false, "lang": "en_US"}',
    params: '{"__proto__": 1, "panel": "sales"}' });
  assert.equal(calls[0].ctx.component, component);
  assert.equal(calls[0].ctx.params.panel, "sales");
  assert.equal(Object.prototype.hasOwnProperty.call(calls[0].ctx.params, "__proto__"), false);
  assert.equal(JSON.stringify(calls[0].act.context), '{"active_test":false,"lang":"en_US"}');
  assert.equal(JSON.stringify(calls[0].act.params), '{"panel":"sales"}');
});

test("§10.4 target=new forces client action mode and clearUncommittedChanges gates navigation", async () => {
  const { sdk, manager, calls } = makeManager();
  const component = { mount() {} };
  sdk.registry.category("actions").add("web.popup", component);
  await manager.doAction({ type: "ir.actions.client", tag: "web.popup",
    name: "Popup", target: "new", mode: "current" });
  assert.equal(calls[0].act.mode, "new", "target=new cannot be overridden by a client action");
  let allow = false;
  manager.setUncommittedChangesCheck(() => allow);
  const blocked = await manager.doAction({ type: "ir.actions.act_window",
    res_model: "todo.task", name: "Blocked", context: '{"active_id":7,"custom":"keep"}' });
  assert.equal(blocked, null, "clearUncommittedChanges blocks non-new navigation");
  allow = true;
  const next = await manager.doAction({ type: "ir.actions.act_window",
    res_model: "todo.task", name: "Allowed", context: '{"active_id":7,"custom":"keep"}' });
  assert.equal(next.name, "Allowed");
  assert.equal("active_id" in next.context, false, "forward_exclusion removes active_id");
  assert.equal(next.context.custom, "keep");
});

test("OWS WCR-ACTION-006 extension action types route through actionHandlersRegistry", async () => {
  const { sdk, manager } = makeManager();
  const seen = [];
  sdk.registry.category("action_handlers").add("custom.wizard", (ctx) => {
    seen.push(ctx.env.name);
    return { type: "ir.actions.act_url", url: "/wizard", name: "Wizard" };
  });
  const result = await manager.doAction({ type: "custom.wizard" });
  assert.equal(result.name, "Wizard");
  assert.deepEqual(seen, ["test-env"]);
});

test("OWS §13.2 action_context_keys forward exclusions and embedded key stripping", () => {
  const { sdk } = makeManager();
  const context = {
    uid: 1, lang: "en_US", active_id: 7, active_ids: [7],
    default_name: "Draft", search_default_todo: true, show_sidebar: false,
    todo_list_view_ref: "todo.list", group_by: "state", orderedBy: "name",
    current_embedded_action_id: 5, parent_action_id: 3,
    from_embedded_action: true, custom_flag: "keep"
  };
  const forwarded = sdk.forwardActionContext(context, {});
  assert.equal(forwarded.custom_flag, "keep");
  assert.equal(forwarded.uid, 1);
  for (const key of ["active_id", "active_ids", "default_name", "search_default_todo",
    "show_sidebar", "todo_list_view_ref", "group_by", "orderedBy",
    "current_embedded_action_id", "parent_action_id", "from_embedded_action"])
    assert.equal(key in forwarded, false, "context key must not be forwarded: " + key);

  const embedded = sdk.forwardActionContext(context, { isEmbeddedAction: true });
  assert.equal(embedded.current_embedded_action_id, 5);
  assert.equal(embedded.default_name, undefined);
});

test("OWS §13.2 action_run_result normalises falsy server results to act_window_close", async () => {
  const { manager, calls } = makeManager({ async runAction() { return false; } });
  await manager.doAction({ type: "ir.actions.server", id: 11 });
  assert.equal(calls.length, 0);
  assert.equal(manager.stack.length, 0);
});

test("OWS §13.2 action_load_result short-circuits registry tags and forwards string contexts", async () => {
  const { sdk, manager, calls, client } = makeManager();
  let rpcCalls = 0;
  client.action = async () => { rpcCalls++; return { type: "ir.actions.act_window", name: "RPC" }; };
  sdk.registry.category("actions").add("todo.board", { mount() {} });
  const local = await manager.loadAction("todo.board");
  assert.equal(local.target, "current");
  assert.equal(local.tag, "todo.board");
  assert.equal(local.type, "ir.actions.client");
  assert.equal(rpcCalls, 0);
  await manager.doAction({ type: "ir.actions.act_window", name: "Window",
    res_model: "todo.task", context: '{"uid":1,"default_name":"Draft","active_id":7}' });
  assert.equal(rpcCalls, 0, "doAction must dispatch the supplied descriptor directly");
  assert.equal(calls[0].act.context.uid, 1);
  assert.equal("default_name" in calls[0].act.context, false);
  assert.equal("active_id" in calls[0].act.context, false);
});

test("JWC-ACTION-004 makeContext, preprocessAction and disk-cached loadAction honour Odoo 20 semantics", async () => {
  const { sdk, manager, client } = makeManager();
  assert.ok(typeof sdk.makeContext === "function");
  assert.ok(typeof sdk.Markup === "function");
  const merged = sdk.makeContext({ lang: "en_US", active_id: 1 },
    { active_id: null, default_name: "A" }, { __proto__: { polluted: true }, tz: "UTC" });
  assert.deepEqual(JSON.parse(JSON.stringify(merged)), { lang: "en_US", tz: "UTC", default_name: "A" });
  const preprocessed = manager.preprocessAction({
    type: "ir.actions.act_window", name: "Tasks", res_model: "todo.task",
    help: "<p>Task help</p>", domain: "[('uid', '=', uid)]",
    view_mode: "list,form", view_id: [12, "form"],
    context: '{"no_breadcrumbs": true, "search_default_open": 1}'
  }, { context: { lang: "fr_FR" }, userContext: { uid: 7, tz: "UTC" } });
  assert.equal(preprocessed.target, "current");
  assert.deepEqual(JSON.parse(JSON.stringify(preprocessed.domain)), [["uid", "=", 7]]);
  assert.equal(preprocessed.help.__html, "<p>Task help</p>");
  assert.equal(preprocessed._noBreadcrumbs, true);
  assert.equal("no_breadcrumbs" in preprocessed.context, false);
  assert.equal(preprocessed.context.lang, "fr_FR");
  assert.equal(preprocessed.context.uid, 7);
  assert.ok(preprocessed.controllers && typeof preprocessed.controllers === "object"
    && !Array.isArray(preprocessed.controllers));
  assert.deepEqual(JSON.parse(JSON.stringify(preprocessed.views)),
    [[12, "form"], [false, "list"], [false, "search"]]);
  const emptyHelp = manager.preprocessAction({ type: "ir.actions.client", tag: "todo.board", help: "" });
  assert.equal("help" in emptyHelp, false);
  assert.deepEqual(JSON.parse(JSON.stringify(manager.preprocessAction({
    type: "ir.actions.act_window", view_mode: "form,search",
    search_view_id: 9, views: [[3, "form"], [9, "search"]]
  }).views)), [[3, "form"]]);

  let settings;
  client.action = async (params, opt) => {
    settings = opt;
    return { type: "ir.actions.act_window", name: "RPC", help: "<p>Loaded</p>" };
  };
  await manager.loadAction({ action_id: 42, context: { lang: "fr_FR" } });
  assert.deepEqual(settings, { cache: { type: "disk" } });
});

test("JWC-ACTION-005 runServerAction honours loadState confirmation, skip flag and keepLast", async () => {
  const storage = new Map();
  const { sdk, manager, client } = makeManager();
  let confirmed = 0;
  let ran = 0;
  client.runAction = async () => { ran++; return { type: "ir.actions.act_window", name: "Result" }; };
  const opts = {
    loadState: true, uid: 5,
    storage: { getItem: (k) => storage.get(k) || null, setItem: (k, v) => storage.set(k, v) },
    confirm: () => { confirmed++; return true; }
  };
  await manager.runServerAction({ type: "ir.actions.server", id: 9 }, opts);
  assert.equal(confirmed, 1, "loadState must request confirmation");
  await manager.runServerAction({ type: "ir.actions.server", id: 9 }, opts);
  assert.equal(confirmed, 2, "skip flag must not be stored until the user opts out");
  const skipOpts = Object.assign({}, opts, { confirm: () => { confirmed++; return "skip"; } });
  await manager.runServerAction({ type: "ir.actions.server", id: 9 }, skipOpts);
  assert.equal(storage.get("web.server_actions_without_confirmation_5"), "1");
  await manager.runServerAction({ type: "ir.actions.server", id: 9 }, skipOpts);
  assert.equal(confirmed, 3, "skip flag must suppress subsequent confirmations");
  assert.equal(ran, 4);
  let release;
  client.runAction = () => new Promise((resolve) => { release = resolve; });
  const slow = manager.runServerAction({ type: "ir.actions.server", id: 10 }, skipOpts);
  assert.ok(sdk.UPDATE_METHODS);
  manager.lastRequestId += 1;
  release({ type: "ir.actions.act_window", name: "Stale" });
  assert.equal(await slow, undefined, "stale run result must be ignored");
});

test("JWC-ACTION-006 loadBreadcrumbs batches, caches, warns on error and drops failed controllers", async () => {
  const { manager, client } = makeManager();
  const requests = [];
  const warnings = [];
  const originalWarn = console.warn;
  console.warn = (msg) => warnings.push(msg);
  client.request = async (path, payload) => {
    requests.push({ path, payload });
    return { result: [
      { display_name: "Tasks" },
      { error: "MissingActionError" }
    ] };
  };
  const controllers = [
    { action: "todo.action", model: "todo.task", resId: 7 },
    { action: "missing.action", model: "todo.task", resId: 8 }
  ];
  try {
    const merged = await manager.loadBreadcrumbs(controllers);
    assert.equal(merged.length, 1);
    assert.equal(merged[0].display_name, "Tasks");
    assert.equal(requests.length, 1);
    assert.equal(requests[0].path, "/web/action/load_breadcrumbs");
    assert.equal(requests[0].payload.actions.length, 2);
    assert.equal(warnings.length, 1);
    assert.ok(warnings[0].includes("MissingActionError"));
    await manager.loadBreadcrumbs(controllers);
    assert.equal(requests.length, 1, "breadcrumb results must be cached by picked key");
  } finally {
    console.warn = originalWarn;
  }
});

test("§10.4.5 view_state_mechanism_contract registry, lifecycle, dirty guards, profiles and invalidation", async () => {
  const sdk = loadSdk();
  assert.deepEqual(Array.from(sdk.STATE_CALLBACKS), [
    "__beforeLeave__", "__getGlobalState__", "__getLocalState__",
    "__getContext__", "__getOrderBy__"
  ]);
  assert.deepEqual(Array.from(sdk.SESSION_STATE_KEYS),
    ["current_action", "current_lang", "current_state"]);
  const mem = () => {
    const map = new Map();
    return {
      getItem: (k) => map.has(k) ? map.get(k) : null,
      setItem: (k, v) => map.set(k, String(v)),
      removeItem: (k) => map.delete(k)
    };
  };
  const storage = mem();
  const prefs = mem();
  const bus = new sdk.EventBus();
  const collected = [];
  bus.on("CLEAR-UNCOMMITTED-CHANGES:COLLECTED", (e) => collected.push(e.callbacks.length));
  const session = { action: "todo.action", lang: "en_US", router: { action: "todo.action" } };
  const vsm = new sdk.ViewStateManager({ bus, session, storage: storage,
    prefsStorage: prefs, location: { hash: "" }, history: { replaceState() {} },
    userContext: () => ({ uid: 1, lang: "en_US", tz: "UTC" }) });

  const offFirst = vsm.register("__getLocalState__", () => ({ modelState: "list" }));
  vsm.register("__getLocalState__", () => ({ resId: 7 }));
  vsm.register("__getGlobalState__", () => ({ searchPanel: "{}" }));
  vsm.register("__getContext__", () => ({ search_default_open: true, team_id: 3 }));
  vsm.register("__getOrderBy__", () => ({ orderBy: "name asc" }));
  vsm.register("__beforeLeave__", () => true);
  vsm.register("__getLocalState__", () => ({ dialogOnly: true }), { dialog: true });
  assert.deepEqual(vsm.getLocalState(), { modelState: "list", resId: 7 });
  assert.deepEqual(vsm.getLocalState({ dialog: true }), { dialogOnly: true });
  assert.deepEqual(vsm.getGlobalState(), { searchPanel: "{}" });
  assert.deepEqual(vsm.deriveContext({ uid: 1, lang: "en_US", search_default_open: true,
    search_panel_default_hide: true, active_test: false, color: 2 }),
    { color: 2, team_id: 3 });
  assert.deepEqual(vsm.getOrderBy(), { orderBy: "name asc" });
  offFirst();
  assert.deepEqual(vsm.getLocalState(), { resId: 7 });
  vsm.register("__beforeLeave__", () => true);
  bus.emit("CLEAR-UNCOMMITTED-CHANGES", {});
  assert.deepEqual(Array.from(collected), [2]);

  vsm.onMounted();
  assert.equal(storage.getItem("current_action"), "todo.action");
  assert.equal(storage.getItem("current_lang"), "en_US");
  assert.equal(vsm.pushState("action=1"), true);
  assert.deepEqual(JSON.parse(storage.getItem("current_state")), {
    local: { resId: 7 }, global: { searchPanel: "{}" }
  });
  assert.equal(vsm.shouldSkipPush({ action: "other.action" }), true);
  assert.equal(vsm.shouldSkipPush({ active_id: 3 }), true);
  session.router = { action: "other.action" };
  assert.equal(vsm.pushState("action=2"), false);
  session.router = { action: "todo.action" };
  assert.equal(vsm.pushState("action=2", { updateUrl: false }), true);
  const action = { id: 1 };
  vsm.exportState(action);
  assert.deepEqual(action.globalState, { searchPanel: "{}" });
  vsm.importState({ resId: 9 }, { searchPanel: "{}" });
  assert.deepEqual(vsm.exportedState, { resId: 9 });

  const root = { isDirty: true, saves: [], async save(opts) { this.saves.push(opts); } };
  assert.equal(await vsm.beforeLeave(action, { root: root }), true);
  assert.deepEqual(root.saves.map((s) => s.reload), [false]);
  assert.equal(await vsm.beforeLeave(action, { root: root, forceLeave: true }), true);
  assert.equal(root.saves.length, 1);
  const failing = { isDirty: true, async save() { throw new Error("save failed"); } };
  assert.equal(await vsm.beforeLeave(action, { root: failing }), false);
  assert.equal(await vsm.beforeVisibilityChange(true, { root: root }), true);
  assert.equal(await vsm.beforeVisibilityChange(true, { root: root, hasDialog: true }), false);
  assert.equal(await vsm.beforeVisibilityChange(true, { root: failing }), false);
  assert.equal(vsm.autoSaveDisabled, true);
  assert.equal(vsm.beforeUnload({ root: { isDirty: true, urgentSave: () => false } }),
    "Unsaved changes");
  assert.equal(vsm.beforeUnload({ root: { isDirty: false } }), null);

  const search = {
    domain: [["id", "=", 3]], context: { team_id: 3 }, order: "name asc",
    exportQuery: () => ({ text: "alpha" }), exportItems: () => 2,
    restore(state) { this.restored = state; }, serialize() { return { text: "beta" }; }
  };
  const modelState = vsm.exportSearchModelState(search);
  assert.deepEqual(modelState, { query: { text: "alpha" }, searchItems: 2,
    context: undefined, orderBy: undefined });
  assert.equal(vsm.importSearchModelState(search, { query: { text: "alpha" } }), true);
  assert.deepEqual(search.restored, { text: "alpha" });
  assert.deepEqual(vsm.getCurrentSearch(search).domain, [["id", "=", 3]]);
  const panel = {};
  assert.equal(vsm.importSearchPanelState(panel,
    vsm.exportSearchPanelState({ expanded: true, scrollTop: 12, sidebarExpanded: false, width: 240 })), true);
  assert.equal(panel.scrollTop, 12);
  assert.equal(panel.sidebarExpanded, false);
  assert.equal(panel.width, 240);
  assert.deepEqual(vsm.exportViewProfile("form", { modelState: "form", activeNotebookPages: ["a"] },
    { resId: 7 }), { modelState: "form", resId: 7, activeNotebookPages: ["a"] });
  assert.deepEqual(vsm.exportViewProfile("form", { activeNotebookPages: ["a"] }, {}), {});
  assert.ok(vsm.exportViewProfile("list", { rendererScrollPositions: { left: 1, top: 2 } })
    .rendererScrollPositions.top === 2);
  assert.ok(vsm.exportViewProfile("kanban", { activeBars: ["b"] }).activeBars.length === 1);
  assert.equal(vsm.getPreference("calendar_scale"), "week");
  assert.equal(vsm.setPreference("calendar_scale", "day"), true);
  assert.equal(vsm.getPreference("calendar_scale"), "day");
  const scrollTarget = { scrollLeft: 0, scrollTop: 0 };
  assert.equal(vsm.restoreScroll(scrollTarget, null, true, { left: 10, top: 20 }), true);
  assert.equal(scrollTarget.scrollTop, 20);
  const newCtx = mem();
  const restore = vsm.withNewWindowStorage(storage, newCtx, ["current_action", "current_state"]);
  assert.equal(newCtx.getItem("current_action"), "todo.action");
  assert.ok(newCtx.getItem("current_state"));
  restore();
  let caches = 0;
  sdk.rpcBus.on("CLEAR-CACHES", () => caches++);
  vsm.invalidate();
  assert.equal(caches, 1);
  assert.equal(vsm.exportedState, null);
  storage.setItem("current_lang", "fr_FR");
  assert.equal(vsm.loadState({ lang: "en_US" }), null);
  assert.equal(storage.getItem("current_action"), null);
  assert.equal(storage.getItem("current_state"), null);
});

test("JWC-ACTION-009 target drives dialog, fullscreen, main and newWindow presentation", async () => {
  const { sdk, manager, calls } = makeManager();
  const opened = [];
  manager.bus.on("ACTION_MANAGER:UPDATE", (p) => opened.push(p));
  let uiUpdated = 0;
  manager.bus.on("ACTION_MANAGER:UI-UPDATED", () => uiUpdated++);

  const dialog = sdk.prepareTarget({ type: "ir.actions.act_window", target: "new",
    context: { dialog_size: "large", header: "Create", footer: true } }, {});
  assert.equal(dialog.display.mode, "inDialog");
  assert.equal(dialog.dialogSize, "lg");
  assert.equal(dialog.noBreadcrumbs, true);
  assert.equal(dialog.pushRouter, false);
  assert.equal(dialog.readonly, false);
  assert.equal(dialog.header, "Create");
  assert.equal(dialog.footer, true);

  assert.equal(sdk.prepareTarget({ target: "fullscreen" }, {}).fullscreen, true);
  assert.equal(sdk.prepareTarget({ target: "main" }, {}).clearBreadcrumbs, true);
  assert.equal(sdk.prepareTarget({ target: "current" }, {}).pushRouter, true);

  const storage = new Map();
  let winParams = null;
  manager.setEnv({ newWindow: (url, params) => { winParams = { url, params }; },
    storage: { getItem: (k) => storage.get(k) || null, setItem: (k, v) => storage.set(k, v) } });
  const win = sdk.prepareTarget({ target: "newWindow", name: "Popup" }, { env: manager.env });
  assert.equal(win.newWindow, true);
  assert.equal(win.pushRouter, false);
  let ready = 0;
  await manager.doAction({ type: "ir.actions.act_window", name: "Main", target: "main" },
    { onActionReady: () => ready++ });
  assert.equal(ready, 1);
  assert.ok(opened.length >= 1 && uiUpdated >= 1);
  assert.equal(calls.length, 1);
});

test("JWC-ACTION-009 initial view precedence honours deep link, res_id, mobile_view_mode and modes", () => {
  const { sdk } = makeManager();
  const action = { view_mode: "list,kanban,form", views: [[false, "list"], [false, "kanban"], [false, "form"]] };
  assert.equal(sdk.selectInitialView(action, { hash: { view: "kanban" } }), "kanban");
  assert.equal(sdk.selectInitialView(action, { resId: 12 }), "form");
  assert.equal(sdk.selectInitialView(action, { viewport: 500, availableViews: ["kanban", "list"] }), "kanban");
  assert.equal(sdk.selectInitialView(action, { viewport: 500, availableViews: ["list"] }), "list");
  assert.equal(sdk.selectInitialView(action, { viewport: 1280 }), "list");
  assert.equal(sdk.selectInitialView({ view_mode: "kanban,form", mobile_view_mode: "form" },
    { viewport: 500, availableViews: ["form", "kanban"] }), "form");
});

test("JWC-ACTION-009 stack transitions, MissingActionError fallback, error recovery and effects", async () => {
  const { sdk, manager, calls } = makeManager();
  const events = [];
  sdk.rpcBus.on("WEBCLIENT:LOAD_DEFAULT_APP", () => events.push("default-app"));
  manager.bus.on("action:error", () => events.push("error"));
  await manager.doAction({ type: "ir.actions.act_window", name: "A" });
  await manager.doAction({ type: "ir.actions.act_window", name: "B" });
  await manager.doAction({ type: "ir.actions.act_window", name: "C" }, { clearBreadcrumbs: true });
  assert.deepEqual(manager.breadcrumbs, ["C"]);
  await manager.doAction({ type: "ir.actions.act_window", name: "D" }, { replaceCurrentAction: true });
  assert.deepEqual(manager.breadcrumbs, ["D"]);
  await manager.doAction({ type: "ir.actions.act_window", name: "E" });
  await manager.doAction({ type: "ir.actions.act_window", name: "F" }, { replacePreviousAction: true });
  assert.deepEqual(manager.breadcrumbs, ["F", "E"]);
  await manager.doAction({ type: "ir.actions.act_window", name: "G" }, { stackIndex: 0 });
  assert.equal(manager.stack[0].name, "G");
  assert.ok(manager.stack.length > 0);

  const before = manager.stack.slice();
  const missing = new sdk.MissingActionError("unknown action type: ir.actions.missing");
  assert.ok(missing instanceof Error);
  await assert.rejects(() => manager.doAction({ type: "ir.actions.missing" }), sdk.MissingActionError);
  await manager.recoverAction(missing, {});
  assert.ok(events.includes("default-app") || manager.stack.length < before.length);

  manager.registerActionHandler("custom.fail", () => { throw new Error("boom"); });
  await assert.rejects(() => manager.doAction({ type: "custom.fail" }), /boom/);
  await manager.recoverAction(new Error("boom"), {});
  assert.ok(events.includes("error"));
  await manager.runEffect({ effect: { type: "ir.actions.act_window", name: "Effect" } }, {});
  assert.ok(manager.stack.some((a) => a.name === "Effect"));
});

test("JWC-ACTION-009 report types, embedded action selection and _getViewInfo flags", () => {
  const { sdk, manager } = makeManager();
  assert.equal(manager.reportRequest({ report_type: "qweb-html", id: 1 }).format, "html");
  assert.equal(manager.reportRequest({ report_type: "qweb-pdf", id: 1 }).format, "pdf");
  assert.equal(manager.reportRequest({ report_type: "qweb-pdf-weasyprint", id: 1 }).format, "pdf");
  assert.equal(manager.reportRequest({ report_type: "qweb-pdf-weasyprint", id: 1 }).engine, "weasyprint");
  assert.equal(manager.reportRequest({ report_type: "qweb-text", id: 1 }).format, "text");
  assert.deepEqual(sdk.selectEmbeddedAction(
    { embedded_action_ids: [11, 12] },
    { settings: { embedded_actions_config_ids: [12] } }), 12);
  assert.deepEqual(sdk.selectEmbeddedAction({ embedded_action_ids: [11] }, {}), 11);
  assert.deepEqual(JSON.parse(JSON.stringify(sdk.getViewInfoFlags({ help: "<p>Help</p>", name: "List",
    target: "new", context: { search_disable_custom_filters: true, sample: true } },
    { limit: 80, count: 3 }))), {
      noContentHelp: "<p>Help</p>", useSampleModel: true, limit: 80, count: 3,
      disableFavorites: true, hideViewSwitcher: true
    });
});
