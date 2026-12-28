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
      this.context = opt.context || null;
      this.spec = {};
      this.seq = 0;
      this.active = 0;
    }

    setSpec(spec) { this.spec = spec && typeof spec === "object" ? spec : {}; return this; }

    _contextKwargs() {
      if (typeof this.context !== "function") return {};
      const ctx = this.context();
      return ctx && typeof ctx === "object" ? { context: ctx } : {};
    }

    /** Calls the model onchange method; resolves to null when a newer call superseded it. */
    trigger(model, values, fieldName, fieldOnchange) {
      const seq = this.gate && typeof this.gate.next === "function"
        ? this.gate.next("onchange") : ++this.seq;
      const fields = Array.isArray(fieldName) ? fieldName.slice()
        : (typeof fieldName === "string" && fieldName ? [fieldName] : []);
      const spec = fieldOnchange && typeof fieldOnchange === "object" ? fieldOnchange : this.spec;
      const args = [values && typeof values === "object" ? values : {}, fields, spec];
      if (!this.client || typeof this.client.callKw !== "function")
        return Promise.resolve(null);
      return this.client.callKw(model, "onchange", args, this._contextKwargs()).then((data) => {
        const stale = this.gate && typeof this.gate.isCurrent === "function"
          ? !this.gate.isCurrent("onchange", seq) : seq !== this.seq;
        if (stale) return null;
        const result = data && data.result !== undefined ? data.result : data;
        return {
          value: result && result.value && typeof result.value === "object" ? result.value : {},
          warning: result && result.warning ? result.warning : null
        };
      });
    }

    /** Batch variant for a list of new records: onchange_batch(values_list, field_names, fields_spec). */
    triggerBatch(model, valuesList, fieldsSpec, fieldNames) {
      const records = (Array.isArray(valuesList) ? valuesList : [valuesList])
        .map((row) => row && typeof row === "object" ? row : {});
      const fields = Array.isArray(fieldNames) ? fieldNames.slice() : [];
      const spec = fieldsSpec && typeof fieldsSpec === "object" ? fieldsSpec : this.spec;
      return this.client.callKw(model, "onchange_batch", [records, fields, spec], this._contextKwargs())
        .then((data) => {
          const result = data && data.result !== undefined ? data.result : data;
          if (Array.isArray(result)) return result;
          return result && typeof result === "object" ? [result] : [];
        });
    }

    /** JWC-ORM-003: multiple warnings are concatenated into one dialog payload. */
    static mergeWarnings(warnings) {
      const list = (Array.isArray(warnings) ? warnings : [warnings])
        .filter((w) => w && typeof w === "object");
      if (!list.length) return null;
      if (list.length === 1) return list[0];
      const titles = list.map((w) => String(w.title || "")).filter(Boolean);
      const messages = list.map((w) => String(w.message || w.title || "")).filter(Boolean);
      return {
        title: titles.join(" / ") || "Warning",
        message: messages.join("\n"),
        type: list[0].type || "warning"
      };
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
