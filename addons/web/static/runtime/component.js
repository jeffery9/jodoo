import * as sdk from "../sdk/index.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  function escapeHtml(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  function isThenable(value) {
    return Boolean(value) && typeof value.then === "function";
  }

  /** Child props are read-only: every props object is a fresh frozen copy. */
  function readonlyProps(props) {
    return Object.freeze(Object.assign({}, props || {}));
  }

  function depsChanged(previous, next) {
    if (!Array.isArray(previous) || !Array.isArray(next)) return true;
    if (previous.length !== next.length) return true;
    for (let i = 0; i < next.length; i++)
      if (!Object.is(previous[i], next[i])) return true;
    return false;
  }

  function reactiveState(value) {
    const reactive = window.jodooSDK && window.jodooSDK.Reactive;
    if (!reactive || typeof reactive.reactive !== "function") return value;
    return value && typeof value === "object" ? reactive.reactive(value) : value;
  }

  /** Resolves a service from env.services, active plugins or legacy service aliases. */
  function resolveEnvService(env, name, strict) {
    const services = env && env.services;
    if (services && typeof services === "object") {
      if (Object.prototype.hasOwnProperty.call(services, name)) return services[name];
      if (typeof services.has === "function" && typeof services.get === "function"
          && services.has(name)) return services.get(name);
    }
    const plugins = env && env.plugins;
    if (plugins && typeof plugins.getPluginById === "function") {
      const plugin = plugins.getPluginById(name);
      if (plugin) return plugin;
    }
    if (env && typeof env.get === "function") {
      if (typeof env.has !== "function" || env.has(name)) {
        const value = env.get(name);
        if (value !== undefined) return value;
      }
    }
    if (env && env[name] !== undefined) return env[name];
    const registry = sdk && sdk.registry && typeof sdk.registry.category === "function"
      ? sdk.registry.category("services") : null;
    const entry = registry && typeof registry.contains === "function"
      && registry.contains(name) ? registry.get(name) : null;
    if (entry !== null && entry !== undefined) {
      if (typeof entry === "function") {
        let instance = plugins && typeof plugins.getPlugin === "function"
          ? plugins.getPlugin(entry) : null;
        if (!instance) {
          if (plugins && typeof plugins.startPlugin === "function") {
            const started = plugins.startPlugin(entry);
            instance = isThenable(started) ? null : started;
          } else {
            instance = new entry(env, env.config || {});
            if (typeof instance.setup === "function") instance.setup();
          }
        }
        if (instance) {
          if (services && typeof services === "object") services[name] = instance;
          return instance;
        }
      } else {
        return entry;
      }
    }
    const shared = sdk && sdk.services;
    if (shared && typeof shared.has === "function" && shared.has(name)) return shared.get(name);
    return undefined;
  }

  /**
   * Framework-free composable component base: props, local state, child
   * components, declarative event delegation, region-wise DOM patching and
   * bus subscription cleanup on unmount.
   */
  class Component {
    constructor(props, env) {
      this.props = readonlyProps(props);
      this.env = env || null;
      this._state = reactiveState(Object.create(null));
      this.el = null;
      this.mounted = false;
      this.subscriptions = [];
      this.children = [];
      this._effects = [];
      this._renderDispose = null;
      this._plugins = new Map();
      this._effectHooks = [];
      this._hookCursor = 0;
      this._refSlots = [];
      this._starting = null;
      this.delegates = [];
      this.delegateUnbinds = [];
      this.events = ["click", "change", "input", "keydown"];
      this._listener = null;
      this.lastError = null;
      this._handlingError = false;
    }

    /** Reactive local state: direct key writes notify the render effect. */
    get state() { return this._state; }
    set state(value) { this._state = reactiveState(value || Object.create(null)); }

    static get viewType() { return ""; }

    /** QWeb template name (t-name) rendered by the default html(). */
    static get template() { return null; }

    /** Mounts a Component subclass directly as a client action surface. */
    static mount(container, payload, jodoo) {
      const component = new this({
        jodoo: jodoo || (typeof window !== "undefined" ? window.jodoo : null) || null,
        payload: payload || {}
      }, null);
      component.mount(container);
      return component;
    }

    service(name) {
      if (!this.env) throw new Error("component has no environment");
      const resolved = resolveEnvService(this.env, name);
      if (resolved !== undefined) return resolved;
      if (typeof this.env.get === "function") return this.env.get(name);
      return this.env[name];
    }
    bus() {
      if (!this.env) return null;
      if (this.env.bus) return this.env.bus;
      return this.service("bus");
    }
    emit(name, payload) { const b = this.bus(); if (b) b.emit(name, payload); }
    on(name, handler) {
      const b = this.bus();
      if (!b) return () => {};
      const off = b.on(name, handler);
      this.subscriptions.push(off);
      return off;
    }
    notify(message, level) { this.emit("notify", { message: String(message), level: level || "info" }); }

    /** Adds a child component; slots map to [data-slot="name"] hosts in html(). */
    add(child, slot) {
      if (!child || typeof child.mount !== "function")
        throw new Error("invalid child component");
      this.children.push({ child: child, slot: slot || "" });
      return child;
    }

    /** Registers a delegated handler once at mount, independent of render cycles. */
    delegate(type, selector, handler) {
      this.delegates.push({ type: type, selector: selector, handler: handler });
      return this;
    }

    setState(patch) {
      Object.assign(this.state, patch || {});
      if (this.mounted) this.render();
      return this;
    }

    /** Updates props from a parent: the hook runs before the next render; props stay read-only. */
    updateProps(nextProps) {
      const prev = this.props || {};
      const next = readonlyProps(Object.assign({}, prev, nextProps || {}));
      const changed = Object.keys(next).length !== Object.keys(prev).length
        || Object.keys(next).some((key) => !Object.is(prev[key], next[key]));
      if (!changed) return this;
      if (typeof this.onWillUpdateProps === "function") {
        try {
          this.onWillUpdateProps(next, prev);
        } catch (error) {
          this.handleError(error, { phase: "props" });
        }
      }
      this.props = next;
      if (this.mounted) this.renderNow();
      return this;
    }

    /** Lifecycle hook invoked with the next props before the component re-renders. */
    onWillUpdateProps(nextProps, prevProps) {}

    /** Lifecycle hook run before the first render; may return a promise. */
    onWillStart() {}

    /** Error hook; the default renders an escaped contained fallback. */
    onError(error, info) {
      const component = (info && info.component) || "component";
      const message = error && error.message ? error.message : String(error);
      return '<div class="o_component_error" role="alert">'
        + escapeHtml(component) + ": " + escapeHtml(message) + "</div>";
    }

    /** Reports a component failure and renders the onError fallback when available. */
    handleError(error, info) {
      const details = {
        component: this.constructor.viewType || this.constructor.name || "component",
        template: this.constructor.template || null,
        phase: (info && info.phase) || "render",
        error: error
      };
      this.lastError = details;
      const identity = details.component + (details.template ? " <" + details.template + ">" : "");
      const message = identity + " [" + details.phase + "]: "
        + (error && error.message ? error.message : String(error));
      if (typeof console !== "undefined" && console && typeof console.error === "function")
        console.error("[jodoo] component failure: " + message, error);
      if (this._handlingError) return details;
      let markup = null;
      try {
        this._handlingError = true;
        if (typeof this.onError === "function") markup = this.onError(error, details);
      } catch (hookError) {
        if (typeof console !== "undefined" && console && typeof console.error === "function")
          console.error("[jodoo] component error hook failed", hookError);
        markup = '<div class="o_component_error" role="alert">'
          + escapeHtml(details.component) + ": "
          + escapeHtml(error && error.message ? error.message : String(error)) + "</div>";
      } finally {
        this._handlingError = false;
      }
      if (!(info && info.fallback === false) && markup !== null && markup !== undefined
          && markup !== "" && this.el) {
        try {
          this.patchHtml(String(markup));
          this.syncChildren();
        } catch (patchError) {
          if (typeof console !== "undefined" && console && typeof console.error === "function")
            console.error("[jodoo] component error fallback failed", patchError);
        }
      }
      return details;
    }

    /** Component-scoped reactive effect, disposed automatically on unmount. */
    effect(fn) {
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      if (!reactive) throw new Error("reactive core is not loaded");
      if (typeof fn !== "function") throw new Error("effect requires a function");
      const stop = reactive.effect(() => {
        try {
          fn();
        } catch (error) {
          this.handleError(error, { phase: "effect" });
        }
      }, this.constructor.viewType || this.constructor.name || "component");
      this._effects.push(stop);
      return stop;
    }

    /** Reactive local state; mutations read during html() re-render automatically. */
    useState(initial) {
      this._hookCursor++;
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      return reactive ? reactive.reactive(initial) : (initial || {});
    }

    /** Cached derived value tied to the component lifecycle. */
    useComputed(fn) {
      this._hookCursor++;
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      const value = reactive ? reactive.computed(fn) : null;
      if (value) this._effects.push(() => value.dispose());
      return value;
    }

    /** Stable mutable ref object bound to this component instance. */
    useRef(initial) {
      const index = this._hookCursor++;
      if (this._refSlots[index] === undefined)
        this._refSlots[index] = { current: initial };
      return this._refSlots[index];
    }

    /** OWL-compatible effect: runs after render, re-runs when deps change, cleans up on unmount. */
    useEffect(fn, deps) {
      if (typeof fn !== "function") throw new Error("useEffect requires a function");
      this._hookCursor++;
      const isFn = typeof deps === "function";
      const hook = {
        fn: fn,
        deps: deps === undefined || isFn ? null : (Array.isArray(deps) ? deps.slice() : null),
        depsFn: isFn ? deps : null,
        lastDeps: null,
        always: deps === undefined,
        ran: false,
        cleanup: null
      };
      this._effectHooks.push(hook);
      this._effects.push(() => {
        if (typeof hook.cleanup === "function") {
          try { hook.cleanup(); } catch (error) { this.handleError(error, { phase: "effect" }); }
        }
        hook.cleanup = null;
      });
      return this;
    }

    /** Runs effect hooks whose dependencies changed after a render. */
    _runEffectHooks() {
      if (!this._effectHooks.length) return;
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      const run = () => {
        for (const hook of this._effectHooks) {
          let nextDeps = hook.deps;
          if (hook.depsFn) {
            try { nextDeps = hook.depsFn() || []; }
            catch (error) { this.handleError(error, { phase: "effect" }); continue; }
          }
          if (!hook.always && hook.ran) {
            if (nextDeps === null || !depsChanged(hook.lastDeps, nextDeps)) continue;
          }
          if (typeof hook.cleanup === "function") {
            try { hook.cleanup(); } catch (error) { this.handleError(error, { phase: "effect" }); }
            hook.cleanup = null;
          }
          hook.ran = true;
          hook.lastDeps = nextDeps === null ? null : nextDeps.slice();
          try {
            const result = hook.fn();
            if (typeof result === "function") hook.cleanup = result;
          } catch (error) {
            this.handleError(error, { phase: "effect" });
          }
        }
      };
      if (reactive && typeof reactive.untrack === "function") reactive.untrack(run);
      else run();
    }

    /** Derives a child environment scoped to this component subtree. */
    useSubEnv(patch) {
      const base = this.env || {};
      const next = Object.create(base);
      if (patch && typeof patch === "object") Object.assign(next, patch);
      this.env = next;
      return next;
    }

    /** JWC-SERVICE-001: resolved scoped plugin instance for this component scope. */
    usePlugin(PluginClass, options) {
      if (!PluginClass || typeof PluginClass !== "function")
        throw new Error("usePlugin requires a Plugin class");
      const opts = options || {};
      if (this._plugins.has(PluginClass)) return this._plugins.get(PluginClass);
      const env = this.env || {};
      const manager = env.plugins || null;
      let plugin = manager && typeof manager.getPlugin === "function"
        ? manager.getPlugin(PluginClass) : null;
      if (!plugin) {
        if (manager && typeof manager.startPlugin === "function") {
          const started = manager.startPlugin(PluginClass);
          plugin = isThenable(started) ? null : started;
        }
        if (!plugin) {
          plugin = new PluginClass(env, env.config || {});
          if (manager && Array.isArray(manager.plugins)) manager.plugins.push(plugin);
          if (typeof plugin.setup === "function") plugin.setup();
        }
      }
      const scoped = PluginClass && typeof PluginClass.scoped === "function"
        ? PluginClass.scoped(plugin, opts.scope || this) : plugin;
      this._plugins.set(PluginClass, scoped);
      if (scoped !== plugin && scoped && typeof scoped.dispose === "function")
        this._effects.push(() => scoped.dispose());
      else if (scoped !== plugin && scoped && typeof scoped.destroy === "function")
        this._effects.push(() => scoped.destroy());
      return scoped;
    }

    /** Binds a resource item to this component scope's destruction. */
    use(item) {
      if (typeof item === "function") return this.usePlugin(item);
      if (item && item.__resourceItem && typeof item.pluginClass === "function") {
        const plugin = this.usePlugin(item.pluginClass);
        if (plugin && typeof plugin.dispose === "function")
          this._effects.push(() => plugin.dispose());
        else if (plugin && typeof plugin.destroy === "function")
          this._effects.push(() => plugin.destroy());
        else if (plugin && typeof plugin.close === "function")
          this._effects.push(() => plugin.close());
        return plugin;
      }
      if (item && typeof item.dispose === "function")
        this._effects.push(() => item.dispose());
      else if (item && typeof item.destroy === "function")
        this._effects.push(() => item.destroy());
      else if (item && typeof item.close === "function")
        this._effects.push(() => item.close());
      return item;
    }

    /** JWC-SERVICE-001/003: service lookup by name, including plugin and legacy aliases. */
    useService(name) {
      if (!this.env) throw new Error("component has no environment");
      const resolved = resolveEnvService(this.env, name, true);
      if (resolved !== undefined) return resolved;
      throw new Error("unknown service: " + name);
    }

    /** JWC-SERVICE-002: subscribes on mount and unsubscribes on unmount. */
    useBus(target, type, listener) {
      const bus = target || (this.env && this.env.bus)
        || (sdk && sdk.GlobalBusPlugin ? sdk.GlobalBusPlugin.bus : null);
      if (!bus || typeof bus.on !== "function") throw new Error("invalid bus target");
      const off = bus.on(type, listener);
      this.subscriptions.push(off);
      return off;
    }

    /** §10.4.5 state callback registry: resolves the view state manager from env or props. */
    _viewStateManager(options) {
      if (options && options.manager) return options.manager;
      if (this.props && this.props.viewState) return this.props.viewState;
      if (this.env && this.env.viewState) return this.env.viewState;
      if (this.env && typeof this.env.get === "function") {
        try {
          if (!this.env.has || this.env.has("viewState")) {
            const service = this.env.get("viewState");
            if (service) return service;
          }
        } catch (e) { /* service not registered in this scope */ }
      }
      return null;
    }

    /** Registers one of the five state recorders; unregister is bound to this mount. */
    useViewStateCallback(name, fn, options) {
      const manager = this._viewStateManager(options);
      const known = sdk && sdk.STATE_CALLBACKS;
      if (!manager || typeof manager.register !== "function" || !known
          || !known.includes(name) || typeof fn !== "function") return () => {};
      const dialog = Boolean(options && options.dialog)
        || Boolean(this.props && this.props.dialog);
      let off = () => {};
      try { off = manager.register(name, fn, { dialog: dialog }); }
      catch (e) { return () => {}; }
      this._effects.push(off);
      return off;
    }

    /** Declarative recorder tuples registered on mount and removed on unmount. */
    _viewStateRecorder() { return null; }

    _registerViewStateCallbacks() {
      const tuples = this._viewStateRecorder();
      if (!Array.isArray(tuples)) return;
      for (const entry of tuples)
        if (Array.isArray(entry) && entry.length >= 2)
          this.useViewStateCallback(entry[0], entry[1], entry[2]);
    }

    /** Reads a validated config value from the component environment. */
    useConfig(name, validator) {
      const config = (this.env && this.env.config) || {};
      const value = config[name];
      if (value === undefined) {
        if (validator && typeof validator === "object") {
          if (Object.prototype.hasOwnProperty.call(validator, "default")) {
            const fallback = validator.default;
            return typeof fallback === "function" ? fallback() : fallback;
          }
          if (validator.optionalFlag || typeof validator.optional === "function") return undefined;
        }
        return undefined;
      }
      if (typeof validator === "function") {
        if (!validator(value)) throw new Error("invalid config: " + name);
        return value;
      }
      if (validator && typeof validator === "object") {
        if (validator.instanceOf && !(value instanceof validator.instanceOf))
          throw new Error("invalid config: " + name);
        if (typeof validator.validate === "function" && !validator.validate(value))
          throw new Error("invalid config: " + name);
      }
      return value;
    }

    /** JWC-SERVICE-001: creates a fresh plugin scope for a component subtree. */
    providePlugins(list, config) {
      const previous = runtime.currentComponent;
      runtime.currentComponent = this;
      try {
        return runtime.providePlugins(list || [], config);
      } finally {
        runtime.currentComponent = previous;
      }
    }

    _withActive(fn) {
      const previous = runtime.currentComponent;
      runtime.currentComponent = this;
      try {
        return fn();
      } finally {
        runtime.currentComponent = previous;
      }
    }

    /**
     * Renders the component's registered template when it declares one; a
     * component without static template keeps returning an empty string.
     */
    html() {
      const name = this.constructor.template;
      if (!name) return "";
      if (!runtime.templates || !runtime.templates[name]) {
        // Templates arrive asynchronously (qweb/addon assets); render once they exist.
        this._awaitTemplate(name);
        return "";
      }
      const markup = runtime.renderTemplate(name, this.templateScope());
      return markup === null ? "" : markup;
    }

    /** Registers this component to re-render when its template gets registered. */
    _awaitTemplate(name) {
      if (!runtime.templateWaiters) runtime.templateWaiters = new Set();
      this._awaitingTemplate = name;
      runtime.templateWaiters.add(this);
    }

    /**
     * Template scope resolving component fields and bound methods by name, so
     * QWeb expressions (t-esc, t-if, t-foreach, t-out) never call unbound methods.
     * Locals written by t-set live on the proxy target; nested scopes own theirs.
     */
    templateScope() {
      const component = this;
      const locals = Object.create(null);
      const resolve = (key) => {
        if (Object.prototype.hasOwnProperty.call(locals, key))
          return { found: true, value: locals[key] };
        if (key in component) {
          const value = component[key];
          return { found: true,
            value: typeof value === "function" ? value.bind(component) : value };
        }
        return { found: false, value: undefined };
      };
      let scope = null;
      scope = new Proxy(locals, {
        has(_target, key) {
          return typeof key === "string" && resolve(key).found;
        },
        get(_target, key) {
          return typeof key === "string" ? resolve(key).value : undefined;
        },
        set(target, key, value, receiver) {
          if (typeof key !== "string") return false;
          if (receiver && receiver !== scope) {
            Object.defineProperty(receiver, key,
              { value: value, writable: true, enumerable: true, configurable: true });
            return true;
          }
          target[key] = value;
          return true;
        }
      });
      return scope;
    }

    afterRender() {}

    /** Patches changed DOM nodes in place and preserves live [data-slot] hosts. */
    patchHtml(markup) {
      if (!this.el || markup === null || markup === undefined) return this;
      const html = String(markup);
      if (this.el.innerHTML === html) return this;
      patchElement(this.el, html);
      return this;
    }

    render() {
      return this.renderNow();
    }

    renderNow() {
      if (!this.el) return this;
      try {
        this.patchHtml(this.html());
        this.syncChildren();
        this.afterRender();
        this.lastError = null;
        this._runEffectHooks();
      } catch (error) {
        this.handleError(error, { phase: "render" });
      }
      return this;
    }

    mount(container) {
      if (!container) throw new Error("mount container is required");
      if (this.mounted) return this;
      const wrapper = document.createElement("div");
      wrapper.className = "jodoo-view jodoo-view-" + (this.constructor.viewType || "component");
      container.appendChild(wrapper);
      return this.mountInto(wrapper);
    }

    /** Mounts directly into an existing shell region without adding a wrapper. */
    mountInto(container) {
      if (!container) throw new Error("mount container is required");
      if (this.mounted) return this;
      this.el = container;
      this.mounted = true;
      try {
        if (typeof this.setup === "function") this._withActive(() => this.setup());
      } catch (error) {
        this.handleError(error, { phase: "setup" });
      }
      let started;
      let startFailed = false;
      try {
        started = this._withActive(() => this.onWillStart());
      } catch (error) {
        startFailed = true;
        this.handleError(error, { phase: "start" });
      }
      if (startFailed) return this;
      if (isThenable(started)) {
        this._starting = started.then(() => {
          this._starting = null;
          if (!this.mounted) return;
          this._finishMount();
        }, (error) => {
          this._starting = null;
          if (!this.mounted) return;
          this.handleError(error, { phase: "start" });
        });
        return this;
      }
      this._finishMount();
      return this;
    }

    _finishMount() {
      if (!this.mounted || !this.el) return;
      this.bindEvents();
      this.bindDelegates();
      this._registerViewStateCallbacks();
      try {
        this._withActive(() => this.onMounted());
      } catch (error) {
        this.handleError(error, { phase: "mount" });
      }
      if (this.constructor.autoRender === false) this.render();
      else this._renderDispose = this.effect(() => this.renderNow());
      try {
        this.mountChildren();
      } catch (error) {
        this.handleError(error, { phase: "mount" });
      }
    }

    mountChildren() {
      return this.syncChildren();
    }

    /** Mounts or unmounts children so each matches its live [data-slot] host. */
    syncChildren() {
      if (!this.el) return this;
      for (const entry of this.children) {
        const host = entry.slot ? findByAttr(this.el, "data-slot", entry.slot) : this.el;
        if (!host) {
          if (entry.child.mounted) entry.child.unmount();
          continue;
        }
        if (!entry.child.mounted) {
          entry.child.mountInto(host);
        } else if (entry.child.el !== host) {
          entry.child.unmount();
          entry.child.mountInto(host);
        }
      }
      return this;
    }

    /** Mounts every child whose [data-slot] host is present and still unmounted. */
    mountPendingChildren() {
      return this.syncChildren();
    }

    unmountChildren() {
      for (const entry of this.children) entry.child.unmount();
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      if (runtime.templateWaiters) runtime.templateWaiters.delete(this);
      this._awaitingTemplate = null;
      this.unmountChildren();
      try {
        this.onWillUnmount();
      } catch (error) {
        this.handleError(error, { phase: "unmount", fallback: false });
      }
      if (this._renderDispose) this._renderDispose();
      this._renderDispose = null;
      for (const off of this._effects) off();
      this._effects = [];
      this._effectHooks = [];
      this._refSlots = [];
      this._plugins.clear();
      for (const off of this.subscriptions) off();
      this.subscriptions = [];
      this.unbindEvents();
      if (this.el && this.el.parentNode) this.el.parentNode.removeChild(this.el);
      this.el = null;
      this.mounted = false;
      return this;
    }

    onMounted() {}
    onWillUnmount() {}

    bindEvents() {
      const root = this.el;
      if (!root) return;
      this._listener = (event) => {
        const target = event.target && event.target.closest
          ? event.target.closest("[data-action]") : null;
        if (!target || !root.contains(target)) return;
        try {
          if (typeof this.onAction === "function") this.onAction(target.dataset.action, event, target);
          else if (typeof this[target.dataset.action] === "function") this[target.dataset.action](event, target);
        } catch (error) {
          this.handleError(error, { phase: "event" });
        }
      };
      for (const type of this.events) root.addEventListener(type, this._listener);
    }

    bindDelegates() {
      const root = this.el;
      if (!root) return;
      for (const entry of this.delegates) {
        const listener = (event) => {
          const target = event.target && event.target.closest
            ? event.target.closest(entry.selector) : null;
          if (!target || !root.contains(target)) return;
          try {
            entry.handler(event, target);
          } catch (error) {
            this.handleError(error, { phase: "event" });
          }
        };
        root.addEventListener(entry.type, listener);
        this.delegateUnbinds.push(() => root.removeEventListener(entry.type, listener));
      }
    }

    unbindEvents() {
      const root = this.el;
      if (root && this._listener) {
        for (const type of this.events) root.removeEventListener(type, this._listener);
        this._listener = null;
      }
      for (const off of this.delegateUnbinds) off();
      this.delegateUnbinds = [];
    }
  }

  /**
   * Finds a descendant by a literal data attribute value without interpolating
   * untrusted text into a CSS attribute selector (quotes/brackets break selectors).
   */
  function findByAttr(root, attr, value) {
    if (!root || typeof root.querySelectorAll !== "function") return null;
    if (!/^data-[a-z-]+$/.test(attr)) throw new Error("invalid attribute name: " + attr);
    for (const el of root.querySelectorAll("[" + attr + "]"))
      if (el.getAttribute(attr) === String(value)) return el;
    return null;
  }

  function childList(node) {
    if (!node) return [];
    if (node.childNodes !== undefined && node.childNodes !== null)
      return Array.from(node.childNodes);
    return node.children ? Array.from(node.children) : [];
  }

  function isTextNode(node) {
    return Boolean(node) && (node.nodeType === 3 || node.nodeType === 4
      || String(node.localName || node.tagName || "").toLowerCase() === "#text");
  }

  function tagOf(node) {
    return String((node && (node.tagName || node.localName)) || "").toLowerCase();
  }

  function textOf(node) {
    if (node.nodeValue !== undefined && node.nodeValue !== null) return String(node.nodeValue);
    if (typeof node.textContent === "string") return node.textContent;
    return node._text === undefined ? "" : String(node._text);
  }

  function setText(node, text) {
    if (node.nodeType === 3 && "nodeValue" in node) { node.nodeValue = text; return; }
    if (Object.prototype.hasOwnProperty.call(node, "_text")) {
      node._text = text;
      return;
    }
    node.textContent = text;
  }

  function attributePairs(node) {
    const attrs = node && node.attributes;
    if (!attrs) return [];
    if (Array.isArray(attrs)) return attrs.map((a) => ({
      name: a.name, value: a.value === undefined || a.value === null ? "" : String(a.value) }));
    if (typeof attrs.length === "number" && typeof attrs.item === "function")
      return Array.from(attrs).map((a) => ({
        name: a.name, value: a.value === undefined || a.value === null ? "" : String(a.value) }));
    if (typeof attrs.length === "number") {
      const first = attrs[0];
      if (first && typeof first === "object" && first.name)
        return Array.from(attrs).map((a) => ({
          name: a.name, value: a.value === undefined || a.value === null ? "" : String(a.value) }));
    }
    return Object.keys(attrs).map((name) => ({ name: name,
      value: attrs[name] === undefined || attrs[name] === null ? "" : String(attrs[name]) }));
  }

  function syncAttributes(live, next, keepExtras) {
    if (!live || typeof live.setAttribute !== "function") return;
    const wanted = Object.create(null);
    for (const attr of attributePairs(next)) {
      wanted[attr.name] = attr.value;
      if (live.getAttribute(attr.name) !== attr.value) live.setAttribute(attr.name, attr.value);
    }
    if (keepExtras) return;
    for (const attr of attributePairs(live)) {
      if (wanted[attr.name] === undefined && typeof live.removeAttribute === "function")
        live.removeAttribute(attr.name);
    }
  }

  function nodeKey(node) {
    if (!node || isTextNode(node) || typeof node.getAttribute !== "function") return null;
    const slot = node.getAttribute("data-slot");
    if (slot !== null && slot !== undefined) return "slot:" + slot;
    const key = node.getAttribute("data-t-key");
    if (key !== null && key !== undefined) return "key:" + key;
    return null;
  }

  function reconcileElement(live, next) {
    if (!live || !next || isTextNode(live) || isTextNode(next)) return;
    if (tagOf(live) !== tagOf(next)) return;
    const slot = typeof live.getAttribute === "function" ? live.getAttribute("data-slot") : null;
    syncAttributes(live, next, slot !== null && slot !== undefined);
    if (slot !== null && slot !== undefined) return;
    reconcileChildren(live, next);
  }

  /**
   * Minimal DOM reconciliation: keyed nodes (data-slot hosts and t-key items)
   * are reused by key, other elements by tag, text nodes by content, and only
   * changed nodes are inserted, moved, updated or removed.
   */
  function reconcileChildren(live, nextParent) {
    const nextNodes = childList(nextParent).filter((node) => !(node && node.nodeType === 8));
    const liveAll = childList(live);
    const liveNodes = liveAll.filter((node) => !(node && node.nodeType === 8));
    const assigned = new Array(nextNodes.length).fill(null);
    const used = new Set();
    const keyed = new Map();
    for (const node of liveNodes) {
      const key = nodeKey(node);
      if (!key) continue;
      if (!keyed.has(key)) keyed.set(key, []);
      keyed.get(key).push(node);
    }
    nextNodes.forEach((next, index) => {
      const key = nodeKey(next);
      if (!key) return;
      const bucket = keyed.get(key);
      if (!bucket || !bucket.length) return;
      const found = bucket.findIndex((candidate) => tagOf(candidate) === tagOf(next));
      if (found < 0) return;
      const match = bucket.splice(found, 1)[0];
      assigned[index] = match;
      used.add(match);
    });
    nextNodes.forEach((next, index) => {
      if (assigned[index]) return;
      const wantsText = isTextNode(next);
      for (const candidate of liveNodes) {
        if (used.has(candidate)) continue;
        if (wantsText) {
          if (!isTextNode(candidate)) continue;
        } else {
          if (isTextNode(candidate) || nodeKey(candidate)) continue;
          if (tagOf(candidate) !== tagOf(next)) continue;
        }
        assigned[index] = candidate;
        used.add(candidate);
        break;
      }
    });
    nextNodes.forEach((next, index) => {
      const match = assigned[index];
      if (!match) return;
      if (isTextNode(next)) {
        if (textOf(match) !== textOf(next)) setText(match, textOf(next));
      } else {
        reconcileElement(match, next);
      }
    });
    for (let index = 0; index < nextNodes.length; index++) {
      const desired = assigned[index] || nextNodes[index];
      const current = childList(live)[index];
      if (current !== desired) live.insertBefore(desired, current || null);
    }
    const remaining = childList(live);
    for (let index = remaining.length - 1; index >= nextNodes.length; index--)
      live.removeChild(remaining[index]);
    return live;
  }

  function patchElement(root, markup) {
    if (!root) return root;
    const template = document.createElement("div");
    template.innerHTML = String(markup === null || markup === undefined ? "" : markup);
    reconcileChildren(root, template);
    return root;
  }

  /** Safe DOM construction helpers: values become text or attributes, never markup. */
  function domText(value) {
    const text = String(value == null ? "" : value);
    if (typeof document.createTextNode === "function") return document.createTextNode(text);
    const node = document.createElement("#text");
    node.textContent = text;
    return node;
  }
  function domSetAttr(node, name, value) {
    if (value === undefined || value === null || value === false) return;
    if (name === "class") { node.className = String(value); return; }
    if (name === "text") { node.textContent = String(value); return; }
    if (value === true) {
      node.setAttribute(name, "");
      if (name === "hidden") node.hidden = true;
      return;
    }
    node.setAttribute(name, String(value));
    if (name === "value" && "value" in node) node.value = String(value);
  }
  function domAppend(parent, children) {
    if (children === undefined || children === null || children === false) return parent;
    if (Array.isArray(children)) {
      for (const child of children) domAppend(parent, child);
      return parent;
    }
    if (typeof children === "string" || typeof children === "number")
      parent.appendChild(domText(children));
    else parent.appendChild(children);
    return parent;
  }
  function domCreate(tag, attrs, children) {
    const node = document.createElement(tag);
    const props = attrs || {};
    for (const name of Object.keys(props)) domSetAttr(node, name, props[name]);
    if (children !== undefined) domAppend(node, children);
    return node;
  }
  function domClear(node) {
    if (!node) return node;
    while (node.firstChild) node.removeChild(node.firstChild);
    return node;
  }
  function domReplace(node, children) {
    domClear(node);
    domAppend(node, children);
    return node;
  }

  /** Re-renders components that mounted before their QWeb template was registered. */
  runtime.flushTemplateWaiters = function flushTemplateWaiters() {
    const waiters = runtime.templateWaiters;
    if (!waiters || !waiters.size) return;
    for (const component of Array.from(waiters)) {
      const name = component._awaitingTemplate;
      if (!component.mounted || !name || !runtime.templates || !runtime.templates[name]) continue;
      waiters.delete(component);
      component._awaitingTemplate = null;
      component.renderNow();
    }
  };

  runtime.Component = Component;
  runtime.escapeHtml = escapeHtml;

  /** Free hooks backed by the currently mounting/contextual component scope. */
  function activeComponent(hook) {
    if (!runtime.currentComponent)
      throw new Error(hook + " must be called within a component scope");
    return runtime.currentComponent;
  }
  runtime.usePlugin = (PluginClass) => activeComponent("usePlugin").usePlugin(PluginClass);
  runtime.useService = (name) => activeComponent("useService").useService(name);
  runtime.useBus = (target, type, listener) =>
    activeComponent("useBus").useBus(target, type, listener);
  runtime.useConfig = (name, validator) =>
    activeComponent("useConfig").useConfig(name, validator);
  runtime.useState = (initial) => activeComponent("useState").useState(initial);
  runtime.useComputed = (fn) => activeComponent("useComputed").useComputed(fn);
  runtime.useEffect = (fn, deps) => activeComponent("useEffect").useEffect(fn, deps);
  runtime.useRef = (initial) => activeComponent("useRef").useRef(initial);
  runtime.useSubEnv = (patch) => activeComponent("useSubEnv").useSubEnv(patch);
  runtime.patchElement = patchElement;
  runtime.reconcileChildren = reconcileChildren;

  /** JWC-SERVICE-001: fresh plugin scope for the current component subtree. */
  runtime.providePlugins = function providePlugins(list, config) {
    const component = runtime.currentComponent;
    const base = (component && component.env) || (sdk && sdk.env) || {};
    const pluginConfig = config || base.config || {};
    const nextEnv = Object.assign({}, base, { config: pluginConfig });
    const manager = new sdk.PluginManager(nextEnv, pluginConfig);
    nextEnv.plugins = manager;
    const sorted = (list || []).slice().sort((a, b) =>
      (Number(a.sequence) || 50) - (Number(b.sequence) || 50));
    for (const Ctor of sorted) manager.startPlugin(Ctor);
    manager.ready = Promise.resolve(manager.plugins);
    if (component) component.env = nextEnv;
    return nextEnv;
  };
  runtime.findByAttr = findByAttr;
  runtime.dom = { text: domText, create: domCreate, append: domAppend,
    clear: domClear, replace: domReplace };
export { Component, escapeHtml, patchElement, reconcileChildren, findByAttr };
