import { Reactive } from "./reactive.js";
import { Domain } from "./domain.js";
import { UPDATE_METHODS } from "./rpc.js";

const sdk = { Reactive, Domain, UPDATE_METHODS };

  /** Odoo 20 name_service sentinel for inaccessible or missing record ids. */
  const ERROR_INACCESSIBLE_OR_MISSING = Object.freeze({
    toString() { return "ERROR_INACCESSIBLE_OR_MISSING"; }
  });
  const x2ManyCommands = Object.freeze({
    CREATE: 0, UPDATE: 1, DELETE: 2, UNLINK: 3, LINK: 4, CLEAR: 5, SET: 6
  });

  /** Odoo context merge semantics: null/undefined deletes keys, prototype keys are ignored. */
  function mergeContext(...contexts) {
    const out = Object.create(null);
    for (const ctx of contexts) {
      if (!ctx || typeof ctx !== "object") continue;
      for (const key of Object.keys(ctx)) {
        if (key === "__proto__" || key === "constructor" || key === "prototype") continue;
        const value = ctx[key];
        if (value === null || value === undefined) delete out[key];
        else out[key] = value;
      }
    }
    return Object.assign({}, out);
  }

  function conjoinDomain(base, extra) {
    const left = Array.isArray(base) ? base : [];
    const right = Array.isArray(extra) ? extra : [];
    if (!right.length) return left.slice();
    if (!left.length) return right.slice();
    return ["&"].concat(Domain.toRPC(left), Domain.toRPC(right));
  }

  function normalizeId(value, allowNegative) {
    if (typeof value === "string" && /^[+-]?\d+$/.test(value.trim())) value = Number(value.trim());
    const valid = typeof value === "number" && Number.isSafeInteger(value)
      && (allowNegative ? value !== 0 : value > 0);
    return valid ? value : null;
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
        if (names._promises) {
          names._promises.delete(modelKey + "|" + String(id));
          if (normalized !== null) names._promises.delete(modelKey + "|" + normalized);
        }
      } else {
        names.cache.delete(modelKey);
        if (names._promises) {
          const prefix = modelKey + "|";
          for (const key of Array.from(names._promises.keys()))
            if (key.startsWith(prefix)) names._promises.delete(key);
        }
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
    for (const names of Array.from(nameCaches)) {
      if (names && names.cache) names.cache.clear();
      if (names && names._promises) names._promises.clear();
    }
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

    /**
     * §10.4 polymorph.record_component: embedded-extended records derive from
     * the parent record (list.extendRecord) and share its changes/observers.
     */
    extendRecord(extraFields, options) {
      const fields = Object.assign(Object.create(null), this.fields || {}, extraFields || {});
      const child = Object.create(RecordProxy.prototype);
      child.model = this.model;
      child._data = this._data;
      child._changes = this._changes;
      child.client = this.client;
      child.fields = fields;
      child.onchangeHandlers = this.onchangeHandlers;
      child.observers = this.observers;
      child._keys = this._keys;
      child.triggering = false;
      child._extended = true;
      child._parent = this;
      child._extendOptions = options || {};
      return child;
    }

    /** §10.4 polymorph.record_component: validateExtendedRecord before saving. */
    validateExtendedRecord(options) {
      return validateExtendedRecord(this, options);
    }

    async save(context) {
      if (!this.client) throw new Error("Cannot save without an RPC client");
      if (this._extended) {
        const validation = validateExtendedRecord(this);
        if (!validation.valid) throw new Error(validation.errors.join("; "));
      }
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

  /**
   * JWC-ORM-002 Odoo 20 name_service: one cached Promise per (model, id),
   * microtask-batched silent web_search_read with display_name specification.
   */
  class DisplayNames {
    constructor(client, options) {
      const opt = options || {};
      this.client = client || null;
      this.orm = opt.orm || null;
      this.cache = new Map();
      this._promises = new Map();
      this._batches = new Map();
      nameCaches.add(this);
      const bus = opt.bus || (sdk.GlobalBusPlugin && sdk.GlobalBusPlugin.bus) || null;
      if (bus && typeof bus.on === "function")
        bus.on("ACTION_MANAGER:UPDATE", () => this.clearCache());
    }

    clear(model) {
      if (model) {
        this.cache.delete(model);
        const prefix = String(model) + "|";
        for (const key of Array.from(this._promises.keys()))
          if (key.startsWith(prefix)) this._promises.delete(key);
        this._batches.delete(String(model));
        invalidateLabels(model);
      } else {
        this.cache.clear();
        this._promises.clear();
        this._batches.clear();
        invalidateAllLabels();
      }
      return this;
    }

    clearCache() { return this.clear(); }

    invalidate(model, id) {
      if (id === undefined || id === null) return this.clear(model);
      const normalized = normalizeId(id);
      const bucket = this.cache.get(model);
      if (bucket) {
        bucket.delete(id);
        if (normalized !== null) bucket.delete(normalized);
      }
      const cacheKey = String(model) + "|" + String(id);
      this._promises.delete(cacheKey);
      if (normalized !== null) this._promises.delete(String(model) + "|" + normalized);
      invalidateLabels(model, id);
      return this;
    }

    get(model, id) {
      const key = labelKey(model, id);
      if (key && sdk.Reactive) sdk.Reactive.track(key);
      const bucket = this.cache.get(model);
      return bucket && bucket.has(id) ? bucket.get(id) : null;
    }

    /** Seeds resolved display names directly into the cache. */
    addDisplayNames(model, entries) {
      const modelKey = String(model || "");
      let bucket = this.cache.get(modelKey);
      if (!bucket) { bucket = new Map(); this.cache.set(modelKey, bucket); }
      const pairs = Array.isArray(entries) ? entries
        : (entries && typeof entries === "object" ? Object.entries(entries) : []);
      for (const entry of pairs) {
        const id = Array.isArray(entry) ? normalizeId(entry[0], true)
          : normalizeId(entry && entry.id, true);
        if (id === null) continue;
        const label = Array.isArray(entry) ? entry[1]
          : (entry && (entry.display_name !== undefined ? entry.display_name : entry.name));
        if (label === undefined || label === null) continue;
        bucket.set(id, String(label));
        this._promises.delete(modelKey + "|" + id);
        triggerLabel(modelKey, id);
      }
      return this;
    }

    /** Canonical name_service lookup: returns labels in input order with a sentinel for missing ids. */
    async loadDisplayNames(model, resIds) {
      const modelKey = String(model || "");
      const list = Array.isArray(resIds) ? resIds : [resIds];
      const ids = list.map((value) => {
        const id = normalizeId(value, true);
        if (id === null) throw new Error("Invalid ID: " + String(value));
        return id;
      });
      return Promise.all(ids.map((id) => this._promiseFor(modelKey, id)));
    }

    _promiseFor(modelKey, id) {
      const cacheKey = modelKey + "|" + id;
      if (this._promises.has(cacheKey)) return this._promises.get(cacheKey);
      const bucket = this.cache.get(modelKey);
      if (bucket && bucket.has(id)) return Promise.resolve(bucket.get(id));
      let batch = this._batches.get(modelKey);
      if (!batch) {
        batch = { ids: new Set(), waiters: new Map() };
        this._batches.set(modelKey, batch);
        Promise.resolve().then(() => this._flushBatch(modelKey, batch));
      }
      const promise = new Promise((resolve) => {
        batch.ids.add(id);
        let waiters = batch.waiters.get(id);
        if (!waiters) { waiters = []; batch.waiters.set(id, waiters); }
        waiters.push(resolve);
      });
      const tracked = promise.then((label) => {
        if (this._promises.get(cacheKey) === tracked) this._promises.delete(cacheKey);
        let resolved = this.cache.get(modelKey);
        if (!resolved) { resolved = new Map(); this.cache.set(modelKey, resolved); }
        resolved.set(id, label);
        triggerLabel(modelKey, id);
        return label;
      });
      this._promises.set(cacheKey, tracked);
      return tracked;
    }

    _flushBatch(modelKey, batch) {
      if (this._batches.get(modelKey) === batch) this._batches.delete(modelKey);
      const ids = Array.from(batch.ids);
      const orm = this.orm || new ORMManager(this.client, { silent: true });
      const settle = (labels) => {
        for (const id of ids) {
          const label = labels.has(id) ? labels.get(id) : ERROR_INACCESSIBLE_OR_MISSING;
          for (const resolve of batch.waiters.get(id) || []) resolve(label);
        }
      };
      orm.silent.webSearchRead(modelKey, [["id", "in", ids]], {
        specification: { display_name: {} },
        context: { active_test: false }
      }).then((result) => {
        const labels = new Map();
        for (const row of (result && result.records) || []) {
          const id = Array.isArray(row) ? Number(row[0]) : Number(row.id);
          const name = Array.isArray(row) ? row[1] : row.display_name;
          if (Number.isSafeInteger(id) && id !== 0)
            labels.set(id, name === undefined || name === null
              ? ERROR_INACCESSIBLE_OR_MISSING : String(name));
        }
        settle(labels);
      }).catch(() => settle(new Map()));
    }

    /** Legacy chainable batch loader over the canonical name_service implementation. */
    async load(model, ids) {
      const valid = (ids || []).map((v) => normalizeId(v)).filter((n) => n !== null);
      if (!valid.length || !this.client) return this;
      await this.loadDisplayNames(model, valid);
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
      this._settings = opts.settings || null;
      this.scope = opts.scope || null;
    }

    static get x2ManyCommands() { return x2ManyCommands; }
    static get UPDATE_METHODS() { return UPDATE_METHODS; }

    _context(kwargs) {
      const base = typeof this.context === "function" ? (this.context() || {}) : (this.context || {});
      return mergeContext(base, kwargs && kwargs.context);
    }

    _derive(settings) {
      return new ORMManager(this.client, {
        context: this.context,
        settings: Object.assign({}, this._settings || {}, settings || {}),
        scope: this.scope
      });
    }

    /** Suppresses RPC error dialogs for background/service lookups such as display names. */
    get silent() { return this._derive({ silent: true }); }

    /** Returns a scoped ORM whose calls carry cache settings. */
    cache(options) {
      const cache = options && typeof options === "object" ? options : { type: "disk" };
      return this._derive({ cache: cache });
    }

    /** Scope-guarded ORM view that forwards abort from the owning component/scope. */
    static scoped(self, scope) {
      if (!self) return self;
      return new Proxy(self, {
        get(target, prop) {
          if (prop === "scope") return scope;
          if (prop === "abort") {
            const abort = scope && typeof scope.abort === "function" ? scope.abort : null;
            return abort ? () => abort.call(scope) : undefined;
          }
          const value = Reflect.get(target, prop, target);
          if (typeof value !== "function") return value;
          return (...args) => {
            if (scope && typeof scope.abort === "function" && scope.abort.call(scope))
              return Promise.reject(new Error("aborted"));
            return value.apply(target, args);
          };
        }
      });
    }

    call(model, method, args, kwargs) {
      const kw = Object.assign({}, kwargs || {});
      kw.context = this._context(kwargs);
      const callArgs = Array.isArray(args) ? args : (args === undefined ? [] : [args]);
      const settings = this._settings;
      if (this.client && typeof this.client.callKw === "function")
        return settings
          ? this.client.callKw(model, method, callArgs, kw, settings)
          : this.client.callKw(model, method, callArgs, kw);
      if (this.client && typeof this.client.request === "function") {
        return this.client.request(
          "/web/dataset/call_kw/" + encodeURIComponent(String(model || "")) + "/"
            + encodeURIComponent(String(method || "")),
          { model: model, method: method, args: callArgs, kwargs: kw, uid: this.client.uid },
          "POST", settings);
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

    /** Attaches the Odoo 20 __domain to each formatted group. */
    formattedReadGroup(model, domain, groupby, aggregates, kwargs) {
      const base = Array.isArray(domain) ? domain : [];
      const kw = Object.assign({}, kwargs || {});
      const list = Array.isArray(groupby) ? groupby : (groupby == null ? [] : [groupby]);
      const aggList = Array.isArray(aggregates) ? aggregates : (aggregates == null ? [] : [aggregates]);
      return this.call(model, "formatted_read_group", [base, list, aggList], kw)
        .then((result) => {
          const groups = result && Array.isArray(result.groups) ? result.groups : [];
          for (const group of groups)
            if (group && typeof group === "object")
              group.__domain = conjoinDomain(base, group.__extra_domain);
          return Object.assign({}, result || {}, { groups: groups });
        });
    }

    /** Attaches __domain to each group of every formatted grouping set. */
    formattedReadGroupingSets(model, domain, groupingSets, aggregates, kwargs) {
      const base = Array.isArray(domain) ? domain : [];
      const kw = Object.assign({}, kwargs || {});
      const sets = Array.isArray(groupingSets) ? groupingSets : [];
      const aggList = Array.isArray(aggregates) ? aggregates : (aggregates == null ? [] : [aggregates]);
      return this.call(model, "formatted_read_grouping_sets", [base, sets, aggList], kw)
        .then((result) => {
          const out = Array.isArray(result) ? result
            : (result && Array.isArray(result.sets) ? result.sets : []);
          for (const set of out) {
            const groups = set && Array.isArray(set.groups) ? set.groups : [];
            for (const group of groups)
              if (group && typeof group === "object")
                group.__domain = conjoinDomain(base, group.__extra_domain);
          }
          return Array.isArray(result) ? out : Object.assign({}, result || {}, { sets: out });
        });
    }

    webResequence(model, ids, fieldName, offset) {
      const list = Array.isArray(ids) ? ids : (ids == null ? [] : [ids]);
      const specification = {};
      return this.call(model, "web_resequence",
        [list, fieldName || "sequence", offset || 0], { specification: specification });
    }

    search(model, domain, kwargs) {
      return this.call(model, "search",
        [Array.isArray(domain) ? domain : []], kwargs || {});
    }

    searchRead(model, domain, kwargs) {
      const kw = Object.assign({}, kwargs || {});
      return this.call(model, "search_read",
        [Array.isArray(domain) ? domain : []], kw)
        .then((result) => Array.isArray(result) ? result : []);
    }

    searchCount(model, domain, kwargs) {
      return this.call(model, "search_count",
        [Array.isArray(domain) ? domain : []], kwargs || {});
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

  /** §10.4 polymorph.record_component: validateExtendedRecord on embedded-extended records. */
  function validateExtendedRecord(record, options) {
    const opt = options || {};
    const errors = [];
    if (!record || typeof record !== "object") return { valid: false, errors: ["Invalid record"] };
    const fields = Object.assign(Object.create(null), record.fields || {}, opt.fields || {});
    const values = typeof record.values === "function" ? record.values() : {};
    for (const name of Object.keys(fields)) {
      const meta = fields[name] || {};
      const value = values[name];
      if (meta.required
          && (value === null || value === undefined || value === "" || value === false))
        errors.push(name + " is required");
      if (typeof meta.isValid === "function" && !meta.isValid(value, record))
        errors.push(name + " is invalid");
    }
    const hook = opt.validate || record.validate;
    if (typeof hook === "function") {
      const result = hook(record);
      if (result === false) errors.push("Invalid extended record");
      else if (Array.isArray(result)) for (const item of result) errors.push(String(item));
    }
    return { valid: errors.length === 0, errors: errors };
  }

  sdk.ORMManager = ORMManager;
  sdk.DisplayNames = DisplayNames;
  sdk.invalidateDerivedCaches = invalidateDerivedCaches;
  sdk.RecordProxy = RecordProxy;
  sdk.validateExtendedRecord = validateExtendedRecord;
  sdk.ERROR_INACCESSIBLE_OR_MISSING = ERROR_INACCESSIBLE_OR_MISSING;
  sdk.x2ManyCommands = x2ManyCommands;
  sdk.UPDATE_METHODS = UPDATE_METHODS;

export { ORMManager, DisplayNames, invalidateDerivedCaches, RecordProxy,
  validateExtendedRecord, ERROR_INACCESSIBLE_OR_MISSING, x2ManyCommands, UPDATE_METHODS };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
