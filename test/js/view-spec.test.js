"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");

function baseProps(overrides) {
  return Object.assign({
    resModel: "todo.task",
    type: "form",
    arch: '<form><field name="name"/></form>',
    fields: { name: { name: "name", type: "char", string: "Task" } }
  }, overrides || {});
}

test("OWS WCR-VIEW-001 View validates the four prop requirements at setup", () => {
  const h = createHarness({ deferApp: true });
  const { View } = h.sandbox.jodooRuntime;
  assert.equal(typeof View, "function");
  assert.throws(() => new View(Object.assign({}, baseProps(), { resModel: "" }), {}), /resModel/);
  assert.throws(() => new View(Object.assign({}, baseProps(), { type: "" }), {}), /type/);
  assert.throws(() => new View(Object.assign({}, baseProps(), { fields: undefined }), {}), /arch and fields/);
  assert.throws(() => new View(Object.assign({}, baseProps(), { arch: undefined }), {}), /arch and fields/);
  assert.throws(() => new View(baseProps({ searchViewArch: "<search/>" }), {}),
    /searchViewArch and searchViewFields/);
  assert.throws(() => new View(baseProps({ searchViewFields: {} }), {}),
    /searchViewArch and searchViewFields/);
  const ok = new View(baseProps({
    searchViewArch: "<search/>", searchViewFields: { name: { name: "name", type: "char" } }
  }), {});
  assert.equal(ok.props.resModel, "todo.task");
});

test("OWS WCR-VIEW-002 WCR-VIEW-003 View loads in willStart and reloads only on arch, type or resModel changes", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const calls = [];
  const original = runtime.View.prototype.loadView;
  runtime.View.prototype.loadView = function (props) {
    calls.push(props);
    return original.call(this, props);
  };
  try {
    const props = baseProps();
    const view = new runtime.View(props, {});
    assert.equal(calls.length, 0, "setup must not load the view");
    await view.willStart();
    assert.equal(calls.length, 1, "initial load must happen in willStart");
    assert.equal(view.descr && view.descr.type, "form");

    await view.updateProps(Object.assign({}, props, {
      searchViewArch: "<search/>",
      searchViewFields: { name: { name: "name", type: "char" } },
      context: { lang: "en_US" },
      domain: [["id", ">", 0]]
    }));
    assert.equal(calls.length, 1, "search keys must not trigger loadView");
    await view.updateProps(Object.assign({}, props,
      { arch: '<form><field name="name"/><field name="state"/></form>' }));
    assert.equal(calls.length, 2, "arch change must reload");
    await view.updateProps(Object.assign({}, props, { type: "list" }));
    assert.equal(calls.length, 3, "type change must reload");
    await view.updateProps(Object.assign({}, props, { resModel: "res.partner" }));
    assert.equal(calls.length, 4, "resModel change must reload");
  } finally {
    runtime.View.prototype.loadView = original;
  }
});

test("OWS WCR-VIEW-004 WCR-VIEW-005 WCR-VIEW-006 View resolves js_class descriptions, descr.props, descr.Controller and fixed WithSearch", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  assert.ok(sdk.registry.category("views"));
  assert.equal(runtime.WithSearch.viewType, "with-search");
  assert.equal(typeof runtime.Controller, "function");
  assert.equal(typeof runtime.Renderer, "function");
  assert.equal(typeof runtime.ArchParser, "function");

  class CustomController extends runtime.Controller {
    static get viewType() { return "custom"; }
    html() { return '<div class="custom-controller">' + String(this.props.viaHook) + "</div>"; }
  }
  class CustomParser extends runtime.ArchParser {
    parse(arch) { return { root: "custom", arch: arch }; }
  }
  const descr = {
    type: "custom",
    js_class: "custom.widget",
    Controller: CustomController,
    ArchParser: CustomParser,
    props(viewProps, description, config) {
      return Object.assign({}, viewProps, {
        viaHook: "hook:" + description.js_class + ":" + String(config && config.tag)
      });
    }
  };
  runtime.registerViewDescription("custom.widget", descr, { sequence: 15 });
  assert.equal(sdk.registry.category("views").get("custom.widget"), descr);
  assert.equal(sdk.registry.category("views").get("custom"), descr);

  const props = baseProps({
    type: "custom",
    js_class: "custom.widget",
    arch: '<form js_class="custom.widget"><field name="name"/></form>'
  });
  const view = new runtime.View(props, { tag: "cfg" });
  await view.willStart();
  assert.equal(view.controller instanceof CustomController, true,
    "Controller must come from the view descriptor");
  assert.equal(view.withSearch instanceof runtime.WithSearch, true,
    "search layer must be composed through fixed WithSearch");
  assert.equal(view.controller.props.viaHook, "hook:custom.widget:cfg");
  view.mount(h.byId("content"));
  assert.equal(h.byId("content").textContent.includes("hook:custom.widget:cfg"), true);
  view.unmount();
  assert.equal(h.byId("content").textContent.includes("hook:custom.widget:cfg"), false);

  // Stable patch targets: patching the identity classes must modify the rendered stack.
  const unpatch = sdk.patch(runtime.WithSearch.prototype, {
    html() { return '<div class="patched-with-search" data-slot="controller"></div>'; }
  });
  view.mount(h.byId("content"));
  assert.equal(h.byId("content").querySelector(".patched-with-search") !== null, true);
  view.unmount();
  unpatch();
});

