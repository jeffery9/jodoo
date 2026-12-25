"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

test("Domain and Modifier evaluate Odoo-style expressions and attrs", () => {
  const sdk = loadSdk();
  const domain = sdk.Domain.parseString("[('state','=','done'), ('priority','!=','low')]");
  assert.deepEqual(domain, [["state", "=", "done"], ["priority", "!=", "low"]]);
  assert.equal(sdk.Domain.evaluate(domain, { state: "done", priority: "high" }), true);
  assert.equal(sdk.Domain.evaluate(domain, { state: "open", priority: "high" }), false);

  const modifiers = sdk.Modifier.compile({
    invisible: "state == 'done'",
    attrs: "{'required': [('priority','=','high')]}"
  });
  assert.equal(sdk.Modifier.evaluate(modifiers, { state: "done", priority: "high" }).invisible, true);
  assert.equal(sdk.Modifier.evaluate(modifiers, { state: "open", priority: "high" }).required, true);
  assert.equal(sdk.Modifier.evaluate(modifiers, { state: "open", priority: "low" }).required, false);
});

test("RPCClient builds GET query strings, POST JSON bodies and typed errors", async () => {
  const sdk = loadSdk();
  const calls = [];
  global.fetch = async (url, options) => {
    calls.push({ url, options });
    if (url.includes("/denied")) return { ok: false, status: 403, json: async () => ({ error: "access denied" }) };
    return { ok: true, status: 200, json: async () => ({ result: { ok: true } }) };
  };
  const client = new sdk.RPCClient({ uid: 3 });
  await client.searchRead("todo.task", [["state", "=", "done"]], ["name"], "name", 10, 0);
  assert.equal(calls[0].options.method, "GET");
  assert.ok(calls[0].url.includes("domain="));
  assert.ok(calls[0].url.includes("uid=3"));
  await client.callKw("todo.task", "write", [[1], { active: false }], {});
  assert.equal(calls[1].options.method, "POST");
  assert.equal(JSON.parse(calls[1].options.body).uid, 3);
  await assert.rejects(() => client.request("/denied"), (e) => e instanceof sdk.JodooAccessError);
  global.fetch = async () => { throw new TypeError("Failed to fetch"); };
  await assert.rejects(() => client.request("/web/session"), (e) =>
    e instanceof sdk.ConnectionLostError
    && e.name === "ConnectionLostError"
    && !/failed to fetch/i.test(e.message)
    && e.url === "/web/session");
});

test("ActionManager dispatches actions, runs server actions and handles close", async () => {
  const sdk = loadSdk();
  const opened = [];
  let serverParams = null;
  const client = {
    async action(params) { return { type: "ir.actions.act_window", name: "Tasks", res_model: "todo.task" }; },
    async runAction(params) { serverParams = params; return { type: "ir.actions.act_window", name: "Result" }; }
  };
  const manager = new sdk.ActionManager(client);
  manager.setDispatcher((act) => { if (act) opened.push(act.name); });
  await manager.doAction(await manager.loadAction({ xmlid: "todo.action_tasks" }));
  await manager.doAction({ type: "ir.actions.server", id: 9, model_name: "todo.task" });
  assert.deepEqual(opened, ["Tasks", "Result"]);
  assert.equal(serverParams.action_id, 9);
  assert.equal(serverParams.active_model, "todo.task");
  await manager.doAction({ type: "ir.actions.act_window_close" });
  assert.equal(manager.stack.length, 1);
});

test("ModuleLoader resolves dependencies, patches with _super and reverts LIFO", () => {
  const sdk = loadSdk();
  const target = { render(x) { return "base:" + x; } };
  const revert1 = sdk.patch(target, { render(x) { return "first(" + this._super(x) + ")"; } });
  const revert2 = sdk.patch(target, { render(x) { return "second(" + this._super(x) + ")"; } });
  assert.equal(target.render("a"), "second(first(base:a))");
  revert2();
  assert.equal(target.render("a"), "first(base:a)");
  revert1();
  assert.equal(target.render("a"), "base:a");
  assert.equal(sdk.unpatch(target, "render"), false);
});

test("SessionManager loads identity and persists uid changes", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 1,
    async session() { return { uid: 1, generation: 7, user: { name: "Admin" } }; },
    async setUid(uid) { calls.push(uid); return { uid: uid }; }
  };
  const session = new sdk.SessionManager(client);
  await session.load();
  assert.equal(session.generation, 7);
  assert.equal(session.context().uid, 1);
  await session.setUid(5);
  assert.equal(session.uid, 5);
  assert.equal(client.uid, 5);
  assert.deepEqual(calls, [5]);
});
