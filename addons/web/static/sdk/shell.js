import { EventBus } from "./bus.js";
import { registry } from "./registry.js";

const sdk = { EventBus, registry };
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);
  const SURFACES = ["navbar", "sidebar", "controlPanel", "searchPanel", "workspace",
    "commandPalette", "drawer", "statusBar"];

  function checkName(name, label) {
    if (typeof name !== "string" || !name || BLOCKED.has(name) || name.startsWith("__"))
      throw new Error("invalid " + label + ": " + name);
  }

  function escapeHtml(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  function isThenable(value) {
    return Boolean(value) && typeof value.then === "function";
  }

  /** Dependency-ordered async service container with lazy singleton fallback. */
  class ServiceContainer {
    constructor(options) {
      const opts = options || {};
      this.definitions = new Map();
      this.instances = new Map();
      this.env = null;
      this.resource = new ServicesResource();
      this._starting = false;
      this._startedDefs = new Map();
      this._registry = opts.registry || null;
      if (this._registry && typeof this._registry.addEventListener === "function") {
        this._registry.addEventListener("UPDATE", (ev) => {
        if (!ev || typeof ev.key !== "string") return;
        if (ev.operation === "delete") {
          this.definitions.delete(ev.key);
          this.instances.delete(ev.key);
          return;
        }
        if (ev.operation === "add" && ev.value) this.register(ev.key, ev.value);
      });
        this._ingestRegistry();
      }
    }

    _ingestRegistry() {
      if (!this._registry || typeof this._registry.getEntries !== "function") return;
      for (const entry of this._registry.getEntries()) {
        const name = entry[0], value = entry[1];
        const current = this.definitions.get(name);
        if (!current || current.factory !== value) this.register(name, value);
      }
    }

    register(name, factory, options) {
      checkName(name, "service name");
      const valid = typeof factory === "function"
        || (factory && typeof factory === "object" && typeof factory.start === "function");
      if (!valid) throw new Error("service factory must be a function");
      const opts = options || {};
      const rawDeps = Array.isArray(opts.dependencies) ? opts.dependencies
        : (factory && Array.isArray(factory.dependencies) ? factory.dependencies : []);
      const dependencies = [];
      for (const dep of rawDeps) {
        checkName(dep, "service dependency");
        dependencies.push(dep);
      }
      this.definitions.set(name, {
        factory: factory, singleton: opts.singleton !== false, dependencies: dependencies
      });
      this.instances.delete(name);
      return this;
    }

    has(name) { return this.definitions.has(name); }
    names() { return Array.from(this.definitions.keys()); }

    add(PluginClass) { return this.resource.add(PluginClass); }
    hasPlugin(id) { return this.resource.has(id); }
    pluginClass(id) { return this.resource.get(id); }
    pluginClasses() { return this.resource.plugins(); }

    get(name) {
      checkName(name, "service name");
      const def = this.definitions.get(name);
      if (!def) throw new Error("unknown service: " + name);
      if (def.singleton && this.instances.has(name)) return this.instances.get(name);
      if (this.env && this.env.services
          && Object.prototype.hasOwnProperty.call(this.env.services, name))
        return this.env.services[name];
      if (typeof def.factory !== "function") throw new Error("service is not started: " + name);
      const instance = def.factory(this);
      if (def.singleton) this.instances.set(name, instance);
      return instance;
    }

    unregister(name) {
      this.definitions.delete(name);
      this._startedDefs.delete(name);
      if (this.env && this.env.services) delete this.env.services[name];
      return this.instances.delete(name);
    }

    clear() {
      this.definitions.clear();
      this.instances.clear();
      this._startedDefs.clear();
    }

    _dependenciesOf(name) {
      const def = this.definitions.get(name);
      return def && def.dependencies ? def.dependencies : [];
    }

    _commitService(name, def, env, value) {
      this.instances.set(name, value);
      env.services[name] = value;
      this._startedDefs.set(name, def);
    }

    _invokeService(name, env) {
      const def = this.definitions.get(name);
      const deps = {};
      for (const dep of def.dependencies) deps[dep] = env.services[dep];
      const factory = def.factory;
      const result = typeof factory === "function" ? factory(env, deps) : factory.start(env, deps);
      if (isThenable(result))
        return result.then((value) => {
          this._commitService(name, def, env, value);
          return value;
        });
      this._commitService(name, def, env, result);
      return result;
    }

    start(env) {
      const target = env || {};
      if (!target.services || typeof target.services !== "object")
        target.services = Object.create(null);
      this.env = target;
      this._starting = true;
      const run = () => {
        let guard = 0;
        while (true) {
          if (++guard > 10000) throw new Error("service startup did not converge");
          const pending = [];
          for (const [name, def] of this.definitions.entries()) {
            const committed = this._startedDefs.get(name) === def
              && Object.prototype.hasOwnProperty.call(target.services, name);
            if (!committed) pending.push(name);
          }
          if (!pending.length) break;
          const ready = pending.filter((name) => this._dependenciesOf(name)
            .every((dep) => Object.prototype.hasOwnProperty.call(target.services, dep)));
          if (!ready.length) {
            const details = pending.map((name) => {
              const missing = this._dependenciesOf(name).filter((dep) =>
                !Object.prototype.hasOwnProperty.call(target.services, dep));
              return name + " (missing: "
                + (missing.length ? missing.join(", ") : "cyclic dependency") + ")";
            });
            throw new Error("cannot start services: " + details.join("; "));
          }
          const asyncValues = [];
          for (const name of ready) {
            const value = this._invokeService(name, target);
            if (isThenable(value)) asyncValues.push(value);
          }
          if (asyncValues.length) {
            return Promise.all(asyncValues).then(() => {
              if (!this._starting) return target.services;
              return run();
            });
          }
        }
        return target.services;
      };
      let result;
      try {
        result = run();
      } catch (error) {
        this._starting = false;
        return Promise.reject(error);
      }
      if (isThenable(result)) {
        return result.then(
          (value) => { this._starting = false; return value; },
          (error) => { this._starting = false; throw error; });
      }
      this._starting = false;
      return Promise.resolve(result);
    }
  }

  /** Progressive shell surfaces where addons contribute ordered fragments. */
  class ShellRegistry {
    constructor() { this.sections = new Map(); }

    static get surfaces() { return SURFACES.slice(); }
    surfaces() { return SURFACES.slice(); }

    register(surface, key, handler) {
      if (!SURFACES.includes(surface)) throw new Error("unknown surface: " + surface);
      checkName(key, "surface key");
      if (typeof handler !== "function") throw new Error("surface handler must be a function");
      if (!this.sections.has(surface)) this.sections.set(surface, new Map());
      this.sections.get(surface).set(key, handler);
      return this;
    }

    render(surface, context) {
      const section = this.sections.get(surface);
      if (!section) return [];
      const out = [];
      for (const handler of section.values()) out.push(handler(context || {}));
      return out;
    }

    clear(surface) {
      if (surface === undefined) {
        const count = this.size();
        this.sections.clear();
        return count;
      }
      const section = this.sections.get(surface);
      if (!section) return 0;
      const count = section.size;
      section.clear();
      return count;
    }

    size() {
      let total = 0;
      for (const section of this.sections.values()) total += section.size;
      return total;
    }
  }

  const Skeleton = {
    html(rows) {
      const count = Math.max(1, Number(rows) || 3);
      return '<div class="skeleton" aria-busy="true" aria-label="Loading">'
        + '<div class="skeleton-line"></div>'.repeat(count)
        + "</div>";
    }
  };

  const EmptyState = {
    html(title, message) {
      return '<div class="empty-state" role="status">'
        + '<strong>' + escapeHtml(title || "Nothing to display") + "</strong>"
        + (message ? "<p>" + escapeHtml(message) + "</p>" : "")
        + "</div>";
    }
  };

  /** JWC-DATA-003: error dialog classes keyed by Odoo exception names. */
  class WarningDialog {
    constructor(error, descriptor) {
      this.name = "WarningDialog";
      this.error = error || null;
      this.descriptor = descriptor || {};
      this.title = this.descriptor.title || "Warning";
      this.message = (error && error.message) || this.descriptor.message || "";
    }
  }
  class RedirectWarningDialog extends WarningDialog {
    constructor(error, descriptor) {
      super(error, descriptor);
      this.name = "RedirectWarningDialog";
      this.title = (descriptor && descriptor.title) || "Redirect Warning";
      this.action = descriptor && descriptor.action ? descriptor.action : null;
    }
  }
  class UnlinkBlockedErrorDialog extends WarningDialog {
    constructor(error, descriptor) {
      super(error, descriptor);
      this.name = "UnlinkBlockedErrorDialog";
      this.title = (descriptor && descriptor.title) || "Unlink Blocked";
    }
  }
  function errorTitle(name) {
    const text = String(name || "").split(".").pop().replace(/Exception$/, "");
    return text.replace(/([a-z0-9])([A-Z])/g, "$1 $2").trim() || "Error";
  }

  const SESSION_EXPIRED = {
    title: "Session Expired",
    message: "Your session has expired. Please reload the page.",
    type: "warning",
    sticky: true,
    buttons: [{ text: "Reload", action: "reload" }]
  };
  const REQUEST_TIMEOUT = {
    title: "Request Timeout",
    message: "The server did not respond in time. Please try again.",
    type: "warning",
    sticky: true
  };
  class SessionExpiredDialog extends WarningDialog {
    constructor(error, descriptor) {
      super(error, descriptor);
      this.name = "SessionExpiredDialog";
      this.title = (descriptor && descriptor.title) || "Session Expired";
      this.buttons = (descriptor && descriptor.buttons) || SESSION_EXPIRED.buttons;
    }
  }
  class Error504Dialog extends WarningDialog {
    constructor(error, descriptor) {
      super(error, descriptor);
      this.name = "Error504Dialog";
      this.title = (descriptor && descriptor.title) || "Request Timeout";
    }
  }
  class RPCErrorDialog extends WarningDialog {
    constructor(error, descriptor) {
      super(error, descriptor);
      this.name = "RPCErrorDialog";
    }
  }
  const odooExceptionTitleMap = {
    "odoo.exceptions.AccessDenied": "Access Denied",
    "odoo.exceptions.AccessError": "Access Error",
    "odoo.exceptions.MissingError": "Missing Record",
    "odoo.exceptions.UserError": "User Error",
    "odoo.exceptions.ValidationError": "Validation Error",
    "odoo.addons.web.controllers.action.MissingActionError": "Missing Action",
    "odoo.addons.base.models.ir_actions.ServerActionWithWarningsError": "Warnings",
    "odoo.exceptions.RedirectWarning": "Redirect Warning"
  };
  const ErrorDialogs = {
    ErrorDialog: WarningDialog,
    RPCErrorDialog: RPCErrorDialog,
    WarningDialog: WarningDialog,
    RedirectWarningDialog: RedirectWarningDialog,
    UnlinkBlockedErrorDialog: UnlinkBlockedErrorDialog,
    SessionExpiredDialog: SessionExpiredDialog,
    Error504Dialog: Error504Dialog
  };

  /**
   * OWS WCR-EXT-001/002 + JWC-DATA-003 error dispatcher: runs error_handlers in
   * ascending sequence order and maps Odoo exceptions to notifications/dialogs.
   */
  class ErrorDispatcher {
    constructor(options) {
      this.options = options || {};
      this.registerBuiltins();
    }

    registerBuiltins() {
      const cats = sdk.registry;
      if (!cats) return this;
      const handlers = cats.category("error_handlers");
      const add = (key, fn, sequence) => {
        if (!handlers.contains(key)) handlers.add(key, fn, { sequence: sequence });
      };
      const user = this.options.user;
      const debugMode = this.options.debugMode || { isActive: () => false };
      const testMode = Boolean(this.options.testMode);
      if (user && user.isInternalUser !== undefined)
        add("swallowAllVisitorErrors", () =>
          !user.isInternalUser && !debugMode.isActive() && !testMode, 0);
      add("rpcErrorHandler", (error, context) => {
        const dispatcher = context && context.dispatcher;
        return dispatcher ? dispatcher._handleRpc(error, context) : false;
      }, 97);
      add("requestEntityTooLargeHandler", (error, context) => {
        const tooLarge = error && (error.status === 413 || error.code === 413
          || /request entity too large/i.test(String(error.message || "")));
        if (!tooLarge) return false;
        if (context && typeof context.notify === "function")
          context.notify({ title: "File Too Large", message: "The uploaded file is too large.",
            type: "danger", sticky: true });
        return true;
      }, 99);
      add("defaultHandler", (error, context) => {
        if (context && typeof context.notify === "function") {
          context.notify({
            title: error && error.exceptionName ? errorTitle(error.exceptionName) : "Error",
            message: error && error.message ? String(error.message) : String(error),
            type: "danger",
            sticky: false
          });
        }
        return true;
      }, 100);

      const notifications = cats.category("error_notifications");
      if (!notifications.contains("odoo.http.session.SessionExpiredException"))
        notifications.add("odoo.http.session.SessionExpiredException", SESSION_EXPIRED);
      if (!notifications.contains("werkzeug.exceptions.Forbidden"))
        notifications.add("werkzeug.exceptions.Forbidden", SESSION_EXPIRED);

      const dialogs = cats.category("error_dialogs");
      const specs = {
        "odoo.exceptions.AccessDenied": { title: "Access Denied", dialog: ErrorDialogs.WarningDialog },
        "odoo.exceptions.AccessError": { title: "Access Error", dialog: ErrorDialogs.WarningDialog },
        "odoo.exceptions.MissingError": { title: "Missing Record", dialog: ErrorDialogs.WarningDialog },
        "odoo.exceptions.UserError": { title: "User Error", dialog: ErrorDialogs.WarningDialog },
        "odoo.exceptions.ValidationError": { title: "Validation Error", dialog: ErrorDialogs.WarningDialog },
        "odoo.addons.web.controllers.action.MissingActionError": { title: "Missing Action", dialog: ErrorDialogs.WarningDialog },
        "odoo.addons.base.models.ir_actions.ServerActionWithWarningsError": { title: "Warnings", dialog: ErrorDialogs.WarningDialog },
        "odoo.exceptions.RedirectWarning": { title: "Redirect Warning", dialog: ErrorDialogs.RedirectWarningDialog },
        "odoo.addons.base.models.ir_model.UnlinkBlockedError": { title: "Unlink Blocked", dialog: ErrorDialogs.UnlinkBlockedErrorDialog },
        "odoo.http.session.SessionExpiredException": { title: "Session Expired", dialog: ErrorDialogs.SessionExpiredDialog, message: SESSION_EXPIRED.message, buttons: SESSION_EXPIRED.buttons },
        "werkzeug.exceptions.Forbidden": { title: "Session Expired", dialog: ErrorDialogs.SessionExpiredDialog, message: SESSION_EXPIRED.message, buttons: SESSION_EXPIRED.buttons },
        "504": { title: "Request Timeout", dialog: ErrorDialogs.Error504Dialog, message: REQUEST_TIMEOUT.message }
      };
      for (const key of Object.keys(specs)) {
        if (dialogs.contains(key)) continue;
        const spec = specs[key];
        dialogs.add(key, { name: key, title: spec.title, dialog: spec.dialog });
      }
      return this;
    }

    _descriptorFor(error) {
      const notifications = sdk.registry ? sdk.registry.category("error_notifications") : null;
      const candidates = [
        error && error.exceptionName, error && error.subType,
        error && error.name, error && error.code != null ? String(error.code) : null
      ];
      if (notifications)
        for (const key of candidates) {
          if (!key || !notifications.contains(key)) continue;
          const raw = notifications.get(key);
          const value = typeof raw === "function" ? raw(error) : raw;
          if (value && typeof value === "object") return Object.assign({}, value);
        }
      if (error && (error.code === 504 || error.status === 504)) return Object.assign({}, REQUEST_TIMEOUT);
      const exceptionName = error && error.exceptionName ? String(error.exceptionName) : "";
      const short = exceptionName.split(".").pop();
      if (short === "SessionExpiredException" || exceptionName === "werkzeug.exceptions.Forbidden")
        return Object.assign({}, SESSION_EXPIRED);
      return null;
    }

    dialogFor(error) {
      const dialogs = sdk.registry ? sdk.registry.category("error_dialogs") : null;
      if (!dialogs || !error) return null;
      const candidates = [
        error.exceptionName, error.subType, error.name,
        error.code != null ? String(error.code) : null,
        error.data && error.data.context ? error.data.context.exception_class : null
      ];
      for (const candidate of candidates) {
        if (!candidate) continue;
        if (dialogs.contains(String(candidate))) return dialogs.get(String(candidate));
      }
      return null;
    }

    _handleRpc(error, context) {
      if (!error || (error.name !== "RPC_ERROR" && !error.exceptionName && error.status === undefined))
        return false;
      const original = error.originalError || error;
      const notifications = sdk.registry ? sdk.registry.category("error_notifications") : null;
      const exceptionName = original.exceptionName || error.exceptionName;
      if (notifications && exceptionName && notifications.contains(exceptionName)) {
        const raw = notifications.get(exceptionName);
        const descriptor = typeof raw === "function" ? raw(error) : raw;
        if (descriptor) {
          context.notify(Object.assign({}, descriptor));
          return true;
        }
      }
      const dialog = this.dialogFor(error);
      if (dialog) {
        context.openDialog(dialog, error);
        return true;
      }
      const descriptor = this._descriptorFor(error);
      if (descriptor) {
        context.notify(descriptor);
        return true;
      }
      context.openDialog({ name: "RPCErrorDialog", title: errorTitle(exceptionName),
        dialog: ErrorDialogs.RPCErrorDialog }, error);
      return true;
    }

    handle(error, context) {
      const source = context && typeof context === "object" ? context : {};
      const handlers = sdk.registry ? sdk.registry.category("error_handlers") : null;
      const ctx = Object.assign({}, source, {
        dispatcher: this,
        notify: (descriptor) => {
          const target = typeof source.notify === "function" ? source.notify : this.options.notify;
          if (typeof target === "function") target(descriptor, error);
        },
        openDialog: (entry, err) => {
          const target = typeof source.openDialog === "function" ? source.openDialog : this.options.openDialog;
          if (typeof target === "function") target(entry, err || error);
        },
        reload: () => {
          const target = typeof source.reload === "function" ? source.reload : this.options.reload;
          if (typeof target === "function") target();
        }
      });
      if (!handlers) return false;
      for (const entry of handlers.getEntries()) {
        const fn = entry[1];
        if (typeof fn !== "function") continue;
        let handled = false;
        try { handled = fn(error, ctx) === true; }
        catch (e) { handled = false; }
        if (handled) return true;
      }
      return false;
    }
  }

  /** JWC-DATA-003: uncaught client/promise/third-party error classes and global errorService. */
  class UncaughtClientError extends Error {
    constructor(message, source) {
      super(message || "Uncaught client error");
      this.name = "UncaughtClientError";
      this.source = source || null;
    }
  }
  class UncaughtPromiseError extends Error {
    constructor(message, reason) {
      super(message || "Uncaught promise error");
      this.name = "UncaughtPromiseError";
      this.reason = reason || null;
    }
  }
  class ThirdPartyScriptError extends Error {
    constructor(message, source) {
      super(message || "Third-party script error");
      this.name = "ThirdPartyScriptError";
      this.source = source || null;
    }
  }

  /** OWL 3 Resource<Plugin> compatible service resource: registers plugin classes. */
  class ServicesResource {
    constructor() { this.items = new Map(); }

    add(PluginClass, options) {
      if (typeof PluginClass !== "function")
        throw new Error("services.add requires a Plugin subclass");
      const opts = options || {};
      const id = PluginClass.id || PluginClass.name;
      checkName(id, "plugin id");
      const descriptor = {
        __resourceItem: true, id: id, pluginClass: PluginClass,
        sequence: Number.isFinite(opts.sequence) ? opts.sequence
          : (Number(PluginClass.sequence) || 50),
        scope: opts.scope || null
      };
      this.items.set(id, descriptor);
      return descriptor;
    }

    has(id) { return this.items.has(id); }
    get(id) {
      const entry = this.items.get(id);
      return entry ? entry.pluginClass : null;
    }
    descriptor(id) { return this.items.get(id) || null; }

    plugins() {
      return Array.from(this.items.values()).sort((a, b) => a.sequence - b.sequence);
    }
  }

  /** Base service plugin: static id/sequence, setup() and optional scoped(). */
  class Plugin {
    constructor(env, config) {
      this.env = env || {};
      this.config = config || {};
    }
    setup() {}
    static scoped(plugin, scope) { return plugin; }
    static get id() { return null; }
    static get sequence() { return 50; }
  }

  class ErrorServicePlugin extends Plugin {
    static get id() { return "error"; }
    static get sequence() { return 1; }

    setup() {
      this.dispatcher = this.config.dispatcher || new ErrorDispatcher(this.config);
      this.target = this.config.window || (typeof window !== "undefined" ? window : null);
      this._handle = (error) => {
        const dispatcher = this.config.dispatcher || this.dispatcher;
        if (dispatcher) dispatcher.handle(error, this.config.errorContext || {});
      };
      this._onError = (event) => {
        const message = event && event.message ? String(event.message) : "";
        if (/ResizeObserver loop/i.test(message)) return;
        const error = event && event.error instanceof Error ? event.error
          : new (event && event.filename && !/^(\/web|localhost|127\.0\.0\.1)/.test(String(event.filename))
            ? ThirdPartyScriptError : UncaughtClientError)(message, event && event.filename);
        this._handle(error);
      };
      this._onUnhandled = (event) => {
        const reason = event && event.reason;
        if (reason && (reason.name === "AbortError" || /AbortError/.test(String(reason)))) return;
        const error = reason instanceof Error ? reason
          : new UncaughtPromiseError(String(reason == null ? "" : reason), reason);
        this._handle(error);
      };
      if (this.target && typeof this.target.addEventListener === "function") {
        this.target.addEventListener("error", this._onError);
        this.target.addEventListener("unhandledrejection", this._onUnhandled);
      }
    }

    destroy() {
      if (this.target && typeof this.target.removeEventListener === "function") {
        this.target.removeEventListener("error", this._onError);
        this.target.removeEventListener("unhandledrejection", this._onUnhandled);
      }
    }
  }

  /** Starts service plugins once each, in ascending sequence order. */
  class PluginManager {
    constructor(env, config) {
      this.env = env || {};
      this.config = config || {};
      this.plugins = [];
      this.ready = Promise.resolve(this.plugins);
    }

    getPluginById(id) {
      return this.plugins.find((plugin) =>
        plugin.id === id || (plugin.constructor && plugin.constructor.id === id)) || undefined;
    }

    getPlugin(Ctor) {
      return this.plugins.find((plugin) => plugin instanceof Ctor) || undefined;
    }

    startPlugin(Ctor) {
      if (typeof Ctor !== "function") throw new Error("invalid plugin class");
      const existing = this.getPlugin(Ctor);
      if (existing) return existing;
      const plugin = new Ctor(this.env, this.config);
      plugin.manager = this;
      this.plugins.push(plugin);
      let result;
      try {
        result = typeof plugin.setup === "function" ? plugin.setup() : undefined;
      } catch (error) {
        this.plugins = this.plugins.filter((entry) => entry !== plugin);
        throw error;
      }
      if (isThenable(result))
        return result.then(() => plugin, (error) => {
          this.plugins = this.plugins.filter((entry) => entry !== plugin);
          throw error;
        });
      return plugin;
    }

    /** Instantiates plugins by ascending sequence and settles onWillStart per batch. */
    startPlugins(list) {
      const normalized = (list || []).map((entry) => {
        if (entry && entry.__resourceItem)
          return { Ctor: entry.pluginClass, sequence: entry.sequence };
        return { Ctor: entry, sequence: Number(entry && entry.sequence) || 50 };
      }).sort((a, b) => a.sequence - b.sequence);
      const batches = [];
      for (const item of normalized) {
        if (!batches.length || batches[batches.length - 1].sequence !== item.sequence)
          batches.push({ sequence: item.sequence, items: [] });
        batches[batches.length - 1].items.push(item);
      }
      for (const batch of batches)
        for (const item of batch.items) this.startPlugin(item.Ctor);
      let chain = Promise.resolve();
      for (const batch of batches) {
        chain = chain.then(() => Promise.all(batch.items.map((item) => {
          const plugin = this.getPlugin(item.Ctor);
          return plugin && typeof plugin.onWillStart === "function"
            ? plugin.onWillStart() : undefined;
        })));
      }
      this.ready = chain.then(() => this.plugins);
      return this.ready;
    }
  }

  /** JWC-SERVICE-003 notification service plugin: close handles and dedup. */
  class NotificationPlugin extends Plugin {
    static get id() { return "notification"; }
    static get sequence() { return 60; }

    constructor(env, config) {
      super(env, config);
      this.items = [];
      this._seq = 1;
      this._listeners = new Set();
      this.host = (config && config.host) || (config && config.notificationHost) || null;
    }

    onChange(listener) {
      if (typeof listener !== "function") return () => {};
      this._listeners.add(listener);
      return () => this._listeners.delete(listener);
    }

    _emit(event) {
      for (const listener of Array.from(this._listeners)) {
        try { listener(event, this); } catch (e) { /* listener failure is isolated */ }
      }
      const bus = this.env && this.env.bus;
      if (bus && typeof bus.emit === "function") bus.emit("notification:" + event.kind, event);
    }

    _close(entry, reason) {
      const index = this.items.indexOf(entry);
      if (index < 0) return false;
      this.items.splice(index, 1);
      if (entry.timer) {
        if (this.env && typeof this.env.clearTimeout === "function") this.env.clearTimeout(entry.timer);
        else if (typeof clearTimeout === "function") clearTimeout(entry.timer);
        entry.timer = null;
      }
      entry.closed = true;
      try {
        if (typeof entry.options.onClose === "function") entry.options.onClose(entry);
      } catch (e) { /* close callbacks must not break the stack */ }
      if (this.host && typeof this.host.remove === "function") {
        try { this.host.remove(entry); } catch (e) { /* renderer failure is isolated */ }
      }
      this._emit({ kind: "close", entry: entry, reason: reason || "manual" });
      return true;
    }

    add(message, options) {
      const opts = Object.assign({}, options || {});
      const allowed = ["warning", "danger", "success", "info"];
      const type = allowed.includes(opts.type) ? opts.type : "warning";
      const text = String(message == null ? "" : message);
      const className = typeof opts.className === "string" ? opts.className : "";
      for (const existing of this.items.slice())
        if (String(existing.message) === text && !existing.closed)
          this._close(existing, "dedupe");
      const entry = {
        id: this._seq++, message: text, type: type,
        title: opts.title || "", className: className,
        sticky: Boolean(opts.sticky),
        buttons: Array.isArray(opts.buttons) ? opts.buttons.slice() : [],
        autocloseDelay: Number.isFinite(opts.autocloseDelay) ? opts.autocloseDelay : 4000,
        options: opts, closed: false, timer: null
      };
      this.items.push(entry);
      const close = () => this._close(entry, "manual");
      entry.close = close;
      if (entry.autocloseDelay > 0) {
        const schedule = (this.env && typeof this.env.setTimeout === "function")
          ? this.env.setTimeout : (typeof setTimeout === "function" ? setTimeout : null);
        if (schedule) entry.timer = schedule(() => close(), entry.autocloseDelay);
      }
      if (this.host && typeof this.host.add === "function") {
        try { this.host.add(entry); } catch (e) { /* renderer failure is isolated */ }
      }
      this._emit({ kind: "add", entry: entry });
      return close;
    }

    clear() {
      for (const entry of this.items.slice()) this._close(entry, "clear");
      return this;
    }
  }

  /** JWC-SERVICE-003 dialog service plugin with a LIFO stack and overlay hooks. */
  class DialogPlugin extends Plugin {
    static get id() { return "dialog"; }
    static get sequence() { return 65; }

    constructor(env, config) {
      super(env, config);
      this.stack = [];
      this._seq = 1;
      this.overlay = (config && config.overlay) || (env && env.overlay) || null;
    }

    get active() { return this.stack.length ? this.stack[this.stack.length - 1] : null; }

    _overlay() {
      if (this.overlay) return this.overlay;
      const manager = this.env && this.env.plugins;
      if (manager && typeof manager.getPluginById === "function") {
        const overlay = manager.getPluginById("overlay");
        if (overlay) return overlay;
      }
      return null;
    }

    _activate(entry) {
      entry.state = "active";
      if (entry.instance && typeof entry.instance.activate === "function")
        entry.instance.activate();
      const overlay = this._overlay();
      if (overlay && typeof overlay.add === "function") overlay.add(entry);
    }

    _deactivate(entry) {
      if (entry.state !== "active") return;
      entry.state = "inactive";
      if (entry.instance && typeof entry.instance.deactivate === "function")
        entry.instance.deactivate();
    }

    add(dialogClass, props, options) {
      if (typeof dialogClass !== "function") throw new Error("dialog.add requires a dialog class");
      const opts = Object.assign({}, options || {});
      const env = (opts.scope && opts.scope.env) || this.env || {};
      const instance = new dialogClass(env, Object.assign({}, props || {}), opts);
      const entry = {
        id: this._seq++, dialogClass: dialogClass, props: Object.assign({}, props || {}),
        options: opts, rootRef: opts.rootRef || null, instance: instance, state: "inactive"
      };
      const previous = this.active;
      if (previous) this._deactivate(previous);
      this.stack.push(entry);
      this._activate(entry);
      const remove = (reason) => {
        const index = this.stack.indexOf(entry);
        if (index < 0) return false;
        this.stack.splice(index, 1);
        this._deactivate(entry);
        const overlay = this._overlay();
        if (overlay && typeof overlay.remove === "function") overlay.remove(entry);
        if (entry.state !== "closed") {
          entry.state = "closed";
          if (entry.instance && typeof entry.instance.close === "function") entry.instance.close();
        }
        try {
          if (typeof opts.onClose === "function") opts.onClose(entry, reason || "close");
        } catch (e) { /* close callbacks must not break the stack */ }
        const next = this.active;
        if (next && next.state === "inactive") this._activate(next);
        return true;
      };
      entry.remove = remove;
      return remove;
    }

    closeTop(reason) {
      const top = this.active;
      return top ? top.remove(reason) : false;
    }

    clear() {
      while (this.active) this.active.remove("clear");
      return this;
    }
  }

  /** Base overlay plugin; the runtime provides the DOM presentation layer. */
  class OverlayPlugin extends Plugin {
    static get id() { return "overlay"; }
    static get sequence() { return 2; }
    constructor(env, config) {
      super(env, config);
      this.entries = [];
    }
    add(entry) { this.entries.push(entry); return this; }
    remove(entry) {
      const index = this.entries.indexOf(entry);
      if (index >= 0) this.entries.splice(index, 1);
      return this;
    }
  }

  /** JWC-SERVICE-002 one stable global event bus exposed as GlobalBusPlugin.bus. */
  class GlobalBusPlugin extends Plugin {
    static get id() { return "bus"; }
    static get sequence() { return 1; }
    setup() {
      const configured = this.config ? this.config.bus : undefined;
      if (configured !== undefined && !(configured instanceof sdk.EventBus))
        throw new Error("invalid config: bus");
      this.bus = configured || GlobalBusPlugin.bus;
      if (this.env) this.env.bus = this.bus;
    }
  }
  GlobalBusPlugin.bus = new sdk.EventBus();

  /** JWC-SERVICE-002 bridge assigning env.bus = GlobalBusPlugin.bus at sequence 1. */
  class EnvBusBridgePlugin extends Plugin {
    static get id() { return "env_bus"; }
    static get sequence() { return 1; }
    setup() {
      if (this.env) this.env.bus = GlobalBusPlugin.bus;
    }
  }

  /** JWC-SERVICE-001 legacy services category façade started at static sequence 100. */
  class LegacyServiceStarterPlugin extends Plugin {
    static get id() { return "legacy_service_starter"; }
    static get sequence() { return 100; }

    setup() {
      const category = sdk.registry && typeof sdk.registry.category === "function"
        ? sdk.registry.category("services") : null;
      this.category = category;
      this._syncing = false;
      if (!category) return;
      this._off = typeof category.addEventListener === "function"
        ? category.addEventListener("UPDATE", () => this.sync()) : null;
      this.sync();
    }

    /** Publishes running plugin instances as legacy aliases for useService(name). */
    sync() {
      const category = this.category;
      if (!category || this._syncing) return this;
      this._syncing = true;
      try {
        const aliases = new Map();
        const plugins = (this.env && this.env.plugins) || this.manager
          || (this.config && this.config.pluginManager) || null;
        if (plugins && Array.isArray(plugins.plugins)) {
          for (const plugin of plugins.plugins) {
            const id = plugin && (plugin.id || (plugin.constructor && plugin.constructor.id));
            if (typeof id === "string" && id) aliases.set(id, plugin);
          }
        }
        const container = sdk.services;
        if (container && typeof container.names === "function") {
          for (const name of container.names()) {
            const value = container.get(name);
            if (value !== null && value !== undefined && !aliases.has(name))
              aliases.set(name, value);
          }
        }
        for (const [name, instance] of aliases) {
          const existing = category.contains(name) ? category.get(name) : null;
          if (existing === instance) continue;
          if (existing !== null && existing !== undefined && typeof existing !== "function")
            continue;
          category.add(name, instance, { force: true });
        }
      } finally {
        this._syncing = false;
      }
      return this;
    }

    destroy() {
      if (typeof this._off === "function") this._off();
    }
  }

  /** Config validator helper matching the useConfig(name, instanceOf(C).optional()) shape. */
  function instanceOf(Ctor) {
    const spec = { instanceOf: Ctor, optionalFlag: false };
    spec.optional = function (defaultValue) {
      spec.optionalFlag = true;
      if (arguments.length > 0) spec.default = defaultValue;
      return spec;
    };
    return spec;
  }

  const Shell = {
    ServiceContainer: ServiceContainer,
    ServicesResource: ServicesResource,
    Plugin: Plugin,
    PluginManager: PluginManager,
    GlobalBusPlugin: GlobalBusPlugin,
    EnvBusBridgePlugin: EnvBusBridgePlugin,
    LegacyServiceStarterPlugin: LegacyServiceStarterPlugin,
    NotificationPlugin: NotificationPlugin,
    DialogPlugin: DialogPlugin,
    OverlayPlugin: OverlayPlugin,
    ShellRegistry: ShellRegistry,
    Skeleton: Skeleton,
    EmptyState: EmptyState,
    ErrorDispatcher: ErrorDispatcher,
    ErrorServicePlugin: ErrorServicePlugin,
    UncaughtClientError: UncaughtClientError,
    UncaughtPromiseError: UncaughtPromiseError,
    ThirdPartyScriptError: ThirdPartyScriptError,
    odooExceptionTitleMap: odooExceptionTitleMap,
    ErrorDialogs: ErrorDialogs,
    SURFACES: SURFACES,
    escapeHtml: escapeHtml
  };
  sdk.Shell = Shell;
  sdk.ServicesResource = ServicesResource;
  sdk.Plugin = Plugin;
  sdk.PluginManager = PluginManager;
  sdk.GlobalBusPlugin = GlobalBusPlugin;
  sdk.EnvBusBridgePlugin = EnvBusBridgePlugin;
  sdk.LegacyServiceStarterPlugin = LegacyServiceStarterPlugin;
  sdk.NotificationPlugin = NotificationPlugin;
  sdk.DialogPlugin = DialogPlugin;
  sdk.OverlayPlugin = OverlayPlugin;
  sdk.instanceOf = instanceOf;
  const globalBus = GlobalBusPlugin.bus;
  sdk.globalBus = globalBus;
  sdk.ErrorDispatcher = ErrorDispatcher;
  sdk.ErrorServicePlugin = ErrorServicePlugin;
  sdk.UncaughtClientError = UncaughtClientError;
  sdk.UncaughtPromiseError = UncaughtPromiseError;
  sdk.ThirdPartyScriptError = ThirdPartyScriptError;
  sdk.odooExceptionTitleMap = odooExceptionTitleMap;
  sdk.ErrorDialogs = ErrorDialogs;
  const services = new ServiceContainer();
  const shell = new ShellRegistry();
  sdk.services = services;
  sdk.shell = shell;

export { Shell, ServicesResource, Plugin, PluginManager, GlobalBusPlugin,
  EnvBusBridgePlugin, LegacyServiceStarterPlugin, NotificationPlugin, DialogPlugin,
  OverlayPlugin, instanceOf, globalBus, ErrorDispatcher, ErrorServicePlugin,
  UncaughtClientError, UncaughtPromiseError, ThirdPartyScriptError,
  odooExceptionTitleMap, ErrorDialogs, services, shell };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
