import { Expression, pyTruthy } from "./expr.js";
import { Domain } from "./domain.js";

const sdk = { Expression, pyTruthy, Domain };

  const MODIFIER_ATTRIBUTE_KEYS = ["invisible", "readonly", "required", "states", "attrs"];
  const DYNAMIC_KEYS = new Set(["invisible", "readonly", "required"]);

  function shortcut(value) {
    if (typeof value === "boolean") return value;
    const text = String(value == null ? "" : value).trim();
    if (!text) return false;
    if (text === "1" || text.toLowerCase() === "true") return true;
    if (text === "0" || text.toLowerCase() === "false") return false;
    return sdk.Expression.parse(text);
  }

  function applyAttrs(compiled, attrs) {
    if (!attrs || typeof attrs !== "object" || Array.isArray(attrs)) return;
    for (const key of Object.keys(attrs)) {
      if (!DYNAMIC_KEYS.has(key)) continue;
      const domain = attrs[key];
      if (Array.isArray(domain)) compiled[key] = sdk.Domain.parse(domain);
      else if (typeof domain === "boolean") compiled[key] = domain;
    }
  }

  function evalContext(record, env) {
    const base = env || {};
    return new Proxy(base, {
      has(target, prop) {
        if (typeof prop !== "string") return false;
        if (Object.prototype.hasOwnProperty.call(target, prop)) return true;
        if (prop in Object.prototype || prop.startsWith("__")) return false;
        if (!record) return false;
        return typeof record.get === "function"
          ? record.get(prop) !== undefined
          : Object.prototype.hasOwnProperty.call(record, prop);
      },
      get(target, prop) {
        if (typeof prop !== "string") return undefined;
        if (Object.prototype.hasOwnProperty.call(target, prop)) return target[prop];
        if (prop in Object.prototype || prop.startsWith("__")) return undefined;
        if (!record) return undefined;
        if (typeof record.get === "function") return record.get(prop);
        return Object.prototype.hasOwnProperty.call(record, prop) ? record[prop] : undefined;
      }
    });
  }

  function evaluateCondition(condition, record, context) {
    if (condition === undefined) return false;
    if (typeof condition === "boolean") return condition;
    if (Array.isArray(condition) || (condition.operator && !condition.type))
      return sdk.Domain.evaluate(condition, record);
    if (condition.type) return sdk.pyTruthy(sdk.Expression.evaluate(condition, context));
    return false;
  }

  const Modifier = {
    MODIFIER_ATTRIBUTE_KEYS: MODIFIER_ATTRIBUTE_KEYS,
    compile(spec) {
      const compiled = {};
      if (!spec) return compiled;
      for (const key of ["invisible", "readonly", "required"])
        if (spec[key] !== undefined) compiled[key] = shortcut(spec[key]);
      if (spec.states) {
        const domain = ["state", "not in", spec.states.split(",").map((s) => s.trim())];
        compiled.invisible = compiled.invisible === true ? true
          : compiled.invisible === undefined || compiled.invisible === false
            ? domain : { operator: "|", operands: [compiled.invisible, domain] };
      }
      if (spec.attrs) {
        if (typeof spec.attrs === "string") {
          const ast = sdk.Expression.parse(spec.attrs);
          const hasIdentifier = JSON.stringify(ast).includes('"identifier"');
          if (hasIdentifier) compiled.attrsExpr = ast;
          else applyAttrs(compiled, sdk.Expression.evaluate(ast, {}));
        } else applyAttrs(compiled, spec.attrs);
      }
      return compiled;
    },
    evaluate(compiled, record, env) {
      const context = evalContext(record, env);
      const effective = Object.assign({}, compiled);
      if (compiled.attrsExpr) {
        delete effective.attrsExpr;
        try { applyAttrs(effective, sdk.Expression.evaluate(compiled.attrsExpr, context)); }
        catch (e) { /* malformed attrs never block rendering */ }
      }
      return {
        invisible: evaluateCondition(effective.invisible, record, context),
        readonly: evaluateCondition(effective.readonly, record, context),
        required: evaluateCondition(effective.required, record, context)
      };
    }
  };

  sdk.Modifier = Modifier;

export { Modifier };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
