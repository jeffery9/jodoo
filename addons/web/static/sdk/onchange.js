(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  /** Coordinates server-side onchange calls, stale-response protection and field diffs. */
  class OnchangeManager {
    constructor(client, options) {
      const opt = options || {};
      this.client = client;
      this.bus = opt.bus || null;
      this.gate = opt.gate || null;
      this.maxDepth = opt.maxDepth || 3;
      this.spec = {};
      this.seq = 0;
      this.active = 0;
    }

    setSpec(spec) { this.spec = spec && typeof spec === "object" ? spec : {}; return this; }

    /** Calls the dataset onchange endpoint; resolves to null when a newer call superseded it. */
    trigger(model, values, fieldName, fieldOnchange) {
      const seq = this.gate && typeof this.gate.next === "function"
        ? this.gate.next("onchange") : ++this.seq;
      const payload = {
        model: model,
        values: values && typeof values === "object" ? values : {},
        field_name: fieldName || "",
        field_onchange: fieldOnchange && typeof fieldOnchange === "object"
          ? fieldOnchange : this.spec,
        uid: this.client && this.client.uid ? this.client.uid : 1
      };
      return this.client.request("/web/dataset/onchange", payload, "POST").then((data) => {
        const stale = this.gate && typeof this.gate.isCurrent === "function"
          ? !this.gate.isCurrent("onchange", seq) : seq !== this.seq;
        if (stale) return null;
        const result = data && data.result ? data.result : data;
        return {
          value: result && result.value && typeof result.value === "object" ? result.value : {},
          warning: result && result.warning ? result.warning : null
        };
      });
    }

    /** Applies computed field values silently so server diffs never recurse. */
    apply(record, result, depth) {
      const applied = [];
      if (!record || !result || !result.value || (depth || 0) >= this.maxDepth) return applied;
      for (const field of Object.keys(result.value)) {
        const next = result.value[field];
        if (record.get(field) === next) continue;
        if (typeof record.setSilent === "function") record.setSilent(field, next);
        else record.set(field, next);
        applied.push(field);
      }
      if (result.warning && this.bus) this.bus.emit("onchange:warning", result.warning);
      return applied;
    }

    /** Runs one onchange cycle for a changed field and returns its result or null. */
    async run(record, fieldName, spec, depth) {
      const level = depth || 0;
      if (level >= this.maxDepth || !record || !this.client) return null;
      this.active++;
      try {
        const result = await this.trigger(record.model, record.values(), fieldName, spec);
        if (!result) return null;
        this.apply(record, result, level);
        return result;
      } finally {
        this.active = Math.max(0, this.active - 1);
      }
    }
  }

  sdk.OnchangeManager = OnchangeManager;
})();
