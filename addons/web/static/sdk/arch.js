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

  /** Deep-clones a semantic IR subtree so embedded subviews are autonomous. */
  function cloneIr(node) {
    if (Array.isArray(node)) return node.map(cloneIr);
    if (!node || typeof node !== "object") return node;
    const out = {};
    for (const key of Object.keys(node)) out[key] = cloneIr(node[key]);
    return out;
  }

  const SUBVIEW_TAGS = new Set(["list", "tree", "form", "kanban", "graph",
    "pivot", "calendar", "search", "card", "default"]);

  function walkScoped(node, visit, inButtonBox) {
    if (!node || typeof node !== "object") return;
    visit(node, !!inButtonBox);
    const box = inButtonBox || (node.tag === "div"
      && (node.attrs || {}).name === "button_box");
    for (const child of node.children || []) walkScoped(child, visit, box);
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
    /** §10.4 semantic.active_actions: root create/edit/delete/duplicate flags (absent => true). */
    activeActions(ir) {
      const attrs = (ir && ir.attrs) || {};
      const flag = (name) => {
        const raw = attrs[name];
        if (raw === undefined || raw === null || raw === "") return true;
        const value = String(raw).trim().toLowerCase();
        return !(value === "0" || value === "false" || value === "none");
      };
      return { create: flag("create"), edit: flag("edit"),
        delete: flag("delete"), duplicate: flag("duplicate") };
    },
    /** §10.4 semantic.active_actions_in_embedded: subview flags ∩ field crudOptions. */
    activeActionsInEmbedded(ir, crudOptions, options) {
      const flags = this.activeActions(ir);
      const opts = crudOptions || {};
      const opt = options || {};
      const isM2M = opt.fieldType === "many2many";
      const readonly = Boolean(opt.readonly);
      const crud = (name) => opts[name] === undefined ? true : Boolean(opts[name]);
      return {
        create: flags.create && crud("create") && !readonly,
        edit: flags.edit && crud("write") && !(readonly && !isM2M),
        delete: flags.delete && crud("delete") && !readonly,
        duplicate: flags.duplicate && crud("create") && !readonly,
        write: flags.edit && crud("write") && !(readonly && !isM2M),
        link: isM2M && crud("link") && !readonly,
        unlink: isM2M && crud("unlink"),
        multi_edit: Boolean(flags.multi_edit && flags.edit),
        export_xlsx: Boolean(flags.export_xlsx)
      };
    },
    /** §10.4 behavior.resolve_active_actions_by_container: containment-dependent gating. */
    resolveActiveActionsByContainer(ir, options) {
      const opt = options || {};
      const containment = opt.containment || "standalone";
      if (containment === "embedded")
        return this.activeActionsInEmbedded(ir, opt.crudOptions, opt);
      const flags = this.activeActions(ir);
      if (containment === "dialog") {
        return { create: flags.create && !opt.preventCreate,
          edit: flags.edit && !opt.preventEdit,
          delete: flags.delete,
          duplicate: flags.duplicate && !opt.preventCreate };
      }
      if (containment === "inline") {
        const editable = opt.editable !== false;
        return { create: false, edit: flags.edit && editable,
          delete: false, duplicate: false };
      }
      return flags;
    },
    /** JWC-VIEW-007: embedded x2many/many2one subview specs and subview flags. */
    embeddedSubviews(ir, viewType, options) {
      const out = Object.create(null);
      if (!ir || ir.tag !== viewType) return out;
      const opt = options || {};
      const isSmall = typeof opt.isSmall === "function" ? opt.isSmall : () => false;
      const fieldsMeta = opt.fields || {};
      const relatedFields = opt.relatedFields || {};
      walk(ir, (node) => {
        if (!node || node.tag !== "field" || !node.attrs || !node.attrs.name) return;
        const children = (node.children || []).filter((c) => c
          && typeof c.tag === "string" && SUBVIEW_TAGS.has(c.tag));
        if (!children.length) return;
        const name = node.attrs.name;
        const meta = fieldsMeta[name] || {};
        const useSubView = opt.useSubView !== undefined ? Boolean(opt.useSubView)
          : (meta.useSubView !== undefined ? Boolean(meta.useSubView) : true);
        const relationFields = Object.assign(Object.create(null), relatedFields);
        const views = Object.create(null);
        const fieldNodes = [];
        for (const child of children) {
          const cloned = cloneIr(child);
          const type = child.tag === "tree" ? "list" : child.tag;
          const childFields = this.fields(cloned);
          for (const fn of childFields) if (!fieldNodes.includes(fn)) fieldNodes.push(fn);
          const rawLimit = child.attrs && child.attrs.limit;
          const parsedLimit = rawLimit == null ? NaN : parseInt(String(rawLimit), 10);
          const limit = Number.isFinite(parsedLimit) && parsedLimit > 0 ? parsedLimit : 40;
          views[type] = { archInfo: cloned, limit: limit, fields: childFields.slice() };
        }
        const modes = String(node.attrs.mode || "").split(",")
          .map((s) => s.trim()).filter(Boolean);
        let viewMode;
        if (modes.length > 1) viewMode = isSmall() ? "kanban" : "list";
        else if (modes.length === 1) viewMode = modes[0];
        else if (views.list && !views.kanban) viewMode = "list";
        else if (views.kanban && !views.list) viewMode = "kanban";
        else viewMode = isSmall() ? "kanban" : "list";
        out[name] = useSubView
          ? { views: views, relatedFields: relationFields,
              viewMode: viewMode, useSubView: true }
          : { views: { default: { fieldNodes: fieldNodes, fields: relationFields } },
              relatedFields: relationFields, viewMode: "default", useSubView: false };
      });
      return out;
    },
    /** §10.4 polymorph.widget_component: arch <widget name="..."/> nodes in a separate key space. */
    widgetNodes(ir, viewType) {
      const out = [];
      if (!ir || ir.tag !== viewType) return out;
      walk(ir, (node) => {
        if (node.tag === "widget" && node.attrs && node.attrs.name)
          out.push({ name: String(node.attrs.name), attrs: node.attrs, modifiers: node.modifiers });
      });
      return out;
    },
    cached: cache,
    buttons(ir, viewType) {
      const out = [];
      if (!ir || ir.tag !== viewType) return out;
      walkScoped(ir, (node, inButtonBox) => {
        if (node.tag !== "button" || (viewType === "form" && inButtonBox)) return;
        const a = node.attrs || {};
        const special = a.special || "";
        const base = { string: a.string || "", cls: a.class || "", icon: a.icon || "",
          context: a.context || "", modifiers: node.modifiers, special: special,
          confirm: a.confirm || "" };
        const type = a.type || "object";
        if (special === "cancel") {
          out.push(Object.assign({ type: "special", name: "", special: "cancel" }, base));
          return;
        }
        if (type === "object") {
          const name = a.name;
          if (!name || !/^[a-z][a-z0-9_]*$/.test(name)) {
            out.push(Object.assign({ type: "object", name: "", disabled: true }, base));
            return;
          }
          out.push(Object.assign({ type: "object", name: name }, base));
        } else if (type === "action") {
          const name = a.name;
          if (!name || !/^[a-zA-Z0-9_.-]+$/.test(name)) return;
          out.push(Object.assign({ type: "action", name: name, action: name }, base));
        } else if (type === "url") {
          const url = a.url;
          if (!url || !/^(https?:\/\/|\/)/i.test(url) || /^\/\//.test(url)) return;
          out.push(Object.assign({ type: "url", name: a.name || "url", url: url,
            target: a.target === "_self" ? "_self" : "_blank" }, base));
        }
      });
      return out;
    },
    /** §10.4.3 form button_box: stat buttons with nested statinfo field descriptors. */
    buttonBox(ir) {
      if (!ir || ir.tag !== "form") return null;
      let box = null;
      walkScoped(ir, (node, inButtonBox) => {
        if (!box && !inButtonBox && node.tag === "div"
            && (node.attrs || {}).name === "button_box") box = node;
      }, false);
      if (!box) return null;
      const buttons = [];
      for (const node of box.children || []) {
        if (!node || node.tag !== "button") continue;
        const a = node.attrs || {};
        let stat = null;
        for (const child of node.children || []) {
          if (child && child.tag === "field" && (child.attrs || {}).name) {
            const c = child.attrs;
            stat = { name: c.name, string: c.string || "",
              widget: c.widget || c.component || "" };
            break;
          }
        }
        const type = a.type || "object";
        const name = a.name || "";
        const valid = type === "object" ? /^[a-z][a-z0-9_]*$/.test(name)
          : (type === "action" || type === "url" ? Boolean(a.action || a.url || name) : false);
        buttons.push({ string: a.string || "", cls: a.class || "", icon: a.icon || "",
          context: a.context || "", type: type, name: name,
          action: type === "action" ? name : "", url: a.url || "",
          disabled: !valid, stat: stat, modifiers: node.modifiers });
      }
      return { className: (box.attrs || {}).class || "", buttons: buttons };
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
    layout(ir, viewType, options) {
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
      function collect(node, group, inButtonBox) {
        const a = node.attrs || {};
        if (inButtonBox) return;
        if (node.tag === "field" && a.name) {
          const spec = fieldSpec(node);
          out.fields.push(spec);
          if (group) group.fields.push(spec);
          return;
        }
        if (node.tag === "group" && viewType === "form") {
          const next = { label: a.string || "", fields: [] };
          out.groups.push(next);
          for (const child of node.children || []) collect(child, next, false);
          return;
        }
        for (const child of node.children || [])
          collect(child, group, inButtonBox || (node.tag === "div" && a.name === "button_box"));
      }
      collect(ir, null, false);
      if (viewType === "form" && !out.groups.length && out.fields.length)
        out.groups.push({ label: "", fields: out.fields.slice() });
      const embedded = this.embeddedSubviews(ir, viewType, options);
      for (const spec of out.fields)
        if (embedded[spec.name]) spec.fieldInfo = embedded[spec.name];
      return out;
    },
    walk: walk,
    setParser: setParser
  };

  sdk.ArchCompiler = ArchCompiler;

export { ArchCompiler };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
