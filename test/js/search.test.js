"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");
const { createHarness } = require("./dom-harness");

const SEARCH_XML = `<search>
  <field name="name"/>
  <field name="note" filter_domain="['|', ('name','ilike',self), ('summary','ilike',self)]"/>
  <filter name="done" string="Done" domain="[('state','=','done')]" default="1"/>
  <filter name="high" string="High" domain="[('priority','=','high')]"/>
  <separator/>
  <filter name="mine" string="Mine" domain="[('user_id','=',uid)]" context="{'default_user_id': uid}"/>
  <filter name="archived" string="Archived" domain="[('active','=',False)]"/>
  <groupby name="state" string="State" context="{'group_by':'state'}"/>
  <groupby name="project_id" string="Project"/>
</search>`;

function setup() {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile(SEARCH_XML);
  const manager = new sdk.SearchManager();
  manager.setSearchIR(ir);
  return { sdk, ir, manager };
}

test("SearchManager parses search view IR into filters, groupbys and search fields", () => {
  const { sdk, manager } = setup();
  const spec = sdk.ArchCompiler.searchSpec(manager.searchIR);
  assert.deepEqual(spec.fields.map((f) => f.name), ["name", "note"]);
  assert.deepEqual(spec.filters.map((f) => f.name), ["done", "high", "mine", "archived"]);
  assert.deepEqual(spec.groupbys.map((g) => g.name), ["state", "project_id"]);
  assert.equal(spec.filters[0].string, "Done");
  assert.equal(spec.filters[0].defaultFilter, true);
  assert.equal(spec.filters[0].separator, "");
  assert.equal(spec.filters[2].separator, "/");
  assert.equal(spec.groupbys[0].context, "{'group_by':'state'}");
  assert.equal(spec.fields[1].filterDomain, "['|', ('name','ilike',self), ('summary','ilike',self)]");
});

test("SearchManager selects default filters and combines same-group filters with OR across groups with AND", () => {
  const { manager } = setup();
  assert.deepEqual(manager.activeFilters, ["done"]);
  assert.deepEqual(manager.domain, [["state", "=", "done"]]);

  manager.toggleFilter("high");
  assert.deepEqual(manager.activeFilters, ["done", "high"]);
  assert.deepEqual(manager.domain, ["|", ["state", "=", "done"], ["priority", "=", "high"]]);

  manager.toggleFilter("mine");
  const rpc = manager.domain;
  assert.equal(rpc[0], "&");
  assert.deepEqual(rpc.slice(1, 4), ["|", ["state", "=", "done"], ["priority", "=", "high"]]);
  assert.deepEqual(rpc.slice(4), [["user_id", "=", 1]]);
  assert.deepEqual(manager.context, { default_user_id: 1 });

  manager.toggleFilter("mine");
  assert.deepEqual(manager.activeFilters, ["done", "high"]);
  assert.deepEqual(manager.context, {});
});

test("SearchManager applies text query across search fields and filter_domain templates", () => {
  const { manager } = setup();
  manager.setText("alpha");
  assert.deepEqual(manager.domain, ["&", "|", ["name", "ilike", "alpha"], ["summary", "ilike", "alpha"],
    ["state", "=", "done"]]);

  manager.reset();
  manager.setSearchIR(null);
  manager.setText("beta");
  assert.deepEqual(manager.domain, [["name", "ilike", "beta"]]);
});

test("SearchManager tracks groupby, sort, paging, aggregate and serializes state for deep links", () => {
  const { manager } = setup();
  manager.setGroupBy("state");
  manager.setGroupBy2("project_id");
  manager.setOrder("name desc");
  manager.setLimit(50);
  manager.setAggregate("__count");
  manager.setText("task");
  manager.toggleFilter("high");
  manager.setOffset(100);

  const state = manager.serialize();
  assert.deepEqual(state, {
    text: "task", filters: ["done", "high"], groupby: "state", groupby2: "project_id",
    order: "name desc", limit: 50, offset: 100, aggregate: "__count"
  });

  const restored = new (manager.constructor)();
  restored.setSearchIR(manager.searchIR);
  restored.restore(state);
  assert.deepEqual(restored.serialize(), state);

  restored.reset();
  assert.deepEqual(restored.activeFilters, ["done"]);
  assert.equal(restored.text, "");
  assert.equal(restored.groupby, null);
  assert.equal(restored.order, "");
  assert.equal(restored.limit, 20);
  assert.equal(restored.offset, 0);
});

