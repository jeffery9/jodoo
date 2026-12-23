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

test("CommandPalette ranks registered commands and executes selection", () => {
  const sdk = loadSdk();
  const palette = new sdk.Shell.CommandPalette();
  const executed = [];
  palette.register({ id: "todo", title: "Open To-Do", category: "Apps", keywords: ["tasks"], run: () => executed.push("todo") });
  palette.register({ id: "theme", title: "Toggle Theme", category: "Settings", keywords: ["dark"], run: () => executed.push("theme") });
  assert.deepEqual(palette.query("dark").map((c) => c.id), ["theme"]);
  assert.deepEqual(palette.query("open").map((c) => c.id), ["todo"]);
  assert.equal(palette.query("nonexistent").length, 0);
  palette.open();
  assert.equal(palette.isOpen(), true);
  palette.execute("todo");
  assert.deepEqual(executed, ["todo"]);
  palette.close();
  assert.equal(palette.isOpen(), false);
  assert.throws(() => palette.register({ id: "bad" }), /invalid command/);
});

test("Theme persists selection and Skeleton and EmptyState produce escaped accessible markup", () => {
  const sdk = loadSdk();
  const html = sdk.Shell.Skeleton.html(3);
  assert.ok(html.includes('aria-busy="true"'));
  assert.equal((html.match(/skeleton-line/g) || []).length, 3);
  const empty = sdk.Shell.EmptyState.html("<No records>", "Try another filter");
  assert.ok(empty.includes("&lt;No records&gt;"));
  assert.ok(!empty.includes("<No records>"));
  const theme = new sdk.Shell.Theme();
  assert.equal(theme.current(), "light");
  theme.toggle();
  assert.equal(theme.current(), "dark");
  assert.equal(global.localStorage.getItem("jodoo_theme"), "dark");
  theme.set("light");
  assert.equal(theme.current(), "light");
});
