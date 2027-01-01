"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { readAsset, SDK_ORDER, RUNTIME_ORDER } = require("./helpers");
const { createHarness } = require("./dom-harness");

test("Shell loads layered SDK, runtime and app in dependency order with strict CSP", () => {
  const html = readAsset("addons/web/static/index.html");
  assert.ok(html.includes("Content-Security-Policy"));
  assert.ok(html.includes('href="/web/app.css"') && html.includes('data-theme="light"'));
  for (const id of ["notifications", "notification-open", "notification-count",
    "content", "modal", "command-palette", "drawer",
    "theme-toggle", "command-open"])
    assert.ok(html.includes('id="' + id + '"'), "missing shell region: " + id);
  assert.ok(!html.includes('id="view-switcher"'),
    "the view switcher must have a single host inside the control panel template");
  const templates = readAsset("addons/web/static/src/xml/web_views.xml");
  assert.ok(templates.includes('id="view-switcher"') && templates.includes('data-slot="viewSwitcher"'),
    "control panel template must provide the single view switcher host");
  assert.ok(!html.includes('id="tabs"'), "shell must not render a multi-tab strip");
  for (const surface of ["chrome.navbar", "chrome.app_switcher", "chrome.control_panel",
    "chrome.workspace", "chrome.dialogs", "chrome.status_bar",
    "chrome.command_palette", "chrome.drawer"])
    assert.ok(html.includes('data-shell-surface="' + surface + '"'),
      "missing shell outlet region: " + surface);
  assert.ok(html.includes('aria-modal="true"') && html.includes('aria-live="polite"'));
  assert.ok(!html.includes("<style>"), "inline styles violate the strict CSP");
  assert.ok(!html.includes('id="uid"') && !html.includes("uid-label"),
    "shell must not expose a uid switcher");
  const app = readAsset("addons/web/static/app.js");
  const session = readAsset("addons/web/static/sdk/session.js");
  const rpc = readAsset("addons/web/static/sdk/rpc.js");
  assert.ok(!app.includes("onUidChange") && !session.includes("setUid")
    && !rpc.includes('action: "set_uid"'),
  "client must not provide any uid switching path");
  assert.ok(html.includes('id="user-avatar-image"') && html.includes('id="user-avatar-initial"')
    && html.includes('id="user-menu-avatar"'), "shell must provide avatar image and initial fallback");
  assert.ok(app.includes("function safeAvatarSrc("),
    "client must validate avatar image sources before rendering");
  const css = readAsset("addons/web/static/app.css");
  assert.ok(css.includes("body.o_home_menu .o_main_navbar #apps-toggle{display:none}"),
    "home must hide the grid app switcher; it is shown only inside a concrete app");
  assert.ok(css.includes("--glass-bg:") && css.includes("--glass-blur:")
    && css.includes("backdrop-filter:blur(var(--glass-blur))"),
  "frosted glass must be token-driven and applied to home cards and overlays");
  assert.ok(css.includes("--radius-pill:") && css.includes("--ease:")
    && css.includes("prefers-reduced-motion:reduce") && css.includes("@keyframes surface-in"),
  "premium surface polish must use motion-safe rounded and animated tokens");
  assert.ok(css.includes("--scrollbar:") && css.includes("::-webkit-scrollbar-thumb")
    && css.includes("::selection") && css.includes("#apps .card:nth-child(2)"),
  "premium polish must include refined scrollbars, selection and staggered home cards");
  const webViews = readAsset("addons/web/data/web_views.xml");
  assert.ok(webViews.includes('id="menu_applications"')
    && webViews.includes('ref=".action_apps"')
    && webViews.includes('button name="button_immediate_install"')
    && webViews.includes('button name="button_immediate_uninstall"'),
  "Applications top-level menu must expose the addon catalog with enable and disable buttons");
  const appPos = html.indexOf("/web/app.js");
  assert.ok(appPos > 0);
  const sdkEntry = html.indexOf('<script type="module" src="/web/sdk/index.js"></script>');
  const runtimeEntry = html.indexOf('<script type="module" src="/web/runtime/index.js"></script>');
  assert.ok(sdkEntry > 0 && runtimeEntry > sdkEntry && runtimeEntry < appPos,
    "shell must load the SDK entry before the runtime entry and both before app.js");
  const runtimeIndex = readAsset("addons/web/static/runtime/index.js");
  const imported = [...runtimeIndex.matchAll(/^import "\.\/([^"]+)\.js";$/gm)]
    .map(m => m[1]);
  assert.deepEqual(imported, RUNTIME_ORDER.filter(n => n !== "index"),
    "runtime module entry must statically import every runtime module in order");
});