test("SearchManager builds flat Odoo prefix domains for three or more operands", () => {
  const sdk = loadSdk();
  const ir = sdk.ArchCompiler.compile("<search><field name=\"name\"/><field name=\"state\"/><field name=\"priority\"/><field name=\"project_id\"/></search>");
  const manager = new sdk.SearchManager();
  manager.setSearchIR(ir);
  manager.setText("task");
  assert.deepEqual(manager.domain, ["|", "|", "|",
    ["name", "ilike", "task"], ["state", "ilike", "task"],
    ["priority", "ilike", "task"], ["project_id", "ilike", "task"]]);

  const ir2 = sdk.ArchCompiler.compile("<search><filter name=\"a\" domain=\"[('a','=','1')]\"/><filter name=\"b\" domain=\"[('b','=','2')]\"/><filter name=\"c\" domain=\"[('c','=','3')]\"/></search>");
  const other = new sdk.SearchManager();
  other.setSearchIR(ir2);
  other.toggleFilter("a");
  other.toggleFilter("b");
  other.toggleFilter("c");
  assert.deepEqual(other.domain, ["|", "|", ["a", "=", "1"], ["b", "=", "2"], ["c", "=", "3"]]);
});

test("SearchManager ignores unknown filters and invalid domains without breaking the query", () => {
  const { manager } = setup();
  manager.toggleFilter("missing");
  assert.deepEqual(manager.activeFilters, ["done"]);
  assert.doesNotThrow(() => manager.setText("   "));
  assert.deepEqual(manager.domain, [["state", "=", "done"]]);
});

test("JWC-SURF-002 SearchArchParser emits bounded search items, sections and searchPanelInfo", () => {
  const sdk = loadSdk();
  const xml = `<search>
    <field name="name"/>
    <filter name="done" string="Done" domain="[('state','=','done')]" default="1"/>
    <filter name="by_stage" string="By Stage" context="{'group_by': 'stage_id'}"/>
    <separator/>
    <searchpanel field="stage_id" string="Stage" color="success">
      <field name="todo" string="Todo" domain="[('stage_id','=','todo')]"/>
    </searchpanel>
    <favorites>
      <filter name="my_open" string="My Open" domain="[('user_id','=',uid)]" context="{'group_by':'stage_id'}"/>
    </favorites>
  </search>`;
  const parsed = sdk.SearchArchParser.parse({ arch: xml }, [{ name: "name", filterDomain: "" }], {}, {});
  assert.deepEqual(Object.keys(parsed).sort(), ["fields", "labels", "preSearchItems", "searchPanelInfo", "sections"]);
  assert.deepEqual(parsed.sections.map((s) => s.name),
    ["filters", "groupBy", "searchPanel", "favorites"]);
  assert.deepEqual(parsed.preSearchItems.map((i) => i.type),
    ["filter", "groupBy", "searchPanel", "favorite"]);
  assert.equal(parsed.preSearchItems[0].id, "filter:done");
  assert.equal(parsed.preSearchItems[1].id, "groupBy:by_stage");
  assert.equal(parsed.preSearchItems[1].groupBy, "stage_id");
  assert.equal(parsed.preSearchItems[2].id, "searchPanel:stage_id");
  assert.equal(parsed.searchPanelInfo.sections[0].selection[0].value, "todo");
  assert.deepEqual(parsed.searchPanelInfo.fields, ["stage_id"]);
  assert.equal(parsed.preSearchItems[3].id, "favorite:my_open");
  assert.throws(() => sdk.SearchArchParser.parse(
    '<search><filter name="bad" domain="[(\'name\',\'=\',eval)]"/></search>'),
    /dynamic code is not allowed/);
});

