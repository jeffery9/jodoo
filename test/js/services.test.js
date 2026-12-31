"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");
const { createHarness } = require("./dom-harness");
const { mockBackend } = require("./mocks");

test("WCR-SERVICE-001..004 services start in dependency layers with injected dependencies", async () => {
  const sdk = loadSdk();
  const container = new sdk.Shell.ServiceContainer();
  const env = {};
  const order = [];
  let releaseSlow;
  const slowGate = new Promise((resolve) => { releaseSlow = resolve; });
  container.register("slow", {
    dependencies: [],
    start() {
      order.push("slow:start");
      return slowGate.then(() => { order.push("slow:done"); return { name: "slow" }; });
    }
  });
  container.register("base", {
    dependencies: ["slow"],
    start(env, deps) {
      order.push("base");
      assert.equal(deps.slow, env.services.slow);
      return { name: "base", slow: deps.slow };
    }
  });
  container.register("other", {
    dependencies: [],
    start() { order.push("other"); return { name: "other" }; }
  });
  container.register("top", {
    dependencies: ["base", "other"],
    start(_env, deps) {
      order.push("top");
      return { both: [deps.base, deps.other] };
    }
  });
  const started = container.start(env);
  assert.equal(typeof started.then, "function");
  assert.deepEqual(order, ["slow:start", "other"], "ready services start in parallel");
  assert.equal("base" in env.services, false, "dependants wait for their layer");
  releaseSlow();
  await started;
  assert.deepEqual(order.slice(2), ["slow:done", "base", "top"]);
  assert.equal(env.services.base, container.get("base"));
  assert.equal(env.services.top.both[0], env.services.base);
  assert.equal(env.services.top.both[1], env.services.other);
  assert.equal(env.services.base.slow.name, "slow");
});

test("WCR-SERVICE-002 unsatisfied dependencies reject with unfinished services and missing dependencies", async () => {
  const sdk = loadSdk();
  const container = new sdk.Shell.ServiceContainer();
  container.register("a", { dependencies: ["missing"], start: () => 1 });
  container.register("b", { dependencies: ["a"], start: () => 2 });
  container.register("cycleA", { dependencies: ["cycleB"], start: () => 3 });
  container.register("cycleB", { dependencies: ["cycleA"], start: () => 4 });
  await assert.rejects(container.start({}), (error) => {
    assert.match(error.message, /a \(missing: missing\)/);
    assert.match(error.message, /b \(missing: a\)/);
    assert.match(error.message, /cycleA/);
    assert.match(error.message, /cycleB/);
    return true;
  });
});

test("WCR-SERVICE-005 service definitions registered during startup are captured", async () => {
  const sdk = loadSdk();
  const registry = new sdk.Registry("late-services");
  const container = new sdk.Shell.ServiceContainer({ registry });
  let release;
  const gate = new Promise((resolve) => { release = resolve; });
  const order = [];
  container.register("first", {
    start: () => gate.then(() => { order.push("first"); return { name: "first" }; })
  });
  const env = { services: {} };
  const started = container.start(env);
  assert.equal(typeof started.then, "function");
  registry.add("late", {
    start() { order.push("late"); return { name: "late" }; }
  }, { sequence: 10 });
  assert.equal("late" in env.services, false);
  release();
  await started;
  assert.deepEqual(order, ["first", "late"]);
  assert.equal(env.services.late.name, "late");
});

