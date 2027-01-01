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

  class EvaluationError extends Error {
    constructor(message) {
      super(message);
      this.name = "EvaluationError";
    }
  }

  function pyDate(value) {
    if (value && value.__pyType && value.date instanceof Date) return value.date;
    if (value instanceof Date) return value;
    if (typeof value === "string" && /^\d{4}-\d{2}-\d{2}/.test(value))
      return new Date(value.slice(0, 10) + "T00:00:00Z");
    return null;
  }

  function wrapDate(date, type) {
    return { __pyType: type || "PyDate", date: date };
  }

  function strftime(fmt, value) {
    const d = pyDate(value);
    if (!d) return "";
    const pad = (n) => String(n).padStart(2, "0");
    return String(fmt).replace(/%([YmdHMSw])/g, (m, c) => ({
      Y: String(d.getUTCFullYear()), m: pad(d.getUTCMonth() + 1),
      d: pad(d.getUTCDate()), H: pad(d.getUTCHours()),
      M: pad(d.getUTCMinutes()), S: pad(d.getUTCSeconds()),
      w: String(d.getUTCDay())
    })[c] || m);
  }

  const STRING_METHODS = new Set(["upper", "lower", "strip", "lstrip", "rstrip",
    "startswith", "endswith", "replace", "split", "rsplit", "join", "find",
    "rfind", "index", "count", "isdigit", "isalpha", "isalnum", "isspace",
    "title", "capitalize", "format"]);
  const SET_METHODS = new Set(["add", "discard", "remove", "union", "intersection",
    "difference", "issubset", "issuperset", "copy", "pop", "clear"]);
  const DICT_METHODS = new Set(["get", "keys", "values", "items", "copy",
    "pop", "update", "setdefault"]);
  const PYTYPE_METHODS = {
    PyDate: new Set(["strftime", "year", "month", "day", "weekday",
      "isoweekday", "replace", "today", "fromisoformat"]),
    PyDateTime: new Set(["strftime", "date", "year", "month", "day", "hour",
      "minute", "second", "weekday", "isoweekday", "replace", "now",
      "combine", "fromisoformat"]),
    PyTime: new Set(["hour", "minute", "second", "strftime", "fromisoformat"]),
    PyRelativeDelta: new Set(["years", "months", "days"]),
    PyTimeDelta: new Set(["days", "seconds", "total_seconds"])
  };
  const NAMESPACES = ["time", "datetime", "relativedelta", "timedelta",
    "context_today", "context_now", "PyDate", "PyDateTime", "PyTime",
    "PyRelativeDelta", "PyTimeDelta", "SET", "DICT", "STRING"];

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
    round: (v, d) => sdk.Decimal.number(sdk.Decimal.round(v, Number(d || 0))),
    set: (v) => {
      const items = v == null ? [] : (Array.isArray(v) ? v : (v instanceof Set ? Array.from(v) : [v]));
      const seen = new Set();
      const out = [];
      for (const item of items) {
        const key = JSON.stringify(item);
        if (!seen.has(key)) { seen.add(key); out.push(item); }
      }
      out.__pyType = "SET";
      return out;
    },
    list: (v) => (v == null ? [] : Array.from(v)),
    dict: (v) => (v && typeof v === "object" ? Object.assign({}, v) : {}),
    any: (v) => (Array.isArray(v) ? v.some(pyTruthy) : false),
    all: (v) => (Array.isArray(v) ? v.every(pyTruthy) : true)
  };

  const ALLOWED_FNS = Object.freeze([
    ...Object.keys(BUILTINS), ...NAMESPACES,
    "time.strftime", "datetime.datetime.now", "datetime.datetime.combine",
    "datetime.date.today", "PyDate.strftime", "PyDateTime.strftime",
    ...STRING_METHODS, ...SET_METHODS, ...DICT_METHODS
  ]);

  function ns(methods) {
    const out = Object.create(null);
    out.__ns = true;
    out.__methods = new Set(Object.keys(methods));
    for (const key of Object.keys(methods)) out[key] = methods[key];
    return out;
  }

  const RELATIVEDELTA_FN = (args, kwargs) => {
    const src = kwargs && Object.keys(kwargs).length ? kwargs : (args[0] || {});
    return { __pyType: "PyRelativeDelta",
      years: Number(src.years || 0), months: Number(src.months || 0),
      days: Number(src.days || 0) };
  };
  const TIMEDELTA_FN = (args, kwargs) => {
    const src = kwargs && Object.keys(kwargs).length ? kwargs : (args[0] || {});
    return { __pyType: "PyTimeDelta", days: Number(src.days || 0),
      seconds: Number(src.seconds || 0) };
  };

  const NAMESPACE_VALUES = {
    time: ns({ strftime: strftime }),
    datetime: ns({
      date: ns({
        today: () => wrapDate(new Date(), "PyDate"),
        fromisoformat: (s) => wrapDate(pyDate(s), "PyDate")
      }),
      datetime: ns({
        now: () => wrapDate(new Date(), "PyDateTime"),
        combine: (d, t) => {
          const base = pyDate(d);
          const timeStr = typeof t === "string" ? t : "";
          const match = /^(\d{1,2}):(\d{2})(?::(\d{2}))?/.exec(timeStr);
          const out = base ? new Date(base.getTime()) : new Date();
          if (match) out.setUTCHours(Number(match[1]), Number(match[2]), Number(match[3] || 0), 0);
          return wrapDate(out, "PyDateTime");
        },
        fromisoformat: (s) => wrapDate(pyDate(s), "PyDateTime")
      }),
      time: ns({ fromisoformat: (s) => ({ __pyType: "PyTime", value: String(s) }) })
    }),
    relativedelta: RELATIVEDELTA_FN,
    timedelta: TIMEDELTA_FN,
    PyDate: ns({
      today: () => wrapDate(new Date(), "PyDate"),
      fromisoformat: (s) => wrapDate(pyDate(s), "PyDate")
    }),
    PyDateTime: ns({
      now: () => wrapDate(new Date(), "PyDateTime"),
      combine: (d, t) => NAMESPACE_VALUES.datetime.__methods.has("datetime")
        ? NAMESPACE_VALUES.datetime.datetime.combine(d, t) : null,
      fromisoformat: (s) => wrapDate(pyDate(s), "PyDateTime")
    }),
    PyTime: ns({ fromisoformat: (s) => ({ __pyType: "PyTime", value: String(s) }) }),
    PyRelativeDelta: RELATIVEDELTA_FN,
    PyTimeDelta: TIMEDELTA_FN,
    SET: BUILTINS.set,
    DICT: BUILTINS.dict,
    STRING: BUILTINS.str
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

  /** ObjLookup: attribute/item access on dicts, strings, sets and typed objects. */
  function objLookup(object, key) {
    if (object == null || BLOCKED_MEMBERS.has(String(key)) || String(key).startsWith("__"))
      return undefined;
    if (object.__pyType === "PyDate" || object.__pyType === "PyDateTime") {
      const d = object.date;
      switch (key) {
        case "year": return d.getUTCFullYear();
        case "month": return d.getUTCMonth() + 1;
        case "day": return d.getUTCDate();
        case "hour": return d.getUTCHours();
        case "minute": return d.getUTCMinutes();
        case "second": return d.getUTCSeconds();
        case "weekday": return (d.getUTCDay() + 6) % 7;
        case "isoweekday": return d.getUTCDay() || 7;
        default: return undefined;
      }
    }
    if (object.__pyType === "PyRelativeDelta" || object.__pyType === "PyTimeDelta")
      return object[key];
    return object[key];
  }

  function member(object, property) { return objLookup(object, property); }

  function itemLookup(object, index) {
    if (object == null) return undefined;
    if (BLOCKED_MEMBERS.has(String(index)) || String(index).startsWith("__")) return undefined;
    if (Array.isArray(object) || typeof object === "string") {
      const i = Number(index);
      if (!Number.isInteger(i)) return object[index];
      const pos = i < 0 ? object.length + i : i;
      return pos >= 0 && pos < object.length ? object[pos] : undefined;
    }
    return objLookup(object, String(index));
  }

  function setMethod(target, name, args) {
    const items = Array.isArray(target) ? target.slice() : [];
    const other = (v) => (v == null ? [] : (Array.isArray(v) ? v : (v instanceof Set ? Array.from(v) : [v])));
    const key = (v) => JSON.stringify(v);
    const unique = (list) => {
      const seen = new Set(), out = [];
      for (const v of list) if (!seen.has(key(v))) { seen.add(key(v)); out.push(v); }
      return out;
    };
    if (name === "union") return unique(items.concat(other(args[0])));
    if (name === "intersection") {
      const keys = new Set(other(args[0]).map(key));
      return unique(items.filter((v) => keys.has(key(v))));
    }
    if (name === "difference") {
      const keys = new Set(other(args[0]).map(key));
      return unique(items.filter((v) => !keys.has(key(v))));
    }
    if (name === "issubset") return other(args[0]).every((v) => items.some((u) => key(u) === key(v)));
    if (name === "issuperset") return other(args[0]).every((v) => items.some((u) => key(u) === key(v)));
    if (name === "copy") return unique(items);
    if (name === "add") return unique(items.concat([args[0]]));
    if (name === "discard" || name === "remove") return items.filter((v) => key(v) !== key(args[0]));
    if (name === "pop") return items.length ? items[0] : undefined;
    if (name === "clear") return [];
    return undefined;
  }

  function stringMethod(target, name, args) {
    const s = String(target);
    const arg = (i) => (args[i] === undefined ? "" : String(args[i]));
    switch (name) {
      case "upper": return s.toUpperCase();
      case "lower": return s.toLowerCase();
      case "strip": return s.trim();
      case "lstrip": return s.replace(/^\s+/, "");
      case "rstrip": return s.replace(/\s+$/, "");
      case "startswith": return s.startsWith(arg(0));
      case "endswith": return s.endsWith(arg(0));
      case "replace": return s.split(arg(0)).join(arg(1));
      case "split": return args[0] === undefined ? s.trim().split(/\s+/) : s.split(arg(0));
      case "rsplit": return args[0] === undefined ? s.trim().split(/\s+/)
        : s.split(arg(0)).reverse().map((part, i) => (i === 0 ? part : part + arg(0))).reverse();
      case "join": return (Array.isArray(args[0]) ? args[0] : []).map((v) => String(v)).join(s);
      case "find": return s.indexOf(arg(0));
      case "rfind": return s.lastIndexOf(arg(0));
      case "index": {
        const pos = s.indexOf(arg(0));
        if (pos < 0) throw new EvaluationError("Invalid Function Call: index");
        return pos;
      }
      case "count": return s.split(arg(0)).length - 1;
      case "isdigit": return /^\d+$/.test(s);
      case "isalpha": return /^[A-Za-z]+$/.test(s);
      case "isalnum": return /^[A-Za-z0-9]+$/.test(s);
      case "isspace": return /^\s+$/.test(s);
      case "title": return s.replace(/\b\w/g, (c) => c.toUpperCase());
      case "capitalize": return s.charAt(0).toUpperCase() + s.slice(1).toLowerCase();
      case "format": return s.replace(/\{(\w*)\}/g, (m, key) => (
        key === "" ? arg(0) : String(args[Number(key)] !== undefined ? args[Number(key)] : (args[0] && args[0][key])
      )));
      default: throw new EvaluationError("Invalid Function Call: " + name);
    }
  }

  function dictMethod(target, name, args) {
    const copy = Object.assign({}, target);
    switch (name) {
      case "get": return Object.prototype.hasOwnProperty.call(copy, String(args[0]))
        ? copy[String(args[0])] : args[1];
      case "keys": return Object.keys(copy);
      case "values": return Object.values(copy);
      case "items": return Object.keys(copy).map((k) => [k, copy[k]]);
      case "copy": return copy;
      case "pop": {
        const key = String(args[0]);
        const value = copy[key];
        delete copy[key];
        return value;
      }
      case "update": return Object.assign(copy, args[0] && typeof args[0] === "object" ? args[0] : {});
      case "setdefault": {
        const key = String(args[0]);
        if (!Object.prototype.hasOwnProperty.call(copy, key)) copy[key] = args[1];
        return copy[key];
      }
      default: throw new EvaluationError("Invalid Function Call: " + name);
    }
  }

  function callMethod(target, property, args, kwargs) {
    const type = target && target.__pyType;
    if (type && PYTYPE_METHODS[type]) {
      if (PYTYPE_METHODS[type].has(property)) {
        if (type === "PyDate" || type === "PyDateTime") {
          const d = target.date;
          if (property === "strftime") return strftime(args[0], target);
          if (property === "date") return wrapDate(new Date(d.getTime()), "PyDate");
          if (property === "today") return wrapDate(new Date(), "PyDate");
          if (property === "fromisoformat") return wrapDate(pyDate(args[0]), type);
        }
        return undefined;
      }
      throw new EvaluationError("Invalid Function Call: " + property);
    }
    if (target && target.__ns) {
      if (!target.__methods.has(property))
        throw new EvaluationError("Invalid Function Call: " + property);
      const fn = target[property];
      if (typeof fn === "function") return fn.apply(target, args.concat(kwargs && Object.keys(kwargs).length ? [kwargs] : []));
      if (fn && fn.__ns) return fn;
      return fn;
    }
    if (typeof target === "string") {
      if (!STRING_METHODS.has(property)) throw new EvaluationError("Invalid Function Call: " + property);
      return stringMethod(target, property, args);
    }
    if (type === "SET" || Array.isArray(target) && target.__pyType === "SET") {
      if (!SET_METHODS.has(property)) throw new EvaluationError("Invalid Function Call: " + property);
      return setMethod(target, property, args);
    }
    if (target && typeof target === "object") {
      if (!DICT_METHODS.has(property)) throw new EvaluationError("Invalid Function Call: " + property);
      return dictMethod(target, property, args);
    }
    throw new EvaluationError("Invalid Function Call: " + property);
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

  function dateDelta(base, delta, sign) {
    const d = pyDate(base);
    if (!d || !delta || !delta.__pyType) return null;
    const mult = sign < 0 ? -1 : 1;
    const out = new Date(d.getTime());
    if (delta.__pyType === "PyRelativeDelta") {
      out.setUTCFullYear(out.getUTCFullYear() + mult * Number(delta.years || 0));
      out.setUTCMonth(out.getUTCMonth() + mult * Number(delta.months || 0));
      out.setUTCDate(out.getUTCDate() + mult * Number(delta.days || 0));
    } else if (delta.__pyType === "PyTimeDelta") {
      out.setUTCDate(out.getUTCDate() + mult * Number(delta.days || 0));
      out.setUTCSeconds(out.getUTCSeconds() + mult * Number(delta.seconds || 0));
    } else return null;
    return wrapDate(out, base.__pyType || "PyDate");
  }

  function arithmetic(op, left, right) {
    const a = isFormattedRef(left) ? left.raw_value : left;
    const b = isFormattedRef(right) ? right.raw_value : right;
    if (op === "+" || op === "-") {
      const shifted = dateDelta(a, b, op === "+" ? 1 : -1);
      if (shifted) return shifted;
    }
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

  function evalNode(node, env, depth, options) {
    if (!node || typeof node !== "object") return undefined;
    const d = depth || 0;
    if (d > MAX_DEPTH) throw new Error("Expression depth limit exceeded");
    const ev = (n) => evalNode(n, env, d + 1, options);
    const allowEnvFunctions = Boolean(options && options.allowEnvFunctions);
    switch (node.type) {
      case "literal": return node.value;
      case "identifier": {
        if (BLOCKED_PROPERTIES.has(node.name) || node.name.startsWith("__"))
          throw new EvaluationError("Invalid Function Call: " + node.name);
        if (!(node.name in Object.prototype) && node.name in env) return env[node.name];
        if (Object.prototype.hasOwnProperty.call(NAMESPACE_VALUES, node.name))
          return NAMESPACE_VALUES[node.name];
        if (Object.prototype.hasOwnProperty.call(BUILTINS, node.name)) return BUILTINS[node.name];
        return undefined;
      }
      case "member": return member(ev(node.object), node.property);
      case "index": {
        const obj = ev(node.object), idx = ev(node.index);
        return itemLookup(obj, idx);
      }
      case "call": {
        const args = node.args.map(ev);
        const kwargs = {};
        for (const key of Object.keys(node.kwargs)) kwargs[key] = ev(node.kwargs[key]);
        const hasKw = Object.keys(kwargs).length > 0;
        if (node.callee.type === "member") {
          const target = ev(node.callee.object);
          const prop = node.callee.property;
          if (allowEnvFunctions && !BLOCKED_MEMBERS.has(prop) && !prop.startsWith("__")
              && target != null && typeof target[prop] === "function")
            return target[prop].apply(target, args);
          if (allowEnvFunctions) return undefined;
          return callMethod(target, prop, args, kwargs);
        }
        if (node.callee.type !== "identifier")
          throw new EvaluationError("Invalid Function Call: expression");
        const name = node.callee.name;
        const allowed = allowEnvFunctions
          ? !BLOCKED_PROPERTIES.has(name) && !name.startsWith("__")
          : ALLOWED_FNS.includes(name);
        if (!allowed) throw new EvaluationError("Invalid Function Call: " + name);
        if (name === "context_today" || name === "context_now") {
          const raw = env[name];
          return wrapDate(pyDate(raw) || new Date(), name === "context_today" ? "PyDate" : "PyDateTime");
        }
        const fn = name === "relativedelta" || name === "timedelta"
          ? NAMESPACE_VALUES[name] : (env[name] || BUILTINS[name]);
        if (typeof fn !== "function") {
          if (allowEnvFunctions) return undefined;
          throw new EvaluationError("Invalid Function Call: " + name);
        }
        return fn.apply(null, (name === "relativedelta" || name === "timedelta") && hasKw
          ? [args, kwargs] : args);
      }
      case "unary": {
        const value = ev(node.operand);
        if (node.operator === "not") return !pyTruthy(value);
        if (node.operator === "-") return sdk.Decimal.number(
          sdk.Decimal.subtract(0, value == null ? 0 : value));
        return Number(value) || 0;
      }
      case "logical": {
        const left = ev(node.left);
        return node.operator === "and"
          ? (pyTruthy(left) ? ev(node.right) : left)
          : (pyTruthy(left) ? left : ev(node.right));
      }
      case "binary": {
        const left = ev(node.left), right = ev(node.right);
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
        let left = ev(node.left);
        for (let i = 0; i < node.operators.length; i++) {
          const right = ev(node.comparators[i]), op = node.operators[i];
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
        return pyTruthy(ev(node.condition)) ? ev(node.ifTrue) : ev(node.ifFalse);
      case "dictionary": {
        const out = {};
        for (const key of Object.keys(node.properties))
          Object.defineProperty(out, key, { value: ev(node.properties[key]), enumerable: true, writable: true });
        return out;
      }
      case "array": return node.elements.map(ev);
      default: return undefined;
    }
  }

  function evaluate(ast, env, options) { return evalNode(ast, env, 0, options); }

  const Expression = {
    parse(text) { return new Parser(tokenize(String(text == null ? "" : text))).parse(); },
    evaluate: evaluate,
    isTruthy: pyTruthy,
    equals: pyEquals,
    tokenize: tokenize,
    ALLOWED_FNS: ALLOWED_FNS,
    ObjLookup: objLookup,
    EvaluationError: EvaluationError
  };

  sdk.Expression = Expression;
  sdk.EvaluationError = EvaluationError;
  sdk.pyTruthy = pyTruthy;
  sdk.pyEquals = pyEquals;

export { Expression, EvaluationError, pyTruthy, pyEquals };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
