(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  function normalizeId(value) {
    if (typeof value === "string" && /^\d+$/.test(value.trim())) value = Number(value.trim());
    return typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : null;
  }

  /** Active-record style proxy with dirty tracking and onchange hooks. */
  class RecordProxy {
    constructor(model, data, client) {
      this.model = model;
      this._data = data && typeof data === "object" ? Object.assign({}, data) : {};
      this._changes = Object.create(null);
      this.client = client || null;
      this.onchangeHandlers = [];
      this.triggering = false;
    }

    get id() { return normalizeId(this._changes.id !== undefined ? this._changes.id : this._data.id); }
    get isDirty() { return Object.keys(this._changes).length > 0; }
    get changes() { return Object.assign({}, this._changes); }

    get(field) {
      if (field === "id") return this.id;
      const hasChange = Object.prototype.hasOwnProperty.call(this._changes, field);
      const value = hasChange ? this._changes[field] : this._data[field];
      if (field === "display_name" && (value === undefined || value === null || value === "")) {
        const name = this.get("name");
        return name || "(" + this.model + ", " + (this.id == null ? "new" : this.id) + ")";
      }
      return value;
    }

    set(field, value) {
      const pristine = this._data[field];
      if (pristine === value) delete this._changes[field];
      else this._changes[field] = value;
      if (!this.triggering) {
        this.triggering = true;
        try {
          for (const entry of this.onchangeHandlers)
            if (entry.fields.includes(field)) entry.handler(this);
        } finally { this.triggering = false; }
      }
    }

    registerOnchange(fields, handler) { this.onchangeHandlers.push({ fields: fields, handler: handler }); }
    discard() { this._changes = Object.create(null); }

    async save(context) {
      if (!this.client) throw new Error("Cannot save without an RPC client");
      const id = this.id;
      if (id !== null) {
        if (!this.isDirty) return id;
        await this.client.callKw(this.model, "write", [[id], this.changes], { context: context });
        Object.assign(this._data, this._changes);
        this.discard();
        return id;
      }
      const values = Object.assign({}, this._data, this._changes);
      delete values.id;
      const created = await this.client.callKw(this.model, "create", [values], { context: context });
      this._data.id = created;
      Object.assign(this._data, this._changes);
      this.discard();
      return created;
    }

    async read(fields) {
      if (!this.client || this.id === null) return this;
      const rows = await this.client.searchRead(this.model, [["id", "=", this.id]], fields, "", 1, 0);
      if (rows && rows.records && rows.records.length) {
        Object.assign(this._data, rows.records[0]);
        this.discard();
      }
      return this;
    }

    toRawJSON() {
      const out = {};
      for (const key of new Set(Object.keys(this._data).concat(Object.keys(this._changes))))
        out[key] = this.get(key);
      return out;
    }
  }

  sdk.RecordProxy = RecordProxy;
})();
