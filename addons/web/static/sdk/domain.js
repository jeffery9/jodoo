import { Decimal } from "./decimal.js";
import { pyEquals } from "./expr.js";
import { wasmDomain, setDomainApi } from "./wasm.js";

const sdk = { Decimal, pyEquals, wasmDomain };
  const LOGICAL = new Set(["&", "|", "!"]);
  const ESCAPES = { n: "\n", t: "\t", r: "\r", b: "\b", f: "\f", "\\": "\\", "'": "'", '"': '"' };

  function validLeaf(node) {
    return Array.isArray(node) && node.length >= 3 && typeof node[0] === "string"
      && typeof node[1] === "string" && !LOGICAL.has(node[0]) && !LOGICAL.has(node[1]);
  }

  function tokenize(input) {
    const tokens = [];
    let i = 0;
    while (i < input.length) {
      const ch = input[i];
      if (/\s/.test(ch)) { i++; continue; }
      if (ch === "#") { while (i < input.length && input[i] !== "\n") i++; continue; }
      if (ch === "'" || ch === '"') {
        const quote = ch, start = i;
        i++;
        let value = "", closed = false;
        while (i < input.length) {
          if (input[i] === quote) { i++; closed = true; break; }
          if (input[i] === "\\" && i + 1 < input.length) {
            value += ESCAPES[input[i + 1]] || input[i + 1];
            i += 2;
          } else value += input[i++];
        }
        if (!closed) throw new Error("Unterminated domain string at " + start);
        tokens.push({ type: "string", value: value });
        continue;
      }
      if (/[0-9]/.test(ch) || (ch === "." && /[0-9]/.test(input[i + 1] || ""))) {
        let num = "";
        while (i < input.length && /[0-9]/.test(input[i])) num += input[i++];
        if (input[i] === ".") {
          num += input[i++];
          while (i < input.length && /[0-9]/.test(input[i])) num += input[i++];
        }
        tokens.push({ type: "number", value: Number(num) });
        continue;
      }
      if (/[A-Za-z_]/.test(ch)) {
        let word = "";
        while (i < input.length && /[A-Za-z0-9_]/.test(input[i])) word += input[i++];
        tokens.push({ type: "identifier", value: word });
        continue;
      }
      if ("[](){},:+-".includes(ch)) { tokens.push({ type: "punct", value: ch }); i++; continue; }
      throw new Error("Unexpected character in domain: " + ch);
    }
    tokens.push({ type: "eof", value: null });
    return tokens;
  }

  class LiteralParser {
    constructor(tokens, env) { this.tokens = tokens; this.pos = 0; this.env = env || {}; }
    peek() { return this.tokens[this.pos]; }
    consume() { return this.tokens[this.pos++]; }
    match(type, value) {
      const t = this.peek();
      if (t.type === type && (value === undefined || t.value === value)) { this.pos++; return true; }
      return false;
    }
    expect(type, value) {
      const t = this.consume();
      if (t.type !== type || (value !== undefined && t.value !== value))
        throw new Error("Expected " + value + type + " in domain");
      return t;
    }
    document() {
      const value = this.value();
      if (this.peek().type !== "eof") throw new Error("Unexpected token after domain: " + this.peek().value);
      if (!Array.isArray(value)) throw new Error("Domain must describe a list or tuple");
      return value;
    }
    value() {
      const t = this.peek();
      if (t.type === "string" || t.type === "number") return this.consume().value;
      if (t.type === "identifier") {
        this.consume();
        if (t.value === "True" || t.value === "true") return true;
        if (t.value === "False" || t.value === "false") return false;
        if (t.value === "None" || t.value === "null") return null;
        if (Object.prototype.hasOwnProperty.call(this.env, t.value)) return this.env[t.value];
        throw new Error("Unknown domain variable: " + t.value);
      }
      if (t.type === "punct") {
        if (t.value === "[") return this.sequence("[", "]");
        if (t.value === "(") return this.sequence("(", ")");
        if (t.value === "{") return this.dictionary();
        if (t.value === "-" || t.value === "+") {
          this.consume();
          const n = this.consume();
          if (n.type !== "number") throw new Error("Unary sign must precede a number");
          return t.value === "-" ? -n.value : n.value;
        }
      }
      throw new Error("Unexpected token in domain: " + String(t.value));
    }
    sequence(open, close) {
      this.expect("punct", open);
      const out = [];
      if (this.match("punct", close)) return out;
      for (;;) {
        out.push(this.value());
        if (this.match("punct", close)) break;
        this.expect("punct", ",");
        if (this.match("punct", close)) break;
      }
      return out;
    }
    dictionary() {
      this.expect("punct", "{");
      const out = {};
      if (this.match("punct", "}")) return out;
      for (;;) {
        const key = String(this.consume().value);
        this.expect("punct", ":");
        out[key] = this.value();
        if (this.match("punct", "}")) break;
        this.expect("punct", ",");
        if (this.match("punct", "}")) break;
      }
      return out;
    }
  }

  function evaluate(node, record) {
    const kernel = sdk.wasmDomain;
    if (kernel && kernel.available()) {
      const fast = kernel.evaluate(node, record);
      if (fast !== null) return fast;
    }
    if (Array.isArray(node) && !validLeaf(node)) node = Domain.parse(node);
    if (Array.isArray(node)) {
      if (!validLeaf(node)) throw new Error("Invalid domain leaf");
      const read = (name) => (record && typeof record.get === "function" ? record.get(name) : record ? record[name] : undefined);
      const value = read(node[0]);
      const raw = node[2];
      const expected = typeof raw === "string" && raw.startsWith("$field:") ? read(raw.substring(7)) : raw;
      const equal = sdk.pyEquals(value, expected);
      const exact = sdk.Decimal && typeof value === "number" && typeof expected === "number"
        ? sdk.Decimal.compare(value, expected) : null;
      switch (node[1]) {
        case "=": return equal;
        case "!=": return !equal;
        case ">": return exact !== null ? exact > 0 : value > expected;
        case ">=": return exact !== null ? exact >= 0 : value >= expected;
        case "<": return exact !== null ? exact < 0 : value < expected;
        case "<=": return exact !== null ? exact <= 0 : value <= expected;
        case "in": return Array.isArray(expected) && expected.some((v) => sdk.pyEquals(value, v));
        case "not in": return !(Array.isArray(expected) && expected.some((v) => sdk.pyEquals(value, v)));
        case "like":
        case "ilike":
        case "=like":
        case "=ilike": {
          if (typeof value !== "string" || typeof expected !== "string") return false;
          const exact = node[1].startsWith("=");
          const ci = node[1].toLowerCase().includes("ilike");
          const source = ci ? value.toLowerCase() : value;
          const pattern = ci ? expected.toLowerCase() : expected;
          const regex = (exact ? "^" : "^.*") + pattern.split("").map((c) =>
            c === "%" ? ".*" : c === "_" ? "." : c.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
          ).join("") + (exact ? "$" : ".*$");
          return new RegExp(regex, "s").test(source);
        }
        default: throw new Error("Unsupported domain operator: " + node[1]);
      }
    }
    if (!node || typeof node !== "object" || !Array.isArray(node.operands))
      throw new Error("Invalid domain node");
    if (node.operator === "&") return node.operands.every((op) => evaluate(op, record));
    if (node.operator === "|") return node.operands.some((op) => evaluate(op, record));
    if (node.operator === "!") return !evaluate(node.operands[0], record);
    throw new Error("Unsupported logical operator: " + node.operator);
  }

  const Domain = {
    parse(domain) {
      if (!Array.isArray(domain) || !domain.length) return { operator: "&", operands: [] };
      const stack = [];
      for (let i = domain.length - 1; i >= 0; i--) {
        const term = domain[i];
        if (term === "!") {
          const operand = stack.pop();
          if (!operand) throw new Error("Invalid domain: '!' lacks operand");
          stack.push({ operator: "!", operands: [operand] });
        } else if (term === "&" || term === "|") {
          const left = stack.pop(), right = stack.pop();
          if (!left || !right) throw new Error("Invalid domain: '" + term + "' lacks operands");
          stack.push({ operator: term, operands: [left, right] });
        } else if (Array.isArray(term)) stack.push(term);
        else throw new Error("Invalid domain term: " + String(term));
      }
      return stack.length === 1 ? stack[0] : { operator: "&", operands: stack.reverse() };
    },
    toRPC(node) {
      if (Array.isArray(node) && !validLeaf(node)) node = Domain.parse(node);
      if (Array.isArray(node)) {
        if (!validLeaf(node)) throw new Error("Invalid domain leaf");
        return [node];
      }
      if (!node || !Array.isArray(node.operands) || !LOGICAL.has(node.operator))
        throw new Error("Invalid domain node");
      if (node.operator === "!") return ["!"].concat(Domain.toRPC(node.operands[0]));
      if (!node.operands.length) return [];
      if (node.operands.length === 1) return Domain.toRPC(node.operands[0]);
      const prefix = new Array(node.operands.length - 1).fill(node.operator);
      return prefix.concat(...node.operands.map((op) => Domain.toRPC(op)));
    },
    parseString(text, env) {
      if (text == null) return [];
      const trimmed = String(text).trim();
      if (!trimmed || trimmed === "[]" || trimmed === "()") return [];
      return new LiteralParser(tokenize(trimmed), env).document();
    },
    evaluate: evaluate
  };

  sdk.Domain = Domain;
  setDomainApi(Domain);

export { Domain };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
