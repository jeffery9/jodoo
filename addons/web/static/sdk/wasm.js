const sdk = {};
  const DOMAIN_BASE = 0x1000;
  const RECORD_BASE = 0x4000;
  const LEAF_OPS = { "=": 4, "!=": 5, "<": 6, "<=": 7, ">": 8, ">=": 9 };
  const LOGICAL_OPS = { "&": 1, "|": 2, "!": 3 };

  const I32_MIN = -2147483648;
  const I32_MAX = 2147483647;

  function numeric(value) {
    if (typeof value === "boolean") return value ? 1 : 0;
    if (typeof value === "number" && Number.isInteger(value)
        && value >= I32_MIN && value <= I32_MAX) return value;
    return null;
  }

  /** WebAssembly MVP domain kernel with automatic fallback to the pure JS evaluator. */
  class WasmDomain {
    constructor() { this.exports = null; }

    attach(exports) {
      if (!exports || typeof exports.prefix_eval !== "function"
          || typeof exports.eval_leaf !== "function"
          || typeof exports.combine !== "function"
          || !exports.memory || !exports.memory.buffer)
        throw new Error("invalid WebAssembly kernel exports");
      this.exports = exports;
      return this;
    }

    available() { return this.exports !== null; }

    async load(url) {
      if (typeof fetch !== "function" || typeof WebAssembly === "undefined") return false;
      try {
        const response = await fetch(url || "/web/wasm/domain.wasm");
        if (!response.ok) return false;
        const bytes = await response.arrayBuffer();
        if (!WebAssembly.validate(bytes)) return false;
        const module = await WebAssembly.instantiate(bytes);
        this.attach(module.instance.exports);
        return true;
      } catch (e) { return false; }
    }

    evalLeaf(op, lhs, rhs) {
      return this.exports ? this.exports.eval_leaf(op, lhs, rhs) : null;
    }

    combine(op, a, b) {
      return this.exports ? this.exports.combine(op, a, b) : null;
    }

    /** Returns true/false from the kernel, or null to request JavaScript fallback. */
    evaluate(node, record) {
      if (!this.exports || !WasmDomain.domainApi) return null;
      let flat;
      try {
        const leaf = Array.isArray(node) && node.length >= 3
          && typeof node[0] === "string" && typeof node[1] === "string"
          && !LOGICAL_OPS[node[0]];
        flat = leaf ? [node] : WasmDomain.domainApi.toRPC(WasmDomain.domainApi.parse(node));
      } catch (e) { return null; }
      if (!flat.length) return true;

      const words = [];
      const fieldIds = new Map();
      for (const term of flat) {
        if (typeof term === "string") {
          const op = LOGICAL_OPS[term];
          if (!op) return null;
          words.push(op, 0, 0);
          continue;
        }
        if (!Array.isArray(term) || term.length < 3) return null;
        const leafOp = LEAF_OPS[term[1]];
        const value = numeric(term[2]);
        if (!leafOp || value === null) return null;
        const field = String(term[0]);
        if (!fieldIds.has(field)) fieldIds.set(field, fieldIds.size + 1);
        words.push(leafOp, fieldIds.get(field), value);
      }
      if (words.length > 2048) return null;

      const recWords = [fieldIds.size];
      for (const [field, id] of fieldIds) {
        const raw = record && typeof record.get === "function"
          ? record.get(field) : record ? record[field] : undefined;
        const value = numeric(raw);
        if (value === null) return null;
        recWords.push(id, value);
      }
      if (recWords.length > 2048) return null;

      try {
        const mem = new Int32Array(this.exports.memory.buffer);
        mem.set(words, DOMAIN_BASE / 4);
        mem.set(recWords, RECORD_BASE / 4);
        const result = this.exports.prefix_eval(DOMAIN_BASE, words.length,
          RECORD_BASE, recWords.length);
        if (result === 1) return true;
        if (result === 0) return false;
      } catch (e) { return null; }
      return null;
    }
  }

  sdk.WasmDomain = WasmDomain;
  const wasmDomain = new WasmDomain();
  sdk.wasmDomain = wasmDomain;
  function setDomainApi(api) { WasmDomain.domainApi = api; }
  sdk.setDomainApi = setDomainApi;

export { WasmDomain, wasmDomain, setDomainApi };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
