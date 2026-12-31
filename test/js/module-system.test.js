"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { spawnSync } = require("node:child_process");
const { ROOT, readAsset, stripEsmSyntax } = require("./helpers");

const LOADER = path.join(ROOT, "addons/web/static/sdk/loader.js");
const BRIDGE = path.join(ROOT, "addons/web/static/sdk/esm-bridge.js");

function freshLoader() {
  const sandbox = {};
  sandbox.window = sandbox;
  vm.runInNewContext("{" + stripEsmSyntax(fs.readFileSync(LOADER, "utf8")) + "}", sandbox);
  return sandbox.jodooSDK;
}

function assetManifest() {
  const xml = readAsset("addons/web/data/assets.xml");
  const modules = [];
  const re = /<script\s+src="([^"]+)"\s+data-module="([^"]+)"(?:\s+data-deps="([^"]*)")?/g;
  let m;
  while ((m = re.exec(xml)) !== null)
    modules.push({ name: m[2], deps: m[3] ? m[3].split(",").map((s) => s.trim()) : [], src: m[1] });
  return { addon: "web", modules };
}

test("AMD loader resolves async dependencies with graph diagnostics and per-module error isolation", async () => {
  const sdk = freshLoader();
  const Loader = sdk.ModuleLoader;
  const loader = new Loader();
  const order = [];

  await loader.defineAsync("web.sdk.base", [], (require) => {
    assert.equal(typeof require, "function");
    order.push("base");
    return { value: 1 };
  });
  await loader.defineAsync("web.sdk.child", ["base"], async (base) => {
    await Promise.resolve();
    order.push("child");
    return { value: base.value + 1 };
  });
  loader.defineInAddon("web", "sdk.parent", ["child"], (child) => {
    order.push("parent");
    return { value: child.value + 1 };
  });
  const result = await loader.requireAsync("web.sdk.parent");
  assert.equal(result.value, 3);
  assert.deepEqual(order, ["base", "child", "parent"]);
  assert.equal(loader.addonOf("web.sdk.parent"), "web");
  assert.equal(await loader.requireAsync("web.sdk.parent"), result, "ready modules must be cached");
  assert.equal(loader.define("web.sdk.base", [], () => 99), loader,
    "duplicate definitions must be ignored without overwriting the factory");
  assert.deepEqual(await loader.requireAsync("web.sdk.base"), { value: 1 });

  const graph = new Loader();
  graph.define("a", ["b"], () => 1);
  graph.define("b", ["a"], () => 1);
  graph.define("c", ["missing"], () => 1);
  const diagnostics = graph.diagnostics();
  assert.ok(diagnostics.some((d) => d.includes("unknown dependency missing in c")));
  assert.ok(diagnostics.some((d) => d.includes("circular dependency involving a")));
  assert.throws(() => graph.validateGraph(), /module graph invalid: .*circular dependency/);

  const isolated = new Loader();
  isolated.define("bad", [], () => { throw new Error("boom"); });
  await assert.rejects(() => isolated.requireAsync("bad"), /module load failed: bad: boom/);
  assert.equal(isolated.errors.get("bad"), "boom");
  assert.equal(isolated.undefine("bad"), true);
  isolated.define("bad", [], () => "recovered");
  assert.equal(await isolated.requireAsync("bad"), "recovered");

  const deep = new Loader();
  for (let i = 0; i < 36; i++) deep.define("m" + i, i ? ["m" + (i - 1)] : [], () => i);
  await assert.rejects(() => deep.requireAsync("m35"), /module depth limit exceeded/);
});

