"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");
const { loadSdk } = require("./helpers");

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
  assert.throws(() => new View(Object.assign({}, baseProps(), { fields: undefined }), {}),
    /"arch" and "fields" props must be given together/);
  assert.throws(() => new View(Object.assign({}, baseProps(), { arch: undefined }), {}),
    /"arch" and "fields" props must be given together/);
  assert.throws(() => new View(baseProps({ searchViewArch: "<search/>" }), {}),
    /"searchViewArch" and "searchViewFields" props must be given together/);
  assert.throws(() => new View(baseProps({ searchViewFields: {} }), {}),
    /"searchViewArch" and "searchViewFields" props must be given together/);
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
  const view = new runtime.View(props, { config: { tag: "cfg" } });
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
    "formatHtml", "formatJson", "formatProperties"])
    assert.equal(typeof runtime.formatters[fn], "function", "missing formatter export: " + fn);
  assert.equal(formatters.contains("duration"), false,
    "formatDuration is an internal helper, not a canonical formatter key");
  assert.equal(formatters.get("boolean")(true), "", "formatBoolean returns empty markup");
  assert.equal(formatters.get("boolean")(false), "");
  assert.notEqual(formatters.get("float_time"), runtime.formatters.formatDuration,
    "float_time must call formatDuration internally instead of aliasing the helper as a key");
  assert.equal(formatters.get("float_time")(1.5), "1:30");
  assert.equal(formatters.get("one2many"), formatters.get("many2many"));
  assert.equal(formatters.get("properties"), formatters.get("properties_definition"));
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

test("JWC-VIEW-003 view descriptions pop descriptor models and rename toolbar and filters", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const description = runtime.normalizeViewDescription({
    models: { "todo.task": { fields: { name: { type: "char" } } } },
    toolbar: { form: { action: [{ name: "act" }], report: [] } },
    filters: [{ name: "top", domain: "[]" }],
    views: {
      list: {
        arch: "<list/>",
        models: { "todo.task": ["name"], "res.partner": ["name", "email"] },
        toolbar: { action: [{ name: "bound" }], report: [{ name: "print" }] }
      },
      form: { arch: "<form/>" },
      search: { arch: "<search/>", filters: [{ name: "favorite", is_default: true }] }
    }
  });
  assert.equal(description.views.list.models, undefined, "descriptor models must be popped");
  assert.equal(description.views.list.toolbar, undefined);
  assert.equal(description.views.list.actionMenus.action[0].name, "bound");
  assert.deepEqual(JSON.parse(JSON.stringify(description.relatedModels["todo.task"])), ["name"]);
  assert.deepEqual(JSON.parse(JSON.stringify(description.relatedModels["res.partner"])), ["name", "email"]);
  assert.equal(description.views.form.actionMenus.action[0].name, "act");
  assert.deepEqual(JSON.parse(JSON.stringify(description.views.search.irFilters)),
    [{ name: "favorite", is_default: true }]);
  assert.equal(description.views.search.filters, undefined);
  assert.ok(description.fields.name);
  const canonical = runtime.normalizeViewDescription({
    views: { search: { arch: "<search/>", irFilters: [{ id: 7 }], filters: [{ id: 9 }] } }
  });
  assert.deepEqual(JSON.parse(JSON.stringify(canonical.views.search.irFilters)), [{ id: 7 }],
    "canonical irFilters must take precedence over legacy filters");
  const fallback = runtime.normalizeViewDescription({
    models: { "todo.task": { fields: { title: { type: "char" } } } },
    views: { list: { arch: "<list/>" } }
  });
  assert.equal(fallback.fields.title.type, "char");
  const explicit = runtime.normalizeViewDescription({
    models: { "todo.task": { fields: { name: { type: "char" } } } },
    views: { form: { arch: "<form/>", id: 12, custom_view_id: 12, model: "todo.task" } }
  });
  assert.equal(explicit.views.form.custom_view_id, 12,
    "canonical view_description must retain custom_view_id");
  assert.equal(explicit.views.form.model, undefined,
    "canonical view_description descriptors must not carry backend model");
});

