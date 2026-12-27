(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};

  function escapeHtml(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  /**
   * Framework-free composable component base: props, local state, child
   * components, declarative event delegation, region-wise DOM patching and
   * bus subscription cleanup on unmount.
   */
  class Component {
    constructor(props, env) {
      this.props = props || {};
      this.env = env || null;
      this.state = Object.create(null);
      this.el = null;
      this.mounted = false;
      this.subscriptions = [];
      this.children = [];
      this._effects = [];
      this._renderDispose = null;
      this.delegates = [];
      this.delegateUnbinds = [];
      this.events = ["click", "change", "input", "keydown"];
      this._listener = null;
      this.lastError = null;
      this._handlingError = false;
    }

    static get viewType() { return ""; }

    /** QWeb template name (t-name) rendered by the default html(). */
    static get template() { return null; }

    service(name) {
      if (!this.env) throw new Error("component has no environment");
      if (typeof this.env.get === "function") return this.env.get(name);
      return this.env[name];
    }
    bus() { return this.env ? this.service("bus") : null; }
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
      const next = Object.assign({}, prev, nextProps || {});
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
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      return reactive ? reactive.reactive(initial) : (initial || {});
    }

    /** Cached derived value tied to the component lifecycle. */
    useComputed(fn) {
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      const value = reactive ? reactive.computed(fn) : null;
      if (value) this._effects.push(() => value.dispose());
      return value;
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

    /** Patches changed [data-region] blocks and preserves live [data-slot] hosts. */
    patchHtml(markup) {
      if (!this.el || markup === null || markup === undefined) return this;
      const html = String(markup);
      if (this.el.innerHTML === html) return this;
      const template = document.createElement("div");
      template.innerHTML = html;
      const hasRegions = typeof this.el.querySelector === "function"
        && this.el.querySelector("[data-region]");
      const nextRegions = Array.from(template.querySelectorAll("[data-region]") || []);
      const liveSlotHosts = typeof this.el.querySelectorAll === "function"
        ? Array.from(this.el.querySelectorAll("[data-slot]") || []) : [];
      const nextSlotHosts = Array.from(template.querySelectorAll("[data-slot]") || []);
      const liveRegionKeys = sortedAttrValues(this.el, "[data-region]", "data-region");
      const nextRegionKeys = sortedAttrValues(template, "[data-region]", "data-region");
      const liveSlotKeys = sortedAttrValues(this.el, "[data-slot]", "data-slot");
      const nextSlotKeys = sortedAttrValues(template, "[data-slot]", "data-slot");
      const regionsEquivalent = hasRegions && nextRegions.length
        && liveRegionKeys.join("|") === nextRegionKeys.join("|");
      const slotsEquivalent = liveSlotKeys.join("|") === nextSlotKeys.join("|");
      const slotsInsideRegions = hasSlotWithinRegion(this.el)
        || hasSlotWithinRegion(template);
      if (regionsEquivalent && slotsEquivalent && !slotsInsideRegions) {
        for (const next of nextRegions) {
          const key = next.getAttribute("data-region");
          const current = findByAttr(this.el, "data-region", key);
          if (!current) continue;
          if (current.innerHTML !== next.innerHTML) current.innerHTML = next.innerHTML;
          for (const attr of Array.from(next.attributes))
            if (attr.name !== "data-region" && current.getAttribute(attr.name) !== attr.value)
              current.setAttribute(attr.name, attr.value);
        }
        return this;
      }
      for (const nextSlot of nextSlotHosts) {
        const name = nextSlot.getAttribute("data-slot");
        const current = liveSlotHosts.find((el) => el.getAttribute("data-slot") === name);
        if (!current) continue;
        for (const attr of Array.from(nextSlot.attributes))
          if (attr.name !== "data-slot" && current.getAttribute(attr.name) !== attr.value)
            current.setAttribute(attr.name, attr.value);
        const parent = nextSlot.parentNode;
        if (!parent) continue;
        parent.insertBefore(current, nextSlot);
        parent.removeChild(nextSlot);
      }
      while (this.el.firstChild) this.el.removeChild(this.el.firstChild);
      for (const child of Array.from(template.childNodes || template.children || []))
        this.el.appendChild(child);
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
      this.bindEvents();
      this.bindDelegates();
      try {
        this.onMounted();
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
      return this;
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

  function sortedAttrValues(root, selector, attr) {
    if (!root || typeof root.querySelectorAll !== "function") return [];
    return Array.from(root.querySelectorAll(selector) || [])
      .map((el) => el.getAttribute(attr))
      .filter((value) => value !== null)
      .sort();
  }

  function hasSlotWithinRegion(root) {
    if (!root || typeof root.querySelectorAll !== "function") return false;
    for (const el of Array.from(root.querySelectorAll("[data-slot]") || [])) {
      if (typeof el.closest === "function" && el.closest("[data-region]")) return true;
    }
    return false;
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
  runtime.findByAttr = findByAttr;
  runtime.dom = { text: domText, create: domCreate, append: domAppend,
    clear: domClear, replace: domReplace };
})();
