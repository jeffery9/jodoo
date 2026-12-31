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

  /**
   * Evaluates Odoo search view semantics: filter domains, separator groups,
   * text search over declared fields, groupby and URL-serializable state.
   */
  class SearchManager {
    constructor(bus, options) {
      const opt = options || {};
      this.bus = bus || new sdk.EventBus();
      this.uid = Number(opt.uid) || 1;
      this.storage = opt.storage === undefined ? defaultStorage : opt.storage;
      this.model = "";
      this.userFavorites = [];
      this.favoriteSeq = 0;
      this.searchIR = null;
      this.spec = { filters: [], groupbys: [], fields: [], favorites: [] };
      this.reset();
    }

    /** Runtime injects localStorage; the semantic SDK never touches DOM globals. */
    static setStorage(storage) {
      defaultStorage = storage === undefined ? null : storage;
      return SearchManager;
    }

    setSearchIR(ir) {
      this.searchIR = ir || null;
      this.spec = sdk.ArchCompiler.searchSpec(this.searchIR);
      this.activeFilters = this.spec.filters.filter((f) => f.defaultFilter).map((f) => f.name);
      this.emit();
      return this;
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
      this.loadFavorites();
      this.emit();
      return this;
    }

    get favorites() {
      const arch = (this.spec.favorites || []).map((f) => ({
        id: "arch:" + f.name,
        name: f.string,
        arch: true,
        state: {
          text: "", filters: [], groupby: f.groupby || null, groupby2: null,
          order: "", limit: this.limit, offset: 0, aggregate: this.aggregate,
          favoriteDomain: f.domain || "", favoriteContext: f.context || ""
        }
      }));
      return arch.concat(this.userFavorites.map((f) => Object.assign({}, f, { arch: false })));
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
      this.extraDomain = fav.arch ? parseDomain(fav.state.favoriteDomain || "", this.uid) : [];
      this.extraContext = fav.arch ? parseContext(fav.state.favoriteContext || "", this.uid) : {};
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

    reset() {
      this.text = "";
      this.activeFilters = this.spec.filters.filter((f) => f.defaultFilter).map((f) => f.name);
      this.groupby = null;
      this.groupby2 = null;
      this.order = "";
      this.limit = 20;
      this.offset = 0;
      this.aggregate = "__count";
      this.activeFavorite = null;
      this.extraDomain = [];
      this.extraContext = {};
      this.emit();
      return this;
    }

    emit() { this.bus.emit("search:changed", this.serialize()); }

    setText(text) {
      this.text = String(text == null ? "" : text).trim().slice(0, 200);
      this.offset = 0;
      this.emit();
      return this;
    }

    toggleFilter(name) {
      const known = this.spec.filters.find((f) => f.name === name);
      if (!known) return this;
      const at = this.activeFilters.indexOf(name);
      if (at < 0) this.activeFilters.push(name);
      else this.activeFilters.splice(at, 1);
      this.offset = 0;
      this.emit();
      return this;
    }

    setGroupBy(name) {
      if (name && !this.spec.groupbys.some((g) => g.name === name)) return this;
      this.groupby = name || null;
      if (this.groupby2 && this.groupby2 === this.groupby) this.groupby2 = null;
      this.offset = 0;
      this.emit();
      return this;
    }

    setGroupBy2(name) {
      if (name && !this.spec.groupbys.some((g) => g.name === name)) return this;
      this.groupby2 = name && name !== this.groupby ? name : null;
      this.offset = 0;
      this.emit();
      return this;
    }

    setOrder(order) {
      const text = String(order == null ? "" : order).trim();
      this.order = SAFE_ORDER.test(text) ? text : "";
      this.emit();
      return this;
    }

    setLimit(limit) {
      const n = Number(limit);
      if (Number.isInteger(n) && n >= 1 && n <= 200) { this.limit = n; this.offset = 0; this.emit(); }
      return this;
    }

    setOffset(offset) {
      const n = Number(offset);
      if (Number.isInteger(n) && n >= 0) { this.offset = n; this.emit(); }
      return this;
    }

    setAggregate(aggregate) {
      const text = String(aggregate || "__count");
      if (/^[a-zA-Z_][a-zA-Z0-9_.]*$/.test(text)) { this.aggregate = text; this.emit(); }
      return this;
    }

    get activeFilterSpecs() {
      return this.spec.filters.filter((f) => this.activeFilters.includes(f.name));
    }

    get domain() {
      const nodes = [];
      const text = this.textDomain();
      if (text.length) nodes.push(text);
      const groups = [];
      let current = [];
      for (const filter of this.activeFilterSpecs) {
        if (filter.separator && current.length) { groups.push(current); current = []; }
        const leaf = parseDomain(filter.domain, this.uid);
        if (leaf.length) current.push(leaf);
      }
      if (current.length) groups.push(current);
      for (const group of groups) nodes.push(combine("|", group));
      return combine("&", nodes.concat(this.extraDomain || []));
    }

    textDomain() {
      if (!this.text) return [];
      const escaped = "'" + this.text.replace(/'/g, "''") + "'";
      const custom = this.spec.fields.filter((f) => f.filterDomain);
      if (custom.length)
        return combine("|", custom.map((f) =>
          parseDomain(f.filterDomain.replace(/self/g, escaped), this.uid)));
      const names = this.spec.fields.length
        ? this.spec.fields.map((f) => f.name) : ["name"];
      return combine("|", names.map((name) => [name, "ilike", this.text]));
    }

    get context() {
      const out = Object.assign({}, this.extraContext || {});
      for (const filter of this.activeFilterSpecs)
        Object.assign(out, parseContext(filter.context, this.uid));
      return out;
    }

    serialize() {
      return {
        text: this.text,
        filters: this.activeFilters.slice(),
        groupby: this.groupby,
        groupby2: this.groupby2,
        order: this.order,
        limit: this.limit,
        offset: this.offset,
        aggregate: this.aggregate
      };
    }

    restore(state) {
      const s = state && typeof state === "object" ? state : {};
      this.reset();
      this.setText(s.text || "");
      for (const name of Array.isArray(s.filters) ? s.filters : [])
        if (this.spec.filters.some((f) => f.name === name) && !this.activeFilters.includes(name))
          this.activeFilters.push(name);
      this.setGroupBy(s.groupby || null);
      this.setGroupBy2(s.groupby2 || null);
      this.setOrder(s.order || "");
      this.setLimit(s.limit == null ? 20 : s.limit);
      this.setOffset(s.offset == null ? 0 : s.offset);
      this.setAggregate(s.aggregate || "__count");
      return this;
    }
  }

  /**
   * JWC-SURF-002 / §8.3 `search_item`, `search_item_type_domain`:
   * Bounded Odoo `<search>` arch parser emitting the canonical
   * `{labels, preSearchItems, searchPanelInfo, sections}` shape.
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
          separatorGroup = "/" + (out.preSearchItems.length + 1);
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
          const groupBy = groupByFromContext(context);
          const type = inFavorites ? "favorite" : (groupBy ? "groupBy" : "filter");
          addItem({
            id: type + ":" + a.name, type: type, name: a.name,
            label: a.string || a.name, domain: domain, context: context,
            groupBy: groupBy, separator: a.separator || separatorGroup,
            defaultValue: a.default === "1" || a.default === "true"
              ? (type === "groupBy" ? groupBy : a.name) : null,
            isDefault: a.default === "1" || a.default === "true",
            date: a.date || "", groups: a.groups || ""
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

  /**
   * JWC-SURF-002 / §8.3 `search_query_state`, `search_menu_types`:
   * Canonical query and search-item state with stable item identity,
   * `_groupBy`, ACL-scoped `ir.filters` favorites and deep-link restore.
   */
  class SearchModel {
    constructor(options) {
      const opt = options || {};
      this.bus = opt.bus || new sdk.EventBus();
      this.uid = Number(opt.uid) || 1;
      this.parsed = { labels: {}, preSearchItems: [], searchPanelInfo: { sections: [], fields: [] }, sections: [] };
      this.items = new Map();
      this.irFilters = [];
      this.freeText = "";
      this.order = "";
      this.limit = opt.limit || 20;
      this.offset = 0;
      this.searchPanel = Object.create(null);
      this.extraDomain = [];
      this.extraContext = {};
    }

    loadArch(description, fields, searchDefaults, searchPanelDefaults) {
      this._fields = Array.isArray(fields) ? fields : [];
      this.parsed = SearchArchParser.parse(description, fields, searchDefaults, searchPanelDefaults);
      this.items.clear();
      for (const item of this.parsed.preSearchItems) {
        if (item.isDefault) this.items.set(item.id, Object.assign({}, item));
      }
      this.emit();
      return this;
    }

    /** Applies ir.filters visibility scoping: private records are visible only to their owner. */
    loadIrFilters(records) {
      const list = Array.isArray(records) ? records : [];
      this.irFilters = list.filter((r) => {
        if (!r || typeof r !== "object") return false;
        if (r.shared === true || r.is_public === true || r.public === true) return true;
        const owner = r.user_id === undefined || r.user_id === null
          ? null : (typeof r.user_id === "object" ? r.user_id[0] : r.user_id);
        if (owner !== null && Number(owner) === this.uid) return true;
        const allowed = Array.isArray(r.user_ids) ? r.user_ids : [];
        if (allowed.length)
          return allowed.some((u) => Number(typeof u === "object" && u !== null ? u[0] : u) === this.uid);
        return owner === null;
      }).map((r) => ({
        id: "favorite:" + r.id, recordId: r.id,
        name: r.name || "", domain: boundedExpression(r.domain || "[]", "ir.filters domain"),
        context: boundedExpression(r.context || "{}", "ir.filters context"),
        sort: r.sort || "", isDefault: Boolean(r.is_default),
        userId: r.user_id === undefined ? null : r.user_id,
        shared: Boolean(r.shared || r.is_public || r.public)
      }));
      for (const fav of this.irFilters) {
        const existing = this.parsed.preSearchItems.find((i) => i.id === fav.id);
        if (existing) continue;
        this.parsed.preSearchItems.push({
          id: fav.id, type: "favorite", name: fav.name,
          label: fav.name, domain: fav.domain, context: fav.context,
          groupBy: null, separator: "", defaultValue: null,
          isDefault: fav.isDefault, groups: ""
        });
      }
      for (const fav of this.irFilters)
        if (fav.isDefault) this.items.set(fav.id, this.itemById(fav.id));
      this.emit();
      return this;
    }

    itemById(id) {
      return this.parsed.preSearchItems.find((item) => item.id === id) || null;
    }

    get activeItems() {
      return Array.from(this.items.values());
    }

    get _groupBy() {
      const out = [];
      for (const item of this.items.values()) {
        if (item.type !== "groupBy" || !item.groupBy) continue;
        if (!out.includes(item.groupBy)) out.push(item.groupBy);
      }
      return out;
    }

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

    setFreeText(text) {
      this.freeText = String(text == null ? "" : text).trim().slice(0, 200);
      this.offset = 0;
      this.emit();
      return this;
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

    freeTextDomain() {
      if (!this.freeText) return [];
      const escaped = "'" + this.freeText.replace(/'/g, "''") + "'";
      const fields = (Array.isArray(this._fields) ? this._fields : [])
        .filter((f) => f && f.filterDomain);
      if (fields.length)
        return combine("|", fields.map((f) =>
          parseDomain(f.filterDomain.replace(/self/g, escaped), this.uid)));
      return ["|", ["name", "ilike", this.freeText], ["display_name", "ilike", this.freeText]];
    }

    get domain() {
      const nodes = [];
      const text = this.freeTextDomain();
      if (text.length) nodes.push(text);
      const parts = [];
      for (const item of this.items.values()) {
        const leaf = parseDomain(item.domain, this.uid);
        if (leaf.length) parts.push(leaf);
      }
      for (const [field, values] of Object.entries(this.searchPanel)) {
        const panel = this.parsed.searchPanelInfo.sections.find((s) => s.field === field);
        if (!panel) continue;
        const selected = panel.selection.filter((s) => values.includes(s.value));
        const leaves = selected.map((s) => parseDomain(s.domain || "[" +
          JSON.stringify([field, "=", s.value]) + "]", this.uid)).filter((d) => d.length);
        if (leaves.length) parts.push(combine("|", leaves));
      }
      if (parts.length) nodes.push(combine("&", parts));
      if (this.extraDomain && this.extraDomain.length) nodes.push(this.extraDomain);
      return combine("&", nodes);
    }

    get context() {
      const out = Object.assign({}, this.extraContext || {});
      const groupBy = this._groupBy;
      if (groupBy.length) out.group_by = groupBy.join(",");
      for (const item of this.items.values())
        Object.assign(out, parseContext(item.context, this.uid));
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
        searchPanel: Object.assign({}, this.searchPanel)
      };
    }

    serialize() { return this.queryState; }

    restore(state) {
      const s = state && typeof state === "object" ? state : {};
      this.items.clear();
      this.freeText = "";
      this.order = "";
      this.offset = 0;
      this.searchPanel = Object.create(null);
      if (Array.isArray(s.items)) {
        for (const id of s.items) {
          const item = this.itemById(id);
          if (item && !this.items.has(id)) this.items.set(id, Object.assign({}, item));
        }
      }
      if (Array.isArray(s._groupBy) && this._groupBy.length === 0) {
        for (const field of s._groupBy) {
          const item = this.parsed.preSearchItems.find((i) =>
            i.type === "groupBy" && i.groupBy === field);
          if (item) this.items.set(item.id, Object.assign({}, item));
        }
      }
      this.setFreeText(s.freeText || "");
      this.setOrder(s.order || "");
      this.setPage(s.limit == null ? 20 : s.limit, s.offset == null ? 0 : s.offset);
      for (const [field, values] of Object.entries(s.searchPanel || {}))
        this.setSearchPanelSelection(field, values);
      this.emit();
      return this;
    }

    emit() { this.bus.emit("search:changed", this.serialize()); }
  }

  sdk.SearchArchParser = SearchArchParser;
  sdk.SearchModel = SearchModel;
  sdk.SearchManager = SearchManager;

export { SearchArchParser, SearchModel, SearchManager };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