test("Shell keeps addon contracts while runtime owns components and view construction", () => {
  const app = readAsset("addons/web/static/app.js");
  for (const token of ["SearchModel", "DisplayNames", "search.setSearchIR",
    "history.replaceState", "AsyncGate", "ViewStore",
    "ShellChrome", "generation", "new runtime.ShellUi(",
    "session.load", "client.callKw", "new sdk.ORMManager(", "escapeHtml",
    "jodoo-hydration", "hydrate(", "bindHydratedDom",
    "wasmDomain.load", "sdk.define(\"web.wasm\"", "viewBuilder", "formBuilder",
    "import * as sdk from \"./sdk/index.js\"", "import \"./runtime/index.js\"",
    "window.jodoo =", "window.jodooComponents",
    'sdk.define("web.app"', 'sdk.define("web.rpc"', 'sdk.define("web.registry"',
    'sdk.define("web.fields"', 'sdk.define("web.renderers"'])
    assert.ok(app.includes(token), "missing composition root capability: " + token);
  assert.ok(!app.includes("renderTabs(") && !app.includes("renderNav(")
    && !app.includes("renderApps(") && !app.includes("addEventListener(\"keydown\""),
    "shell chrome and DOM bindings must live in runtime");
  const runtimeShell = readAsset("addons/web/static/runtime/shell.js");
  for (const token of ["class ShellUi", "hashchange", "location", "searchTimer",
    "setTimeout", "showNotifications", "registerShellCommands", "bindHydratedDom",
    "dataset.ssr", "/web/profile", "theme.toggle", "palette.toggle", "drawer.open",
    "empty-state"])
    assert.ok(runtimeShell.includes(token), "missing runtime shell UI: " + token);
  const store = readAsset("addons/web/static/runtime/store.js");
  const chrome = readAsset("addons/web/static/runtime/chrome.js");
  const view = readAsset("addons/web/static/runtime/view.js");
  const form = readAsset("addons/web/static/runtime/form-view.js");
  const list = readAsset("addons/web/static/runtime/list-view.js");
  assert.ok(store.includes("class Store") && store.includes("class AsyncGate")
    && store.includes("class ViewStore"), "runtime must provide composable store primitives");
  assert.ok(chrome.includes("class ShellChrome") && chrome.includes("class MenuNav")
    && chrome.includes("delegate("), "runtime must own composable shell chrome");
  assert.ok(view.includes("renderToken") && view.includes("gate"),
    "runtime must own async generation tokens");
  assert.ok(view.includes("sdk.ArchCompiler.compile") && view.includes("class ViewBuilder")
    && view.includes("class Controller") && view.includes("class View")
    && view.includes("class WithSearch"), "runtime must build views from semantic IR");
  assert.ok(form.includes("ArchCompiler.layout") && form.includes("onchange.run")
    && form.includes("runtime.widgets.html"), "form component must use runtime widgets");
  assert.ok(list.includes("readGroup") && list.includes("exportCsv"),
    "list component must support grouping and CSV export");
});