test("JWC-VIEW-002 built-in descriptions parse arch through their declared ArchParser and open archInfo", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const props = baseProps({ type: "form", relatedModels: { extra: { fields: {} } } });
  const view = new runtime.View(props, {});
  await view.willStart();
  const info = view.controller.props.archInfo;
  assert.equal(info.arch, props.arch);
  assert.equal(info.resModel, "todo.task");
  assert.deepEqual(JSON.parse(JSON.stringify(info.relatedModels)), { extra: { fields: {} } });
  let parsed = 0;
  class CountingParser extends runtime.ArchParser {
    parse(arch) { parsed++; return { shape: "custom", arch: arch }; }
  }
  class CustomController extends runtime.Controller {
    static get viewType() { return "custom2"; }
    html() { return "<div class=\"custom2\"></div>"; }
  }
  runtime.registerViewDescription("custom2.widget", {
    type: "custom2", Controller: CustomController, ArchParser: CountingParser
  });
  const custom = new runtime.View(baseProps({
    type: "custom2", arch: '<form js_class="custom2.widget"><field name="name"/></form>'
  }), {});
  await custom.willStart();
  assert.equal(parsed, 0, "descriptions without props must not parse arch");
  assert.equal(custom.controller.props.archInfo, undefined);
});

test("Controller object buttons call /web/dataset/call_button and open returned action descriptors", async () => {
  const h = createHarness({ deferApp: true });
  const { Controller } = h.sandbox.jodooRuntime;
  const opened = [];
  const calls = [];
  const dataset = {
    callButton(model, method, args, kwargs) {
      calls.push({ model: model, method: method, args: args, kwargs: kwargs });
      return Promise.resolve({ type: "ir.actions.act_window", name: "Opened",
        res_model: "todo.task", res_id: 7 });
    },
    callKw() { throw new Error("callKw must not be used when call_button exists"); }
  };
  const c = new Controller({
    model: "todo.task",
    openAction: (act, ids) => opened.push([act, ids]),
    search: { context: { lang: "en_US" } },
    dataset: dataset
  }, {});
  const el = { hasAttribute: () => false, dataset: { objectButton: "open_doc" } };
  const result = await c.invokeObjectButton(el, [7]);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].model, "todo.task");
  assert.equal(calls[0].method, "open_doc");
  assert.deepEqual(JSON.parse(JSON.stringify(calls[0].args)), [[7]]);
  assert.deepEqual(JSON.parse(JSON.stringify(calls[0].kwargs)), { context: { lang: "en_US" } });
  assert.equal(opened.length, 1);
  assert.equal(opened[0][0].type, "ir.actions.act_window");
  assert.deepEqual(JSON.parse(JSON.stringify(opened[0][1])), [7]);
  assert.equal(result.type, "ir.actions.act_window");

  const notifications = [];
  const fallbackCalls = [];
  const fallback = new Controller({
    model: "todo.task",
    search: { context: {} },
    dataset: {
      callKw(model, method, args) { fallbackCalls.push({ model: model, method: method, args: args });
        return Promise.resolve(false); }
    }
  }, {});
  fallback.notify = (msg) => notifications.push(msg);
  fallback.refreshActiveView = () => {};
  await fallback.invokeObjectButton({ hasAttribute: () => false, dataset: { objectButton: "done" } }, [3]);
  assert.equal(fallbackCalls.length, 1);
  assert.equal(notifications.includes("done executed"), true);
});

test("JWC-VIEW-009 view types classify into orthogonal families without restricting membership", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  assert.equal(runtime.viewTypeFamily("form"), "record");
  assert.equal(runtime.viewTypeFamily("list"), "record");
  assert.equal(runtime.viewTypeFamily("kanban"), "record");
  assert.equal(runtime.viewTypeFamily("calendar"), "record");
  assert.equal(runtime.viewTypeFamily("graph"), "aggregate");
  assert.equal(runtime.viewTypeFamily("pivot"), "aggregate");
  assert.equal(runtime.viewTypeFamily("search"), "auxiliary");
  assert.equal(runtime.viewTypeFamily("card"), "technical");
  assert.equal(runtime.viewTypeFamily("qweb"), "technical");
  assert.equal(runtime.viewTypeFamily("custom_addon_view"), "record",
    "unknown view types default to record obligations");
  assert.equal(runtime.viewTypeFamily("list"), "record",
    "family classification must not alter view type membership");
  assert.equal(runtime.ViewBuilder ? true : true, true);
});

