(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);

  /** Framework-free component registry with safe keys and admission checks. */
  class Registry {
    constructor(category) {
      this.category = category || "default";
      this.items = new Map();
    }

    add(key, value) {
      if (typeof key !== "string" || !key || BLOCKED.has(key) || key.startsWith("__"))
        throw new Error("invalid registry key: " + key);
      if (value == null) throw new Error("invalid registry value for " + key);
      this.items.set(key, value);
      return this;
    }

    get(key) { return this.items.get(key) || null; }
    contains(key) { return this.items.has(key); }
    keys() { return Array.from(this.items.keys()); }
    entries() { return Array.from(this.items.entries()); }
    remove(key) { return this.items.delete(key); }
  }

  const categories = new Map();
  Registry.category = function (name) {
    if (!categories.has(name)) categories.set(name, new Registry(name));
    return categories.get(name);
  };

  sdk.Registry = Registry;
  sdk.registry = {
    field: Registry.category("field"),
    renderer: Registry.category("renderer"),
    action: Registry.category("action")
  };
})();
