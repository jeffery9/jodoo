import { Modifier } from "./modifiers.js";

const sdk = { Modifier };
  const MODIFIER_KEYS = new Set(sdk.Modifier.MODIFIER_ATTRIBUTE_KEYS);
  const cache = new Map();
  let parser = null;

  /** Runtime injects DOMParser; the semantic SDK never touches DOM globals. */
  function setParser(parse) {
    if (parse !== null && typeof parse !== "function")
      throw new Error("arch parser must be a function");
    parser = parse;
    cache.clear();
    return ArchCompiler;
  }

  /** Hydrates a semantic IR node with compiled modifiers and directive metadata. */
  function hydrate(ir) {
    if (!ir || typeof ir !== "object") return null;
    if (ir.type === "text") return { type: "text", text: String(ir.text || "") };
    const attrs = Object.create(null);
    for (const key of Object.keys(ir.attrs || {})) attrs[key] = String(ir.attrs[key]);
    const node = { tag: String(ir.tag || "").toLowerCase(), attrs: attrs };
    const spec = {};
    for (const key of Object.keys(attrs)) if (MODIFIER_KEYS.has(key)) spec[key] = attrs[key];
    if (Object.keys(spec).length) node.modifiers = sdk.Modifier.compile(spec);
    if (attrs["t-foreach"] !== undefined) {
      node.type = "foreach";
      node.expr = attrs["t-foreach"];
      if (attrs["t-as"]) node.as = attrs["t-as"];
      if (attrs["t-if"] !== undefined) node.ifExpr = attrs["t-if"];
    } else if (attrs["t-if"] !== undefined) {
      node.type = "if";
      node.expr = attrs["t-if"];
    }
    const children = [];
    for (const child of ir.children || []) {
      const hydrated = hydrate(child);
      if (hydrated) children.push(hydrated);
    }
    if (children.length) node.children = children;
    return node;
  }

  function transform(element) {
    const attrs = Object.create(null);
    for (const attr of Array.from(element.attributes || [])) attrs[attr.name] = attr.value;
    const node = { tag: element.tagName ? element.tagName.toLowerCase() : "", attrs: attrs };
    const spec = {};
    for (const key of Object.keys(attrs)) if (MODIFIER_KEYS.has(key)) spec[key] = attrs[key];
    if (Object.keys(spec).length) node.modifiers = sdk.Modifier.compile(spec);
    if (attrs["t-foreach"] !== undefined) {
      node.type = "foreach";
      node.expr = attrs["t-foreach"];
      if (attrs["t-as"]) node.as = attrs["t-as"];
      if (attrs["t-if"] !== undefined) node.ifExpr = attrs["t-if"];
    } else if (attrs["t-if"] !== undefined) {
      node.type = "if";
      node.expr = attrs["t-if"];
    }
    const children = [];
    for (const child of Array.from(element.childNodes || [])) {
      if (child.nodeType === 3) {
        const text = String(child.nodeValue || "");
        if (text.trim()) children.push({ type: "text", text: text });
      } else if (child.nodeType === 1) {
        children.push(transform(child));
      }
    }
    if (children.length) node.children = children;
    return node;
  }

  function walk(node, visit) {
    if (!node || typeof node !== "object") return;
    visit(node);
    for (const child of node.children || []) walk(child, visit);
  }

  /** Compiles Odoo view XML into a flat semantic JSON IR; renderers never parse XML. */
  const ArchCompiler = {
    /** Prefers server-compiled semantic IR; falls back to client XML parsing. */
    compile(xml, ir) {
      if (ir && typeof ir === "object") return this.fromIr(ir);
      if (!xml || typeof xml !== "string" || !xml.trim()) return null;
      if (cache.has(xml)) return cache.get(xml);
      if (typeof parser !== "function") return null;
      const doc = parser(xml);
      const root = doc && doc.documentElement;
      if (!root || (doc.getElementsByTagName
          && doc.getElementsByTagName("parsererror").length)) return null;
      const compiled = transform(root);
      if (cache.size >= 512) cache.clear();
      cache.set(xml, compiled);
      return compiled;
    },
    fromIr(ir) {
      if (!ir || typeof ir !== "object") return null;
      if (cache.has(ir)) return cache.get(ir);
      const compiled = hydrate(ir);
      if (cache.size >= 512) cache.clear();
      cache.set(ir, compiled);
      return compiled;
    },
    cached: cache,
    buttons(ir, viewType) {
      const out = [];
      if (!ir || ir.tag !== viewType) return out;
      walk(ir, (node) => {
        if (node.tag !== "button") return;
        const a = node.attrs || {};
        const type = a.type || "object";
        if (type === "object") {
          const name = a.name;
          if (!name || !/^[a-z][a-z0-9_]*$/.test(name)) return;
          out.push({ type: "object", name: name, string: a.string || name,
            cls: a.class || "", icon: a.icon || "", modifiers: node.modifiers, confirm: a.confirm || "" });
        } else if (type === "action") {
          const name = a.name;
          if (!name || !/^[a-zA-Z0-9_.-]+$/.test(name)) return;
          out.push({ type: "action", name: name, action: name, string: a.string || name,
            cls: a.class || "", icon: a.icon || "", modifiers: node.modifiers, confirm: a.confirm || "" });
        } else if (type === "url") {
          const url = a.url;
          if (!url || !/^(https?:\/\/|\/)/i.test(url) || /^\/\//.test(url)) return;
          out.push({ type: "url", name: a.name || "url", url: url,
            target: a.target === "_self" ? "_self" : "_blank",
            string: a.string || "Link", cls: a.class || "", icon: a.icon || "", modifiers: node.modifiers });
        }
      });
      return out;
    },
    fields(ir) {
      const out = [];
      walk(ir, (node) => { if (node.tag === "field" && node.attrs.name) out.push(node.attrs.name); });
      return out;
    },
    searchSpec(ir) {
      const out = { filters: [], groupbys: [], fields: [], favorites: [] };
      if (!ir || ir.tag !== "search") return out;
      let separator = "";
      function visit(node, inFavorites) {
        if (!node) return;
        const a = node.attrs || {};
        if (node.tag === "favorites") {
          for (const child of node.children || []) visit(child, true);
          return;
        }
        if (node.tag === "separator") { separator = "/"; return; }
        if (node.tag === "filter" && a.name) {
          const entry = {
            name: a.name, string: a.string || a.name,
            domain: a.domain || "", context: a.context || "",
            separator: a.separator || separator,
            defaultFilter: a.default === "1" || a.default === "true"
          };
          if (inFavorites) out.favorites.push(entry);
          else out.filters.push(entry);
          separator = "";
        } else if (node.tag === "groupby" && a.name) {
          out.groupbys.push({
            name: a.name, string: a.string || a.name,
            domain: a.domain || "", context: a.context || ""
          });
        } else if (node.tag === "field" && a.name) {
          out.fields.push({
            name: a.name, string: a.string || a.name,
            filterDomain: a.filter_domain || ""
          });
        }
        for (const child of node.children || []) visit(child, inFavorites);
      }
      visit(ir, false);
      return out;
    },
    layout(ir, viewType) {
      const out = { groups: [], fields: [] };
      if (!ir || ir.tag !== viewType) return out;
      function fieldSpec(node) {
        const a = node.attrs || {};
        // JWC-CA-014 / JWC-FIELD-002: canonical `component` takes precedence over
        // the Odoo `widget` compatibility adapter; both feed getFieldFromRegistry.
        return {
          name: a.name, string: a.string || "",
          widget: a.widget || "", component: a.component || "",
          placeholder: a.placeholder || "", modifiers: node.modifiers || {},
          readonly: a.readonly === "1" || a.readonly === "true",
          required: a.required === "1" || a.required === "true",
          invisible: a.invisible === "1" || a.invisible === "true",
          domain: a.domain || "", context: a.context || "", onChange: a.on_change || ""
        };
      }
      function collect(node, group) {
        const a = node.attrs || {};
        if (node.tag === "field" && a.name) {
          const spec = fieldSpec(node);
          out.fields.push(spec);
          if (group) group.fields.push(spec);
          return;
        }
        if (node.tag === "group" && viewType === "form") {
          const next = { label: a.string || "", fields: [] };
          out.groups.push(next);
          for (const child of node.children || []) collect(child, next);
          return;
        }
        for (const child of node.children || []) collect(child, group);
      }
      collect(ir, null);
      if (viewType === "form" && !out.groups.length && out.fields.length)
        out.groups.push({ label: "", fields: out.fields.slice() });
      return out;
    },
    walk: walk,
    setParser: setParser
  };

  sdk.ArchCompiler = ArchCompiler;

export { ArchCompiler };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
