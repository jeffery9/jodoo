(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  const MESSAGE = "mail.message";
  const FOLLOWERS = "mail.followers";
  const ACTIVITY = "mail.activity";
  const ACTIVITY_TYPE = "mail.activity.type";
  const CHANNEL = "mail.channel";
  const PARTNER = "res.partner";
  const DEFAULT_LIMIT = 100;
  const MT_NOTE = "mail.mt_note";
  const MT_COMMENT = "mail.mt_comment";

  const MESSAGE_FIELDS = ["subject", "body", "message_type", "subtype", "model", "res_id",
    "author_id", "tracked_field", "old_value", "new_value", "message_id", "date"];
  const ACTIVITY_FIELDS = ["res_model", "res_id", "activity_type_id", "summary", "note",
    "date_deadline", "user_id", "state"];
  const CHANNEL_FIELDS = ["name", "description", "channel_type", "active"];
  const ACTIVITY_STATES = ["", "planned", "done", "cancelled"];

  function normalizeList(result) {
    if (Array.isArray(result)) return result;
    if (result && Array.isArray(result.records)) return result.records;
    return [];
  }

  function positiveId(value) {
    if (value == null || value === "") return 0;
    const id = Number(value);
    return Number.isSafeInteger(id) && id > 0 ? id : 0;
  }

  function safeModelName(value) {
    if (typeof value !== "string") return "";
    const model = value.trim();
    return /^[a-z][a-z0-9_.]*$/.test(model) && model.length <= 128 ? model : "";
  }

  function initialOf(name) {
    const text = name != null ? String(name).trim() : "";
    return text ? text.slice(0, 1).toUpperCase() : "?";
  }

  function errorMessage(error) {
    if (error && error.message) return String(error.message);
    return String(error == null ? "Request failed" : error);
  }

  function loadMeta(dataset, models) {
    if (!dataset || typeof dataset.loadViews !== "function") return Promise.resolve({});
    const out = {};
    return Promise.all((models || []).map((model) =>
      Promise.resolve()
        .then(() => dataset.loadViews(model, ["list"]))
        .then((data) => {
          if (data && data.fields) out[model] = data.fields;
        })
        .catch(() => null)
    )).then(() => out);
  }

  /** Shared field metadata, display names and safe formatting for mail components. */
  class MailComponent extends runtime.Component {
    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = { loading: true, error: "", meta: {} };
      this._loadSeq = 0;
    }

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

    fieldsFor(model, meta) {
      const map = meta || this.state.meta || {};
      return map[model] || {};
    }

    fieldMeta(model, name, meta) {
      return this.fieldsFor(model, meta)[name] || {};
    }

    fieldLabel(model, name, meta) {
      const field = this.fieldMeta(model, name, meta);
      return field.string ? String(field.string) : name;
    }

    formatValue(model, name, value, meta) {
      if (value == null || value === "") return "";
      const field = this.fieldMeta(model, name, meta);
      const names = this.names;
      if (names && typeof names.format === "function")
        return names.format(model, value, field);
      if (field.type === "selection" && Array.isArray(field.selection)) {
        for (const option of field.selection) {
          if (Array.isArray(option) && String(option[0]) === String(value))
            return String(option[1] == null ? option[0] : option[1]);
          if (!Array.isArray(option) && String(option) === String(value))
            return String(option);
        }
      }
      if (field.type === "boolean")
        return value === true || value === "true" || value === 1 ? "Yes" : "No";
      return String(value);
    }

    selectionOptions(model, name, meta) {
      const field = this.fieldMeta(model, name, meta);
      const out = [];
      if (!field || !Array.isArray(field.selection)) return out;
      for (const option of field.selection) {
        if (Array.isArray(option)) {
          out.push({ key: String(option[0]),
            label: String(option[1] == null ? option[0] : option[1]) });
        } else {
          out.push({ key: String(option), label: String(option) });
        }
      }
      return out;
    }

    loadDisplayNames(records, model, meta) {
      const names = this.names;
      if (!names || typeof names.load !== "function" || !Array.isArray(records)
        || !records.length) return Promise.resolve();
      const fields = this.fieldsFor(model, meta);
      const buckets = new Map();
      for (const [name, field] of Object.entries(fields)) {
        if (!field || field.type !== "many2one" || !field.comodel) continue;
        const ids = buckets.get(field.comodel) || [];
        for (const record of records) {
          const id = positiveId(record && record[name]);
          if (id) ids.push(id);
        }
        if (ids.length) buckets.set(field.comodel, ids);
      }
      const jobs = [];
      for (const [comodel, ids] of buckets)
        jobs.push(Promise.resolve().then(() => names.load(comodel, ids)).catch(() => null));
      return Promise.all(jobs);
    }

    /** Odoo activity deadline urgency: overdue, today, tomorrow or calendar date. */
    deadlineInfo(raw) {
      const date = raw != null ? String(raw).trim() : "";
      if (!date) return { label: "", cls: "" };
      const now = new Date();
      const today = now.toISOString().slice(0, 10);
      const next = new Date(now.getTime() + 86400000).toISOString().slice(0, 10);
      if (date < today) return { label: "Overdue", cls: "o_activity_overdue" };
      if (date === today) return { label: "Today", cls: "o_activity_today" };
      if (date === next) return { label: "Tomorrow", cls: "o_activity_future" };
      return { label: date, cls: "o_activity_future" };
    }

    activityTypeFor(id, meta) {
      const wanted = positiveId(id);
      const types = this.state.types || (meta && meta.types) || [];
      for (const type of types)
        if (positiveId(type && type.id) === wanted) return type;
      return null;
    }

    defaultDeadlineFor(type) {
      const days = type && type.days_to_deadline != null
        ? Number(type.days_to_deadline) : 1;
      if (!Number.isFinite(days)) return "";
      return new Date(Date.now() + days * 86400000).toISOString().slice(0, 10);
    }

    /** Odoo follower subtype xmlids mapped to readable labels. */
    subtypeLabel(subtype) {
      const raw = subtype == null ? "" : String(subtype);
      if (raw === MT_NOTE) return "Note";
      if (raw === MT_COMMENT) return "Message";
      const hasNote = raw.includes(MT_NOTE);
      const hasComment = raw.includes(MT_COMMENT);
      if (hasNote && hasComment) return "Discussions, Notes";
      if (hasNote) return "Notes";
      if (hasComment) return "Discussions";
      return raw;
    }

    /** Formats a message datetime as YYYY-MM-DD HH:MM without shifting stored UTC. */
    formatDateTime(raw) {
      const text = raw != null ? String(raw).trim() : "";
      if (!text) return "";
      const match = /^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2})(?::\d{2})?/.exec(text);
      if (match) return match[1] + " " + match[2];
      const parsed = new Date(text);
      if (!Number.isNaN(parsed.getTime()))
        return parsed.toISOString().slice(0, 16).replace("T", " ");
      return "";
    }
  }

  /** Footer actions mounted into web.HtmlEditor's editor-actions slot. */
  class ChatterComposerActions extends runtime.Component {
    static get template() { return "mail.ChatterComposerActions"; }
    get chatter() { return (this.props && this.props.chatter) || null; }
    get hint() {
      return this.chatter && this.chatter.composerHint();
    }
    get isNote() {
      return Boolean(this.chatter && this.chatter.state.composerMode === "note");
    }
    get posting() {
      return Boolean(this.chatter && this.chatter.state.posting);
    }
  }

  /**
   * Mail chatter client action: thread messages, tracked notifications,
   * followers and planned activities for a mail.thread record (params model
   * and res_id), or recent messages across records when unscoped.
   */
  class MailChatter extends MailComponent {
    static get template() { return "mail.Chatter"; }
    static get viewType() { return "mail-chatter"; }

    constructor(props, env) {
      super(props, env);
      const payload = (props && props.payload) || {};
      const params = payload.params && typeof payload.params === "object" ? payload.params : {};
      const context = payload.context && typeof payload.context === "object" ? payload.context : {};
      const model = safeModelName(params.model || params.res_model || context.model
        || payload.res_model);
      const resId = positiveId(params.res_id || params.resId || context.res_id
        || context.resId || payload.res_id);
      this.target = model && model !== MESSAGE && resId > 0
        ? { model: model, id: resId } : null;
      this.embedded = Boolean((payload && payload.embedded)
        || (props && props.embedded));
      this.state = {
        loading: true,
        error: "",
        meta: {},
        messages: [],
        followers: [],
        activities: [],
        partners: [],
        types: [],
        showSchedule: false,
        scheduling: false,
        scheduleError: "",
        posting: false,
        composerError: "",
        composerMode: "comment",
        feedbackId: 0,
        feedbackText: ""
      };
      this.editorComponent = new runtime.HtmlEditorComponent({
        bodyAction: "chatter-body", formatAction: "format",
        placeholder: this.composerPlaceholder()
      }, env);
      this.add(this.editorComponent, "chatter-editor");
      this.composerActions = new ChatterComposerActions({ chatter: this }, env);
      this.add(this.composerActions, "editor-actions");
    }

    onMounted() { this.load(); }

    setState(patch) {
      const result = super.setState(patch);
      if (this.editorComponent && this.editorComponent.mounted)
        this.editorComponent.updateProps({ placeholder: this.composerPlaceholder() });
      if (this.composerActions && this.composerActions.mounted)
        this.composerActions.renderNow();
      return result;
    }

    composerPlaceholder() {
      return this.state.composerMode === "note"
        ? "Log a note..." : "Send a message to followers...";
    }

    composerHint() {
      return this.state.composerMode === "note"
        ? "Internal note" : "Send a message to followers";
    }

    load() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const target = this.target;
      const messageDomain = target
        ? [["model", "=", target.model], ["res_id", "=", target.id]] : [];
      const metaJob = loadMeta(dataset, [MESSAGE, FOLLOWERS, ACTIVITY]);
      const messagesJob = Promise.resolve()
        .then(() => dataset.searchRead(MESSAGE, messageDomain, MESSAGE_FIELDS,
          "id desc", DEFAULT_LIMIT, 0))
        .catch((error) => ({ __error: error }));
      const followersJob = target
        ? Promise.resolve()
          .then(() => dataset.searchRead(FOLLOWERS,
            [["res_model", "=", target.model], ["res_id", "=", target.id],
              ["active", "=", true]],
            ["partner_id", "subtype"], "id asc", DEFAULT_LIMIT, 0))
          .catch(() => ({ records: [] }))
        : Promise.resolve({ records: [] });
      const activitiesJob = target
        ? Promise.resolve()
          .then(() => dataset.searchRead(ACTIVITY,
            [["res_model", "=", target.model], ["res_id", "=", target.id],
              ["state", "=", "planned"]],
            ["activity_type_id", "summary", "date_deadline", "user_id", "state"],
            "date_deadline asc, id asc", DEFAULT_LIMIT, 0))
          .catch(() => ({ records: [] }))
        : Promise.resolve({ records: [] });
      const partnersJob = target
        ? Promise.resolve()
          .then(() => dataset.searchRead(PARTNER, [], ["name"], "name asc", 100, 0))
          .catch(() => ({ records: [] }))
        : Promise.resolve({ records: [] });
      const typesJob = target
        ? Promise.resolve()
          .then(() => dataset.searchRead(ACTIVITY_TYPE, [],
            ["name", "summary", "days_to_deadline"], "name asc", DEFAULT_LIMIT, 0))
          .catch(() => ({ records: [] }))
        : Promise.resolve({ records: [] });
      return Promise.all([metaJob, messagesJob, followersJob, activitiesJob,
        partnersJob, typesJob])
        .then(([meta, messageResult, followersResult, activitiesResult,
          partnersResult, typesResult]) => {
          if (seq !== this._loadSeq) return null;
          if (messageResult && messageResult.__error) {
            this.setState({ loading: false, error: errorMessage(messageResult.__error),
              meta: meta || {} });
            return null;
          }
          const messages = normalizeList(messageResult);
          const followers = normalizeList(followersResult);
          const activities = normalizeList(activitiesResult);
          const partners = normalizeList(partnersResult);
          const types = normalizeList(typesResult);
          return Promise.all([
            this.loadDisplayNames(messages, MESSAGE, meta),
            this.loadDisplayNames(followers, FOLLOWERS, meta),
            this.loadDisplayNames(activities, ACTIVITY, meta)
          ]).then(() => {
            if (seq !== this._loadSeq) return null;
            this.setState({
              loading: false,
              error: "",
              meta: meta || {},
              messages: messages,
              followers: followers,
              activities: activities,
              partners: partners,
              types: types,
              scheduling: false,
              posting: false
            });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorMessage(error),
            posting: false, scheduling: false });
          return null;
        });
    }

    composerBody() { return this.editorComponent.value(); }

    clearComposer() { this.editorComponent.clear(); }

    postMessage(subtype) {
      const target = this.target;
      const kind = subtype === MT_NOTE ? "note" : "comment";
      const body = this.composerBody();
      this.setState({ composerMode: kind });
      if (!target) {
        this.setState({ composerError: "Open chatter from a record to post a message" });
        return Promise.resolve(null);
      }
      if (!body) {
        this.setState({ composerError: "Write a message first" });
        return Promise.resolve(null);
      }
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") {
        this.setState({ composerError: "Dataset is unavailable" });
        return Promise.resolve(null);
      }
      this.setState({ posting: true, composerError: "", composerMode: kind });
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, "message_post",
          [[target.id], body, kind === "note" ? MT_NOTE : MT_COMMENT, ""]))
        .then(() => {
          this.notify(kind === "note" ? "Note logged" : "Message posted", "ok");
          this.clearComposer();
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ posting: false, composerError: message });
          this.notify(message, "error");
          return null;
        });
    }

    currentPartnerId() {
      const session = this.jodoo && this.jodoo.session;
      if (!session) return 0;
      const user = session.user && typeof session.user === "object" ? session.user : null;
      return positiveId(session.partnerId || session.partner_id
        || (user && (user.partner_id || user.partnerId)));
    }

    isFollowing() {
      const partner = String(this.currentPartnerId());
      if (!partner || partner === "0") return false;
      return (this.state.followers || []).some((follower) =>
        String(positiveId(follower && follower.partner_id)) === partner);
    }

    composerMode() {
      return this.state.composerMode === "note" ? "note" : "comment";
    }

    toggleFollow() {
      const target = this.target;
      const partner = this.currentPartnerId();
      if (!target || !partner) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      const following = this.isFollowing();
      const method = following ? "message_unsubscribe" : "message_subscribe";
      const args = following
        ? [[target.id], [partner]]
        : [[target.id], [partner], [MT_COMMENT, MT_NOTE]];
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, method, args))
        .then(() => {
          this.notify(following ? "Unfollowed" : "Following", "ok");
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ composerError: message });
          this.notify(message, "error");
          return null;
        });
    }

    subscribe() {
      const target = this.target;
      if (!target) return Promise.resolve(null);
      const select = this.el && this.el.querySelector("[data-action='follower-partner']");
      const partnerId = positiveId(select && select.value);
      if (!partnerId) {
        this.setState({ composerError: "Select a partner to subscribe" });
        return Promise.resolve(null);
      }
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, "message_subscribe",
          [[target.id], [partnerId]]))
        .then(() => {
          this.notify("Partner subscribed", "ok");
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ composerError: message });
          this.notify(message, "error");
          return null;
        });
    }

    unsubscribe(partnerId) {
      const target = this.target;
      const partner = positiveId(partnerId);
      if (!target || !partner) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, "message_unsubscribe",
          [[target.id], [partner]]))
        .then(() => {
          this.notify("Partner unsubscribed", "ok");
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.notify(message, "error");
          return null;
        });
    }

    completeActivity(activityId, method, note) {
      const id = positiveId(activityId);
      if (!id) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      const args = method === "action_feedback" ? [[id], String(note || "")] : [[id]];
      return Promise.resolve()
        .then(() => dataset.callKw(ACTIVITY, method, args))
        .then(() => {
          this.notify(method === "action_feedback" ? "Activity feedback recorded"
            : (method === "action_done" ? "Activity done" : "Activity cancelled"), "ok");
          this.setState({ feedbackId: 0, feedbackText: "" });
          return this.load();
        })
        .catch((error) => {
          this.notify(errorMessage(error), "error");
          return null;
        });
    }

    scheduleActivity() {
      const target = this.target;
      if (!target) return Promise.resolve(null);
      const root = this.el;
      const read = (name) => {
        const input = root && root.querySelector('[name="' + name + '"]');
        return input ? String(input.value == null ? "" : input.value).trim() : "";
      };
      const typeId = positiveId(read("activity_type_id"));
      const type = this.activityTypeFor(typeId);
      const summary = read("summary") || (type && type.summary ? String(type.summary) : "");
      const deadline = read("date_deadline") || (type ? this.defaultDeadlineFor(type) : "");
      const userId = positiveId(read("user_id"));
      const fail = (message) => {
        this.setState({ scheduleError: message });
        this.notify(message, "error");
        return Promise.resolve(null);
      };
      if (!typeId) return fail("Activity type is required");
      if (!summary) return fail("Summary is required");
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function")
        return fail("Dataset is unavailable");
      this.setState({ scheduling: true, scheduleError: "" });
      const args = [[target.id], typeId, summary, deadline || null, userId || null];
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, "activity_schedule", args))
        .then(() => {
          this.notify("Activity scheduled", "ok");
          this.setState({ scheduling: false, showSchedule: false, scheduleError: "" });
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ scheduling: false, scheduleError: message });
          this.notify(message, "error");
          return null;
        });
    }

    chatterClass() {
      return "o_chatter o_mail_chatter"
        + (this.embedded ? " o_chatter_embedded o_mail_chatter_embedded" : "");
    }

    messageMode() {
      const messages = this.state.messages || [];
      if (this.state.loading && !messages.length) return "loading";
      return messages.length ? "list" : "empty";
    }

    messageCards() {
      return (this.state.messages || []).map((message) => {
        const type = message && message.message_type != null
          ? String(message.message_type) : "comment";
        const subtype = message && message.subtype != null
          ? String(message.subtype) : "";
        const kind = type === "notification" ? "notification"
          : (type === "email" ? "email"
            : (subtype === MT_NOTE ? "note" : "comment"));
        const body = message && message.body != null ? String(message.body) : "";
        const bodyHtml = runtime.sanitizeHtml(body);
        const trackedField = message && message.tracked_field != null
          && message.tracked_field !== "" ? String(message.tracked_field) : "";
        const subtypeLabel = kind === "notification" ? "Tracked change"
          : (this.subtypeLabel(subtype) || "Message");
        const author = this.formatValue(MESSAGE, "author_id", message && message.author_id)
          || "System";
        return {
          kind: kind,
          subtypeLabel: subtypeLabel,
          typeLabel: this.formatValue(MESSAGE, "message_type", type) || type,
          author: author,
          initial: initialOf(author),
          date: message && message.date != null ? String(message.date) : "",
          dateLabel: this.formatDateTime(message && message.date),
          subject: message && message.subject != null && message.subject !== ""
            ? String(message.subject) : "",
          bodyHtml: bodyHtml ? runtime.markSafe(bodyHtml) : null,
          trackedLabel: trackedField ? trackedField + ": "
            + String(message.old_value == null ? "" : message.old_value)
            + " \u2192 "
            + String(message.new_value == null ? "" : message.new_value) : ""
        };
      });
    }

    partnerOptions() {
      return (this.state.partners || []).map((partner) => {
        const id = positiveId(partner && partner.id);
        if (!id) return null;
        const name = partner && partner.name != null && partner.name !== ""
          ? String(partner.name) : "#" + id;
        return { id: String(id), name: name };
      }).filter(Boolean);
    }

    followerCards() {
      return (this.state.followers || []).map((follower) => {
        const partnerId = positiveId(follower && follower.partner_id);
        return {
          name: this.formatValue(FOLLOWERS, "partner_id", follower && follower.partner_id)
            || ("#" + partnerId),
          initial: initialOf(this.formatValue(FOLLOWERS, "partner_id",
            follower && follower.partner_id) || ("#" + partnerId)),
          partnerId: String(partnerId),
          subtypeLabel: this.subtypeLabel(follower && follower.subtype) || "Discussions"
        };
      });
    }

    activityCards() {
      return (this.state.activities || []).map((activity) => {
        const id = positiveId(activity && activity.id);
        const type = this.activityTypeFor(activity && activity.activity_type_id);
        const typeLabel = this.formatValue(ACTIVITY, "activity_type_id",
          activity && activity.activity_type_id);
        const summary = activity && activity.summary != null ? String(activity.summary) : "";
        const due = this.deadlineInfo(activity && activity.date_deadline);
        const planned = String(activity && activity.state || "planned") === "planned";
        return {
          id: String(id),
          icon: String((type && type.icon) || ""),
          typeLabel: typeLabel || "Activity",
          summary: summary || "(no summary)",
          deadline: due.label,
          deadlineClass: due.cls,
          planned: planned,
          feedbackOpen: Boolean(planned && positiveId(this.state.feedbackId) === id)
        };
      });
    }

    scheduleOptions() {
      return (this.state.types || []).map((type) => {
        const id = positiveId(type && type.id);
        if (!id) return null;
        const name = type && type.name != null && type.name !== ""
          ? String(type.name) : "#" + id;
        return { id: String(id), name: name,
          icon: String((type && type.icon) || "") };
      }).filter(Boolean);
    }

    currentUserId() {
      return positiveId(this.jodoo && this.jodoo.session
        && this.jodoo.session.uid);
    }

    showScheduleForm() {
      return Boolean(this.target && this.state.showSchedule);
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "open-target") {
        if (this.target && this.jodoo && typeof this.jodoo.openForm === "function")
          this.jodoo.openForm(this.target.model, this.target.id);
      } else if (action === "post") {
        this.postMessage(MT_COMMENT);
      } else if (action === "log-note") {
        this.postMessage(MT_NOTE);
      } else if (action === "composer-mode") {
        this.setState({ composerMode: target.dataset.mode === "note" ? "note" : "comment" });
        this.editorComponent.focus();
      } else if (action === "toggle-follow") {
        this.toggleFollow();
      } else if (action === "subscribe") {
        this.subscribe();
      } else if (action === "unsubscribe") {
        this.unsubscribe(target.dataset.partnerId);
      } else if (action === "toggle-schedule") {
        this.setState({ showSchedule: !this.state.showSchedule, scheduleError: "" });
      } else if (action === "schedule-activity") {
        this.setState({ showSchedule: true, scheduleError: "" });
      } else if (action === "cancel-schedule") {
        this.setState({ showSchedule: false, scheduleError: "" });
      } else if (action === "schedule") {
        this.scheduleActivity();
      } else if (action === "activity-done") {
        this.completeActivity(target.dataset.id, "action_done");
      } else if (action === "activity-cancel") {
        this.completeActivity(target.dataset.id, "action_cancel");
      } else if (action === "activity-feedback") {
        this.setState({ feedbackId: positiveId(target.dataset.id), feedbackText: "" });
      } else if (action === "activity-feedback-submit") {
        const field = this.el && this.el.querySelector('[data-action="feedback-note"]');
        this.completeActivity(target.dataset.id, "action_feedback",
          field ? field.value : "");
      } else if (action === "activity-feedback-cancel") {
        this.setState({ feedbackId: 0, feedbackText: "" });
      } else if (action === "schedule-type-change") {
        const type = this.activityTypeFor(target.value);
        if (!type || !this.el) return;
        const summary = this.el.querySelector('[name="summary"]');
        const deadline = this.el.querySelector('[name="date_deadline"]');
        if (summary && !String(summary.value || "").trim() && type.summary)
          summary.value = String(type.summary);
        if (deadline && !String(deadline.value || "").trim())
          deadline.value = this.defaultDeadlineFor(type);
      }
    }
  }

  /**
   * Mail activity client action: scheduled activity list with state filters,
   * completion/cancellation and an activity scheduler delegating to the
   * mail.thread activity_schedule method.
   */
  class MailActivities extends MailComponent {
    static get template() { return "mail.Activities"; }
    static get viewType() { return "mail-activities"; }

    constructor(props, env) {
      super(props, env);
      this.state = {
        loading: true,
        error: "",
        meta: {},
        activities: [],
        types: [],
        stateFilter: "planned",
        showSchedule: false,
        scheduling: false,
        formError: "",
        feedbackId: 0
      };
    }

    onMounted() { this.load(); }

    load() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      const stateFilter = this.state.stateFilter || "";
      this.setState({ loading: true, error: "" });
      const metaJob = loadMeta(dataset, [ACTIVITY, ACTIVITY_TYPE]);
      const activitiesJob = Promise.resolve()
        .then(() => dataset.searchRead(ACTIVITY,
          stateFilter ? [["state", "=", stateFilter]] : [],
          ACTIVITY_FIELDS, "date_deadline asc, id desc", DEFAULT_LIMIT, 0))
        .catch((error) => ({ __error: error }));
      const typesJob = Promise.resolve()
        .then(() => dataset.searchRead(ACTIVITY_TYPE, [],
          ["name", "summary", "days_to_deadline"], "name asc", DEFAULT_LIMIT, 0))
        .catch(() => ({ records: [] }));
      return Promise.all([metaJob, activitiesJob, typesJob])
        .then(([meta, activityResult, typeResult]) => {
          if (seq !== this._loadSeq) return null;
          if (activityResult && activityResult.__error) {
            this.setState({ loading: false, error: errorMessage(activityResult.__error),
              meta: meta || {} });
            return null;
          }
          const activities = normalizeList(activityResult);
          const types = normalizeList(typeResult);
          return this.loadDisplayNames(activities, ACTIVITY, meta).then(() => {
            if (seq !== this._loadSeq) return null;
            this.setState({
              loading: false,
              error: "",
              meta: meta || {},
              activities: activities,
              types: types,
              scheduling: false
            });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorMessage(error), scheduling: false });
          return null;
        });
    }

    completeActivity(activityId, method, note) {
      const id = positiveId(activityId);
      if (!id) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      const args = method === "action_feedback" ? [[id], String(note || "")] : [[id]];
      return Promise.resolve()
        .then(() => dataset.callKw(ACTIVITY, method, args))
        .then(() => {
          this.notify(method === "action_feedback" ? "Activity feedback recorded"
            : (method === "action_done" ? "Activity done" : "Activity cancelled"), "ok");
          this.setState({ feedbackId: 0 });
          return this.load();
        })
        .catch((error) => {
          this.notify(errorMessage(error), "error");
          return null;
        });
    }

    schedule() {
      const root = this.el;
      const read = (name) => {
        const input = root && root.querySelector('[name="' + name + '"]');
        return input ? String(input.value == null ? "" : input.value).trim() : "";
      };
      const model = safeModelName(read("target_model"));
      const resId = positiveId(read("target_id"));
      const typeId = positiveId(read("activity_type_id"));
      const type = this.activityTypeFor(typeId);
      const summary = read("summary") || (type && type.summary ? String(type.summary) : "");
      const deadline = read("date_deadline") || (type ? this.defaultDeadlineFor(type) : "");
      const userId = positiveId(read("user_id"));
      const fail = (message) => {
        this.setState({ formError: message });
        this.notify(message, "error");
        return Promise.resolve(null);
      };
      if (!model) return fail("Target model is required");
      if (!resId) return fail("Record ID is required");
      if (!typeId) return fail("Activity type is required");
      if (!summary) return fail("Summary is required");
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return fail("Dataset is unavailable");
      this.setState({ scheduling: true, formError: "" });
      const args = [[resId], typeId, summary, deadline || null, userId || null];
      return Promise.resolve()
        .then(() => dataset.callKw(model, "activity_schedule", args))
        .then(() => {
          this.notify("Activity scheduled", "ok");
          this.setState({ scheduling: false, showSchedule: false, formError: "" });
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ scheduling: false, formError: message });
          this.notify(message, "error");
          return null;
        });
    }

    stateFilters() {
      const current = this.state.stateFilter || "";
      return ACTIVITY_STATES.map((value) => {
        const label = value === "" ? "All"
          : (this.formatValue(ACTIVITY, "state", value) || value);
        return {
          value: value,
          label: label,
          cls: "o_mail_filter" + (current === value ? " active" : "")
        };
      });
    }

    scheduleTypes() {
      const out = [];
      for (const type of (this.state.types || [])) {
        const id = positiveId(type && type.id);
        if (!id) continue;
        const name = type && type.name != null && type.name !== ""
          ? String(type.name) : "#" + id;
        out.push({ id: String(id), name: name,
          icon: String((type && type.icon) || "") });
      }
      return out;
    }

    activityCount() {
      return (this.state.activities || []).length;
    }

    listMode() {
      const activities = this.state.activities || [];
      if (this.state.loading && !activities.length) return "loading";
      return activities.length ? "list" : "empty";
    }

    activityCards() {
      return (this.state.activities || []).map((activity) => {
        const id = positiveId(activity && activity.id);
        const state = activity && activity.state != null ? String(activity.state) : "planned";
        const stateLabel = this.formatValue(ACTIVITY, "state", state) || state;
        const typeLabel = this.formatValue(ACTIVITY, "activity_type_id",
          activity && activity.activity_type_id);
        const summary = activity && activity.summary != null && activity.summary !== ""
          ? String(activity.summary) : "(no summary)";
        const type = this.activityTypeFor(activity && activity.activity_type_id);
        const due = this.deadlineInfo(activity && activity.date_deadline);
        const user = this.formatValue(ACTIVITY, "user_id", activity && activity.user_id);
        const resModel = safeModelName(activity && activity.res_model);
        const resId = positiveId(activity && activity.res_id);
        return {
          id: String(id),
          state: state,
          stateLabel: stateLabel,
          icon: String((type && type.icon) || ""),
          typeLabel: typeLabel || "Activity",
          summary: summary,
          deadline: due.label,
          deadlineClass: due.cls,
          user: user,
          recordModel: resModel && resId ? resModel : "",
          recordId: resModel && resId ? String(resId) : "",
          recordLabel: resModel && resId ? resModel + " #" + resId : "",
          planned: state === "planned",
          feedbackOpen: Boolean(state === "planned" && positiveId(this.state.feedbackId) === id)
        };
      });
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "filter-state") {
        this.setState({ stateFilter: target.dataset.state || "" });
        this.load();
      } else if (action === "toggle-schedule") {
        this.setState({ showSchedule: !this.state.showSchedule, formError: "" });
      } else if (action === "cancel-schedule") {
        this.setState({ showSchedule: false, formError: "" });
      } else if (action === "schedule") {
        this.schedule();
      } else if (action === "activity-done") {
        this.completeActivity(target.dataset.id, "action_done");
      } else if (action === "activity-cancel") {
        this.completeActivity(target.dataset.id, "action_cancel");
      } else if (action === "activity-feedback") {
        this.setState({ feedbackId: positiveId(target.dataset.id) });
      } else if (action === "activity-feedback-submit") {
        const field = this.el && this.el.querySelector('[data-action="feedback-note"]');
        this.completeActivity(target.dataset.id, "action_feedback", field ? field.value : "");
      } else if (action === "activity-feedback-cancel") {
        this.setState({ feedbackId: 0 });
      } else if (action === "schedule-type-change") {
        const type = this.activityTypeFor(target.value);
        if (!type || !this.el) return;
        const summary = this.el.querySelector('[name="summary"]');
        const deadline = this.el.querySelector('[name="date_deadline"]');
        if (summary && !String(summary.value || "").trim() && type.summary)
          summary.value = String(type.summary);
        if (deadline && !String(deadline.value || "").trim())
          deadline.value = this.defaultDeadlineFor(type);
      } else if (action === "open-record") {
        const model = safeModelName(target.dataset.model);
        const resId = positiveId(target.dataset.resId);
        if (model && resId && this.jodoo && typeof this.jodoo.openForm === "function")
          this.jodoo.openForm(model, resId);
      }
    }
  }

  /**
   * Mail discuss client action: channel list, channel creation and message
   * stream posting through mail.channel.message_post (mail.thread mixin).
   */
  class MailDiscuss extends MailComponent {
    static get template() { return "mail.Discuss"; }
    static get viewType() { return "mail-discuss"; }

    constructor(props, env) {
      super(props, env);
      this.state = {
        loading: true,
        error: "",
        meta: {},
        channels: [],
        activeId: 0,
        messages: [],
        composing: false,
        composerError: "",
        showCreate: false,
        creating: false,
        createError: ""
      };
    }

    onMounted() { this.load(); }

    load() {
      const dataset = this.dataset;
      if (!dataset || typeof dataset.searchRead !== "function") {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const metaJob = loadMeta(dataset, [CHANNEL, MESSAGE]);
      const channelsJob = Promise.resolve()
        .then(() => dataset.searchRead(CHANNEL, [], CHANNEL_FIELDS,
          "name asc", DEFAULT_LIMIT, 0))
        .catch((error) => ({ __error: error }));
      return Promise.all([metaJob, channelsJob])
        .then(([meta, channelResult]) => {
          if (seq !== this._loadSeq) return null;
          if (channelResult && channelResult.__error) {
            this.setState({ loading: false, error: errorMessage(channelResult.__error),
              meta: meta || {} });
            return null;
          }
          const channels = normalizeList(channelResult);
          let activeId = positiveId(this.state.activeId);
          if (!channels.some((channel) => positiveId(channel && channel.id) === activeId))
            activeId = channels.length ? positiveId(channels[0].id) : 0;
          return this.loadChannel(seq, meta || {}, channels, activeId);
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorMessage(error), composing: false });
          return null;
        });
    }

    loadChannel(seq, meta, channels, activeId) {
      if (!activeId) {
        return this.loadDisplayNames(channels, CHANNEL, meta).then(() => {
          if (seq !== this._loadSeq) return null;
          this.setState({
            loading: false,
            error: "",
            meta: meta,
            channels: channels,
            activeId: 0,
            messages: [],
            composing: false
          });
          return null;
        });
      }
      const dataset = this.dataset;
      return Promise.resolve()
        .then(() => dataset.searchRead(MESSAGE,
          [["model", "=", CHANNEL], ["res_id", "=", activeId]], MESSAGE_FIELDS,
          "id desc", DEFAULT_LIMIT, 0))
        .catch((error) => ({ __error: error }))
        .then((messageResult) => {
          if (seq !== this._loadSeq) return null;
          if (messageResult && messageResult.__error) {
            this.setState({ loading: false, error: errorMessage(messageResult.__error),
              meta: meta, channels: channels, activeId: activeId });
            return null;
          }
          const messages = normalizeList(messageResult);
          return Promise.all([
            this.loadDisplayNames(channels, CHANNEL, meta),
            this.loadDisplayNames(messages, MESSAGE, meta)
          ]).then(() => {
            if (seq !== this._loadSeq) return null;
            this.setState({
              loading: false,
              error: "",
              meta: meta,
              channels: channels,
              activeId: activeId,
              messages: messages,
              composing: false
            });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: errorMessage(error), composing: false });
          return null;
        });
    }

    selectChannel(channelId) {
      const activeId = positiveId(channelId);
      if (!activeId) return Promise.resolve(null);
      const seq = ++this._loadSeq;
      this.setState({ activeId: activeId, loading: true, error: "", composerError: "" });
      return this.loadChannel(seq, this.state.meta || {}, this.state.channels || [], activeId);
    }

    createChannel() {
      const root = this.el;
      const read = (name) => {
        const input = root && root.querySelector('[name="' + name + '"]');
        return input ? String(input.value == null ? "" : input.value).trim() : "";
      };
      const name = read("channel-name");
      const description = read("channel-description");
      const channelType = read("channel-type") || "channel";
      const fail = (message) => {
        this.setState({ createError: message });
        this.notify(message, "error");
        return Promise.resolve(null);
      };
      if (!name) return fail("Channel name is required");
      if (!["channel", "chat", "group"].includes(channelType))
        return fail("Unknown channel type");
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return fail("Dataset is unavailable");
      this.setState({ creating: true, createError: "" });
      return Promise.resolve()
        .then(() => dataset.callKw(CHANNEL, "create",
          [{ name: name, description: description, channel_type: channelType }]))
        .then((result) => {
          const id = Array.isArray(result) ? positiveId(result[0]) : positiveId(result);
          this.notify("Channel created", "ok");
          this.setState({ creating: false, showCreate: false, createError: "",
            activeId: id || this.state.activeId });
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ creating: false, createError: message });
          this.notify(message, "error");
          return null;
        });
    }

    sendMessage() {
      const activeId = positiveId(this.state.activeId);
      if (!activeId) return Promise.resolve(null);
      const field = this.el && this.el.querySelector("[data-action='discuss-body']");
      const body = field ? String(field.value == null ? "" : field.value).trim() : "";
      if (!body) {
        this.setState({ composerError: "Write a message first" });
        return Promise.resolve(null);
      }
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      this.setState({ composing: true, composerError: "" });
      return Promise.resolve()
        .then(() => dataset.callKw(CHANNEL, "message_post",
          [[activeId], body, "mail.mt_comment", ""]))
        .then(() => {
          this.notify("Message posted", "ok");
          const seq = ++this._loadSeq;
          return this.loadChannel(seq, this.state.meta || {}, this.state.channels || [],
            activeId);
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ composing: false, composerError: message });
          this.notify(message, "error");
          return null;
        });
    }

    channelName(channel) {
      return channel && channel.name != null && channel.name !== ""
        ? String(channel.name) : "#" + positiveId(channel && channel.id);
    }

    channelTypeLabel(channel) {
      return this.formatValue(CHANNEL, "channel_type", channel && channel.channel_type)
        || (channel && channel.channel_type != null ? String(channel.channel_type) : "channel");
    }

    activeChannel() {
      const activeId = positiveId(this.state.activeId);
      return ((this.state.channels || []).find((channel) =>
        positiveId(channel && channel.id) === activeId)) || null;
    }

    channelCount() {
      return (this.state.channels || []).length;
    }

    activeChannelDescription() {
      const channel = this.activeChannel();
      return channel && channel.description != null
        && String(channel.description) !== "" ? String(channel.description) : "";
    }

    channelMode() {
      const channels = this.state.channels || [];
      if (this.state.loading && !channels.length) return "loading";
      return channels.length ? "list" : "empty";
    }

    channelCards() {
      const activeId = positiveId(this.state.activeId);
      return (this.state.channels || []).map((channel) => {
        const id = positiveId(channel && channel.id);
        const description = channel && channel.description != null
          && String(channel.description) !== "" ? String(channel.description) : "";
        return {
          id: String(id),
          active: id === activeId,
          cls: "o_mail_channel" + (id === activeId ? " active" : ""),
          name: this.channelName(channel),
          typeLabel: this.channelTypeLabel(channel),
          description: description
        };
      });
    }

    createOptions() {
      const declared = this.selectionOptions(CHANNEL, "channel_type");
      return declared.length ? declared : [
        { key: "channel", label: "Channel" },
        { key: "chat", label: "Chat" },
        { key: "group", label: "Group" }
      ];
    }

    messageMode() {
      if (!this.activeChannel()) return "select";
      const messages = this.state.messages || [];
      if (this.state.loading && !messages.length) return "loading";
      return messages.length ? "list" : "empty";
    }

    messageCards() {
      return (this.state.messages || []).map((message) => {
        const type = message && message.message_type != null
          ? String(message.message_type) : "comment";
        const kind = type === "notification" ? "notification"
          : (type === "email" ? "email" : "comment");
        return {
          kind: kind,
          typeLabel: this.formatValue(MESSAGE, "message_type", type) || type,
          author: this.formatValue(MESSAGE, "author_id", message && message.author_id)
            || "System",
          subject: message && message.subject != null && message.subject !== ""
            ? String(message.subject) : "",
          body: message && message.body != null ? String(message.body) : ""
        };
      });
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "select-channel") {
        this.selectChannel(target.dataset.id);
      } else if (action === "toggle-create") {
        this.setState({ showCreate: !this.state.showCreate, createError: "" });
      } else if (action === "cancel-create") {
        this.setState({ showCreate: false, createError: "" });
      } else if (action === "create-channel") {
        this.createChannel();
      } else if (action === "discuss-send") {
        this.sendMessage();
      }
    }
  }

  /** js_class kanban renderer for mail.activity: metadata-driven activity badges. */
  class MailActivityBoard extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of ["activity_type_id", "summary", "date_deadline", "user_id", "state"]) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        badges.push('<span class="o_mail_activity_badge o_mail_activity_'
          + escapeHtml(name) + '">' + escapeHtml(this.formatValue(name, value)) + "</span>");
      }
      return badges.length
        ? '<div class="o_mail_activity_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("mail_activity_board", {
    type: "kanban",
    Controller: MailActivityBoard,
    props: kanban ? kanban.props : undefined
  }, { force: true });

  /** Odoo 20 systray messaging item: Discuss entry with unread badge. */
  class MailSystrayMessaging extends runtime.Component {
    static get template() { return "mail.SystrayMessaging"; }

    unreadCount() {
      const store = this.props.store || (this.props.env && this.props.env.store);
      const count = store && typeof store.get === "function" ? store.get("unreadMessages") : 0;
      const value = Number(count) || 0;
      return value > 0 ? value : 0;
    }

    onAction(action) {
      if (action !== "open-discuss") return;
      if (typeof this.props.onOpenDiscuss === "function") this.props.onOpenDiscuss();
    }
  }

  const systrayRegistry = sdk.registry.category("systray");
  if (!systrayRegistry.contains("mail.messaging_menu"))
    systrayRegistry.add("mail.messaging_menu", {
      Component: MailSystrayMessaging,
      isDisplayed: () => true
    }, { sequence: 30 });

  if (window.jodooComponents && typeof window.jodooComponents.register === "function") {
    window.jodooComponents.register("mail.chatter", MailChatter);
    window.jodooComponents.register("mail.activity", MailActivities);
    window.jodooComponents.register("mail.discuss", MailDiscuss);
  }

  runtime.MailChatter = MailChatter;
  runtime.ChatterComposerActions = ChatterComposerActions;
  runtime.MailActivities = MailActivities;
  runtime.MailDiscuss = MailDiscuss;
  runtime.MailActivityBoard = MailActivityBoard;
  runtime.MailSystrayMessaging = MailSystrayMessaging;
})();
