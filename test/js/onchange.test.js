"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

function fakeClient(handler) {
  const calls = [];
  return {
    uid: 1,
    calls: calls,
    async callKw(model, method, args, kwargs) {
      calls.push({ model, method, args, kwargs });
      return handler ? handler(args, calls.length) : { value: {} };
    }
  };
}

test("JWC-ORM-003 onchange calls the canonical four-argument model method with field context", async () => {
  const sdk = loadSdk();
  const client = fakeClient((args) => ({
    value: { subtotal: args[1].qty * args[1].price }, warning: { title: "Note", message: "Updated" }
  }));
  const bus = new sdk.EventBus();
  const warnings = [];
  const notifications = [];
  bus.on("onchange:warning", (w) => warnings.push(w));
  const manager = new sdk.OnchangeManager(client, {
    bus,
    context: () => ({ uid: 1, lang: "en_US" }),
    notify: (message, options) => notifications.push({ message, options })
  });
  const record = new sdk.RecordProxy("sale.order.line", { qty: 2, price: 3 }, client);
  const onchangeHooks = [];
  record.registerOnchange(["subtotal"], () => onchangeHooks.push("subtotal"));
  const spec = { qty: { context: "{ 'default_lang': 'fr_FR' }" }, price: "qty,price" };
  const result = await manager.run(record, "qty", spec);
  assert.equal(client.calls.length, 1);
  assert.equal(client.calls[0].model, "sale.order.line");
  assert.equal(client.calls[0].method, "onchange");
  assert.deepEqual(client.calls[0].args[0], []);
  assert.deepEqual(client.calls[0].args[1], { qty: 2, price: 3 });
  assert.deepEqual(client.calls[0].args[2], ["qty"]);
  assert.equal(client.calls[0].args[3], spec);
  assert.equal(client.calls[0].kwargs.context.lang, "en_US");
  assert.equal(client.calls[0].kwargs.context.default_lang, "fr_FR");
  assert.equal(record.get("subtotal"), 6);
  assert.equal(onchangeHooks.length, 0, "server-applied values must not re-trigger onchange");
  assert.equal(warnings.length, 1);
  assert.equal(notifications.length, 1);
  assert.equal(notifications[0].message, "Updated");
  assert.equal(notifications[0].options.title, "Note");
  assert.equal(result.warning.title, "Note");
});

test("JWC-ORM-003 warning dialogs are dispatched without concatenating warnings", async () => {
  const sdk = loadSdk();
  const client = fakeClient(() => ({
    value: {},
    warning: { title: "Confirm", message: "Check this", type: "dialog" }
  }));
  const dialogs = [];
  const notifications = [];
  const manager = new sdk.OnchangeManager(client, {
    notify: (message, options) => notifications.push({ message, options }),
    openWarningDialog: (payload) => dialogs.push(payload)
  });
  await manager.run(new sdk.RecordProxy("sale.order", { name: "SO" }, client), "name", {});
  assert.equal(dialogs.length, 1);
  assert.equal(dialogs[0].title, "Confirm");
  assert.equal(dialogs[0].message, "Check this");
  assert.equal(notifications.length, 0);
  assert.equal(sdk.OnchangeManager.mergeWarnings, undefined);
  assert.equal(manager.triggerBatch, undefined);
});

test("JWC-ORM-003 requeues on ConnectionLostError and undoes applied values on other errors", async () => {
  const sdk = loadSdk();
  let fail = true;
  const client = fakeClient(() => {
    if (fail) { const e = new Error("offline"); e.name = "ConnectionLostError"; throw e; }
    const e = new Error("invalid field"); e.name = "RPC_ERROR"; throw e;
  });
  const manager = new sdk.OnchangeManager(client, {});
  const record = new sdk.RecordProxy("t.item", { qty: 1, total: 0 }, client);
  assert.equal(await manager.run(record, "qty", {}), null);
  assert.equal(manager.pending.has("qty"), true);
  assert.equal(client.calls[0].args[0].length, 0, "new record passes an empty id list");

  fail = false;
  const existing = new sdk.RecordProxy("t.item", { id: 7, qty: 1, total: 0 }, client);
  await assert.rejects(() => manager.run(existing, "qty", {}), /invalid field/);
  assert.deepEqual(client.calls[1].args[0], [7], "existing record passes [resId]");
});

test("OnchangeManager discards stale responses and bounds recursion", async () => {
  const sdk = loadSdk();
  let resolveFirst;
  const client = fakeClient((args) => {
    const field = Array.isArray(args[2]) ? args[2][0] : "";
    return field === "qty"
      ? new Promise((resolve) => { resolveFirst = () => resolve({ value: { total: 999 } }); })
      : Promise.resolve({ value: { total: 10 } });
  });
  const manager = new sdk.OnchangeManager(client, { maxDepth: 2 });
  const record = new sdk.RecordProxy("t.item", { qty: 1, total: 0 }, client);
  const first = manager.run(record, "qty", {});
  const second = manager.run(record, "unit", {});
  resolveFirst();
  await Promise.all([first, second]);
  assert.equal(record.get("total"), 10, "stale response must not overwrite newer value");
  assert.equal(manager.active, 0, "active run counter must be restored");
  const changed = manager.apply(record, { value: { total: 20, extra: 1 } }, 3);
  assert.equal(changed.length, 0, "recursion depth limit must block further changes");
});