test("OWS WCR-VIEW-006 ViewBuilder mounts through the canonical View / WithSearch stack", async () => {
  const h = createHarness({ handlers: require("./mocks").mockBackend() });
  await h.settle();
  h.openApp();
  await h.settle();
  const current = h.app.viewBuilder.current();
  assert.equal(current !== null, true);
  assert.equal(current instanceof h.sandbox.jodooRuntime.Controller, true);
  assert.equal(h.byId("content").querySelector(".o_with_search") !== null, true);
});

test("OWS §13.1 view data contracts expose view_info, descriptor models, view_description and formatters", async () => {
  const backend = require("./mocks").mockBackend();
  backend["/web/session"] = Object.assign({}, backend["/web/session"], {
    view_info: { form: {}, list: {}, search: {}, kanban: {} }
  });
  backend["/web/dataset/load_views"] = Object.assign({}, backend["/web/dataset/load_views"], {
    models: { "todo.task": { fields: backend["/web/dataset/load_views"].fields } }
  });
  const h = createHarness({ deferApp: true, handlers: backend });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;

  const sess = await h.sandbox.fetch("/web/session?uid=1").then((r) => r.json());
  assert.ok(sess.view_info && sess.view_info.form && sess.view_info.list);
  assert.equal(sess.view_info.qweb, undefined);

  const description = runtime.normalizeViewDescription({
    views: { search: { arch: "<search/>", toolbar: { action: [] } } },
    fields: { name: { name: "name", type: "char" } },
    filters: [{ name: "active", string: "Active" }]
  });
  assert.ok(description.fields.name);
  assert.ok(description.relatedModels);
  assert.ok(description.views.search.actionMenus && description.views.search.actionMenus.action);
  assert.ok(Array.isArray(description.views.search.irFilters));

  const formatters = sdk.registry.category("formatters");
  for (const key of ["binary", "boolean", "char", "date", "datetime", "float", "float_factor",
    "float_time", "html", "integer", "json", "many2one", "many2one_reference", "one2many",
    "many2many", "monetary", "percentage", "properties", "properties_definition",
    "reference", "selection", "text"])
    assert.equal(formatters.contains(key), true, "missing formatter: " + key);
  for (const fn of ["formatBinary", "formatBoolean", "formatChar", "formatDate",
    "formatDateTime", "formatFloat", "formatFloatFactor", "formatDuration", "formatFloatTime",
    "formatInteger", "formatMany2one", "formatX2many", "formatMonetary", "formatPercentage",
    "formatReference", "formatMany2oneReference", "formatSelection", "formatText",
    "formatHtml", "formatJson"])
    assert.equal(typeof runtime.formatters[fn], "function", "missing formatter export: " + fn);
});

test("View buttons dispatch type=action through openAction and type=url through safe navigation", () => {
  const h = createHarness({ deferApp: true });
  const { Controller } = h.sandbox.jodooRuntime;
  const opened = [];
  const c = new Controller({ openAction: (act, ids) => opened.push([act, ids]) }, {});
  const urlButton = c.buttonElement({ type: "url", name: "docs", url: "https://example.com/docs",
    string: "Docs", target: "_blank" }, 7);
  assert.equal(urlButton.getAttribute("data-action"), "url-button");
  assert.equal(urlButton.getAttribute("data-url"), "https://example.com/docs");
  assert.equal(urlButton.getAttribute("data-ids"), "[7]");
  assert.equal(urlButton.textContent, "Docs");
  assert.equal(c.buttonElement({ type: "url", name: "bad", url: "javascript:alert(1)",
    string: "Bad" }, 7), null);
  const actionButton = c.buttonElement({ type: "action", name: "base.act", action: "base.act",
    string: "Go" }, 7);
  assert.equal(actionButton.getAttribute("data-button-type"), "action");
  assert.equal(actionButton.getAttribute("data-button-action"), "base.act");
  const hostile = c.buttonElement({ type: "object", name: '"><img src=x>',
    string: "<script>x</script>", cls: 'x" onclick="alert(1)' }, 1);
  assert.equal(hostile.querySelector("img"), null);
  assert.equal(hostile.querySelector("script"), null);
  assert.equal(hostile.textContent, "<script>x</script>");
  assert.equal(hostile.getAttribute("data-object-button"), '"><img src=x>');
  c.invokeObjectButton({ hasAttribute: () => true, dataset: { objectButton: "base.act",
    buttonType: "action", buttonAction: "base.act", ids: "[7]" } }, []);
  assert.equal(opened.length, 1);
  assert.equal(opened[0][0], "base.act");
  assert.deepEqual(Array.from(opened[0][1]), [7]);
  const notifications = [];
  c.notify = (msg) => notifications.push(msg);
  c.invokeUrlButton({ dataset: { url: "javascript:alert(1)" } });
  assert.equal(notifications.length, 1);
});
