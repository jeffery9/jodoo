"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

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