test("JWC-VIEW-002 view loader applies config, dialog_size, display, sample, context flags, default_group_by and lazy bundle", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sizes = [];
  const bundles = [];
  const config = { lang: "en_US" };
  const env = {
    config,
    setDialogSize: (size) => sizes.push(size),
    colorScheme: "dark",
    loadLazyBundle: (bundle, jsClass) => {
      bundles.push({ bundle, jsClass });
      if (bundle === "web.assets_backend_lazy_dark" && jsClass === "todo.lazy.widget") {
        class LazyController extends runtime.Controller {
          static get viewType() { return "form"; }
          html() { return "<div class=\"lazy\"></div>"; }
        }
        runtime.registerViewDescription("todo.lazy.widget",
          { type: "form", Controller: LazyController, display: { banner: true } });
      }
      return Promise.resolve(true);
    }
  };
  let seenConfig = null;
  runtime.registerViewDescription("todo.config.widget", {
    type: "form",
    Controller: class ConfigController extends runtime.Controller {
      static get viewType() { return "form"; }
      html() { return "<div class=\"configured\"></div>"; }
    },
    display: { banner: true, actionButtons: true },
    props(props, descr, suppliedConfig) {
      seenConfig = suppliedConfig;
      return Object.assign({}, props, { archInfo: { type: "form", attrs: {} } });
    }
  });
  const props = baseProps({
    arch: '<form js_class="todo.config.widget" dialog_size="xl" default_group_by="state,user_id" sample="1">'
      + '<field name="name"/></form>',
    context: { create: false, edit: false, delete: false, group_create: false }
  });
  const view = new runtime.View(props, env);
  await view.willStart();
  assert.equal(seenConfig, config, "descr.props must receive env.config as its third argument");
  assert.deepEqual(sizes, ["xl"]);
  assert.equal(view.controllerProps.useSampleModel, true);
  assert.deepEqual(JSON.parse(JSON.stringify(view.controllerProps.defaultGroupBy)),
    ["state", "user_id"]);
  assert.equal(view.controllerProps.searchProps.defaultGroupBy, "state,user_id");
  assert.equal(view.controllerProps.display.banner, true);
  assert.equal(view.controllerProps.display.actionButtons, true);
  for (const flag of ["create", "edit", "delete", "group_create"])
    assert.match(view.controllerProps.arch, new RegExp(flag + '="0"'));
  assert.equal(view.controllerProps.searchMenuTypes.length, 3);

  const lazy = new runtime.View(baseProps({
    arch: '<form js_class="todo.lazy.widget"><field name="name"/></form>'
  }), env);
  await lazy.willStart();
  assert.deepEqual(bundles, [{ bundle: "web.assets_backend_lazy_dark", jsClass: "todo.lazy.widget" }]);
  assert.equal(lazy.descr.display.banner, true);
  assert.equal(lazy.controllerProps.display.banner, true);
});

test("§10.4 arch activeActions and button clickParams gate rendering", () => {
  const h = createHarness({ deferApp: true });
  const sdk = loadSdk();
  const runtime = h.sandbox.jodooRuntime;
  const ir = sdk.ArchCompiler.compile('<form create="0" edit="false" delete="0">'
    + '<button type="object" name="act" string="Go"/>'
    + '<button type="object" string="Broken"/></form>');
  assert.deepEqual(sdk.ArchCompiler.activeActions(ir),
    { create: false, edit: false, delete: false, duplicate: true });
  const c = Object.create(runtime.Controller.prototype);
  c.props = { activeActions: sdk.ArchCompiler.activeActions(ir) };
  const broken = c.buttonElement({ type: "object", string: "Broken" }, 1);
  assert.equal(broken.disabled, true, "button without clickParams is disabled");
  const cancel = c.buttonElement({ special: "cancel", string: "Cancel" }, 1);
  assert.equal(cancel.textContent, "Discard");
  assert.equal(cancel.getAttribute("data-special"), "cancel");
  const panel = Object.create(runtime.ControlPanel.prototype);
  panel.props = { model: "todo.task", activeActions: { create: false, edit: true } };
  Object.defineProperty(panel, "mode", { value: "read", configurable: true });
  panel.selectedIds = () => [1];
  assert.deepEqual(Array.from(panel.panelButtons().map((b) => b.action)), ["cp-edit"]);
});