test("JWC-SERVICE-001 PluginManager starts plugins by sequence and resolves scoped instances", async () => {
  const sdk = loadSdk();
  const starts = [];
  class SlowPlugin extends sdk.Plugin {
    static get id() { return "slow"; }
    static get sequence() { return 20; }
    setup() { starts.push("slow"); this.value = "slow"; }
  }
  class FastPlugin extends sdk.Plugin {
    static get id() { return "fast"; }
    static get sequence() { return 10; }
    setup() { starts.push("fast"); this.value = "fast"; }
    static scoped(plugin, scope) {
      return { value: plugin.value + ":" + scope.props.tag, dispose() { this.disposed = true; } };
    }
  }
  const env = { services: {}, config: { theme: "dark" } };
  const manager = new sdk.PluginManager(env, { theme: "dark" });
  assert.equal(manager.config.theme, "dark");
  await manager.startPlugins([SlowPlugin, FastPlugin]);
  assert.deepEqual(starts, ["fast", "slow"]);
  assert.equal(manager.ready instanceof Promise, true);
  assert.equal(manager.plugins.length, 2);
  assert.equal(manager.getPluginById("fast"), manager.getPlugin(FastPlugin));
  assert.equal(manager.getPluginById("missing"), undefined);

  const handle = sdk.services.add(FastPlugin);
  assert.equal(handle.id, "fast");
  assert.equal(sdk.services.hasPlugin("fast"), true);

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const runtimeSdk = h.sdk;
  let disposed = 0;
  class ScopedPlugin extends runtimeSdk.Plugin {
    static get id() { return "scoped"; }
    static get sequence() { return 5; }
    setup() { this.value = "shared"; }
    static scoped(plugin, scope) {
      return { value: plugin.value, scope: scope, dispose() { disposed++; } };
    }
  }
  class AddedPlugin extends runtimeSdk.Plugin {
    static get id() { return "added"; }
    static get sequence() { return 6; }
    setup() { this.disposed = false; }
    dispose() { this.disposed = true; }
  }
  const compEnv = { services: {}, config: {} };
  const pluginManager = new runtimeSdk.PluginManager(compEnv, {});
  compEnv.plugins = pluginManager;
  await pluginManager.startPlugins([ScopedPlugin]);
  const addedHandle = runtimeSdk.services.add(AddedPlugin);
  class Probe extends runtime.Component {
    static get template() { return null; }
    html() { return "<div>probe</div>"; }
    onMounted() {
      this.scoped = this.usePlugin(ScopedPlugin);
      this.added = this.use(addedHandle);
    }
  }
  const host = h.document.createElement("div");
  h.document.body.appendChild(host);
  const probe = new Probe({ tag: "a" }, compEnv);
  probe.mountInto(host);
  assert.equal(probe.scoped.value, "shared");
  assert.equal(probe.scoped.scope, probe);
  assert.ok(probe.added instanceof AddedPlugin);
  probe.unmount();
  assert.equal(disposed, 1);
  assert.equal(probe.added.disposed, true);
});

test("JWC-SERVICE-002 global bus, config validation, useBus lifecycle and providePlugins scope", async () => {
  const sdk = loadSdk();
  assert.equal(sdk.EnvBusBridgePlugin.sequence, 1);
  assert.ok(sdk.GlobalBusPlugin.bus instanceof sdk.EventBus);
  assert.equal(sdk.GlobalBusPlugin.bus, sdk.GlobalBusPlugin.bus);
  const sdkEnv = { config: {} };
  await new sdk.PluginManager(sdkEnv, {}).startPlugins([sdk.EnvBusBridgePlugin]);
  assert.equal(sdkEnv.bus, sdk.GlobalBusPlugin.bus);

  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const runtimeSdk = h.sdk;
  const customBus = new runtimeSdk.EventBus();
  const env = { services: {}, config: { bus: customBus }, bus: customBus };
  const heard = [];
  class BusProbe extends runtime.Component {
    static get template() { return null; }
    html() { return "<div>probe</div>"; }
    onMounted() {
      this.configured = this.useConfig("bus",
        runtimeSdk.instanceOf(runtimeSdk.EventBus).optional(runtimeSdk.GlobalBusPlugin.bus));
      this.useBus(this.env.bus, "ping", (payload) => heard.push(payload));
    }
  }
  const host = h.document.createElement("div");
  h.document.body.appendChild(host);
  const probe = new BusProbe({}, env);
  probe.mountInto(host);
  assert.equal(probe.configured, customBus);
  env.bus.emit("ping", 1);
  assert.deepEqual(heard, [1]);
  probe.unmount();
  env.bus.emit("ping", 2);
  assert.deepEqual(heard, [1], "useBus unsubscribes on unmount");

  const bare = new runtime.Component({}, { services: {}, config: {} });
  assert.equal(bare.useConfig("bus",
    runtimeSdk.instanceOf(runtimeSdk.EventBus).optional(runtimeSdk.GlobalBusPlugin.bus)),
    runtimeSdk.GlobalBusPlugin.bus);
  const invalid = new runtime.Component({}, { services: {}, config: { bus: "nope" } });
  assert.throws(() => invalid.useConfig("bus",
    runtimeSdk.instanceOf(runtimeSdk.EventBus).optional(runtimeSdk.GlobalBusPlugin.bus)),
    /invalid config: bus/);

  class ChildPlugin extends runtimeSdk.Plugin {
    static get id() { return "child"; }
    setup() { this.ready = true; }
  }
  class Parent extends runtime.Component {
    static get template() { return null; }
    html() { return "<div>parent</div>"; }
    onMounted() {
      this.childEnv = this.providePlugins([ChildPlugin], { custom: 1 });
    }
  }
  const parent = new Parent({}, { services: {}, config: { inherited: true } });
  parent.mountInto(h.document.createElement("div"));
  assert.ok(parent.childEnv.plugins instanceof runtimeSdk.PluginManager);
  assert.equal(parent.childEnv.config.custom, 1);
  assert.ok(parent.childEnv.plugins.getPluginById("child"));
  assert.equal(parent.env.plugins, parent.childEnv.plugins);
});

