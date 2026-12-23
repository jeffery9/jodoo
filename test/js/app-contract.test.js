"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { readAsset, SDK_ORDER } = require("./helpers");

test("Shell loads layered SDK in dependency order before app.js with strict CSP", () => {
  const html = readAsset("addons/web/static/index.html");
  assert.ok(html.includes("Content-Security-Policy"));
  assert.ok(html.includes('href="/web/app.css"') && html.includes('data-theme="light"'));
  for (const id of ["tabs", "notifications", "view-switcher", "content", "modal",
    "command-palette", "drawer", "theme-toggle", "command-open"])
    assert.ok(html.includes('id="' + id + '"'), "missing shell region: " + id);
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
});

test("Application consumes semantic search, layout and display names while keeping addon contracts", () => {
  const app = readAsset("addons/web/static/app.js");
  for (const token of ["SearchManager", "DisplayNames", "ArchCompiler.layout", "search.setSearchIR",
    "hashchange", "location.hash", "history.replaceState", "renderToken", "generation",
    "names.load", "read_group",
    "/web/session", "/web/action/load", "/web/dataset/call_kw", "escapeHtml",
    "jodoo-hydration", "hydrate(", "bindHydratedDom", "dataset.ssr",
    "wasmDomain.load", "sdk.define(\"web.wasm\"",
    "window.jodooSDK", "window.jodoo =", "window.jodooComponents",
    'sdk.define("web.app"', 'sdk.define("web.rpc"', 'sdk.define("web.registry"',
    'sdk.define("web.fields"', 'sdk.define("web.renderers"'])
    assert.ok(app.includes(token), "missing app capability: " + token);
});

test("Browser assets stay self-contained without external URLs or dynamic code evaluation", () => {
  for (const file of ["addons/web/static/app.js", "addons/web/static/app.css", "addons/web/static/index.html"])
    assert.ok(!/https?:\/\//.test(readAsset(file)), "external URL in " + file);
  const js = readAsset("addons/web/static/app.js");
  assert.ok(!js.includes("eval(") && !js.includes("new Function"));
});
