"use strict";
/**
 * OWS V3 conformance regression suite for the 16 implementation-neutral CTs
 * covering WCR-MODULE-002/004/005/007, WCR-ACTION-001…006 and WCR-VIEW-001…006.
 *
 * Together with the existing §1 modularity, service/env and ORM/EXT suites this
 * exercises the complete 45-WCR must-implement surface of jwc against an
 * independent non-OWL replacement runtime. See
 * OWS/conformance/ct-action-view-module-v3-execution-batch183.json.
 */
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");

test("CT-MODULE-002 / WCR-MODULE-002 dependencies ready before execution", () => {
  const { ModuleLoader } = createHarness({ deferApp: true }).sdk;
  const L = new ModuleLoader();
  let ran = 0;
  L.define("web.dep", [], () => "D");
  L.define("web.main", ["web.dep"], (d) => { ran++; return "M:" + d; });
  assert.throws(() => L.require("web.main"), (e) => e.category === "unloaded");
  assert.equal(ran, 0);
  assert.equal(L.require("web.dep"), "D");
  assert.equal(L.require("web.main"), "M:D");
  assert.equal(ran, 1);
});

test("CT-MODULE-004 / WCR-MODULE-004 module-started dispatched after store", () => {
  const { ModuleLoader } = createHarness({ deferApp: true }).sdk;
  const events = [];
  const L = new ModuleLoader({ dispatchEvent: (type, detail) => {
    if (type === "module-started")
      events.push({ detail, present: L.modules.has(detail.moduleName) && L.modules.get(detail.moduleName).state === "ready" });
  }});
  const V = { v: 1 };
  L.define("web.foo", [], () => V);
  L.require("web.foo");
  L.define("web.bad", [], () => { throw new Error("boom"); });
  assert.throws(() => L.require("web.bad"));
  assert.equal(events.length, 1);
  assert.equal(events[0].detail.moduleName, "web.foo");
  assert.equal(events[0].detail.module, V);
  assert.equal(events[0].present, true);
});

test("CT-MODULE-005 / WCR-MODULE-005 dependency cycle detected and reported", async () => {
  const { ModuleLoader } = createHarness({ deferApp: true }).sdk;
  const L = new ModuleLoader();
  const counts = [0, 0, 0];
  L.define("A", ["B"], () => { counts[0]++; return "A"; });
  L.define("B", ["C"], () => { counts[1]++; return "B"; });
  L.define("C", ["A"], () => { counts[2]++; return "C"; });
  await assert.rejects(() => L.requireAsync("A"), (e) => {
    assert.equal(e.category, "cycle");
    assert.match(e.message, /A -> B -> C -> A/);
    return true;
  });
  assert.deepEqual(counts, [0, 0, 0]);
  assert.equal(L.errorCategories.get("A"), "cycle");
});

test("CT-MODULE-007 / WCR-MODULE-007 four classified error categories", async () => {
  const { ModuleLoader } = createHarness({ deferApp: true }).sdk;
  const L = new ModuleLoader();
  L.define("web.throws", [], () => { throw new Error("factory boom"); });
  await assert.rejects(() => L.requireAsync("web.throws"), (e) => e.category === "failed");
  await assert.rejects(() => L.requireAsync("no.such.module"), (e) => e.category === "missing");
  const L2 = new ModuleLoader();
  L2.define("dep.lazy", [], () => "D");
  L2.define("main.lazy", ["dep.lazy"], () => "M");
  assert.throws(() => L2.require("main.lazy"), (e) => e.category === "unloaded");
  const L3 = new ModuleLoader();
  L3.define("X", ["Y"], () => "X");
  L3.define("Y", ["X"], () => "Y");
  await assert.rejects(() => L3.requireAsync("X"), (e) => e.category === "cycle");
});

test("CT-ACTION-001 / WCR-ACTION-001 last request wins", async () => {
  const { ActionManager } = createHarness({ deferApp: true }).sdk;
  const am = new ActionManager();
  const opened = [];
  am.setDispatcher((a) => opened.push(a.type + ":" + (a.tag || a.id)));
  let releaseA, releaseB;
  const PA = new Promise((r) => { releaseA = r; });
  const PB = new Promise((r) => { releaseB = r; });
  am.executors["ir.actions.act_url"] = async (a, o, id) => { await PA; return am.open(a, o, id, {}); };
  am.executors["ir.actions.client"] = async (a, o, id) => { await PB; return am.open(a, o, id, {}); };
  const pA = am.doAction({ type: "ir.actions.act_url", url: "/a" });
  const pB = am.doAction({ type: "ir.actions.client", tag: "web.dashboard" });
  releaseB(); await pB; releaseA(); await pA;
  assert.deepEqual(opened, ["ir.actions.client:web.dashboard"]);
});

