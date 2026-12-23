(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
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

  /** Minimal dependency-injection service bus with lazy singleton construction. */
  class ServiceContainer {
    constructor() { this.definitions = new Map(); this.instances = new Map(); }

    register(name, factory, options) {
      checkName(name, "service name");
      if (typeof factory !== "function") throw new Error("service factory must be a function");
      const opts = options || {};
      this.definitions.set(name, { factory: factory, singleton: opts.singleton !== false });
      this.instances.delete(name);
      return this;
    }

    has(name) { return this.definitions.has(name); }
    names() { return Array.from(this.definitions.keys()); }

    get(name) {
      checkName(name, "service name");
      const def = this.definitions.get(name);
      if (!def) throw new Error("unknown service: " + name);
      if (def.singleton && this.instances.has(name)) return this.instances.get(name);
      const instance = def.factory(this);
      if (def.singleton) this.instances.set(name, instance);
      return instance;
    }

    unregister(name) {
      this.definitions.delete(name);
      return this.instances.delete(name);
    }

    clear() { this.definitions.clear(); this.instances.clear(); }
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

  sdk.Shell = {
    ServiceContainer: ServiceContainer,
    ShellRegistry: ShellRegistry,
    Skeleton: Skeleton,
    EmptyState: EmptyState,
    SURFACES: SURFACES,
    escapeHtml: escapeHtml
  };
  sdk.services = new ServiceContainer();
  sdk.shell = new ShellRegistry();
})();
