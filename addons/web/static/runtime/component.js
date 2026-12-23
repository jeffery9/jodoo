(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};

  function escapeHtml(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  /**
   * Framework-free component base: props, local state, declarative HTML template,
   * delegated data-action events and bus subscription cleanup on unmount.
   */
  class Component {
    constructor(props, env) {
      this.props = props || {};
      this.env = env || null;
      this.state = Object.create(null);
      this.el = null;
      this.mounted = false;
      this.subscriptions = [];
      this.events = ["click", "change", "input", "keydown"];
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

    setState(patch) {
      Object.assign(this.state, patch || {});
      if (this.mounted) this.render();
      return this;
    }

    html() { return ""; }

    render() {
      if (!this.el) return this;
      this.el.innerHTML = this.html();
      return this;
    }

    mount(container) {
      if (!container) throw new Error("mount container is required");
      if (this.mounted) return this;
      this.el = document.createElement("div");
      this.el.className = "jodoo-view jodoo-view-" + (this.constructor.viewType || "component");
      container.appendChild(this.el);
      this.mounted = true;
      this.bindEvents();
      this.onMounted();
      this.render();
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      this.onWillUnmount();
      for (const off of this.subscriptions) off();
      this.subscriptions = [];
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
      const listener = (event) => {
        const target = event.target && event.target.closest
          ? event.target.closest("[data-action]") : null;
        if (!target || !root.contains(target)) return;
        if (typeof this.onAction === "function") this.onAction(target.dataset.action, event, target);
        else if (typeof this[target.dataset.action] === "function") this[target.dataset.action](event, target);
      };
      for (const type of this.events) root.addEventListener(type, listener);
    }
  }

  runtime.Component = Component;
  runtime.escapeHtml = escapeHtml;
})();
