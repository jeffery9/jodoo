import { Reactive } from "./reactive.js";

const sdk = { Reactive };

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

  /** Registry or template changes clear derived caches such as label maps. */
  function invalidateDerivedCaches() {
    invalidateAllLabels();
    return true;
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

  /** Batch display_name cache (web_read) for relational fields and list display values. */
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
      const result = await this.client.callKw(model, "web_read",
        [missing, { fields: { display_name: {} } }],
        { specification: { fields: { display_name: {} } } });
      const rows = Array.isArray(result) ? result
        : (result && Array.isArray(result.records) ? result.records : []);
      let bucket = this.cache.get(model);
      if (!bucket) { bucket = new Map(); this.cache.set(model, bucket); }
      for (const row of rows) {
        const id = Array.isArray(row) ? Number(row[0]) : Number(row.id);
        const name = Array.isArray(row) ? row[1]
          : (row.display_name !== undefined && row.display_name !== null
            ? row.display_name : (row.name !== undefined ? row.name : "#" + id));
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

  function normalizeSaved(result) {
    if (Array.isArray(result)) return result;
    if (result && typeof result === "object") return [result];
    return [];
  }

  function normalizePairs(result) {
    const rows = Array.isArray(result) ? result
      : (result && Array.isArray(result.records) ? result.records : []);
    const pairs = [];
    for (const row of rows) {
      if (Array.isArray(row)) {
        pairs.push([Number(row[0]), String(row[1] == null ? "#" + row[0] : row[1])]);
      } else if (row && typeof row === "object") {
        const id = Number(row.id != null ? row.id : row[0]);
        const label = row.display_name != null ? row.display_name
          : (row.name != null ? row.name : "#" + id);
        if (Number.isSafeInteger(id) && id > 0) pairs.push([id, String(label)]);
      }
    }
    return pairs;
  }

  /** JWC-ORM-001/002: typed ORM surface over call_kw with merged context. */
  class ORMManager {
    constructor(client, options) {
      const opts = options || {};
      this.client = client;
      this.context = opts.context || (() => ({}));
    }

    _context(kwargs) {
      const base = typeof this.context === "function" ? (this.context() || {}) : (this.context || {});
      const extra = kwargs && kwargs.context && typeof kwargs.context === "object" ? kwargs.context : {};
      return Object.assign({}, base, extra);
    }

    call(model, method, args, kwargs) {
      const kw = Object.assign({}, kwargs || {});
      kw.context = this._context(kwargs);
      const callArgs = Array.isArray(args) ? args : (args === undefined ? [] : [args]);
      if (this.client && typeof this.client.callKw === "function")
        return this.client.callKw(model, method, callArgs, kw);
      if (this.client && typeof this.client.request === "function") {
        return this.client.request(
          "/web/dataset/call_kw/" + encodeURIComponent(String(model || "")) + "/"
            + encodeURIComponent(String(method || "")),
          { model: model, method: method, args: callArgs, kwargs: kw, uid: this.client.uid }, "POST");
      }
      return Promise.reject(new Error("ORM requires an RPC client"));
    }

    create(model, records) {
      return this.call(model, "create", [records], {});
    }

    read(model, ids, fields) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      if (!list.length) return Promise.resolve([]);
      return this.call(model, "read", [list, Array.isArray(fields) ? fields : []], {});
    }

    write(model, ids, data) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      if (!list.length) return Promise.resolve(true);
      return this.call(model, "write", [list, data || {}], {});
    }

    unlink(model, ids) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      if (!list.length) return Promise.resolve(true);
      return this.call(model, "unlink", [list], {});
    }

    webUnlink(model, ids) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      if (!list.length) return Promise.resolve(true);
      return this.call(model, "web_unlink", [list], {});
    }

    webSave(model, ids, data, spec) {
      const specification = spec && typeof spec === "object" ? spec : {};
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      const payload = Object.assign({}, data || {});
      if (list.length && list[0] != null) payload.id = list[0];
      return this.call(model, "web_save", [[payload], specification], { specification: specification })
        .then(normalizeSaved);
    }

    webSaveMulti(model, ids, dataList, spec) {
      const specification = spec && typeof spec === "object" ? spec : {};
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      const payloads = (Array.isArray(dataList) ? dataList : []).map((data, index) => {
        const row = Object.assign({}, data || {});
        if (list[index] != null) row.id = list[index];
        return row;
      });
      return this.call(model, "web_save", [payloads, specification], { specification: specification })
        .then(normalizeSaved);
    }

    webRead(model, ids, spec) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      if (!list.length) return Promise.resolve([]);
      const specification = spec && typeof spec === "object" ? spec : {};
      return this.call(model, "web_read", [list, specification], { specification: specification })
        .then((result) => Array.isArray(result) ? result : []);
    }

    webSearchRead(model, domain, kwargs) {
      const kw = Object.assign({}, kwargs || {});
      return this.call(model, "web_search_read", [Array.isArray(domain) ? domain : []], kw)
        .then((result) => {
          if (Array.isArray(result)) return { records: result, length: result.length };
          const records = result && Array.isArray(result.records) ? result.records : [];
          const length = result && result.length !== undefined ? Number(result.length) : records.length;
          return { records: records, length: Number.isFinite(length) ? length : records.length };
        });
    }

    webReadGroup(model, domain, groupby, aggregates, kwargs) {
      const groupList = Array.isArray(groupby) ? groupby : (groupby == null ? [] : [groupby]);
      const aggList = Array.isArray(aggregates) ? aggregates : (aggregates == null ? [] : [aggregates]);
      return this.call(model, "web_read_group",
        [Array.isArray(domain) ? domain : [], groupList, aggList], kwargs || {})
        .then((result) => {
          const groups = result && Array.isArray(result.groups) ? result.groups
            : (Array.isArray(result) ? result : []);
          const length = result && result.length !== undefined ? Number(result.length) : groups.length;
          return { groups: groups, length: Number.isFinite(length) ? length : groups.length };
        });
    }

    nameCreate(model, name) {
      return this.call(model, "name_create", [name], {}).then((result) => {
        if (Array.isArray(result)) return [Number(result[0]), String(result[1] == null ? "" : result[1])];
        if (result && typeof result === "object")
          return [Number(result.id), String(result.display_name != null ? result.display_name : result.name)];
        return [Number(result), String(name)];
      });
    }

    nameSearch(model, name, domain, operator, limit) {
      const max = limit === undefined || limit === null ? 100 : limit;
      return this.call(model, "name_search",
        [name == null ? "" : String(name), Array.isArray(domain) ? domain : [], max, operator || "ilike"], {})
        .then(normalizePairs);
    }
  }

  sdk.ORMManager = ORMManager;
  sdk.DisplayNames = DisplayNames;
  sdk.invalidateDerivedCaches = invalidateDerivedCaches;
  sdk.RecordProxy = RecordProxy;

export { ORMManager, DisplayNames, invalidateDerivedCaches, RecordProxy };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