test("JWC-SERVICE-003 notification plugin deduplicates, closes and honours options", () => {
  const sdk = loadSdk();
  const env = { services: {}, config: {}, bus: sdk.GlobalBusPlugin.bus };
  const notification = new sdk.NotificationPlugin(env, {});
  const closed = [];
  const closeFirst = notification.add("Saved", {
    type: "success", title: "Done", sticky: true,
    buttons: [{ text: "Undo" }], onClose: () => closed.push("first")
  });
  assert.equal(typeof closeFirst, "function");
  assert.equal(notification.items.length, 1);
  const first = notification.items[0];
  assert.equal(first.type, "success");
  assert.equal(first.title, "Done");
  assert.equal(first.sticky, true);
  assert.equal(first.buttons[0].text, "Undo");
  const closeSecond = notification.add("Saved", { type: "success" });
  assert.equal(notification.items.length, 1, "identical consecutive messages deduplicate");
  assert.equal(first.closed, true, "the earlier notification is closed");
  assert.deepEqual(closed, ["first"]);
  closeSecond();
  assert.equal(notification.items.length, 0);

  const timers = [];
  const timerEnv = {
    services: {}, config: {},
    setTimeout(fn, delay) { timers.push({ fn: fn, delay: delay }); return timers.length; },
    clearTimeout() {}
  };
  const auto = new sdk.NotificationPlugin(timerEnv, {});
  auto.add("Temporary", { type: "info", autocloseDelay: 50 });
  assert.equal(timers.length, 1);
  assert.equal(timers[0].delay, 50);
  timers[0].fn();
  assert.equal(auto.items.length, 0);

  const defaults = new sdk.NotificationPlugin(timerEnv, {});
  defaults.add("Default warning");
  assert.equal(defaults.items[0].type, "warning");
  assert.equal(defaults.items[0].className, "");
  assert.equal(defaults.items[0].autocloseDelay, 4000);
  assert.equal(timers[timers.length - 1].delay, 4000);
  defaults.add("Other", { type: "info" });
  defaults.add("Default warning", { type: "danger" });
  assert.equal(defaults.items.length, 2,
    "dedupe closes any displayed message match regardless of type");
  assert.equal(defaults.items[0].message, "Other");
  defaults.add({ toString() { return "Default warning"; } }, { type: "success" });
  assert.equal(defaults.items.length, 2, "dedupe compares message.toString()");
  defaults.clear();
});