test("JWC-SURF-002 SearchModel composes query state, ACL-scoped ir.filters and stable restore", () => {
  const sdk = loadSdk();
  const xml = `<search>
    <field name="name"/>
    <filter name="done" string="Done" domain="[('state','=','done')]" default="1"/>
    <filter name="by_stage" string="By Stage" context="{'group_by': 'stage_id'}"/>
    <searchpanel field="stage_id" string="Stage">
      <field name="todo" string="Todo" domain="[('stage_id','=','todo')]"/>
    </searchpanel>
  </search>`;
  const model = new sdk.SearchModel({ uid: 2 });
  model.loadArch({ arch: xml }, [{ name: "name", filterDomain: "" }], {}, {});
  model.loadIrFilters([
    { id: 11, name: "Shared", domain: "[('active','=',True)]", context: "{}", shared: true, is_default: true },
    { id: 12, name: "Private 2", domain: "[('user_id','=',2)]", context: "{}", user_id: 2 },
    { id: 13, name: "Private 7", domain: "[('secret','=',True)]", context: "{}", user_id: 7 },
    { id: 14, name: "Shared with 2", domain: "[('team','=',2)]", context: "{}", user_id: 7, user_ids: [2, 5] },
    { id: 15, name: "Shared with 9", domain: "[('team','=',9)]", context: "{}", user_id: 7, user_ids: [9] }
  ]);
  assert.deepEqual(model.irFilters.map((f) => f.recordId), [11, 12, 14],
    "private ir.filters and user_ids not containing the uid must not be visible");
  assert.ok(model.activeItems.some((i) => i.id === "favorite:11"));
  model.toggleItem("groupBy:by_stage");
  model.setFreeText("alpha");
  model.setSearchPanelSelection("stage_id", ["todo"]);
  assert.deepEqual(model._groupBy, ["stage_id"]);
  assert.equal(model.context.group_by, "stage_id");
  assert.ok(JSON.stringify(model.domain).includes('"stage_id","=","todo"'));
  const state = model.serialize();
  assert.deepEqual(state.items, ["filter:done", "favorite:11", "groupBy:by_stage"]);
  assert.deepEqual(state._groupBy, ["stage_id"]);
  const restored = new sdk.SearchModel({ uid: 2 });
  restored.loadArch({ arch: xml }, [], {}, {});
  restored.loadIrFilters([
    { id: 11, name: "Shared", domain: "[('active','=',True)]", context: "{}", shared: true },
    { id: 13, name: "Private 7", domain: "[('secret','=',True)]", context: "{}", user_id: 7 }
  ]);
  restored.restore(state);
  assert.deepEqual(restored.serialize(), state, "restore must not duplicate items or lose ACL scoping");
  assert.equal(restored.toggleItem("missing"), false);
});

test("JWC-SURF-002 favoriteMenu exposes canonical entries honoring isDisplayed(env)", async () => {
  const h = createHarness({ deferApp: true });
  try {
    const sdk = h.sdk;
    const runtime = h.sandbox.jodooRuntime;
    const cat = sdk.registry.category("favoriteMenu");
    assert.equal(cat, sdk.registry.favoriteMenu);
    const view = Object.create(runtime.SearchView.prototype);
    view.env = { allowDefault: false };
    const names = (env) => {
      view.env = env;
      return Array.from(view.favoriteMenuItems().map((e) => e.name));
    };
    assert.deepEqual(names({ allowDefault: false }), ["favorite_save"]);
    assert.deepEqual(names({ allowDefault: true }), ["favorite_save", "favorite_default"]);
    assert.deepEqual(names({ readonly: true, allowDefault: true }), ["favorite_default"]);
  } finally {
    await h.finishTimers();
  }
});

test("JWC-SURF-002 SearchArchParser emits free-text fields and favorite arch items", () => {
  const sdk = loadSdk();
  const xml = `<search>
    <field name="name"/>
    <field name="note" filter_domain="['|', ('name','ilike',self), ('summary','ilike',self)]"/>
    <filter name="done" string="Done" domain="[('state','=','done')]"/>
    <separator/>
    <filter name="mine" string="Mine" domain="[('user_id','=',uid)]"/>
    <groupby name="stage_id" string="Stage"/>
    <favorites><filter name="urgent" string="Urgent" domain="[('priority','=','high')]"/></favorites>
  </search>`;
  const parsed = sdk.SearchArchParser.parse({ arch: xml }, [], {}, {});
  assert.deepEqual(parsed.fields.map((f) => f.name), ["name", "note"]);
  assert.match(parsed.fields[1].filterDomain, /summary/);
  assert.ok(parsed.preSearchItems.some((i) => i.id === "favorite:urgent" && i.type === "favorite"));
  assert.equal(parsed.preSearchItems.find((i) => i.id === "filter:mine").separator, "/");
});

