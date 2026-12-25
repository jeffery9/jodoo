"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

function fakeClient() {
  const calls = [];
  return {
    calls,
    async callKw(model, method, args) {
      calls.push({ model, method, args });
      return args[0].map((id) => [id, model + " #" + id]);
    }
  };
}

test("DisplayNames resolves name_get in batches and caches results", async () => {
  const sdk = loadSdk();
  const client = fakeClient();
  const names = new sdk.DisplayNames(client);
  await names.load("todo.project", [1, 2]);
  assert.equal(names.get("todo.project", 1), "todo.project #1");
  assert.equal(names.get("todo.project", 2), "todo.project #2");
  await names.load("todo.project", [1, 3]);
  assert.equal(client.calls.length, 2);
  assert.deepEqual(client.calls[1].args[0], [3]);
  assert.equal(names.get("todo.project", 3), "todo.project #3");
  names.clear("todo.project");
  assert.equal(names.get("todo.project", 1), null);
});

test("DisplayNames formats selection, many2one, boolean and empty values", () => {
  const sdk = loadSdk();
  const names = new sdk.DisplayNames(fakeClient());
  names.cache.set("todo.project", new Map([[7, "Alpha"]]));
  assert.equal(names.format("todo.task", "done", { type: "selection", selection: [["done", "Done"]] }), "Done");
  assert.equal(names.format("todo.task", 7, { type: "many2one", comodel: "todo.project" }), "Alpha");
  assert.equal(names.format("todo.task", 99, { type: "many2one" }), "#99");
  assert.equal(names.format("todo.task", true, { type: "boolean" }), "Yes");
  assert.equal(names.format("todo.task", null, { type: "char" }), "");
});

test("RecordProxy refreshes backend-computed values after saving without triggering onchange", async () => {
  const sdk = loadSdk();
  const client = fakeClient();
  const calls = [];
  client.callKw = async (model, method, args) => {
    calls.push({ method, args });
    return method === "create" ? 7 : true;
  };
  client.searchRead = async (model, domain, fields) => {
    calls.push({ method: "search_read", domain, fields });
    return { records: [{ id: 7, summary: "Server Computed" }], total: 1 };
  };
  const fields = {
    name: { type: "char" },
    summary: { type: "char", compute: true, store: true, readonly: true, depends: ["name"] }
  };
  const record = new sdk.RecordProxy("todo.task", { name: "Old", summary: "Old Computed" }, client, fields);
  const notified = [];
  record.registerOnchange(["summary"], () => notified.push("summary"));
  record.set("name", "New");
  record.setSilent("summary", "Stale Preview");
  await record.save();
  assert.equal(record.get("summary"), "Server Computed");
  assert.equal(notified.length, 0);
  assert.equal(calls[0].method, "create");
  assert.equal(calls[0].args[0].summary, undefined);
  assert.equal(calls[1].method, "search_read");
  assert.deepEqual(calls[1].fields, ["summary"]);
});

test("RecordProxy tracks dirty fields, triggers onchange hooks and saves through call_kw", async () => {
  const sdk = loadSdk();
  const client = fakeClient();
  const calls = [];
  client.callKw = async (model, method, args) => { calls.push({ method, args }); return 42; };
  const record = new sdk.RecordProxy("todo.task", { id: 1, name: "Old" }, client);
  const notified = [];
  record.registerOnchange(["state"], (r) => notified.push(r.get("state")));
  record.set("state", "done");
  assert.equal(record.isDirty, true);
  assert.deepEqual(notified, ["done"]);
  await record.save({ uid: 1 });
  assert.deepEqual(calls[0].args[1], { state: "done" });
  assert.equal(record.isDirty, false);
});

test("RecordProxy view subscriptions fire on set, setSilent and discard without onchange recursion", () => {
  const sdk = loadSdk();
  const record = new sdk.RecordProxy("todo.task", { id: 1, name: "Old" });
  const seen = [];
  const onchange = [];
  const off = record.subscribe((rec, field) => seen.push(field));
  record.registerOnchange(["name", "state"], (rec, field) => onchange.push(field));
  record.set("name", "New");
  record.setSilent("state", "done");
  record.discard();
  assert.deepEqual(seen, ["name", "state", null]);
  assert.deepEqual(onchange, ["name"], "setSilent must not dispatch onchange hooks");
  off();
  record.set("name", "Again");
  assert.equal(seen.length, 3, "unsubscribe must detach the view listener");
});

test("Reactive core tracks dependencies, batches updates, computes derived values and disposes", async () => {
  const sdk = loadSdk();
  const R = sdk.Reactive;
  assert.ok(R, "sdk.Reactive must be loaded");
  const a = R.key("a");
  const b = R.key("b");
  const runs = [];
  const dispose = R.effect(() => runs.push([R.track(a), R.track(b)]));
  assert.equal(runs.length, 1);
  assert.equal(R.track(a), undefined, "track outside an effect has no subscriber");

  R.batch(() => { R.trigger(a); R.trigger(b); });
  await Promise.resolve();
  assert.equal(runs.length, 2, "batch coalesces multiple triggers into one run");
  R.trigger(a);
  await Promise.resolve();
  assert.equal(runs.length, 3);
  dispose();
  R.trigger(a);
  await Promise.resolve();
  assert.equal(runs.length, 3, "disposed effect no longer runs");
});

test("Reactive computed and reactive Proxy invalidate dependent effects automatically", async () => {
  const sdk = loadSdk();
  const R = sdk.Reactive;
  const state = R.reactive({ first: "Ada", last: "Lovelace", nested: { count: 1 } });
  const label = R.computed(() => state.first + " " + state.last);
  const seen = [];
  const stop = R.effect(() => seen.push(label.value + ":" + state.nested.count));
  const untracked = [];
  const stopUntracked = R.effect(() => untracked.push(R.untrack(() => state.nested.count)));
  assert.deepEqual(seen, ["Ada Lovelace:1"]);
  assert.deepEqual(untracked, [1]);

  state.first = "Grace";
  await Promise.resolve();
  assert.deepEqual(seen, ["Ada Lovelace:1", "Grace Lovelace:1"]);
  assert.deepEqual(untracked, [1], "untrack suppresses dependency collection");

  state.nested.count = 2;
  await Promise.resolve();
  assert.deepEqual(seen, ["Ada Lovelace:1", "Grace Lovelace:1", "Grace Lovelace:2"]);
  assert.equal(R.toRaw(state).first, "Grace");
  assert.equal(R.toRaw(state.nested).count, 2);
  stop();
  stopUntracked();
  label.dispose();
});

test("RecordProxy exposes field-level reactive keys and invalidates on discard", async () => {
  const sdk = loadSdk();
  const record = new sdk.RecordProxy("todo.task", { id: 1, name: "Old", state: "todo" });
  const seen = [];
  const stop = sdk.Reactive.effect(() => seen.push(record.get("name")));
  assert.deepEqual(seen, ["Old"]);
  record.set("state", "done");
  await Promise.resolve();
  assert.equal(seen.length, 1, "unrelated field changes do not invalidate the effect");
  record.set("name", "New");
  await Promise.resolve();
  assert.deepEqual(seen, ["Old", "New"]);
  record.discard();
  await Promise.resolve();
  assert.deepEqual(seen, ["Old", "New", "Old"]);
  stop();
});
