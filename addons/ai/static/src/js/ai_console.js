(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  const SESSION = "ai.agent.session";
  const RUN = "ai.agent.run";
  const MESSAGE = "ai.agent.message";
  const OBJECTIVE = "ai.agent.objective";
  const DEAD_LETTER = "ai.agent.dead_letter";
  const REASONING = "ai.agent.reasoning";
  const AGENT = "ai.agent";
  const SKILL = "ai.agent.skill";
  const PROVIDER = "ai.provider";
  const AI_MODELS = [SESSION, RUN, MESSAGE, OBJECTIVE, DEAD_LETTER, REASONING, AGENT, SKILL,
    PROVIDER];
  const RECENT_SESSION_FIELDS = ["prompt", "state", "skill", "provider_name", "uid",
    "iteration_count", "tool_calls_used", "run_id", "started_at"];
  const RECENT_RUN_FIELDS = ["prompt", "state", "skill", "provider", "uid", "iterations",
    "session_id", "output", "error"];
  const RECENT_MESSAGE_FIELDS = ["sequence", "role", "content", "tool_name", "run_id",
    "session_id"];
  const RECENT_OBJECTIVE_FIELDS = ["name", "agent", "active", "handoff_policy",
    "trigger_event", "trigger_model", "max_iterations", "on_behalf_of_uid"];
  const RECENT_DEAD_FIELDS = ["envelope_id", "channel", "sender", "reason", "generation"];
  const RECENT_AGENT_FIELDS = ["name", "description", "message_kind", "domain", "model",
    "xmlid", "allowed_tools", "provider_name", "handoff_policy", "active"];
  const RECENT_SKILL_FIELDS = ["name", "description", "allowed_tools", "provider_name", "active"];
  const RECENT_PROVIDER_FIELDS = ["name", "description", "url", "model", "timeout_millis",
    "active"];
  const SESSION_BADGE_FIELDS = ["state", "skill", "provider_name"];
  const RUN_BADGE_FIELDS = ["state", "skill"];
  const TILES = [
    { model: SESSION, label: "Sessions", states: "sessionStates", mode: "kanban,list,form,search" },
    { model: RUN, label: "Runs", states: "runStates", mode: "list,form,search" },
    { model: MESSAGE, label: "Messages", mode: "list,form,search" },
    { model: OBJECTIVE, label: "Objectives", mode: "list,form,search" },
    { model: DEAD_LETTER, label: "Dead Letters", mode: "list,form,search" },
    { model: REASONING, label: "Reasoning", mode: "list,form,search" },
    { model: AGENT, label: "Agents", mode: "list,form,search" },
    { model: SKILL, label: "Skills", mode: "list,form,search" },
    { model: PROVIDER, label: "Providers", mode: "list,form,search" }
  ];

  const SECTIONS = [
    { key: "agents", title: "Agent Definitions", model: AGENT,
      titleField: "name", badgeFields: ["active", "handoff_policy"],
      metaFields: ["description", "provider_name", "allowed_tools"] },
    { key: "managedSkills", title: "Managed Skills", model: SKILL,
      titleField: "name", badgeFields: ["active"],
      metaFields: ["description", "provider_name", "allowed_tools"] },
    { key: "providers", title: "Model Providers", model: PROVIDER,
      titleField: "name", badgeFields: ["active"],
      metaFields: ["description", "url", "model", "timeout_millis"] },
    { key: "sessions", title: "Recent Sessions", model: SESSION,
      titleField: "prompt", badgeFields: ["state", "skill"],
      metaFields: ["provider_name", "iteration_count", "run_id"] },
    { key: "runs", title: "Recent Runs", model: RUN,
      titleField: "prompt", badgeFields: ["state", "skill"],
      metaFields: ["provider", "iterations", "session_id"] },
    { key: "objectives", title: "Objectives", model: OBJECTIVE,
      titleField: "name", badgeFields: ["active", "handoff_policy"],
      metaFields: ["agent", "trigger_model", "trigger_event"] },
    { key: "deadLetters", title: "Dead Letters", model: DEAD_LETTER,
      titleField: "envelope_id", badgeFields: ["channel", "reason"],
      metaFields: ["sender", "generation"] }
  ];

  function errorText(error) {
    return error && error.message ? String(error.message) : String(error);
  }

  function listOf(result) {
    if (Array.isArray(result)) return result;
    if (result && Array.isArray(result.records)) return result.records;
    return [];
  }

  function groupsOf(result) {
    if (Array.isArray(result)) return result;
    if (result && Array.isArray(result.groups)) return result.groups;
    return [];
  }

  function totalOf(result, fallback) {
    if (result && result.total != null && Number.isFinite(Number(result.total)))
      return Number(result.total);
    if (Number.isFinite(Number(fallback))) return Number(fallback);
    return listOf(result).length;
  }

  function stepsOf(steps) {
    if (!Array.isArray(steps)) return [];
    const seen = [];
    for (const step of steps) {
      if (!step || typeof step !== "object") continue;
      const raw = step.tool != null ? step.tool : (step.tool_name != null ? step.tool_name : "");
      const name = String(raw);
      if (name && seen.indexOf(name) < 0) seen.push(name);
    }
    return seen;
  }

  /**
   * js_class kanban renderer for ai.agent.session.
   *
   * Grouping, columns and labels remain arch-driven; this renderer only adds
   * compact state, skill, provider and budget badges to each session card.
   */
  class AiSessionBoard extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of ["state", "skill", "provider_name", "iteration_count",
        "tool_calls_used"]) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        badges.push('<span class="o_ai_badge o_ai_' + escapeHtml(name) + '">'
          + escapeHtml(this.formatValue(name, value)) + "</span>");
      }
      return badges.length
        ? '<div class="o_ai_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("ai_session_board", {
    type: "kanban",
    Controller: AiSessionBoard,
    props: kanban ? kanban.props : undefined
  }, { force: true });

  /** Leaf child components mounted into ai.AiChatbox [data-slot] hosts. */
  class AiComposer extends runtime.Component {
    static get template() { return "ai.AiComposer"; }
    get chatbox() { return (this.props && this.props.chatbox) || null; }
    skillsOptions() {
      const chatbox = this.chatbox;
      return ((chatbox && chatbox.state.skills) || []).map((skill) => {
        const value = skill && skill.name != null ? String(skill.name) : "";
        return { value: value, label: chatbox.skillLabel(skill),
          selected: value === (chatbox && chatbox.state.skill) };
      });
    }
  }

  class AiConversation extends runtime.Component {
    static get template() { return "ai.AiConversation"; }
    get chatbox() { return (this.props && this.props.chatbox) || null; }
    conversationEntries() {
      const chatbox = this.chatbox;
      return ((chatbox && chatbox.state.messages) || []).map((entry) => {
        const row = entry || {};
        const role = row.role === "user" ? "user" : "assistant";
        const meta = [];
        if (row.skill) meta.push("Skill: " + row.skill);
        if (role === "assistant") {
          if (row.state) meta.push("State: " + row.state);
          if (Number.isFinite(row.iterations)) meta.push("Iterations: " + row.iterations);
          if (row.steps && row.steps.length) meta.push("Tools: " + row.steps.join(", "));
        }
        const runId = Number(row.runId);
        return { role: role, meta: meta.join(" \u00b7 "),
          content: row.content == null ? "" : String(row.content),
          runLink: Number.isSafeInteger(runId) && runId > 0 ? String(runId) : "" };
      });
    }
  }

  class AiSessionTranscript extends runtime.Component {
    static get template() { return "ai.AiSessionTranscript"; }
    get chatbox() { return (this.props && this.props.chatbox) || null; }
    transcriptEntries() {
      const chatbox = this.chatbox;
      return ((chatbox && chatbox.state.transcript) || []).map((message) => {
        const row = message && typeof message === "object" ? message : {};
        const meta = [];
        if (row.sequence != null && row.sequence !== "") meta.push("Sequence: " + row.sequence);
        if (row.tool_name) meta.push("Tool: " + row.tool_name);
        return { role: row.role != null ? String(row.role) : "message",
          meta: meta.join(" \u00b7 "),
          content: row.content == null ? "" : String(row.content) };
      });
    }
  }

  class AiSessions extends runtime.Component {
    static get template() { return "ai.AiSessions"; }
    get chatbox() { return (this.props && this.props.chatbox) || null; }
    sessionEntries() {
      const chatbox = this.chatbox;
      return ((chatbox && chatbox.state.sessions) || []).map((record) => {
        const row = record && typeof record === "object" ? record : {};
        const id = Number(row.id);
        const prompt = row.prompt != null && String(row.prompt) !== ""
          ? String(row.prompt) : "#" + String(row.id == null ? "" : row.id);
        const badges = SESSION_BADGE_FIELDS.map((name) => {
          const value = row[name];
          if (value == null || value === "") return null;
          const label = name === "state" ? chatbox.formatValue(name, value)
            : String(value);
          return label ? { name: name, label: label } : null;
        }).filter(Boolean);
        const meta = [];
        if (row.run_id != null && row.run_id !== "") meta.push("Run #" + row.run_id);
        if (row.iteration_count != null && row.iteration_count !== "")
          meta.push("Iterations: " + row.iteration_count);
        return { id: String(id), selected: Number(chatbox.state.selectedSessionId) === id,
          prompt: prompt, badges: badges, meta: meta.join(" \u00b7 ") };
      });
    }
  }

  /**
   * AI chatbox client action: lists declared agent skills over JSON-RPC, runs
   * skills or the default agent provider, keeps the local conversation and
   * browses durable sessions with their persisted transcript messages.
   */
  class AiChatbox extends runtime.Component {
    static get viewType() { return "ai-chatbox"; }
    static get template() { return "ai.AiChatbox"; }

    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = {
        loading: true,
        error: "",
        skills: [],
        skillsError: "",
        skill: "",
        sessions: [],
        selectedSessionId: null,
        selectedRunId: 0,
        transcript: [],
        transcriptLoading: false,
        transcriptError: "",
        messages: [],
        prompt: "",
        sending: false,
        lastError: "",
        fields: {}
      };
      this._loadSeq = 0;
      this._transcriptSeq = 0;
      this._messageSeq = 0;
      this.add(new AiComposer({ chatbox: this }, env), "composer");
      this.add(new AiConversation({ chatbox: this }, env), "conversation");
      this.add(new AiSessionTranscript({ chatbox: this }, env), "detail");
      this.add(new AiSessions({ chatbox: this }, env), "sessions");
    }

    renderNow() {
      const result = super.renderNow();
      for (const entry of this.children) if (entry.child.mounted) entry.child.renderNow();
      return result;
    }

    get chatboxLoading() {
      return Boolean(this.state.loading && !(this.state.sessions || []).length);
    }

    onMounted() { this.load(); }

    get dataset() {
      return this.jodoo && this.jodoo.dataset ? this.jodoo.dataset : null;
    }

    get names() {
      return this.jodoo && this.jodoo.names ? this.jodoo.names : null;
    }

    notify(message, level) {
      if (this.jodoo && typeof this.jodoo.notify === "function")
        this.jodoo.notify(message, level || "info");
    }

    callRpc(model, method, args, kwargs) {
      if (this.jodoo && typeof this.jodoo.rpc === "function")
        return Promise.resolve()
          .then(() => this.jodoo.rpc(model, method, args || [], kwargs || {}));
      return Promise.reject(new Error("AI RPC channel is unavailable"));
    }

    loadSessions() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") return Promise.resolve([]);
      return Promise.resolve()
        .then(() => dataset.searchRead(SESSION, [], RECENT_SESSION_FIELDS, "id desc", 20, 0))
        .then((result) => listOf(result))
        .catch(() => []);
    }

    load() {
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const skillsPromise = this.callRpc("ai.agent", "ai_agent_skill_list", [], {})
        .then((result) => ({ skills: Array.isArray(result) ? result : [] }))
        .catch((error) => ({ skills: [], skillsError: errorText(error) }));
      const sessionsPromise = this.loadSessions();
      const dataset = this.dataset;
      const viewsPromise = dataset && typeof dataset.loadViews === "function"
        ? Promise.resolve()
          .then(() => dataset.loadViews(SESSION, ["list"]))
          .catch(() => null)
        : Promise.resolve(null);
      return Promise.all([skillsPromise, sessionsPromise, viewsPromise])
        .then(([skillData, sessions, metaData]) => {
          if (seq !== this._loadSeq) return null;
          const skills = skillData.skills || [];
          const names = skills.map((row) => row && row.name != null ? String(row.name) : "");
          let skill = this.state.skill || "";
          if (names.indexOf(skill) < 0) skill = names.length ? names[0] : "";
          this.setState({
            loading: false,
            error: "",
            skills: skills,
            skillsError: skillData.skillsError || "",
            skill: skill,
            sessions: sessions || [],
            fields: (metaData && metaData.fields) || this.state.fields || {}
          });
          return null;
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorText(error) });
          return null;
        });
    }

    readValue(name) {
      if (!this.el || typeof this.el.querySelector !== "function") return "";
      const input = this.el.querySelector('[name="' + name + '"]');
      return input && input.value != null ? String(input.value) : "";
    }

    skillLabel(skill) {
      const name = skill && skill.name != null ? String(skill.name) : "";
      const description = skill && skill.description != null ? String(skill.description) : "";
      return name + (description ? " \u2014 " + description : "");
    }

    sendPrompt() {
      if (this.state.sending) return;
      const prompt = this.readValue("prompt").trim();
      if (!prompt) {
        this.setState({ lastError: "Prompt is required" });
        this.notify("Prompt is required", "warn");
        return;
      }
      const rawSkill = this.readValue("skill");
      const known = (this.state.skills || []).some((row) =>
        row && String(row.name) === rawSkill);
      const skill = known ? rawSkill : "";
      const userEntry = { id: ++this._messageSeq, role: "user", content: prompt,
        skill: skill };
      const messages = (this.state.messages || []).concat([userEntry]);
      this.setState({ sending: true, lastError: "", prompt: prompt, skill: skill,
        messages: messages });
      const request = skill
        ? this.callRpc("ai.agent", "ai_agent_skill_run", [skill, prompt], {})
        : this.callRpc("ai.agent", "ai_agent_run", [prompt], {});
      return request
        .then((result) => {
          const map = result && typeof result === "object" ? result : {};
          const runId = Number(map.run_id);
          const iterations = Number(map.iterations);
          const assistant = {
            id: ++this._messageSeq,
            role: "assistant",
            content: map.output == null ? "" : String(map.output),
            state: map.state == null ? "" : String(map.state),
            skill: skill,
            runId: Number.isSafeInteger(runId) && runId > 0 ? runId : 0,
            iterations: Number.isFinite(iterations) ? iterations : 0,
            steps: stepsOf(map.steps)
          };
          return this.loadSessions().then((sessions) => {
            this.setState({
              sending: false,
              prompt: "",
              lastError: "",
              sessions: sessions || [],
              messages: (this.state.messages || []).concat([assistant])
            });
            this.notify("AI response received", "ok");
            return null;
          });
        })
        .catch((error) => {
          const message = errorText(error);
          this.setState({ sending: false, lastError: message });
          this.notify(message, "error");
        });
    }

    openSession(id) {
      const sessionId = Number(id);
      if (!Number.isSafeInteger(sessionId) || sessionId <= 0) return Promise.resolve();
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ selectedSessionId: sessionId, selectedRunId: 0,
          transcript: [], transcriptLoading: false,
          transcriptError: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const session = (this.state.sessions || []).find((row) =>
        Number(row && row.id) === sessionId);
      const runId = session ? Number(session.run_id) : 0;
      const seq = ++this._transcriptSeq;
      this.setState({
        selectedSessionId: sessionId,
        selectedRunId: Number.isSafeInteger(runId) && runId > 0 ? runId : 0,
        transcript: [],
        transcriptLoading: true,
        transcriptError: ""
      });
      return Promise.resolve()
        .then(() => dataset.searchRead(MESSAGE, [["session_id", "=", sessionId]],
          RECENT_MESSAGE_FIELDS, "sequence asc", 100, 0))
        .then((result) => {
          if (seq !== this._transcriptSeq) return null;
          this.setState({ transcript: listOf(result), transcriptLoading: false,
            transcriptError: "" });
          return null;
        })
        .catch((error) => {
          if (seq !== this._transcriptSeq) return null;
          this.setState({ transcriptLoading: false, transcriptError: errorText(error) });
          return null;
        });
    }

    openRecord(model, id) {
      const recordId = Number(id);
      if (!this.jodoo || typeof this.jodoo.openForm !== "function") return;
      if (!Number.isSafeInteger(recordId) || recordId <= 0) return;
      this.jodoo.openForm(model, recordId);
    }

    openSessionsView() {
      if (!this.jodoo || !this.jodoo.ui || typeof this.jodoo.ui.openView !== "function") return;
      this.jodoo.ui.openView(SESSION, "kanban,list,form,search", []);
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "send") {
        this.sendPrompt();
      } else if (action === "choose-skill") {
        if (event && event.type === "change")
          this.setState({ skill: target && target.value != null ? String(target.value) : "" });
      } else if (action === "open-session") {
        this.openSession(target && target.dataset ? target.dataset.id : 0);
      } else if (action === "close-session") {
        this._transcriptSeq++;
        this.setState({ selectedSessionId: null, selectedRunId: 0, transcript: [],
          transcriptLoading: false, transcriptError: "" });
      } else if (action === "retry-transcript") {
        if (this.state.selectedSessionId != null) this.openSession(this.state.selectedSessionId);
      } else if (action === "open-session-form") {
        if (this.state.selectedSessionId != null)
          this.openRecord(SESSION, this.state.selectedSessionId);
      } else if (action === "open-run") {
        this.openRecord(RUN, target && target.dataset ? target.dataset.id : 0);
      } else if (action === "open-sessions") {
        this.openSessionsView();
      }
    }

    formatValue(name, value) {
      if (value == null || value === "") return "";
      const meta = ((this.state.fields || {})[name]) || {};
      const names = this.names;
      if (names && typeof names.format === "function" && Object.keys(meta).length)
        return names.format(SESSION, value, meta);
      if (meta.type === "selection" && Array.isArray(meta.selection)) {
        for (const option of meta.selection) {
          if (Array.isArray(option) && String(option[0]) === String(value))
            return String(option[1] == null ? option[0] : option[1]);
          if (!Array.isArray(option) && String(option) === String(value))
            return String(option);
        }
      }
      return String(value);
    }
  }

  /** Leaf child components mounted into ai.AiConsole [data-slot] hosts. */
  class AiTileGrid extends runtime.Component {
    static get template() { return "ai.AiTileGrid"; }
    get console() { return (this.props && this.props.console) || null; }
    tiles() {
      const consoleComponentHost = this.console;
      return TILES.map((tile) => {
        const states = tile.states ? consoleComponentHost.statesText(
          consoleComponentHost.state[tile.states]) : "";
        return { model: tile.model, label: tile.label,
          count: Number(consoleComponentHost.state.counts && consoleComponentHost.state.counts[tile.model]) || 0,
          states: states };
      });
    }
  }

  class AiSkills extends runtime.Component {
    static get template() { return "ai.AiSkills"; }
    get console() { return (this.props && this.props.console) || null; }
    skillEntries() {
      return ((this.console && this.console.state.skills) || []).map((row) => {
        const skill = row && typeof row === "object" ? row : {};
        return {
          name: skill.name != null ? String(skill.name) : "(unnamed skill)",
          provider: skill.provider != null && String(skill.provider) !== ""
            ? String(skill.provider) : "default provider",
          description: skill.description != null ? String(skill.description) : "",
          tools: Array.isArray(skill.allowed_tools)
            ? skill.allowed_tools.map((tool) => String(tool)) : []
        };
      });
    }
  }

  class AiRecordSection extends runtime.Component {
    static get template() { return "ai.AiRecordSection"; }
    get console() { return (this.props && this.props.console) || null; }
    get title() { return (this.props && this.props.title) || ""; }
    get model() { return (this.props && this.props.model) || ""; }
    records() {
      const consoleComponentHost = this.console;
      const props = this.props || {};
      const rows = (consoleComponentHost && consoleComponentHost.state[props.key]) || [];
      return rows.map((row) => {
        const record = row && typeof row === "object" ? row : {};
        const rawTitle = record[props.titleField];
        const title = rawTitle != null && String(rawTitle) !== ""
          ? String(rawTitle) : "#" + String(record.id == null ? "" : record.id);
        const badges = [];
        for (const name of props.badgeFields || []) {
          const value = record[name];
          if (value == null || value === "") continue;
          const label = name === "state"
            ? consoleComponentHost.formatValue(this.model, name, value) : String(value);
          if (label) badges.push({ name: name, label: label });
        }
        const meta = [];
        for (const field of props.metaFields || []) {
          const value = record[field];
          if (value == null || value === "") continue;
          const text = field === "state"
            ? consoleComponentHost.formatValue(this.model, field, value) : String(value);
          if (text) meta.push(field + ": " + text);
        }
        return { id: String(Number(record.id)), title: title,
          badges: badges, meta: meta.join(" \u00b7 ") };
      });
    }
  }

  /**
   * AI management console client action: overview tiles across every AI model,
   * state breakdowns for sessions and runs, declared skills and recent records
   * linking to their regular views and forms.
   */
  class AiConsole extends runtime.Component {
    static get viewType() { return "ai-console"; }
    static get template() { return "ai.AiConsole"; }

    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = {
        loading: true,
        error: "",
        fields: { session: {}, run: {} },
        counts: {},
        sessionStates: [],
        runStates: [],
        sessions: [],
        runs: [],
        objectives: [],
        deadLetters: [],
        agents: [],
        managedSkills: [],
        providers: [],
        skills: [],
        skillsError: ""
      };
      this._loadSeq = 0;
      this.add(new AiTileGrid({ console: this }, env), "tiles");
      this.add(new AiSkills({ console: this }, env), "skills");
      for (const section of SECTIONS) {
        this.add(new AiRecordSection(Object.assign({ console: this }, section), env),
          "section:" + section.key);
      }
    }

    renderNow() {
      const result = super.renderNow();
      for (const entry of this.children) if (entry.child.mounted) entry.child.renderNow();
      return result;
    }

    sectionKeys() { return SECTIONS.map((section) => section.key); }

    onMounted() { this.load(); }

    get dataset() {
      return this.jodoo && this.jodoo.dataset ? this.jodoo.dataset : null;
    }

    get names() {
      return this.jodoo && this.jodoo.names ? this.jodoo.names : null;
    }

    notify(message, level) {
      if (this.jodoo && typeof this.jodoo.notify === "function")
        this.jodoo.notify(message, level || "info");
    }

    callRpc(model, method, args, kwargs) {
      if (this.jodoo && typeof this.jodoo.rpc === "function")
        return Promise.resolve()
          .then(() => this.jodoo.rpc(model, method, args || [], kwargs || {}));
      return Promise.reject(new Error("AI RPC channel is unavailable"));
    }

    fieldMeta(model, name, fieldsOverride) {
      const source = fieldsOverride || this.state.fields;
      const fields = source && source[model === RUN ? "run" : "session"];
      return (fields && fields[name]) || {};
    }

    formatValue(model, name, value, fieldsOverride) {
      if (value == null || value === "") return "";
      const meta = this.fieldMeta(model, name, fieldsOverride);
      const names = this.names;
      if (names && typeof names.format === "function" && Object.keys(meta).length)
        return names.format(model, value, meta);
      if (meta.type === "selection" && Array.isArray(meta.selection)) {
        for (const option of meta.selection) {
          if (Array.isArray(option) && String(option[0]) === String(value))
            return String(option[1] == null ? option[0] : option[1]);
          if (!Array.isArray(option) && String(option) === String(value))
            return String(option);
        }
      }
      return String(value);
    }

    countOf(model) {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") return Promise.resolve(0);
      return Promise.resolve()
        .then(() => dataset.searchRead(model, [], ["id"], "id desc", 1, 0))
        .then((result) => totalOf(result, 0))
        .catch(() => 0);
    }

    stateCounts(model, result, fieldsOverride) {
      const groups = groupsOf(result);
      const out = [];
      for (const group of groups) {
        const row = group && typeof group === "object" ? group : {};
        const key = row.state == null ? "" : String(row.state);
        const count = Number(row.__count);
        out.push({
          key: key,
          label: this.formatValue(model, "state", key, fieldsOverride) || key,
          count: Number.isFinite(count) ? count : 0
        });
      }
      out.sort((a, b) => b.count - a.count || a.key.localeCompare(b.key));
      return out;
    }

    load() {
      const seq = ++this._loadSeq;
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      this.setState({ loading: true, error: "" });
      const models = AI_MODELS;
      const countsPromise = Promise.all(models.map((model) => this.countOf(model)));
      const sessionsPromise = Promise.resolve()
        .then(() => dataset.searchRead(SESSION, [], RECENT_SESSION_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const runsPromise = Promise.resolve()
        .then(() => dataset.searchRead(RUN, [], RECENT_RUN_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const objectivesPromise = Promise.resolve()
        .then(() => dataset.searchRead(OBJECTIVE, [], RECENT_OBJECTIVE_FIELDS, "id desc", 6, 0))
        .then((result) => listOf(result)).catch(() => []);
      const deadLettersPromise = Promise.resolve()
        .then(() => dataset.searchRead(DEAD_LETTER, [], RECENT_DEAD_FIELDS, "id desc", 6, 0))
        .then((result) => listOf(result)).catch(() => []);
      const agentsPromise = Promise.resolve()
        .then(() => dataset.searchRead(AGENT, [], RECENT_AGENT_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const managedSkillsPromise = Promise.resolve()
        .then(() => dataset.searchRead(SKILL, [], RECENT_SKILL_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const providersPromise = Promise.resolve()
        .then(() => dataset.searchRead(PROVIDER, [], RECENT_PROVIDER_FIELDS, "id desc", 8, 0))
        .then((result) => listOf(result)).catch(() => []);
      const sessionGroupsPromise = Promise.resolve()
        .then(() => typeof dataset.readGroup === "function"
          ? dataset.readGroup(SESSION, ["state"], [], ["__count"]) : { groups: [] })
        .catch(() => ({ groups: [] }));
      const runGroupsPromise = Promise.resolve()
        .then(() => typeof dataset.readGroup === "function"
          ? dataset.readGroup(RUN, ["state"], [], ["__count"]) : { groups: [] })
        .catch(() => ({ groups: [] }));
      const skillsPromise = this.callRpc("ai.agent", "ai_agent_skill_list", [], {})
        .then((result) => Array.isArray(result) ? result : [])
        .catch((error) => ({ __error: errorText(error) }));
      const viewsPromise = typeof dataset.loadViews === "function"
        ? Promise.all([
          Promise.resolve().then(() => dataset.loadViews(SESSION, ["list"])).catch(() => null),
          Promise.resolve().then(() => dataset.loadViews(RUN, ["list"])).catch(() => null)
        ])
        : Promise.resolve([null, null]);
      return Promise.all([
        countsPromise, sessionsPromise, runsPromise, objectivesPromise,
        deadLettersPromise, agentsPromise, managedSkillsPromise, providersPromise,
        sessionGroupsPromise, runGroupsPromise, skillsPromise, viewsPromise
      ])
        .then((results) => {
          if (seq !== this._loadSeq) return null;
          const countValues = results[0] || [];
          const counts = {};
          models.forEach((model, index) => { counts[model] = countValues[index] || 0; });
          const skillsResult = results[10];
          const skillsError = skillsResult && !Array.isArray(skillsResult)
            && skillsResult.__error ? String(skillsResult.__error) : "";
          const skills = Array.isArray(skillsResult) ? skillsResult : [];
          const views = results[11] || [null, null];
          const sessionMeta = views[0] && views[0].fields ? views[0].fields : {};
          const runMeta = views[1] && views[1].fields ? views[1].fields : {};
          const nextFields = { session: sessionMeta, run: runMeta };
          const sessionStates = this.stateCounts(SESSION, results[8], nextFields);
          const runStates = this.stateCounts(RUN, results[9], nextFields);
          this.setState({
            loading: false,
            error: "",
            counts: counts,
            sessions: results[1] || [],
            runs: results[2] || [],
            objectives: results[3] || [],
            deadLetters: results[4] || [],
            agents: results[5] || [],
            managedSkills: results[6] || [],
            providers: results[7] || [],
            sessionStates: sessionStates,
            runStates: runStates,
            skills: skills,
            skillsError: skillsError,
            fields: nextFields
          });
          return null;
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorText(error) });
          return null;
        });
    }

    statesText(states) {
      if (!Array.isArray(states) || !states.length) return "";
      return states.map((row) => row.label + " " + row.count).join(" \u00b7 ");
    }

    openModel(model) {
      if (AI_MODELS.indexOf(model) < 0) return;
      if (!this.jodoo || !this.jodoo.ui || typeof this.jodoo.ui.openView !== "function") return;
      const tile = TILES.find((entry) => entry.model === model);
      this.jodoo.ui.openView(model, tile ? tile.mode : "list,form,search", []);
    }

    openRecord(model, id) {
      if (AI_MODELS.indexOf(model) < 0) return;
      const recordId = Number(id);
      if (!Number.isSafeInteger(recordId) || recordId <= 0) return;
      if (this.jodoo && typeof this.jodoo.openForm === "function")
        this.jodoo.openForm(model, recordId);
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "open-model") {
        this.openModel(target && target.dataset ? target.dataset.model : "");
      } else if (action === "open-record") {
        const dataset = target && target.dataset ? target.dataset : {};
        this.openRecord(dataset.model || "", dataset.id);
      }
    }
  }

  const consoleComponent = {
    mount(container, payload, jodoo) {
      const component = new AiConsole(
        { jodoo: jodoo || window.jodoo || null, payload: payload || {} }, null);
      component.mount(container);
      return component;
    }
  };
  const chatboxComponent = {
    mount(container, payload, jodoo) {
      const component = new AiChatbox(
        { jodoo: jodoo || window.jodoo || null, payload: payload || {} }, null);
      component.mount(container);
      return component;
    }
  };
  if (window.jodooComponents && typeof window.jodooComponents.register === "function") {
    window.jodooComponents.register("ai.console", consoleComponent);
    window.jodooComponents.register("ai.chatbox", chatboxComponent);
  }

  runtime.AiConsole = AiConsole;
  runtime.AiChatbox = AiChatbox;
  runtime.AiSessionBoard = AiSessionBoard;
})();
