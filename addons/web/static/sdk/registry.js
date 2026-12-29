(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);

  class DuplicatedKeyError extends Error {
    constructor(key, category) {
      super("duplicated key: " + key + " in " + category);
      this.name = "DuplicatedKeyError";
      this.key = key;
      this.category = category;
    }
  }

  class KeyNotFoundError extends Error {
    constructor(key, category) {
      super("key not found: " + key + " in " + category);
      this.name = "KeyNotFoundError";
      this.key = key;
      this.category = category;
    }
  }

  /** Framework-free component registry with safe keys, sequence and UPDATE events. */
  class Registry {
    constructor(category) {
      this.category = category || "default";
      this.items = new Map();
      this.meta = new Map();
      this.listeners = new Map();
      this._order = 0;
    }

    add(key, value, options) {
      if (typeof key !== "string" || !key || BLOCKED.has(key) || key.startsWith("__"))
        throw new Error("invalid registry key: " + key);
      if (value == null) throw new Error("invalid registry value for " + key);
      const opts = options || {};
      const existing = this.meta.get(key);
      if (existing && !opts.force) throw new DuplicatedKeyError(key, this.category);
      const previous = this.items.get(key);
      const sequence = typeof opts.sequence === "number" ? opts.sequence
        : (existing ? existing.sequence : 50);
      const order = existing ? existing.order : this._order++;
      this.items.set(key, value);
      this.meta.set(key, { sequence: sequence, order: order });
      this._emit("UPDATE", { key: key, created: !existing, previous: previous });
      return this;
    }

    addEventListener(type, handler) {
      if (type !== "UPDATE" || typeof handler !== "function") return () => {};
      if (!this.listeners.has(type)) this.listeners.set(type, new Set());
      this.listeners.get(type).add(handler);
      return () => this.removeEventListener(type, handler);
    }

    removeEventListener(type, handler) {
      const set = this.listeners.get(type);
      if (set) set.delete(handler);
    }

    _emit(type, payload) {
      const set = this.listeners.get(type);
      if (!set) return;
      for (const handler of Array.from(set)) {
        try { handler(Object.assign({ type: type, registry: this }, payload)); }
        catch (e) { /* a faulty listener must never corrupt registry state */ }
      }
    }

    get(key, defaultValue) {
      if (this.items.has(key)) return this.items.get(key);
      if (arguments.length < 2) throw new KeyNotFoundError(key, this.category);
      return defaultValue;
    }
    contains(key) { return this.items.has(key); }
    keys() { return Array.from(this.items.keys()); }
    entries() { return Array.from(this.items.entries()); }

    /** Odoo registry ordering: ascending sequence, stable insertion order for ties. */
    getEntries() {
      return Array.from(this.items.entries()).sort((a, b) => {
        const ma = this.meta.get(a[0]) || { sequence: 50, order: 0 };
        const mb = this.meta.get(b[0]) || { sequence: 50, order: 0 };
        return ma.sequence - mb.sequence || ma.order - mb.order;
      });
    }

    getAll() { return this.getEntries().map(([, value]) => value); }

    remove(key) {
      const removed = this.items.delete(key);
      if (removed) {
        this.meta.delete(key);
        this._emit("UPDATE", { key: key, created: false });
      }
      return removed;
    }
  }

  const categories = new Map();
  Registry.category = function (name) {
    if (!categories.has(name)) categories.set(name, new Registry(name));
    return categories.get(name);
  };

  sdk.Registry = Registry;
  sdk.DuplicatedKeyError = DuplicatedKeyError;
  sdk.KeyNotFoundError = KeyNotFoundError;
  sdk.registry = {
    category: Registry.category,
    field: Registry.category("field"),
    fields: Registry.category("fields"),
    field_components: Registry.category("field_components"),
    fieldComponents: Registry.category("field_components"),
    view: Registry.category("views"),
    views: Registry.category("views"),
    renderer: Registry.category("renderer"),
    renderers: Registry.category("renderers"),
    action: Registry.category("action"),
    actions: Registry.category("actions"),
    actionHandlers: Registry.category("actionHandlers"),
    error_handlers: Registry.category("error_handlers"),
    error_notifications: Registry.category("error_notifications"),
    error_dialogs: Registry.category("error_dialogs"),
    systray: Registry.category("systray"),
    user_menuitems: Registry.category("user_menuitems"),
    services: Registry.category("services"),
    formatter: Registry.category("formatters"),
    formatters: Registry.category("formatters")
  };
})();
