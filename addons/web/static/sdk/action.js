import { EventBus } from "./bus.js";
import { registry } from "./registry.js";

const sdk = { EventBus, registry };

  /** OWS §5 / §11 / §13.2: exactly six built-in action types. */
  const BUILTIN_ACTION_TYPES = Object.freeze([
    "ir.actions.act_url",
    "ir.actions.act_window",
    "ir.actions.act_window_close",
    "ir.actions.client",
    "ir.actions.server",
    "ir.actions.report"
  ]);
  const BUILTIN_SET = new Set(BUILTIN_ACTION_TYPES);
  /** Odoo 20 JWC-ACTION-007 CTX_KEY_REGEX. */
  const CTX_KEY_REGEX = /^(?:(?:default_|search_default_|show_).+|.+_view_ref|group_by|active_id|active_ids|orderedBy)$/;
  const EMBEDDED_CONTEXT_KEYS = [
    "current_embedded_action_id", "parent_action_embedded_actions",
    "parent_action_id", "from_embedded_action"
  ];
  const CLIENT_DICT_LIMIT = 16384;

  /** Parses a bounded client action dict (Odoo context/params), stripping prototype keys. */
  function parseClientDict(raw) {
    if (!raw) return {};
    if (typeof raw === "object" && !Array.isArray(raw)) return raw;
    if (typeof raw !== "string") return {};
    const text = raw.trim();
    if (!text || text === "{}" || text.length > CLIENT_DICT_LIMIT) return {};
    try {
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return {};
      const out = {};
      for (const [key, value] of Object.entries(parsed))
        if (key !== "__proto__" && key !== "constructor" && key !== "prototype")
          out[key] = value;
      return out;
    } catch (e) {
      return {};
    }
  }

  /** OWS §13.2 action_context_keys: forwarded action context filtering. */
  function forwardActionContext(context, options) {
    const opt = options || {};
    const out = Object.create(null);
    for (const [key, value] of Object.entries(context || {})) {
      if (CTX_KEY_REGEX.test(key)) continue;
      if (!opt.isEmbeddedAction && EMBEDDED_CONTEXT_KEYS.includes(key)) continue;
      out[key] = value;
    }
    return out;
  }

  function normalizeActionContext(context, options) {
    if (!context) return context;
    let parsed = context;
    if (typeof context === "string") {
      try { parsed = JSON.parse(context); } catch (e) { return context; }
    }
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return context;
    return forwardActionContext(parsed, options);
  }

  /**
   * OWS Action System: last-request-wins dispatch, six built-in executors,
   * uncommitted-changes guard, actions/action_handlers registry identity.
   */
  class ActionManager {
    constructor(client, env) {
      this.client = client || null;
      this.env = env || {};
      this.bus = new sdk.EventBus();
      this.stack = [];
      this.dialogStack = [];
      this.handlers = new Map();
      this.dispatcher = null;
      this.beforeLeave = null;
      this.actionsRegistry = sdk.registry.category("actions");
      this.actionHandlersRegistry = sdk.registry.category("action_handlers");
      this.reportHandler = null;
      this._seq = 0;
      this.lastRequestId = 0;
      this.executors = {
        "ir.actions.act_url": (action, options, id) => this.executeActUrl(action, options, id),
        "ir.actions.act_window": (action, options, id) => this.executeActWindow(action, options, id),
        "ir.actions.act_window_close": (action, options, id) => this.executeActWindowClose(action, options, id),
        "ir.actions.client": (action, options, id) => this.executeClientAction(action, options, id),
        "ir.actions.server": (action, options, id) => this.executeServerAction(action, options, id),
        "ir.actions.report": (action, options, id) => this.executeReportAction(action, options, id)
      };
    }

    get currentAction() { return this.stack.length ? this.stack[this.stack.length - 1] : null; }
    get breadcrumbs() { return this.stack.map((a) => a.name || a.res_model || a.type); }

    registerActionHandler(type, handler) {
      if (typeof type !== "string" || !type || BUILTIN_SET.has(type)
          || type.startsWith("__") || typeof handler !== "function")
        throw new Error("invalid action handler: " + type);
      this.handlers.set(type, handler);
      this.actionHandlersRegistry.add(type, handler, { force: true });
      return this;
    }

    setDispatcher(fn) { this.dispatcher = typeof fn === "function" ? fn : null; return this; }
    setUncommittedChangesCheck(fn) {
      this.beforeLeave = typeof fn === "function" ? fn : null;
      return this;
    }
    setEnv(env) { this.env = env || {}; return this; }
    /** Installs the host callback that presents a generated /report/... document. */
    setReportHandler(fn) { this.reportHandler = typeof fn === "function" ? fn : null; return this; }

    /** Builds the /web/action/report payload from an ir.actions.report descriptor. */
    reportRequest(action, options) {
      const opt = options || {};
      const ctx = Object.assign({},
        action.context && typeof action.context === "object" ? action.context : {},
        opt.context && typeof opt.context === "object" ? opt.context : {});
      const rawIds = opt.active_ids || ctx.active_ids
        || (opt.active_id != null ? [opt.active_id]
          : ctx.active_id != null ? [ctx.active_id] : []);
      const ids = Array.isArray(rawIds) ? rawIds : [rawIds];
      return {
        report_name: action.id != null ? null : (action.report_name || null),
        report_type: action.report_type || null,
        format: opt.format || (action.report_type === "qweb-html" ? "html"
          : action.report_type === "qweb-text" ? "text"
          : action.report_type === "qweb-pdf" ? "pdf" : null),
        action_id: action.id != null ? action.id : null,
        xmlid: action.xmlid || null,
        active_ids: ids,
        active_id: opt.active_id != null ? opt.active_id : ctx.active_id,
        context: ctx,
        data: opt.data || null
      };
    }

    async loadAction(params) {
      // §13.2 action_load_result: a client action registry tag short-circuits the RPC.
      if (typeof params === "string" && this.actionsRegistry.contains(params))
        return { target: "current", tag: params, type: "ir.actions.client" };
      if (!this.client) throw new Error("No RPC client attached");
      return this.client.action(params);
    }

    /** WCR-ACTION-001/002/003/006: keepLast dispatch with fixed built-in switch. */
    async doAction(action, options) {
      const opt = options || {};
      const requestId = ++this._seq;
      this.lastRequestId = requestId;
      if (!action || typeof action !== "object" || typeof action.type !== "string" || !action.type)
        throw new Error("unknown action type: " + (action && action.type));
      const executor = this.executors[action.type];
      if (executor) return executor(action, opt, requestId);
      const handler = this.actionHandlersRegistry.get(action.type, null) || this.handlers.get(action.type);
      if (typeof handler !== "function")
        throw new Error("unknown action type: " + action.type);
      const result = handler.length >= 2
        ? await handler(action, this)
        : await handler({ env: this.env, action: action, options: opt });
      if (requestId !== this.lastRequestId) return undefined;
      if (result && typeof result === "object" && typeof result.type === "string")
        return this.doAction(result, opt);
      return result;
    }

    /** Adopts an action only if it is still the most recent request. */
    open(action, options, requestId, context) {
      if (requestId !== this.lastRequestId) return undefined;
      const index = this.stack.length;
      this.stack.push(action);
      this.bus.emit("action:opened", { action: action, index: index });
      if (this.dispatcher) this.dispatcher(action, index, context || {});
      return action;
    }

    executeActUrl(action, options, requestId) {
      return this.open(action, options, requestId, { kind: "act_url" });
    }

    /** WCR-ACTION-004: check uncommitted changes before non-new act_window navigation. */
    async executeActWindow(action, options, requestId) {
      if (action.target !== "new" && !options.newWindow && !options.forceLeave
          && typeof this.beforeLeave === "function") {
        const allowed = await this.beforeLeave(action, options);
        if (requestId !== this.lastRequestId) return undefined;
        if (allowed === false) {
          this.bus.emit("action:blocked", { action: action, reason: "uncommitted_changes" });
          return null;
        }
      }
      const next = action.context
        ? Object.assign({}, action, { context: normalizeActionContext(action.context, options) })
        : action;
      return this.open(next, options, requestId, { kind: "act_window" });
    }

    executeActWindowClose(action, options) {
      this.close();
      if (typeof options.onClose === "function") options.onClose(options.onCloseInfo);
      return null;
    }

    /** WCR-ACTION-005: resolve client action tags through the actions registry. */
    executeClientAction(action, options, requestId) {
      const tag = action.tag;
      if (typeof tag !== "string" || !tag || tag.startsWith("__"))
        throw new Error("client action requires a tag");
      if (!this.actionsRegistry.contains(tag))
        throw new Error("unknown client action tag: " + tag);
      const component = this.actionsRegistry.get(tag);
      if (!component)
        throw new Error("unknown client action tag: " + tag);
      const next = Object.assign({}, action, {
        context: normalizeActionContext(parseClientDict(action.context), options),
        params: parseClientDict(action.params)
      });
      return this.open(next, options, requestId, {
        kind: "client", tag: tag, component: component, params: next.params
      });
    }

    /** §13.2 action_run_result: falsy result becomes act_window_close. */
    async executeServerAction(action, options, requestId) {
      const raw = await this.runServerAction(action, options);
      if (requestId !== this.lastRequestId) return undefined;
      const result = raw || { type: "ir.actions.act_window_close" };
      if (result && typeof result === "object" && typeof result.type === "string") {
        if (!result.path && action.path) result.path = action.path;
        return this.doAction(result, options);
      }
      return result;
    }

    /** WCR-ACTION-003: generates the report document, then adopts the report action. */
    async executeReportAction(action, options, requestId) {
      const payload = this.reportRequest(action, options);
      let result = null;
      if (this.client && typeof this.client.request === "function"
          && (payload.report_name || payload.action_id || payload.xmlid)) {
        result = await this.client.request("/web/action/report", payload, "POST");
        if (requestId !== this.lastRequestId) return undefined;
      }
      const opened = this.open(action, options, requestId, { kind: "report", report: result });
      if (result && result.url && typeof this.reportHandler === "function")
        this.reportHandler(result, action, options);
      return opened;
    }

    async runServerAction(action, options) {
      if (!this.client) throw new Error("No RPC client attached");
      const params = {
        action_id: action.id,
        action_model: action.type,
        active_model: action.model_name || (action.context && action.context.active_model),
        context: action.context || {},
        uid: this.client.uid
      };
      const result = typeof this.client.runAction === "function"
        ? await this.client.runAction(params)
        : await this.client.request("/web/action/run", params, "POST");
      this.bus.emit("action:executed", { action: action, result: result });
      void options;
      return result;
    }

    close() {
      if (!this.stack.length) return null;
      const removed = this.stack.pop();
      this.bus.emit("action:closed", removed);
      if (this.dispatcher) this.dispatcher(null, this.stack.length - 1, { kind: "close" });
      return removed;
    }
  }

  sdk.ActionManager = ActionManager;
  sdk.BUILTIN_ACTION_TYPES = BUILTIN_ACTION_TYPES;
  sdk.forwardActionContext = forwardActionContext;
  sdk.parseClientDict = parseClientDict;
  if (window.odoo && typeof window.odoo === "object")
    Object.assign(window.odoo, { ActionManager, BUILTIN_ACTION_TYPES, forwardActionContext });

export { ActionManager, BUILTIN_ACTION_TYPES, forwardActionContext, parseClientDict };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
