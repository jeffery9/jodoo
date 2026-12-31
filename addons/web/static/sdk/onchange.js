import { Expression } from "./expr.js";

const sdk = { Expression };

  /** Odoo 20 JWC-ORM-003: canonical onchange call, warning dispatch and stale/error handling. */
  class OnchangeManager {
    constructor(client, options) {
      const opt = options || {};
      this.client = client;
      this.bus = opt.bus || null;
      this.gate = opt.gate || null;
      this.maxDepth = opt.maxDepth || 3;
      this.context = opt.context || null;
      this.notify = typeof opt.notify === "function" ? opt.notify : null;
      this.openWarningDialog = typeof opt.openWarningDialog === "function" ? opt.openWarningDialog : null;
      this.spec = {};
      this.seq = 0;
      this.active = 0;
      this.pending = new Set();
    }

    setSpec(spec) { this.spec = spec && typeof spec === "object" ? spec : {}; return this; }

    _contextKwargs(fields, spec, fieldContext) {
      if (typeof this.context !== "function") return {};
      const ctx = this.context();
      const base = ctx && typeof ctx === "object" ? Object.assign({}, ctx) : {};
      if (Array.isArray(fields) && fields.length === 1) {
        const name = fields[0];
        let extra = fieldContext && typeof fieldContext === "object" ? fieldContext[name] : null;
        if (extra == null && spec && spec[name] && typeof spec[name] === "object")
          extra = spec[name].context;
        if (extra) {
          let parsed = extra;
          if (typeof extra === "string") {
            try { parsed = JSON.parse(extra); }
            catch (e) {
              if (sdk.Expression) {
                try { parsed = sdk.Expression.evaluate(sdk.Expression.parse(extra), {}); }
                catch (bad) { parsed = null; }
              } else parsed = null;
            }
          }
          if (parsed && typeof parsed === "object")
            Object.assign(base, parsed);
        }
      }
      return Object.keys(base).length ? { context: base } : {};
    }

    /** Calls the model onchange method; resolves to null when a newer call superseded it. */
    trigger(model, values, fieldName, fieldOnchange, options) {
      const opt = options || {};
      const seq = this.gate && typeof this.gate.next === "function"
        ? this.gate.next("onchange") : ++this.seq;
      const fields = Array.isArray(fieldName) ? fieldName.slice()
        : (typeof fieldName === "string" && fieldName ? [fieldName] : []);
      const spec = fieldOnchange && typeof fieldOnchange === "object" ? fieldOnchange : this.spec;
      const changes = values && typeof values === "object" ? Object.assign({}, values) : {};
      const resId = opt.resId != null ? opt.resId : opt.recordId;
      const args = [resId ? [resId] : [], changes, fields, spec];
      if (!this.client || typeof this.client.callKw !== "function")
        return Promise.resolve(null);
      return this.client.callKw(model, "onchange", args,
        this._contextKwargs(fields, spec, opt.fieldContext)).then((data) => {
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

    /** Dispatches one warning without concatenation: dialog for type=dialog, otherwise notification. */
    dispatchWarning(warning) {
      if (!warning) return;
      if (this.bus) this.bus.emit("onchange:warning", warning);
      if (warning.type === "dialog") {
        if (this.openWarningDialog)
          this.openWarningDialog({ title: warning.title, message: warning.message });
      } else if (this.notify) {
        this.notify(warning.message, {
          type: "warning", title: warning.title,
          className: warning.className, sticky: warning.sticky
        });
      }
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
      this.dispatchWarning(result.warning);
      return applied;
    }

    /** Runs one onchange cycle for a changed field and returns its result or null. */
    async run(record, fieldName, spec, depth, options) {
      const level = depth || 0;
      if (level >= this.maxDepth || !record || !this.client) return null;
      this.active++;
      const snapshot = record.values();
      try {
        const result = await this.trigger(record.model, record.values(), fieldName, spec,
          Object.assign({}, options, { resId: record.id }));
        if (!result) return null;
        this.apply(record, result, level);
        this.pending.clear();
        return result;
      } catch (e) {
        if (e && e.name === "ConnectionLostError") {
          const fields = Array.isArray(fieldName) ? fieldName : (fieldName ? [fieldName] : []);
          for (const field of fields) this.pending.add(field);
          return null;
        }
        for (const [key, value] of Object.entries(snapshot)) {
          if (record.get(key) !== value) {
            if (typeof record.setSilent === "function") record.setSilent(key, value);
            else record.set(key, value);
          }
        }
        throw e;
      } finally {
        this.active = Math.max(0, this.active - 1);
      }
    }
  }

  sdk.OnchangeManager = OnchangeManager;

export { OnchangeManager };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
