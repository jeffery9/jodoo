import * as sdk from "../sdk/index.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  function sameValue(a, b) {
    if (a === b) return true;
    if (Array.isArray(a) && Array.isArray(b)) return JSON.stringify(a) === JSON.stringify(b);
    return false;
  }

  /** Evaluates Odoo expression ASTs against a reactive record proxy. */
  function recordEnv(record, extra) {
    const base = extra || {};
    return new Proxy(base, {
      has(target, prop) {
        if (typeof prop !== "string") return false;
        if (prop in Object.prototype || prop.startsWith("__")) return false;
        if (Object.prototype.hasOwnProperty.call(target, prop)) return true;
        return record && record.get(prop) !== undefined;
      },
      get(target, prop) {
        if (typeof prop !== "string") return undefined;
        if (prop in Object.prototype || prop.startsWith("__")) return undefined;
        if (Object.prototype.hasOwnProperty.call(target, prop)) return target[prop];
        return record ? record.get(prop) : undefined;
      }
    });
  }

  function attrsOf(el) {
    const out = {};
    const attrs = el.attributes;
    if (!attrs) return out;
    if (typeof attrs.length === "number" && typeof attrs.item === "function") {
      for (let i = 0; i < attrs.length; i++) out[attrs.item(i).name] = attrs.item(i).value;
    } else {
      for (const key of Object.keys(attrs)) out[key] = attrs[key];
    }
    return out;
  }

  const BIND_APPLIERS = {
    "data-bind-text": (el, value) => {
      const text = value == null ? "" : String(value);
      if (el.textContent !== text) el.textContent = text;
    },
    "data-bind-visible": (el, value) => el.classList.toggle("is-hidden", !sdk.pyTruthy(value)),
    "data-bind-hidden": (el, value) => el.classList.toggle("is-hidden", sdk.pyTruthy(value)),
    "data-bind-value": (el, value) => {
      const text = value == null ? "" : String(value);
      if (el.value !== text) el.value = text;
    }
  };

  /**
   * Declarative two-way binding: DOM input/change writes the record, while
   * reactive effects automatically track every field and expression read
   * during sync and update controls / [data-bind-*] attributes with no manual
   * render or syncControls orchestration.
   */
  class FieldBinder {
    constructor(record, fields, options) {
      const opt = options || {};
      this.record = record;
      this.fields = fields || {};
      this.onChange = typeof opt.onChange === "function" ? opt.onChange : null;
      this.root = null;
      this._effects = [];
      this._onInput = null;
    }

    effect(fn) {
      const stop = sdk.Reactive.effect(fn);
      this._effects.push(stop);
      return stop;
    }

    bind(root) {
      if (!root || !this.record || !sdk.Reactive) return this;
      if (this.root === root) return this;
      this.dispose();
      this.root = root;
      this._onInput = (e) => {
        const target = e.target;
        const el = target && typeof target.closest === "function"
          ? target.closest("[name]") : (target && target.name ? target : null);
        if (!el || !el.name || el.disabled || !this.root.contains(el)) return;
        const meta = this.fields[el.name] || {};
        const value = runtime.widgets.read(el, meta);
        if (sameValue(this.record.get(el.name), value)) return;
        this.record.set(el.name, value);
        if (this.onChange) this.onChange(el.name, value);
      };
      this.root.addEventListener("input", this._onInput);
      this.root.addEventListener("change", this._onInput);

      // One reactive effect for all fields: re-runs automatically on any read field change.
      this.effect(() => this.syncAll());
      this.bindExpressions();
      return this;
    }

    /** Rebinds after a component replaces its DOM subtree while keeping the same root. */
    rebind(root) {
      this.dispose();
      return this.bind(root);
    }

    bindExpressions() {
      const env = recordEnv(this.record);
      const nodes = this.root.querySelectorAll("*");
      for (const el of nodes) {
        const attrs = attrsOf(el);
        for (const name of Object.keys(BIND_APPLIERS)) {
          const expr = attrs[name];
          if (!expr) continue;
          const ast = sdk.Expression.parse(expr);
          const apply = BIND_APPLIERS[name];
          this.effect(() => apply(el, sdk.Expression.evaluate(ast, env)));
        }
        const attrExpr = attrs["data-bind-attr"];
        if (attrExpr) {
          for (const pair of attrExpr.split(/,\s*(?=[A-Za-z_-]+\s*:)/)) {
            const match = /^\s*([A-Za-z_-]+)\s*:\s*(.+)$/.exec(pair);
            if (!match) continue;
            const ast = sdk.Expression.parse(match[2]);
            const attribute = match[1];
            this.effect(() => {
              const value = sdk.Expression.evaluate(ast, env);
              if (sdk.pyTruthy(value)) el.setAttribute(attribute, String(value === true ? "" : value));
              else el.removeAttribute(attribute);
            });
          }
        }
      }
    }

    sync(field) {
      if (!this.root || !this.record) return this;
      const controls = this.root.querySelectorAll("[name]");
      for (const el of controls) {
        if (!el.name || el.type === "file") continue;
        if (field != null && el.name !== field) continue;
        const meta = this.fields[el.name] || {};
        runtime.widgets.write(el, this.record.get(el.name), meta);
      }
      return this;
    }

    syncAll() { return this.sync(null); }

    dispose() {
      if (this.root && this._onInput) {
        this.root.removeEventListener("input", this._onInput);
        this.root.removeEventListener("change", this._onInput);
      }
      for (const off of this._effects) off();
      this._effects = [];
      this.root = null;
      this._onInput = null;
      return this;
    }
  }

  runtime.FieldBinder = FieldBinder;
  runtime.recordEnv = recordEnv;
export { FieldBinder, recordEnv };
