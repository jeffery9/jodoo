(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  const MODEL = "mail.inbound.message";
  const ACCESS_MODEL = "mail.inbound.message.access";
  const DEFAULT_LIMIT = 100;
  const BADGE_FIELDS = ["channel", "access_scope", "owner_id", "assigned_unit_id"];
  const META_FIELDS = ["channel", "access_scope", "owner_id", "assigned_unit_id", "state",
    "subject", "sender", "envelope_id", "route_model", "route_res_id"];

  function uniqueSorted(previous, incoming) {
    const seen = new Set(Array.isArray(previous) ? previous : []);
    for (const value of incoming || [])
      if (value != null && value !== "") seen.add(String(value));
    return Array.from(seen).sort();
  }

  function normalizeList(result) {
    if (Array.isArray(result)) return result;
    if (result && Array.isArray(result.records)) return result.records;
    return [];
  }

  /**
   * js_class kanban renderer for mail.inbound.message in the message center.
   *
   * The server arch selects grouping, labels and columns; this renderer only
   * decorates each card with channel, scope and owner badges from metadata.
   */
  class MessageInboxBoard extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of BADGE_FIELDS) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        badges.push('<span class="o_message_badge o_message_' + escapeHtml(name) + '">'
          + escapeHtml(this.formatValue(name, value)) + "</span>");
      }
      return badges.length
        ? '<div class="o_message_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("message_inbox_board", {
    type: "kanban",
    Controller: MessageInboxBoard,
    props: kanban ? kanban.props : undefined
  }, { force: true });

  /** Leaf child components mounted into message_center.Inbox [data-slot] hosts. */
  class MessageFilters extends runtime.Component {
    static get template() { return "message_center.Filters"; }
    get inbox() { return (this.props && this.props.inbox) || null; }
    channelChips() {
      const inbox = this.inbox;
      return ((inbox && inbox.state.channels) || []).map((value) =>
        ({ value: value, active: inbox.state.channel === value,
          label: inbox.formatValue("channel", value) || value }));
    }
    stateChips() {
      const inbox = this.inbox;
      return ((inbox && inbox.state.states) || []).map((value) =>
        ({ value: value, active: inbox.state.stateFilter === value,
          label: inbox.formatValue("state", value) || value }));
    }
  }

  class MessageList extends runtime.Component {
    static get template() { return "message_center.List"; }
    get inbox() { return (this.props && this.props.inbox) || null; }
    messageEntries() {
      const inbox = this.inbox;
      return ((inbox && inbox.state.messages) || []).map((message) => {
        const id = Number(message && message.id);
        const metaParts = [];
        if (message && message.envelope_id != null && message.envelope_id !== "")
          metaParts.push(inbox.fieldLabel("envelope_id") + ": " + message.envelope_id);
        const scope = inbox.formatValue("access_scope", message && message.access_scope);
        if (scope) metaParts.push(inbox.fieldLabel("access_scope") + ": " + scope);
        const owner = inbox.formatValue("owner_id", message && message.owner_id);
        if (owner) metaParts.push(inbox.fieldLabel("owner_id") + ": " + owner);
        const unit = inbox.formatValue("assigned_unit_id", message && message.assigned_unit_id);
        if (unit) metaParts.push(inbox.fieldLabel("assigned_unit_id") + ": " + unit);
        return { id: String(id),
          selected: inbox.state.detailId != null && Number(inbox.state.detailId) === id,
          channel: inbox.formatValue("channel", message && message.channel) || "-",
          state: inbox.formatValue("state", message && message.state) || "-",
          subject: message && message.subject != null && message.subject !== ""
            ? String(message.subject) : "(no subject)",
          sender: message && message.sender != null ? String(message.sender) : "",
          meta: metaParts.join(" \u00b7 ") };
      });
    }
  }

  class MessageDetail extends runtime.Component {
    static get template() { return "message_center.Detail"; }
    get inbox() { return (this.props && this.props.inbox) || null; }
    detailView() {
      const inbox = this.inbox;
      const detail = (inbox && inbox.state.detail) || {};
      const meta = [];
      const addMeta = (label, value) => {
        if (value == null || value === "") return;
        meta.push({ label: label, value: String(value) });
      };
      addMeta("Channel", inbox.formatValue("channel", detail.channel));
      addMeta("State", inbox.formatValue("state", detail.state));
      addMeta("Access scope", inbox.formatValue("access_scope", detail.access_scope));
      addMeta("From", detail.sender);
      addMeta("Recipients", inbox.recipientsText(detail.recipients));
      addMeta(inbox.fieldLabel("envelope_id"), detail.envelope_id);
      addMeta(inbox.fieldLabel("owner_id"), inbox.formatValue("owner_id", detail.owner_id));
      addMeta(inbox.fieldLabel("assigned_unit_id"),
        inbox.formatValue("assigned_unit_id", detail.assigned_unit_id));
      addMeta("Correlation", detail.correlation_id);
      addMeta("Reason", detail.reason);
      addMeta("Route", detail.route_model != null
        ? String(detail.route_model) + " #" + String(detail.route_res_id == null
          ? "" : detail.route_res_id) : "");
      const links = (Array.isArray(detail.linked_records) ? detail.linked_records : [])
        .map((link) => {
          const model = link && link.model != null ? String(link.model) : "";
          const resId = link && link.res_id != null ? Number(link.res_id) : 0;
          const missing = !!(link && link.missing);
          const accessible = !!(link && link.accessible) && !missing;
          const rawName = accessible && link.name != null && String(link.name) !== ""
            ? String(link.name) : "";
          const label = missing ? "Missing record"
            : (!accessible ? "Restricted record" : (rawName || "#" + resId));
          return { model: model, resId: resId, accessible: accessible, label: label,
            status: missing ? "missing" : "restricted",
            ref: model + " #" + String(resId) };
        });
      return { id: String(Number(detail.id != null ? detail.id : inbox.state.detailId)),
        subject: detail.subject != null && detail.subject !== ""
          ? String(detail.subject) : "(no subject)",
        channel: inbox.formatValue("channel", detail.channel) || "-",
        state: inbox.formatValue("state", detail.state) || "-",
        meta: meta, body: detail.body == null ? "" : String(detail.body), links: links };
    }
  }

  /**
   * Message center client action: safe cross-channel summaries, channel/state
   * filters, message body on open and linked business record status.
   */
  class MessageCenterInbox extends runtime.Component {
    static get viewType() { return "message-center-inbox"; }
    static get template() { return "message_center.Inbox"; }

    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = {
        loading: true,
        error: "",
        fields: {},
        messages: [],
        channels: [],
        states: [],
        channel: "",
        stateFilter: "",
        limit: DEFAULT_LIMIT,
        detail: null,
        detailId: null,
        detailLoading: false,
        detailError: ""
      };
      this._loadSeq = 0;
      this._detailSeq = 0;
      this.add(new MessageFilters({ inbox: this }, env), "filters");
      this.add(new MessageList({ inbox: this }, env), "list");
      this.add(new MessageDetail({ inbox: this }, env), "detail");
    }

    renderNow() {
      const result = super.renderNow();
      for (const entry of this.children) if (entry.child.mounted) entry.child.renderNow();
      return result;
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

    load() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const channel = this.state.channel || "";
      const stateFilter = this.state.stateFilter || "";
      const limit = this.state.limit || DEFAULT_LIMIT;
      const listPromise = Promise.resolve()
        .then(() => dataset.callKw(MODEL, "center_list", [channel, stateFilter, limit], {}))
        .catch((error) => ({ __error: error }));
      const fieldsLoaded = Object.keys(this.state.fields || {}).length > 0;
      const metaPromise = !fieldsLoaded && typeof dataset.loadViews === "function"
        ? Promise.resolve()
          .then(() => dataset.loadViews(MODEL, ["list"]))
          .catch(() => null)
        : Promise.resolve(null);
      return Promise.all([listPromise, metaPromise])
        .then(([result, metaData]) => {
          if (seq !== this._loadSeq) return null;
          if (result && result.__error) {
            const message = result.__error.message ? result.__error.message : String(result.__error);
            this.setState({ loading: false, error: message });
            return null;
          }
          const messages = normalizeList(result);
          const fields = (metaData && metaData.fields)
            || this.state.fields || {};
          return this.loadDisplayNames(messages, fields).then(() => {
            if (seq !== this._loadSeq) return null;
            const channels = uniqueSorted(this.state.channels,
              messages.map((row) => row && row.channel));
            const states = uniqueSorted(this.state.states,
              messages.map((row) => row && row.state));
            this.setState({
              loading: false,
              error: "",
              fields: fields,
              messages: messages,
              channels: channels,
              states: states
            });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false,
            error: error && error.message ? error.message : String(error) });
          return null;
        });
    }

    loadDisplayNames(records, fields) {
      const names = this.names;
      if (!names || typeof names.load !== "function" || !records.length)
        return Promise.resolve();
      const buckets = new Map();
      for (const [name, meta] of Object.entries(fields || {})) {
        if (!meta || meta.type !== "many2one" || !meta.comodel) continue;
        const ids = buckets.get(meta.comodel) || [];
        for (const record of records) {
          const id = Number(record && record[name]);
          if (Number.isSafeInteger(id) && id > 0) ids.push(id);
        }
        if (ids.length) buckets.set(meta.comodel, ids);
      }
      const jobs = [];
      for (const [model, ids] of buckets) {
        jobs.push(Promise.resolve().then(() => names.load(model, ids)).catch(() => null));
      }
      return Promise.all(jobs);
    }

    fieldMeta(name) {
      return (this.state.fields && this.state.fields[name]) || {};
    }

    fieldLabel(name) {
      const meta = this.fieldMeta(name);
      return meta.string ? String(meta.string) : name;
    }

    formatValue(name, value) {
      if (value == null || value === "") return "";
      const meta = this.fieldMeta(name);
      const names = this.names;
      if (names && typeof names.format === "function")
        return names.format(MODEL, value, meta);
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

    openMessage(id) {
      const messageId = Number(id);
      if (!Number.isSafeInteger(messageId) || messageId <= 0) return Promise.resolve();
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") {
        this.setState({ detailLoading: false, detailError: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._detailSeq;
      this.setState({ detailId: messageId, detail: null, detailLoading: true, detailError: "" });
      return Promise.resolve()
        .then(() => dataset.callKw(MODEL, "open_message", [[messageId]], {}))
        .then((result) => {
          if (seq !== this._detailSeq) return null;
          this.setState({ detail: result && typeof result === "object" ? result : null,
            detailLoading: false, detailError: "" });
          return null;
        })
        .catch((error) => {
          if (seq !== this._detailSeq) return null;
          const message = error && error.message ? error.message : String(error);
          this.setState({ detailLoading: false, detailError: message });
          return null;
        });
    }

    refresh() {
      const job = this.load();
      if (this.state.detailId != null) this.openMessage(this.state.detailId);
      return job;
    }

    openLinked(model, resId) {
      const id = Number(resId);
      if (typeof model !== "string" || !/^[a-z][a-z0-9_.]*$/.test(model)
        || !Number.isSafeInteger(id) || id <= 0) return;
      if (this.jodoo && typeof this.jodoo.openForm === "function")
        this.jodoo.openForm(model, id);
    }

    openView(model, domain) {
      if (!this.jodoo || !this.jodoo.ui || typeof this.jodoo.ui.openView !== "function") return;
      this.jodoo.ui.openView(model, "list,form,search", domain || []);
    }

    recipientsText(value) {
      if (Array.isArray(value)) return value.map((recipient) => String(recipient)).join(", ");
      return value == null ? "" : String(value);
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.refresh();
      } else if (action === "filter-channel") {
        this.setState({ channel: target.dataset.channel || "" });
        this.load();
      } else if (action === "filter-state") {
        this.setState({ stateFilter: target.dataset.state || "" });
        this.load();
      } else if (action === "open-message") {
        this.openMessage(target.dataset.id);
      } else if (action === "close-detail") {
        this._detailSeq++;
        this.setState({ detail: null, detailId: null, detailLoading: false, detailError: "" });
      } else if (action === "retry-detail") {
        if (this.state.detailId != null) this.openMessage(this.state.detailId);
      } else if (action === "open-message-form") {
        const id = Number(target.dataset.id);
        if (Number.isSafeInteger(id) && id > 0 && this.jodoo
          && typeof this.jodoo.openForm === "function") {
          this.jodoo.openForm(MODEL, id);
        }
      } else if (action === "open-access") {
        const id = Number(target.dataset.id);
        if (Number.isSafeInteger(id) && id > 0) {
          this.openView(ACCESS_MODEL, [["message_id", "=", id]]);
        }
      } else if (action === "open-linked") {
        this.openLinked(target.dataset.model, target.dataset.resId);
      }
    }
  }

  const inboxComponent = {
    mount(container, payload, jodoo) {
      const component = new MessageCenterInbox(
        { jodoo: jodoo || window.jodoo || null, payload: payload || {} }, null);
      component.mount(container);
      return component;
    }
  };
  if (window.jodooComponents && typeof window.jodooComponents.register === "function")
    window.jodooComponents.register("message_center.inbox", inboxComponent);

  runtime.MessageCenterInbox = MessageCenterInbox;
  runtime.MessageInboxBoard = MessageInboxBoard;
})();