test("JWC-SURF-002 SearchModel owns canonical filter grouping, groupby2, aggregate and favorites", () => {
  const sdk = loadSdk();
  const storage = { data: {}, getItem(k) { return this.data[k] || null; }, setItem(k, v) { this.data[k] = String(v); } };
  const model = new sdk.SearchModel({ uid: 2, storage: storage });
  model.setModel("todo.task");
  model.setSearchIR(sdk.ArchCompiler.compile(SEARCH_XML));
  assert.ok(new sdk.SearchManager() instanceof sdk.SearchModel,
    "legacy SearchManager must be a compatibility facade over canonical SearchModel");
  assert.deepEqual(model.spec.fields.map((f) => f.name), ["name", "note"]);
  assert.deepEqual(model.spec.filters.map((f) => f.name), ["done", "high", "mine", "archived"]);
  model.toggleFilter("done");
  model.toggleFilter("high");
  model.toggleFilter("mine");
  model.setText("report");
  assert.ok(JSON.stringify(model.domain).includes('"|"'), "same-separator filters combine with OR");
  assert.ok(JSON.stringify(model.domain).includes('"&"'), "separator change combines groups with AND");
  model.setGroupBy("state");
  model.setGroupBy2("project_id");
  model.setAggregate("amount_total");
  assert.deepEqual(model._groupBy, ["state", "project_id"]);
  assert.equal(model.context.group_by, "state,project_id");
  assert.equal(model.serialize().aggregate, "amount_total");
  const id = model.saveFavorite("My Report");
  assert.ok(id);
  model.reset();
  assert.equal(model.applyFavorite(id), true);
  assert.equal(model.text, "report");
  assert.equal(model.aggregate, "amount_total");
  assert.deepEqual(model.activeFilters, ["high", "mine"]);
  assert.equal(model.removeFavorite(id), true);
});

test("JWC-SURF-002 runtime SearchView renders from canonical SearchModel state", () => {
  const h = createHarness({ deferApp: true });
  try {
    const sdk = h.sdk;
    const runtime = h.sandbox.jodooRuntime;
    const model = new sdk.SearchModel({ uid: 1, storage: h.sandbox.localStorage });
    model.setModel("todo.task");
    model.setSearchIR(sdk.ArchCompiler.compile(SEARCH_XML));
    model.loadIrFilters([{ id: 7, name: "Shared", domain: "[('active','=',True)]", context: "{}", shared: true }]);
    const view = new runtime.SearchView({ search: model, renderActiveView: () => view.render() }, {});
    view.mount(h.byId("search-bar"));
    assert.match(view.html(), /data-favorite="favorite:7"/);
    assert.match(view.html(), /data-filter="done"/);
    model.toggleFilter("high");
    assert.equal(view.facets().some((f) => f.filter === "high"), true);
    assert.equal(view.filterItems().find((f) => f.name === "high").active, true);
  } finally {
    h.finishTimers();
  }
});

test("§10.4 favorite scope, facet contribution and clearFilters", () => {
  const sdk = loadSdk();
  const model = new sdk.SearchModel({ uid: 2 });
  model.setModel("todo.task");
  model.setActionId("todo.action");
  model.setSearchIR(sdk.ArchCompiler.compile(SEARCH_XML));
  model.loadIrFilters([
    { id: 21, name: "Personal", domain: "[]", context: "{}", user_ids: [2] },
    { id: 22, name: "Team", domain: "[]", context: "{}", user_ids: [2, 5] },
    { id: 23, name: "Other action", domain: "[]", context: "{}", shared: true, action_id: "sale.action" },
    { id: 24, name: "This action", domain: "[]", context: "{}", shared: true, action_id: "todo.action" }
  ]);
  assert.deepEqual(model.irFilters.map((f) => f.recordId), [21, 22, 24]);
  assert.deepEqual(model.irFilters.map((f) => f.scope), ["private", "shared", "shared"]);
  assert.deepEqual(model.irFilters.map((f) => f.groupNumber), [1, 2, 2]);
  model.toggleFilter("high");
  model.setGroupBy("state");
  assert.ok(model.facetContribution().some((f) => f.filter === "high"));
  model.clearFilters();
  assert.deepEqual(Array.from(model.activeFilters), []);
  assert.equal(model.groupby, "state", "clearFilters keeps groupBy facets");
  const restored = new sdk.SearchModel({ uid: 2 });
  restored.setSearchIR(sdk.ArchCompiler.compile(SEARCH_XML));
  restored.restore({ filters: ["missing-filter"], text: "x" });
  assert.ok(restored.lastRestoreSkipped.includes("missing-filter"));
});