test("JWC-SERVICE-003 dialog plugin keeps a LIFO stack with activate/deactivate and overlay", () => {
  const sdk = loadSdk();
  class DemoDialog {
    constructor(env, props, options) {
      this.env = env;
      this.props = props;
      this.options = options;
      this.activations = 0;
      this.deactivations = 0;
      this.closed = 0;
    }
    activate() { this.activations++; }
    deactivate() { this.deactivations++; }
    close() { this.closed++; }
  }
  const overlay = {
    added: [], removed: [],
    add(entry) { this.added.push(entry); },
    remove(entry) { this.removed.push(entry); }
  };
  const env = {
    services: {}, config: {},
    plugins: { getPluginById(id) { return id === "overlay" ? overlay : null; } }
  };
  const dialog = new sdk.DialogPlugin(env, {});
  const closeReasons = [];
  const removeFirst = dialog.add(DemoDialog, { title: "First" }, {
    onClose: (entry, reason) => closeReasons.push(reason),
    rootRef: "root", scope: null
  });
  assert.equal(typeof removeFirst, "function");
  assert.equal(dialog.stack.length, 1);
  const first = dialog.stack[0];
  assert.equal(first.instance.props.title, "First");
  assert.equal(first.instance.activations, 1);
  assert.equal(overlay.added.length, 1);
  const removeSecond = dialog.add(DemoDialog, { title: "Second" }, {});
  assert.equal(dialog.stack.length, 2);
  assert.equal(first.state, "inactive");
  assert.equal(first.instance.deactivations, 1);
  assert.equal(dialog.active, dialog.stack[1]);
  assert.equal(dialog.stack[1].instance.activations, 1);
  removeSecond();
  assert.equal(dialog.stack.length, 1);
  assert.equal(first.state, "active");
  assert.equal(first.instance.activations, 2);
  removeFirst();
  assert.equal(dialog.stack.length, 0);
  assert.equal(first.instance.closed, 1);
  assert.deepEqual(closeReasons, ["close"]);
  assert.equal(overlay.removed.length, 2);
});

test("JWC-SERVICE-001..003 app wires env.services, plugins, aliases and overlay dialog rendering", async () => {
  const h = createHarness({ handlers: mockBackend() });
  await h.settle();
  assert.equal(h.app.bus, h.sdk.GlobalBusPlugin.bus);
  assert.equal(h.app.env.bus, h.app.bus);
  assert.equal(h.app.env.config.bus, h.app.bus);
  assert.equal(h.app.env.services.session, h.app.session);
  assert.equal(h.app.env.services.notification, h.app.notification);
  assert.equal(h.app.env.services.dialog, h.app.dialog);
  assert.equal(h.app.env.plugins.getPluginById("notification"), h.app.notification);
  const aliases = h.sdk.registry.category("services");
  assert.equal(aliases.get("notification"), h.app.notification);
  assert.equal(aliases.get("dialog"), h.app.dialog);
  assert.equal(aliases.get("session"), h.app.session);
  class Probe extends h.sandbox.jodooRuntime.Component {
    static get template() { return null; }
    html() { return "<div>probe</div>"; }
    onMounted() {
      this.session = this.useService("session");
      this.notification = this.useService("notification");
      this.dialog = this.usePlugin(h.sdk.DialogPlugin);
    }
  }
  const probe = new Probe({}, h.app.env);
  probe.mountInto(h.document.createElement("div"));
  assert.equal(probe.session, h.app.session);
  assert.equal(probe.notification, h.app.notification);
  assert.equal(probe.dialog, h.app.dialog);

  const close = h.app.notification.add("Saved", { type: "success", title: "Done" });
  assert.equal(h.app.notifications.length > 0, true);
  close();

  class AppDialog {
    constructor(env, props) { this.props = props; }
    activate() { this.active = true; }
    deactivate() { this.active = false; }
    html() { return '<div class="o_dialog_body">Hello dialog</div>'; }
  }
  let dialogClosed = 0;
  const remove = h.app.dialog.add(AppDialog, { name: "demo" }, {
    onClose: () => { dialogClosed++; }
  });
  assert.equal(h.document.body.classList.contains("modal-open"), true);
  assert.match(h.document.body.innerHTML, /Hello dialog/);
  assert.equal(h.app.dialog.stack.length, 1);
  remove();
  assert.equal(h.document.body.classList.contains("modal-open"), false);
  assert.equal(dialogClosed, 1);
});