test("Semantic SDK consumes browser DOM facilities only through runtime injection", () => {
  const browserGlobals = /\bDOMParser\b|\blocalStorage\b|\bsessionStorage\b|document\.(getElementById|createElement|documentElement|activeElement|querySelector)/;
  for (const name of SDK_ORDER) {
    const code = readAsset("addons/web/static/sdk/" + name + ".js")
      .replace(/\/\*[\s\S]*?\*\//g, "").replace(/^\s*\/\/.*$/gm, "");
    assert.ok(!browserGlobals.test(code),
      "SDK must not access browser globals directly: " + name);
  }
  const arch = readAsset("addons/web/static/sdk/arch.js");
  assert.ok(arch.includes("setParser"), "ArchCompiler must accept an injected XML parser");
  const session = readAsset("addons/web/static/sdk/session.js");
  assert.ok(session.includes("setStorage") && session.includes("this.storage"),
    "SessionManager must accept injected storage");
  const runtime = readAsset("addons/web/static/runtime/index.js");
  assert.ok(runtime.includes("ArchCompiler.setParser") && runtime.includes("SessionManager.setStorage"),
    "runtime must inject DOM facilities into the SDK");
});

test("Browser assets stay self-contained without external URLs or dynamic code evaluation", () => {
  const files = ["addons/web/static/app.js", "addons/web/static/app.css",
    "addons/web/static/index.html"].concat(
      RUNTIME_ORDER.map((name) => "addons/web/static/runtime/" + name + ".js"));
  for (const file of files)
    assert.ok(!/https?:\/\//.test(readAsset(file)), "external URL in " + file);
  for (const file of files.filter((f) => f.endsWith(".js"))) {
    const js = readAsset(file);
    assert.ok(!js.includes("eval(") && !js.includes("new Function"),
      "dynamic code evaluation in " + file);
  }
});

test("Strict CSP forbids inline execution and untrusted origins", () => {
  const html = readAsset("addons/web/static/index.html");
  const meta = html.match(/<meta http-equiv="Content-Security-Policy" content="([^"]+)"/);
  assert.ok(meta, "shell must declare a CSP meta tag");
  const csp = meta[1];
  for (const directive of ["default-src 'self'", "script-src 'self'",
    "style-src 'self'", "connect-src 'self'"])
    assert.ok(csp.includes(directive), "missing CSP directive: " + directive);
  assert.ok(!csp.includes("unsafe-inline") && !csp.includes("unsafe-eval"));
  assert.ok(!csp.includes("*") && !csp.includes("http:") && !csp.includes("https:"));
});

test("escapeHtml neutralises markup payloads and fallback links reject dangerous protocols", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const payload = "</script><img src=x onerror=alert(1)>&\"'";
  const escaped = runtime.escapeHtml(payload);
  assert.ok(!escaped.includes("<") && !escaped.includes(">"));
  assert.ok(escaped.includes("&lt;/script&gt;") && escaped.includes("&quot;")
    && escaped.includes("&#39;") && escaped.includes("&amp;"));
  const notice = runtime.fallbackNoticeHtml("chrome.navbar", payload, "javascript:alert(1)");
  assert.ok(notice.includes("&lt;script&gt;") || notice.includes("&lt;/script&gt;"));
  assert.ok(!notice.includes("javascript:"), "fallback link must reject javascript: URLs");
  assert.ok(!notice.includes("<img"), "fallback reason must be escaped text");
  const safeNotice = runtime.fallbackNoticeHtml("chrome.navbar", "missing", "/web");
  assert.ok(safeNotice.includes('href="/web"'), "relative fallback handoff links stay allowed");
});

test("widgets and map-view escape hostile values when loaded without component.js", () => {
  const sandbox = { window: {} };
  const registered = Object.create(null);
  const registry = {
    add(name, widget) { registered[name] = widget; },
    find(type) { return registered[type] || null; },
    get(name) { return registered[name] || null; }
  };
  sandbox.window.jodooRuntime = {
    widgetRegistry: registry,
    fieldComponentRegistry: registry,
    formatterRegistry: { add() {}, find() { return null; } },
    viewRegistry: { add() {} },
    ViewComponent: class {}
  };
  sandbox.globalThis = sandbox;
  sandbox.jodooRuntime = sandbox.window.jodooRuntime;
  sandbox.window.globalThis = sandbox;
  vm.createContext(sandbox);
  const root = path.resolve(__dirname, "../..");
  const { stripEsmSyntax } = require("./helpers");
  for (const name of ["fields", "widgets", "map-view"])
    vm.runInContext("{" + stripEsmSyntax(
      fs.readFileSync(path.join(root, "addons/web/static/runtime", name + ".js"), "utf8"),
      "runtime") + "\n}", sandbox, { filename: name + ".js" });
  const payload = '"><img src=x onerror=alert(1)>';
  const charHtml = sandbox.window.jodooRuntime.widgets.html("name", { type: "char" }, payload);
  const geoHtml = registered.geometry.html("loc", {}, payload);
  for (const html of [charHtml, geoHtml]) {
    assert.ok(!html.includes("<img") && !html.includes('"><img') && !html.includes("<script"));
    assert.ok(html.includes("&lt;img") && html.includes("&quot;"));
  }
});

