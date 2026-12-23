(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);

  /** Ordered registry with sequence, force policy and version counter. */
  class RuntimeRegistry {
    constructor(label) {
      this.label = label || "registry";
      this.items = new Map();
      this.sequences = new Map();
      this.order = [];
      this.version = 0;
    }

    add(name, item, options) {
      if (typeof name !== "string" || !name || BLOCKED.has(name) || name.startsWith("__"))
        throw new Error("invalid " + this.label + " entry name: " + name);
      const opt = options || {};
      if (opt.force === false && this.items.has(name)) return this;
      if (!this.items.has(name)) this.order.push(name);
      this.items.set(name, item);
      this.sequences.set(name, Number.isFinite(opt.sequence) ? opt.sequence : 50);
      this.version++;
      return this;
    }

    has(name) { return this.items.has(name); }
    get(name) {
      if (!this.items.has(name)) throw new Error(this.label + " entry not found: " + name);
      return this.items.get(name);
    }
    find(name) { return this.items.get(name) || null; }
    remove(name) {
      if (!this.items.has(name)) return false;
      this.items.delete(name);
      this.sequences.delete(name);
      this.order = this.order.filter((k) => k !== name);
      this.version++;
      return true;
    }
    keys() { return this.getEntries().map((e) => e[0]); }
    getEntries() {
      return this.order.map((key, index) => ({ key, index, sequence: this.sequences.get(key) ?? 50 }))
        .sort((a, b) => a.sequence - b.sequence || a.index - b.index)
        .filter((e) => this.items.has(e.key))
        .map((e) => [e.key, this.items.get(e.key)]);
    }
    clear() { this.items.clear(); this.sequences.clear(); this.order = []; this.version++; }
  }

  runtime.RuntimeRegistry = RuntimeRegistry;
  runtime.componentRegistry = new RuntimeRegistry("component");
  runtime.viewRegistry = new RuntimeRegistry("view");
  runtime.widgetRegistry = new RuntimeRegistry("widget");
  runtime.rendererRegistry = new RuntimeRegistry("renderer");
  runtime.actionRegistry = new RuntimeRegistry("action");
  runtime.viewWidgetRegistry = new RuntimeRegistry("viewWidget");
  runtime.errorHandlerRegistry = new RuntimeRegistry("errorHandler");
  runtime.formatterRegistry = new RuntimeRegistry("formatter");
})();
