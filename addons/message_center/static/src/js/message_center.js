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

  /**
   * Message center client action: safe cross-channel summaries, channel/state
   * filters, message body on open and linked business record status.
   */
  class MessageCenterInbox extends runtime.Component {
    static get viewType() { return "message-center-inbox"; }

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

    chipHtml(kind, value, label, active) {
      const attr = kind === "channel" ? "data-channel" : "data-state";
      return '<button type="button" class="o_message_filter'
        + (active ? " active" : "") + '" data-action="filter-' + kind + '" '
        + attr + '="' + escapeHtml(value) + '">' + escapeHtml(label) + "</button>";
    }

    filtersHtml() {
      const channel = this.state.channel || "";
      const stateFilter = this.state.stateFilter || "";
      const channelChips = this.chipHtml("channel", "", "All channels", channel === "")
        + (this.state.channels || []).map((value) => this.chipHtml("channel", value,
          this.formatValue("channel", value) || value, channel === value)).join("");
      const stateChips = this.chipHtml("state", "", "All states", stateFilter === "")
        + (this.state.states || []).map((value) => this.chipHtml("state", value,
          this.formatValue("state", value) || value, stateFilter === value)).join("");
      return '<div class="o_message_filters">'
        + '<div class="o_message_filter_group" role="group" aria-label="Channel filter">'
        + channelChips + "</div>"
        + '<div class="o_message_filter_group" role="group" aria-label="State filter">'
        + stateChips + "</div></div>";
    }

    messageCard(message) {
      const id = Number(message && message.id);
      const selected = this.state.detailId != null && Number(this.state.detailId) === id;
      const subject = message && message.subject != null && message.subject !== ""
        ? String(message.subject) : "(no subject)";
      const sender = message && message.sender != null ? String(message.sender) : "";
      const metaParts = [];
      if (message && message.envelope_id != null && message.envelope_id !== "")
        metaParts.push(this.fieldLabel("envelope_id") + ": " + message.envelope_id);
      const scope = this.formatValue("access_scope", message && message.access_scope);
      if (scope) metaParts.push(this.fieldLabel("access_scope") + ": " + scope);
      const owner = this.formatValue("owner_id", message && message.owner_id);
      if (owner) metaParts.push(this.fieldLabel("owner_id") + ": " + owner);
      const unit = this.formatValue("assigned_unit_id", message && message.assigned_unit_id);
      if (unit) metaParts.push(this.fieldLabel("assigned_unit_id") + ": " + unit);
      return '<button type="button" class="o_message_card' + (selected ? " selected" : "")
        + '" data-action="open-message" data-id="' + escapeHtml(String(id)) + '">'
        + '<span class="o_message_card_head">'
        + '<span class="o_message_channel">'
        + escapeHtml(this.formatValue("channel", message && message.channel) || "-")
        + '</span><span class="o_message_state">'
        + escapeHtml(this.formatValue("state", message && message.state) || "-")
        + "</span></span>"
        + '<span class="o_message_subject">' + escapeHtml(subject) + "</span>"
        + '<span class="o_message_sender">' + escapeHtml(sender) + "</span>"
        + '<span class="o_message_meta">' + escapeHtml(metaParts.join(" \u00b7 "))
        + "</span></button>";
    }

    listHtml() {
      const messages = this.state.messages || [];
      if (this.state.loading && !messages.length)
        return '<div class="o_message_loading">Loading messages...</div>';
      if (this.state.error && !messages.length)
        return '<div class="o_message_error" role="alert">' + escapeHtml(this.state.error)
          + ' <button type="button" data-action="refresh">Retry</button></div>';
      if (!messages.length)
        return '<div class="o_message_empty">No readable inbound messages match these filters.</div>';
      return '<div class="o_message_list">'
        + messages.map((message) => this.messageCard(message)).join("") + "</div>";
    }

    linkedRecordsHtml(records) {
      if (!Array.isArray(records) || !records.length)
        return '<div class="o_message_empty_detail">No linked business record</div>';
      const items = records.map((link) => {
        const model = link && link.model != null ? String(link.model) : "";
        const resId = link && link.res_id != null ? Number(link.res_id) : 0;
        const missing = !!(link && link.missing);
        const accessible = !!(link && link.accessible) && !missing;
        const rawName = accessible && link.name != null && String(link.name) !== ""
          ? String(link.name) : "";
        const label = missing ? "Missing record"
          : (!accessible ? "Restricted record" : (rawName || "#" + resId));
        const ref = escapeHtml(model) + " #" + escapeHtml(String(resId));
        if (accessible && resId > 0 && model) {
          return '<li><button type="button" class="o_message_link" data-action="open-linked"'
            + ' data-model="' + escapeHtml(model) + '" data-res-id="' + escapeHtml(String(resId))
            + '"><span class="o_message_link_name">' + escapeHtml(label)
            + '</span><span class="o_message_link_ref">' + ref + "</span></button></li>";
        }
        return '<li><span class="o_message_link_status '
          + (missing ? "missing" : "restricted") + '">'
          + '<span class="o_message_link_name">' + escapeHtml(label)
          + '</span><span class="o_message_link_ref">' + ref + "</span></span></li>";
      }).join("");
      return '<ul class="o_message_linked_records">' + items + "</ul>";
    }

    recipientsText(value) {
      if (Array.isArray(value)) return value.map((recipient) => String(recipient)).join(", ");
      return value == null ? "" : String(value);
    }

    detailHtml() {
      if (this.state.detailLoading)
        return '<aside class="o_message_detail" aria-label="Message detail">'
          + '<div class="o_message_loading">Opening message...</div></aside>';
      if (this.state.detailError)
        return '<aside class="o_message_detail" aria-label="Message detail">'
          + '<div class="o_message_error" role="alert">' + escapeHtml(this.state.detailError)
          + ' <button type="button" data-action="retry-detail">Retry</button></div></aside>';
      const detail = this.state.detail;
      if (!detail)
        return '<aside class="o_message_detail o_message_detail_empty" aria-label="Message detail">'
          + '<div class="o_message_empty_detail">Select a message to inspect its body and linked business records.</div></aside>';
      const id = Number(detail.id != null ? detail.id : this.state.detailId);
      const subject = detail.subject != null && detail.subject !== ""
        ? String(detail.subject) : "(no subject)";
      const meta = [];
      const addMeta = (label, value) => {
        if (value == null || value === "") return;
        meta.push("<div><dt>" + escapeHtml(label) + "</dt><dd>" + escapeHtml(String(value))
          + "</dd></div>");
      };
      addMeta("Channel", this.formatValue("channel", detail.channel));
      addMeta("State", this.formatValue("state", detail.state));
      addMeta("Access scope", this.formatValue("access_scope", detail.access_scope));
      addMeta("From", detail.sender);
      addMeta("Recipients", this.recipientsText(detail.recipients));
      addMeta(this.fieldLabel("envelope_id"), detail.envelope_id);
      addMeta(this.fieldLabel("owner_id"), this.formatValue("owner_id", detail.owner_id));
      addMeta(this.fieldLabel("assigned_unit_id"),
        this.formatValue("assigned_unit_id", detail.assigned_unit_id));
      addMeta("Correlation", detail.correlation_id);
      addMeta("Reason", detail.reason);
      addMeta("Route", detail.route_model != null
        ? String(detail.route_model) + " #" + String(detail.route_res_id == null
          ? "" : detail.route_res_id) : "");
      const body = detail.body == null ? "" : String(detail.body);
      return '<aside class="o_message_detail" aria-label="Message detail">'
        + '<header class="o_message_detail_header">'
        + '<div><h2>' + escapeHtml(subject) + "</h2>"
        + '<p>' + escapeHtml(this.formatValue("channel", detail.channel) || "-")
        + " \u00b7 " + escapeHtml(this.formatValue("state", detail.state) || "-")
        + "</p></div>"
        + '<button type="button" data-action="close-detail">Close</button></header>'
        + '<dl class="o_message_detail_meta">' + meta.join("") + "</dl>"
        + '<div class="o_message_detail_actions">'
        + '<button type="button" data-action="open-message-form" data-id="'
        + escapeHtml(String(id)) + '">Open message record</button>'
        + '<button type="button" data-action="open-access" data-id="'
        + escapeHtml(String(id)) + '">Manage access</button></div>'
        + '<section class="o_message_body_section"><h3>Message body</h3>'
        + '<div class="o_message_body">' + escapeHtml(body) + "</div></section>"
        + '<section class="o_message_linked_section"><h3>Linked business records</h3>'
        + this.linkedRecordsHtml(detail.linked_records) + "</section></aside>";
    }

    html() {
      const count = (this.state.messages || []).length;
      return '<div class="o_message_center">'
        + '<header class="o_message_center_header">'
        + '<div><h2>Message Center Inbox</h2>'
        + '<p>Email, SMS, HTTP and other inbound messages with linked business records.</p></div>'
        + '<div class="o_message_center_actions">'
        + '<button type="button" data-action="refresh">Refresh</button></div></header>'
        + this.filtersHtml()
        + (this.state.error && (this.state.messages || []).length
          ? '<div class="o_message_error" role="alert">' + escapeHtml(this.state.error)
            + "</div>" : "")
        + '<div class="o_message_center_body">'
        + '<section class="o_message_list_section" aria-label="Inbound messages">'
        + '<div class="o_message_list_head"><h3>Inbound messages</h3>'
        + '<span class="o_message_count">' + escapeHtml(String(count)) + " shown</span></div>"
        + this.listHtml() + "</section>"
        + this.detailHtml()
        + "</div></div>";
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
