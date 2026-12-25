(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);
  const NAME = /^[A-Za-z_][A-Za-z0-9_./-]*$/;
  const MAX_MODULES = 2048;
  const MAX_DEPTH = 32;
  const MAX_PATCH_TARGETS = 1024;

  function assertName(name) {
    if (typeof name !== "string" || !NAME.test(name) || name.startsWith("__") || BLOCKED.has(name))
      throw new Error("invalid module name: " + name);
  }

  function assertKey(key) {
    if (typeof key !== "string" || !key || BLOCKED.has(key) || key.startsWith("__"))
      throw new Error("invalid patch key: " + key);
  }

  function assertAddon(addon) {
    if (typeof addon !== "string" || !/^[a-z][a-z0-9_]*$/.test(addon))
      throw new Error("invalid addon name: " + addon);
  }

  /** Odoo-style AMD module registry with deterministic dependency resolution. */
  class ModuleLoader {
    constructor(options) {
      this.modules = new Map();
      this.errors = new Map();
      this.addon = options && options.addon ? options.addon : null;
      if (this.addon) assertAddon(this.addon);
      this.require = this.require.bind(this);
      this.requireAsync = this.requireAsync.bind(this);
    }

    define(name, deps, factory) {
      if (typeof deps === "function") { factory = deps; deps = []; }
      assertName(name);
      if (!Array.isArray(deps) || typeof factory !== "function")
        throw new Error("invalid module definition: " + name);
      for (const dep of deps) assertName(dep);
      if (this.modules.size >= MAX_MODULES)
        throw new Error("module limit exceeded");
      if (this.modules.has(name)) throw new Error("module already defined: " + name);
      this.modules.set(name, { name, deps: deps.slice(), factory, state: "registered", exports: undefined, addon: null });
      this.errors.delete(name);
      return this;
    }

    /** Registers a module under an explicit addon namespace (addon.module.path). */
    defineInAddon(addon, name, deps, factory) {
      assertAddon(addon);
      if (typeof deps === "function") { factory = deps; deps = []; }
      const full = addon + "." + name;
      this.define(full, deps, factory);
      this.modules.get(full).addon = addon;
      return this;
    }

    /** Registers an async-resolution module and resolves it in one step. */
    defineAsync(name, deps, factory, addon) {
      if (addon) {
        assertAddon(addon);
        return Promise.resolve().then(() => {
          this.defineInAddon(addon, name, deps, factory);
          return this.requireAsync(addon + "." + name);
        });
      }
      return Promise.resolve().then(() => {
        this.define(name, deps, factory);
        return this.requireAsync(name);
      });
    }

    has(name) { return this.modules.has(name); }
    names() { return Array.from(this.modules.keys()); }
    addonOf(name) {
      const record = this.modules.get(name);
      return record ? record.addon : null;
    }

    /** Resolves a dependency against the namespace of its importer and its addon. */
    resolveName(name, context) {
      if (this.modules.has(name)) return name;
      const record = context && typeof context === "object" ? context : null;
      const addon = record ? record.addon : (typeof context === "string" ? context : null);
      const owner = record ? record.name : null;
      if (owner && owner.includes(".")) {
        const scoped = owner.slice(0, owner.lastIndexOf(".") + 1) + name;
        if (this.modules.has(scoped)) return scoped;
      }
      if (addon) {
        const scoped = addon + "." + name;
        if (this.modules.has(scoped)) return scoped;
      }
      return name;
    }

    require(name) {
      assertName(name);
      const record = this.modules.get(name);
      if (!record) throw new Error("unknown module: " + name);
      if (record.state === "ready") return record.exports;
      if (record.state === "resolving") throw new Error("circular dependency involving " + name);
      record.state = "resolving";
      try {
        const args = record.deps.map((dep) => this.require(this.resolveName(dep, record)));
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

    /**
     * Resolves a module and its transitive dependencies asynchronously, with
     * bounded depth, per-module error isolation and deterministic diagnostics.
     */
    async requireAsync(name) {
      assertName(name);
      return this._resolve(name, []);
    }

    async requireAllAsync(names) {
      const out = [];
      for (const name of names || []) out.push(await this.requireAsync(name));
      return out;
    }

    async _resolve(name, stack) {
      if (stack.length >= MAX_DEPTH)
        throw new Error("module depth limit exceeded: " + stack.concat(name).join(" -> "));
      const record = this.modules.get(name);
      if (!record) throw new Error("unknown module: " + name);
      if (record.state === "ready") return record.exports;
      if (record.state === "resolving" || stack.includes(name))
        throw new Error("circular dependency involving " + name + ": " + stack.concat(name).join(" -> "));
      if (record.state === "error")
        throw new Error("module load failed: " + name + ": " + (this.errors.get(name) || "previous failure"));
      record.state = "resolving";
      const nextStack = stack.concat(name);
      try {
        const args = [];
        for (const dep of record.deps) {
          const resolved = this.resolveName(dep, record);
          args.push(await this._resolve(resolved, nextStack));
        }
        const exports = record.deps.length === 0 && record.factory.length === 1
          ? record.factory(this.require)
          : await record.factory.apply(null, args);
        record.exports = exports;
        record.state = "ready";
        this.errors.delete(name);
        return exports;
      } catch (e) {
        record.state = "error";
        this.errors.set(name, e && e.message ? e.message : String(e));
        throw new Error("module load failed: " + name + ": "
          + (e && e.message ? e.message : String(e)));
      }
    }

    /** Removes a module (including a failed one) so it can be redefined and retried. */
    undefine(name) {
      assertName(name);
      this.errors.delete(name);
      return this.modules.delete(name);
    }

    /** Reports duplicate, unknown and cyclic dependencies with module names. */
    diagnostics() {
      const errors = [];
      const seen = new Set();
      for (const record of this.modules.values()) {
        if (seen.has(record.name)) errors.push("duplicate module: " + record.name);
        seen.add(record.name);
        for (const dep of record.deps) {
          const resolved = this.resolveName(dep, record);
          if (!this.modules.has(resolved))
            errors.push("unknown dependency " + dep + " in " + record.name);
        }
      }
      const state = new Map();
      const path = [];
      const visit = (name) => {
        if (state.get(name) === 2) return;
        if (state.get(name) === 1) {
          errors.push("circular dependency involving " + name + ": "
            + path.slice(path.indexOf(name)).concat(name).join(" -> "));
          return;
        }
        state.set(name, 1);
        path.push(name);
        const record = this.modules.get(name);
        if (record) {
          for (const dep of record.deps) {
            const resolved = this.resolveName(dep, record);
            if (this.modules.has(resolved)) visit(resolved);
          }
        }
        path.pop();
        state.set(name, 2);
      };
      for (const name of this.modules.keys()) visit(name);
      return errors;
    }

    validateGraph() {
      const errors = this.diagnostics();
      if (errors.length) throw new Error("module graph invalid: " + errors.join("; "));
      return true;
    }

    /**
     * Validates a declared module manifest and returns its deterministic
     * addon-scoped names and topological order.
     */
    static validateManifest(manifest) {
      if (!manifest || typeof manifest !== "object")
        throw new Error("invalid module manifest");
      const addon = manifest.addon;
      if (addon) assertAddon(addon);
      if (!Array.isArray(manifest.modules)) throw new Error("invalid module manifest");
      const probe = new ModuleLoader();
      const seen = new Set();
      for (const entry of manifest.modules) {
        if (!entry || typeof entry !== "object") throw new Error("invalid module entry");
        const name = addon ? addon + "." + entry.name : entry.name;
        if (typeof entry.name !== "string")
          throw new Error("invalid module name: " + entry.name);
        if (seen.has(name)) throw new Error("duplicate module: " + name);
        seen.add(name);
        probe.define(name, [], function () { return name; });
        if (addon) probe.modules.get(name).addon = addon;
      }
      for (const entry of manifest.modules) {
        const name = addon ? addon + "." + entry.name : entry.name;
        const record = probe.modules.get(name);
        record.deps = (entry.deps || []).map((dep) => probe.resolveName(dep, record));
      }
      probe.validateGraph();
      const order = [];
      const visited = new Set();
      const visit = (name) => {
        if (visited.has(name)) return;
        visited.add(name);
        const record = probe.modules.get(name);
        for (const dep of record.deps) visit(dep);
        order.push(name);
      };
      for (const name of probe.names()) visit(name);
      return {
        addon: addon || null,
        modules: probe.names().map((name) => ({
          name, deps: probe.modules.get(name).deps.slice()
        })),
        order
      };
    }
  }

  /** LIFO stack of patch descriptors, kept per target so layered patches revert correctly. */
  const history = new WeakMap();
  const patchTargets = [];

  function applyEntry(target, entry) {
    if (entry.descriptor) Object.defineProperty(target, entry.key, entry.descriptor);
    else delete target[entry.key];
  }

  /**
   * Applies an Odoo-style ordered patch to an object or prototype.
   * Overridden functions delegate to the previous layer through this._super.
   * Returns a function that reverts all keys applied by this call.
   * An optional addon tag enables deterministic teardown via unpatchAddon.
   */
  function patch(target, patchObj, addon) {
    if (target == null || (typeof target !== "object" && typeof target !== "function"))
      throw new Error("invalid patch target");
    if (!Object.isExtensible(target)) throw new Error("cannot patch non-extensible target");
    if (patchObj == null || typeof patchObj !== "object") throw new Error("invalid patch object");
    if (addon != null) assertAddon(addon);
    const keys = Object.keys(patchObj);
    for (const key of keys) assertKey(key);
    let stack = history.get(target);
    if (!stack) {
      stack = [];
      history.set(target, stack);
      if (patchTargets.length < MAX_PATCH_TARGETS) patchTargets.push(target);
    }
    const token = {};
    for (const key of keys) {
      stack.push({ key, descriptor: Object.getOwnPropertyDescriptor(target, key), token, addon: addon || null });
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

  /** Reverts every patch layer owned by an addon in deterministic reverse order. */
  function unpatchAddon(addon) {
    assertAddon(addon);
    let reverted = 0;
    for (const target of patchTargets) {
      const stack = history.get(target);
      if (!stack) continue;
      for (let i = stack.length - 1; i >= 0; i--) {
        if (stack[i].addon !== addon) continue;
        applyEntry(target, stack.splice(i, 1)[0]);
        reverted++;
      }
    }
    return reverted;
  }

  const loader = new ModuleLoader();
  const odoo = {
    define: (name, deps, factory) => loader.define(name, deps, factory),
    defineAsync: (name, deps, factory, addon) => loader.defineAsync(name, deps, factory, addon),
    defineInAddon: (addon, name, deps, factory) => loader.defineInAddon(addon, name, deps, factory),
    require: (name) => loader.require(name),
    requireAsync: (name) => loader.requireAsync(name),
    requireAll: (names) => loader.requireAll(names),
    requireAllAsync: (names) => loader.requireAllAsync(names),
    validateManifest: ModuleLoader.validateManifest,
    patch,
    unpatch,
    unpatchAddon,
    loader
  };

  window.odoo = odoo;
  if (typeof window.define === "undefined") window.define = odoo.define;
  if (typeof window.require === "undefined") window.require = odoo.require;
  sdk.ModuleLoader = ModuleLoader;
  sdk.loader = loader;
  sdk.define = odoo.define;
  sdk.defineAsync = odoo.defineAsync;
  sdk.defineInAddon = odoo.defineInAddon;
  sdk.require = odoo.require;
  sdk.requireAsync = odoo.requireAsync;
  sdk.requireAllAsync = odoo.requireAllAsync;
  sdk.validateManifest = odoo.validateManifest;
  sdk.patch = patch;
  sdk.unpatch = unpatch;
  sdk.unpatchAddon = unpatchAddon;
  sdk.odoo = odoo;
})();
