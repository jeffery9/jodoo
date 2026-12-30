"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createHarness } = require("../../../../test/js/dom-harness");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/src/js/ai_console.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/src/css/ai_console.css"), "utf8");
const XML = fs.readFileSync(
  path.join(ADDON, "views/ai_views.xml"), "utf8");
const TEMPLATES = fs.readFileSync(
  path.join(ADDON, "static/src/xml/ai_console.xml"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 20)); }

test("ai addon declares views, client actions, assets and its own JavaScript test", () => {
  const manifest = fs.readFileSync(path.join(ADDON, "manifest.toml"), "utf8");
  assert.match(manifest, /depends\s*=\s*\["base", "web"\]/);
  assert.match(manifest, /data\s*=\s*\["views\/ai_views\.xml"\]/);
  assert.match(manifest, /"static\/src\/css\/ai_console\.css"/);
  assert.match(manifest, /"static\/src\/js\/ai_console\.js"/);
  assert.match(manifest, /js\s*=\s*\["tests\/js\/ai_console\.test\.js"(?:,\s*"[^"]+")*\]/);
  assert.match(manifest, /"tests\/js\/handoff_runtime\.test\.js"/);
  assert.match(XML, /<kanban js_class="ai_session_board" default_group_by="state">/);
  assert.match(XML, /<record id="action_ai_console" model="ir\.actions\.client">/);
  assert.match(XML, /<field name="tag">ai\.console<\/field>/);
  assert.match(XML, /<record id="action_ai_chatbox" model="ir\.actions\.client">/);
  assert.match(XML, /<field name="tag">ai\.chatbox<\/field>/);
  assert.match(XML, /<field name="web_icon">lucide:sparkles<\/field>/);
  assert.match(XML, /<record id="menu_ai" model="ir\.ui\.menu">/);
  assert.match(XML, /<record id="view_ai_agent_list" model="ir\.ui\.view">/);
  assert.match(XML, /<field name="model">ai\.agent<\/field>/);
  assert.match(XML, /<record id="action_ai_agent" model="ir\.actions\.act_window">/);
  assert.match(XML, /<field name="res_model">ai\.agent<\/field>/);
  assert.match(XML, /<record id="menu_ai_agents" model="ir\.ui\.menu">/);
  assert.match(XML, /<record id="view_ai_agent_skill_list" model="ir\.ui\.view">/);
  assert.match(XML, /<field name="res_model">ai\.agent\.skill<\/field>/);
  assert.match(XML, /<record id="menu_ai_skills" model="ir\.ui\.menu">/);
  assert.match(SOURCE, /sdk\.registry\.category\("views"\)\.add\("ai_session_board"/);
  assert.match(SOURCE, /jodooComponents\.register\("ai\.console"/);
  assert.match(SOURCE, /jodooComponents\.register\("ai\.chatbox"/);
  assert.match(SOURCE, /ai_agent_skill_list/);
  assert.match(SOURCE, /ai_agent_skill_run/);
  assert.equal(SOURCE.includes("innerHTML"), false, "components must render via escaped fragments");
  assert.equal(/\beval\(/.test(SOURCE), false, "component must not evaluate code strings");
  assert.equal(/new\s+Function/.test(SOURCE), false,
    "component must not construct functions from strings");
  assert.equal(/https?:\/\//.test(SOURCE), false, "component must not load external URLs");
  assert.equal(/https?:\/\//.test(CSS), false, "styles must not load external URLs");
  assert.ok(CSS.includes("var(--odoo-purple)"), "addon styles consume the community palette token");
  assert.match(manifest, /"static\/src\/xml\/ai_console\.xml"/);
  for (const name of ["ai.AiChatbox", "ai.AiComposer", "ai.AiConversation", "ai.AiBubble",
    "ai.AiSessionTranscript", "ai.AiSessions", "ai.AiConsole", "ai.AiTileGrid", "ai.AiSkills",
    "ai.AiRecordSection"]) {
    assert.ok(TEMPLATES.includes('t-name="' + name + '"'), "missing template " + name);
  }
  assert.equal(/^\s{4}html\(\) \{/m.test(SOURCE), false,
    "AI components must render from QWeb templates instead of html() overrides");
  assert.ok(SOURCE.includes('static get template() { return "ai.AiChatbox"; }'));
  assert.ok(SOURCE.includes('static get template() { return "ai.AiConsole"; }'));
  assert.ok(SOURCE.includes('this.add(new AiComposer({ chatbox: this }, env), "composer")'));
  assert.ok(TEMPLATES.includes('data-slot="composer"'));
  assert.ok(TEMPLATES.includes('data-slot="conversation"'));
  assert.ok(TEMPLATES.includes('data-slot="detail"'));
  assert.ok(TEMPLATES.includes('data-slot="sessions"'));
  assert.ok(TEMPLATES.includes('data-slot="tiles"'));
  assert.ok(TEMPLATES.includes('data-slot="skills"'));
  assert.ok(TEMPLATES.includes("'section:' + key"));
});

test("AI session board decorates arch-driven kanban columns with state, skill and budget badges", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const runtime = h.sandbox.jodooRuntime;
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "ai_console.js" });
  const views = sdk.registry.category("views");
  assert.equal(views.contains("ai_session_board"), true);
  const arch = '<kanban js_class="ai_session_board" default_group_by="state">'
    + '<field name="prompt"/><field name="state"/><field name="skill"/>'
    + '<field name="provider_name"/><field name="iteration_count"/>'
    + '<field name="tool_calls_used"/><field name="run_id"/>'
    + '<field name="started_at"/></kanban>';
  const descr = runtime.resolveViewDescription({ type: "kanban", arch: arch });
  assert.notEqual(descr.Controller, runtime.KanbanView);
  assert.equal(descr.type, "kanban");
  const fields = {
    prompt: { type: "char", string: "Prompt" },
    state: { type: "selection", string: "State",
      selection: [["running", "In Progress"], ["done", "Completed"]] },
    skill: { type: "char", string: "Skill" },
    provider_name: { type: "char", string: "Provider" },
    iteration_count: { type: "integer", string: "Iterations" },
    tool_calls_used: { type: "integer", string: "Tool Calls" },
    run_id: { type: "many2one", string: "Run", comodel: "ai.agent.run" },
    started_at: { type: "float", string: "Started" }
  };
  const records = [{
    id: 5, display_name: "Review partners", prompt: "Review partners",
    state: "running", skill: "partner_review", provider_name: "<b>scripted</b>",
    iteration_count: 2, tool_calls_used: 1, run_id: 9, started_at: 1
  }];
  const store = new runtime.Store({});
  const view = new descr.Controller({
    model: "ai.agent.session",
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
    ["In Progress", "Completed"]);
  assert.equal(root.querySelector(".o_ai_badge.o_ai_state").textContent, "In Progress");
  assert.equal(root.querySelector(".o_ai_badge.o_ai_skill").textContent, "partner_review");
  assert.equal(root.querySelector(".o_ai_badge.o_ai_provider_name").textContent, "<b>scripted</b>");
  assert.equal(h.html("content").includes("<b>scripted</b>"), false,
    "badge values must be HTML-escaped");
  assert.match(h.html("content"), /&lt;b>scripted&lt;\/b>/);
});

test("AI chatbox lists skills, runs skills and default prompts, browses session transcripts and escapes output", async () => {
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
  vm.runInContext(SOURCE, h.sandbox, { filename: "ai_console.js" });
  assert.equal(typeof registered["ai.chatbox"].mount, "function");
  assert.equal(typeof registered["ai.console"].mount, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.AiChatbox, "function");
  assert.equal(typeof h.sandbox.jodooRuntime.AiConsole, "function");

  const calls = [];
  const rpcCalls = [];
  const notifications = [];
  const opened = [];
  const fields = {
    state: { type: "selection", string: "State",
      selection: [["running", "Running"], ["done", "Completed"]] },
    skill: { type: "char", string: "Skill" }
  };
  const sessions = [{
    id: 50, prompt: "Check partners <img src=x>", state: "done",
    skill: "partner_review", provider_name: "scripted",
    iteration_count: 2, tool_calls_used: 1, run_id: 70, started_at: 1
  }];
  const messages = [
    { id: 1, session_id: 50, run_id: 70, sequence: 1, role: "user",
      content: "Check <b>partners</b>" },
    { id: 2, session_id: 50, run_id: 70, sequence: 2, role: "assistant",
      content: "Assisted <script>alert(1)</script>" }
  ];
  const dataset = {
    searchRead(model, domain, fieldList, sort, limit) {
      calls.push(["searchRead", model, domain, limit]);
      if (model === "ai.agent.session")
        return Promise.resolve({ records: sessions, total: 1 });
      if (model === "ai.agent.message")
        return Promise.resolve({ records: messages, total: 2 });
      return Promise.resolve({ records: [], total: 0 });
    },
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: fields });
    }
  };
  const jodoo = {
    dataset: dataset,
    names: new sdk.DisplayNames(null),
    notify: (message, level) => notifications.push([message, level]),
    openForm: (model, id) => opened.push(["form", model, id]),
    ui: { openView: (model, modes, domain) => opened.push(["view", model, modes, domain]) },
    rpc(model, method, args, kwargs) {
      rpcCalls.push([model, method, args, kwargs]);
      if (method === "ai_agent_skill_list") {
        return Promise.resolve([
          { name: "partner_review", description: "Review accessible partners",
            allowed_tools: ["partner_count", "search_read"], provider: "scripted" },
          { name: "partner_summary", description: "Summarize partners",
            allowed_tools: ["partner_count"] }
        ]);
      }
      if (method === "ai_agent_skill_run") {
        if (args && args[1] === "Fail prompt")
          return Promise.reject(new Error("ai.enabled=false: <img src=x>"));
        return Promise.resolve({
          run_id: 99, state: "done", output: "Result <script>alert(1)</script>",
          iterations: 2, steps: [{ tool: "partner_count", result: "2" }]
        });
      }
      if (method === "ai_agent_run") {
        return Promise.resolve({ run_id: 100, state: "done", output: "Plain answer",
          iterations: 1, steps: [] });
      }
      return Promise.reject(new Error("unexpected method " + method));
    }
  };
  registered["ai.chatbox"].mount(h.byId("content"), {}, jodoo);
  await tick(50);
  const root = h.byId("content");
  assert.equal(rpcCalls[0][1], "ai_agent_skill_list");
  assert.match(h.html("content"), /AI Chatbox/);
  const select = root.querySelector('select[name="skill"]');
  const options = Array.from(select.querySelectorAll("option"));
  assert.equal(options.length, 3);
  assert.equal(options[0].textContent, "Default agent provider");
  assert.equal(options[1].value, "partner_review");
  assert.match(options[1].textContent, /Review accessible partners/);
  assert.equal(select.value, "partner_review");
  assert.equal(root.querySelectorAll(".o_ai_session_card").length, 1);
  assert.equal(root.querySelector(".o_ai_badge.o_ai_state").textContent, "Completed");
  assert.equal(h.html("content").includes("<img src=x>"), false,
    "session prompts must be HTML-escaped");
  assert.equal(root.querySelector(".o_ai_bubble"), null,
    "no local conversation before a prompt is sent");

  root.querySelector('[data-action="open-session"]').click();
  await tick(40);
  const transcriptCall = calls.filter((call) => call[0] === "searchRead"
    && call[1] === "ai.agent.message").pop();
  assert.ok(transcriptCall, "opening a session loads its transcript messages");
  assert.deepEqual(JSON.parse(JSON.stringify(transcriptCall[2])),
    [["session_id", "=", 50]]);
  assert.match(h.html("content"), /Session #50 transcript/);
  assert.equal(h.html("content").includes("<script>alert(1)</script>"), false,
    "transcript messages must be HTML-escaped");
  assert.match(h.html("content"), /&lt;script>alert\(1\)&lt;\/script>/);
  root.querySelector('[data-action="open-session-form"]').click();
  root.querySelector('.o_ai_detail [data-action="open-run"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened)), [
    ["form", "ai.agent.session", 50],
    ["form", "ai.agent.run", 70]
  ]);
  root.querySelector('[data-action="close-session"]').click();
  await tick(20);
  assert.equal(root.querySelector(".o_ai_detail"), null);

  root.querySelector('[data-action="send"]').click();
  await tick(20);
  assert.equal(rpcCalls.length, 1, "empty prompt must not reach the RPC channel");
  assert.equal(root.querySelector(".o_ai_error").textContent.includes("Prompt is required"), true);
  assert.ok(notifications.some((entry) => entry[1] === "warn"));

  root.querySelector('textarea[name="prompt"]').value = "Check <b>partners</b>";
  root.querySelector('[data-action="send"]').click();
  await tick(60);
  const skillRun = rpcCalls.filter((call) => call[1] === "ai_agent_skill_run").pop();
  assert.ok(skillRun, "chatbox sends the selected skill through JSON-RPC");
  assert.deepEqual(JSON.parse(JSON.stringify(skillRun[2])),
    ["partner_review", "Check <b>partners</b>"]);
  const bubbles = root.querySelectorAll(".o_ai_bubble");
  assert.equal(bubbles.length, 2);
  assert.equal(bubbles[0].querySelector(".o_ai_bubble_body").textContent,
    "Check <b>partners</b>");
  assert.equal(bubbles[1].querySelector(".o_ai_bubble_body").textContent,
    "Result <script>alert(1)</script>");
  assert.match(bubbles[1].querySelector(".o_ai_bubble_meta").textContent,
    /State: done/);
  assert.match(bubbles[1].querySelector(".o_ai_bubble_meta").textContent,
    /Iterations: 2/);
  assert.match(bubbles[1].querySelector(".o_ai_bubble_meta").textContent,
    /Tools: partner_count/);
  assert.equal(h.html("content").includes("<script>alert(1)</script>"), false,
    "assistant output must be HTML-escaped");
  assert.ok(notifications.some((entry) => entry[1] === "ok"));
  root.querySelector('.o_ai_bubble [data-action="open-run"][data-id="99"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["form", "ai.agent.run", 99]);

  root.querySelector('select[name="skill"]').value = "";
  root.querySelector('textarea[name="prompt"]').value = "Plain prompt";
  root.querySelector('[data-action="send"]').click();
  await tick(60);
  const defaultRun = rpcCalls.filter((call) => call[1] === "ai_agent_run").pop();
  assert.ok(defaultRun, "empty skill selection uses the default agent run");
  assert.deepEqual(JSON.parse(JSON.stringify(defaultRun[2])), ["Plain prompt"]);
  assert.match(h.html("content"), /Plain answer/);

  root.querySelector('select[name="skill"]').value = "partner_review";
  root.querySelector('textarea[name="prompt"]').value = "Fail prompt";
  root.querySelector('[data-action="send"]').click();
  await tick(60);
  assert.ok(notifications.some((entry) => entry[1] === "error"));
  assert.equal(h.html("content").includes("<img src=x>"), false,
    "RPC errors must be HTML-escaped");
  assert.match(h.html("content"), /&lt;img src=x>/);
  assert.equal(root.querySelector('[data-action="send"]').disabled, false,
    "failed request clears the sending state");

  root.querySelector('[data-action="open-sessions"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened[opened.length - 1])),
    ["view", "ai.agent.session", "kanban,list,form,search", []]);
});

test("AI management console renders counts, skills and records and navigates to model views and forms", async () => {
  const h = createHarness({ deferApp: true });
  const sdk = h.sandbox.jodooSDK;
  const registered = {};
  h.sandbox.jodooComponents = {
    register(tag, component) {
      registered[tag] = component;
      return this;
    }
  };
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "ai_console.js" });
  const opened = [];
  const calls = [];
  const providerUrl = "http" + "://localhost:8080/v1/chat/completions";
  const totals = {
    "ai.agent.session": 3, "ai.agent.run": 4, "ai.agent.message": 9,
    "ai.agent.objective": 2, "ai.agent.dead_letter": 1, "ai.agent.reasoning": 5,
    "ai.agent": 2, "ai.agent.skill": 1, "ai.provider": 2
  };
  const records = {
    "ai.agent.session": [{
      id: 12, prompt: "Summarize <b>partners</b>", state: "running",
      skill: "partner_review", provider_name: "scripted",
      iteration_count: 1, run_id: 33
    }],
    "ai.agent.run": [{
      id: 33, prompt: "Summarize partners", state: "done",
      skill: "partner_review", provider: "ModelProvider",
      iterations: 2, session_id: 12
    }],
    "ai.agent.objective": [{
      id: 44, name: "Review <img src=x>", agent: "reviewer", active: true,
      handoff_policy: "awaiting_human", trigger_model: "document.document"
    }],
    "ai.agent.dead_letter": [{
      id: 55, envelope_id: "ENV-9", channel: "email",
      sender: "alice@example.com", reason: "timeout", generation: 3
    }],
    "ai.agent.message": [],
    "ai.agent.reasoning": [],
    "ai.agent": [{
      id: 66, name: "reviewer <b>agent</b>", description: "Reviews partners",
      message_kind: "task", domain: "sales", model: "res.partner", xmlid: "",
      allowed_tools: "partner_count, search_read", provider_name: "scripted",
      handoff_policy: "human", active: true
    }],
    "ai.agent.skill": [{
      id: 77, name: "managed_review <img src=x>", description: "Custom skill",
      allowed_tools: "partner_count", provider_name: "scripted", active: true
    }],
    "ai.provider": [{
      id: 88, name: "local <b>provider</b>", description: "Local model endpoint",
      url: providerUrl, model: "demo-model", timeout_millis: 15000, active: true,
      access_token: "secret-provider-token"
    }]
  };
  const fields = {
    "ai.agent.session": {
      state: { type: "selection", string: "State",
        selection: [["running", "Running"], ["done", "Completed"]] }
    },
    "ai.agent.run": {
      state: { type: "selection", string: "State",
        selection: [["running", "Running"], ["done", "Completed"]] }
    }
  };
  const dataset = {
    searchRead(model, domain, fieldList, sort, limit) {
      calls.push(["searchRead", model, fieldList, limit]);
      return Promise.resolve({
        records: records[model] || [],
        total: totals[model] || 0
      });
    },
    readGroup(model, groupby) {
      calls.push(["readGroup", model, groupby]);
      if (model === "ai.agent.session")
        return Promise.resolve({ groups: [
          { state: "running", __count: 1 },
          { state: "done", __count: 2 }
        ] });
      return Promise.resolve({ groups: [{ state: "done", __count: 4 }] });
    },
    loadViews(model, views) {
      calls.push(["loadViews", model, views]);
      return Promise.resolve({ views: {}, fields: fields[model] || {} });
    }
  };
  const jodoo = {
    dataset: dataset,
    names: new sdk.DisplayNames(null),
    notify: () => {},
    openForm: (model, id) => opened.push(["form", model, id]),
    ui: { openView: (model, modes, domain) => opened.push(["view", model, modes, domain]) },
    rpc(model, method, args) {
      calls.push(["rpc", model, method, args]);
      if (method === "ai_agent_skill_list") {
        return Promise.resolve([
          { name: "partner_review", description: "Review accessible partners",
            allowed_tools: ["partner_count", "search_read"], provider: "scripted" },
          { name: "partner_summary", description: "Summarize partners",
            allowed_tools: ["partner_count"] }
        ]);
      }
      return Promise.reject(new Error("unexpected method " + method));
    }
  };
  registered["ai.console"].mount(h.byId("content"), {}, jodoo);
  await tick(60);
  const root = h.byId("content");
  assert.match(h.html("content"), /AI Management Console/);
  const tiles = root.querySelectorAll(".o_ai_tile");
  assert.equal(tiles.length, 9);
  assert.equal(tiles[0].querySelector(".o_ai_tile_count").textContent, "3");
  assert.equal(tiles[0].querySelector(".o_ai_tile_label").textContent, "Sessions");
  assert.match(tiles[0].querySelector(".o_ai_tile_states").textContent,
    /Completed 2.*Running 1/);
  assert.equal(tiles[1].querySelector(".o_ai_tile_count").textContent, "4");
  assert.equal(tiles[2].querySelector(".o_ai_tile_count").textContent, "9");
  assert.equal(tiles[3].querySelector(".o_ai_tile_count").textContent, "2");
  assert.equal(tiles[4].querySelector(".o_ai_tile_count").textContent, "1");
  assert.equal(tiles[5].querySelector(".o_ai_tile_count").textContent, "5");
  assert.equal(tiles[6].querySelector(".o_ai_tile_count").textContent, "2");
  assert.equal(tiles[6].querySelector(".o_ai_tile_label").textContent, "Agents");
  assert.equal(tiles[7].querySelector(".o_ai_tile_count").textContent, "1");
  assert.equal(tiles[7].querySelector(".o_ai_tile_label").textContent, "Skills");
  assert.equal(tiles[8].querySelector(".o_ai_tile_count").textContent, "2");
  assert.equal(tiles[8].querySelector(".o_ai_tile_label").textContent, "Providers");
  assert.equal(root.querySelectorAll('.o_ai_record_card[data-model="ai.agent"]').length, 1);
  assert.equal(root.querySelectorAll('.o_ai_record_card[data-model="ai.agent.skill"]').length, 1);
  assert.equal(root.querySelectorAll('.o_ai_record_card[data-model="ai.provider"]').length, 1);
  const providerCard = root.querySelector('.o_ai_record_card[data-model="ai.provider"]');
  assert.match(providerCard.querySelector(".o_ai_record_title").textContent,
    /local <b>provider<\/b>/);
  assert.match(providerCard.querySelector(".o_ai_record_meta").textContent,
    /url: http:\/\/localhost:8080\/v1\/chat\/completions/);
  assert.match(providerCard.querySelector(".o_ai_record_meta").textContent,
    /model: demo-model.*timeout_millis: 15000/);
  assert.equal(providerCard.textContent.includes("secret-provider-token"), false,
    "provider access tokens must never be rendered in the console");
  const providerCall = calls.find((call) => call[0] === "searchRead"
    && call[1] === "ai.provider" && Array.isArray(call[2]));
  assert.ok(providerCall, "console loads provider summaries");
  assert.equal(providerCall[2].includes("access_token"), false,
    "console never requests provider access_token fields");
  assert.equal(h.html("content").includes("<b>provider</b>"), false,
    "provider names must be HTML-escaped");
  assert.match(h.html("content"), /local &lt;b>provider&lt;\/b>/);
  assert.match(root.querySelector('.o_ai_record_card[data-model="ai.agent"] .o_ai_record_title')
    .textContent, /reviewer <b>agent<\/b>/);
  assert.equal(h.html("content").includes("<img src=x>"), false,
    "managed skill names must be HTML-escaped");
  assert.match(h.html("content"), /managed_review &lt;img src=x>/);
  const skillCards = root.querySelectorAll(".o_ai_skill_card");
  assert.equal(skillCards.length, 2);
  assert.equal(skillCards[0].querySelector("h4").textContent, "partner_review");
  assert.equal(skillCards[0].querySelector(".o_ai_skill_provider").textContent, "scripted");
  assert.equal(skillCards[1].querySelector(".o_ai_skill_provider").textContent,
    "default provider");
  assert.deepEqual(Array.from(skillCards[0].querySelectorAll(".o_ai_tool"))
    .map((n) => n.textContent), ["partner_count", "search_read"]);
  assert.equal(h.html("content").includes("<b>partners</b>"), false,
    "record titles must be HTML-escaped");
  assert.equal(h.html("content").includes("<img src=x>"), false,
    "objective names must be HTML-escaped");
  assert.match(h.html("content"), /Review &lt;img src=x>/);

  tiles[0].click();
  tiles[1].click();
  tiles[6].click();
  tiles[7].click();
  tiles[8].click();
  root.querySelector('.o_ai_console_actions [data-action="open-model"][data-model="ai.agent"]').click();
  root.querySelector('.o_ai_console_actions [data-action="open-model"][data-model="ai.provider"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened.slice(0, 7))), [
    ["view", "ai.agent.session", "kanban,list,form,search", []],
    ["view", "ai.agent.run", "list,form,search", []],
    ["view", "ai.agent", "list,form,search", []],
    ["view", "ai.agent.skill", "list,form,search", []],
    ["view", "ai.provider", "list,form,search", []],
    ["view", "ai.agent", "list,form,search", []],
    ["view", "ai.provider", "list,form,search", []]
  ]);
  root.querySelector('[data-action="open-record"][data-model="ai.agent.session"][data-id="12"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.agent.run"][data-id="33"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.agent.objective"][data-id="44"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.agent.dead_letter"][data-id="55"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.agent"][data-id="66"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.agent.skill"][data-id="77"]').click();
  root.querySelector('[data-action="open-record"][data-model="ai.provider"][data-id="88"]').click();
  assert.deepEqual(JSON.parse(JSON.stringify(opened.slice(7))), [
    ["form", "ai.agent.session", 12],
    ["form", "ai.agent.run", 33],
    ["form", "ai.agent.objective", 44],
    ["form", "ai.agent.dead_letter", 55],
    ["form", "ai.agent", 66],
    ["form", "ai.agent.skill", 77],
    ["form", "ai.provider", 88]
  ]);
});

test("AI management console degrades safely when the skill list is unavailable", async () => {
  const h = createHarness({ deferApp: true });
  const registered = {};
  h.sandbox.jodooComponents = {
    register(tag, component) { registered[tag] = component; return this; }
  };
  h.sandbox.jodooRuntime.registerTemplates(TEMPLATES);
  vm.runInContext(SOURCE, h.sandbox, { filename: "ai_console.js" });
  const dataset = {
    searchRead() { return Promise.resolve({ records: [], total: 0 }); },
    readGroup() { return Promise.resolve({ groups: [] }); },
    loadViews() { return Promise.resolve({ fields: {} }); }
  };
  const jodoo = {
    dataset: dataset,
    names: null,
    notify: () => {},
    openForm: () => {},
    ui: { openView: () => {} },
    rpc() { return Promise.reject(new Error("disabled <b>provider</b>")); }
  };
  registered["ai.console"].mount(h.byId("content"), {}, jodoo);
  await tick(50);
  const root = h.byId("content");
  assert.equal(root.querySelectorAll(".o_ai_tile").length, 9);
  assert.match(root.textContent, /Skills unavailable: disabled <b>provider<\/b>/);
  assert.equal(h.html("content").includes("<b>provider</b>"), false,
    "skill errors must be HTML-escaped");
  assert.match(h.html("content"), /disabled &lt;b>provider&lt;\/b>/);
});
