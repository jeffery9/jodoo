(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);
  const NAME = /^[A-Za-z_][A-Za-z0-9_./-]*$/;

  function assertName(name) {
    if (typeof name !== "string" || !NAME.test(name) || name.startsWith("__") || BLOCKED.has(name))
      throw new Error("invalid module name: " + name);
  }

  function assertKey(key) {
    if (typeof key !== "string" || !key || BLOCKED.has(key) || key.startsWith("__"))
      throw new Error("invalid patch key: " + key);
  }

  /** Odoo-style AMD module registry with deterministic dependency resolution. */
  class ModuleLoader {
    constructor() {
      this.modules = new Map();
      this.require = this.require.bind(this);
    }

    define(name, deps, factory) {
      if (typeof deps === "function") { factory = deps; deps = []; }
      assertName(name);
      if (!Array.isArray(deps) || typeof factory !== "function")
        throw new Error("invalid module definition: " + name);
      for (const dep of deps) assertName(dep);
      if (this.modules.has(name)) throw new Error("module already defined: " + name);
      this.modules.set(name, { name, deps: deps.slice(), factory, state: "registered", exports: undefined });
      return this;
    }

    has(name) { return this.modules.has(name); }
    names() { return Array.from(this.modules.keys()); }

    require(name) {
      assertName(name);
      const record = this.modules.get(name);
      if (!record) throw new Error("unknown module: " + name);
      if (record.state === "ready") return record.exports;
      if (record.state === "resolving") throw new Error("circular dependency involving " + name);
      record.state = "resolving";
      try {
        const args = record.deps.map((dep) => this.require(dep));
        const exports = record.deps.length === 0 && record.factory.length === 1
          ? record.factory(this.require)
          : record.factory.apply(null, args);
        record.exports = exports;
        record.state = "ready";
        return exports;
      } catch (e) {
        record.state = "registered";
        throw e;
      }
    }

    requireAll(names) { return (names || []).map((name) => this.require(name)); }
  }

  /** LIFO stack of patch descriptors, kept per target so layered patches revert correctly. */
  const history = new WeakMap();

  function applyEntry(target, entry) {
    if (entry.descriptor) Object.defineProperty(target, entry.key, entry.descriptor);
    else delete target[entry.key];
  }

  /**
   * Applies an Odoo-style ordered patch to an object or prototype.
   * Overridden functions delegate to the previous layer through this._super.
   * Returns a function that reverts all keys applied by this call.
   */
  function patch(target, patchObj) {
    if (target == null || (typeof target !== "object" && typeof target !== "function"))
      throw new Error("invalid patch target");
    if (!Object.isExtensible(target)) throw new Error("cannot patch non-extensible target");
    if (patchObj == null || typeof patchObj !== "object") throw new Error("invalid patch object");
    const keys = Object.keys(patchObj);
    for (const key of keys) assertKey(key);
    let stack = history.get(target);
    if (!stack) { stack = []; history.set(target, stack); }
    const token = {};
    for (const key of keys) {
      stack.push({ key, descriptor: Object.getOwnPropertyDescriptor(target, key), token });
      const previous = target[key];
      const next = patchObj[key];
      if (typeof previous === "function" && typeof next === "function") {
        const wrapped = function () {
          const args = Array.prototype.slice.call(arguments);
          const self = this;
          const had = Object.prototype.hasOwnProperty.call(self, "_super");
          const saved = self._super;
          self._super = function () {
            return previous.apply(self, arguments.length ? arguments : args);
          };
          try { return next.apply(self, args); }
          finally {
            if (had) self._super = saved;
            else delete self._super;
          }
        };
        Object.defineProperty(target, key,
          { value: wrapped, writable: true, configurable: true, enumerable: true });
      } else {
        Object.defineProperty(target, key,
          { value: next, writable: true, configurable: true, enumerable: true });
      }
    }
    return function unpatchAll() {
      const owned = stack.filter((entry) => entry.token === token).reverse();
      for (const entry of owned) {
        const at = stack.indexOf(entry);
        if (at < 0) continue;
        stack.splice(at, 1);
        applyEntry(target, entry);
      }
    };
  }

  /** Restores the most recent patch layer for a single key on the given target. */
  function unpatch(target, key) {
    if (target == null || (typeof target !== "object" && typeof target !== "function")) return false;
    assertKey(key);
    const stack = history.get(target);
    if (!stack) return false;
    for (let i = stack.length - 1; i >= 0; i--) {
      if (stack[i].key !== key) continue;
      applyEntry(target, stack.splice(i, 1)[0]);
      return true;
    }
    return false;
  }

  const loader = new ModuleLoader();
  const odoo = {
    define: (name, deps, factory) => loader.define(name, deps, factory),
    require: (name) => loader.require(name),
    requireAll: (names) => loader.requireAll(names),
    patch,
    unpatch,
    loader
  };

  window.odoo = odoo;
  if (typeof window.define === "undefined") window.define = odoo.define;
  if (typeof window.require === "undefined") window.require = odoo.require;
  sdk.ModuleLoader = ModuleLoader;
  sdk.loader = loader;
  sdk.define = odoo.define;
  sdk.require = odoo.require;
  sdk.patch = patch;
  sdk.unpatch = unpatch;
  sdk.odoo = odoo;
})();