test("CT-ACTION-002 / WCR-ACTION-002 unknown type rejected", async () => {
  const { ActionManager } = createHarness({ deferApp: true }).sdk;
  const am = new ActionManager();
  await assert.rejects(() => am.doAction({ type: "ir.actions.does_not_exist" }),
    /ir\.actions\.does_not_exist/);
  assert.equal(am.stack.length, 0);
});

test("CT-ACTION-003 / WCR-ACTION-003 six built-in action types dispatched", async () => {
  const sdk = createHarness({ deferApp: true }).sdk;
  const types = sdk.BUILTIN_ACTION_TYPES.slice();
  assert.equal(types.join(","), [
    "ir.actions.act_url", "ir.actions.act_window", "ir.actions.act_window_close",
    "ir.actions.client", "ir.actions.server", "ir.actions.report"
  ].join(","));
  const am = new sdk.ActionManager();
  am.client = {
    action: async () => ({ type: "ir.actions.act_window" }),
    request: async () => ({ url: "/report/pdf" }),
    runAction: async () => ({ ok: 1 }), uid: 1
  };
  am.setReportHandler(() => {});
  const counts = {};
  for (const k of types) {
    const orig = am.executors[k];
    counts[k] = 0;
    am.executors[k] = (...args) => { counts[k]++; return orig(...args); };
  }
  sdk.registry.category("actions").add("web.dashboard", { name: "dashboard" }, { force: true });
  const actions = {
    "ir.actions.act_url": { type: "ir.actions.act_url", url: "/x" },
    "ir.actions.act_window": { type: "ir.actions.act_window", res_model: "sale.order" },
    "ir.actions.act_window_close": { type: "ir.actions.act_window_close" },
    "ir.actions.client": { type: "ir.actions.client", tag: "web.dashboard" },
    "ir.actions.server": { type: "ir.actions.server", id: 1 },
    "ir.actions.report": { type: "ir.actions.report", report_name: "sale.report_saleorder" }
  };
  for (const k of types) await am.doAction(actions[k]);
  for (const k of types) assert.equal(counts[k], 1, k);
});

test("CT-ACTION-004 / WCR-ACTION-004 uncommitted-changes guard", async () => {
  const { ActionManager } = createHarness({ deferApp: true }).sdk;
  const out = [];
  for (const allowed of [false, true]) {
    const am = new ActionManager();
    let calls = 0;
    am.setDispatcher(() => calls++);
    am.setUncommittedChangesCheck(async () => allowed);
    await am.doAction({ type: "ir.actions.act_window", res_model: "sale.order" }, {});
    out.push(calls);
  }
  assert.deepEqual(out, [0, 1]);
});

test("CT-ACTION-005 / WCR-ACTION-005 client action via actions registry", async () => {
  const sdk = createHarness({ deferApp: true }).sdk;
  const am = new sdk.ActionManager();
  const Component = { name: "dashboard" };
  sdk.registry.category("actions").add("web.dashboard", Component, { force: true });
  let seen = null;
  am.setDispatcher((a, i, ctx) => { seen = ctx && ctx.component; });
  await am.doAction({ type: "ir.actions.client", tag: "web.dashboard" });
  assert.equal(seen, Component);
});

test("CT-ACTION-006 / WCR-ACTION-006 extension type via action_handlers registry", async () => {
  const sdk = createHarness({ deferApp: true }).sdk;
  const am = new sdk.ActionManager();
  let args = null;
  sdk.registry.category("action_handlers").add("custom.action", (...a) => { args = a; return "handled"; }, { force: true });
  const action = { type: "custom.action" };
  assert.equal(await am.doAction(action, { dry: true }), "handled");
  assert.ok(args && args[0] && args[0].env && args[0].action === action && args[0].options.dry === true);
});