test("SearchModel drops model-scoped filters and groupbys when switching models", () => {
  const sdk = loadSdk();
  const model = new sdk.SearchModel({ uid: 1 });
  model.setModel("ir.model");
  model.setSearchIR(sdk.ArchCompiler.compile('<search>'
    + '<group><filter name="by_company" string="Company" context="{\'group_by\':\'company_id\'}"/></group>'
    + '<filter name="archived" string="Archived" domain="[(\'active\',\'=\',False)]"/>'
    + '</search>'));
  assert.ok(model.spec.groupbys.some((g) => g.name === "company_id"));
  model.toggleFilter("archived");
  model.setModel("project.task");
  model.setSearchIR(sdk.ArchCompiler.compile('<search><field name="name"/></search>'));
  assert.equal(model.extraGroupBys.length, 0,
    "groupbys from the previous model must not leak into the new model");
  assert.equal(model.extraFilters.length, 0,
    "filters from the previous model must not leak into the new model");
  assert.equal(model.spec.groupbys.length, 0);
  assert.equal(model.activeFilters.length, 0);
});

const CUSTOM_FIELDS = [
  { name: "name", string: "Title", type: "char" },
  { name: "state", string: "Status", type: "selection",
    selection: [["draft", "Draft"], ["done", "Done"]] },
  { name: "priority", string: "Priority", type: "integer" },
  { name: "active", string: "Active", type: "boolean" },
  { name: "date_deadline", string: "Deadline", type: "date" },
  { name: "stage_id", string: "Stage", type: "many2one" },
  { name: "image", string: "Image", type: "binary" }
];

function customModel() {
  const sdk = loadSdk();
  const model = new sdk.SearchModel({ uid: 1 });
  model.setModel("todo.task");
  model.setSearchIR(sdk.ArchCompiler.compile(SEARCH_XML));
  model.setFieldMeta(Object.fromEntries(CUSTOM_FIELDS.map((f) => [f.name, f])));
  return { sdk, model };
}

test("custom filters validate field metadata, coerce values and AND into extraDomain", () => {
  const { model } = customModel();
  assert.equal(model.addCustomFilter({ field: "unknown", value: "x" }), null);
  assert.equal(model.addCustomFilter({ field: "name", operator: "in; drop", value: "x" }), null);
  assert.equal(model.addCustomFilter({ field: "priority", operator: "=", value: "abc" }), null);
  assert.equal(model.addCustomFilter({ field: "state", operator: "=", value: "Closed" }), null);
  assert.equal(model.addCustomFilter({ field: "date_deadline", operator: "=", value: "tomorrow" }), null);

  const title = model.addCustomFilter({ field: "name", operator: "ilike", value: "  Alpha " });
  assert.deepEqual(title.domain, ["name", "ilike", "Alpha"]);
  assert.equal(title.label, "Title contains Alpha");
  const state = model.addCustomFilter({ field: "state", operator: "=", value: "Done" });
  assert.deepEqual(state.domain, ["state", "=", "done"]);
  assert.equal(state.label, "Status = Done");
  const active = model.addCustomFilter({ field: "active", operator: "=", value: "yes" });
  assert.deepEqual(active.domain, ["active", "=", true]);
  assert.equal(active.label, "Active = True");
  const ids = model.addCustomFilter({ field: "priority", operator: "in", value: "1, 2, 3" });
  assert.deepEqual(ids.domain, ["priority", "in", [1, 2, 3]]);

  assert.deepEqual(model.extraDomain, ["&", "&", "&",
    ["name", "ilike", "Alpha"], ["state", "=", "done"],
    ["active", "=", true], ["priority", "in", [1, 2, 3]]]);
  const facets = model.facetContribution().filter((f) => f.action === "remove-custom-filter");
  assert.equal(facets.length, 4);
  assert.equal(facets[0].filter, title.id);
  assert.equal(model.removeCustomFilter(title.id), true);
  assert.equal(model.removeCustomFilter(title.id), false);
  assert.equal(model.facetContribution().filter((f) => f.action === "remove-custom-filter").length, 3);
  assert.ok(model.extraDomain.some((d) => JSON.stringify(d) === JSON.stringify(["state", "=", "done"])));
  assert.ok(!model.extraDomain.some((d) => JSON.stringify(d) === JSON.stringify(["name", "ilike", "Alpha"])));
  model.clearFilters();
  assert.deepEqual(model.extraDomain, []);
  assert.equal(Object.keys(model.customFilters).length, 0);
});

