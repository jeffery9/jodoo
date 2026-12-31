const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /**
   * Minimal observable store: the composition primitive for shell and view state.
   * Stores never reach into the DOM; components subscribe to them explicitly.
   */
  class Store {
    constructor(initial) {
      const values = Object.assign(Object.create(null), initial || {});
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      this.data = reactive && typeof reactive.reactive === "function"
        ? reactive.reactive(values) : values;
      this.listeners = new Set();
      this._keys = new Map();
    }

    _key(key) {
      let k = this._keys.get(key);
      if (!k) {
        const reactive = window.jodooSDK && window.jodooSDK.Reactive;
        k = reactive ? reactive.key(key) : null;
        this._keys.set(key, k);
      }
      return k;
    }

    get(key) {
      if (key === undefined) {
        for (const name of Object.keys(this.data)) this._track(name);
        return this.data;
      }
      this._track(key);
      return this.data[key];
    }

    _track(key) {
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      if (reactive && this._key(key)) reactive.track(this._key(key));
    }

    _trigger(key) {
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      if (reactive && this._key(key)) reactive.trigger(this._key(key));
    }

    set(key, value) {
      if (this.data[key] === value) return this;
      this.data[key] = value;
      this._trigger(key);
      this.emit((patch) => { patch[key] = value; return patch; });
      return this;
    }

    patch(values) {
      const changed = Object.create(null);
      for (const [key, value] of Object.entries(values || {})) {
        if (this.data[key] === value) continue;
        this.data[key] = value;
        changed[key] = value;
        this._trigger(key);
      }
      if (Object.keys(changed).length) this.emit(() => changed);
      return this;
    }

    subscribe(listener) {
      if (typeof listener !== "function") return () => {};
      this.listeners.add(listener);
      return () => this.listeners.delete(listener);
    }

    emit(buildPatch) {
      const patch = typeof buildPatch === "function" ? buildPatch(Object.create(null)) : buildPatch;
      for (const listener of Array.from(this.listeners)) listener(patch, this.data);
      return this;
    }

    /** Composes stores into one read facade with fan-in subscriptions. */
    static compose(...sources) {
      return new ComposedStore(sources.filter(Boolean));
    }
  }

  /** Read-only composite of ordered stores; earlier sources win on key lookup. */
  class ComposedStore {
    constructor(sources) {
      this.sources = sources;
      this.unsubscribes = [];
    }

    get(key) {
      if (key === undefined) return this.snapshot();
      for (const source of this.sources) {
        const value = source.get(key);
        if (value !== undefined) return value;
      }
      return undefined;
    }

    snapshot() {
      const merged = Object.create(null);
      for (let i = this.sources.length - 1; i >= 0; i--)
        Object.assign(merged, this.sources[i].get());
      return merged;
    }

    subscribe(listener) {
      if (typeof listener !== "function") return () => {};
      for (const source of this.sources) this.unsubscribes.push(source.subscribe(listener));
      return () => {
        for (const off of this.unsubscribes) off();
        this.unsubscribes = [];
      };
    }

    dispose() {
      for (const off of this.unsubscribes) off();
      this.unsubscribes = [];
      this.sources = [];
      return this;
    }
  }

  /** Per-view isolated state: record mutations never touch another view's store. */
  class ViewStore extends Store {
    constructor(initial) {
      super(Object.assign({
        records: [], total: 0, expandedGroups: new Set(), calendarMonth: null
      }, initial || {}));
    }
  }

  /**
   * Single async generation authority shared by view loads, view builders and
   * onchange requests. Each scope has its own monotonic token sequence.
   */
  class AsyncGate {
    constructor() {
      this.counters = Object.create(null);
    }

    next(scope) {
      const key = scope || "default";
      this.counters[key] = (this.counters[key] || 0) + 1;
      return this.counters[key];
    }

    current(scope) {
      return this.counters[scope || "default"] || 0;
    }

    isCurrent(scope, token) {
      return token === this.current(scope);
    }

    reset(scope) {
      if (scope) delete this.counters[scope];
      else this.counters = Object.create(null);
      return this;
    }
  }

  runtime.Store = Store;
  runtime.ComposedStore = ComposedStore;
  runtime.ViewStore = ViewStore;
  runtime.AsyncGate = AsyncGate;
export { Store, ComposedStore, ViewStore, AsyncGate };
