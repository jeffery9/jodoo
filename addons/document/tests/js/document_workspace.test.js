"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createHarness } = require("../../../../test/js/dom-harness");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/src/js/document_workspace.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/src/css/document_workspace.css"), "utf8");
const XML = fs.readFileSync(
  path.join(ADDON, "views/document_views.xml"), "utf8");
const TEMPLATES = fs.readFileSync(
  path.join(ADDON, "static/src/xml/document_workspace.xml"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 20)); }

test("document addon declares views, client action, assets and its own JavaScript test", () => {
  const manifest = fs.readFileSync(path.join(ADDON, "manifest.toml"), "utf8");
  assert.match(manifest, /depends\s*=\s*\["base", "hr", "web"\]/);
  assert.match(manifest, /data\s*=\s*\["views\/document_views\.xml"\]/);
  assert.match(manifest, /"static\/src\/css\/document_workspace\.css"/);
  assert.match(manifest, /"static\/src\/js\/document_workspace\.js"/);
  assert.match(manifest, /js\s*=\s*\["tests\/js\/document_workspace\.test\.js"\]/);
  assert.match(XML, /<kanban js_class="document_workflow_board" default_group_by="workflow_state">/);
  assert.match(XML, /<record id="action_document_workspace" model="ir\.actions\.client">/);
  assert.match(XML, /<field name="tag">document\.workspace<\/field>/);
  assert.match(XML, /<record id="menu_document" model="ir\.ui\.menu">/);
  assert.match(SOURCE, /sdk\.registry\.category\("views"\)\.add\("document_workflow_board"/);
  assert.match(SOURCE, /jodooComponents\.register\("document\.workspace"/);
  assert.match(SOURCE, /dataset\.callKw\(MODEL, "draft"/);
  assert.equal(SOURCE.includes("innerHTML"), false, "component must render via escaped fragments");
  assert.equal(/\beval\(/.test(SOURCE), false, "component must not evaluate code strings");
  assert.equal(/new\s+Function/.test(SOURCE), false, "component must not construct functions from strings");
  assert.equal(/https?:\/\//.test(SOURCE), false, "component must not load external URLs");
  assert.equal(/https?:\/\//.test(CSS), false, "styles must not load external URLs");
  assert.ok(CSS.includes("var(--odoo-purple)"), "addon styles consume the community palette token");
  assert.match(manifest, /"static\/src\/xml\/document_workspace\.xml"/);
  for (const name of ["document.Workspace", "document.Tiles", "document.Composer",
    "document.Recent"]) {
    assert.ok(TEMPLATES.includes('t-name="' + name + '"'), "missing template " + name);
  }
  assert.equal(/^\s{4}html\(\) \{/m.test(SOURCE), false,
    "Document components must render from QWeb templates instead of html() overrides");
  assert.ok(SOURCE.includes('static get template() { return "document.Workspace"; }'));
  assert.ok(SOURCE.includes('this.add(new DocumentComposer({ workspace: this }, env), "composer")'));
  for (const slot of ["tiles", "composer", "recent"])
    assert.ok(TEMPLATES.includes('data-slot="' + slot + '"'), "missing slot " + slot);
});

test("document workflow board decorates arch-driven kanban columns with metadata badges and escaped values", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "document_workspace.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("document_workflow_board"), true);
  const arch = '<kanban js_class="document_workflow_board" default_group_by="workflow_state">'
    + '<field name="name"/><field name="workflow_state"/><field name="doc_type"/>'
    + '<field name="security_level"/><field name="urgency"/><field name="doc_number"/>'
    + '<field name="version_no"/><field name="published_on"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView);
  assert.equal(descr.type, "kanban");
  const fields = {
    name: { type: "char", string: "Title" },
    workflow_state: { type: "selection", string: "Workflow",
      selection: [["draft", "Custom Draft"], ["published", "Custom Published"]] },
    doc_type: { type: "selection", string: "Kind",
      selection: [["official", "Official Letter"]] },
    security_level: { type: "selection", string: "Security",
      selection: [["secret", "Custom Secret"]] },
    urgency: { type: "selection", string: "Urgency",
      selection: [["urgent", "Urgent"]] },
    doc_number: { type: "char", string: "Number" },
    version_no: { type: "integer", string: "Version" },
    published_on: { type: "char", string: "Published" }
  };
  const records = [{
    id: 1, display_name: "Official plan", workflow_state: "draft",
    doc_type: "official", security_level: "secret", urgency: "urgent",
    doc_number: "<img src=x onerror=alert(1)>", version_no: 2,
    published_on: "2026-02-02"
  }];
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "document.document",
    state: store.data,
    store: store,
    names: new sdk.DisplayNames(null),
    search: { aggregate: "__count", limit: 20, offset: 0 },
    fields: fields,
    irByType: { kanban: sdk.ArchCompiler.compile(arch, null) },
    dataset: { searchRead: () => Promise.resolve({ records: records, total: 1 }) },
    client: { callKw: () => Promise.resolve(true) }
  }, { session: { uid: 1 }, notify: () => {} });
  view.mount(h.byId("content"));
  await tick();
  const root = h.byId("content");
  assert.deepEqual(
    Array.from(root.querySelectorAll(".o_kanban_header h4")).map((n) => n.textContent),
    ["Custom Draft", "Custom Published"]);
  assert.equal(root.querySelector(".o_document_badge.o_document_security_level").textContent,
    "Custom Secret");
  assert.equal(root.querySelector(".o_document_badge.o_document_doc_type").textContent,
    "Official Letter");
  const numberBadge = root.querySelector(".o_document_badge.o_document_doc_number");
  assert.ok(numberBadge);
  assert.equal(numberBadge.textContent, "<img src=x onerror=alert(1)>");
  assert.equal(h.html("content").includes("<img src=x"), false,
    "badge values must be HTML-escaped");
  assert.match(h.html("content"), /&lt;img src=x/);
});

test("document workspace loads overview data and submits official drafts through the model method", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const registered = {};
  h.sandbox.jodooComponents = {
    register(tag, component) {
      if (!tag || !component || typeof component.mount !== "function")
        throw new Error("invalid client component");
      registered[tag] = component;
      return this;
    }
  };
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "document_workspace.js" });
  assert.equal(typeof registered["document.workspace"].mount, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.DocumentWorkspace, "function");

  const calls = [];
  const notifications = [];
  const opened = [];
  const fields = {
    name: { type: "char", string: "Title", required: true },
    doc_number: { type: "char", string: "Reference" },
    description: { type: "text", string: "Summary" },
    workflow_state: { type: "selection", string: "Workflow",
      selection: [["draft", "Drafting"], ["approved", "Cleared"]] },
    doc_type: { type: "selection", string: "Kind",
      selection: [["official", "Official"]] },
    security_level: { type: "selection", string: "Security",
      selection: [["internal", "Internal"], ["secret", "Secret"]], default: "internal" },
    urgency: { type: "selection", string: "Urgency",
      selection: [["normal", "Normal"], ["urgent", "Urgent"]], default: "normal" },
    access_scope: { type: "selection", string: "Access",
      selection: [["private", "Private"], ["unit", "Unit"]], default: "private" },
    owner_id: { type: "many2one", string: "Owner", comodel: "res.users" },
    author_unit_id: { type: "many2one", string: "Author unit", comodel: "hr.org.unit" },
    version_no: { type: "integer", string: "Version" },
    published_on: { type: "char", string: "Published" }
  };
  const dataset = {
    searchRead(model) {
      calls.push(["searchRead", model]);
      if (model === "document.document") {
        return Promise.resolve({ records: [{
          id: 9, name: "<b>Official Plan</b>", doc_number: "<img src=x>",
          workflow_state: "draft", doc_type: "official",
          security_level: "secret", urgency: "urgent", version_no: 2,
          published_on: "2026-02-02", owner_id: 5, author_unit_id: 3
        }], total: 1 });
      }
      if (model === "hr.org.unit") {
        return Promise.resolve({ records: [{ id: 3, name: "Legal" }], total: 1 });
      }
      return Promise.resolve({ records: [], total: 0 });
    },
    readGroup(model, groupby) {
      calls.push(["readGroup", model, groupby]);
      return Promise.resolve({ groups: [
        { workflow_state: "draft", __count: 2 },
        { workflow_state: "approved", __count: 1 }
      ] });
    },
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: fields });
    },
    callKw(model, method, args, kwargs) {
      calls.push(["callKw", model, method, args, kwargs]);
      return Promise.resolve(77);
    }
  };
  const names = new sdk.DisplayNames({
    callKw: (model, method, args) => Promise.resolve(
      ((args && args[0]) || []).map((id) => [id,
        model === "res.users" ? "Owner " + id : "Unit " + id]))
  });
  const jodoo = {
    dataset: dataset,
    names: names,
    notify: (message, level) => notifications.push([message, level]),
    openForm: (model, id) => opened.push(["form", model, id]),
    ui: { openView: (model, modes, domain) => opened.push(["view", model, modes, domain]) }
  };
  registered["document.workspace"].mount(h.byId("content"), { name: "Workspace" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  assert.match(h.html("content"), /Document Workspace/);
  const tiles = root.querySelectorAll(".o_document_tile");
  assert.equal(tiles.length, 2);
  assert.equal(tiles[0].querySelector(".o_document_tile_count").textContent, "2");
  assert.equal(tiles[0].querySelector(".o_document_tile_label").textContent, "Drafting");
  assert.equal(tiles[1].querySelector(".o_document_tile_count").textContent, "1");
  assert.equal(tiles[1].querySelector(".o_document_tile_label").textContent, "Cleared");
  assert.equal(root.querySelector(".o_document_card_title").textContent, "<b>Official Plan</b>");
  assert.equal(h.html("content").includes("<b>Official Plan</b>"), false);
  assert.match(h.html("content"), /&lt;b>Official Plan&lt;\/b>/);
  assert.equal(h.html("content").includes("<img src=x>"), false);

  root.querySelector('[data-action="open-state"][data-state="draft"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[0])),
    ["view", "document.document", "kanban,list,form,search",
      [["workflow_state", "=", "draft"]]]);
  root.querySelector('[data-action="open-document"][data-id="9"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[1])),
    ["form", "document.document", 9]);

  root.querySelector('[data-action="toggle-compose"]').click();
  const composer = root.querySelector(".o_document_composer");
  assert.ok(composer, "composer opens on demand");
  assert.equal(composer.querySelector('[name="security_level"]').value, "internal",
    "composer selects the metadata default");
  composer.querySelector('[name="name"]').value = "Official Plan";
  composer.querySelector('[name="doc_number"]').value = "DOC-7";
  composer.querySelector('[name="description"]').value = "Plan body";
  composer.querySelector('[name="security_level"]').value = "secret";
  composer.querySelector('[name="urgency"]').value = "urgent";
  composer.querySelector('[name="access_scope"]').value = "unit";
  composer.querySelector('[name="author_unit_id"]').value = "3";
  composer.querySelector('[data-action="submit-draft"]').click();
  await tick(40);
  const draftCall = calls.filter((call) => call[0] === "callKw" && call[2] === "draft")[0];
  assert.ok(draftCall, "draft is submitted through document.document.draft");
  assert.equal(draftCall[1], "document.document");
  assert.deepEqual(JSON.parse(JSON.stringify(draftCall[3][0])), {
    name: "Official Plan", doc_number: "DOC-7", description: "Plan body",
    security_level: "secret", urgency: "urgent", access_scope: "unit",
    author_unit_id: 3
  });
  assert.equal(draftCall[3][1], null);
  assert.equal(draftCall[3][2], null);
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "document.document", 77]);
  assert.ok(notifications.some((entry) => entry[1] === "ok"));
});
