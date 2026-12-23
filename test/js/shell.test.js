"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

test("ServiceContainer resolves singleton and transient services with dependency injection", () => {
  const sdk = loadSdk();
  const services = new sdk.Shell.ServiceContainer();
  let builds = 0;
  services.register("bus", () => ({ emit() {} }));
  services.register("session", (c) => ({ bus: c.get("bus"), uid: 1 }));
  services.register("counter", () => ({ n: ++builds }));
  services.register("ephemeral", () => ({ n: ++builds }), { singleton: false });

  assert.equal(services.has("session"), true);
  assert.equal(services.get("session").bus, services.get("bus"));
  assert.equal(services.get("counter"), services.get("counter"));
  assert.notEqual(services.get("ephemeral"), services.get("ephemeral"));
  assert.deepEqual(services.names(), ["bus", "session", "counter", "ephemeral"]);
  assert.throws(() => services.get("missing"), /unknown service/);
  assert.throws(() => services.register("__proto__", () => 1), /invalid service name/);
  assert.equal(services.unregister("bus"), true);
  assert.equal(services.has("bus"), false);
});

test("ShellRegistry collects progressive surfaces in registration order", () => {
  const sdk = loadSdk();
  const shell = new sdk.Shell.ShellRegistry();
  assert.deepEqual(shell.surfaces(), sdk.Shell.SURFACES);
  shell.register("controlPanel", "search", () => "search-panel");
  shell.register("controlPanel", "pager", () => "pager");
  shell.register("workspace", "list", () => "list-view");
  assert.deepEqual(shell.render("controlPanel", {}), ["search-panel", "pager"]);
  assert.deepEqual(shell.render("sidebar", {}), []);
  assert.equal(shell.clear("controlPanel"), 2);
  assert.deepEqual(shell.render("controlPanel", {}), []);
  assert.throws(() => shell.register("unknown", "a", () => 1), /unknown surface/);
});

test("SDK shell stays DOM-free while Skeleton and EmptyState produce escaped accessible markup", () => {
  const sdk = loadSdk();
  const source = require("node:fs").readFileSync(
    require("node:path").join(__dirname, "../../addons/web/static/sdk/shell.js"), "utf8");
  assert.ok(!/\bdocument\b|\blocalStorage\b|\bDOMParser\b/.test(source),
    "SDK shell must not depend on browser DOM globals");
  for (const name of ["CommandPalette", "Drawer", "Theme"])
    assert.equal(sdk.Shell[name], undefined, name + " belongs in runtime");
  const html = sdk.Shell.Skeleton.html(3);
  assert.ok(html.includes('aria-busy="true"'));
  assert.equal((html.match(/skeleton-line/g) || []).length, 3);
  const empty = sdk.Shell.EmptyState.html("<No records>", "Try another filter");
  assert.ok(empty.includes("&lt;No records&gt;"));
  assert.ok(!empty.includes("<No records>"));
});