test("custom group by appears in menu, facets and active group by, and round-trips state", () => {
  const { model } = customModel();
  const choices = model.customFieldChoices();
  assert.deepEqual(choices.map((c) => c.name),
    ["name", "state", "priority", "active", "date_deadline", "stage_id"]);
  assert.equal(model.addCustomGroupBy("unknown"), null);
  assert.equal(model.addCustomGroupBy("image"), null, "binary fields cannot be grouped");
  const added = model.addCustomGroupBy("date_deadline");
  assert.equal(added.groupby, "date_deadline");
  assert.equal(model.groupby, "date_deadline");
  assert.ok(model.spec.groupbys.some((g) => g.name === "date_deadline" && g.custom));
  assert.equal(model.spec.groupbys.filter((g) => g.name === "date_deadline").length, 1);
  assert.ok(model.facetContribution().some((f) =>
    f.label === "Group By" && f.value === "Deadline"));

  const state = model.serialize();
  assert.equal(state.customGroupBys.length, 1);
  const restored = customModel().model;
  restored.restore(state);
  assert.equal(restored.groupby, "date_deadline");
  assert.ok(restored.spec.groupbys.some((g) => g.name === "date_deadline" && g.custom));
  restored.reset();
  assert.equal(restored.groupby, null);
  assert.ok(!restored.spec.groupbys.some((g) => g.name === "date_deadline"));
});

test("restore rejects forged custom filters and applyFavorite preserves arch domain with custom filters", () => {
  const { model } = customModel();
  model.restore({
    customFilters: [
      { id: "custom_filter_1", label: "Forged", domain: ["nope", "ilike", "x"] },
      { id: "custom_filter_2", label: "Forged priority", domain: ["priority", "=", "not-a-number"] },
      { id: "custom_filter_3", label: "Legit", domain: ["priority", "=", 7] }
    ],
    customGroupBys: [{ name: "unknown" }, { name: "stage_id" }],
    domain: [["priority", "=", 7]]
  });
  assert.deepEqual(Object.keys(model.customFilters), ["custom_filter_3"]);
  assert.equal(model._customFilterSeq, 3);
  assert.deepEqual(model.extraDomain, [["priority", "=", 7]]);
  assert.ok(model.spec.groupbys.some((g) => g.name === "stage_id" && g.custom));
  assert.ok(!model.spec.groupbys.some((g) => g.name === "unknown"));

  const favId = model.saveFavorite("Arch Favorite");
  model.reset();
  model.applyFavorite(favId);
  assert.deepEqual(model.extraDomain, [["priority", "=", 7]]);
  const custom = model.addCustomFilter({ field: "name", operator: "ilike", value: "Alpha" });
  assert.ok(custom);
  assert.deepEqual(model.extraDomain,
    ["&", ["priority", "=", 7], ["name", "ilike", "Alpha"]]);
});

test("shared base domain is exposed as a removable facet and clearFilters removes it", () => {
  const { model } = customModel();
  model.restore({ domain: [["state", "=", "done"]] });
  assert.equal(JSON.stringify(model.extraDomain), JSON.stringify([["state", "=", "done"]]));
  const facet = model.facetContribution().find((f) => f.action === "remove-extra-domain");
  assert.ok(facet, "a shared domain must be visible as a facet");
  assert.match(facet.value, /state/);
  model.addCustomFilter({ field: "name", operator: "ilike", value: "Alpha" });
  assert.equal(model.removeExtraDomain(), true);
  assert.equal(JSON.stringify(model.extraDomain),
    JSON.stringify([["name", "ilike", "Alpha"]]));
  assert.equal(model.removeExtraDomain(), false);
  assert.equal(model.facetContribution().some((f) => f.action === "remove-extra-domain"), false);
  model.restore({ domain: [["state", "=", "done"]] });
  model.clearFilters();
  assert.deepEqual(model._baseExtraDomain, []);
  assert.deepEqual(model.extraDomain, []);
});

test("custom filter facets use human-readable operators and selection labels", () => {
  const { model } = customModel();
  const states = model.addCustomFilter({ field: "state", operator: "in", value: "Draft, Done" });
  assert.deepEqual(states.domain, ["state", "in", ["draft", "done"]]);
  assert.equal(states.label, "Status in Draft, Done");
  const contains = model.addCustomFilter({ field: "name", operator: "not ilike", value: "test" });
  assert.equal(contains.label, "Title does not contain test");
});
