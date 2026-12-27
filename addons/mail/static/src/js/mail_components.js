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

  const MESSAGE_FIELDS = ["subject", "body", "message_type", "subtype", "model", "res_id",
    "author_id", "tracked_field", "old_value", "new_value", "message_id"];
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

  const HTML_ALLOWED = new Set(["a", "b", "strong", "i", "em", "u", "s", "del", "ins",
    "code", "pre", "p", "br", "hr", "ul", "ol", "li", "blockquote", "span", "div",
    "h1", "h2", "h3", "h4", "h5", "h6"]);
  const HTML_VOID = new Set(["br", "hr"]);
  const HTML_SKIP = new Set(["script", "style", "iframe", "object", "embed",
    "template", "noscript", "textarea", "title", "svg", "math"]);

  function decodeHtmlEntities(text) {
    return String(text == null ? "" : text).replace(
      /&(#x[0-9a-f]+|#\d+|[a-z][a-z0-9]*);/gi, (all, name) => {
        if (name[0] === "#") {
          const code = name[1] === "x" || name[1] === "X"
            ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10);
          return Number.isFinite(code) && code > 0 && code <= 0x10FFFF
            ? String.fromCodePoint(code) : "";
        }
        const lower = name.toLowerCase();
        if (lower === "amp") return "&";
        if (lower === "lt") return "<";
        if (lower === "gt") return ">";
        if (lower === "quot") return '"';
        if (lower === "apos") return "'";
        if (lower === "nbsp") return "\u00A0";
        return all;
      });
  }

  function safeHref(value) {
    const href = decodeHtmlEntities(value).trim();
    if (!href) return "";
    const compact = href.replace(/[\u0000-\u0020\u007F]+/g, "");
    if (!compact) return "";
    if (/^(?:javascript|vbscript|data|file|blob):/i.test(compact)) return "";
    if (/^[a-z][a-z0-9+.-]*:/i.test(compact))
      return /^(?:https?:|mailto:|tel:)/i.test(compact) ? href : "";
    if (compact.startsWith("//")) return "";
    return href;
  }

  function tagAttr(rawTag, name) {
    const pattern = new RegExp("(?:^|\\s)" + name
      + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))", "i");
    const match = pattern.exec(rawTag);
    if (!match) return "";
    return match[1] !== undefined ? match[1] : (match[2] !== undefined ? match[2] : (match[3] || ""));
  }

  /** Allowlist HTML sanitizer for rich chatter message bodies. */
  function sanitizeHtml(raw) {
    const input = String(raw == null ? "" : raw);
    if (!input) return "";
    let out = "";
    const stack = [];
    let i = 0;
    while (i < input.length) {
      const lt = input.indexOf("<", i);
      if (lt < 0) {
        out += escapeHtml(decodeHtmlEntities(input.slice(i)));
        break;
      }
      if (lt > i) out += escapeHtml(decodeHtmlEntities(input.slice(i, lt)));
      if (input.startsWith("<!--", lt)) {
        const end = input.indexOf("-->", lt + 4);
        i = end < 0 ? input.length : end + 3;
        continue;
      }
      if (input.startsWith("<!", lt) || input.startsWith("<?", lt)) {
        const end = input.indexOf(">", lt + 2);
        i = end < 0 ? input.length : end + 1;
        continue;
      }
      const next = input[lt + 1] || "";
      if (next !== "/" && !/[a-zA-Z]/.test(next)) {
        out += "&lt;";
        i = lt + 1;
        continue;
      }
      let end = lt + 1;
      let quote = "";
      for (; end < input.length; end++) {
        const ch = input[end];
        if (quote) {
          if (ch === quote) quote = "";
        } else if (ch === '"' || ch === "'") quote = ch;
        else if (ch === ">") break;
      }
      if (end >= input.length) {
        out += escapeHtml(decodeHtmlEntities(input.slice(lt)));
        break;
      }
      const rawTag = input.slice(lt + 1, end);
      i = end + 1;
      const closing = rawTag.startsWith("/");
      const inner = closing ? rawTag.slice(1).trim() : rawTag.trim();
      const match = /^([a-zA-Z][a-zA-Z0-9:-]*)/.exec(inner);
      if (!match) {
        out += "&lt;";
        i = lt + 1;
        continue;
      }
      const tag = match[1].toLowerCase();
      const selfClosing = /\/\s*$/.test(inner);
      if (HTML_SKIP.has(tag)) {
        if (!closing && !selfClosing) {
          const rest = input.slice(i);
          const closeRe = new RegExp("<\\/\\s*" + tag + "\\b[^>]*>", "i");
          const found = closeRe.exec(rest);
          if (found) i += found.index + found[0].length;
          else i = input.length;
        }
        continue;
      }
      if (!HTML_ALLOWED.has(tag)) continue;
      if (closing) {
        const at = stack.lastIndexOf(tag);
        if (at >= 0) {
          while (stack.length > at) out += "</" + stack.pop() + ">";
        }
        continue;
      }
      if (tag === "a") {
        const href = safeHref(tagAttr(inner, "href"));
        const title = decodeHtmlEntities(tagAttr(inner, "title")).trim();
        let attrs = "";
        if (href) attrs += ' href="' + escapeHtml(href) + '"';
        if (title) attrs += ' title="' + escapeHtml(title) + '"';
        if (/^https?:/i.test(href)) attrs += ' target="_blank" rel="noopener noreferrer"';
        out += "<a" + attrs + ">";
      } else {
        out += "<" + tag + ">";
      }
      if (!selfClosing && !HTML_VOID.has(tag)) stack.push(tag);
    }
    while (stack.length) out += "</" + stack.pop() + ">";
    return out;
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
  }

  /**
   * Mail chatter client action: thread messages, tracked notifications,
   * followers and planned activities for a mail.thread record (params model
   * and res_id), or recent messages across records when unscoped.
   */
  class MailChatter extends MailComponent {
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
        composerError: ""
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

    postMessage() {
      const target = this.target;
      if (!target) {
        this.setState({ composerError: "Open chatter from a record to post a message" });
        return Promise.resolve(null);
      }
      const field = this.el && this.el.querySelector("[data-action='chatter-body']");
      const body = field ? String(field.value == null ? "" : field.value).trim() : "";
      if (!body) {
        this.setState({ composerError: "Write a message first" });
        return Promise.resolve(null);
      }
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") {
        this.setState({ composerError: "Dataset is unavailable" });
        return Promise.resolve(null);
      }
      this.setState({ posting: true, composerError: "" });
      return Promise.resolve()
        .then(() => dataset.callKw(target.model, "message_post",
          [[target.id], body, "mail.mt_comment", ""]))
        .then(() => {
          this.notify("Message posted", "ok");
          return this.load();
        })
        .catch((error) => {
          const message = errorMessage(error);
          this.setState({ posting: false, composerError: message });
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

    completeActivity(activityId, method) {
      const id = positiveId(activityId);
      if (!id) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      return Promise.resolve()
        .then(() => dataset.callKw(ACTIVITY, method, [[id]]))
        .then(() => {
          this.notify(method === "action_done" ? "Activity done" : "Activity cancelled", "ok");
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
      const summary = read("summary");
      const deadline = read("date_deadline");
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

    scheduleFormHtml() {
      if (!this.target || !this.state.showSchedule) return "";
      const options = (this.state.types || []).map((type) => {
        const id = positiveId(type && type.id);
        if (!id) return "";
        const name = type && type.name != null && type.name !== ""
          ? String(type.name) : "#" + id;
        return '<option value="' + escapeHtml(String(id)) + '">'
          + escapeHtml(name) + "</option>";
      }).join("");
      const currentUser = positiveId(this.jodoo && this.jodoo.session
        && this.jodoo.session.uid);
      return '<div class="o_mail_chatter_schedule">'
        + "<h4>Schedule an activity</h4>"
        + '<div class="o_mail_schedule_grid">'
        + '<label>Activity type<select name="activity_type_id">'
        + (options || '<option value="">No types</option>') + "</select></label>"
        + '<label>Summary<input name="summary" type="text"/></label>'
        + '<label>Deadline<input name="date_deadline" type="date"/></label>'
        + '<label>User ID<input name="user_id" type="number" min="1"'
        + (currentUser ? ' value="' + escapeHtml(String(currentUser)) + '"' : "")
        + "/></label></div>"
        + '<div class="o_mail_composer_actions">'
        + '<button type="button" class="btn-primary" data-action="schedule"'
        + (this.state.scheduling ? " disabled" : "") + ">"
        + (this.state.scheduling ? "Scheduling..." : "Schedule") + "</button>"
        + '<button type="button" data-action="cancel-schedule">Cancel</button></div>'
        + (this.state.scheduleError
          ? '<div class="o_mail_error" role="alert">'
            + escapeHtml(this.state.scheduleError) + "</div>" : "")
        + "</div>";
    }

    messageHtml(message) {
      const type = message && message.message_type != null
        ? String(message.message_type) : "comment";
      const kind = type === "notification" ? "notification"
        : (type === "email" ? "email" : "comment");
      const typeLabel = this.formatValue(MESSAGE, "message_type", type) || type;
      const subject = message && message.subject != null && message.subject !== ""
        ? String(message.subject) : "";
      const body = message && message.body != null ? String(message.body) : "";
      const bodyHtml = sanitizeHtml(body);
      const author = this.formatValue(MESSAGE, "author_id", message && message.author_id);
      let tracked = "";
      if (message && message.tracked_field != null && message.tracked_field !== "") {
        tracked = '<span class="o_mail_chatter_tracked">'
          + escapeHtml(String(message.tracked_field)) + ": "
          + escapeHtml(String(message.old_value == null ? "" : message.old_value))
          + " \u2192 "
          + escapeHtml(String(message.new_value == null ? "" : message.new_value))
          + "</span>";
      }
      return '<article class="o_mail_chatter_message o_mail_chatter_' + kind + '">'
        + '<header class="o_mail_chatter_message_head">'
        + '<span class="o_mail_chatter_type">' + escapeHtml(typeLabel) + "</span>"
        + (author ? '<span class="o_mail_chatter_author">' + escapeHtml(author) + "</span>" : "")
        + "</header>"
        + (subject ? '<strong class="o_mail_chatter_subject">' + escapeHtml(subject) + "</strong>" : "")
        + (bodyHtml ? '<div class="o_mail_chatter_body">' + bodyHtml + "</div>" : "")
        + tracked + "</article>";
    }

    messagesHtml() {
      const messages = this.state.messages || [];
      if (this.state.loading && !messages.length)
        return '<div class="o_mail_loading">Loading messages...</div>';
      if (!messages.length)
        return '<div class="o_mail_empty">No messages yet.</div>';
      return '<div class="o_mail_chatter_messages o_mail_chatter_timeline">'
        + messages.map((message) => this.messageHtml(message)).join("") + "</div>";
    }

    composerHtml() {
      if (!this.target)
        return '<div class="o_mail_hint">Open chatter from a record to post messages, '
          + "manage followers and schedule activities.</div>";
      return '<div class="o_mail_chatter_composer">'
        + '<textarea data-action="chatter-body" rows="2" placeholder="Log a note..."></textarea>'
        + '<div class="o_mail_composer_actions">'
        + '<button type="button" class="btn-primary" data-action="post"'
        + (this.state.posting ? " disabled" : "") + ">"
        + (this.state.posting ? "Posting..." : "Post") + "</button></div>"
        + (this.state.composerError
          ? '<div class="o_mail_error" role="alert">'
            + escapeHtml(this.state.composerError) + "</div>" : "")
        + "</div>";
    }

    followersHtml() {
      if (!this.target) return "";
      const followers = this.state.followers || [];
      const partners = this.state.partners || [];
      const options = partners.map((partner) => {
        const id = positiveId(partner && partner.id);
        if (!id) return "";
        const name = partner && partner.name != null && partner.name !== ""
          ? String(partner.name) : "#" + id;
        return '<option value="' + escapeHtml(String(id)) + '">'
          + escapeHtml(name) + "</option>";
      }).join("");
      const items = followers.map((follower) => {
        const partnerId = positiveId(follower && follower.partner_id);
        const name = this.formatValue(FOLLOWERS, "partner_id", follower && follower.partner_id)
          || ("#" + partnerId);
        return '<li class="o_mail_follower">'
          + '<span class="o_mail_follower_name">' + escapeHtml(name) + "</span>"
          + '<button type="button" data-action="unsubscribe" data-partner-id="'
          + escapeHtml(String(partnerId)) + '">Unsubscribe</button></li>';
      }).join("");
      return '<section class="o_mail_chatter_section o_mail_chatter_followers">'
        + "<h3>Followers</h3>"
        + (items ? '<ul class="o_mail_follower_list">' + items + "</ul>"
          : '<div class="o_mail_empty">No followers yet.</div>')
        + '<div class="o_mail_follower_subscribe">'
        + '<select data-action="follower-partner" aria-label="Partner">'
        + (options || '<option value="">No partners</option>') + "</select>"
        + '<button type="button" data-action="subscribe">Subscribe</button></div></section>';
    }

    activitiesHtml() {
      if (!this.target) return "";
      const activities = this.state.activities || [];
      const items = activities.map((activity) => {
        const id = positiveId(activity && activity.id);
        const typeLabel = this.formatValue(ACTIVITY, "activity_type_id",
          activity && activity.activity_type_id);
        const summary = activity && activity.summary != null ? String(activity.summary) : "";
        const deadline = activity && activity.date_deadline != null
          ? String(activity.date_deadline) : "";
        return '<li class="o_mail_chatter_activity">'
          + '<span class="o_mail_chatter_activity_type">'
          + escapeHtml(typeLabel || "Activity") + "</span>"
          + '<span class="o_mail_chatter_activity_summary">'
          + escapeHtml(summary || "(no summary)") + "</span>"
          + (deadline ? '<span class="o_mail_chatter_activity_deadline">'
            + escapeHtml(deadline) + "</span>" : "")
          + '<div class="o_mail_chatter_activity_actions">'
          + '<button type="button" data-action="activity-done" data-id="'
          + escapeHtml(String(id)) + '">Done</button>'
          + '<button type="button" data-action="activity-cancel" data-id="'
          + escapeHtml(String(id)) + '">Cancel</button></div></li>';
      }).join("");
      return '<section class="o_mail_chatter_section o_mail_chatter_activities">'
        + '<div class="o_mail_section_head"><h3>Planned activities</h3>'
        + '<button type="button" data-action="toggle-schedule">'
        + (this.state.showSchedule ? "Close" : "Schedule activity") + "</button></div>"
        + (items ? '<ul class="o_mail_chatter_activity_list">' + items + "</ul>"
          : '<div class="o_mail_empty">No planned activities.</div>')
        + this.scheduleFormHtml()
        + "</section>";
    }

    html() {
      const target = this.target;
      const scope = target ? target.model + " #" + target.id
        : "Recent messages across records";
      return '<div class="o_mail_chatter'
        + (this.embedded ? " o_mail_chatter_embedded" : "") + '">'
        + '<header class="o_mail_chatter_header"><div><h2>Chatter</h2>'
        + "<p>" + escapeHtml(scope) + "</p></div>"
        + '<div class="o_mail_chatter_actions">'
        + (target && !this.embedded
          ? '<button type="button" data-action="open-target">Open record</button>' : "")
        + '<button type="button" data-action="refresh">Refresh</button></div></header>'
        + (this.state.error
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.error)
            + "</div>" : "")
        + '<div class="o_mail_chatter_layout">'
        + '<section class="o_mail_chatter_stream" aria-label="Messages">'
        + '<div class="o_mail_section_head"><h3>Messages</h3>'
        + '<span class="o_mail_count">'
        + escapeHtml(String((this.state.messages || []).length)) + " shown</span></div>"
        + this.messagesHtml() + this.composerHtml() + "</section>"
        + '<aside class="o_mail_chatter_side">'
        + this.followersHtml() + this.activitiesHtml() + "</aside>"
        + "</div></div>";
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "open-target") {
        if (this.target && this.jodoo && typeof this.jodoo.openForm === "function")
          this.jodoo.openForm(this.target.model, this.target.id);
      } else if (action === "post") {
        this.postMessage();
      } else if (action === "subscribe") {
        this.subscribe();
      } else if (action === "unsubscribe") {
        this.unsubscribe(target.dataset.partnerId);
      } else if (action === "toggle-schedule") {
        this.setState({ showSchedule: !this.state.showSchedule, scheduleError: "" });
      } else if (action === "cancel-schedule") {
        this.setState({ showSchedule: false, scheduleError: "" });
      } else if (action === "schedule") {
        this.scheduleActivity();
      } else if (action === "activity-done") {
        this.completeActivity(target.dataset.id, "action_done");
      } else if (action === "activity-cancel") {
        this.completeActivity(target.dataset.id, "action_cancel");
      }
    }
  }

  /**
   * Mail activity client action: scheduled activity list with state filters,
   * completion/cancellation and an activity scheduler delegating to the
   * mail.thread activity_schedule method.
   */
  class MailActivities extends MailComponent {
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
        formError: ""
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

    completeActivity(activityId, method) {
      const id = positiveId(activityId);
      if (!id) return Promise.resolve(null);
      const dataset = this.dataset;
      if (!dataset || typeof dataset.callKw !== "function") return Promise.resolve(null);
      return Promise.resolve()
        .then(() => dataset.callKw(ACTIVITY, method, [[id]]))
        .then(() => {
          this.notify(method === "action_done" ? "Activity done" : "Activity cancelled", "ok");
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
      const summary = read("summary");
      const deadline = read("date_deadline");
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

    filtersHtml() {
      const current = this.state.stateFilter || "";
      const chips = ACTIVITY_STATES.map((value) => {
        const label = value === "" ? "All"
          : (this.formatValue(ACTIVITY, "state", value) || value);
        return '<button type="button" class="o_mail_filter'
          + (current === value ? " active" : "") + '" data-action="filter-state" data-state="'
          + escapeHtml(value) + '">' + escapeHtml(label) + "</button>";
      }).join("");
      return '<div class="o_mail_filters" role="group" aria-label="Activity state filter">'
        + chips + "</div>";
    }

    scheduleFormHtml() {
      if (!this.state.showSchedule) return "";
      const options = (this.state.types || []).map((type) => {
        const id = positiveId(type && type.id);
        if (!id) return "";
        const name = type && type.name != null && type.name !== ""
          ? String(type.name) : "#" + id;
        return '<option value="' + escapeHtml(String(id)) + '">'
          + escapeHtml(name) + "</option>";
      }).join("");
      return '<section class="o_mail_activity_schedule">'
        + "<h3>Schedule an activity</h3>"
        + '<div class="o_mail_schedule_grid">'
        + '<label>Target model<input name="target_model" type="text" value="mail.channel"/></label>'
        + '<label>Record ID<input name="target_id" type="number" min="1"/></label>'
        + '<label>Activity type<select name="activity_type_id">'
        + (options || '<option value="">No types</option>') + "</select></label>"
        + '<label>Summary<input name="summary" type="text"/></label>'
        + '<label>Deadline<input name="date_deadline" type="date"/></label>'
        + '<label>User ID<input name="user_id" type="number" min="1"/></label>'
        + "</div>"
        + '<div class="o_mail_composer_actions">'
        + '<button type="button" class="btn-primary" data-action="schedule"'
        + (this.state.scheduling ? " disabled" : "") + ">Schedule</button>"
        + '<button type="button" data-action="cancel-schedule">Cancel</button></div>'
        + (this.state.formError
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.formError)
            + "</div>" : "")
        + "</section>";
    }

    activityCard(activity) {
      const id = positiveId(activity && activity.id);
      const state = activity && activity.state != null ? String(activity.state) : "planned";
      const stateLabel = this.formatValue(ACTIVITY, "state", state) || state;
      const typeLabel = this.formatValue(ACTIVITY, "activity_type_id",
        activity && activity.activity_type_id);
      const summary = activity && activity.summary != null && activity.summary !== ""
        ? String(activity.summary) : "(no summary)";
      const deadline = activity && activity.date_deadline != null
        ? String(activity.date_deadline) : "";
      const user = this.formatValue(ACTIVITY, "user_id", activity && activity.user_id);
      const resModel = safeModelName(activity && activity.res_model);
      const resId = positiveId(activity && activity.res_id);
      const recordButton = resModel && resId
        ? '<button type="button" data-action="open-record" data-model="'
          + escapeHtml(resModel) + '" data-res-id="' + escapeHtml(String(resId))
          + '">' + escapeHtml(resModel) + " #" + escapeHtml(String(resId)) + "</button>"
        : "";
      return '<article class="o_mail_activity_card o_mail_activity_' + escapeHtml(state) + '">'
        + '<div class="o_mail_activity_card_head">'
        + '<span class="o_mail_activity_state">' + escapeHtml(stateLabel) + "</span>"
        + '<span class="o_mail_activity_type">'
        + escapeHtml(typeLabel || "Activity") + "</span></div>"
        + '<strong class="o_mail_activity_summary">' + escapeHtml(summary) + "</strong>"
        + '<div class="o_mail_activity_meta">'
        + (deadline ? "<span>" + escapeHtml(deadline) + "</span>" : "")
        + (user ? "<span>" + escapeHtml(user) + "</span>" : "")
        + "</div>"
        + '<div class="o_mail_activity_card_actions">' + recordButton
        + (state === "planned"
          ? '<button type="button" class="btn-primary" data-action="activity-done" data-id="'
            + escapeHtml(String(id)) + '">Done</button>'
            + '<button type="button" data-action="activity-cancel" data-id="'
            + escapeHtml(String(id)) + '">Cancel</button>'
          : "")
        + "</div></article>";
    }

    activitiesHtml() {
      const activities = this.state.activities || [];
      if (this.state.loading && !activities.length)
        return '<div class="o_mail_loading">Loading activities...</div>';
      if (!activities.length)
        return '<div class="o_mail_empty">No activities match this filter.</div>';
      return '<div class="o_mail_activity_grid">'
        + activities.map((activity) => this.activityCard(activity)).join("") + "</div>";
    }

    html() {
      const count = (this.state.activities || []).length;
      return '<div class="o_mail_activities">'
        + '<header class="o_mail_activities_header"><div><h2>Activities</h2>'
        + "<p>Planned, done and cancelled activities across records.</p></div>"
        + '<div class="o_mail_activities_actions">'
        + '<button type="button" data-action="toggle-schedule">Schedule activity</button>'
        + '<button type="button" data-action="refresh">Refresh</button></div></header>'
        + this.filtersHtml()
        + (this.state.error
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.error)
            + "</div>" : "")
        + this.scheduleFormHtml()
        + '<section class="o_mail_activities_list" aria-label="Activities">'
        + '<div class="o_mail_section_head"><h3>Scheduled activities</h3>'
        + '<span class="o_mail_count">' + escapeHtml(String(count)) + " shown</span></div>"
        + this.activitiesHtml() + "</section></div>";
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

    channelsHtml() {
      const channels = this.state.channels || [];
      if (this.state.loading && !channels.length)
        return '<div class="o_mail_loading">Loading channels...</div>';
      if (!channels.length)
        return '<div class="o_mail_empty">No channels yet. Create the first channel.</div>';
      const items = channels.map((channel) => {
        const id = positiveId(channel && channel.id);
        const active = id === positiveId(this.state.activeId);
        const description = channel && channel.description != null
          && String(channel.description) !== "" ? String(channel.description) : "";
        return '<button type="button" class="o_mail_channel'
          + (active ? " active" : "") + '" data-action="select-channel" data-id="'
          + escapeHtml(String(id)) + '">'
          + '<span class="o_mail_channel_head"><span class="o_mail_channel_name">'
          + escapeHtml(this.channelName(channel)) + "</span>"
          + '<span class="o_mail_channel_type">'
          + escapeHtml(this.channelTypeLabel(channel)) + "</span></span>"
          + (description ? '<span class="o_mail_channel_desc">'
            + escapeHtml(description) + "</span>" : "")
          + "</button>";
      }).join("");
      return '<div class="o_mail_channel_list">' + items + "</div>";
    }

    createFormHtml() {
      if (!this.state.showCreate) return "";
      const declared = this.selectionOptions(CHANNEL, "channel_type");
      const options = (declared.length ? declared : [
        { key: "channel", label: "Channel" },
        { key: "chat", label: "Chat" },
        { key: "group", label: "Group" }
      ]).map((option) => '<option value="' + escapeHtml(option.key) + '">'
        + escapeHtml(option.label) + "</option>").join("");
      return '<section class="o_mail_channel_create">'
        + "<h3>New channel</h3>"
        + '<div class="o_mail_channel_create_grid">'
        + '<label>Name<input name="channel-name" type="text"/></label>'
        + '<label>Type<select name="channel-type">' + options + "</select></label>"
        + '<label>Description<input name="channel-description" type="text"/></label>'
        + "</div>"
        + '<div class="o_mail_composer_actions">'
        + '<button type="button" class="btn-primary" data-action="create-channel"'
        + (this.state.creating ? " disabled" : "") + ">Create</button>"
        + '<button type="button" data-action="cancel-create">Cancel</button></div>'
        + (this.state.createError
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.createError)
            + "</div>" : "")
        + "</section>";
    }

    messageHtml(message) {
      const type = message && message.message_type != null
        ? String(message.message_type) : "comment";
      const kind = type === "notification" ? "notification"
        : (type === "email" ? "email" : "comment");
      const typeLabel = this.formatValue(MESSAGE, "message_type", type) || type;
      const author = this.formatValue(MESSAGE, "author_id", message && message.author_id);
      const subject = message && message.subject != null && message.subject !== ""
        ? String(message.subject) : "";
      const body = message && message.body != null ? String(message.body) : "";
      return '<article class="o_mail_discuss_message o_mail_discuss_' + kind + '">'
        + '<header class="o_mail_discuss_message_head">'
        + '<span class="o_mail_discuss_author">'
        + escapeHtml(author || "System") + "</span>"
        + '<span class="o_mail_discuss_type">' + escapeHtml(typeLabel) + "</span>"
        + "</header>"
        + (subject ? "<strong>" + escapeHtml(subject) + "</strong>" : "")
        + (body ? '<div class="o_mail_discuss_body">' + escapeHtml(body) + "</div>" : "")
        + "</article>";
    }

    messagesHtml(activeChannel) {
      if (!activeChannel)
        return '<div class="o_mail_empty">Select or create a channel to start discussing.</div>';
      const messages = this.state.messages || [];
      if (this.state.loading && !messages.length)
        return '<div class="o_mail_loading">Loading messages...</div>';
      if (!messages.length)
        return '<div class="o_mail_empty">No messages in this channel yet.</div>';
      return '<div class="o_mail_discuss_messages">'
        + messages.map((message) => this.messageHtml(message)).join("") + "</div>";
    }

    composerHtml(activeChannel) {
      if (!activeChannel) return "";
      return '<div class="o_mail_discuss_composer">'
        + '<textarea data-action="discuss-body" rows="2" placeholder="Write a message..."></textarea>'
        + '<div class="o_mail_composer_actions">'
        + '<button type="button" class="btn-primary" data-action="discuss-send"'
        + (this.state.composing ? " disabled" : "") + ">"
        + (this.state.composing ? "Posting..." : "Send") + "</button></div>"
        + (this.state.composerError
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.composerError)
            + "</div>" : "")
        + "</div>";
    }

    html() {
      const activeId = positiveId(this.state.activeId);
      const channels = this.state.channels || [];
      const activeChannel = channels.find((channel) => positiveId(channel && channel.id) === activeId)
        || null;
      const description = activeChannel && activeChannel.description != null
        && String(activeChannel.description) !== "" ? String(activeChannel.description) : "";
      return '<div class="o_mail_discuss">'
        + '<header class="o_mail_discuss_header"><div><h2>Discuss</h2>'
        + "<p>Channels, direct chats and message history.</p></div>"
        + '<div class="o_mail_discuss_actions">'
        + '<button type="button" data-action="toggle-create">New channel</button>'
        + '<button type="button" data-action="refresh">Refresh</button></div></header>'
        + (this.state.error
          ? '<div class="o_mail_error" role="alert">' + escapeHtml(this.state.error)
            + "</div>" : "")
        + this.createFormHtml()
        + '<div class="o_mail_discuss_layout">'
        + '<aside class="o_mail_discuss_channels" aria-label="Channels">'
        + '<div class="o_mail_section_head"><h3>Channels</h3>'
        + '<span class="o_mail_count">' + escapeHtml(String(channels.length)) + "</span></div>"
        + this.channelsHtml() + "</aside>"
        + '<section class="o_mail_discuss_stream" aria-label="Conversation">'
        + (activeChannel
          ? '<div class="o_mail_discuss_channel_head"><h3>'
            + escapeHtml(this.channelName(activeChannel)) + "</h3>"
            + '<span class="o_mail_discuss_channel_type">'
            + escapeHtml(this.channelTypeLabel(activeChannel)) + "</span>"
            + (description ? '<p>' + escapeHtml(description) + "</p>" : "")
            + "</div>"
          : "")
        + this.messagesHtml(activeChannel) + this.composerHtml(activeChannel)
        + "</section></div></div>";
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

  function componentFor(Component) {
    return {
      mount(container, payload, jodoo) {
        const component = new Component({
          jodoo: jodoo || window.jodoo || null,
          payload: payload || {}
        }, null);
        component.mount(container);
        return component;
      }
    };
  }

  if (window.jodooComponents && typeof window.jodooComponents.register === "function") {
    window.jodooComponents.register("mail.chatter", componentFor(MailChatter));
    window.jodooComponents.register("mail.activity", componentFor(MailActivities));
    window.jodooComponents.register("mail.discuss", componentFor(MailDiscuss));
  }

  runtime.MailChatter = MailChatter;
  runtime.MailActivities = MailActivities;
  runtime.MailDiscuss = MailDiscuss;
  runtime.MailActivityBoard = MailActivityBoard;
})();