test("SDK, runtime and app sources are native ES modules loaded through one entry per layer", () => {
  const root = path.resolve(__dirname, "../..");
  const sdkDir = path.join(root, "addons/web/static/sdk");
  for (const name of SDK_ORDER) {
    const src = fs.readFileSync(path.join(sdkDir, name + ".js"), "utf8");
    assert.ok(!src.startsWith("(function ()"), name + " must not be an IIFE");
    assert.ok(/^import |^const sdk = \{\};/m.test(src), name + " must use explicit ES module imports");
    assert.ok(/^export \{/m.test(src), name + " must declare named exports");
    assert.ok(src.includes("globalThis.jodooSDK"), name + " must publish the compatibility facade");
  }
  const entry = fs.readFileSync(path.join(sdkDir, "index.js"), "utf8");
  assert.equal([...entry.matchAll(/^export \* from/gm)].length, SDK_ORDER.length,
    "the module entry must re-export every SDK module");
  const runtimeDir = path.join(root, "addons/web/static/runtime");
  for (const name of RUNTIME_ORDER) {
    const src = fs.readFileSync(path.join(runtimeDir, name + ".js"), "utf8");
    assert.ok(!src.startsWith("(function ()"), name + " must not be an IIFE");
    assert.ok(/^import |^const runtime = globalThis\.jodooRuntime/m.test(src),
      name + " must be an explicit ES module");
    assert.ok(/^export \{/m.test(src), name + " must declare exports");
    assert.ok(src.includes("globalThis.jodooRuntime"),
      name + " must publish the compatibility facade");
  }
  const app = readAsset("addons/web/static/app.js");
  assert.ok(!app.startsWith("(function ()") && app.includes("import * as sdk from \"./sdk/index.js\"")
    && app.includes("import \"./runtime/index.js\"") && app.includes("export {};"),
  "app.js must be the native ES module composition root");
  const html = readAsset("addons/web/static/index.html");
  for (const entryPath of ["/web/sdk/index.js", "/web/runtime/index.js", "/web/app.js"])
    assert.ok(html.includes('<script type="module" src="' + entryPath + '"></script>'),
      "shell must load " + entryPath + " as a module script");
});

test("JWC-SURF-002 composition root and SearchView bind canonical SearchModel", () => {
  const searchSdk = readAsset("addons/web/static/sdk/search.js");
  assert.ok(searchSdk.includes("class SearchModel {"),
    "canonical SearchModel must own search semantics");
  assert.ok(searchSdk.includes("class SearchManager extends SearchModel"),
    "legacy SearchManager must be a compatibility facade over SearchModel");
  const app = readAsset("addons/web/static/app.js");
  assert.ok(app.includes("new sdk.SearchModel("),
    "app.js must instantiate the canonical SearchModel");
  assert.equal(app.includes("new sdk.SearchManager("), false,
    "app.js must not bind the legacy SearchManager constructor");
  const searchView = readAsset("addons/web/static/runtime/search-view.js");
  assert.ok(searchView.includes("static get modelClass() { return sdk.SearchModel; }"),
    "SearchView must declare the canonical SearchModel binding");
  const actionContainer = readAsset("addons/web/static/runtime/action-container.js");
  assert.ok(actionContainer.includes("search.loadIrFilters(irFilters)"),
    "action container must load ACL-scoped ir.filters from the backend view descriptor");
});

test("JWC-VIEW-003/004 composition root configures disk cache and propagates embedded view options", () => {
  const app = readAsset("addons/web/static/app.js");
  assert.ok(app.includes("sdk.rpc.setCache(new sdk.RPCCache({ storage: \"indexedDB\" }))"),
    "composition root must configure the disk RPC cache for get_views");
  for (const token of ["embedded_action_id", "embedded_parent_res_id", "state.embeddedActionId"])
    assert.ok(app.includes(token), "JWC-VIEW-004 app option missing: " + token);
  const actionContainer = readAsset("addons/web/static/runtime/action-container.js");
  assert.ok(actionContainer.includes("dataset.loadViews(model, requested, viewOptions)"),
    "action container must propagate view load options to the dataset");
  const rpc = readAsset("addons/web/static/sdk/rpc.js");
  for (const token of ["UPDATE_METHODS", "isViewCacheMutation(payload)",
    "{ cache: { type: \"disk\" } }", "view_id"])
    assert.ok(rpc.includes(token), "JWC-VIEW-003/004 rpc contract missing: " + token);
});

test("JWC-MENU-003 composition root wires IndexedDB menu cache, change events and selection side effects", () => {
  const app = readAsset("addons/web/static/app.js");
  for (const token of ["registryHash: session.registryHash", "debugMode: debugMode",
    "sessionStorage:", "bus.on(\"MENUS:APP-CHANGED\"", "onActionReady",
    "get loadMenusPromise()"])
    assert.ok(app.includes(token), "JWC-MENU-003 app wiring missing: " + token);
  const menu = readAsset("addons/web/static/runtime/menu.js");
  for (const token of ["indexedDB.open(\"webclient_menu\"", "objectStoreNames.contains(\"menu\")",
    "JSON.stringify({ debug: Boolean(active) })", "loadMenusPromise", "this._background",
    "MENUS:APP-CHANGED", "clearBreadcrumbs: true", "sessionStorage.setItem(\"menu_id\"",
    "getMenuAsTree()", "reload(options)"])
    assert.ok(menu.includes(token), "JWC-MENU-003 menu contract missing: " + token);
});

test("JWC-VIEW-002 composition root injects lazy bundle, dark scheme and dialog size hooks", () => {
  const app = readAsset("addons/web/static/app.js");
  for (const token of ["env.isDarkTheme", "env.setDialogSize", "env.loadLazyBundle",
    "\"/web/assets/\" + encodeURIComponent(bundle)", "runtime.safeCompiledPath"])
    assert.ok(app.includes(token), "JWC-VIEW-002 app hook missing: " + token);
});
