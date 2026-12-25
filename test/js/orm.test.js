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
