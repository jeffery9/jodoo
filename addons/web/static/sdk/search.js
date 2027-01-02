import { EventBus } from "./bus.js";
import { Expression } from "./expr.js";
import { Domain } from "./domain.js";
import { ArchCompiler } from "./arch.js";

const sdk = { EventBus, Expression, Domain, ArchCompiler };
  const SAFE_ORDER = /^[a-zA-Z_][a-zA-Z0-9_.]*(?:\s+(?:asc|desc))?(?:\s*,\s*[a-zA-Z_][a-zA-Z0-9_.]*(?:\s+(?:asc|desc))?)*$/i;
  let defaultStorage = null;

  function parseContext(raw, uid) {
    if (!raw || typeof raw !== "string" || !raw.trim()) return {};
    try {
      const evaluated = sdk.Expression.evaluate(sdk.Expression.parse(raw), { uid: uid });
      return evaluated && typeof evaluated === "object" && !Array.isArray(evaluated) ? evaluated : {};
    } catch (e) {
      return {};
    }
  }

  function parseDomain(raw, uid) {
    if (!raw || typeof raw !== "string" || !raw.trim()) return [];
    try {
      const normalized = raw.replace(/\buid\b/g, String(Number(uid) || 1));
      const parsed = sdk.Domain.parseString(normalized);
      if (!Array.isArray(parsed) || !parsed.length) return [];
      if (parsed.every(isLeaf)) return parsed.length === 1 ? parsed[0] : ["&"].concat(parsed);
      return parsed;
    } catch (e) {
      return [];
    }
  }

  function isLeaf(term) {
    return Array.isArray(term) && term.length >= 3
      && typeof term[0] === "string" && typeof term[1] === "string"
      && term[0] !== "&" && term[0] !== "|" && term[0] !== "!";
  }

  /** Normalizes a single leaf or prefix fragment into a flat prefix token list. */
  function asOperand(rpc) {
    if (!Array.isArray(rpc) || !rpc.length) return [];
    return isLeaf(rpc) ? [rpc] : rpc;
  }

  function combine(operator, parts) {
    const valid = parts.filter((p) => Array.isArray(p) && p.length).map(asOperand);
    if (!valid.length) return [];
    if (valid.length === 1) return isLeaf(valid[0]) ? [valid[0]] : valid[0];
    return new Array(valid.length - 1).fill(operator).concat(...valid);
  }

  const CUSTOM_FILTER_OPERATORS = new Set(["=", "!=", "ilike", "not ilike",
    "<", ">", "<=", ">=", "in", "not in"]);
  const CUSTOM_GROUPBY_TYPES = new Set(["char", "text", "selection", "integer", "float",
    "monetary", "boolean", "date", "datetime", "many2one", "many2one_reference"]);

  /** Validates and coerces a user-entered custom filter value against field metadata. */
  function coerceCustomFilterValue(meta, operator, raw) {
    const type = meta && meta.type;
    const list = operator === "in" || operator === "not in";
    const parts = list
      ? String(raw == null ? "" : raw).split(",").map((s) => s.trim()).filter(Boolean) : [raw];
    if (!parts.length) return undefined;
    const out = [];
    for (const part of parts) {
      if (type === "boolean") {
        const text = String(part).trim().toLowerCase();
        if (!["true", "false", "1", "0", "yes", "no"].includes(text)) return undefined;
        out.push(["true", "1", "yes"].includes(text));
      } else if (type === "integer" || type === "float" || type === "monetary") {
        const num = Number(part);
        if (!Number.isFinite(num) || (type === "integer" && !Number.isInteger(num))) return undefined;
        out.push(num);
      } else if (type === "date" || type === "datetime") {
        const text = String(part).trim();
        if (!/^\d{4}-\d{2}-\d{2}/.test(text)) return undefined;
        out.push(text);
      } else if (type === "selection" && Array.isArray(meta.selection)) {
        const match = meta.selection.find((s) => Array.isArray(s)
          ? String(s[0]) === String(part) || String(s[1]) === String(part)
          : s && (String(s.value) === String(part) || String(s.label) === String(part)));
        if (!match) return undefined;
        out.push(Array.isArray(match) ? match[0] : match.value);
      } else {
        const text = String(part == null ? "" : part).trim();
        if (!text) return undefined;
        out.push(text);
      }
    }
    return list ? out : out[0];
  }

  /** Custom filter domains use plain JSON leaves so no user text is ever evaluated. */
  const CUSTOM_FILTER_OPERATOR_LABELS = Object.freeze({
    ilike: "contains", "not ilike": "does not contain"
  });

  function customFilterLabel(meta, operator, value) {
    const op = CUSTOM_FILTER_OPERATOR_LABELS[operator] || operator;
    const show = (v) => {
      if (meta.type === "boolean") return v ? "True" : "False";
      if (meta.type === "selection" && Array.isArray(meta.selection)) {
        const match = meta.selection.find((s) =>
          String(Array.isArray(s) ? s[0] : s.value) === String(v));
        if (match) return String(Array.isArray(match)
          ? match[1] || match[0] : match.label || match.value);
      }
      return String(v);
    };
    return (meta.string || meta.name) + " " + op + " "
      + (Array.isArray(value) ? value.map(show).join(", ") : show(value));
  }

  /**
   * JWC-SURF-002 / §8.3 `search_query_state`, `search_menu_types`:
   * Canonical query and search-item state with stable item identity,
   * `_groupBy`, ACL-scoped `ir.filters` favorites, separator-grouped filter
   * domains and deep-link restore. DOM/storage are injected by the runtime.
   */
  class SearchModel {
    constructor(options) {
      const opt = options || {};
      this.bus = opt.bus || new sdk.EventBus();
      this.uid = Number(opt.uid) || 1;
      this.storage = opt.storage === undefined ? defaultStorage : opt.storage;
      this.model = "";
      this.actionId = null;
      this.lastRestoreSkipped = [];
      this.userFavorites = [];
      this.favoriteSeq = 0;
      this.parsed = {
        labels: {}, preSearchItems: [], fields: [],
        searchPanelInfo: { sections: [], fields: [] }, sections: []
      };
      this.items = new Map();
      this.spec = { filters: [], groupbys: [], fields: [], favorites: [] };
      this.extraFilters = [];
      this.extraGroupBys = [];
      this.irFilters = [];
      this.freeText = "";
      this.order = "";
      this.limit = opt.limit || 20;
      this.offset = 0;
      this.aggregate = "__count";
      this._groupBy2 = null;
      this.activeFavorite = null;
      this.searchPanel = Object.create(null);
      this.extraDomain = [];
      this._baseExtraDomain = [];
      this.customFilters = Object.create(null);
      this._customFilterSeq = 0;
      this.extraContext = {};
      this._fields = [];
      this._fieldMeta = [];
      this._searchIr = null;
    }

    /** Runtime injects localStorage; the semantic SDK never touches DOM globals. */
    static setStorage(storage) {
      defaultStorage = storage === undefined ? null : storage;
      return SearchModel;
    }

    setSearchIR(ir) {
      this.searchIR = ir || null;
      const fields = sdk.ArchCompiler.searchSpec(this.searchIR).fields;
      return this.loadArch({ ir: this.searchIR }, fields, {}, {});
    }

    storageKey() {
      return "jodoo_favorites:" + this.uid + ":" + (this.model || "*");
    }

    loadFavorites() {
      let raw = null;
      try {
        raw = this.storage && typeof this.storage.getItem === "function"
          ? this.storage.getItem(this.storageKey()) : null;
      } catch (e) { raw = null; }
      let list = [];
      try {
        const parsed = JSON.parse(raw || "[]");
        if (Array.isArray(parsed)) list = parsed;
      } catch (e) { list = []; }
      this.userFavorites = list.filter((f) => f && typeof f.id === "string"
        && f.state && typeof f.state === "object");
      return this.userFavorites;
    }

    persistFavorites() {
      try {
        if (this.storage && typeof this.storage.setItem === "function")
          this.storage.setItem(this.storageKey(), JSON.stringify(this.userFavorites));
      } catch (e) { /* storage unavailable: favorites stay in memory */ }
    }

    setModel(model) {
      const next = String(model || "");
      if (next === this.model) return this;
      this.model = next;
      this.items.clear();
      this.spec = { filters: [], groupbys: [], fields: [], favorites: [] };
      this.extraFilters = [];
      this.extraGroupBys = [];
      this.freeText = "";
      this.order = "";
      this.offset = 0;
      this._groupBy2 = null;
      this.activeFavorite = null;
      this.extraDomain = [];
      this._baseExtraDomain = [];
      this.customFilters = Object.create(null);
      this._customFilterSeq = 0;
      this.extraContext = {};
      this.searchPanel = Object.create(null);
      this._fields = [];
      this._fieldMeta = [];
      this.loadFavorites();
      this.emit();
      return this;
    }

    /** §10.4 search_favorite_scope: favorites scoped to the active Odoo action. */
    setActionId(actionId) {
      const next = actionId == null || actionId === "" ? null : String(actionId);
      if (next === this.actionId) return this;
      this.actionId = next;
      this.emit();
      return this;
    }

    loadArch(description, fields, searchDefaults, searchPanelDefaults) {
      this._fields = Array.isArray(fields) && fields.length ? fields : [];
      this.parsed = SearchArchParser.parse(description, this._fields, searchDefaults, searchPanelDefaults);
      if (!this._fields.length) this._fields = this.parsed.fields;
      if (description && description.fields && typeof description.fields === "object")
        this.setFieldMeta(description.fields);
      this.items.clear();
      for (const item of this.parsed.preSearchItems) {
        if (item.isDefault) this.items.set(item.id, Object.assign({}, item));
      }
      this.activeFavorite = null;
      this._groupBy2 = null;
      this._rebuildSpec();
      this.emit();
      return this;
    }

    _rebuildSpec() {
      const items = this.parsed.preSearchItems;
      const canonicalFilters = items.filter((i) => i.type === "filter")
        .map((i) => ({ name: i.name, string: i.label, domain: i.domain, context: i.context,
          separator: i.separator, defaultFilter: i.isDefault }));
      const canonicalGroupBys = items.filter((i) => i.type === "groupBy")
        .map((i) => ({ name: i.groupBy || i.name, string: i.label, domain: i.domain, context: i.context }));
      const filterNames = new Set(canonicalFilters.map((f) => f.name));
      const groupNames = new Set(canonicalGroupBys.map((g) => g.name));
      const previousFilters = (this.spec && this.spec.filters || []).filter((f) => !filterNames.has(f.name));
      const previousGroupBys = (this.spec && this.spec.groupbys || [])
        .filter((g) => !groupNames.has(g.name) && !g.custom);
      for (const f of previousFilters) {
        if (!this.extraFilters.some((e) => e.name === f.name)) this.extraFilters.push(f);
      }
      for (const g of previousGroupBys) {
        if (!this.extraGroupBys.some((e) => e.name === g.name)) this.extraGroupBys.push(g);
      }
      this.spec = {
        filters: canonicalFilters.concat(this.extraFilters),
        groupbys: canonicalGroupBys.concat(this.extraGroupBys),
        fields: this._fields,
        favorites: items.filter((i) => i.type === "favorite" && i.arch).map((i) => ({
          name: i.name, string: i.label, domain: i.domain, context: i.context,
          group_by: i.groupBy || ""
        }))
      };
      return this;
    }

    /** Applies ir.filters visibility scoping: private records are visible only to their owner. */
    loadIrFilters(records) {
      const list = Array.isArray(records) ? records : [];
      this.irFilters = list.filter((r) => {
        if (!r || typeof r !== "object") return false;
        const actionId = r.action_id == null || r.action_id === "" ? null
          : String(typeof r.action_id === "object" ? r.action_id[0] : r.action_id);
        if (actionId !== null && this.actionId !== null && actionId !== this.actionId) return false;
        if (r.shared === true || r.is_public === true || r.public === true) return true;
        const owner = r.user_id === undefined || r.user_id === null
          ? null : (typeof r.user_id === "object" ? r.user_id[0] : r.user_id);
        if (owner !== null && Number(owner) === this.uid) return true;
        const allowed = Array.isArray(r.user_ids) ? r.user_ids : [];
        if (allowed.length)
          return allowed.some((u) => Number(typeof u === "object" && u !== null ? u[0] : u) === this.uid);
        return owner === null;
      }).map((r) => {
        const allowed = Array.isArray(r.user_ids) ? r.user_ids : [];
        const ids = allowed.map((u) => Number(typeof u === "object" && u !== null ? u[0] : u));
        const sharedFlag = Boolean(r.shared || r.is_public || r.public);
        const owner = r.user_id === undefined || r.user_id === null ? null
          : Number(typeof r.user_id === "object" ? r.user_id[0] : r.user_id);
        const privateByUserIds = ids.length === 1 && ids[0] === this.uid;
        const privateFavorite = !sharedFlag && (privateByUserIds || (ids.length === 0 && owner === this.uid));
        return {
          id: "favorite:" + r.id, recordId: r.id,
          name: r.name || "", domain: boundedExpression(r.domain || "[]", "ir.filters domain"),
          context: boundedExpression(r.context || "{}", "ir.filters context"),
          sort: r.sort || "", isDefault: Boolean(r.is_default),
          userId: r.user_id === undefined ? null : r.user_id,
          shared: Boolean(sharedFlag || !privateFavorite),
          scope: privateFavorite ? "private" : "shared",
          groupNumber: privateFavorite ? 1 : 2,
          actionId: r.action_id === undefined || r.action_id === null ? null : String(r.action_id)
        };
      });
      for (const fav of this.irFilters) {
        const existing = this.parsed.preSearchItems.find((i) => i.id === fav.id);
        if (existing) continue;
        this.parsed.preSearchItems.push({
          id: fav.id, type: "favorite", name: fav.name,
          label: fav.name, domain: fav.domain, context: fav.context,
          groupBy: null, separator: "", defaultValue: null,
          isDefault: fav.isDefault, groups: "", ir: true
        });
      }
      for (const fav of this.irFilters)
        if (fav.isDefault) this.items.set(fav.id, this.itemById(fav.id));
      this._rebuildSpec();
      this.emit();
      return this;
    }

    get text() { return this.freeText; }
    set text(value) { this.setFreeText(value); }

    get favorites() {
      const arch = this.spec.favorites.map((f) => ({
        id: "arch:" + f.name, name: f.string, arch: true,
        state: {
          text: "", filters: [], groupby: f.group_by || null, groupby2: null,
          order: "", limit: this.limit, offset: 0, aggregate: this.aggregate,
          favoriteDomain: f.domain || "", favoriteContext: f.context || ""
        }
      }));
      const ir = this.irFilters.map((f) => ({
        id: f.id, name: f.name, arch: true, ir: true,
        state: {
          items: [f.id], _groupBy: [], freeText: "", text: "", filters: [],
          groupby: null, groupby2: null, order: "", limit: this.limit,
          offset: 0, aggregate: this.aggregate
        }
      }));
      return arch.concat(ir, this.userFavorites.map((f) => Object.assign({}, f, { arch: false })));
    }

    saveFavorite(name) {
      const label = String(name == null ? "" : name).trim().slice(0, 80);
      if (!label) return null;
      const id = "user:" + Date.now().toString(36) + ":" + (++this.favoriteSeq);
      this.userFavorites.push({ id: id, name: label, state: this.serialize(), createdAt: Date.now() });
      this.activeFavorite = id;
      this.persistFavorites();
      this.emit();
      return id;
    }

    applyFavorite(id) {
      const fav = this.favorites.find((f) => f.id === id);
      if (!fav) return false;
      this.restore(fav.state || {});
      this.activeFavorite = fav.id;
      this.extraDomain = fav.arch && !fav.ir
        ? parseDomain(fav.state.favoriteDomain || "", this.uid) : [];
      this._baseExtraDomain = this.extraDomain.slice();
      this._syncExtraDomain();
      this.extraContext = fav.arch && !fav.ir
        ? parseContext(fav.state.favoriteContext || "", this.uid) : {};
      if (!fav.arch) {
        this.userFavorites = this.userFavorites.map((f) =>
          f.id === id ? Object.assign({}, f, { lastUsed: Date.now() }) : f);
        this.persistFavorites();
      }
      this.emit();
      return true;
    }

    removeFavorite(id) {
      const before = this.userFavorites.length;
      this.userFavorites = this.userFavorites.filter((f) => f.id !== id);
      if (this.userFavorites.length === before) return false;
      if (this.activeFavorite === id) this.activeFavorite = null;
      this.persistFavorites();
      this.emit();
      return true;
    }

    itemById(id) {
      const found = this.parsed.preSearchItems.find((item) => item.id === id);
      if (found) return found;
      if (id.startsWith("filter:")) {
        const name = id.slice(7);
        const f = this.spec.filters.find((entry) => entry.name === name);
        if (f) return Object.assign({ id: id, type: "filter", name: f.name, label: f.string,
          groupBy: null, isDefault: Boolean(f.defaultFilter) }, f);
      } else if (id.startsWith("groupBy:")) {
        const name = id.slice(8);
        const g = this.spec.groupbys.find((entry) => (entry.groupBy || entry.name) === name);
        if (g) return Object.assign({ id: id, type: "groupBy", name: g.name,
          label: g.string, groupBy: g.groupBy || g.name, isDefault: false }, g);
      }
      return null;
    }

    get activeItems() {
      return Array.from(this.items.values());
    }

    get activeFilters() {
      return this.activeFilterSpecs.map((f) => f.name);
    }

    get activeFilterSpecs() {
      return this.activeItems.filter((i) => i.type === "filter").map((i) => ({
        name: i.name, string: i.label, domain: i.domain, context: i.context,
        separator: i.separator, defaultFilter: Boolean(i.isDefault)
      }));
    }

    get _groupBy() {
      const out = [];
      for (const item of this.items.values()) {
        if (item.type !== "groupBy" || !item.groupBy) continue;
        if (!out.includes(item.groupBy)) out.push(item.groupBy);
      }
      return out;
    }

    get groupby() { return this._groupBy[0] || null; }
    get groupby2() { return this._groupBy2; }

    toggleItem(id) {
      const item = this.itemById(id);
      if (!item) return false;
      if (this.items.has(id)) this.items.delete(id);
      else this.items.set(id, Object.assign({}, item));
      this.offset = 0;
      this.emit();
      return true;
    }

    activateItem(id) {
      const item = this.itemById(id);
      if (!item) return false;
      this.items.set(id, Object.assign({}, item));
      this.offset = 0;
      this.emit();
      return true;
    }

    setText(text) { return this.setFreeText(text); }

    setFreeText(text) {
      this.freeText = String(text == null ? "" : text).trim().slice(0, 200);
      this.offset = 0;
      this.emit();
      return this;
    }

    setGroupBy(name) {
      const key = name ? "groupBy:" + name : null;
      if (key && !this.itemById(key)) return this;
      const secondary = this._groupBy2 ? "groupBy:" + this._groupBy2 : null;
      for (const id of Array.from(this.items.keys())) {
        const item = this.items.get(id);
        if (item.type === "groupBy" && id !== key && id !== secondary) this.items.delete(id);
      }
      if (key) this.items.set(key, Object.assign({}, this.itemById(key)));
      this.offset = 0;
      this.emit();
      return this;
    }

    setGroupBy2(name) {
      const key = name ? "groupBy:" + name : null;
      if (key && !this.itemById(key)) return this;
      const previous = this._groupBy2 ? "groupBy:" + this._groupBy2 : null;
      if (previous && previous !== key && this.items.has(previous)) this.items.delete(previous);
      const primary = this.groupby ? "groupBy:" + this.groupby : null;
      this._groupBy2 = key && key !== primary ? name : null;
      if (this._groupBy2) this.items.set(key, Object.assign({}, this.itemById(key)));
      this.offset = 0;
      this.emit();
      return this;
    }

    toggleFilter(name) {
      return this.toggleItem("filter:" + name);
    }

    setOrder(order) {
      const text = String(order == null ? "" : order).trim();
      this.order = SAFE_ORDER.test(text) ? text : "";
      this.emit();
      return this;
    }

    setPage(limit, offset) {
      const n = Number(limit);
      if (Number.isInteger(n) && n >= 1 && n <= 200) this.limit = n;
      const o = Number(offset);
      if (Number.isInteger(o) && o >= 0) this.offset = o;
      this.emit();
      return this;
    }

    setLimit(limit) {
      return this.setPage(limit, 0);
    }

    setOffset(offset) {
      return this.setPage(this.limit, offset);
    }

    setAggregate(aggregate) {
      const text = String(aggregate == null ? "__count" : aggregate);
      if (/^[a-zA-Z_][a-zA-Z0-9_.]*$/.test(text)) {
        this.aggregate = text;
        this.emit();
      }
      return this;
    }

    setSearchPanelSelection(field, values) {
      if (!this.parsed.searchPanelInfo.fields.includes(field)) return false;
      const list = (Array.isArray(values) ? values : [values])
        .filter((v) => v !== null && v !== undefined && v !== "")
        .map(String);
      if (list.length) this.searchPanel[field] = list;
      else delete this.searchPanel[field];
      this.offset = 0;
      this.emit();
      return true;
    }

    /** Injects full model field metadata (types, selection) for custom filter/group-by. */
    setFieldMeta(meta) {
      const source = meta && typeof meta === "object" && !Array.isArray(meta) ? meta : {};
      const mapped = [];
      for (const [name, info] of Object.entries(source)) {
        if (!name || !info || typeof info !== "object") continue;
        mapped.push(Object.assign({}, info, { name: name,
          string: info.string || name }));
      }
      this._fieldMeta = mapped;
      const merged = new Map();
      for (const f of this._fields) if (f && f.name) merged.set(f.name, f);
      for (const f of mapped) merged.set(f.name, Object.assign({}, merged.get(f.name) || {}, f));
      this._fields = Array.from(merged.values());
      return this;
    }

    /** Field metadata for custom filter/group-by dialogs. */
    customFieldChoices() {
      const fields = Array.isArray(this._fieldMeta) && this._fieldMeta.length
        ? this._fieldMeta : (Array.isArray(this._fields) ? this._fields : []);
      return fields.filter((f) => f && f.name && CUSTOM_GROUPBY_TYPES.has(f.type))
        .map((f) => ({ name: f.name, label: f.string || f.name, type: f.type,
          selection: f.selection || null }));
    }

    /** Adds a validated custom filter rule as a removable facet and AND-ed domain leaf. */
    addCustomFilter(rule) {
      const r = rule && typeof rule === "object" ? rule : {};
      const field = String(r.field || "");
      const operator = String(r.operator || "=");
      const meta = (this._fields || []).find((f) => f && f.name === field);
      if (!meta || !CUSTOM_FILTER_OPERATORS.has(operator)) return null;
      const value = coerceCustomFilterValue(meta, operator, r.value);
      if (value === undefined) return null;
      const label = String(r.label || "").trim() || customFilterLabel(meta, operator, value);
      const id = "custom_filter_" + (++this._customFilterSeq);
      const descriptor = { id: id, label: label, domain: [field, operator, value],
        field: field, operator: operator, value: value };
      this.customFilters[id] = descriptor;
      this._syncExtraDomain();
      this.offset = 0;
      this.emit();
      return descriptor;
    }

    removeCustomFilter(id) {
      if (!this.customFilters[id]) return false;
      delete this.customFilters[id];
      this._syncExtraDomain();
      this.offset = 0;
      this.emit();
      return true;
    }

    /** Removes an external/shared domain leaf set while keeping custom filters intact. */
    removeExtraDomain() {
      if (!this._baseExtraDomain.length) return false;
      this._baseExtraDomain = [];
      this._syncExtraDomain();
      this.offset = 0;
      this.emit();
      return true;
    }

    _syncExtraDomain() {
      const leaves = Object.values(this.customFilters).map((d) => d.domain);
      this.extraDomain = combine("&", [this._baseExtraDomain].concat(leaves));
    }

    /** Adds a custom group-by field to the menu, facets and active group-by state. */
    addCustomGroupBy(field, label) {
      const name = String(field || "");
      const meta = (this._fields || []).find((f) => f && f.name === name);
      if (!meta || !CUSTOM_GROUPBY_TYPES.has(meta.type)) return null;
      const entry = { name: name, groupBy: name,
        string: String(label || "").trim() || meta.string || name, custom: true };
      const existing = this.extraGroupBys.findIndex((g) => g.name === name);
      if (existing >= 0) this.extraGroupBys[existing] = entry;
      else this.extraGroupBys.push(entry);
      this._rebuildSpec();
      return this.setGroupBy(name);
    }

    freeTextDomain() {
      if (!this.freeText) return [];
      const escaped = "'" + this.freeText.replace(/'/g, "''") + "'";
      const fields = (Array.isArray(this._fields) ? this._fields : [])
        .filter((f) => f && f.filterDomain);
      if (fields.length)
        return combine("|", fields.map((f) =>
          parseDomain(f.filterDomain.replace(/self/g, escaped), this.uid)));
      const names = (Array.isArray(this._fields) ? this._fields : [])
        .filter((f) => f && f.name).map((f) => f.name);
      if (names.length)
        return combine("|", names.map((name) => [name, "ilike", this.freeText]));
      return ["|", ["name", "ilike", this.freeText], ["display_name", "ilike", this.freeText]];
    }

    textDomain() {
      return this.freeTextDomain();
    }

    get domain() {
      const nodes = [];
      const text = this.freeTextDomain();
      if (text.length) nodes.push(text);
      const groups = [];
      let current = [];
      let previousSeparator = "";
      for (const item of this.items.values()) {
        const leaf = parseDomain(item.domain, this.uid);
        if (!leaf.length) continue;
        if (item.separator && previousSeparator !== item.separator && current.length) {
          groups.push(combine("|", current));
          current = [];
        }
        previousSeparator = item.separator;
        current.push(leaf);
      }
      if (current.length) groups.push(combine("|", current));
      for (const group of groups) nodes.push(group);
      for (const [field, values] of Object.entries(this.searchPanel)) {
        const panel = this.parsed.searchPanelInfo.sections.find((s) => s.field === field);
        if (!panel) continue;
        const selected = panel.selection.filter((s) => values.includes(s.value));
        const leaves = selected.map((s) => parseDomain(s.domain || "[" +
          JSON.stringify([field, "=", s.value]) + "]", this.uid)).filter((d) => d.length);
        if (leaves.length) nodes.push(combine("|", leaves));
      }
      if (this.extraDomain && this.extraDomain.length) nodes.push(this.extraDomain);
      return combine("&", nodes);
    }

    get context() {
      const out = Object.assign({}, this.extraContext || {});
      for (const item of this.items.values())
        Object.assign(out, parseContext(item.context, this.uid));
      const groupBy = this._groupBy;
      if (groupBy.length) out.group_by = groupBy.join(",");
      return out;
    }

    get queryState() {
      return {
        items: this.activeItems.map((item) => item.id),
        _groupBy: this._groupBy.slice(),
        freeText: this.freeText,
        order: this.order,
        limit: this.limit,
        offset: this.offset,
        searchPanel: Object.assign({}, this.searchPanel),
        customFilters: Object.values(this.customFilters).map((d) => Object.assign({}, d)),
        customGroupBys: this.extraGroupBys.filter((g) => g.custom)
          .map((g) => Object.assign({}, g))
      };
    }

    serialize() {
      return Object.assign(this.queryState, {
        text: this.freeText,
        filters: this.activeFilters.slice(),
        groupby: this.groupby,
        groupby2: this._groupBy2,
        aggregate: this.aggregate
      });
    }

    restore(state) {
      const s = state && typeof state === "object" ? state : {};
      this.items.clear();
      this.lastRestoreSkipped = [];
      this.freeText = "";
      this.order = "";
      this.offset = 0;
      this.searchPanel = Object.create(null);
      this.extraDomain = [];
      this._baseExtraDomain = [];
      this.customFilters = Object.create(null);
      this._customFilterSeq = 0;
      this.extraContext = {};
      this._groupBy2 = null;
      for (const d of (Array.isArray(s.customFilters) ? s.customFilters : [])) {
        if (!d || !/^custom_filter_\d+$/.test(String(d.id))
            || !Array.isArray(d.domain) || d.domain.length !== 3) continue;
        const [field, operator, rawValue] = d.domain;
        const meta = (this._fields || []).find((f) => f && f.name === field);
        if (!meta || !CUSTOM_FILTER_OPERATORS.has(String(operator))) continue;
        const value = coerceCustomFilterValue(meta, String(operator), rawValue);
        if (value === undefined || JSON.stringify(value) !== JSON.stringify(rawValue)) continue;
        this.customFilters[String(d.id)] = {
          id: String(d.id), label: String(d.label || "").trim().slice(0, 120)
            || customFilterLabel(meta, String(operator), value),
          domain: [field, String(operator), value], field: field,
          operator: String(operator), value: value
        };
        this._customFilterSeq = Math.max(this._customFilterSeq, Number(String(d.id).split("_").pop()) || 0);
      }
      for (const g of (Array.isArray(s.customGroupBys) ? s.customGroupBys : [])) {
        if (!g || !g.name) continue;
        const meta = (this._fields || []).find((f) => f && f.name === g.name);
        if (!meta || !CUSTOM_GROUPBY_TYPES.has(meta.type)) continue;
        const existing = this.extraGroupBys.findIndex((e) => e.name === g.name);
        const entry = { name: g.name, groupBy: g.name,
          string: String(g.string || "").trim().slice(0, 120) || meta.string || g.name,
          custom: true };
        if (existing >= 0) this.extraGroupBys[existing] = entry;
        else this.extraGroupBys.push(entry);
      }
      if (Object.keys(this.customFilters).length || this.extraGroupBys.some((g) => g.custom))
        this._rebuildSpec();
      if (Array.isArray(s.items)) {
        for (const id of s.items) {
          const item = this.itemById(id);
          if (item && !this.items.has(id)) this.items.set(id, Object.assign({}, item));
          else if (!item) this.lastRestoreSkipped.push(String(id));
        }
      } else if (Array.isArray(s.filters)) {
        for (const name of s.filters) {
          const item = this.itemById("filter:" + name);
          if (item && !this.items.has(item.id)) this.items.set(item.id, Object.assign({}, item));
          else if (!item) this.lastRestoreSkipped.push(String(name));
        }
        if (s.groupby) {
          const item = this.itemById("groupBy:" + s.groupby);
          if (item) this.items.set(item.id, Object.assign({}, item));
          else this.lastRestoreSkipped.push(String(s.groupby));
        }
      }
      if (s.groupby && !this.groupby) this.setGroupBy(s.groupby);
      if (Array.isArray(s.domain) && s.domain.length) {
        const customLeaves = Object.values(this.customFilters).map((d) => JSON.stringify(d.domain));
        this._baseExtraDomain = s.domain.filter((d) => !customLeaves.includes(JSON.stringify(d)));
        this._syncExtraDomain();
      }
      if (Array.isArray(s._groupBy) && this._groupBy.length === 0) {
        for (const field of s._groupBy) {
          const item = this.parsed.preSearchItems.find((i) =>
            i.type === "groupBy" && i.groupBy === field);
          if (item) this.items.set(item.id, Object.assign({}, item));
        }
      }
      this.setFreeText(s.freeText || s.text || "");
      this.setOrder(s.order || "");
      if (s.groupby2) this.setGroupBy2(s.groupby2);
      this.setPage(s.limit == null ? 20 : s.limit, s.offset == null ? 0 : s.offset);
      this.setAggregate(s.aggregate || "__count");
      for (const [field, values] of Object.entries(s.searchPanel || {}))
        this.setSearchPanelSelection(field, values);
      this.emit();
      return this;
    }

    reset() {
      this.items.clear();
      this.freeText = "";
      this._groupBy2 = null;
      this.order = "";
      this.limit = 20;
      this.offset = 0;
      this.aggregate = "__count";
      this.activeFavorite = null;
      this.searchPanel = Object.create(null);
      this.extraDomain = [];
      this._baseExtraDomain = [];
      this.customFilters = Object.create(null);
      this.extraGroupBys = this.extraGroupBys.filter((g) => !g.custom);
      this.extraContext = {};
      for (const item of this.parsed.preSearchItems) {
        if (item.isDefault) this.items.set(item.id, Object.assign({}, item));
      }
      this._rebuildSpec();
      this.emit();
      return this;
    }

    /** §10.4 search_facet_contribution: clearFilters removes all non-groupBy facets. */
    clearFilters() {
      for (const [id, item] of Array.from(this.items.entries()))
        if (item.type !== "groupBy") this.items.delete(id);
      this.freeText = "";
      this.offset = 0;
      this.activeFavorite = null;
      this.extraDomain = [];
      this._baseExtraDomain = [];
      this.customFilters = Object.create(null);
      this.extraContext = {};
      this.emit();
      return this;
    }

    /** §10.4 search_facet_contribution: one facet per active query element. */
    facetContribution() {
      const out = [];
      if (this.freeText)
        out.push({ label: "Search", value: this.freeText, action: "clear-text",
          filter: null, type: "field" });
      for (const d of Object.values(this.customFilters))
        out.push({ label: "Filter", value: d.label, action: "remove-custom-filter",
          filter: d.id, type: "filter" });
      if (this._baseExtraDomain.length) {
        const text = JSON.stringify(this._baseExtraDomain);
        out.push({ label: "Domain", value: text.length > 80 ? text.slice(0, 77) + "..." : text,
          action: "remove-extra-domain", filter: null, type: "filter" });
      }
      for (const item of this.items.values()) {
        if (item.type === "groupBy") {
          const found = this.spec.groupbys.find((g) => g.name === item.groupBy);
          out.push({ label: "Group By", value: found ? found.string : item.groupBy,
            action: "clear-group-by", filter: null, type: "groupBy" });
          continue;
        }
        if (item.type === "favorite") continue;
        const label = item.string || item.name || item.label || item.id;
        const value = item.period || item.interval || item.relative || item.value || label;
        out.push({ label: label, value: String(value), action: "filter",
          filter: item.name || String(item.id || "").split(":").pop(), type: item.type });
      }
      if (this.groupby2) {
        const found = this.spec.groupbys.find((g) => g.name === this.groupby2);
        out.push({ label: "Then By", value: found ? found.string : this.groupby2,
          action: "clear-group-by", filter: null, type: "groupBy" });
      }
      return out;
    }

    emit() { this.bus.emit("search:changed", this.serialize()); }
  }

  /**
   * Compatibility facade: preserves the historic SearchManager constructor
   * signature and flat deep-link state shape while delegating all semantics
   * to the canonical SearchModel engine.
   */
  class SearchManager extends SearchModel {
    constructor(bus, options) {
      const opt = options || {};
      super(Object.assign({}, opt, { bus: bus || opt.bus }));
    }

    static setStorage(storage) {
      return SearchModel.setStorage(storage);
    }

    freeTextDomain() {
      if (!this._fields.length)
        return this.freeText ? [["name", "ilike", this.freeText]] : [];
      return super.freeTextDomain();
    }

    serialize() {
      return {
        text: this.freeText,
        filters: this.activeFilters.slice(),
        groupby: this.groupby,
        groupby2: this._groupBy2,
        order: this.order,
        limit: this.limit,
        offset: this.offset,
        aggregate: this.aggregate
      };
    }
  }

  /**
   * JWC-SURF-002 / §8.3 `search_item`, `search_item_type_domain`:
   * Bounded Odoo `<search>` arch parser emitting the canonical
   * `{labels, preSearchItems, fields, searchPanelInfo, sections}` shape.
   * Dynamic expressions or arbitrary code in a search item are rejected.
   */
  const SEARCH_ITEM_TYPES = new Set(["filter", "groupBy", "searchPanel", "favorite"]);
  const SEARCH_MENU_TYPES = ["filters", "groupBy", "searchPanel", "favorites"];
  const DYNAMIC_CODE = /\b(?:eval|Function|exec|import|require|setTimeout|setInterval|globalThis|window|document|__proto__|constructor)\b/;

  function boundedExpression(raw, kind) {
    const text = String(raw == null ? "" : raw);
    if (DYNAMIC_CODE.test(text))
      throw new Error("invalid " + kind + ": dynamic code is not allowed");
    return text;
  }

  function groupByFromContext(raw) {
    const text = String(raw || "");
    const match = /['"]group_by['"]\s*:\s*['"]([a-zA-Z_][a-zA-Z0-9_.]*)['"]/.exec(text);
    return match ? match[1] : null;
  }

  function normalizeIr(description) {
    if (!description) return null;
    if (typeof description === "string")
      return sdk.ArchCompiler && sdk.ArchCompiler.compile(description);
    if (description.tag) return description;
    if (description.arch)
      return sdk.ArchCompiler && sdk.ArchCompiler.compile(description.arch, description.ir);
    return description.ir || null;
  }

  const SearchArchParser = {
    SEARCH_ITEM_TYPES: SEARCH_ITEM_TYPES,
    SEARCH_MENU_TYPES: SEARCH_MENU_TYPES,

    parse(description, fields, searchDefaults, searchPanelDefaults) {
      const defaults = searchDefaults || {};
      const panelDefaults = searchPanelDefaults || {};
      const labels = Object.assign({
        filters: "Filters", groupBy: "Group By", searchPanel: "Search Panel",
        favorites: "Favorites"
      }, defaults.labels || {});
      const out = {
        labels: labels,
        preSearchItems: [],
        fields: [],
        searchPanelInfo: { sections: [], fields: [] },
        sections: []
      };
      const ir = normalizeIr(description);
      if (!ir || ir.tag !== "search") return out;
      const seen = new Set();
      let sectionName = "filters";
      let separatorGroup = "";

      function addItem(item) {
        if (!SEARCH_ITEM_TYPES.has(item.type))
          throw new Error("unknown search item type: " + item.type);
        if (seen.has(item.id)) return;
        seen.add(item.id);
        out.preSearchItems.push(item);
      }

      function visit(node, context) {
        if (!node) return;
        const a = node.attrs || {};
        const inFavorites = context === "favorites";
        if (node.tag === "favorites") {
          sectionName = "favorites";
          for (const child of node.children || []) visit(child, "favorites");
          sectionName = "filters";
          return;
        }
        if (node.tag === "separator") {
          separatorGroup = "/";
          return;
        }
        if (node.tag === "field" && a.name) {
          out.fields.push({
            name: a.name, string: a.string || a.name,
            filterDomain: boundedExpression(a.filter_domain || "", "field filter_domain"),
            domain: boundedExpression(a.domain || "", "field domain"),
            context: boundedExpression(a.context || "", "field context")
          });
          return;
        }
        if (node.tag === "searchpanel") {
          sectionName = "searchPanel";
          const panel = {
            field: boundedExpression(a.field || "", "searchPanel field"),
            name: a.name || a.field || "",
            label: a.string || a.field || labels.searchPanel,
            color: a.color || "",
            icon: a.icon || "",
            domain: boundedExpression(a.domain || "", "searchPanel domain"),
            disableUnselectOverride: a.disable_unselect_override === "1",
            groups: a.groups || "",
            selection: []
          };
          for (const child of node.children || []) {
            if (child.tag !== "field") continue;
            const ca = child.attrs || {};
            panel.selection.push({
              value: ca.name || "", label: ca.string || ca.name || "",
              domain: boundedExpression(ca.domain || "", "searchPanel field domain")
            });
          }
          if (panelDefaults[panel.field]) Object.assign(panel, panelDefaults[panel.field]);
          if (panel.field) {
            out.searchPanelInfo.sections.push(panel);
            out.searchPanelInfo.fields.push(panel.field);
            addItem({
              id: "searchPanel:" + panel.field, type: "searchPanel",
              name: panel.name, label: panel.label, field: panel.field,
              domain: panel.domain, context: "", separator: "", defaultValue: null,
              isDefault: false, groups: panel.groups
            });
          }
          sectionName = "filters";
          return;
        }
        if (node.tag === "filter" && a.name) {
          const domain = boundedExpression(a.domain || "", "filter domain");
          const context = boundedExpression(a.context || "", "filter context");
          const groupBy = groupByFromContext(context) || (inFavorites ? a.group_by || null : null);
          const type = inFavorites ? "favorite" : (groupBy ? "groupBy" : "filter");
          addItem({
            id: type + ":" + a.name, type: type, name: a.name,
            label: a.string || a.name, domain: domain, context: context,
            groupBy: groupBy, separator: a.separator || separatorGroup,
            defaultValue: a.default === "1" || a.default === "true"
              ? (type === "groupBy" ? groupBy : a.name) : null,
            isDefault: a.default === "1" || a.default === "true",
            date: a.date || "", groups: a.groups || "", arch: inFavorites
          });
          separatorGroup = "";
        } else if (node.tag === "groupby" && a.name) {
          addItem({
            id: "groupBy:" + a.name, type: "groupBy", name: a.name,
            label: a.string || a.name,
            domain: boundedExpression(a.domain || "", "groupby domain"),
            context: boundedExpression(a.context || "", "groupby context"),
            groupBy: a.name, separator: "", defaultValue: null,
            isDefault: a.default === "1" || a.default === "true",
            groups: a.groups || ""
          });
        } else if (node.tag === "favorites" || inFavorites) {
          /* handled by the favorites branch */
        }
        for (const child of node.children || []) visit(child, context);
      }
      visit(ir, null);
      for (const type of SEARCH_MENU_TYPES) {
        out.sections.push({
          name: type, label: labels[type],
          items: out.preSearchItems.filter((item) => item.type === type)
        });
      }
      return out;
    }
  };

  sdk.SearchArchParser = SearchArchParser;
  sdk.SearchModel = SearchModel;
  sdk.SearchManager = SearchManager;

export { SearchArchParser, SearchModel, SearchManager };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
