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
      const ids = method === "web_search_read" && args[0] && args[0][0]
        ? args[0][0][2] : (Array.isArray(args[0]) ? args[0] : []);
      return { records: ids.map((id) => [id, model + " #" + id]), length: ids.length };
    }
  };
}

test("DisplayNames resolves display_name in batches through silent web_search_read and caches results", async () => {
  const sdk = loadSdk();
  const client = fakeClient();
  const names = new sdk.DisplayNames(client);
  await names.load("todo.project", [1, 2]);
  assert.equal(names.get("todo.project", 1), "todo.project #1");
  assert.equal(names.get("todo.project", 2), "todo.project #2");
  await names.load("todo.project", [1, 3]);
  assert.equal(client.calls.length, 2);
  assert.equal(client.calls[1].method, "web_search_read");
  assert.deepEqual(client.calls[1].args[0], [["id", "in", [3]]]);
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

test("DisplayNames cache reacts to record changes and label invalidation", async () => {
  const sdk = loadSdk();
  const R = sdk.Reactive;
  let version = 1;
  let calls = 0;
  const client = {
    async callKw(model, method, args) {
      calls++;
      const ids = args[0] && args[0][0] ? args[0][0][2] : [];
      return { records: ids.map((id) => ({ id, display_name: "Name v" + version })), length: ids.length };
    }
  };
  const names = new sdk.DisplayNames(client);
  await names.load("todo.task", [1]);
  assert.equal(names.get("todo.task", 1), "Name v1");
  const seen = [];
  const stop = R.effect(() => {
    const value = names.get("todo.task", 1);
    seen.push(value);
  });
  assert.deepEqual(seen, ["Name v1"]);
  const record = new sdk.RecordProxy("todo.task", { id: 1, name: "Old" });
  version = 2;
  record.set("name", "New");
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(names.get("todo.task", 1), null,
    "a record change must invalidate the cached label instead of leaving it stale");
  assert.deepEqual(seen, ["Name v1", null]);
  await names.load("todo.task", [1]);
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(names.get("todo.task", 1), "Name v2");
  assert.deepEqual(seen, ["Name v1", null, "Name v2"]);
  names.clear("todo.task");
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(seen[seen.length - 1], null);
  assert.equal(calls, 2);
  stop();
});

test("Reactive reports effect errors, cycle caps and unsettled flushes without blocking", async () => {
  const sdk = loadSdk();
  const R = sdk.Reactive;
  const reports = [];
  R.setErrorHandler((error, info) => reports.push({
    message: error && error.message,
    code: info.code,
    label: info.label,
    limit: info.limit,
    pending: info.pending
  }));
  try {
    const state = R.reactive({ a: 0, b: 0 });
    const seen = [];
    const stopSeen = R.effect(() => seen.push(state.b), "watch-b");
    assert.deepEqual(seen, [0]);
    const stopBoom = R.effect(() => {
      if (state.a < 0) throw new Error("effect boom");
    }, "boom-effect");
    state.a = -1;
    await Promise.resolve();
    await Promise.resolve();
    const failed = reports.find((r) => r.code === "effect-error");
    assert.ok(failed, "an effect exception must be reported instead of aborting the flush");
    assert.equal(failed.label, "boom-effect");
    assert.match(failed.message, /effect boom/);
    state.b = 5;
    await Promise.resolve();
    await Promise.resolve();
    assert.deepEqual(seen, [0, 5], "other effects keep running after one effect throws");
    stopBoom();
    stopSeen();

    const cycle = R.reactive({ x: 1, y: 2 });
    const stopWriter = R.effect(() => { cycle.y = cycle.x + 1; }, "writer");
    const stopFeedback = R.effect(() => { cycle.x = cycle.y; }, "feedback");
    await Promise.resolve();
    await Promise.resolve();
    const unsettled = reports.find((r) => r.code === "flush-unsettled");
    assert.ok(unsettled, "a non-settling flush must report a diagnostic");
    assert.ok(unsettled.pending >= 1);
    stopWriter();
    stopFeedback();

    const capped = R.reactive({ v: 0 });
    let runs = 0;
    const stopCapped = R.effect(() => {
      runs++;
      void capped.v;
    }, "capped");
    assert.equal(runs, 1);
    for (let i = 0; i < 100 && !reports.some((r) => r.code === "effect-cycle"); i++) {
      capped.v = i + 1;
      R.flush();
    }
    capped.v = 1000;
    R.flush();
    const cappedReport = reports.find((r) => r.code === "effect-cycle");
    assert.ok(cappedReport, "an effect reaching MAX_RUNS must report a cycle diagnostic");
    assert.equal(cappedReport.label, "capped");
    assert.equal(cappedReport.limit, 100);
    stopCapped();
    assert.equal(R.setErrorHandler(), null, "setErrorHandler restores the default logger");
  } finally {
    R.setErrorHandler(null);
  }
});
