(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const MODIFIER_KEYS = new Set(sdk.Modifier.MODIFIER_ATTRIBUTE_KEYS);
  const cache = new Map();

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
    compile(xml) {
      if (!xml || typeof xml !== "string" || !xml.trim()) return null;
      if (cache.has(xml)) return cache.get(xml);
      const doc = new DOMParser().parseFromString(xml, "application/xml");
      const root = doc.documentElement;
      if (!root || doc.getElementsByTagName("parsererror").length) return null;
      const ir = transform(root);
      cache.set(xml, ir);
      return ir;
    },
    cached: cache,
    buttons(ir, viewType) {
      const out = [];
      if (!ir || ir.tag !== viewType) return out;
      walk(ir, (node) => {
        if (node.tag !== "button" || node.attrs.type !== "object") return;
        const name = node.attrs.name;
        if (!name || !/^[a-z][a-z0-9_]*$/.test(name)) return;
        out.push({ name: name, string: node.attrs.string || name, cls: node.attrs.class || "", modifiers: node.modifiers });
      });
      return out;
    },
    fields(ir) {
      const out = [];
      walk(ir, (node) => { if (node.tag === "field" && node.attrs.name) out.push(node.attrs.name); });
      return out;
    },
    walk: walk
  };

  sdk.ArchCompiler = ArchCompiler;
})();
