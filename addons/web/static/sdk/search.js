(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const SAFE_ORDER = /^[a-zA-Z_][a-zA-Z0-9_.]*(?:\s+(?:asc|desc))?(?:\s*,\s*[a-zA-Z_][a-zA-Z0-9_.]*(?:\s+(?:asc|desc))?)*$/i;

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
      this.searchIR = null;
      this.spec = { filters: [], groupbys: [], fields: [] };
      this.reset();
    }

    setSearchIR(ir) {
      this.searchIR = ir || null;
      this.spec = sdk.ArchCompiler.searchSpec(this.searchIR);
      this.activeFilters = this.spec.filters.filter((f) => f.defaultFilter).map((f) => f.name);
      this.emit();
      return this;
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
      return combine("&", nodes);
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
      const out = {};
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

  sdk.SearchManager = SearchManager;
})();
