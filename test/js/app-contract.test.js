"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { readAsset, SDK_ORDER, RUNTIME_ORDER } = require("./helpers");

test("Shell loads layered SDK, runtime and app in dependency order with strict CSP", () => {
  const html = readAsset("addons/web/static/index.html");
  assert.ok(html.includes("Content-Security-Policy"));
  assert.ok(html.includes('href="/web/app.css"') && html.includes('data-theme="light"'));
  for (const id of ["tabs", "notifications", "notification-open", "notification-count",
    "view-switcher", "content", "modal", "command-palette", "drawer",
    "theme-toggle", "command-open"])
    assert.ok(html.includes('id="' + id + '"'), "missing shell region: " + id);
  for (const surface of ["chrome.navbar", "chrome.app_switcher", "chrome.control_panel",
    "chrome.workspace", "chrome.dialogs", "chrome.status_bar",
    "chrome.command_palette", "chrome.drawer"])
    assert.ok(html.includes('data-shell-surface="' + surface + '"'),
      "missing shell outlet region: " + surface);
  assert.ok(html.includes('aria-modal="true"') && html.includes('aria-live="polite"'));
  assert.ok(!html.includes("<style>"), "inline styles violate the strict CSP");
  const appPos = html.indexOf("/web/app.js");
  assert.ok(appPos > 0);
  let prev = -1;
  for (const name of SDK_ORDER) {
    const pos = html.indexOf("/web/sdk/" + name + ".js");
    assert.ok(pos > prev && pos < appPos, "SDK order violation: " + name);
    prev = pos;
  }
  for (const name of RUNTIME_ORDER) {
    const pos = html.indexOf("/web/runtime/" + name + ".js");
    assert.ok(pos > prev && pos < appPos, "runtime order violation: " + name);
    prev = pos;
  }
});

test("Shell keeps addon contracts while runtime owns components and view construction", () => {
  const app = readAsset("addons/web/static/app.js");
  for (const token of ["SearchManager", "DisplayNames", "search.setSearchIR",
    "hashchange", "location.hash", "history.replaceState", "AsyncGate", "ViewStore",
    "ShellChrome", "generation",
    "/web/session", "/web/action/load", "/web/dataset/call_kw", "escapeHtml",
    "jodoo-hydration", "hydrate(", "bindHydratedDom", "dataset.ssr",
    "wasmDomain.load", "sdk.define(\"web.wasm\"", "viewBuilder", "formBuilder",
    "window.jodooSDK", "window.jodoo =", "window.jodooComponents",
    'sdk.define("web.app"', 'sdk.define("web.rpc"', 'sdk.define("web.registry"',
    'sdk.define("web.fields"', 'sdk.define("web.renderers"'])
    assert.ok(app.includes(token), "missing shell capability: " + token);
  assert.ok(!app.includes("renderTabs(") && !app.includes("renderNav(")
    && !app.includes("renderApps("), "shell chrome rendering must live in runtime");
  const store = readAsset("addons/web/static/runtime/store.js");
  const chrome = readAsset("addons/web/static/runtime/chrome.js");
  const view = readAsset("addons/web/static/runtime/view.js");
  const form = readAsset("addons/web/static/runtime/form-view.js");
  const list = readAsset("addons/web/static/runtime/list-view.js");
  assert.ok(store.includes("class Store") && store.includes("class AsyncGate")
    && store.includes("class ViewStore"), "runtime must provide composable store primitives");
  assert.ok(chrome.includes("class ShellChrome") && chrome.includes("class TabBar")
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