test("Module manifest validation and addon patch teardown are deterministic", () => {
  const sdk = freshLoader();
  const manifest = sdk.validateManifest(assetManifest());
  assert.equal(manifest.order.length, assetManifest().modules.length);
  assert.equal(manifest.order[0], "web.sdk.bus");
  assert.equal(manifest.order[manifest.order.length - 1], "web.app");
  assert.ok(manifest.modules.every((m) => m.name.startsWith("web.")));
  assert.ok(manifest.modules.every((m) => m.deps.every((d) => d.startsWith("web."))));
  const at = new Map(manifest.order.map((name, i) => [name, i]));
  for (const m of manifest.modules)
    for (const d of m.deps) assert.ok(at.get(d) < at.get(m.name), d + " must precede " + m.name);

  assert.throws(() => sdk.validateManifest({ addon: "web", modules: [
    { name: "a", deps: [] }, { name: "a", deps: [] }
  ] }), /duplicate module: web.a/);
  assert.throws(() => sdk.validateManifest({ addon: "web", modules: [
    { name: "a", deps: ["missing"] }
  ] }), /unknown dependency missing in web.a/);
  assert.throws(() => sdk.validateManifest({ addon: "web", modules: [
    { name: "a", deps: ["b"] }, { name: "b", deps: ["a"] }
  ] }), /circular dependency/);

  const target = { run() { return "base"; }, label: "base" };
  const revertA = sdk.patch(target, { run() { return "a:" + this._super(); } }, "addon_a");
  sdk.patch(target, { run() { return "b:" + this._super(); }, extra: 7 }, "addon_b");
  sdk.patch(target, { label: "core" });
  assert.equal(target.run(), "b:a:base");
  assert.equal(target.label, "core");
  assert.equal(target.extra, 7);
  assert.equal(sdk.unpatchAddon("addon_b"), 2);
  assert.equal(target.run(), "a:base");
  assert.equal(target.extra, undefined);
  assert.equal(target.label, "core", "unowned patches must stay intact");
  assert.equal(sdk.unpatchAddon("addon_a"), 1);
  assert.equal(target.run(), "base");
  assert.equal(target.label, "core");
  revertA();
});