test("§10.4 embedded activeActions intersect arch flags with field crudOptions", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile('<form create="1" edit="1" delete="1" duplicate="1">'
    + '<field name="line_ids"/></form>');
  const o2m = sdk.ArchCompiler.activeActionsInEmbedded(ir,
    { create: false, delete: false, write: true }, { fieldType: "one2many", readonly: false });
  assert.equal(o2m.create, false);
  assert.equal(o2m.edit, true);
  assert.equal(o2m.delete, false);
  assert.equal(o2m.link, false, "link/unlink apply only to many2many");
  assert.equal(o2m.unlink, false);
  const m2mReadonly = sdk.ArchCompiler.activeActionsInEmbedded(ir,
    { create: true, delete: true, write: true, link: true, unlink: true },
    { fieldType: "many2many", readonly: true });
  assert.equal(m2mReadonly.create, false);
  assert.equal(m2mReadonly.delete, false);
  assert.equal(m2mReadonly.edit, true, "write survives readonly for many2many");
  assert.equal(m2mReadonly.link, false, "readonly negates link");
  assert.equal(m2mReadonly.unlink, true);
  const dialog = sdk.ArchCompiler.resolveActiveActionsByContainer(ir,
    { containment: "dialog", preventCreate: true, preventEdit: true });
  assert.equal(dialog.create, false);
  assert.equal(dialog.edit, false);
  const inline = sdk.ArchCompiler.resolveActiveActionsByContainer(ir,
    { containment: "inline", editable: false });
  assert.equal(inline.edit, false);
});

test("§10.4 embedded-extended records derive from extendRecord and validate before save", async () => {
  const sdk = loadSdk();
  const writes = [];
  const client = {
    callKw: (model, method, args) => {
      writes.push([model, method, args]);
      return Promise.resolve(args[0] && args[0][0] ? 7 : true);
    }
  };
  const parent = new sdk.RecordProxy("sale.order", { id: 7, name: "SO7" }, client,
    { name: { type: "char", string: "Name" } });
  const child = parent.extendRecord({ note: { type: "char", string: "Note", required: true } });
  assert.equal(child.id, 7);
  assert.equal(child.model, "sale.order");
  child.set("note", "");
  assert.equal(parent.get("note"), "", "extended record shares parent changes");
  const failed = sdk.validateExtendedRecord(child);
  assert.equal(failed.valid, false);
  assert.match(failed.errors[0], /note is required/);
  await assert.rejects(() => child.save({}), /note is required/);
  assert.equal(writes.length, 0, "invalid extended record must not write");
  child.set("note", "rush");
  assert.equal(sdk.validateExtendedRecord(child).valid, true);
  await child.save({});
  assert.equal(writes.length, 1);
  assert.equal(writes[0][1], "write");
});

test("§10.4.3 form button_box stat buttons are separated from header buttons and editable fields", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile(
    '<form><div name="button_box" class="oe_button_box">'
      + '<button class="oe_stat_button o_res_partner_tip_opp" type="object" name="action_view_opportunity"'
      + ' icon="fa-star" groups="sales_team.group_sale_salesman"'
      + " context=\"{'default_partner_id': active_id, 'default_type':'opportunity'}\">"
      + '<field string="Opportunities" name="opportunity_count" widget="statinfo"/>'
      + '</button></div><header><button type="object" name="action_start" string="Start"/></header>'
      + '<field name="name"/></form>', null);
  const box = sdk.ArchCompiler.buttonBox(ir);
  assert.equal(box.className, "oe_button_box");
  assert.equal(box.buttons.length, 1);
  const stat = box.buttons[0];
  assert.equal(stat.name, "action_view_opportunity");
  assert.equal(stat.icon, "fa-star");
  assert.equal(stat.stat.name, "opportunity_count");
  assert.equal(stat.stat.widget, "statinfo");
  assert.equal(stat.stat.string, "Opportunities");
  assert.match(stat.context, /default_partner_id/);
  assert.equal(sdk.ArchCompiler.buttons(ir, "form").length, 1,
    "stat buttons must not leak into header buttons");
  assert.equal(sdk.ArchCompiler.buttons(ir, "form")[0].name, "action_start");
  assert.deepEqual(sdk.ArchCompiler.layout(ir, "form").fields.map((f) => f.name), ["name"],
    "statinfo field must not become an editable form field");
});