test("JWC-SERVICE-003 dialog rootRef resolves signal or function targets", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const document = h.document;
  const target = runtime.dom.create("div", {});
  document.body.appendChild(target);
  const overlay = new runtime.OverlayPlugin({ services: {} }, { document, root: document.body });
  const dialog = new h.sdk.DialogPlugin({ services: {}, plugins: {
    getPluginById: (id) => (id === "overlay" ? overlay : null)
  } }, { overlay });
  class Sample {
    html() { return '<span class="root-dialog">hi</span>'; }
  }
  dialog.add(Sample, {}, { rootRef: () => target });
  assert.equal(target.querySelector(".root-dialog") !== null, true);
  dialog.closeTop();
  assert.equal(target.querySelector(".root-dialog"), null);
  dialog.add(Sample, {}, { rootRef: { el: target } });
  assert.equal(target.querySelector(".root-dialog") !== null, true);
  dialog.closeTop();
});

test("JWC-SERVICE-001 plugin startup batches equal sequences and settles onWillStart", async () => {
  const h = createHarness({ deferApp: true });
  try {
    const sdk = h.sdk;
    const order = [];
  class Second {
    static get sequence() { return 20; }
    setup() { order.push("second:setup"); }
    onWillStart() { order.push("second:willStart"); }
  }
  class FirstA {
    static get sequence() { return 10; }
    setup() { order.push("firstA:setup"); }
    onWillStart() { return Promise.resolve().then(() => order.push("firstA:willStart")); }
  }
  class FirstB {
    static get sequence() { return 10; }
    setup() { order.push("firstB:setup"); }
    onWillStart() { order.push("firstB:willStart"); }
  }
  const manager = new sdk.PluginManager({}, {});
  await manager.startPlugins([Second, FirstA, FirstB]);
  assert.ok(order.indexOf("firstA:setup") < order.indexOf("second:setup"));
  assert.ok(order.indexOf("firstB:setup") < order.indexOf("second:setup"));
  assert.ok(order.indexOf("firstA:willStart") < order.indexOf("second:willStart"),
    "batch onWillStart must settle before the next sequence batch's onWillStart");
  assert.ok(order.indexOf("firstB:willStart") < order.indexOf("second:willStart"),
    "all plugins in the batch must settle before the next sequence batch");

  const resource = new sdk.ServicesResource();
  const descriptor = resource.add(Second, { sequence: 5, scope: "component" });
  assert.equal(descriptor.sequence, 5);
  assert.equal(descriptor.scope, "component");
    assert.equal(resource.get(Second.id || Second.name), Second);
    assert.equal(resource.plugins()[0], descriptor);
  } finally {
    await h.finishTimers();
  }
});

test("JWC-SERVICE-001 LegacyServiceStarterPlugin publishes running instances at sequence 100", async () => {
  const sdk = loadSdk();
  assert.equal(sdk.LegacyServiceStarterPlugin.sequence, 100);
  class SamplePlugin extends sdk.Plugin {
    static get id() { return "sample"; }
  }
  sdk.services.register("legacyAlias", {
    dependencies: [],
    start: () => ({ tag: "legacyAlias" })
  });
  const env = {};
  await sdk.services.start(env);
  const manager = new sdk.PluginManager(env, {});
  manager.startPlugins([SamplePlugin, sdk.LegacyServiceStarterPlugin]);
  const aliases = sdk.registry.category("services");
  assert.equal(aliases.get("sample"), manager.getPluginById("sample"),
    "legacy services category must resolve to the running plugin instance");
  assert.equal(aliases.get("legacyAlias"), env.services.legacyAlias,
    "legacy services category must publish running service container instances");
});
