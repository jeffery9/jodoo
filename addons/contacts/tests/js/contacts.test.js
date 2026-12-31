"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createHarness } = require("../../../../test/js/dom-harness");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/src/js/contacts.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/src/css/contacts.css"), "utf8");
const XML = fs.readFileSync(
  path.join(ADDON, "views/contacts_views.xml"), "utf8");
const TEMPLATES = fs.readFileSync(
  path.join(ADDON, "static/src/xml/contacts_directory.xml"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 20)); }

test("contacts addon declares partner and related views, client action, assets and its own JavaScript test", () => {
  const manifest = fs.readFileSync(path.join(ADDON, "manifest.toml"), "utf8");
  assert.match(manifest, /depends\s*=\s*\["base", "web"\]/);
  assert.match(manifest, /data\s*=\s*\["views\/contacts_views\.xml"\]/);
  assert.match(manifest, /"static\/src\/css\/contacts\.css"/);
  assert.match(manifest, /"static\/src\/js\/contacts\.js"/);
  assert.match(manifest, /js\s*=\s*\["tests\/js\/contacts\.test\.js"\]/);
  assert.match(XML, /<kanban js_class="contacts_partner_board" default_group_by="company_type">/);
  assert.match(XML, /<record id="action_contacts_directory" model="ir\.actions\.client">/);
  assert.match(XML, /<field name="tag">contacts\.directory<\/field>/);
  assert.match(XML, /<field name="web_icon">lucide:users<\/field>/);
  assert.match(XML, /<record id="menu_contacts" model="ir\.ui\.menu">/);
  for (const model of ["res.partner", "res.partner.category", "res.partner.industry",
    "res.partner.bank", "res.bank", "res.country", "res.country.state",
    "res.country.group", "res.company", "res.users"])
    assert.match(XML, new RegExp("<field name=\"model\">" + model.replace(/\./g, "\\.") + "</field>"));
  for (const model of ["res.partner", "res.partner.category", "res.partner.industry",
    "res.partner.bank", "res.bank", "res.country", "res.country.state",
    "res.country.group", "res.company", "res.users"])
    assert.match(XML, new RegExp("<field name=\"res_model\">" + model.replace(/\./g, "\\.") + "</field>"));
  assert.match(SOURCE, /sdk\.registry\.category\("views"\)\.add\("contacts_partner_board"/);
  assert.match(SOURCE, /jodooComponents\.register\("contacts\.directory"/);
  assert.match(SOURCE, /dataset\.loadViews\(PARTNER, \["list"\]\)/);
  assert.equal(SOURCE.includes("innerHTML"), false, "component must render via escaped fragments");
  assert.equal(/\beval\(/.test(SOURCE), false, "component must not evaluate code strings");
  assert.equal(/new\s+Function/.test(SOURCE), false, "component must not construct functions from strings");
  assert.equal(/https?:\/\//.test(SOURCE), false, "component must not load external URLs");
  assert.equal(/https?:\/\//.test(CSS), false, "styles must not load external URLs");
  assert.ok(CSS.includes("var(--odoo-purple)"), "addon styles consume the community palette token");
  assert.match(manifest, /"static\/src\/xml\/contacts_directory\.xml"/);
  for (const name of ["contacts.Directory", "contacts.Tiles", "contacts.Partners",
    "contacts.Categories", "contacts.Industries"]) {
    assert.ok(TEMPLATES.includes('t-name="' + name + '"'), "missing template " + name);
  }
  assert.equal(/^\s{4}html\(\) \{/m.test(SOURCE), false,
    "Contacts components must render from QWeb templates instead of html() overrides");
  assert.ok(SOURCE.includes('static get template() { return "contacts.Directory"; }'));
  assert.ok(SOURCE.includes('this.add(new ContactsPartners({ directory: this }, env), "partners")'));
  for (const slot of ["tiles", "partners", "categories", "industries"])
    assert.ok(TEMPLATES.includes('data-slot="' + slot + '"'), "missing slot " + slot);
});

test("contacts partner board decorates arch-driven kanban columns with escaped partner badges", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "contacts.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("contacts_partner_board"), true);
  const arch = '<kanban js_class="contacts_partner_board" default_group_by="company_type">'
    + '<field name="name"/><field name="company_type"/><field name="type"/>'
    + '<field name="is_company"/><field name="industry_id"/><field name="city"/>'
    + '<field name="country_id"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView);
  assert.equal(descr.type, "kanban");
  const fields = {
    name: { type: "char", string: "Name" },
    company_type: { type: "selection", string: "Company Type",
      selection: [["person", "Person"], ["company", "Company"]] },
    type: { type: "selection", string: "Address Type",
      selection: [["contact", "Contact"], ["invoice", "Invoice"]] },
    is_company: { type: "boolean", string: "Is a Company" },
    industry_id: { type: "many2one", string: "Industry",
      comodel: "res.partner.industry" },
    city: { type: "char", string: "City" },
    country_id: { type: "many2one", string: "Country", comodel: "res.country" }
  };
  const records = [{
    id: 21, display_name: "Alice <Partner>", name: "Alice <Partner>",
    company_type: "company", type: "invoice", is_company: true,
    industry_id: 10, city: "<i>Capital</i>", country_id: 8
  }];
  const names = new sdk.DisplayNames({
    callKw: (model, method, args) => Promise.resolve(
      ((args && args[0] && args[0][0] && args[0][0][2]) || []).map((id) => [id,
        model === "res.partner.industry" ? "Aerospace & Defense"
          : model === "res.country" ? "Wonderland" : model + "#" + id]))
  });
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "res.partner",
    state: store.data,
    store: store,
    names: names,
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
    ["Person", "Company"]);
  const badge = (name) => root.querySelector(".o_contacts_badge.o_contacts_" + name);
  assert.equal(badge("company_type").textContent, "Company");
  assert.equal(badge("type").textContent, "Invoice");
  assert.equal(badge("is_company").textContent, "Company");
  assert.equal(badge("industry_id").textContent, "Aerospace & Defense");
  assert.equal(badge("city").textContent, "<i>Capital</i>");
  assert.equal(badge("country_id").textContent, "Wonderland");
  assert.equal(h.html("content").includes("<i>Capital</i>"), false,
    "badge values must be HTML-escaped");
  assert.match(h.html("content"), /&lt;i>Capital&lt;\/i>/);
});

test("contacts directory loads model counts and partner cards, escapes values and opens views and forms", async () => {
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
  vm.runInContext(SOURCE, h.sandbox, { filename: "contacts.js" });
  assert.equal(typeof registered["contacts.directory"].mount, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.ContactsDirectory, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.ContactsPartnerBoard, "function");

  const calls = [];
  const opened = [];
  const counts = {
    "res.partner": 2, "res.partner.category": 1, "res.partner.industry": 1,
    "res.partner.bank": 1, "res.bank": 1, "res.country": 1,
    "res.country.state": 1, "res.country.group": 1, "res.company": 1, "res.users": 1
  };
  const fields = {
    name: { type: "char", string: "Name" },
    complete_name: { type: "char", string: "Complete Name" },
    company_type: { type: "selection", string: "Company Type",
      selection: [["person", "Person"], ["company", "Company"]] },
    type: { type: "selection", string: "Address Type",
      selection: [["contact", "Contact"], ["invoice", "Invoice"]] },
    is_company: { type: "boolean", string: "Is a Company" },
    email: { type: "char", string: "Email" },
    phone: { type: "char", string: "Phone" },
    function: { type: "char", string: "Job Position" },
    city: { type: "char", string: "City" },
    company_id: { type: "many2one", string: "Company", comodel: "res.company" },
    country_id: { type: "many2one", string: "Country", comodel: "res.country" },
    category_id: { type: "many2many", string: "Tags", comodel: "res.partner.category" },
    industry_id: { type: "many2one", string: "Industry", comodel: "res.partner.industry" }
  };
  const partners = [
    { id: 11, name: "Alice <Partner>", complete_name: "Alice <Partner>",
      company_type: "company", type: "invoice", is_company: true,
      email: "alice@example.com", phone: "<b>+1</b>", function: "Buyer",
      city: "Capital", company_id: 7, country_id: 8, category_id: [9], industry_id: 10 },
    { id: 12, name: "Bob Person", complete_name: "Bob Person",
      company_type: "person", type: "contact", is_company: false,
      email: "bob@example.com", phone: "", function: "",
      city: "", company_id: null, country_id: null, category_id: [], industry_id: null }
  ];
  const categories = [{ id: 9, name: "VIP <tag>", color: 3, active: true }];
  const industries = [{ id: 10, name: "Aerospace", full_name: "Aerospace & Defense", active: true }];
  const dataset = {
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: fields });
    },
    searchRead(model, domain, fieldsRequested, sort, limit, offset) {
      calls.push(["searchRead", model, JSON.parse(JSON.stringify(fieldsRequested)),
        sort, limit, offset]);
      if (fieldsRequested.length === 1 && fieldsRequested[0] === "id")
        return Promise.resolve({ records: [{ id: 1 }], total: counts[model] || 0 });
      if (model === "res.partner")
        return Promise.resolve({ records: partners, total: partners.length });
      if (model === "res.partner.category")
        return Promise.resolve({ records: categories, total: categories.length });
      if (model === "res.partner.industry")
        return Promise.resolve({ records: industries, total: industries.length });
      return Promise.resolve({ records: [], total: 0 });
    }
  };
  const names = new sdk.DisplayNames({
    callKw(model, method, args) {
      calls.push(["names", model, method]);
      const labels = {
        "res.company": { 7: "Alpha <Corp>" },
        "res.country": { 8: "Wonderland" },
        "res.partner.category": { 9: "VIP <tag>" },
        "res.partner.industry": { 10: "Aerospace & Defense" }
      };
      const ids = (args && args[0] && args[0][0] && args[0][0][2]) || (args && args[0]) || [];
      return Promise.resolve(ids.map((id) => [id,
        (labels[model] && labels[model][id]) || model + "#" + id]));
    }
  });
  const jodoo = {
    dataset: dataset,
    names: names,
    notify: () => {},
    openForm: (model, id) => opened.push(["form", model, id]),
    ui: { openView: (model, modes, domain) => opened.push(["view", model, modes, domain]) }
  };
  const component = registered["contacts.directory"].mount(
    h.byId("content"), { name: "Directory" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  assert.match(root.textContent, /Contacts Directory/);
  assert.equal(root.querySelectorAll(".o_contacts_tile").length, 10);
  const tile = (model) => root.querySelector('.o_contacts_tile[data-model="' + model + '"]');
  assert.equal(tile("res.partner").querySelector(".o_contacts_tile_count").textContent, "2");
  assert.equal(tile("res.users").querySelector(".o_contacts_tile_count").textContent, "1");
  assert.equal(root.querySelectorAll(".o_contacts_partner_card").length, 2);
  const card = root.querySelector('.o_contacts_partner_card[data-id="11"]');
  assert.equal(card.querySelector(".o_contacts_partner_name").textContent, "Alice <Partner>");
  const cardBadge = (name) => card.querySelector(".o_contacts_badge.o_contacts_" + name);
  assert.equal(cardBadge("company_type").textContent, "Company");
  assert.equal(cardBadge("type").textContent, "Invoice");
  assert.equal(cardBadge("is_company").textContent, "Company");
  assert.equal(cardBadge("industry_id").textContent, "Aerospace & Defense");
  assert.equal(cardBadge("city").textContent, "Capital");
  assert.equal(cardBadge("country_id").textContent, "Wonderland");
  assert.match(card.querySelector(".o_contacts_partner_meta").textContent,
    /Email: alice@example\.com/);
  assert.equal(root.querySelector(".o_contacts_tag").textContent, "VIP <tag>");
  assert.match(root.querySelector(".o_contacts_industry").textContent,
    /Aerospace & Defense/);
  assert.equal(h.html("content").includes("<Partner>"), false,
    "partner names must be HTML-escaped");
  assert.equal(h.html("content").includes("<b>+1</b>"), false,
    "partner fields must be HTML-escaped");
  assert.equal(h.html("content").includes("<tag>"), false,
    "tag names must be HTML-escaped");
  assert.match(h.html("content"), /Alice &lt;Partner>/);
  assert.match(h.html("content"), /&lt;b>\+1&lt;\/b>/);
  for (const model of ["res.company", "res.country", "res.partner.category",
    "res.partner.industry"])
    assert.ok(calls.some((call) => call[0] === "names" && call[1] === model),
      "display names must load for " + model);
  assert.ok(calls.some((call) => call[0] === "loadViews"
    && call[1] === "res.partner"));

  root.querySelector('.o_contacts_tile[data-model="res.partner"]').click();  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["view", "res.partner", "list,kanban,form,search", []]);
  root.querySelector('.o_contacts_partner_card[data-id="11"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "res.partner", 11]);
  root.querySelector('.o_contacts_tag[data-id="9"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "res.partner.category", 9]);
  root.querySelector('.o_contacts_industry[data-id="10"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "res.partner.industry", 10]);
  const before = opened.length;
  component.onAction("open-model", null, { dataset: { model: "evil.drop" } });
  component.onAction("open-record", null, { dataset: { model: "evil.drop", id: "1" } });
  assert.equal(opened.length, before, "unknown models must not be opened");
  root.querySelector(".o_contacts_header_actions")
    .querySelector('button[data-action="refresh"]').click();
  await tick(40);
  assert.equal(calls.filter((call) => call[0] === "loadViews").length, 2);
});

test("contacts directory reports an unavailable dataset without crashing", async () => {
  const h = createHarness({ deferApp: true });
  const registered = {};
  h.sandbox.jodooComponents = {
    register(tag, component) { registered[tag] = component; return this; }
  };
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "contacts.js" });
  registered["contacts.directory"].mount(h.byId("content"), {}, {});
  await tick();
  const root = h.byId("content");
  assert.ok(root.querySelector(".o_contacts_error"));
  assert.match(root.querySelector(".o_contacts_error").textContent,
    /Dataset is unavailable/);
});