test("Deterministic ES-module bundles bridge legacy AMD modules and restrict dynamic imports", async () => {
  const bridgeSource = fs.readFileSync(BRIDGE, "utf8");
  const bridgeUrl = "data:text/javascript;charset=utf-8," + encodeURIComponent(bridgeSource);
  const names = ["web.sdk", "web.runtime", "web.app"];
  const sources = Object.fromEntries(names.map((n) =>
    [n, fs.readFileSync(path.join(ROOT, "addons/web/static/esm", n + ".js"), "utf8")]));
  const urls = Object.fromEntries(names.map((n) => [n,
    "data:text/javascript;charset=utf-8," + encodeURIComponent(
      sources[n].replace('"/web/esm/bridge.js"', JSON.stringify(bridgeUrl)))]));
  for (const name of names) {
    const check = spawnSync(process.execPath, ["--input-type=module", "--check"],
      { input: sources[name], encoding: "utf8" });
    assert.equal(check.status, 0, name + " is not valid native ESM: " + check.stderr);
    assert.ok(!sources[name].slice(0, sources[name].indexOf("export const modules"))
      .includes("https://"), name + " scaffolding must not reference external URLs");
  }
  const previous = globalThis.__jodooEsmResolve;
  globalThis.__jodooEsmResolve = (url) => urls[url.replace(/^.*\/web\/esm\//, "")
    .replace(/\/[a-f0-9]{16}\.js$/, "")] || url;
  const hadWindow = Object.prototype.hasOwnProperty.call(global, "window");
  const savedWindow = global.window;
  try {
    global.window = global;
    const sdk = await import(urls["web.sdk"]);
    assert.equal(sdk.name, "web.sdk");
    assert.match(sdk.version, /^[a-f0-9]{16}$/);
    assert.deepEqual(JSON.parse(JSON.stringify(sdk.allowedImports)), names);
    assert.ok(sdk.modules.length > 10);
    assert.equal(sdk.default.name, "web.sdk");
    sdk.modules[0].execute();
    assert.equal(typeof global.jodooSDK.EventBus, "function", "bundle modules must execute");

    const runtime = await sdk.importBundle("web.runtime");
    assert.equal(runtime.name, "web.runtime");
    assert.ok(runtime.modules.length > 10);
    await assert.rejects(() => sdk.importBundle("cdn.external"), /undeclared ES module bundle/);

    const bridge = await import(bridgeUrl);
    assert.equal(bridge.BRIDGE_VERSION, "1.0");
    const amd = sdk.registerAmdBridge(freshLoader().odoo);
    assert.equal(typeof amd.define, "function");
    assert.equal(typeof amd.requireAsync, "function");
    assert.equal(typeof amd.validateManifest, "function");
    assert.throws(() => bridge.createAmdBridge(null), /AMD bridge requires/);
  } finally {
    if (previous === undefined) delete globalThis.__jodooEsmResolve;
    else globalThis.__jodooEsmResolve = previous;
    if (hadWindow) global.window = savedWindow;
    else delete global.window;
  }
});

test("Odoo module loader keeps one singleton binder, dispatches module-started after storage and classifies errors", async () => {
  const events = [];
  const sandbox = {
    window: {
      dispatchEvent(event) { events.push(event); }
    },
    CustomEvent: class CustomEvent {
      constructor(type, options) { this.type = type; this.detail = options && options.detail; }
    }
  };
  const loaderSource = "{" + stripEsmSyntax(fs.readFileSync(LOADER, "utf8")) + "}";
  vm.runInNewContext(loaderSource, sandbox);
  sandbox.window.jodooSDK = sandbox.jodooSDK;
  const odoo = sandbox.window.odoo;
  const loader = odoo.loader;

  vm.runInNewContext(loaderSource, sandbox);
  assert.equal(sandbox.window.odoo, odoo, "loader re-initialization must be ignored");
  assert.equal(sandbox.window.odoo.define, odoo.define, "odoo.define is a single page-lifetime binder");
  assert.equal(sandbox.window.odoo.loader, loader);

  loader.define("web.demo", [], () => 41);
  assert.equal(odoo.define("web.demo", [], () => 99), loader,
    "duplicate define must be ignored without overwriting the factory");
  assert.equal(await loader.requireAsync("web.demo"), 41, "duplicate define must not overwrite the factory");
  assert.equal(events.length, 1);
  assert.equal(events[0].type, "module-started");
  assert.equal(events[0].detail.moduleName, "web.demo");
  assert.equal(events[0].detail.module, 41);
  assert.equal(loader.modules.get("web.demo").state, "ready",
    "module-started must fire only after the loaded module map is populated");

  loader.define("web.lazy", [], () => "ok", true);
  assert.equal(loader.modules.get("web.lazy").lazy, true, "define accepts the optional lazy flag");

  await assert.rejects(() => loader.requireAsync("web.absent"),
    (err) => err.category === "missing" && err.moduleName === "web.absent");
  loader.define("web.cycleA", ["web.cycleB"], () => 1);
  loader.define("web.cycleB", ["web.cycleA"], () => 1);
  await assert.rejects(() => loader.requireAsync("web.cycleA"),
    (err) => err.category === "cycle" && err.moduleName === "web.cycleA");
  loader.define("web.boom", [], () => { throw new Error("kaboom"); });
  await assert.rejects(() => loader.requireAsync("web.boom"),
    (err) => err.category === "failed" && err.moduleName === "web.boom");
  assert.equal(loader.errorCategories.get("web.boom"), "failed");

  const sync = new sandbox.window.jodooSDK.ModuleLoader();
  sync.define("web.lazy", [], () => "ok", true);
  sync.define("web.needs", ["web.lazy"], (v) => v);
  assert.throws(() => sync.require("web.needs"),
    (err) => err.category === "unloaded" && err.moduleName === "web.needs");
});

test("Odoo patch keeps class prototypes non-enumerable and replays remaining layers after unpatch", () => {
  const sdk = freshLoader();
  class Widget {
    render(x) { return "base:" + x; }
  }
  const revertA = sdk.patch(Widget.prototype, { render(x) { return "a:" + this._super(x); } });
  sdk.patch(Widget.prototype, { render(x) { return "b:" + this._super(x); } });
  assert.equal(Object.getOwnPropertyDescriptor(Widget.prototype, "render").enumerable, false,
    "patched prototype properties must be non-enumerable");
  assert.equal(new Widget().render("v"), "b:a:base:v");

  revertA();
  assert.equal(new Widget().render("v"), "b:base:v",
    "remaining patches must replay against the original descriptor in insertion order");
  assert.equal(Object.getOwnPropertyDescriptor(Widget.prototype, "render").enumerable, false);
  assert.equal(sdk.unpatch(Widget.prototype, "render"), true);
  assert.equal(new Widget().render("v"), "base:v");
  assert.equal(sdk.unpatch(Widget.prototype, "render"), false);
});