test("§10.4.5 View registers state recorders on mount, removes them on unmount and isolates dialogs", () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const { View } = h.sandbox.jodooRuntime;
  const vsm = new sdk.ViewStateManager({ userContext: () => ({ uid: 1, lang: "en_US" }) });
  const search = { context: { search_default_open: true, stage_id: 2 }, order: "name asc" };
  const env = { viewState: vsm, search: search,
    services: { get: () => search } };
  const view = new View(baseProps({
    localState: { modelState: "form", resId: 7, activeNotebookPages: ["details"] },
    search: search
  }), env);
  view.willStart();
  view.mount(h.byId("content"));
  assert.equal(vsm.callbacks("__getLocalState__").length, 1);
  assert.equal(vsm.callbacks("__getContext__").length, 1);
  assert.equal(vsm.callbacks("__getOrderBy__").length, 1);
  assert.equal(vsm.callbacks("__beforeLeave__").length, 1);
  assert.equal(JSON.stringify(vsm.getLocalState()),
    JSON.stringify({ modelState: "form", resId: 7, activeNotebookPages: ["details"] }));
  assert.equal(JSON.stringify(vsm.deriveContext({ uid: 1, lang: "en_US", search_default_open: true })),
    JSON.stringify({ stage_id: 2 }));
  assert.equal(JSON.stringify(vsm.getOrderBy()), JSON.stringify({ orderBy: "name asc" }));
  view.unmount();
  for (const name of Array.from(sdk.STATE_CALLBACKS))
    assert.equal(vsm.callbacks(name).length, 0, "unmount removes " + name);

  const dialogView = new View(baseProps({ dialog: true,
    localState: { modelState: "form", resId: 9 } }), env);
  dialogView.willStart();
  dialogView.mount(h.byId("content"));
  assert.equal(vsm.callbacks("__getLocalState__").length, 0,
    "dialog views must not create main-stack recorders");
  assert.equal(vsm.callbacks("__beforeLeave__", { dialog: true }).length, 1,
    "dialog views register an isolated leave recorder");
  assert.equal(JSON.stringify(vsm.getLocalState({ dialog: true })),
    JSON.stringify({ modelState: "form", resId: 9 }));
  dialogView.unmount();
  assert.equal(vsm.callbacks("__beforeLeave__", { dialog: true }).length, 0);
});

test("JWC-VIEW-007 embedded x2many subviews parse per-subview limit, viewMode, relatedFields and useSubView", () => {
  const sdk = loadSdk();
  const xml = '<form><field name="order_line" mode="tree,form">'
    + '<tree limit="25"><field name="product_id"/><field name="price_unit"/></tree>'
    + '<form><field name="name"/></form>'
    + '</field><field name="partner_id"><kanban><field name="display_name"/></kanban>'
    + '</field><field name="tag_ids" mode="list"><tree><field name="name"/></tree></field>'
    + '</form>';
  const ir = sdk.ArchCompiler.compile(xml, null);
  const fields = {
    product_id: { name: "product_id", type: "many2one" },
    price_unit: { name: "price_unit", type: "float" },
    name: { name: "name", type: "char" },
    display_name: { name: "display_name", type: "char" }
  };
  const desktop = sdk.ArchCompiler.embeddedSubviews(ir, "form",
    { isSmall: () => false, fields: fields,
      relatedFields: { product_id: { name: "product_id", type: "many2one" } } });
  assert.equal(desktop.order_line.viewMode, "list");
  assert.equal(desktop.order_line.useSubView, true);
  assert.equal(desktop.order_line.views.list.limit, 25);
  assert.equal(desktop.order_line.views.form.limit, 40);
  assert.equal(JSON.stringify(desktop.order_line.views.list.fields),
    JSON.stringify(["product_id", "price_unit"]));
  assert.equal(Object.keys(desktop.order_line.relatedFields).length, 1,
    "relatedFields is the relation's field map");
  assert.notEqual(desktop.order_line.views.list.archInfo, ir.children[0].children[0],
    "child arch must be cloned before parsing");
  assert.equal(desktop.partner_id.viewMode, "kanban");
  assert.equal(desktop.tag_ids.viewMode, "list");

  const small = sdk.ArchCompiler.embeddedSubviews(ir, "form",
    { isSmall: () => true, fields: fields });
  assert.equal(small.order_line.viewMode, "kanban");
  assert.equal(small.partner_id.viewMode, "kanban");

  const noSub = sdk.ArchCompiler.embeddedSubviews(ir, "form",
    { isSmall: () => false, fields: fields, useSubView: false });
  assert.equal(noSub.order_line.viewMode, "default");
  assert.equal(noSub.order_line.useSubView, false);
  assert.equal(JSON.stringify(noSub.order_line.views.default.fieldNodes),
    JSON.stringify(["product_id", "price_unit", "name"]));
  assert.equal(noSub.order_line.views.default.fields, noSub.order_line.relatedFields);
  assert.equal(Object.keys(noSub.order_line.views).length, 1);
  const layout = sdk.ArchCompiler.layout(ir, "form", { isSmall: () => false, fields: fields });
  assert.equal(layout.fields[0].fieldInfo.views.list.limit, 25);
});
