(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};

  function sameValue(a, b) {
    if (a === b) return true;
    if (Array.isArray(a) && Array.isArray(b)) return JSON.stringify(a) === JSON.stringify(b);
    return false;
  }

  /**
   * Two-way field binding between a RecordProxy and a form's DOM controls.
   * DOM input/change updates the record; record.set / setSilent / discard /
   * read notifications write values back into the controls. Disposed on
   * unmount so no stale listener survives a view re-render.
   */
  class FieldBinder {
    constructor(record, fields, options) {
      const opt = options || {};
      this.record = record;
      this.fields = fields || {};
      this.onChange = typeof opt.onChange === "function" ? opt.onChange : null;
      this.root = null;
      this._unsub = null;
      this._onInput = null;
    }

    bind(root) {
      if (!root || !this.record) return this;
      if (this.root === root) {
        this.syncAll();
        return this;
      }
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
      this._unsub = this.record.subscribe((rec, field) => this.sync(field));
      this.syncAll();
      return this;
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
      if (this._unsub) this._unsub();
      this.root = null;
      this._unsub = null;
      this._onInput = null;
      return this;
    }
  }

  runtime.FieldBinder = FieldBinder;
})();
