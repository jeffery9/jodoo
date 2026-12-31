const sdk = {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);
  const NAME = /^[A-Za-z_][A-Za-z0-9_./-]*$/;
  const SINGLETON = Symbol.for("jodoo.loader.singleton");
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

  /** Classified Odoo module load failure: failed, missing, cycle or unloaded. */
  class ModuleLoadError extends Error {
    constructor(category, moduleName, message) {
      super(message);
      this.name = "ModuleLoadError";
      this.category = category;
      this.moduleName = moduleName;
    }
  }

  /** Odoo-style AMD module registry with deterministic dependency resolution. */
  class ModuleLoader {
    constructor(options) {
      this.modules = new Map();
      this.errors = new Map();
      this.errorCategories = new Map();
      this.addon = options && options.addon ? options.addon : null;
      if (this.addon) assertAddon(this.addon);
      this.dispatchEvent = options && typeof options.dispatchEvent === "function"
        ? options.dispatchEvent : null;
      this[SINGLETON] = true;
      this.require = this.require.bind(this);
      this.requireAsync = this.requireAsync.bind(this);
    }

    _fail(category, name, message) {
      const error = new ModuleLoadError(category, name, message);
      this.errors.set(name, message);
      this.errorCategories.set(name, category);
      return error;
    }

    _dispatchModuleStarted(name, value) {
      const detail = { moduleName: name, module: value };
      if (this.dispatchEvent) { this.dispatchEvent("module-started", detail); return; }
      const host = typeof window !== "undefined" ? window : null;
      if (host && typeof host.dispatchEvent === "function") {
        const event = typeof CustomEvent === "function"
          ? new CustomEvent("module-started", { detail: detail })
          : { type: "module-started", detail: detail };
        host.dispatchEvent(event);
      }
    }

    define(name, deps, factory, lazy) {
      if (typeof deps === "function") { lazy = factory; factory = deps; deps = []; }
      if (typeof name !== "string")
        throw new Error(`Module name should be a string, got: ${String(name)}`);
      assertName(name);
      if (!Array.isArray(deps))
        throw new Error(`Module dependencies should be a list of strings, got: ${String(deps)}`);
      if (typeof factory !== "function")
        throw new Error(`Module factory should be a function, got: ${String(factory)}`);
      if (lazy !== undefined && typeof lazy !== "boolean")
        throw new Error("invalid lazy flag: " + name);
      for (const dep of deps) assertName(dep);
      if (this.modules.size >= MAX_MODULES && !this.modules.has(name))
        throw new Error("module limit exceeded");
      if (this.modules.has(name)) return this;
      this.modules.set(name, {
        name, deps: deps.slice(), factory, lazy: Boolean(lazy),
        state: "registered", exports: undefined, addon: null
      });
      this.errors.delete(name);
      this.errorCategories.delete(name);
      return this;
    }

    /** Registers a module under an explicit addon namespace (addon.module.path). */
    defineInAddon(addon, name, deps, factory) {
      assertAddon(addon);
      if (typeof deps === "function") { factory = deps; deps = []; }
      const full = addon + "." + name;
      this.define(full, deps, factory);
      const record = this.modules.get(full);
      if (record && !record.addon) record.addon = addon;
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
      if (!record) throw this._fail("missing", name, "unknown module: " + name);
      if (record.state === "ready") return record.exports;
      if (record.state === "resolving") throw this._fail("cycle", name, "circular dependency involving " + name);
      if (record.state === "error")
        throw new ModuleLoadError("failed", name, "module load failed: " + name + ": "
          + (this.errors.get(name) || "previous failure"));
      for (const dep of record.deps) {
        const resolved = this.resolveName(dep, record);
        const depRecord = this.modules.get(resolved);
        if (!depRecord) throw this._fail("missing", name, "unknown dependency " + dep + " in " + name);
        if (depRecord.state !== "ready")
          throw this._fail("unloaded", name, "unloaded dependency " + dep + " in " + name);
      }
      record.state = "resolving";
      try {
        const args = record.deps.map((dep) => this.require(this.resolveName(dep, record)));
        const exports = record.deps.length === 0 && record.factory.length === 1
          ? record.factory(this.require)
          : record.factory.apply(null, args);
        record.exports = exports;
        record.state = "ready";
        this.errors.delete(name);
        this.errorCategories.delete(name);
        this._dispatchModuleStarted(name, exports);
        return exports;
      } catch (e) {
        record.state = "registered";
        if (e instanceof ModuleLoadError && e.moduleName === name) throw e;
        throw this._fail("failed", name, e && e.message ? e.message : String(e));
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
        throw this._fail("cycle", name,
          "module depth limit exceeded: " + stack.concat(name).join(" -> "));
      const record = this.modules.get(name);
      if (!record) throw this._fail("missing", name, "unknown module: " + name);
      if (record.state === "ready") return record.exports;
      if (record.state === "resolving" || stack.includes(name))
        throw this._fail("cycle", name,
          "circular dependency involving " + name + ": " + stack.concat(name).join(" -> "));
      if (record.state === "error")
        throw new ModuleLoadError("failed", name, "module load failed: " + name + ": "
          + (this.errors.get(name) || "previous failure"));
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
        this.errorCategories.delete(name);
        this._dispatchModuleStarted(name, exports);
        return exports;
      } catch (e) {
        record.state = "error";
        const message = e && e.message ? e.message : String(e);
        this.errors.set(name, message);
        const category = e instanceof ModuleLoadError && e.category !== "failed"
          ? e.category : "failed";
        this.errorCategories.set(name, category);
        if (category !== "failed" && e instanceof ModuleLoadError) throw e;
        throw new ModuleLoadError("failed", name, "module load failed: " + name + ": " + message);
      }
    }

    /** Removes a module (including a failed one) so it can be redefined and retried. */
    undefine(name) {
      assertName(name);
      this.errors.delete(name);
      this.errorCategories.delete(name);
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

  /** Ordered patch layers and once-recorded original descriptors per target. */
  const history = new WeakMap();
  const originals = new WeakMap();
  const patchTargets = [];
  const patchTargetSet = new WeakSet();

  function isClassPrototype(target) {
    if (!target) return false;
    if (typeof target === "function") return Boolean(target.prototype);
    return Boolean(target.constructor && target.constructor.prototype === target);
  }

  function applyLayer(target, layer) {
    const previous = target[layer.key];
    const next = layer.value;
    let value = next;
    if (typeof previous === "function" && typeof next === "function") {
      value = function () {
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
    }
    Object.defineProperty(target, layer.key, {
      value: value, writable: true, configurable: true,
      enumerable: !isClassPrototype(target)
    });
  }

  /** Restores the original descriptor once, then replays remaining layers in order. */
  function restoreKey(target, key, stack) {
    const recorded = originals.get(target);
    const descriptor = recorded && recorded.get(key);
    if (descriptor) Object.defineProperty(target, key, descriptor);
    else delete target[key];
    for (const layer of stack) if (layer.key === key) applyLayer(target, layer);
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
    if (typeof patchObj === "string")
      throw new Error('Patch "' + patchObj + '": Second argument is not the patch name anymore, it should be the object containing the patched properties');
    if (patchObj == null || typeof patchObj !== "object") throw new Error("invalid patch object");
    if (addon != null) assertAddon(addon);
    const keys = Object.keys(patchObj);
    for (const key of keys) assertKey(key);
    let stack = history.get(target);
    if (!stack) {
      stack = [];
      history.set(target, stack);
      originals.set(target, new Map());
      if (!patchTargetSet.has(target) && patchTargets.length < MAX_PATCH_TARGETS) {
        patchTargetSet.add(target);
        patchTargets.push(target);
      }
    }
    const recorded = originals.get(target);
    const token = {};
    for (const key of keys) {
      if (!recorded.has(key)) recorded.set(key, Object.getOwnPropertyDescriptor(target, key));
      const layer = { key, value: patchObj[key], token, addon: addon || null };
      stack.push(layer);
      applyLayer(target, layer);
    }
    return function unpatchAll() {
      const owned = stack.filter((entry) => entry.token === token).reverse();
      const keysToRestore = new Set();
      for (const entry of owned) {
        const at = stack.indexOf(entry);
        if (at < 0) continue;
        stack.splice(at, 1);
        keysToRestore.add(entry.key);
      }
      for (const key of keysToRestore) restoreKey(target, key, stack);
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
      stack.splice(i, 1);
      restoreKey(target, key, stack);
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
      const keysToRestore = new Set();
      for (let i = stack.length - 1; i >= 0; i--) {
        if (stack[i].addon !== addon) continue;
        keysToRestore.add(stack[i].key);
        stack.splice(i, 1);
        reverted++;
      }
      for (const key of keysToRestore) restoreKey(target, key, stack);
    }
    return reverted;
  }

  /**
   * Installs the single page-lifetime odoo.define / odoo.loader binding.
   * Subsequent initialization attempts reuse the existing loader and binder.
   */
  ModuleLoader.init = function init(host) {
    const scope = host || (typeof window !== "undefined" ? window : null);
    if (!scope) return new ModuleLoader();
    if (scope.odoo && scope.odoo.loader && scope.odoo.loader[SINGLETON] === true)
      return scope.odoo.loader;
    const loader = new ModuleLoader();
    const odoo = {
      define: (name, deps, factory, lazy) => loader.define(name, deps, factory, lazy),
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
      ModuleLoadError,
      loader
    };
    scope.odoo = odoo;
    if (scope === (typeof window !== "undefined" ? window : null)) {
      if (typeof window.define === "undefined") window.define = odoo.define;
      if (typeof window.require === "undefined") window.require = odoo.require;
    }
    return loader;
  };

  const loader = ModuleLoader.init(window);
  const odoo = window.odoo;
  const define = odoo.define;
  const defineAsync = odoo.defineAsync;
  const defineInAddon = odoo.defineInAddon;
  const require = odoo.require;
  const requireAsync = odoo.requireAsync;
  const requireAllAsync = odoo.requireAllAsync;
  const validateManifest = odoo.validateManifest;
  sdk.ModuleLoader = ModuleLoader;
  sdk.ModuleLoadError = ModuleLoadError;
  sdk.loader = loader;
  sdk.define = define;
  sdk.defineAsync = defineAsync;
  sdk.defineInAddon = defineInAddon;
  sdk.require = require;
  sdk.requireAsync = requireAsync;
  sdk.requireAllAsync = requireAllAsync;
  sdk.validateManifest = validateManifest;
  sdk.patch = patch;
  sdk.unpatch = unpatch;
  sdk.unpatchAddon = unpatchAddon;
  sdk.odoo = odoo;

export { ModuleLoader, ModuleLoadError, loader, define, defineAsync,
  defineInAddon, require, requireAsync, requireAllAsync, validateManifest,
  patch, unpatch, unpatchAddon, odoo };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