test("CT-VIEW-001 / WCR-VIEW-001 four exact setup prop validations", () => {
  const { View } = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  const cases = [
    [{ type: "list" }, 'View props should have a "resModel" key'],
    [{ resModel: "sale.order" }, 'View props should have a "type" key'],
    [{ resModel: "sale.order", type: "list", arch: "<list/>" }, '"arch" and "fields" props must be given together'],
    [{ resModel: "sale.order", type: "list", searchViewArch: "<search/>" }, '"searchViewArch" and "searchViewFields" props must be given together']
  ];
  for (const [props, expected] of cases)
    assert.throws(() => new View(props, {}), { message: expected });
});

test("CT-VIEW-002 / WCR-VIEW-002 initial loadView before controller construction", () => {
  const rt = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  const hooks = [];
  class Ctor extends rt.Controller {
    constructor(props, env) { super(props, env); hooks.push("controller"); }
  }
  rt.registerViewDescription("ct.list", {
    type: "ct.list", Controller: Ctor,
    props: (p) => { hooks.push("descr.props"); return p; }
  });
  const v = new rt.View({ resModel: "sale.order", type: "ct.list" }, {});
  hooks.push("beforeInitialLoad");
  v.willStart();
  assert.equal(v.loadCount, 1);
  assert.ok(v.descr);
  assert.ok(v.controller instanceof Ctor);
  assert.ok(hooks.indexOf("beforeInitialLoad") < hooks.indexOf("descr.props"));
  assert.ok(hooks.indexOf("descr.props") < hooks.indexOf("controller"));
});

test("CT-VIEW-003 / WCR-VIEW-003 reload only on arch/type/resModel changes", async () => {
  const { View } = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  const v = new View({ resModel: "sale.order", type: "list", arch: "<list/>", fields: {} }, {});
  await v.willStart();
  const base = v.loadCount;
  for (const k of ["arch", "type", "resModel"]) {
    const next = Object.assign({}, v.props, { arch: "<list/>", fields: {} });
    next[k] = k === "type" ? "form" : "X";
    await v.updateProps(next);
  }
  assert.equal(v.loadCount, base + 3);
  for (const k of ["context", "domain", "groupBy", "orderBy"])
    await v.updateProps(Object.assign({}, v.props, { [k]: { k } }));
  assert.equal(v.loadCount, base + 3);
});

test("CT-VIEW-004 / WCR-VIEW-004 descr.props hook computes final controller props", () => {
  const rt = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  let hookArgs = null;
  class C extends rt.Controller {}
  rt.registerViewDescription("ct.hook", {
    type: "ct.hook", Controller: C,
    props: (p, d, c) => { hookArgs = { d, c }; return Object.assign({}, p, { augmented: true }); }
  });
  const env = { config: { debug: false } };
  const v = new rt.View({ resModel: "sale.order", type: "ct.hook" }, env);
  v.willStart();
  assert.equal(hookArgs.d.type, "ct.hook");
  assert.equal(hookArgs.c, env.config);
  assert.equal(v.controllerProps.augmented, true);
  assert.equal(v.controller.props.augmented, true);
});

test("CT-VIEW-005 / WCR-VIEW-005 Controller from descriptor with fixed WithSearch", () => {
  const rt = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  class FormController extends rt.Controller {}
  rt.registerViewDescription("ct.form", { type: "ct.form", Controller: FormController });
  const v = new rt.View({ resModel: "sale.order", type: "ct.form" }, {});
  v.willStart();
  assert.equal(v.descr.Controller, FormController);
  assert.ok(v.controller instanceof FormController);
  assert.equal(v.withSearch.constructor.name, "WithSearch");
});

test("CT-VIEW-006 / WCR-VIEW-006 view-stack identity preserved", () => {
  const rt = createHarness({ deferApp: true }).sandbox.jodooRuntime;
  class C extends rt.Controller {}
  rt.viewsRegistry.add("ct_custom_view", {
    type: "list", js_class: "ct_custom_view", Controller: C, props: (p) => p
  }, { force: true });
  const byKey = rt.resolveViewDescription({ type: "list", js_class: "ct_custom_view" });
  const byType = rt.resolveViewDescription({ type: "ct_custom_view" });
  const byArch = rt.resolveViewDescription({ type: "list", arch: '<list js_class="ct_custom_view"/>' });
  assert.equal(byKey, byType);
  assert.equal(byType, byArch);
  assert.equal(byKey.Controller, C);
  assert.equal(typeof byKey.props, "function");
  assert.equal(rt.viewsRegistry.contains("ct_custom_view"), true);
});
