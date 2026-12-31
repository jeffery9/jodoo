"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createHarness } = require("../../../../test/js/dom-harness");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/src/js/mail_components.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/src/css/mail_components.css"), "utf8");
const XML = fs.readFileSync(
  path.join(ADDON, "views/mail_views.xml"), "utf8");
const TEMPLATES = fs.readFileSync(
  path.join(ADDON, "static/src/xml/mail_views.xml"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 20)); }

function registerMock(h) {
  const registered = {};
  h.sandbox.jodooComponents = {
    register(tag, component) {
      if (!tag || !component || typeof component.mount !== "function")
        throw new Error("invalid client component");
      registered[tag] = component;
      return this;
    },
    get(tag) { return registered[tag] || null; }
  };
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "mail_components.js" });
  return registered;
}

const FIELDS = {
  "mail.message": {
    subject: { type: "char", string: "Subject" },
    body: { type: "text", string: "Body" },
    message_type: { type: "selection", string: "Type",
      selection: [["comment", "Comment"], ["notification", "Notification"],
        ["email", "Email"]] },
    date: { type: "datetime", string: "Date" },
    tracked_field: { type: "char", string: "Tracked field" },
    old_value: { type: "char", string: "Old value" },
    new_value: { type: "char", string: "New value" },
    author_id: { type: "many2one", string: "Author", comodel: "res.partner" }
  },
  "mail.followers": {
    partner_id: { type: "many2one", string: "Partner", comodel: "res.partner" },
    subtype: { type: "char", string: "Subtype" }
  },
  "mail.activity": {
    res_model: { type: "char", string: "Record model" },
    res_id: { type: "integer", string: "Record ID" },
    activity_type_id: { type: "many2one", string: "Type",
      comodel: "mail.activity.type" },
    summary: { type: "char", string: "Summary" },
    date_deadline: { type: "date", string: "Deadline" },
    user_id: { type: "many2one", string: "Assigned to", comodel: "res.users" },
    state: { type: "selection", string: "State",
      selection: [["planned", "Planned"], ["done", "Done"],
        ["cancelled", "Cancelled"]] }
  },
  "mail.activity.type": {
    name: { type: "char", string: "Name" },
    summary: { type: "char", string: "Summary" },
    days_to_deadline: { type: "integer", string: "Days" }
  },
  "mail.channel": {
    name: { type: "char", string: "Name" },
    description: { type: "text", string: "Description" },
    channel_type: { type: "selection", string: "Type",
      selection: [["channel", "Channel"], ["chat", "Chat"], ["group", "Group"]] },
    active: { type: "boolean", string: "Active" }
  }
};

function datasetFor(calls, searchRead, callKw) {
  return {
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: FIELDS[model] || {} });
    },
    searchRead(model, domain, fields, sort, limit, offset) {
      calls.push(["searchRead", model, JSON.parse(JSON.stringify(domain || [])),
        JSON.parse(JSON.stringify(fields || [])), sort, limit, offset]);
      return Promise.resolve(searchRead(model, domain || []));
    },
    callKw(model, method, args, kwargs) {
      calls.push(["callKw", model, method, JSON.parse(JSON.stringify(args || [])),
        JSON.parse(JSON.stringify(kwargs || {}))]);
      return callKw ? callKw(model, method, args || [], kwargs || {})
        : Promise.resolve(true);
    }
  };
}

function namesFor(rows) {
  return new (function DisplayNames() {
    this.format = function (model, value, meta) {
      const m = meta || {};
      if (m.type === "selection") {
        const options = (m.selection || []).map((s) => Array.isArray(s)
          ? [s[0], s[1] || s[0]] : [s, s]);
        const found = options.find(([code]) => String(code) === String(value));
        return found ? String(found[1]) : String(value);
      }
      if (m.type === "many2one") {
        const id = Number(value);
        const name = rows[m.comodel || model] && rows[m.comodel || model][id];
        return name == null ? "#" + id : String(name);
      }
      return String(value);
    };
    this.load = function () { return Promise.resolve(); };
  })();
}

