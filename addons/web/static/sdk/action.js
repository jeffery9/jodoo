import { EventBus } from "./bus.js";
import { registry } from "./registry.js";
import { Domain } from "./domain.js";

const sdk = { EventBus, registry, Domain };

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

  /** Odoo makeContext(...contexts): later contexts override earlier; null/undefined delete. */
  function makeContext(...contexts) {
    const list = contexts.length === 1 && Array.isArray(contexts[0]) ? contexts[0] : contexts;
    const out = {};
    for (const raw of list) {
      let ctx = raw;
      if (typeof ctx === "string") ctx = parseClientDict(ctx);
      if (!ctx || typeof ctx !== "object" || Array.isArray(ctx)) continue;
      for (const [key, value] of Object.entries(ctx)) {
        if (key === "__proto__" || key === "constructor" || key === "prototype") continue;
        if (value === null || value === undefined) delete out[key];
        else out[key] = value;
      }
    }
    return out;
  }

  /** OWL-equivalent Markup wrapper for trusted Odoo action help HTML. */
  class Markup {
    constructor(value) { this.__html = String(value == null ? "" : value); }
    toString() { return this.__html; }
  }

  /** JWC-ACTION-002/004: normalize loaded act_window views into ordered [id, mode] pairs. */
  function normalizeActionViews(action) {
    const pairs = [];
    const seen = new Set();
    const explicit = Array.isArray(action.views) ? action.views
      : (Array.isArray(action.view_ids) ? action.view_ids : []);
    for (const entry of explicit) {
      const pair = Array.isArray(entry) ? entry
        : (entry && typeof entry === "object" ? [entry.view_id || false, entry.type] : null);
      if (!pair || !pair[1]) continue;
      const mode = String(pair[1]);
      if (seen.has(mode)) continue;
      seen.add(mode);
      pairs.push([pair[0] || false, mode]);
    }
    const viewId = action.view_id;
    if (Array.isArray(viewId) && viewId[1]) {
      const type = String(viewId[1]);
      if (!seen.has(type)) {
        seen.add(type);
        pairs.push([viewId[0] || false, type]);
      }
    }
    for (const mode of String(action.view_mode || "list,form").split(",")) {
      const trimmed = mode.trim();
      if (!trimmed || seen.has(trimmed)) continue;
      seen.add(trimmed);
      pairs.push([false, trimmed]);
    }
    const modes = pairs.map((p) => p[1]);
    if (modes.length && modes.every((m) => m === "form" || m === "search")) {
      const form = pairs.find((p) => p[1] === "form");
      return form ? [form] : pairs.slice(0, 1);
    }
    if (!modes.includes("search")) pairs.push([action.search_view_id || false, "search"]);
    return pairs;
  }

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

  /** JWC-ACTION-009: raised when an action cannot be resolved; callers recover via recoverAction. */
  class MissingActionError extends Error {
    constructor(message, action) {
      super(message);
      this.name = "MissingActionError";
      this.action = action || null;
    }
  }

  const DIALOG_SIZES = Object.freeze({
    extra_large: "xl", xl: "xl", large: "lg", lg: "lg",
    medium: "md", md: "md", small: "sm", sm: "sm"
  });

  function isSmallViewport(viewport) {
    const w = viewport && typeof viewport === "object"
      ? (viewport.size !== undefined ? viewport.size : viewport.width) : viewport;
    if (w === "XS" || w === "SM") return true;
    if (w === "MD" || w === "LG" || w === "XL" || w === "XXL") return false;
    const n = Number(w);
    return Number.isFinite(n) && n > 0 && n < 768;
  }

  /** JWC-ACTION-009 / JWC-LAYOUT-004: mobile_view_mode override (default kanban). */
  function mobileViewMode(action, viewport) {
    if (!isSmallViewport(viewport)) return null;
    const mobile = action && typeof action === "object" ? action.mobile_view_mode : null;
    return typeof mobile === "string" && mobile ? mobile : "kanban";
  }

  /** JWC-ACTION-009: target enum to presentation flags and dialog parameters. */
  function prepareTarget(action, options) {
    const act = action || {};
    const opt = options || {};
    const ctx = Object.assign({}, act.context, opt.context);
    const target = act.target || "current";
    const rawSize = ctx.dialog_size || opt.dialog_size;
    const sizeKey = typeof rawSize === "string" ? rawSize.toLowerCase() : "";
    const mode = target === "new" ? "inDialog" : "content";
    return {
      target: target,
      display: { mode: mode, header: ctx.header, footer: ctx.footer },
      dialogSize: DIALOG_SIZES[sizeKey] || "md",
      noBreadcrumbs: target === "new" || target === "main" || act._noBreadcrumbs === true
        || ctx.no_breadcrumbs === true,
      clearBreadcrumbs: target === "main",
      pushRouter: target !== "new" && target !== "newWindow",
      fullscreen: target === "fullscreen",
      newWindow: target === "newWindow",
      readonly: target === "new" ? false : act.readonly,
      header: ctx.header,
      footer: ctx.footer
    };
  }

  /** JWC-ACTION-009: initial view precedence (deep link, res_id, mobile, view_mode). */
  function selectInitialView(action, options) {
    const act = action || {};
    const opt = options || {};
    const views = Array.isArray(act.views) ? act.views : [];
    const modes = typeof act.view_mode === "string"
      ? act.view_mode.split(",").map((s) => s.trim()).filter(Boolean)
      : views.map((v) => (Array.isArray(v) ? v[1] : v && v.type)).filter(Boolean);
    const available = Array.isArray(opt.availableViews) ? opt.availableViews : null;
    const exists = (type) => !available || available.includes(type);
    const deep = opt.hash && opt.hash.view;
    if (typeof deep === "string" && deep && exists(deep) && modes.includes(deep)) return deep;
    if (opt.viewType && exists(opt.viewType) && modes.includes(opt.viewType)) return opt.viewType;
    if (opt.resId != null || act.res_id != null) {
      if (exists("form") && modes.includes("form")) return "form";
    }
    const mobile = mobileViewMode(act, opt.viewport != null ? opt.viewport : opt.isSmall)
      || opt.mobileViewMode;
    if (mobile && exists(mobile) && modes.includes(mobile)) return mobile;
    for (const mode of modes) if (exists(mode)) return mode;
    return modes[0] || null;
  }

  /** JWC-ACTION-009: embedded action selection from user config. */
  function selectEmbeddedAction(action, options) {
    const ids = action && Array.isArray(action.embedded_action_ids)
      ? action.embedded_action_ids : [];
    if (!ids.length) return null;
    const configured = options && options.settings
      && Array.isArray(options.settings.embedded_actions_config_ids)
      ? options.settings.embedded_actions_config_ids : [];
    for (const id of configured) if (ids.includes(id)) return id;
    return ids[0];
  }

  /** JWC-ACTION-009: _getViewInfo capability flags. */
  function getViewInfoFlags(action, options) {
    const act = action || {};
    const opt = options || {};
    const ctx = Object.assign({}, act.context, opt.context);
    const help = act.help && typeof act.help === "object" && typeof act.help.toString === "function"
      ? act.help.toString() : act.help;
    return {
      noContentHelp: help || null,
      useSampleModel: Boolean(ctx.sample || act.sample),
      limit: opt.limit != null ? opt.limit : (act.limit != null ? act.limit : null),
      count: opt.count != null ? opt.count : (act.count != null ? act.count : null),
      disableFavorites: Boolean(ctx.search_disable_custom_filters),
      hideViewSwitcher: act.target === "new"
    };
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
      this._breadcrumbCache = new Map();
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
    get breadcrumbs() {
      return this.stack.map((a) => a.display_name || a.name || a.res_model || a.type);
    }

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
    const pdfEngine = typeof action.report_type === "string"
      && action.report_type.startsWith("qweb-pdf-")
      ? action.report_type.slice("qweb-pdf-".length) : null;
    return {
      report_name: action.id != null ? null : (action.report_name || null),
      report_type: action.report_type || null,
      format: opt.format || (action.report_type === "qweb-html" ? "html"
        : action.report_type === "qweb-text" ? "text"
        : typeof action.report_type === "string" && action.report_type.startsWith("qweb-pdf")
          ? "pdf" : null),
      engine: pdfEngine,
        action_id: action.id != null ? action.id : null,
        xmlid: action.xmlid || null,
        active_ids: ids,
        active_id: opt.active_id != null ? opt.active_id : ctx.active_id,
        context: ctx,
        data: opt.data || null
      };
    }

    /** JWC-ACTION-004: Odoo 20 action preprocessing on a copy, never mutating cached actions. */
    preprocessAction(action, options) {
      if (!action || typeof action !== "object") return action;
      const opt = options || {};
      const next = Object.assign({}, action);
      try { next._originalAction = JSON.stringify(action); }
      catch (e) { /* non-serializable action is kept without an original snapshot */ }
      const userContext = opt.userContext
        || (this.env && this.env.user && this.env.user.context) || {};
      const ctx = makeContext(userContext, opt.context, action.context);
      if (typeof next.domain === "string" && sdk.Domain
          && typeof sdk.Domain.parseString === "function") {
        try { next.domain = Domain.parseString(next.domain, ctx); }
        catch (e) { /* invalid string domain is left for Odoo expression evaluation */ }
      }
      if (typeof next.help === "string") {
        const trimmed = next.help.trim();
        if (!trimmed || trimmed === "<p></p>" || trimmed === "<p><br></p>") delete next.help;
        else next.help = new Markup(trimmed);
      }
      if (ctx.no_breadcrumbs !== undefined) {
        next._noBreadcrumbs = !!ctx.no_breadcrumbs;
        delete ctx.no_breadcrumbs;
      }
      next.context = ctx;
      if (next.type === "ir.actions.act_window" || next.type === "ir.actions.client") {
        if (!next.target) next.target = "current";
      }
      if (next.type === "ir.actions.act_window") {
        next.views = normalizeActionViews(next);
        next.controllers = {};
      }
      return next;
    }

    async loadAction(params, options) {
      const opt = options || {};
      // §13.2 action_load_result: a client action registry tag short-circuits the RPC.
      if (typeof params === "string" && this.actionsRegistry.contains(params))
        return this.preprocessAction({ target: "current", tag: params, type: "ir.actions.client" }, opt);
      if (!this.client) throw new Error("No RPC client attached");
      const settings = opt.cache === false ? undefined : { cache: { type: "disk" } };
      const requestParams = typeof params === "string"
        ? Object.assign({ action_id: params }, opt.params || {})
        : params;
      const raw = typeof this.client.action === "function"
        ? await this.client.action(requestParams, settings)
        : await this.client.request("/web/action/load",
          Object.assign({ uid: this.client.uid }, requestParams), "GET", settings);
      return this.preprocessAction(raw, opt);
    }

    /** JWC-ACTION-006: batch /web/action/load_breadcrumbs with key-based cache and warn on errors. */
    async loadBreadcrumbs(controllers, options) {
      const list = Array.isArray(controllers) ? controllers : [];
      const opt = options || {};
      const cache = this._breadcrumbCache;
      const pending = [];
      const keys = [];
      for (const controller of list) {
        const picked = {
          action: controller.action == null ? undefined : controller.action,
          model: controller.model == null ? undefined : controller.model,
          resId: controller.resId == null ? undefined : controller.resId
        };
        const key = JSON.stringify(picked);
        if (key in cache && !opt.force) continue;
        pending.push(picked);
        keys.push(key);
        cache[key] = null;
      }
      if (pending.length && this.client) {
        const body = Object.assign({ actions: pending, uid: this.client.uid }, opt.params || {});
        const response = await this.client.request("/web/action/load_breadcrumbs", body, "POST");
        const results = response && Array.isArray(response.result)
          ? response.result
          : (Array.isArray(response) ? response : []);
        for (let i = 0; i < keys.length; i++)
          cache[keys[i]] = results[i] || { error: "missing breadcrumb result" };
      }
      const merged = [];
      for (const controller of list) {
        const picked = {
          action: controller.action == null ? undefined : controller.action,
          model: controller.model == null ? undefined : controller.model,
          resId: controller.resId == null ? undefined : controller.resId
        };
        const entry = cache[JSON.stringify(picked)];
        if (!entry || entry.error) {
          if (entry && entry.error && typeof console !== "undefined"
              && typeof console.warn === "function")
            console.warn("Breadcrumb could not be loaded: " + entry.error);
          continue;
        }
        if (entry.display_name !== undefined) controller.display_name = entry.display_name;
        merged.push(controller);
      }
      return merged;
    }

    /** WCR-ACTION-001/002/003/006: keepLast dispatch with fixed built-in switch. */
    async doAction(action, options) {
      const opt = options || {};
      const requestId = ++this._seq;
      this.lastRequestId = requestId;
      try {
        if (!action || typeof action !== "object" || typeof action.type !== "string" || !action.type)
          throw new MissingActionError("unknown action type: " + (action && action.type), action);
        const executor = this.executors[action.type];
        let result;
        if (executor) {
          result = await executor(action, opt, requestId);
        } else {
          const handler = this.actionHandlersRegistry.get(action.type, null)
            || this.handlers.get(action.type);
          if (typeof handler !== "function")
            throw new MissingActionError("unknown action type: " + action.type, action);
          result = handler.length >= 2
            ? await handler(action, this)
            : await handler({ env: this.env, action: action, options: opt });
          if (requestId !== this.lastRequestId) return undefined;
          if (result && typeof result === "object" && typeof result.type === "string")
            return this.doAction(result, opt);
        }
        if (requestId !== this.lastRequestId) return undefined;
        if (typeof opt.onActionReady === "function") opt.onActionReady(action, result);
        if (!opt.isEffect) await this.runEffect(action, opt);
        return result;
      } catch (error) {
        this.bus.emit("action:error", { action: action, error: error, stack: this.stack.slice() });
        throw error;
      }
    }

    /** JWC-ACTION-009: run params.effect or action.effect after a successful dispatch. */
    async runEffect(action, options) {
      const act = action || {};
      const params = act.params && typeof act.params === "object" ? act.params : {};
      const effect = params.effect || act.effect;
      if (!effect) return null;
      const effects = Array.isArray(effect) ? effect : [effect];
      const results = [];
      for (const item of effects) {
        if (!item) continue;
        if (typeof item === "object" && typeof item.type === "string")
          results.push(await this.doAction(item, Object.assign({}, options, { isEffect: true })));
        else this.bus.emit("action:effect", { effect: item, action: act });
      }
      return results.length === 1 ? results[0] : results;
    }

    /** JWC-ACTION-009: restore previous controller or request the default app on missing actions. */
    async recoverAction(error, options) {
      const opt = options || {};
      this.bus.emit("action:error", { error: error, stack: this.stack.slice() });
      if (error instanceof MissingActionError) {
        if (this.stack.length) {
          const removed = this.close();
          this.bus.emit("ACTION_MANAGER:UI-UPDATED", { stack: this.stack.slice() });
          return removed;
        }
        this.bus.emit("WEBCLIENT:LOAD_DEFAULT_APP", { reason: error.message, options: opt });
        return null;
      }
      if (this.stack.length) {
        const failed = this.stack.pop();
        this.bus.emit("action:closed", failed);
        this.bus.emit("ACTION_MANAGER:UI-UPDATED", { stack: this.stack.slice() });
        if (this.dispatcher) this.dispatcher(this.currentAction, this.stack.length - 1, { kind: "restore" });
        return failed;
      }
      return null;
    }

    /** JWC-ACTION-009: explicit stack index, clearBreadcrumbs, replaceCurrent/PreviousAction. */
    applyStackTransition(action, options) {
      const opt = options || {};
      const act = action || {};
      if (opt.replacePreviousAction && this.stack.length > 1) {
        this.stack[this.stack.length - 2] = act;
        return { skipPush: true, stack: this.stack };
      }
      if (opt.stackIndex != null && Number.isInteger(opt.stackIndex)) {
        const index = Math.max(0, Math.min(opt.stackIndex, this.stack.length));
        this.stack = this.stack.slice(0, index);
      } else if (opt.clearBreadcrumbs || act._noBreadcrumbs || opt.noBreadcrumbs) {
        this.stack = [];
      } else if (opt.replaceCurrentAction && this.stack.length) {
        this.stack.pop();
      }
      return { skipPush: false, stack: this.stack };
    }

    /** Adopts an action only if it is still the most recent request. */
    open(action, options, requestId, context) {
      if (requestId !== this.lastRequestId) return undefined;
      const opt = options || {};
      const transition = this.applyStackTransition(action, opt);
      const index = transition.skipPush ? this.stack.length - 2 : this.stack.length;
      if (!transition.skipPush) this.stack.push(action);
      this.bus.emit("ACTION_MANAGER:UPDATE", { action: action, stack: this.stack.slice() });
      this.bus.emit("action:opened", { action: action, index: index });
      if (this.dispatcher) this.dispatcher(action, index, context || {});
      this.bus.emit("ACTION_MANAGER:UI-UPDATED", { action: action, stack: this.stack.slice() });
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
      const presentation = prepareTarget(next, options);
      const withDialog = presentation.target === "new"
        ? Object.assign({}, next, {
            display: Object.assign({}, next.display, presentation.display),
            dialog_size: presentation.dialogSize,
            noBreadcrumbs: true
          })
        : next;
      if (presentation.newWindow && this.env && typeof this.env.newWindow === "function") {
        const storage = this.env.storage || null;
        const saved = {};
        if (storage) for (const key of SESSION_STATE_KEYS) saved[key] = storage.getItem(key);
        try {
          this.env.newWindow(presentation.url || "", Object.assign({}, withDialog, {
            current_action: storage ? storage.getItem("current_action") : null,
            current_state: storage ? storage.getItem("current_state") : null
          }));
        } finally {
          if (storage) for (const key of SESSION_STATE_KEYS)
            if (saved[key] != null) storage.setItem(key, saved[key]);
        }
        return withDialog;
      }
      return this.open(withDialog, options, requestId, {
        kind: "act_window", presentation: presentation
      });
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
      if (action.target === "new") next.mode = "new";
      return this.open(next, options, requestId, {
        kind: "client", tag: tag, component: component, params: next.params
      });
    }

    /** §13.2 action_run_result: falsy result becomes act_window_close. */
    async executeServerAction(action, options, requestId) {
      const raw = await this.runServerAction(action, options);
      if (requestId !== this.lastRequestId) return undefined;
      if (raw === null) return null;
      const result = this.preprocessAction(raw || { type: "ir.actions.act_window_close" }, options);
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
      const opt = options || {};
      const uid = opt.uid != null ? opt.uid : this.client.uid;
      const storage = opt.storage || (this.env && this.env.storage) || null;
      const skipKey = "web.server_actions_without_confirmation_" + uid;
      const skip = storage && typeof storage.getItem === "function"
        ? storage.getItem(skipKey) : null;
      if (opt.loadState && !skip && typeof opt.confirm === "function") {
        const decision = await opt.confirm(action, opt);
        if (decision === false || decision == null) return null;
        if (decision === "skip" && storage && typeof storage.setItem === "function")
          storage.setItem(skipKey, "1");
      }
      const requestId = this.lastRequestId;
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
      if (requestId !== this.lastRequestId) return undefined;
      this.bus.emit("action:executed", { action: action, result: result });
      return result;
    }

    close() {
      if (!this.stack.length) return null;
      const removed = this.stack.pop();
      this.bus.emit("action:closed", removed);
      if (this.dispatcher) this.dispatcher(null, this.stack.length - 1, { kind: "close" });
      this.bus.emit("ACTION_MANAGER:UI-UPDATED", { stack: this.stack.slice() });
      return removed;
    }
  }

  const STATE_CLASSES = Object.freeze({
    EXTERNAL: "external", GLOBAL: "global", LOCAL: "local",
    PREFERENCES: "preferences", DERIVED: "derived"
  });
  const STATE_CALLBACKS = Object.freeze([
    "__beforeLeave__", "__getGlobalState__", "__getLocalState__",
    "__getContext__", "__getOrderBy__"
  ]);
  const SESSION_STATE_KEYS = Object.freeze(["current_action", "current_lang", "current_state"]);
  const USER_CONTEXT_STRIP_KEYS = Object.freeze([
    "uid", "lang", "tz", "allowed_company_ids", "user_companies", "active_test"
  ]);
  const PREFERENCE_DEFAULTS = Object.freeze({
    "view_state.list_optional_fields": "[]",
    "view_state.calendar_scale": "week",
    "view_state.calendar_side_panel": "false",
    "view_state.is_weekend_visible": "true",
    "view_state.search_panel_sidebar": "true",
    "view_state.multi_create_time_range": "[]"
  });

  /**
   * §10.4.5 view_state_mechanism_contract: state ownership, five callback
   * recorders, export/import lifecycle, dirty guards, view profiles, scoped
   * preferences and invalidation. Framework-neutral and DOM-free.
   */
  class ViewStateManager {
    constructor(options) {
      const opt = options || {};
      this.bus = opt.bus || null;
      this.session = opt.session || {};
      this.storage = opt.storage || null;
      this.prefsStorage = opt.prefsStorage || null;
      this.location = opt.location || null;
      this.history = opt.history || null;
      this.userContext = opt.userContext || {};
      this.exportedState = null;
      this.globalState = null;
      this.autoSaveDisabled = false;
      this.dialogRecorders = Object.create(null);
      this._recorders = Object.create(null);
      for (const name of STATE_CALLBACKS) this._recorders[name] = [];
      if (this.bus && typeof this.bus.on === "function") {
        this.bus.on("CLEAR-UNCOMMITTED-CHANGES", (payload) => {
          const callbacks = this.collectUncommittedChanges(payload);
          if (payload && typeof payload === "object" && typeof payload.onCallbacks === "function")
            payload.onCallbacks(callbacks);
          if (typeof this.bus.emit === "function")
            this.bus.emit("CLEAR-UNCOMMITTED-CHANGES:COLLECTED", { callbacks: callbacks });
        });
      }
    }

    /** Registers a state callback in mount order; returns its unregister function. */
    register(name, fn, options) {
      if (!STATE_CALLBACKS.includes(name) || typeof fn !== "function")
        throw new Error("invalid view state callback: " + name);
      const target = options && options.dialog ? this.dialogRecorders : this._recorders;
      if (!target[name]) target[name] = [];
      target[name].push(fn);
      return () => {
        const list = target[name] || [];
        const index = list.indexOf(fn);
        if (index >= 0) list.splice(index, 1);
      };
    }

    unregister(name, fn) {
      const list = this._recorders[name];
      if (!list) return this;
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
      return this;
    }

    callbacks(name, options) {
      const list = options && options.dialog
        ? (this.dialogRecorders[name] || []) : (this._recorders[name] || []);
      return list.slice();
    }

    /** Merges callback results in registration order via Object.assign. */
    merge(name, options) {
      const out = {};
      for (const fn of this.callbacks(name, options)) {
        const value = fn();
        if (value && typeof value === "object") Object.assign(out, value);
      }
      return out;
    }

    getLocalState(options) { return this.merge("__getLocalState__", options); }
    getGlobalState(options) { return this.merge("__getGlobalState__", options); }

    /** Derived context/orderBy strip user context and search(panel)_default_ keys. */
    deriveContext(base, options) {
      const out = Object.assign({}, base || {});
      for (const key of USER_CONTEXT_STRIP_KEYS) delete out[key];
      const user = typeof this.userContext === "function" ? this.userContext() : this.userContext;
      for (const key of Object.keys(user || {})) delete out[key];
      for (const key of Object.keys(out))
        if (/^search(?:_panel)?_default_/.test(key)) delete out[key];
      const derived = this.merge("__getContext__", options);
      Object.assign(out, derived);
      for (const key of Object.keys(out))
        if (/^search(?:_panel)?_default_/.test(key)) delete out[key];
      return out;
    }

    getOrderBy(options) {
      const out = {};
      for (const fn of this.callbacks("__getOrderBy__", options)) {
        const value = fn();
        if (typeof value === "string" && value) out.orderBy = value;
        else if (value && typeof value === "object") Object.assign(out, value);
      }
      return out;
    }

    /** CLEAR-UNCOMMITTED-CHANGES collects leave callbacks from registered components. */
    collectUncommittedChanges(options) {
      return this.callbacks("__beforeLeave__", options);
    }

    /** Dirty guard for non-dialog transitions; returns false to abort on save error. */
    async beforeLeave(action, options) {
      const opt = options || {};
      if (opt.forceLeave) return true;
      const callbacks = this.collectUncommittedChanges(opt);
      for (const fn of callbacks) {
        let allowed;
        try { allowed = await fn(action, opt); }
        catch (e) { return false; }
        if (allowed === false) return false;
      }
      const root = opt.root || (this.session && this.session.root) || null;
      const dirty = Boolean(root && (root.isDirty || (root.record && root.record.isDirty)));
      if (!dirty) return true;
      if (typeof root.save !== "function") return false;
      try {
        const result = root.save({ reload: false });
        if (result && typeof result.then === "function") {
          await result;
          return true;
        }
        return result !== false;
      } catch (e) {
        return false;
      }
    }

    /** Document-hidden auto-save with failure latch and x2many/dialog exclusions. */
    async beforeVisibilityChange(hidden, options) {
      const opt = options || {};
      if (!hidden || this.autoSaveDisabled || opt.hasEditedX2Many || opt.hasDialog)
        return false;
      const root = opt.root || (this.session && this.session.root) || null;
      const dirty = Boolean(root && (root.isDirty || (root.record && root.record.isDirty)));
      if (!dirty) return false;
      try {
        if (typeof root.commit === "function") await root.commit();
        await root.save({ reload: false });
        return true;
      } catch (e) {
        this.autoSaveDisabled = true;
        return false;
      }
    }

    /** Unload guard: urgentSave failure returns the browser cancel prompt text. */
    beforeUnload(options) {
      const opt = options || {};
      const root = opt.root || (this.session && this.session.root) || null;
      const dirty = Boolean(root && (root.isDirty || (root.record && root.record.isDirty)));
      if (!dirty) return null;
      if (typeof root.urgentSave !== "function") return "Unsaved changes";
      try {
        const result = root.urgentSave();
        if (result && typeof result.then === "function")
          return result.then(() => null).catch(() => "Unsaved changes");
        return result === false ? "Unsaved changes" : null;
      } catch (e) {
        return "Unsaved changes";
      }
    }

    /** Imports local state from props.state and global state from props.globalState. */
    importState(state, globalState) {
      this.exportedState = state && typeof state === "object" ? state : null;
      this.globalState = globalState && typeof globalState === "object" ? globalState : null;
      return this;
    }

    /** Exports local and global state before a non-dialog transition. */
    exportState(action, options) {
      const opt = options || {};
      if (opt.dialog) return { local: null, global: null };
      const local = this.getLocalState(opt);
      const global = this.getGlobalState(opt);
      this.exportedState = local;
      this.globalState = global;
      if (action && typeof action === "object") action.globalState = global;
      return { local: local, global: global };
    }

    /** Router push guard: skip when action, active_id or resId already diverged. */
    shouldSkipPush(router) {
      if (!router || typeof router !== "object") return false;
      const action = router.action != null ? String(router.action) : null;
      const current = this.session && this.session.action != null
        ? String(this.session.action) : null;
      return (action != null && current != null && action !== current)
        || router.active_id != null || router.resId != null;
    }

    /** Writes current_state to sessionStorage and optionally the router URL. */
    pushState(encodedHash, options) {
      if (!this.storage || typeof this.storage.setItem !== "function") return false;
      if (this.shouldSkipPush(this.session && this.session.router)) return false;
      const state = JSON.stringify({ local: this.getLocalState(), global: this.getGlobalState() });
      this.storage.setItem("current_state", state);
      const updateUrl = !options || options.updateUrl !== false;
      if (updateUrl && this.history && typeof this.history.replaceState === "function"
          && this.location && encodedHash !== undefined) {
        this.history.replaceState(null, "", "#" + String(encodedHash).replace(/^#/, ""));
      }
      return true;
    }

    /** Writes current_action and current_lang on mount. */
    onMounted() {
      if (!this.storage || typeof this.storage.setItem !== "function") return this;
      if (this.session && this.session.action != null)
        this.storage.setItem("current_action", String(this.session.action));
      if (this.session && this.session.lang != null)
        this.storage.setItem("current_lang", String(this.session.lang));
      return this;
    }

    /** Clears persisted session state when sessionStorage current_lang differs from user.lang. */
    loadState(sessionInfo) {
      if (!this.storage || typeof this.storage.getItem !== "function") return null;
      const user = sessionInfo || {};
      const lang = user.lang || (user.user_context && user.user_context.lang) || "";
      const storedLang = this.storage.getItem("current_lang");
      if (storedLang && lang && storedLang !== lang) {
        for (const key of SESSION_STATE_KEYS) this.storage.removeItem(key);
        return null;
      }
      const raw = this.storage.getItem("current_state");
      if (!raw) return null;
      try {
        const parsed = JSON.parse(raw);
        if (parsed && typeof parsed === "object") {
          this.importState(parsed.local, parsed.global);
          return parsed;
        }
      } catch (e) { return null; }
      return null;
    }

    /** Copies sessionStorage keys into a new window context and restores originals. */
    withNewWindowStorage(copy, restore, keys) {
      const list = keys && keys.length ? keys : SESSION_STATE_KEYS;
      const saved = {};
      for (const key of list) {
        saved[key] = copy && typeof copy.getItem === "function" ? copy.getItem(key) : null;
        if (restore && typeof restore.setItem === "function"
            && this.storage && typeof this.storage.getItem === "function") {
          const value = this.storage.getItem(key);
          if (value != null) restore.setItem(key, value);
        }
      }
      return () => {
        for (const key of list) {
          if (copy && typeof copy.setItem === "function" && saved[key] != null)
            copy.setItem(key, saved[key]);
        }
      };
    }

    /** Scoped user preferences with fail-closed fallback on denied storage. */
    getPreference(key) {
      const full = key.startsWith("view_state.") ? key : "view_state." + key;
      if (!this.prefsStorage || typeof this.prefsStorage.getItem !== "function")
        return PREFERENCE_DEFAULTS[full] || "";
      try {
        const value = this.prefsStorage.getItem(full);
        return value == null ? (PREFERENCE_DEFAULTS[full] || "") : value;
      } catch (e) { return PREFERENCE_DEFAULTS[full] || ""; }
    }

    setPreference(key, value) {
      const full = key.startsWith("view_state.") ? key : "view_state." + key;
      if (!this.prefsStorage || typeof this.prefsStorage.setItem !== "function") return false;
      try {
        this.prefsStorage.setItem(full, typeof value === "string" ? value : JSON.stringify(value));
        return true;
      } catch (e) { return false; }
    }

    /** Restores scroll positions from the exported scroll symbol. */
    restoreScroll(root, content, small, scroll) {
      if (!scroll || typeof scroll !== "object") return false;
      const target = small ? root : content;
      if (!target) return false;
      if (typeof scroll.left === "number") target.scrollLeft = scroll.left;
      if (typeof scroll.top === "number") target.scrollTop = scroll.top;
      return true;
    }

    /** Exports a view-type-specific local state profile. */
    exportViewProfile(viewType, state, options) {
      const opt = options || {};
      const s = state || {};
      switch (viewType) {
        case "form":
          return opt.resId == null ? {} : {
            modelState: s.modelState, resId: opt.resId,
            activeNotebookPages: s.activeNotebookPages
          };
        case "list":
          return { modelState: s.modelState, rendererScrollPositions: s.rendererScrollPositions };
        case "kanban":
          return { activeBars: s.activeBars, modelState: s.modelState,
            columnScrollTops: s.columnScrollTops, scrollLeft: s.scrollLeft };
        case "calendar":
          return { exportedState: s.exportedState };
        case "pivot":
        case "graph":
          return { scroll: s.scroll || s.rendererScrollPositions };
        default:
          return {};
      }
    }

    /** Search model state profile with offline replay descriptor. */
    exportSearchModelState(search, options) {
      const s = search || {};
      const opt = options || {};
      const query = typeof s.exportQuery === "function" ? s.exportQuery()
        : (typeof s.serialize === "function" ? s.serialize() : {});
      const items = typeof s.exportItems === "function" ? s.exportItems()
        : (Array.isArray(s.items) ? s.items.length : 0);
      return { query: query, searchItems: items,
        context: opt.context, orderBy: opt.orderBy };
    }

    importSearchModelState(search, state) {
      if (!search || !state || typeof state !== "object") return false;
      if (state.query && typeof search.restore === "function") {
        search.restore(state.query);
        return true;
      }
      return false;
    }

    getCurrentSearch(search) {
      if (!search) return null;
      return {
        query: typeof search.exportQuery === "function" ? search.exportQuery()
          : (typeof search.serialize === "function" ? search.serialize() : {}),
        domain: search.domain || [],
        context: search.context || {},
        orderBy: search.order || ""
      };
    }

    /** Search panel profile serialized as JSON for persistence. */
    exportSearchPanelState(panel) {
      const p = panel || {};
      return JSON.stringify({
        expanded: p.expanded !== false,
        scrollTop: Number(p.scrollTop) || 0,
        sidebarExpanded: p.sidebarExpanded !== false,
        width: Number(p.width) || 0
      });
    }

    importSearchPanelState(panel, raw) {
      if (!panel || typeof raw !== "string") return false;
      try {
        const parsed = JSON.parse(raw);
        if (!parsed || typeof parsed !== "object") return false;
        panel.expanded = parsed.expanded !== false;
        panel.scrollTop = Number(parsed.scrollTop) || 0;
        panel.sidebarExpanded = parsed.sidebarExpanded !== false;
        panel.width = Number(parsed.width) || 0;
        return true;
      } catch (e) { return false; }
    }

    /** Invalidates cached view state and broadcasts CLEAR-CACHES to the RPC cache bus. */
    invalidate() {
      this.exportedState = null;
      this.globalState = null;
      this.autoSaveDisabled = false;
      if (this.bus && typeof this.bus.emit === "function") this.bus.emit("CLEAR-CACHES", {});
      const shared = typeof globalThis !== "undefined" ? globalThis.jodooSDK : null;
      const rpcBus = shared && shared.rpcBus;
      if (rpcBus && rpcBus !== this.bus && typeof rpcBus.emit === "function")
        rpcBus.emit("CLEAR-CACHES", {});
      return this;
    }
  }

  sdk.ActionManager = ActionManager;
  sdk.ViewStateManager = ViewStateManager;
  sdk.STATE_CLASSES = STATE_CLASSES;
  sdk.STATE_CALLBACKS = STATE_CALLBACKS;
  sdk.SESSION_STATE_KEYS = SESSION_STATE_KEYS;
  sdk.BUILTIN_ACTION_TYPES = BUILTIN_ACTION_TYPES;
  sdk.forwardActionContext = forwardActionContext;
  sdk.parseClientDict = parseClientDict;
  sdk.makeContext = makeContext;
  sdk.Markup = Markup;
  sdk.MissingActionError = MissingActionError;
  sdk.prepareTarget = prepareTarget;
  sdk.selectInitialView = selectInitialView;
  sdk.selectEmbeddedAction = selectEmbeddedAction;
  sdk.getViewInfoFlags = getViewInfoFlags;
  sdk.mobileViewMode = mobileViewMode;
  if (window.odoo && typeof window.odoo === "object")
    Object.assign(window.odoo, { ActionManager, BUILTIN_ACTION_TYPES, forwardActionContext, makeContext });

export { ActionManager, ViewStateManager, MissingActionError, prepareTarget, selectInitialView,
  selectEmbeddedAction, getViewInfoFlags, mobileViewMode, STATE_CLASSES, STATE_CALLBACKS,
  SESSION_STATE_KEYS, BUILTIN_ACTION_TYPES, forwardActionContext, parseClientDict, makeContext, Markup };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
