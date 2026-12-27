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
    }

    static get viewType() { return ""; }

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

    /** Component-scoped reactive effect, disposed automatically on unmount. */
    effect(fn) {
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      if (!reactive) throw new Error("reactive core is not loaded");
      const stop = reactive.effect(fn);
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

    html() { return ""; }
    afterRender() {}

    /** Patches only changed [data-region] blocks; never clobbers [data-slot] hosts. */
    patchHtml(markup) {
      if (!this.el || markup === null || markup === undefined) return this;
      const html = String(markup);
      if (this.el.innerHTML === html) return this;
      const hasRegions = typeof this.el.querySelector === "function"
        && this.el.querySelector("[data-region]");
      const nextHasRegions = /data-region=/.test(html);
      if (!hasRegions && !nextHasRegions) {
        this.el.innerHTML = html;
        return this;
      }
      if (!hasRegions) {
        this.el.innerHTML = html;
        return this;
      }
      const template = document.createElement("div");
      template.innerHTML = html;
      const nextRegions = template.querySelectorAll("[data-region]");
      if (!nextRegions.length) {
        this.el.innerHTML = html;
        return this;
      }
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

    render() {
      return this.renderNow();
    }

    renderNow() {
      if (!this.el) return this;
      this.patchHtml(this.html());
      this.afterRender();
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
      this.onMounted();
      if (this.constructor.autoRender === false) this.render();
      else this._renderDispose = this.effect(() => this.renderNow());
      this.mountChildren();
      return this;
    }

    mountChildren() {
      if (!this.el) return this;
      for (const entry of this.children) {
        const host = entry.slot ? findByAttr(this.el, "data-slot", entry.slot) : this.el;
        if (host) entry.child.mountInto(host);
      }
      return this;
    }

    unmountChildren() {
      for (const entry of this.children) entry.child.unmount();
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      this.unmountChildren();
      this.onWillUnmount();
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
        if (typeof this.onAction === "function") this.onAction(target.dataset.action, event, target);
        else if (typeof this[target.dataset.action] === "function") this[target.dataset.action](event, target);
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
          entry.handler(event, target);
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

  runtime.Component = Component;
  runtime.escapeHtml = escapeHtml;
  runtime.findByAttr = findByAttr;
  runtime.dom = { text: domText, create: domCreate, append: domAppend,
    clear: domClear, replace: domReplace };
})();