test("mail addon declares chatter, activity and discuss views, client actions, menus, assets and its own JavaScript test", () => {
  const manifest = fs.readFileSync(path.join(ADDON, "manifest.toml"), "utf8");
  assert.match(manifest, /depends\s*=\s*\["base", "web"\]/);
  assert.match(manifest, /data\s*=\s*\["data\/mail_models\.xml", "views\/mail_views\.xml"\]/);
  assert.match(manifest, /"static\/src\/css\/mail_components\.css"/);
  assert.match(manifest, /"static\/src\/js\/mail_components\.js"/);
  assert.match(manifest, /"static\/src\/xml\/mail_views\.xml"/);
  assert.match(manifest, /js\s*=\s*\["tests\/js\/mail_components\.test\.js"\]/);
  assert.match(XML, /<kanban js_class="mail_activity_board" default_group_by="state">/);
  for (const tag of ["mail.chatter", "mail.activity", "mail.discuss"]) {
    assert.match(XML, new RegExp('<field name="tag">' + tag.replace(/\./g, "\\.") + "</field>"));
  }
  assert.match(XML, /<record id="action_mail_chatter" model="ir\.actions\.client">/);
  assert.match(XML, /<record id="action_mail_activities" model="ir\.actions\.client">/);
  assert.match(XML, /<record id="action_mail_discuss" model="ir\.actions\.client">/);
  for (const model of ["mail.message", "mail.followers", "mail.activity",
    "mail.activity.type", "mail.channel"]) {
    assert.match(XML, new RegExp('<field name="model">'
      + model.replace(/\./g, "\\.") + "</field>"));
  }
  for (const resModel of ["mail.message", "mail.followers", "mail.activity",
    "mail.activity.type", "mail.channel"]) {
    assert.match(XML, new RegExp('<field name="res_model">'
      + resModel.replace(/\./g, "\\.") + "</field>"));
  }
  assert.match(XML, /<record id="menu_mail" model="ir\.ui\.menu">/);
  assert.match(XML, /<field name="web_icon">lucide:message-square<\/field>/);
  assert.match(SOURCE, /sdk\.registry\.category\("views"\)\.add\("mail_activity_board"/);
  assert.match(SOURCE, /jodooComponents\.register\("mail\.chatter"/);
  assert.match(SOURCE, /jodooComponents\.register\("mail\.activity"/);
  assert.match(SOURCE, /jodooComponents\.register\("mail\.discuss"/);
  assert.match(SOURCE, /dataset\.callKw\(target\.model, "message_post"/);
  assert.match(SOURCE, /dataset\.callKw\(CHANNEL, "message_post"/);
  assert.match(SOURCE, /dataset\.callKw\(model, "activity_schedule"/);
  assert.match(SOURCE, /dataset\.callKw\(CHANNEL, "create"/);
  assert.equal(SOURCE.includes("innerHTML"), false,
    "component must render via QWeb and delegate HTML editing to runtime.HtmlEditor");
  assert.equal(/\beval\(/.test(SOURCE), false, "component must not evaluate code strings");
  assert.equal(/new\s+Function/.test(SOURCE), false,
    "component must not construct functions from strings");
  assert.equal(/https?:\/\//.test(SOURCE), false, "component must not load external URLs");
  assert.equal(/https?:\/\//.test(CSS), false, "styles must not load external URLs");
  assert.ok(CSS.includes("var(--odoo-purple)"),
    "addon styles consume the community palette token");
});

test("mail activity board decorates arch-driven kanban columns with metadata badges and escaped values", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  vm.runInContext(SOURCE, h.sandbox, { filename: "mail_components.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("mail_activity_board"), true);
  const arch = '<kanban js_class="mail_activity_board" default_group_by="state">'
    + '<field name="res_model"/><field name="res_id"/><field name="activity_type_id"/>'
    + '<field name="summary"/><field name="date_deadline"/><field name="user_id"/>'
    + '<field name="state"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView);
  assert.equal(descr.type, "kanban");
  const fields = {
    res_model: { type: "char", string: "Record model" },
    res_id: { type: "integer", string: "Record ID" },
    activity_type_id: { type: "many2one", string: "Type",
      comodel: "mail.activity.type" },
    summary: { type: "char", string: "Summary" },
    date_deadline: { type: "date", string: "Deadline" },
    user_id: { type: "many2one", string: "Assigned to", comodel: "res.users" },
    state: { type: "selection", string: "State",
      selection: [["planned", "To Do"], ["done", "Completed"]] }
  };
  const records = [{
    id: 4, res_model: "mail.channel", res_id: 2, activity_type_id: 6,
    summary: "<img src=x onerror=alert(1)>", date_deadline: "2026-03-03",
    user_id: 1, state: "planned"
  }];
  const names = new sdk.DisplayNames({
    callKw: (model, method, args) => Promise.resolve(
      ((args && args[0] && args[0][0] && args[0][0][2]) || []).map((id) => [id,
        model === "mail.activity.type" ? "Phone Call" : "Owner " + id]))
  });
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "mail.activity",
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
    ["To Do", "Completed"]);
  assert.equal(root.querySelector(".o_mail_activity_badge.o_mail_activity_state").textContent,
    "To Do");
  assert.equal(root.querySelector(".o_mail_activity_badge.o_mail_activity_activity_type_id")
    .textContent, "Phone Call");
  assert.equal(root.querySelector(".o_mail_activity_badge.o_mail_activity_date_deadline")
    .textContent, "2026-03-03");
  assert.equal(root.querySelector(".o_mail_activity_badge.o_mail_activity_summary").textContent,
    "<img src=x onerror=alert(1)>");
  assert.equal(h.html("content").includes("<img src=x"), false,
    "badge values must be HTML-escaped");
  assert.match(h.html("content"), /&lt;img src=x/);
});

test("mail chatter renders escaped metadata and sanitized rich HTML bodies and delegates post, subscribe and completion", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  assert.equal(typeof registered["mail.chatter"].mount, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.MailChatter, "function");

  const calls = [];
  const notifications = [];
  const opened = [];
  const dataset = datasetFor(calls, (model, domain) => {
    if (model === "mail.message") return { records: [{
      id: 1, subject: "Status <changed>", body: "state: open -> done",
      message_type: "notification", tracked_field: "state",
      old_value: "open", new_value: "done", author_id: 5
    }, { id: 2, subject: "",
      body: '<p>Hello <b>world</b> '
        + '<a href="https://example.com/a" title="Link" onclick="alert(2)">link</a> '
        + '<a href="javascript:alert(3)">bad</a> <i>tail</p>'
        + '<script>alert(1)</script><img src=x onerror=alert(4)>',
      message_type: "comment", author_id: 5 }] };
    if (model === "mail.followers") return { records: [{ id: 3, partner_id: 5 }] };
    if (model === "mail.activity") return { records: [{
      id: 9, activity_type_id: 6, summary: "<b>Call back</b>",
      date_deadline: "2026-03-05", user_id: 1, state: "planned" }] };
    if (model === "res.partner") return { records: [{ id: 5, name: "Alice <Partner>" }] };
    if (model === "mail.activity.type") return { records: [
      { id: 6, name: "Phone Call", summary: "Call", days_to_deadline: 2 }
    ] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "res.partner": { 5: "Alice" },
      "mail.activity.type": { 6: "Phone Call" } }),
    notify: (message, level) => notifications.push([message, level]),
    openForm: (model, id) => opened.push(["form", model, id])
  };
  const payload = { name: "Chatter", params: { model: "mail.thread.test", res_id: 7 } };
  registered["mail.chatter"].mount(h.byId("content"), payload, jodoo);
  await tick(40);
  const root = h.byId("content");
  const messageCall = calls.find((call) => call[0] === "searchRead"
    && call[1] === "mail.message");
  assert.deepEqual(messageCall[2], [["model", "=", "mail.thread.test"],
    ["res_id", "=", 7]]);
  assert.match(h.html("content"), /Chatter/);
  assert.match(root.textContent, /Status <changed>/);
  assert.match(root.textContent, /state: open → done/);
  assert.equal(root.querySelectorAll(".o_mail_chatter_message").length, 2);
  const rich = root.querySelectorAll(".o_mail_chatter_body")[1];
  assert.ok(rich, "message bodies with HTML render a body element");
  assert.equal(root.querySelectorAll(".o_mail_chatter_body p b")[0].textContent, "world");
  const goodLink = rich.querySelector("a");
  assert.equal(goodLink.textContent, "link");
  assert.equal(goodLink.getAttribute("href"), "https://example.com/a");
  assert.equal(goodLink.getAttribute("title"), "Link");
  assert.equal(goodLink.getAttribute("target"), "_blank");
  assert.equal(goodLink.getAttribute("rel"), "noopener noreferrer");
  assert.equal(goodLink.getAttribute("onclick"), null, "event handler attributes are stripped");
  const badLink = rich.querySelectorAll("a")[1];
  assert.equal(badLink.textContent, "bad");
  assert.equal(badLink.getAttribute("href"), null, "unsafe URL schemes are dropped");
  assert.equal(rich.querySelector("i").textContent, "tail", "unclosed tags are closed");
  const chatterHtml = h.html("content");
  assert.equal(chatterHtml.includes("<script"), false, "script elements are dropped");
  assert.equal(chatterHtml.includes("alert(1)"), false, "script contents are dropped");
  assert.equal(chatterHtml.includes("<img"), false, "image tags are not allowed");
  assert.equal(chatterHtml.includes("onerror"), false, "inline handlers are stripped");
  assert.equal(chatterHtml.includes("onclick"), false, "inline handlers are stripped");
  assert.equal(chatterHtml.includes("javascript:"), false, "javascript URLs are stripped");
  assert.match(chatterHtml, /<p>Hello <b>world<\/b>/, "allowed rich HTML is rendered");
  const timeline = root.querySelector(".o_mail_thread .o_thread");
  assert.ok(timeline, "chatter messages render inside an Odoo mail thread");
  assert.equal(timeline.querySelectorAll(".o_thread_message").length, 2);
  assert.ok(root.querySelector(".o_thread_message_sidebar"), "thread messages have an avatar and date sidebar");
  assert.match(CSS, /\.o_chatter_messages \.o_thread_message\{[^}]*border-bottom/,
    "Odoo thread messages are separated by a subtle bottom border");
  assert.equal(root.querySelectorAll(".o_mail_follower").length, 1);
  assert.equal(root.querySelector(".o_mail_follower_name").textContent, "Alice");
  assert.equal(root.querySelector(".o_mail_chatter_activity_summary").textContent,
    "<b>Call back</b>");
  assert.equal(h.html("content").includes("<b>Call back</b>"), false);

  const select = root.querySelector('[data-action="follower-partner"]');
  select.value = "5";
  root.querySelector('[data-action="subscribe"]').click();
  await tick(30);
  const subscribeCall = calls.filter((call) => call[2] === "message_subscribe").pop();
  assert.deepEqual(subscribeCall.slice(0, 4),
    ["callKw", "mail.thread.test", "message_subscribe", [[7], [5]]]);

  root.querySelector('[data-action="unsubscribe"][data-partner-id="5"]').click();
  await tick(30);
  const unsubscribeCall = calls.filter((call) => call[2] === "message_unsubscribe").pop();
  assert.deepEqual(unsubscribeCall.slice(0, 4),
    ["callKw", "mail.thread.test", "message_unsubscribe", [[7], [5]]]);

  root.querySelector('[data-action="activity-done"][data-id="9"]').click();
  await tick(30);
  const doneCall = calls.filter((call) => call[2] === "action_done").pop();
  assert.deepEqual(doneCall.slice(0, 4),
    ["callKw", "mail.activity", "action_done", [[9]]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity done" && entry[1] === "ok"));

  root.querySelector('[data-action="toggle-schedule"]').click();
  await tick(20);
  const scheduleForm = root.querySelector(".o_mail_chatter_schedule");
  assert.ok(scheduleForm, "chatter activity panel offers scheduling");
  assert.equal(root.querySelector('[data-action="toggle-schedule"]').textContent, "Close");
  scheduleForm.querySelector('[name="activity_type_id"]').value = "6";
  scheduleForm.querySelector('[name="summary"]').value = "Call back tomorrow";
  scheduleForm.querySelector('[name="date_deadline"]').value = "2026-03-06";
  scheduleForm.querySelector('[name="user_id"]').value = "1";
  root.querySelector('[data-action="schedule"]').click();
  await tick(40);
  const scheduleCall = calls.filter((call) => call[2] === "activity_schedule").pop();
  assert.deepEqual(scheduleCall.slice(0, 4),
    ["callKw", "mail.thread.test", "activity_schedule",
      [[7], 6, "Call back tomorrow", "2026-03-06", 1]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity scheduled"
    && entry[1] === "ok"));
  assert.equal(root.querySelector(".o_mail_chatter_schedule"), null,
    "schedule form closes after scheduling");

  const body = root.querySelector('[data-action="chatter-body"]');
  body.innerHTML = "We are on it";
  root.querySelector('[data-action="composer-mode"][data-mode="comment"]').click();
  root.querySelector('[data-action="post"]').click();
  await tick(40);
  const postCall = calls.filter((call) => call[2] === "message_post").pop();
  assert.deepEqual(postCall.slice(0, 4),
    ["callKw", "mail.thread.test", "message_post",
      [[7], "We are on it", "mail.mt_comment", ""]]);
  assert.ok(notifications.some((entry) => entry[0] === "Message posted"));

  root.querySelector('[data-action="open-target"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened)), [["form", "mail.thread.test", 7]]);

  const emptyRoot = h.document.createElement("div");
  emptyRoot.setAttribute("id", "empty");
  h.document.body.appendChild(emptyRoot);
  registered["mail.chatter"].mount(emptyRoot, { name: "Chatter" }, jodoo);
  await tick(40);
  assert.match(emptyRoot.textContent, /Open chatter from a record/);
  assert.equal(emptyRoot.querySelectorAll(".o_mail_chatter_composer").length, 0);
});

test("form views of mail.thread models embed the chatter component and schedule activities from it", async () => {
  const h = createHarness({ deferApp: true });
  registerMock(h);
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;

  const calls = [];
  const notifications = [];
  const dataset = datasetFor(calls, (model) => {
    if (model === "mail.message") return { records: [{
      id: 1, body: "<b>Rich</b> note", message_type: "comment", author_id: 5
    }] };
    if (model === "mail.followers") return { records: [] };
    if (model === "mail.activity") return { records: [] };
    if (model === "res.partner") return { records: [{ id: 5, name: "Alice" }] };
    if (model === "mail.activity.type") return { records: [
      { id: 6, name: "Phone Call", summary: "Call", days_to_deadline: 2 }
    ] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "res.partner": { 5: "Alice" },
      "mail.activity.type": { 6: "Phone Call" } }),
    notify: (message, level) => notifications.push([message, level]),
    openForm: () => {},
    session: { uid: 1 }
  };
  h.sandbox.jodoo = jodoo;
  const formCalls = [];
  const formDataset = {
    searchRead: (model, domain, fields) => {
      formCalls.push([model, domain, fields]);
      return Promise.resolve({ chatter: true, records: [{
        id: 5, name: "Sales", channel_type: "chat", active: true,
        description: "Team <chat>"
      }] });
    }
  };
  const client = {
    request: () => Promise.resolve({ records: [] }),
    callKw: () => Promise.resolve([]),
    rpc: () => Promise.resolve(true)
  };
  const services = new sdk.services.constructor();
  const bus = new sdk.EventBus();
  services.register("bus", () => bus);
  services.register("session", () => ({ uid: 1, context: () => ({}) }));
  services.register("onchange", () =>
    new sdk.OnchangeManager(client, { bus: bus }));
  const fields = {
    name: { type: "char", string: "Name", required: true },
    channel_type: { type: "selection", string: "Channel Type",
      selection: [["channel", "Channel"], ["chat", "Chat"], ["group", "Group"]] },
    description: { type: "text", string: "Description" },
    active: { type: "boolean", string: "Active" }
  };
  const arch = '<form><group><field name="name"/><field name="channel_type"/>'
    + '<field name="active"/></group><group><field name="description"/></group></form>';
  const form = new runtime.FormView({
    model: "mail.channel", resId: 5, client, dataset: formDataset,
    fields: fields, names: jodoo.names,
    irByType: { form: sdk.ArchCompiler.compile(arch, null) }
  }, services);
  form.mount(h.byId("content"));
  await tick(60);
  const root = h.byId("content");
  const slotHost = root.querySelector('.o_form_sheet [data-slot="chatter"]');
  assert.ok(slotHost, "form view declares a chatter slot");
  const embedded = slotHost.querySelector(".o_mail_chatter");
  assert.ok(embedded, "form embeds mail.chatter in the chatter slot when the model supports mail.thread");
  assert.equal(embedded.classList.contains("o_mail_chatter_embedded"), true);
  assert.equal(root.querySelectorAll(".o_chatter_message").length, 0,
    "legacy form chatter markup is replaced by the slot-hosted addon component");
  assert.equal(embedded.querySelector(".o_mail_chatter_body b").textContent, "Rich");
  assert.equal(embedded.querySelectorAll(".o_mail_chatter_body script, .o_mail_chatter_body img")
    .length, 0);
  assert.equal(embedded.querySelector('[data-action="open-target"]'), null,
    "embedded chatter does not link back to the same form");
  assert.ok(root.querySelector('[data-field-wrap="name"] [name="name"]'),
    "form fields still render next to embedded chatter");

  embedded.querySelector('[data-action="toggle-schedule"]').click();
  await tick(20);
  const scheduleForm = root.querySelector(".o_mail_chatter_schedule");
  assert.ok(scheduleForm, "embedded chatter exposes the schedule activity form");
  scheduleForm.querySelector('[name="activity_type_id"]').value = "6";
  scheduleForm.querySelector('[name="summary"]').value = "Send quote";
  scheduleForm.querySelector('[name="date_deadline"]').value = "2026-04-02";
  scheduleForm.querySelector('[name="user_id"]').value = "1";
  root.querySelector('[data-action="schedule"]').click();
  await tick(40);
  const scheduleCall = calls.filter((call) => call[2] === "activity_schedule").pop();
  assert.deepEqual(scheduleCall.slice(0, 4),
    ["callKw", "mail.channel", "activity_schedule",
      [[5], 6, "Send quote", "2026-04-02", 1]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity scheduled"
    && entry[1] === "ok"));
  assert.equal(root.querySelector(".o_mail_chatter_schedule"), null);
  assert.equal(formCalls.length > 0, true, "form record lookup still advertises chatter");
  form.unmount();
  assert.equal(h.byId("content").querySelector(".o_mail_chatter"), null,
    "unmounting the form unmounts embedded chatter");
});

test("mail activities lists filtered activities, completes and cancels them, and schedules through activity_schedule", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  assert.equal(typeof registered["mail.activity"].mount, "function");

  const calls = [];
  const notifications = [];
  const opened = [];
  const dataset = datasetFor(calls, (model, domain) => {
    if (model === "mail.activity") {
      const stateLeaf = domain.find((leaf) => Array.isArray(leaf) && leaf[0] === "state");
      if (stateLeaf && stateLeaf[2] === "done") return { records: [{
        id: 12, res_model: "mail.channel", res_id: 3, activity_type_id: 6,
        summary: "Finished", date_deadline: "2026-03-02", user_id: 1, state: "done"
      }] };
      return { records: [{
        id: 11, res_model: "mail.channel", res_id: 3, activity_type_id: 6,
        summary: "<img src=x onerror=alert(1)>", date_deadline: "2026-03-01",
        user_id: 1, state: "planned"
      }] };
    }
    if (model === "mail.activity.type") return { records: [
      { id: 6, name: "Phone Call", summary: "Call", days_to_deadline: 2 }
    ] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "mail.activity.type": { 6: "Phone Call" },
      "res.users": { 1: "Admin" } }),
    notify: (message, level) => notifications.push([message, level]),
    openForm: (model, id) => opened.push(["form", model, id])
  };
  registered["mail.activity"].mount(h.byId("content"), { name: "Activities" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  assert.match(root.textContent, /Activities/);
  assert.equal(root.querySelectorAll(".o_mail_activity_card").length, 1);
  assert.equal(root.querySelector(".o_mail_activity_summary").textContent.trim(),
    "<img src=x onerror=alert(1)>");
  assert.equal(h.html("content").includes("<img src=x"), false,
    "activity summaries must be HTML-escaped");
  assert.equal(root.querySelector(".o_mail_activity_state").textContent, "Planned");
  assert.equal(root.querySelector(".o_mail_activity_type").textContent, "Phone Call");

  root.querySelector('[data-action="activity-done"][data-id="11"]').click();
  await tick(30);
  const doneCall = calls.filter((call) => call[2] === "action_done").pop();
  assert.deepEqual(doneCall.slice(0, 4),
    ["callKw", "mail.activity", "action_done", [[11]]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity done"));

  root.querySelector('[data-action="activity-cancel"][data-id="11"]').click();
  await tick(30);
  const cancelCall = calls.filter((call) => call[2] === "action_cancel").pop();
  assert.deepEqual(cancelCall.slice(0, 4),
    ["callKw", "mail.activity", "action_cancel", [[11]]]);

  root.querySelector('[data-action="filter-state"][data-state="done"]').click();
  await tick(40);
  const doneFilterCall = calls.filter((call) => call[0] === "searchRead"
    && call[1] === "mail.activity").pop();
  assert.deepEqual(doneFilterCall[2], [["state", "=", "done"]]);
  assert.equal(root.querySelector(".o_mail_activity_state").textContent, "Done");
  root.querySelector('[data-action="open-record"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened)), [["form", "mail.channel", 3]]);

  root.querySelector('[data-action="toggle-schedule"]').click();
  const form = root.querySelector(".o_mail_activity_schedule");
  assert.ok(form);
  form.querySelector('[name="target_model"]').value = "mail.channel";
  form.querySelector('[name="target_id"]').value = "3";
  form.querySelector('[name="activity_type_id"]').value = "6";
  form.querySelector('[name="summary"]').value = "Follow up <urgent>";
  form.querySelector('[name="date_deadline"]').value = "2026-04-01";
  form.querySelector('[name="user_id"]').value = "1";
  root.querySelector('[data-action="schedule"]').click();
  await tick(40);
  const scheduleCall = calls.filter((call) => call[2] === "activity_schedule").pop();
  assert.deepEqual(scheduleCall.slice(0, 4),
    ["callKw", "mail.channel", "activity_schedule",
      [[3], 6, "Follow up <urgent>", "2026-04-01", 1]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity scheduled"
    && entry[1] === "ok"));
});

test("mail discuss lists channels, loads selected channel messages, posts and creates channels", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  assert.equal(typeof registered["mail.discuss"].mount, "function");

  const calls = [];
  const notifications = [];
  const channels = [
    { id: 1, name: "<b>general</b>", description: "Team <chat>",
      channel_type: "channel", active: true },
    { id: 2, name: "Sales", description: "", channel_type: "chat", active: true }
  ];
  const dataset = datasetFor(calls, (model, domain) => {
    if (model === "mail.channel") return { records: channels };
    if (model === "mail.message") {
      const resLeaf = domain.find((leaf) => Array.isArray(leaf)
        && leaf[0] === "res_id");
      if (resLeaf && Number(resLeaf[2]) === 2) return { records: [{
        id: 21, subject: "Sales topic", body: "Second channel",
        message_type: "comment", author_id: 5
      }] };
      return { records: [{
        id: 20, subject: "Welcome", body: "<img src=x onerror=alert(1)>",
        message_type: "comment", author_id: 5
      }] };
    }
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "res.partner": { 5: "Alice" } }),
    notify: (message, level) => notifications.push([message, level])
  };
  registered["mail.discuss"].mount(h.byId("content"), { name: "Discuss" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  assert.match(h.html("content"), /Discuss/);
  assert.equal(root.querySelectorAll(".o_mail_channel").length, 2);
  assert.equal(root.querySelector(".o_mail_channel_name").textContent, "<b>general</b>");
  assert.equal(h.html("content").includes("<b>general</b>"), false,
    "channel names must be HTML-escaped");
  const firstMessages = calls.filter((call) => call[0] === "searchRead"
    && call[1] === "mail.message");
  assert.equal(firstMessages.length, 1);
  assert.deepEqual(firstMessages[0][2],
    [["model", "=", "mail.channel"], ["res_id", "=", 1]]);
  assert.equal(root.querySelector(".o_mail_discuss_body").textContent,
    "<img src=x onerror=alert(1)>");
  assert.equal(h.html("content").includes("<img src=x"), false,
    "discuss bodies must be HTML-escaped");

  root.querySelector('[data-action="select-channel"][data-id="2"]').click();
  await tick(40);
  const lastMessages = calls.filter((call) => call[0] === "searchRead"
    && call[1] === "mail.message").pop();
  assert.deepEqual(lastMessages[2],
    [["model", "=", "mail.channel"], ["res_id", "=", 2]]);
  assert.match(root.textContent, /Second channel/);

  root.querySelector('[data-action="select-channel"][data-id="1"]').click();
  await tick(40);
  const textarea = root.querySelector('[data-action="discuss-body"]');
  textarea.value = "Hello team";
  root.querySelector('[data-action="discuss-send"]').click();
  await tick(40);
  const postCall = calls.filter((call) => call[2] === "message_post").pop();
  assert.deepEqual(postCall.slice(0, 4),
    ["callKw", "mail.channel", "message_post",
      [[1], "Hello team", "mail.mt_comment", ""]]);
  assert.ok(notifications.some((entry) => entry[0] === "Message posted"));

  root.querySelector('[data-action="toggle-create"]').click();
  const createForm = root.querySelector(".o_mail_channel_create");
  assert.ok(createForm);
  createForm.querySelector('[name="channel-name"]').value = "random";
  createForm.querySelector('[name="channel-description"]').value = "Casual chat";
  createForm.querySelector('[name="channel-type"]').value = "chat";
  root.querySelector('[data-action="create-channel"]').click();
  await tick(40);
  const createCall = calls.filter((call) => call[2] === "create").pop();
  assert.deepEqual(createCall.slice(0, 4),
    ["callKw", "mail.channel", "create",
      [{ name: "random", description: "Casual chat", channel_type: "chat" }]]);
  assert.ok(notifications.some((entry) => entry[0] === "Channel created"));
});

test("mail activity Odoo alignment shows deadline urgency, type icon, Mark Done feedback and type defaults", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const calls = [];
  const notifications = [];
  const today = new Date().toISOString().slice(0, 10);
  const yesterday = new Date(Date.now() - 86400000).toISOString().slice(0, 10);
  const tomorrow = new Date(Date.now() + 86400000).toISOString().slice(0, 10);
  const dataset = datasetFor(calls, (model) => {
    if (model === "mail.activity") return { records: [
      { id: 21, res_model: "mail.channel", res_id: 3, activity_type_id: 6,
        summary: "Call overdue", date_deadline: yesterday, user_id: 1, state: "planned" },
      { id: 22, res_model: "mail.channel", res_id: 3, activity_type_id: 6,
        summary: "Call today", date_deadline: today, user_id: 1, state: "planned" },
      { id: 23, res_model: "mail.channel", res_id: 3, activity_type_id: 6,
        summary: "Call tomorrow", date_deadline: tomorrow, user_id: 1, state: "planned" }
    ] };
    if (model === "mail.activity.type") return { records: [
      { id: 6, name: "Phone Call", summary: "Call", icon: "phone", days_to_deadline: 2 }
    ] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "mail.activity.type": { 6: "Phone Call" },
      "res.users": { 1: "Admin" } }),
    notify: (message, level) => notifications.push([message, level]),
    openForm: () => {}
  };
  registered["mail.activity"].mount(h.byId("content"), { name: "Activities" }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const deadlines = Array.from(root.querySelectorAll(".o_activity_deadline"));
  assert.deepEqual(deadlines.map((el) => el.textContent), ["Overdue", "Today", "Tomorrow"]);
  assert.deepEqual(deadlines.map((el) => el.className), [
    "o_activity_deadline o_activity_overdue",
    "o_activity_deadline o_activity_today",
    "o_activity_deadline o_activity_future"
  ]);
  assert.ok(root.querySelector(".o_mail_activity_type").textContent.includes("phone"),
    "activity type icon must be displayed");

  root.querySelector('[data-action="activity-feedback"][data-id="21"]').click();
  const feedback = root.querySelector('[data-action="feedback-note"]');
  assert.ok(feedback, "Mark Done must open a feedback note form");
  feedback.value = "Left a voicemail";
  root.querySelector('[data-action="activity-feedback-submit"][data-id="21"]').click();
  await tick(30);
  const feedbackCall = calls.filter((call) => call[2] === "action_feedback").pop();
  assert.deepEqual(feedbackCall.slice(0, 4),
    ["callKw", "mail.activity", "action_feedback", [[21], "Left a voicemail"]]);
  assert.ok(notifications.some((entry) => entry[0] === "Activity feedback recorded"));

  root.querySelector('[data-action="toggle-schedule"]').click();
  const form = root.querySelector(".o_mail_activity_schedule");
  form.querySelector('[name="target_model"]').value = "mail.channel";
  form.querySelector('[name="target_id"]').value = "3";
  const select = form.querySelector('[name="activity_type_id"]');
  select.value = "6";
  select.dispatch("change");
  assert.equal(form.querySelector('[name="summary"]').value, "Call",
    "choosing an activity type defaults the summary");
  assert.equal(form.querySelector('[name="date_deadline"]').value,
    new Date(Date.now() + 2 * 86400000).toISOString().slice(0, 10),
    "choosing an activity type defaults the deadline from days_to_deadline");
});

test("mail thread chatter Odoo alignment offers Log note and Send message, subtype badges and a Follow toggle", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const calls = [];
  const notifications = [];
  const dataset = datasetFor(calls, (model) => {
    if (model === "mail.message") return { records: [
      { id: 1, subject: "", body: "Internal only", message_type: "comment",
        subtype: "mail.mt_note", author_id: 5 },
      { id: 2, subject: "", body: "For followers", message_type: "comment",
        subtype: "mail.mt_comment", author_id: 5 },
      { id: 3, subject: "State changed", body: "state: open -> done",
        message_type: "notification", subtype: "mail.mt_comment",
        tracked_field: "state", old_value: "open", new_value: "done" }
    ] };
    if (model === "mail.followers") return { records: [
      { id: 3, partner_id: 5, subtype: "mail.mt_comment,mail.mt_note" },
      { id: 4, partner_id: 9, subtype: "mail.mt_comment" }
    ] };
    if (model === "res.partner") return { records: [{ id: 5, name: "Alice" }] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "res.partner": { 5: "Alice" } }),
    session: { uid: 1, partnerId: 5 },
    notify: (message, level) => notifications.push([message, level]),
    openForm: () => {}
  };
  registered["mail.chatter"].mount(h.byId("content"),
    { name: "Chatter", params: { model: "doc.ticket", res_id: 7 } }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const cards = root.querySelectorAll(".o_mail_chatter_message");
  assert.equal(cards.length, 3);
  assert.ok(cards[0].classList.contains("o_mail_chatter_note"), "notes get note styling");
  assert.equal(cards[0].querySelector(".o_mail_chatter_subtype").textContent, "Note");
  assert.equal(cards[1].querySelector(".o_mail_chatter_subtype").textContent, "Message");
  assert.equal(cards[2].querySelector(".o_mail_chatter_subtype").textContent, "Tracked change");
  assert.match(root.querySelector(".o_mail_follower_subtypes").textContent, /Discussions, Notes/);
  const follow = root.querySelector('[data-action="toggle-follow"]');
  assert.match(follow.textContent, /Unfollow/);
  assert.equal(root.querySelector(".o_chatter_button_log_note").textContent, "Log note");
  assert.equal(root.querySelector(".o_chatter_button_send_message").textContent, "Send message");
  assert.equal(root.querySelector(".o_chatter_button_send_message").classList.contains("active"), true);
  assert.equal(root.querySelector('[data-action="post"]').textContent, "Send");
  assert.equal(root.querySelector('[data-action="chatter-body"]').getAttribute("data-placeholder"),
    "Send a message to followers...");
  root.querySelector('[data-action="composer-mode"][data-mode="note"]').click();
  assert.equal(root.querySelector(".o_chatter_button_log_note").classList.contains("active"), true,
    "Log note becomes the active composer mode");
  assert.equal(root.querySelector('[data-action="log-note"]').textContent, "Log");
  assert.equal(root.querySelector('[data-action="chatter-body"]').getAttribute("data-placeholder"),
    "Log a note...");

  const body = root.querySelector('[data-action="chatter-body"]');
  body.innerHTML = "Internal reminder";
  root.querySelector('[data-action="log-note"]').click();
  await tick(30);
  const noteCall = calls.filter((call) => call[2] === "message_post").pop();
  assert.deepEqual(noteCall.slice(0, 4),
    ["callKw", "doc.ticket", "message_post", [[7], "Internal reminder", "mail.mt_note", ""]]);
  assert.ok(notifications.some((entry) => entry[0] === "Note logged"));

  follow.click();
  await tick(30);
  const unfollowCall = calls.filter((call) => call[2] === "message_unsubscribe").pop();
  assert.deepEqual(unfollowCall.slice(0, 4),
    ["callKw", "doc.ticket", "message_unsubscribe", [[7], [5]]]);
});

test("chatter messages show sender, date and time and message type", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const calls = [];
  const dataset = datasetFor(calls, (model) => {
    if (model === "mail.message") return { records: [
      { id: 11, subject: "", body: "Vendor confirmed", message_type: "comment",
        subtype: "mail.mt_note", author_id: 5, date: "2026-12-30T09:15:42Z" },
      { id: 12, subject: "Printer down", body: "Replacement ordered",
        message_type: "email", subtype: "mail.mt_comment", author_id: 9,
        date: "2026-12-29T16:05:11Z" },
      { id: 13, subject: "", body: "state: open -> done",
        message_type: "notification", subtype: "mail.mt_comment", author_id: null,
        date: "bad-date" }
    ] };
    return { records: [] };
  });
  const jodoo = {
    dataset: dataset,
    names: namesFor({ "res.partner": { 5: "Alice", 9: "Bob Support" } }),
    notify: () => {},
    openForm: () => {}
  };
  registered["mail.chatter"].mount(h.byId("content"),
    { name: "Chatter", params: { model: "doc.ticket", res_id: 7 } }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const entries = Array.from(root.querySelectorAll(".o_thread_message"));
  assert.equal(entries.length, 3);
  const headers = entries.map((entry) => entry.querySelector(".o_mail_chatter_message_head"));
  assert.equal(headers[0].querySelector(".o_mail_chatter_author").textContent, "Alice");
  assert.equal(entries[0].querySelector(".o_mail_chatter_date").textContent, "2026-12-30 09:15");
  assert.equal(entries[0].querySelector(".o_mail_chatter_date").getAttribute("datetime"),
    "2026-12-30T09:15:42Z");
  assert.equal(headers[0].querySelector(".o_mail_chatter_subtype").textContent, "Note");
  assert.equal(headers[0].querySelector(".o_mail_chatter_type").textContent, "Comment");
  assert.equal(headers[1].querySelector(".o_mail_chatter_author").textContent, "Bob Support");
  assert.equal(entries[1].querySelector(".o_mail_chatter_date").textContent, "2026-12-29 16:05");
  assert.equal(headers[1].querySelector(".o_mail_chatter_subtype").textContent, "Message");
  assert.equal(headers[1].querySelector(".o_mail_chatter_type").textContent, "Email");
  assert.equal(headers[2].querySelector(".o_mail_chatter_author").textContent, "System");
  assert.equal(entries[2].querySelector(".o_mail_chatter_date"), null,
    "invalid dates are omitted rather than rendered as garbage");
  assert.equal(headers[2].querySelector(".o_mail_chatter_subtype").textContent, "Tracked change");
  assert.equal(headers[2].querySelector(".o_mail_chatter_type").textContent, "Notification");
});

test("chatter header exposes a Schedule Activity entry", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const dataset = datasetFor([], (model) => {
    if (model === "mail.activity.type")
      return { records: [{ id: 6, name: "Phone Call", summary: "Call", icon: "phone",
        days_to_deadline: 2 }] };
    return { records: [] };
  });
  const jodoo = { dataset, names: namesFor({}), notify: () => {}, openForm: () => {} };
  registered["mail.chatter"].mount(h.byId("content"),
    { name: "Chatter", params: { model: "doc.ticket", res_id: 7 } }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const entry = root.querySelector('[data-action="schedule-activity"]');
  assert.ok(entry, "chatter header must expose a Schedule Activity entry");
  assert.match(entry.textContent, /Schedule Activity/);
  assert.equal(root.querySelector(".o_mail_chatter_schedule"), null);
  entry.click();
  assert.ok(root.querySelector(".o_mail_chatter_schedule"),
    "clicking opens the activity schedule form");
  assert.equal(root.querySelector('[data-action="toggle-schedule"]').textContent, "Close");
  root.querySelector('[data-action="cancel-schedule"]').click();
  assert.equal(root.querySelector(".o_mail_chatter_schedule"), null,
    "cancel closes the schedule form");
});

test("chatter follows Odoo 20 topbar, composer, thread and activity layout", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const calls = [];
  const dataset = datasetFor(calls, (model) => {
    if (model === "mail.message") return { records: [
      { id: 1, body: "Follow up", message_type: "comment", author_id: 5,
        date: "2026-12-30T09:15:00Z" }
    ] };
    if (model === "mail.followers") return { records: [
      { id: 3, partner_id: 5, subtype: "mail.mt_comment mail.mt_note" }
    ] };
    if (model === "mail.activity") return { records: [
      { id: 9, activity_type_id: 6, summary: "Call back", date_deadline: "2026-12-28",
        state: "planned" }
    ] };
    if (model === "mail.activity.type") return { records: [
      { id: 6, name: "Phone Call", icon: "phone" }
    ] };
    if (model === "res.partner") return { records: [{ id: 5, name: "Alice" }] };
    return { records: [] };
  });
  const jodoo = {
    dataset,
    names: namesFor({ "res.partner": { 5: "Alice" }, "mail.activity.type": { 6: "Phone Call" } }),
    session: { uid: 1, partnerId: 5 },
    notify: () => {},
    openForm: () => {}
  };
  registered["mail.chatter"].mount(h.byId("content"),
    { name: "Chatter", params: { model: "doc.ticket", res_id: 7 } }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const chatter = root.querySelector(".o_chatter");
  assert.ok(chatter, "root uses the Odoo chatter class");
  assert.equal(root.querySelector(".o_chatter_topbar .o_chatter_button_log_note").textContent, "Log note");
  assert.equal(root.querySelector(".o_chatter_topbar .o_chatter_button_send_message").textContent, "Send message");
  assert.equal(root.querySelector(".o_chatter_topbar .o_chatter_button_schedule_activity").textContent, "Schedule Activity");
  assert.equal(root.querySelector(".o_chatter_topbar .o_chatter_button_follow").textContent, "Unfollow");
  assert.ok(root.querySelector(".o_chatter_follower_preview .o_chatter_follower_avatar"),
    "topbar renders follower avatar previews");
  assert.ok(root.querySelector(".o_chatter_composer .o_composer .o_composer_text_field"),
    "composer uses the Odoo o_composer structure");
  assert.equal(root.querySelector(".o_composer_footer .o_composer_button_send").textContent, "Send");
  const message = root.querySelector(".o_chatter_messages.o_mail_thread .o_thread_message");
  assert.ok(message, "messages render inside o_mail_thread / o_thread_message");
  assert.equal(message.querySelector(".o_thread_message_avatar").textContent, "A");
  assert.equal(message.querySelector(".o_thread_message_date").textContent, "2026-12-30 09:15");
  assert.equal(message.querySelector(".o_thread_message_author").textContent, "Alice");
  assert.equal(message.querySelector(".o_thread_message_content").textContent, "Follow up");
  const card = root.querySelector(".o_activity .o_activity_card");
  assert.ok(card, "planned activities render as Odoo o_activity_card entries");
  assert.equal(card.querySelector(".o_activity_type_icon").textContent, "phone");
  assert.equal(card.querySelector(".o_activity_date").textContent, "Overdue");
  assert.match(CSS, /\.o_chatter \.btn-link\{/, "Odoo chatter topbar uses link-style actions");
  root.querySelector('[data-action="composer-mode"][data-mode="note"]').click();
  assert.equal(root.querySelector(".o_composer_footer .o_composer_button_send").textContent, "Log");
  assert.equal(root.querySelector(".o_composer_text_field").getAttribute("data-placeholder"),
    "Log a note...");
});

test("chatter composer supports rich HTML messages with formatting toolbar and sanitization", async () => {
  const h = createHarness({ deferApp: true });
  const registered = registerMock(h);
  const calls = [];
  const dataset = datasetFor(calls, (model) => model === "mail.message"
    ? { records: [] } : { records: [] });
  const jodoo = {
    dataset,
    names: namesFor({}),
    session: { uid: 1, partnerId: 5 },
    notify: () => {},
    openForm: () => {}
  };
  registered["mail.chatter"].mount(h.byId("content"),
    { name: "Chatter", params: { model: "doc.ticket", res_id: 7 } }, jodoo);
  await tick(40);
  const root = h.byId("content");
  const field = root.querySelector('[data-action="chatter-body"]');
  assert.equal(field.getAttribute("contenteditable"), "true");
  assert.equal(field.getAttribute("data-placeholder"), "Send a message to followers...");
  for (const format of ["bold", "italic", "underline", "insertUnorderedList", "createLink"])
    assert.ok(root.querySelector('[data-action="format"][data-format="' + format + '"]'),
      "composer offers " + format + " formatting");
  assert.ok(root.querySelector('[name="link_url"]'), "composer offers a link URL input");
  assert.equal(root.querySelector('[data-action="format"][data-format="bold"]')
    .dispatch("mousedown").defaultPrevented, true,
  "format buttons keep the contenteditable selection on mousedown");

  field.innerHTML = 'Please <b>call</b> <a href="https://example.com">support</a>';
  root.querySelector('[data-action="post"]').click();
  await tick(30);
  const postCall = calls.filter((call) => call[2] === "message_post").pop();
  assert.deepEqual(postCall.slice(0, 4),
    ["callKw", "doc.ticket", "message_post",
      [[7], 'Please <b>call</b><a href="https://example.com" target="_blank" rel="noopener noreferrer">support</a>',
        "mail.mt_comment", ""]]);
  assert.equal(root.querySelector('[data-action="chatter-body"]').innerHTML, "",
    "composer is cleared after posting HTML");

  root.querySelector('[data-action="composer-mode"][data-mode="note"]').click();
  const noteField = root.querySelector('[data-action="chatter-body"]');
  noteField.innerHTML = '<script>alert(1)</script>Hello <img src=x onerror=alert(1)> <b>world</b>';
  root.querySelector('[data-action="log-note"]').click();
  await tick(30);
  const noteCall = calls.filter((call) => call[2] === "message_post").pop();
  assert.equal(noteCall[3][1], "Hello <b>world</b>");
  assert.equal(noteCall[3][1].includes("<script"), false);
  assert.equal(noteCall[3][1].includes("<img"), false);
  assert.equal(noteCall[3][1].includes("onerror"), false);
  assert.equal(noteCall[3][2], "mail.mt_note");

  noteField.innerHTML = "Draft text";
  root.querySelector('[data-action="composer-mode"][data-mode="comment"]').click();
  assert.equal(root.querySelector('[data-action="chatter-body"]').textContent, "Draft text",
    "switching composer mode preserves the HTML draft");
  root.querySelector('[name="link_url"]').value = "javascript:alert(1)";
  root.querySelector('[data-action="format"][data-format="createLink"]').click();
  assert.equal(root.querySelector('[data-action="chatter-body"]').innerHTML, "Draft text",
    "unsafe link URLs are rejected");
  root.querySelector('[data-action="chatter-body"]').innerHTML = "Keep <b>this</b> draft";
  root.querySelector('[data-action="refresh"]').dispatch("click");
  await tick(30);
  assert.equal(root.querySelector('[data-action="chatter-body"]').innerHTML,
    "Keep <b>this</b> draft", "background reload preserves the HTML draft");
});

test("mail systray exposes the Odoo 20 Discuss entry with unread counter", () => {
  const h = createHarness({ deferApp: true });
  registerMock(h);
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  assert.ok(runtime.templates["mail.SystrayMessaging"],
    "mail.SystrayMessaging template must be registered");
  const entry = sdk.registry.category("systray").get("mail.messaging_menu");
  assert.equal(entry.Component, runtime.MailSystrayMessaging);
  assert.equal(entry.isDisplayed(), true);
  let opened = 0;
  const host = h.document.createElement("div");
  h.document.body.appendChild(host);
  const comp = new entry.Component({
    store: { get: () => 3 }, onOpenDiscuss: () => { opened++; }
  }, {});
  comp.mountInto(host);
  assert.equal(host.querySelector(".o_mail_unread_counter").textContent, "3");
  host.querySelector('[data-action="open-discuss"]').click();
  assert.equal(opened, 1, "systray messaging item must open Discuss");
});
