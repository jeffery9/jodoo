"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createHarness } = require("../../../../test/js/dom-harness");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/src/js/message_center.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/src/css/message_center.css"), "utf8");
const XML = fs.readFileSync(
  path.join(ADDON, "views/message_center_views.xml"), "utf8");
const TEMPLATES = fs.readFileSync(
  path.join(ADDON, "static/src/xml/message_center.xml"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 20)); }

test("message_center addon declares views, client action, assets and its own JavaScript test", () => {
  const manifest = fs.readFileSync(path.join(ADDON, "manifest.toml"), "utf8");
  assert.match(manifest, /depends\s*=\s*\["base", "mail", "hr", "web"\]/);
  assert.match(manifest, /data\s*=\s*\["views\/message_center_views\.xml"\]/);
  assert.match(manifest, /"static\/src\/css\/message_center\.css"/);
  assert.match(manifest, /"static\/src\/js\/message_center\.js"/);
  assert.match(manifest, /js\s*=\s*\["tests\/js\/message_center\.test\.js"\]/);
  assert.match(XML, /<kanban js_class="message_inbox_board" default_group_by="state">/);
  assert.match(XML, /<record id="action_message_center_inbox" model="ir\.actions\.client">/);
  assert.match(XML, /<field name="tag">message_center\.inbox<\/field>/);
  assert.match(XML, /<record id="menu_message_center" model="ir\.ui\.menu">/);
  assert.match(SOURCE, /sdk\.registry\.category\("views"\)\.add\("message_inbox_board"/);
  assert.match(SOURCE, /jodooComponents\.register\("message_center\.inbox"/);
  assert.match(SOURCE, /dataset\.callKw\(MODEL, "center_list"/);
  assert.match(SOURCE, /dataset\.callKw\(MODEL, "open_message"/);
  assert.equal(SOURCE.includes("innerHTML"), false, "component must render via escaped fragments");
  assert.equal(/\beval\(/.test(SOURCE), false, "component must not evaluate code strings");
  assert.equal(/new\s+Function/.test(SOURCE), false, "component must not construct functions from strings");
  assert.equal(/https?:\/\//.test(SOURCE), false, "component must not load external URLs");
  assert.equal(/https?:\/\//.test(CSS), false, "styles must not load external URLs");
  assert.ok(CSS.includes("var(--odoo-purple)"), "addon styles consume the community palette token");
  assert.match(manifest, /"static\/src\/xml\/message_center\.xml"/);
  for (const name of ["message_center.Inbox", "message_center.Filters",
    "message_center.List", "message_center.Detail"]) {
    assert.ok(TEMPLATES.includes('t-name="' + name + '"'), "missing template " + name);
  }
  assert.equal(/^\s{4}html\(\) \{/m.test(SOURCE), false,
    "Message center components must render from QWeb templates instead of html() overrides");
  assert.ok(SOURCE.includes('static get template() { return "message_center.Inbox"; }'));
  assert.ok(SOURCE.includes('this.add(new MessageFilters({ inbox: this }, env), "filters")'));
  for (const slot of ["filters", "list", "detail"])
    assert.ok(TEMPLATES.includes('data-slot="' + slot + '"'), "missing slot " + slot);
});

test("message inbox board decorates arch-driven kanban cards with metadata badges and escaped values", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "message_center.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("message_inbox_board"), true);
  const arch = '<kanban js_class="message_inbox_board" default_group_by="state">'
    + '<field name="envelope_id"/><field name="channel"/><field name="sender"/>'
    + '<field name="subject"/><field name="state"/><field name="access_scope"/>'
    + '<field name="owner_id"/><field name="assigned_unit_id"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView);
  assert.equal(descr.type, "kanban");
  const fields = {
    envelope_id: { type: "char", string: "Envelope" },
    channel: { type: "char", string: "Channel" },
    sender: { type: "char", string: "Sender" },
    subject: { type: "char", string: "Subject" },
    state: { type: "selection", string: "State",
      selection: [["received", "Just Received"], ["routed", "Routed to Ticket"]] },
    access_scope: { type: "selection", string: "Scope",
      selection: [["private", "Owner Only"], ["unit", "Unit Members"]] },
    owner_id: { type: "many2one", string: "Owner", comodel: "res.users" },
    assigned_unit_id: { type: "many2one", string: "Assigned unit", comodel: "hr.org.unit" }
  };
  const records = [{
    id: 11, display_name: "ENV-11", envelope_id: "ENV-11",
    channel: "<b>email</b>", sender: "<script>alert(1)</script>",
    subject: "Notice", state: "received", access_scope: "private",
    owner_id: 2, assigned_unit_id: 4
  }];
  const names = new sdk.DisplayNames({
    callKw: (model, method, args) => Promise.resolve(
      ((args && args[0] && args[0][0] && args[0][0][2]) || []).map((id) => [id,
        model === "res.users" ? "Owner " + id : "Unit " + id]))
  });
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "mail.inbound.message",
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
    ["Just Received", "Routed to Ticket"]);
  assert.equal(root.querySelector(".o_message_badge.o_message_access_scope").textContent,
    "Owner Only");
  assert.equal(root.querySelector(".o_message_badge.o_message_owner_id").textContent,
    "Owner 2");
  assert.equal(root.querySelector(".o_message_badge.o_message_assigned_unit_id").textContent,
    "Unit 4");
  const channelBadge = root.querySelector(".o_message_badge.o_message_channel");
  assert.equal(channelBadge.textContent, "<b>email</b>");
  assert.equal(h.html("content").includes("<b>email</b>"), false,
    "badge values must be HTML-escaped");
  assert.match(h.html("content"), /&lt;b>email&lt;\/b>/);
});

test("message center inbox lists safe summaries, opens linked records and delegates access actions", async () => {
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
  vm.runInContext(SOURCE, h.sandbox, { filename: "message_center.js" });
  assert.equal(typeof registered["message_center.inbox"].mount, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.MessageCenterInbox, "function");

  const calls = [];
  const notifications = [];
  const opened = [];
  const fields = {
    envelope_id: { type: "char", string: "Envelope" },
    channel: { type: "char", string: "Channel" },
    sender: { type: "char", string: "Sender" },
    subject: { type: "char", string: "Subject" },
    state: { type: "selection", string: "State",
      selection: [["received", "Received"], ["routed", "Routed"]] },
    access_scope: { type: "selection", string: "Access Scope",
      selection: [["public", "Public"], ["unit", "Unit"], ["private", "Private"]] },
    owner_id: { type: "many2one", string: "Owner", comodel: "res.users" },
    assigned_unit_id: { type: "many2one", string: "Assigned Unit", comodel: "hr.org.unit" }
  };
  const summaries = [
    { id: 101, envelope_id: "ENV-1", channel: "email", sender: "Alice",
      subject: "<script>alert(1)</script>", state: "received",
      access_scope: "private", owner_id: 2, assigned_unit_id: 4 },
    { id: 102, envelope_id: "ENV-2", channel: "sms", sender: "Bob",
      subject: "SMS notice", state: "routed",
      access_scope: "unit", owner_id: 3, assigned_unit_id: 5 }
  ];
  const detail = {
    id: 101, envelope_id: "ENV-1", channel: "email", sender: "Alice",
    recipients: ["bob@example.com", "carol@example.com"],
    subject: "<script>alert(1)</script>",
    body: "<img src=x onerror=alert(2)>\nLine two",
    correlation_id: "corr-1", state: "received", access_scope: "private",
    owner_id: 2, assigned_unit_id: 4,
    route_model: "todo.task", route_res_id: 5,
    linked_records: [
      { model: "todo.task", res_id: 5, name: "Ticket <unsafe>",
        accessible: true, missing: false },
      { model: "todo.task", res_id: 6, name: "LEAKED SECRET NAME",
        accessible: false, missing: false },
      { model: "todo.task", res_id: 7, name: null,
        accessible: false, missing: true }
    ]
  };
  const dataset = {
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: fields });
    },
    callKw(model, method, args, kwargs) {
      calls.push(["callKw", model, method, JSON.parse(JSON.stringify(args || [])),
        JSON.parse(JSON.stringify(kwargs || {}))]);
      if (method === "center_list") {
        const channel = args && args[0];
        const state = args && args[1];
        const rows = summaries.filter((row) =>
          (!channel || row.channel === channel) && (!state || row.state === state));
        return Promise.resolve(rows);
      }
      if (method === "open_message") {
        return Promise.resolve(detail);
      }
      return Promise.resolve(true);
    }
  };
  const names = new sdk.DisplayNames({
    callKw: (model, method, args) => Promise.resolve(
      ((args && args[0] && args[0][0] && args[0][0][2]) || []).map((id) => [id,
        model === "res.users" ? "Owner " + id : "Unit " + id]))
  });
  const jodoo = {
    dataset: dataset,
    names: names,
    notify: (message, level) => notifications.push([message, level]),
    openForm: (model, id) => opened.push(["form", model, id]),
    ui: { openView: (model, modes, domain) => opened.push(["view", model, modes, domain]) }
  };
  registered["message_center.inbox"].mount(h.byId("content"), { name: "Inbox" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const firstList = calls.filter((call) => call[2] === "center_list")[0];
  assert.deepEqual(firstList[3], ["", "", 100]);
  assert.match(h.html("content"), /Message Center Inbox/);
  const cards = root.querySelectorAll(".o_message_card");
  assert.equal(cards.length, 2);
  assert.equal(root.querySelector(".o_message_channel").textContent, "email");
  assert.equal(root.querySelector(".o_message_state").textContent, "Received");
  assert.equal(root.querySelector(".o_message_subject").textContent, "<script>alert(1)</script>");
  assert.equal(h.html("content").includes("<script>alert(1)</script>"), false,
    "summaries must be HTML-escaped");

  root.querySelector('[data-action="filter-channel"][data-channel="sms"]').click();
  await tick(40);
  const filtered = calls.filter((call) => call[2] === "center_list").pop();
  assert.deepEqual(filtered[3], ["sms", "", 100]);
  assert.equal(root.querySelectorAll(".o_message_card").length, 1);
  assert.match(root.textContent, /SMS notice/);

  root.querySelector('[data-action="filter-channel"][data-channel=""]').click();
  await tick(40);
  root.querySelector('[data-action="open-message"][data-id="101"]').click();
  await tick(40);
  const openCall = calls.filter((call) => call[2] === "open_message").pop();
  assert.deepEqual(openCall[3], [[101]]);
  assert.equal(h.html("content").includes("<img src=x"), false,
    "message body must be HTML-escaped");
  assert.equal(h.html("content").includes("<script>"), false);
  assert.match(root.textContent, /Line two/);
  assert.match(root.textContent, /Ticket <unsafe>/);
  assert.equal(root.textContent.includes("LEAKED SECRET NAME"), false,
    "inaccessible linked records must not leak a name");
  assert.match(root.textContent, /Restricted record/);
  assert.match(root.textContent, /Missing record/);
  assert.equal(root.querySelectorAll('[data-action="open-linked"]').length, 1,
    "only accessible linked records are actionable");

  root.querySelector('[data-action="open-linked"][data-res-id="5"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "todo.task", 5]);
  root.querySelector('[data-action="open-access"][data-id="101"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["view", "mail.inbound.message.access", "list,form,search",
      [["message_id", "=", 101]]]);
  root.querySelector('[data-action="open-message-form"][data-id="101"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "mail.inbound.message", 101]);
});
