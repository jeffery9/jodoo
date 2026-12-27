(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  function normalizeId(value) {
    if (typeof value === "string" && /^\d+$/.test(value.trim())) value = Number(value.trim());
    return typeof value === "number" && Number.isSafeInteger(value) && value > 0 ? value : null;
  }

  const nameKeys = new Map();
  const nameCaches = new Set();

  function labelKey(model, id) {
    if (!sdk.Reactive) return null;
    const normalized = normalizeId(id);
    if (normalized === null) return null;
    const modelKey = String(model || "");
    let bucket = nameKeys.get(modelKey);
    if (!bucket) { bucket = new Map(); nameKeys.set(modelKey, bucket); }
    let key = bucket.get(normalized);
    if (!key) { key = sdk.Reactive.key("display_name"); bucket.set(normalized, key); }
    return key;
  }

  function triggerLabel(model, id) {
    const key = labelKey(model, id);
    if (key && sdk.Reactive) sdk.Reactive.trigger(key);
  }

  function invalidateLabels(model, id) {
    const modelKey = String(model || "");
    const hasId = id !== undefined && id !== null;
    const normalized = hasId ? normalizeId(id) : null;
    for (const names of Array.from(nameCaches)) {
      if (!names || !names.cache) continue;
      if (hasId) {
        const bucket = names.cache.get(modelKey);
        if (bucket) {
          if (normalized !== null) bucket.delete(normalized);
          bucket.delete(id);
        }
      } else {
        names.cache.delete(modelKey);
      }
    }
    if (!sdk.Reactive) return;
    if (hasId) {
      triggerLabel(modelKey, normalized);
      return;
    }
    const bucket = nameKeys.get(modelKey);
    if (bucket) for (const key of bucket.values()) sdk.Reactive.trigger(key);
  }

  function invalidateAllLabels() {
    for (const names of Array.from(nameCaches))
      if (names && names.cache) names.cache.clear();
    if (!sdk.Reactive) return;
    for (const bucket of nameKeys.values())
      for (const key of bucket.values()) sdk.Reactive.trigger(key);
  }

  /** Active-record style proxy with dirty tracking and onchange hooks. */
  class RecordProxy {
    constructor(model, data, client, fields) {
      this.model = model;
      this._data = data && typeof data === "object" ? Object.assign({}, data) : {};
      this._changes = Object.create(null);
      this.client = client || null;
      this.fields = fields && typeof fields === "object" ? fields : {};
      this.onchangeHandlers = [];
      this.observers = new Set();
      this._keys = new Map();
      this.triggering = false;
    }

    get id() { return normalizeId(this._changes.id !== undefined ? this._changes.id : this._data.id); }
    get isDirty() { return Object.keys(this._changes).length > 0; }
    get changes() { return Object.assign({}, this._changes); }
    values() { return Object.assign({}, this._data, this._changes); }

    get(field) {
      const reactive = sdk.Reactive;
      if (reactive) reactive.track(this._key(field));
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
            if (entry.fields.includes(field)) entry.handler(this, field);
        } finally { this.triggering = false; }
      }
      this.notify(field);
      if (sdk.Reactive) sdk.Reactive.trigger(this._key(field));
      invalidateLabels(this.model, this.id);
    }

    /** Applies a server-computed value without dispatching reactive onchange hooks. */
    setSilent(field, value) {
      const pristine = this._data[field];
      if (pristine === value) delete this._changes[field];
      else this._changes[field] = value;
      this.notify(field);
      if (sdk.Reactive) sdk.Reactive.trigger(this._key(field));
      invalidateLabels(this.model, this.id);
    }

    _key(field) {
      let k = this._keys.get(field);
      if (!k) {
        k = sdk.Reactive ? sdk.Reactive.key(field) : null;
        this._keys.set(field, k);
      }
      return k;
    }

    _invalidate() {
      if (sdk.Reactive) for (const k of this._keys.values()) sdk.Reactive.trigger(k);
      invalidateLabels(this.model, this.id);
    }

    /** View-level change subscription; fires for both user edits and server diffs. */
    subscribe(listener) {
      if (typeof listener !== "function") return () => {};
      this.observers.add(listener);
      return () => this.observers.delete(listener);
    }

    notify(field) {
      for (const listener of Array.from(this.observers)) listener(this, field);
    }

    registerOnchange(fields, handler) { this.onchangeHandlers.push({ fields: fields, handler: handler }); }
    discard() {
      this._changes = Object.create(null);
      this.notify(null);
      this._invalidate();
    }

    computedFields() {
      return Object.keys(this.fields).filter((f) => {
        const meta = this.fields[f] || {};
        return meta.compute && !meta.inverse;
      });
    }

    async save(context) {
      if (!this.client) throw new Error("Cannot save without an RPC client");
      const computed = new Set(this.computedFields());
      const changes = Object.assign({}, this._changes);
      for (const f of computed) delete changes[f];
      const id = this.id;
      if (id !== null) {
        if (!Object.keys(changes).length) return id;
        await this.client.callKw(this.model, "write", [[id], changes], { context: context });
        Object.assign(this._data, this._changes);
        this.discard();
        await this.refreshComputed();
        return id;
      }
      const values = Object.assign({}, this._data, this._changes);
      delete values.id;
      for (const f of computed) delete values[f];
      const created = await this.client.callKw(this.model, "create", [values], { context: context });
      this._data.id = created;
      Object.assign(this._data, this._changes);
      this.discard();
      await this.refreshComputed();
      return created;
    }

    /** Reads backend-computed values back after a save so the form never displays stale previews. */
    async refreshComputed() {
      const computed = this.computedFields();
      if (!computed.length || !this.client || typeof this.client.searchRead !== "function") return this;
      return this.read(computed);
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

  /** Batch name_get cache for relational fields and list display values. */
  class DisplayNames {
    constructor(client) {
      this.client = client || null;
      this.cache = new Map();
      nameCaches.add(this);
    }

    clear(model) {
      if (model) this.cache.delete(model);
      else this.cache.clear();
      if (model) invalidateLabels(model);
      else invalidateAllLabels();
      return this;
    }

    invalidate(model, id) {
      if (id === undefined || id === null) return this.clear(model);
      const bucket = this.cache.get(model);
      if (bucket) {
        bucket.delete(id);
        const normalized = normalizeId(id);
        if (normalized !== null) bucket.delete(normalized);
      }
      invalidateLabels(model, id);
      return this;
    }

    get(model, id) {
      const key = labelKey(model, id);
      if (key && sdk.Reactive) sdk.Reactive.track(key);
      const bucket = this.cache.get(model);
      return bucket && bucket.has(id) ? bucket.get(id) : null;
    }

    async load(model, ids) {
      const unique = Array.from(new Set((ids || [])
        .map((v) => typeof v === "number" ? v : Number(v))
        .filter((n) => Number.isSafeInteger(n) && n > 0)));
      if (!unique.length || !this.client) return this;
      const missing = unique.filter((id) => this.get(model, id) === null);
      if (!missing.length) return this;
      const result = await this.client.callKw(model, "name_get", [missing]);
      const rows = Array.isArray(result) ? result
        : (result && Array.isArray(result.records) ? result.records : []);
      let bucket = this.cache.get(model);
      if (!bucket) { bucket = new Map(); this.cache.set(model, bucket); }
      for (const row of rows) {
        const id = Array.isArray(row) ? Number(row[0]) : Number(row.id);
        const name = Array.isArray(row) ? row[1] : (row.display_name || row.name);
        if (Number.isSafeInteger(id) && id > 0) bucket.set(id, String(name == null ? "#" + id : name));
      }
      for (const id of missing) if (!bucket.has(id)) bucket.set(id, "#" + id);
      for (const id of missing) triggerLabel(model, id);
      return this;
    }

    format(model, value, meta) {
      const m = meta || {};
      if (value === null || value === undefined || value === "") return "";
      if (m.type === "selection") {
        const options = (m.selection || []).map((s) =>
          Array.isArray(s) ? [s[0], s[1] || s[0]] : [s, s]);
        const found = options.find(([code]) => String(code) === String(value));
        return found ? String(found[1]) : String(value);
      }
      if (m.type === "boolean") return value === true || value === "true" || value === 1 ? "Yes" : "No";
      if (m.type === "many2one") {
        const id = typeof value === "number" ? value : Number(value);
        if (Number.isSafeInteger(id) && id > 0) return this.get(m.comodel || model, id) || "#" + id;
        return typeof value === "string" ? value : String(value);
      }
      return String(value);
    }
  }

  sdk.DisplayNames = DisplayNames;
  sdk.RecordProxy = RecordProxy;
})();
