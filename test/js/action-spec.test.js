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

test("OWCS WCR-ACTION-001 last request wins across concurrent doAction calls", async () => {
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

test("OWCS WCR-ACTION-002 unknown action type throws and is never silently ignored", async () => {
  const { manager, calls } = makeManager();
  await assert.rejects(() => manager.doAction({ type: "ir.actions.unknown" }), /unknown action type/);
  await assert.rejects(() => manager.doAction({}), /unknown action type/);
  assert.equal(calls.length, 0);
});

test("OWCS WCR-ACTION-003 all six built-in action types dispatch to their executors", async () => {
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

test("OWCS WCR-ACTION-003 ir.actions.report generates a document and invokes the host report handler", async () => {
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

test("OWCS WCR-ACTION-004 uncommitted changes block act_window navigation unless forced or target=new", async () => {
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

test("OWCS WCR-ACTION-005 client actions resolve their tag through the actions registry", async () => {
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

test("OWCS WCR-ACTION-006 extension action types route through actionHandlersRegistry", async () => {
  const { sdk, manager } = makeManager();
  const seen = [];
  sdk.registry.category("actionHandlers").add("custom.wizard", (ctx) => {
    seen.push(ctx.env.name);
    return { type: "ir.actions.act_url", url: "/wizard", name: "Wizard" };
  });
  const result = await manager.doAction({ type: "custom.wizard" });
  assert.equal(result.name, "Wizard");
  assert.deepEqual(seen, ["test-env"]);
});

test("OWCS §13.2 action_context_keys forward exclusions and embedded key stripping", () => {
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

test("OWCS §13.2 action_run_result normalises falsy server results to act_window_close", async () => {
  const { manager, calls } = makeManager({ async runAction() { return false; } });
  await manager.doAction({ type: "ir.actions.server", id: 11 });
  assert.equal(calls.length, 0);
  assert.equal(manager.stack.length, 0);
});

test("OWCS §13.2 action_load_result short-circuits registry tags and forwards string contexts", async () => {
  const { sdk, manager, calls, client } = makeManager();
  let rpcCalls = 0;
  client.action = async () => { rpcCalls++; return { type: "ir.actions.act_window", name: "RPC" }; };
  sdk.registry.category("actions").add("todo.board", { mount() {} });
  const local = await manager.loadAction("todo.board");
  assert.deepEqual(local, { target: "current", tag: "todo.board", type: "ir.actions.client" });
  assert.equal(rpcCalls, 0);
  await manager.doAction({ type: "ir.actions.act_window", name: "Window",
    res_model: "todo.task", context: '{"uid":1,"default_name":"Draft","active_id":7}' });
  assert.equal(rpcCalls, 0, "doAction must dispatch the supplied descriptor directly");
  assert.equal(calls[0].act.context.uid, 1);
  assert.equal("default_name" in calls[0].act.context, false);
  assert.equal("active_id" in calls[0].act.context, false);
});
