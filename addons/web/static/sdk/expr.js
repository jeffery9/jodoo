import { Decimal } from "./decimal.js";

const sdk = { Decimal };

  const MAX_DEPTH = 128;
  const BLOCKED_PROPERTIES = new Set(["__proto__", "prototype", "constructor"]);
  const BLOCKED_MEMBERS = new Set([
    "__proto__", "prototype", "constructor", "toString", "valueOf", "toLocaleString",
    "__defineGetter__", "__defineSetter__", "__lookupGetter__", "__lookupSetter__",
    "hasOwnProperty", "isPrototypeOf", "propertyIsEnumerable"
  ]);
  const ESCAPES = { n: "\n", t: "\t", r: "\r", b: "\b", f: "\f", v: "\v", "\\": "\\", "'": "'", '"': '"' };

  function pyTruthy(value) {
    if (value == null) return false;
    if (typeof value === "boolean") return value;
    if (typeof value === "number") return value !== 0;
    if (typeof value === "string") return value.length > 0;
    if (Array.isArray(value)) return value.length > 0;
    if (typeof value === "object") {
      if (typeof value.raw_value !== "undefined" && typeof value.value !== "undefined")
        return pyTruthy(value.raw_value);
      return Object.keys(value).length > 0;
    }
    return Boolean(value);
  }

  function isFormattedRef(value) {
    return Boolean(value) && typeof value === "object" && !Array.isArray(value)
      && typeof value.raw_value !== "undefined" && typeof value.value !== "undefined";
  }

  function pyEquals(left, right) {
    if (left == null) return right == null;
    if (right == null) return false;
    if (left === right) return true;
    if (isFormattedRef(left)) return pyEquals(left.raw_value, right);
    if (isFormattedRef(right)) return pyEquals(left, right.raw_value);
    if (typeof left === "boolean" || typeof right === "boolean") {
      if (typeof left === "boolean" && typeof right === "boolean") return left === right;
      if (typeof left === "boolean" && typeof right === "number") return (left ? 1 : 0) === right;
      if (typeof right === "boolean" && typeof left === "number") return left === (right ? 1 : 0);
      return false;
    }
    if (typeof left === "number" && typeof right === "number"
        && sdk.Decimal && sdk.Decimal.equals(left, right)) return true;
    if (Array.isArray(left) && Array.isArray(right))
      return left.length === right.length && left.every((item, i) => pyEquals(item, right[i]));
    if (typeof left === "object" && typeof right === "object") {
      const a = Object.keys(left), b = Object.keys(right);
      return a.length === b.length && a.every((k) => pyEquals(left[k], right[k]));
    }
    return false;
  }

  function pyContains(container, item) {
    if (container == null) return false;
    if (typeof container === "string") return container.includes(String(item));
    if (Array.isArray(container)) return container.some((entry) => pyEquals(entry, item));
    if (typeof container === "object") return Object.prototype.hasOwnProperty.call(container, String(item));
    return false;
  }

  const BUILTINS = {
    len: (v) => (v == null ? 0 : (typeof v === "string" || Array.isArray(v) ? v.length : Object.keys(v).length)),
    str: (v) => (v == null ? "None" : (v === true ? "True" : v === false ? "False" : String(v))),
    int: (v) => parseInt(String(v), 10),
    float: (v) => parseFloat(String(v)),
    bool: (v) => pyTruthy(v),
    abs: (v) => Math.abs(Number(v) || 0),
    min: (...args) => Math.min(...(args.length === 1 && Array.isArray(args[0]) ? args[0] : args)),
    max: (...args) => Math.max(...(args.length === 1 && Array.isArray(args[0]) ? args[0] : args)),
    sum: (v) => {
      if (!Array.isArray(v)) return 0;
      return sdk.Decimal.number(v.reduce((a, b) => {
        const exact = sdk.Decimal.add(a, b == null ? 0 : b);
        return exact === null ? a : exact;
      }, { coeff: 0n, scale: 0 }));
    },
    sorted: (v) => (Array.isArray(v) ? v.slice().sort() : []),
    range: (a, b, c) => {
      const from = b === undefined ? 0 : Number(a), to = b === undefined ? Number(a) : Number(b);
      const step = c === undefined ? 1 : Number(c);
      if (step === 0) throw new Error("range() step must not be zero");
      const out = [];
      for (let v = from; step > 0 ? v < to : v > to; v += step) {
        if (out.length >= 10000) break;
        out.push(v);
      }
      return out;
    },
    round: (v, d) => sdk.Decimal.number(sdk.Decimal.round(v, Number(d || 0)))
  };

  function tokenize(input) {
    const tokens = [];
    let i = 0;
    while (i < input.length) {
      const ch = input[i];
      if (/\s/.test(ch)) { i++; continue; }
      if (ch === "'" || ch === '"') {
        const quote = ch, start = i;
        i++;
        let str = "", closed = false;
        while (i < input.length) {
          if (input[i] === quote) { i++; closed = true; break; }
          if (input[i] === "\\" && i + 1 < input.length) {
            str += ESCAPES[input[i + 1]] || input[i + 1];
            i += 2;
          } else {
            str += input[i++];
          }
        }
        if (!closed) throw new Error("Unterminated string literal at " + start);
        tokens.push(JSON.stringify(str));
        continue;
      }
      if (/[0-9]/.test(ch) || (ch === "." && /[0-9]/.test(input[i + 1] || ""))) {
        let num = "";
        while (i < input.length && /[0-9]/.test(input[i])) num += input[i++];
        if (input[i] === "." && /[0-9]/.test(input[i + 1] || "")) {
          num += input[i++];
          while (i < input.length && /[0-9]/.test(input[i])) num += input[i++];
        }
        if (input[i] === "e" || input[i] === "E") {
          let exp = input[i++];
          if (input[i] === "+" || input[i] === "-") exp += input[i++];
          if (/[0-9]/.test(input[i] || "")) {
            while (i < input.length && /[0-9]/.test(input[i])) exp += input[i++];
            num += exp;
          } else {
            i -= exp.length;
          }
        }
        tokens.push(num);
        continue;
      }
      if (/[A-Za-z_]/.test(ch)) {
        let word = "";
        while (i < input.length && /[A-Za-z0-9_]/.test(input[i])) word += input[i++];
        tokens.push(word);
        continue;
      }
      const two = input.slice(i, i + 2);
      if (["==", "!=", "<=", ">=", "//", "**"].includes(two)) { tokens.push(two); i += 2; continue; }
      if ("()[]{},.:+-*/%<>=".includes(ch)) { tokens.push(ch); i++; continue; }
      throw new Error("Unexpected character in expression: " + ch);
    }
    return tokens;
  }

  class Parser {
    constructor(tokens) { this.tokens = tokens; this.pos = 0; }
    peek(offset) { return this.tokens[this.pos + (offset || 0)]; }
    consume() { return this.tokens[this.pos++]; }
    match(token) { if (this.peek() === token) { this.pos++; return true; } return false; }
    expect(token) {
      const actual = this.consume();
      if (actual !== token) throw new Error("Expected '" + token + "', got '" + (actual || "end") + "'");
    }
    parse() {
      if (!this.tokens.length) throw new Error("Empty expression");
      const node = this.parseTernary();
      if (this.pos < this.tokens.length) throw new Error("Unexpected token: " + this.peek());
      return node;
    }
    parseTernary() {
      const first = this.parseOr();
      if (this.match("if")) {
        const condition = this.parseOr();
        this.expect("else");
        return { type: "conditional", condition: condition, ifTrue: first, ifFalse: this.parseTernary() };
      }
      return first;
    }
    parseOr() {
      let left = this.parseAnd();
      while (this.match("or")) left = { type: "logical", operator: "or", left: left, right: this.parseAnd() };
      return left;
    }
    parseAnd() {
      let left = this.parseNot();
      while (this.match("and")) left = { type: "logical", operator: "and", left: left, right: this.parseNot() };
      return left;
    }
    parseNot() {
      if (this.peek() === "not" || this.peek() === "!") {
        this.consume();
        return { type: "unary", operator: "not", operand: this.parseNot() };
      }
      return this.parseComparison();
    }
    parseComparison() {
      const left = this.parseAdditive();
      const operators = [], comparators = [];
      for (;;) {
        let op = null;
        const token = this.peek();
        if (token && ["==", "!=", "<", "<=", ">", ">="].includes(token)) { op = this.consume(); }
        else if (token === "in") { this.consume(); op = "in"; }
        else if (token === "not" && this.peek(1) === "in") { this.consume(); this.consume(); op = "not in"; }
        else if (token === "is") { this.consume(); op = this.match("not") ? "is not" : "is"; }
        if (!op) break;
        operators.push(op);
        comparators.push(this.parseAdditive());
      }
      if (!operators.length) return left;
      if (operators.length === 1 && ["==", "!=", "<", "<=", ">", ">="].includes(operators[0]))
        return { type: "binary", operator: operators[0], left: left, right: comparators[0] };
      return { type: "compare", left: left, operators: operators, comparators: comparators };
    }
    parseAdditive() {
      let left = this.parseMultiplicative();
      while (this.peek() === "+" || this.peek() === "-") {
        const op = this.consume();
        left = { type: "binary", operator: op, left: left, right: this.parseMultiplicative() };
      }
      return left;
    }
    parseMultiplicative() {
      let left = this.parseUnary();
      while (["*", "/", "//", "%"].includes(this.peek())) {
        const op = this.consume();
        left = { type: "binary", operator: op, left: left, right: this.parseUnary() };
      }
      return left;
    }
    parseUnary() {
      if (this.peek() === "-") { this.consume(); return { type: "unary", operator: "-", operand: this.parseUnary() }; }
      if (this.peek() === "+") { this.consume(); return { type: "unary", operator: "+", operand: this.parseUnary() }; }
      return this.parsePower();
    }
    parsePower() {
      const base = this.parsePostfix();
      if (this.match("**")) return { type: "binary", operator: "**", left: base, right: this.parseUnary() };
      return base;
    }
    parsePostfix() {
      let node = this.parsePrimary();
      for (;;) {
        if (this.match(".")) {
          const prop = this.consume();
          if (!prop || !/^[A-Za-z_][A-Za-z0-9_]*$/.test(prop)) throw new Error("Invalid property name");
          node = { type: "member", object: node, property: prop };
        } else if (this.peek() === "(") {
          node = this.parseCall(node);
        } else if (this.match("[")) {
          const index = this.parseTernary();
          this.expect("]");
          node = { type: "index", object: node, index: index };
        } else break;
      }
      return node;
    }
    parseCall(callee) {
      this.expect("(");
      const args = [], kwargs = {};
      while (this.peek() && this.peek() !== ")") {
        const token = this.peek();
        const isKw = /^[A-Za-z_][A-Za-z0-9_]*$/.test(token) && this.peek(1) === "=";
        if (isKw) {
          const name = this.consume();
          this.consume();
          kwargs[name] = this.parseTernary();
        } else args.push(this.parseTernary());
        if (!this.match(",")) break;
      }
      this.expect(")");
      return { type: "call", callee: callee, args: args, kwargs: kwargs };
    }
    parsePrimary() {
      const token = this.peek();
      if (!token) throw new Error("Unexpected end of expression");
      if (token === "{") return this.parseDictionary();
      if (token === "[") return this.parseArray();
      if (token === "(") return this.parseTuple();
      this.consume();
      if ((token.startsWith('"') && token.endsWith('"')) || (token.startsWith("'") && token.endsWith("'"))) {
        return { type: "literal", value: JSON.parse(token) };
      }
      if (token === "True") return { type: "literal", value: true };
      if (token === "False") return { type: "literal", value: false };
      if (token === "None") return { type: "literal", value: null };
      if (/^(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?$/.test(token))
        return { type: "literal", value: /[.eE]/.test(token) ? parseFloat(token) : parseInt(token, 10) };
      if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(token)) return { type: "identifier", name: token };
      throw new Error("Unexpected token: " + token);
    }
    parseDictionary() {
      this.expect("{");
      const properties = Object.create(null);
      while (this.peek() && this.peek() !== "}") {
        let key = this.consume();
        if ((key.startsWith('"') && key.endsWith('"')) || (key.startsWith("'") && key.endsWith("'")))
          key = JSON.parse(key);
        this.expect(":");
        Object.defineProperty(properties, String(key), {
          value: this.parseTernary(), enumerable: true, configurable: true, writable: true
        });
        if (!this.match(",")) break;
      }
      this.expect("}");
      return { type: "dictionary", properties: properties };
    }
    parseArray() {
      this.expect("[");
      const elements = [];
      while (this.peek() && this.peek() !== "]") {
        elements.push(this.parseTernary());
        if (!this.match(",")) break;
      }
      this.expect("]");
      return { type: "array", elements: elements };
    }
    parseTuple() {
      this.expect("(");
      if (this.match(")")) return { type: "array", elements: [] };
      const first = this.parseTernary();
      if (this.match(")")) return first;
      const elements = [first];
      this.match(",");
      while (this.peek() && this.peek() !== ")") {
        elements.push(this.parseTernary());
        if (!this.match(",")) break;
      }
      this.expect(")");
      return { type: "array", elements: elements };
    }
  }

  function member(object, property) {
    if (object == null || BLOCKED_MEMBERS.has(property) || property.startsWith("__")) return undefined;
    return object[property];
  }

  function compareOp(op, left, right) {
    if (sdk.Decimal && typeof left === "number" && typeof right === "number") {
      const c = sdk.Decimal.compare(left, right);
      if (c !== null)
        return op === "<" ? c < 0 : op === "<=" ? c <= 0 : op === ">" ? c > 0 : c >= 0;
    }
    return op === "<" ? left < right : op === "<=" ? left <= right
      : op === ">" ? left > right : left >= right;
  }

  function arithmetic(op, left, right) {
    const a = isFormattedRef(left) ? left.raw_value : left;
    const b = isFormattedRef(right) ? right.raw_value : right;
    if (typeof a !== "string" && typeof b !== "string"
        && !Array.isArray(a) && !Array.isArray(b)) {
      const opName = { "+": "add", "-": "subtract", "*": "multiply", "/": "divide" }[op];
      if (opName) {
        const exact = sdk.Decimal[opName](a, b);
        if (exact !== null) return sdk.Decimal.number(exact);
      }
      if (op === "//" || op === "%") {
        const x = sdk.Decimal.parse(a == null ? 0 : a);
        const y = sdk.Decimal.parse(b == null ? 0 : b);
        const ratio = x && y ? sdk.Decimal.divide(x, y) : null;
        if (ratio !== null) {
          const quotient = Math.floor(sdk.Decimal.number(ratio));
          if (op === "//") return quotient;
          return sdk.Decimal.number(sdk.Decimal.subtract(x, sdk.Decimal.multiply(y, quotient)));
        }
      }
    }
    switch (op) {
      case "+":
        if (typeof a === "string" || typeof b === "string") return String(a == null ? "" : a) + String(b == null ? "" : b);
        if (Array.isArray(a) && Array.isArray(b)) return a.concat(b);
        return (a || 0) + (b || 0);
      case "-": return (a || 0) - (b || 0);
      case "*": return (a || 0) * (b || 0);
      case "/": return (a || 0) / (b || 0);
      case "//": return Math.floor((a || 0) / (b || 0));
      case "%": return ((a || 0) % (b || 0) + (b || 0)) % (b || 0);
      case "**": return (a || 0) ** (b || 0);
      default: return undefined;
    }
  }

  function evaluate(node, env, depth) {
    if (!node || typeof node !== "object") return undefined;
    const d = depth || 0;
    if (d > MAX_DEPTH) throw new Error("Expression depth limit exceeded");
    switch (node.type) {
      case "literal": return node.value;
      case "identifier": {
        if (BLOCKED_PROPERTIES.has(node.name) || node.name.startsWith("__")) return undefined;
        if (!(node.name in Object.prototype) && node.name in env) return env[node.name];
        if (Object.prototype.hasOwnProperty.call(BUILTINS, node.name)) return BUILTINS[node.name];
        return undefined;
      }
      case "member": return member(evaluate(node.object, env, d + 1), node.property);
      case "index": {
        const obj = evaluate(node.object, env, d + 1), idx = evaluate(node.index, env, d + 1);
        return obj == null ? undefined : obj[idx];
      }
      case "call": {
        const args = node.args.map((a) => evaluate(a, env, d + 1));
        if (node.callee.type === "member") {
          const target = evaluate(node.callee.object, env, d + 1);
          const fn = member(target, node.callee.property);
          if (typeof fn === "function") return fn.apply(target, args);
          return undefined;
        }
        const fn = evaluate(node.callee, env, d + 1);
        return typeof fn === "function" ? fn.apply(null, args) : undefined;
      }
      case "unary": {
        const value = evaluate(node.operand, env, d + 1);
        if (node.operator === "not") return !pyTruthy(value);
        if (node.operator === "-") return sdk.Decimal.number(
          sdk.Decimal.subtract(0, value == null ? 0 : value));
        return Number(value) || 0;
      }
      case "logical": {
        const left = evaluate(node.left, env, d + 1);
        return node.operator === "and"
          ? (pyTruthy(left) ? evaluate(node.right, env, d + 1) : left)
          : (pyTruthy(left) ? left : evaluate(node.right, env, d + 1));
      }
      case "binary": {
        const left = evaluate(node.left, env, d + 1), right = evaluate(node.right, env, d + 1);
        switch (node.operator) {
          case "==": return pyEquals(left, right);
          case "!=": return !pyEquals(left, right);
          case "<": return compareOp("<", left, right);
          case "<=": return compareOp("<=", left, right);
          case ">": return compareOp(">", left, right);
          case ">=": return compareOp(">=", left, right);
          default: return arithmetic(node.operator, left, right);
        }
      }
      case "compare": {
        let left = evaluate(node.left, env, d + 1);
        for (let i = 0; i < node.operators.length; i++) {
          const right = evaluate(node.comparators[i], env, d + 1), op = node.operators[i];
          let ok = false;
          if (op === "==") ok = pyEquals(left, right);
          else if (op === "!=") ok = !pyEquals(left, right);
          else if (op === "<") ok = compareOp("<", left, right);
          else if (op === "<=") ok = compareOp("<=", left, right);
          else if (op === ">") ok = compareOp(">", left, right);
          else if (op === ">=") ok = compareOp(">=", left, right);
          else if (op === "in") ok = pyContains(right, left);
          else if (op === "not in") ok = !pyContains(right, left);
          else if (op === "is" || op === "is not") {
            ok = (left === right || (left == null && right == null));
            if (op === "is not") ok = !ok;
          }
          if (!ok) return false;
          left = right;
        }
        return true;
      }
      case "conditional":
        return pyTruthy(evaluate(node.condition, env, d + 1))
          ? evaluate(node.ifTrue, env, d + 1) : evaluate(node.ifFalse, env, d + 1);
      case "dictionary": {
        const out = {};
        for (const key of Object.keys(node.properties))
          Object.defineProperty(out, key, { value: evaluate(node.properties[key], env, d + 1), enumerable: true, writable: true });
        return out;
      }
      case "array": return node.elements.map((e) => evaluate(e, env, d + 1));
      default: return undefined;
    }
  }

  const Expression = {
    parse(text) { return new Parser(tokenize(String(text == null ? "" : text))).parse(); },
    evaluate: evaluate,
    isTruthy: pyTruthy,
    equals: pyEquals,
    tokenize: tokenize
  };

  sdk.Expression = Expression;
  sdk.pyTruthy = pyTruthy;
  sdk.pyEquals = pyEquals;

export { Expression, pyTruthy, pyEquals };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
