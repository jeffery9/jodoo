const sdk = {};
  const MAX_SCALE = 18;
  const DECIMAL_RE = /^([+-]?)(\d+)(?:\.(\d+))?(?:[eE]([+-]?\d+))?$/;

  /** Parses a finite decimal into { coeff: BigInt, scale } (value = coeff / 10^scale). */
  function parse(value) {
    if (value && typeof value === "object" && typeof value.coeff === "bigint"
        && Number.isInteger(value.scale) && value.scale >= 0 && value.scale <= MAX_SCALE)
      return value;
    if (typeof value === "boolean") return { coeff: value ? 1n : 0n, scale: 0 };
    if (typeof value === "bigint") return { coeff: value, scale: 0 };
    if (typeof value !== "number" && typeof value !== "string") return null;
    const text = typeof value === "number"
      ? (Number.isFinite(value) ? String(value) : "")
      : String(value).trim();
    const m = DECIMAL_RE.exec(text);
    if (!m) return null;
    const exp = m[4] ? Number(m[4]) : 0;
    if (!Number.isInteger(exp) || Math.abs(exp) > 100) return null;
    const frac = m[3] || "";
    let scale = frac.length - exp;
    let digits = m[2] + frac;
    if (scale < 0) { digits += "0".repeat(-scale); scale = 0; }
    if (scale > MAX_SCALE) return null;
    return { coeff: BigInt(digits) * (m[1] === "-" ? -1n : 1n), scale: scale };
  }

  function align(a, b) {
    const scale = Math.max(a.scale, b.scale);
    return {
      a: a.coeff * 10n ** BigInt(scale - a.scale),
      b: b.coeff * 10n ** BigInt(scale - b.scale),
      scale: scale
    };
  }

  function halveUp(coeff, drop) {
    const divisor = 10n ** BigInt(drop);
    let q = coeff / divisor;
    const rem = coeff % divisor;
    const negative = coeff < 0n;
    if ((negative ? -rem : rem) * 2n >= divisor) q += negative ? -1n : 1n;
    return q;
  }

  function quantize(value, digits) {
    const d = parse(value);
    const scale = Number(digits);
    if (!d || !Number.isInteger(scale) || scale < 0 || scale > MAX_SCALE) return null;
    const coeff = scale >= d.scale
      ? d.coeff * 10n ** BigInt(scale - d.scale)
      : halveUp(d.coeff, d.scale - scale);
    return { coeff: coeff, scale: scale };
  }

  function add(left, right) {
    const a = parse(left), b = parse(right);
    if (!a || !b) return null;
    const x = align(a, b);
    return { coeff: x.a + x.b, scale: x.scale };
  }

  function subtract(left, right) {
    const a = parse(left), b = parse(right);
    if (!a || !b) return null;
    const x = align(a, b);
    return { coeff: x.a - x.b, scale: x.scale };
  }

  function multiply(left, right) {
    const a = parse(left), b = parse(right);
    if (!a || !b) return null;
    let scale = a.scale + b.scale;
    let coeff = a.coeff * b.coeff;
    if (scale > MAX_SCALE) { coeff = halveUp(coeff, scale - MAX_SCALE); scale = MAX_SCALE; }
    return { coeff: coeff, scale: scale };
  }

  /** Halves and divides with HALF_UP quantization; returns null for a zero divisor. */
  function divide(left, right, digits) {
    const a = parse(left), b = parse(right);
    if (!a || !b || b.coeff === 0n) return null;
    const scale = digits === undefined ? MAX_SCALE : Number(digits);
    if (!Number.isInteger(scale) || scale < 0 || scale > MAX_SCALE) return null;
    let num = a.coeff * 10n ** BigInt(scale + b.scale);
    const den = b.coeff * 10n ** BigInt(a.scale);
    const negative = (num < 0n) !== (den < 0n);
    num = num < 0n ? -num : num;
    const d = den < 0n ? -den : den;
    let q = num / d;
    if ((num % d) * 2n >= d) q += 1n;
    return { coeff: negative ? -q : q, scale: scale };
  }

  function compare(left, right) {
    const a = parse(left), b = parse(right);
    if (!a || !b) return null;
    const x = align(a, b);
    return x.a < x.b ? -1 : (x.a > x.b ? 1 : 0);
  }

  function equals(left, right) {
    const c = compare(left, right);
    return c !== null && c === 0;
  }

  function number(value) {
    const d = parse(value);
    return d === null ? 0 : Number(d.coeff) / 10 ** d.scale;
  }

  /** Exact plain decimal string with fixed digits, HALF_UP (Odoo float_round). */
  function format(value, digits) {
    const d = quantize(value, digits);
    if (!d) return "";
    const neg = d.coeff < 0n;
    const digitsText = (neg ? -d.coeff : d.coeff).toString().padStart(d.scale + 1, "0");
    const body = d.scale > 0
      ? digitsText.slice(0, -d.scale) + "." + digitsText.slice(-d.scale)
      : digitsText;
    return (neg && d.coeff !== 0n ? "-" : "") + body;
  }

  const Decimal = {
    MAX_SCALE: MAX_SCALE,
    parse: parse,
    add: add,
    subtract: subtract,
    multiply: multiply,
    divide: divide,
    round: quantize,
    compare: compare,
    equals: equals,
    number: number,
    format: format
  };
  sdk.Decimal = Decimal;

export { Decimal };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
