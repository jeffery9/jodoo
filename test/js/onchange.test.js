"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

function fakeClient(handler) {
  const calls = [];
  return {
    uid: 1,
    calls: calls,
    async request(path, params, method) {
      calls.push({ path, params, method });
      return handler ? handler(params, calls.length) : { result: { value: {} } };
    }
  };
}

test("OnchangeManager requests the dataset endpoint with form values and field specs", async () => {
  const sdk = loadSdk();
  const client = fakeClient((p) => ({ result: {
    value: { subtotal: p.values.qty * p.values.price }, warning: { title: "Note" }
  } }));
  const bus = new sdk.EventBus();
  const warnings = [];
  bus.on("onchange:warning", (w) => warnings.push(w));
  const manager = new sdk.OnchangeManager(client, { bus });
  const record = new sdk.RecordProxy("sale.order.line", { qty: 2, price: 3 }, client);
  const onchangeHooks = [];
  record.registerOnchange(["subtotal"], () => onchangeHooks.push("subtotal"));
  const result = await manager.run(record, "qty", { qty: "qty,price", price: "qty,price" });
  assert.equal(client.calls.length, 1);
  assert.equal(client.calls[0].path, "/web/dataset/onchange");
  assert.equal(client.calls[0].method, "POST");
  assert.equal(client.calls[0].params.field_name, "qty");
  assert.equal(client.calls[0].params.field_onchange.qty, "qty,price");
  assert.equal(record.get("subtotal"), 6);
  assert.equal(onchangeHooks.length, 0, "server-applied values must not re-trigger onchange");
  assert.equal(warnings.length, 1);
  assert.equal(result.warning.title, "Note");
});

test("OnchangeManager discards stale responses and bounds recursion", async () => {
  const sdk = loadSdk();
  let resolveFirst;
  const client = fakeClient((p) => p.field_name === "qty"
    ? new Promise((resolve) => { resolveFirst = () => resolve({ result: { value: { total: 999 } } }); })
    : Promise.resolve({ result: { value: { total: 10 } } }));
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
