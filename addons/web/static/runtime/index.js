(function () {
  "use strict";
  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  if (!runtime || !sdk) throw new Error("jodoo runtime requires the semantic SDK");

  /** Runtime supplies browser DOM facilities to the DOM-free semantic SDK. */
  if (typeof DOMParser !== "undefined" && sdk.ArchCompiler && sdk.ArchCompiler.setParser)
    sdk.ArchCompiler.setParser((xml) => {
      try { return new DOMParser().parseFromString(xml, "application/xml"); }
      catch (e) { return { documentElement: null, getElementsByTagName: () => [{}] }; }
    });
  if (typeof localStorage !== "undefined") {
    if (sdk.SessionManager && typeof sdk.SessionManager.setStorage === "function")
      sdk.SessionManager.setStorage(localStorage);
    if (sdk.SearchManager && typeof sdk.SearchManager.setStorage === "function")
      sdk.SearchManager.setStorage(localStorage);
  }

  /** Only same-origin addon static paths may be loaded as CSS, JS or QWeb templates. */
  runtime.safeAssetPath = function safeAssetPath(asset) {
    if (!asset || typeof asset !== "object") return null;
    const kind = asset.kind;
    const path = asset.path;
    if ((kind !== "css" && kind !== "js" && kind !== "xml") || typeof path !== "string") return null;
    if (!/^\/web\/addons\/[A-Za-z0-9_][A-Za-z0-9_.-]*\/[A-Za-z0-9_./-]+\.(css|js|xml)$/.test(path))
      return null;
    if (path.includes("..") || path.includes("//") || !path.endsWith("." + kind)) return null;
    return path;
  };

  /** Same-origin qweb controller and compiled bundle URLs accepted by the client. */
  runtime.safeQwebPath = function safeQwebPath(url) {
    return typeof url === "string"
      && /^\/web\/webclient\/qweb\/[a-f0-9]{16}$/.test(url) ? url : null;
  };
  runtime.safeCompiledPath = function safeCompiledPath(url) {
    return typeof url === "string"
      && /^\/web\/assets\/[a-z][a-z0-9_.]*\/[a-f0-9]{16}\/compiled\.(css|js)\?checksum=[a-f0-9]+$/.test(url)
      ? url : null;
  };

  /** QWeb templates declared by installed addons, keyed by their t-name. */
  runtime.templates = Object.create(null);
  runtime.registerTemplates = function registerTemplates(xml) {
    const source = String(xml || "");
    const parser = new DOMParser();
    // XML keeps table rows intact: the HTML parser foster-parents custom <t>
    // nodes out of <table>. Fall back to HTML only for non-XML markup.
    let doc = parser.parseFromString(source, "application/xml");
    const broken = !doc || !doc.documentElement
      || typeof doc.getElementsByTagName !== "function"
      || doc.getElementsByTagName("parsererror").length > 0;
    if (broken) doc = parser.parseFromString(source, "text/html");
    if (!doc || !doc.documentElement || typeof doc.getElementsByTagName !== "function") return runtime.templates;
    for (const node of doc.getElementsByTagName("t")) {
      let name = null;
      if (typeof node.getAttribute === "function") name = node.getAttribute("t-name");
      else if (Array.isArray(node.attributes))
        name = (node.attributes.find((a) => a.name === "t-name") || {}).value;
      if (name) runtime.templates[name] = node;
    }
    if (typeof runtime.flushTemplateWaiters === "function") runtime.flushTemplateWaiters();
    return runtime.templates;
  };

  /** Serializes parser-shim XML nodes; real DOMParser elements expose innerHTML. */
  function templateMarkup(node) {
    if (typeof node.innerHTML === "string") return node.innerHTML;
    if (node.nodeType === 3) return String(node.nodeValue == null ? "" : node.nodeValue);
    const attrs = Array.from(node.attributes || []).map(
      (a) => " " + a.name + '="' + String(a.value == null ? "" : a.value) + '"').join("");
    const tag = String(node.tagName || "t").toLowerCase();
    const inner = Array.from(node.childNodes || []).map(templateMarkup).join("");
    return "<" + tag + attrs + ">" + inner + "</" + tag + ">";
  }

  /**
   * Islands handoff: OWL-style mounting never reuses server-rendered nodes. The
   * placeholder is cleared and re-rendered from the registered template, then a
   * reactive effect keeps the island in sync with its local state. Static SSR
   * regions outside islands are enhanced by plain DOM bindings instead.
   */
  runtime.mountIsland = function mountIsland(host, templateName, state) {
    const template = runtime.templates[templateName];
    if (!host || !template) return null;
    const markup = typeof template.innerHTML === "string" ? template.innerHTML
      : Array.from(template.childNodes || []).map(templateMarkup).join("");
    const render = () => {
      const data = typeof state === "function" ? state() : (state || {});
      host.innerHTML = markup.replace(/<t\s+t-esc="([A-Za-z0-9_.]+)"\s*\/?>(?:<\/t>)?/g, (_all, key) =>
        String(data[key] == null ? "" : data[key])
          .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
          .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));
      host.setAttribute("data-island-mounted", "1");
    };
    const reactive = window.jodooSDK && window.jodooSDK.Reactive;
    let stop = null;
    if (reactive) stop = reactive.effect(render);
    else render();
    return {
      render: render,
      dispose() {
        if (stop) stop();
        host.removeAttribute("data-island-mounted");
      }
    };
  };

  /* -------------------------------------------------------------------------
   * QWeb-style component templates: static get template() names a registered
   * <t t-name="..."> node, rendered with the safe expression evaluator. t-esc
   * escapes values, t-out escapes unless the value was wrapped in markSafe(),
   * and t-if/t-elif/t-else, t-foreach/t-as, t-set/t-value and t-att-* are
   * supported. Unknown t-* directives are ignored instead of crashing render.
   * ------------------------------------------------------------------------- */
  runtime.OWL_DIRECTIVE_WHITELIST = new Set(["t-name", "t-esc", "t-out", "t-if",
    "t-elif", "t-else", "t-foreach", "t-as", "t-key", "t-set", "t-value", "t-call", "t-slot"]);

  /** Wraps trusted markup so t-out emits it verbatim instead of escaping it. */
  runtime.markSafe = function markSafe(markup) {
    return { __jodooSafeMarkup: true, value: String(markup == null ? "" : markup),
      toString() { return this.value; } };
  };
  runtime.isSafeMarkup = function isSafeMarkup(value) {
    return Boolean(value) && typeof value === "object" && value.__jodooSafeMarkup === true;
  };

  const TEMPLATE_EXPR_CACHE = new Map();
  const TEMPLATE_VOID_TAGS = new Set(["area", "base", "br", "col", "embed", "hr",
    "img", "input", "link", "meta", "param", "source", "track", "wbr"]);
  const TEMPLATE_MAX_ITERATIONS = 10000;
  let TEMPLATE_NESTING = 0;

  function templateEscape(value) {
    return runtime.escapeHtml(value);
  }

  function templateString(value) {
    if (value === null || value === undefined) return "";
    if (runtime.isSafeMarkup(value)) return value.value;
    return String(value);
  }

  function templateOutput(value) {
    if (runtime.isSafeMarkup(value)) return value.value;
    return templateEscape(templateString(value));
  }

  function templateEvaluate(expr, scope, templateName) {
    const text = String(expr == null ? "" : expr).trim();
    if (!text) return undefined;
    let ast = TEMPLATE_EXPR_CACHE.get(text);
    if (!ast) {
      if (typeof sdk.Expression !== "object" || typeof sdk.Expression.parse !== "function")
        throw new Error("template " + templateName + " requires the semantic expression engine");
      ast = sdk.Expression.parse(text);
      TEMPLATE_EXPR_CACHE.set(text, ast);
    }
    try {
      return sdk.Expression.evaluate(ast, scope);
    } catch (e) {
      throw new Error("template " + templateName + " expression '" + text + "': "
        + (e && e.message ? e.message : e));
    }
  }

  function templateAttrMap(node) {
    const map = Object.create(null);
    if (!node || node.attributes === undefined || node.attributes === null) return map;
    for (const attr of Array.from(node.attributes || [])) {
      if (!attr || attr.name == null) continue;
      map[String(attr.name).toLowerCase()] = attr.value == null ? "" : String(attr.value);
    }
    return map;
  }

  function templateChildNodes(node) {
    return node && node.childNodes ? Array.from(node.childNodes) : [];
  }

  function templateIsText(node) {
    return Boolean(node) && (node.nodeType === 3 || node.nodeType === 4);
  }

  function templateText(node) {
    if (typeof node.nodeValue === "string") return node.nodeValue;
    if (typeof node.textContent === "string") return node.textContent;
    return "";
  }

  function templateTag(node) {
    return String(node && (node.tagName || node.localName) || "").toLowerCase();
  }

  function templateIterable(value) {
    if (value === null || value === undefined) return [];
    if (Array.isArray(value)) return value.slice(0, TEMPLATE_MAX_ITERATIONS).map((v, i) => [i, v]);
    if (typeof value === "string") return Array.from(value).slice(0, TEMPLATE_MAX_ITERATIONS)
      .map((v, i) => [i, v]);
    if (typeof value === "number") {
      const out = [];
      for (let i = 0; i < value && out.length < TEMPLATE_MAX_ITERATIONS; i++) out.push([i, i]);
      return out;
    }
    if (typeof value === "object")
      return Object.keys(value).slice(0, TEMPLATE_MAX_ITERATIONS).map((k) => [k, value[k]]);
    return [];
  }

  function templateAttributes(attrs, scope, templateName) {
    const final = [];
    const index = Object.create(null);
    const set = (name, value) => {
      if (index[name] === undefined) {
        index[name] = final.length;
        final.push([name, value]);
      } else final[index[name]][1] = value;
    };
    for (const key of Object.keys(attrs)) {
      if (key === "t-name" || key.startsWith("t-")) continue;
      set(key, attrs[key]);
    }
    for (const key of Object.keys(attrs)) {
      if (!key.startsWith("t-att-")) continue;
      const name = key.slice(6);
      if (!/^[a-z_][a-z0-9_:-]*$/i.test(name)) continue;
      const raw = templateEvaluate(attrs[key], scope, templateName);
      if (raw === undefined || raw === null || raw === false) continue;
      let value = raw === true ? "" : String(raw);
      if (name === "class" && index["class"] !== undefined) {
        const base = final[index["class"]][1];
        value = (base ? base + " " : "") + value;
      }
      set(name, value);
    }
    return final.map(([name, value]) =>
      " " + name + '="' + templateEscape(value) + '"').join("");
  }

  function renderTemplateChildren(children, scope, templateName) {
    let html = "";
    let branch = null;
    for (const node of children) {
      if (!node) continue;
      if (node.nodeType === 8) continue;
      if (templateIsText(node)) {
        if (branch === null) html += templateEscape(templateText(node));
        continue;
      }
      const attrs = templateAttrMap(node);
      const foreach = attrs["t-foreach"] !== undefined;
      if (!foreach && attrs["t-if"] !== undefined) {
        branch = sdk.Expression.isTruthy(
          templateEvaluate(attrs["t-if"], scope, templateName));
        if (branch) html += renderTemplateElement(node, scope, templateName, attrs);
        continue;
      }
      if (!foreach && attrs["t-elif"] !== undefined) {
        if (branch === null || branch) continue;
        branch = sdk.Expression.isTruthy(
          templateEvaluate(attrs["t-elif"], scope, templateName));
        if (branch) html += renderTemplateElement(node, scope, templateName, attrs);
        continue;
      }
      if (!foreach && attrs["t-else"] !== undefined) {
        if (branch === null) continue;
        const taken = !branch;
        branch = null;
        if (taken) html += renderTemplateElement(node, scope, templateName, attrs);
        continue;
      }
      branch = null;
      html += renderTemplateElement(node, scope, templateName, attrs);
    }
    return html;
  }

  function renderTemplateElement(node, scope, templateName, attrs) {
    const tag = templateTag(node);
    if (attrs["t-call"] !== undefined) {
      const calledName = String(attrs["t-call"] || "").trim();
      const called = runtime.templates[calledName];
      if (!called || TEMPLATE_NESTING > 64) return "";
      const callScope = Object.create(scope);
      renderTemplateChildren(templateChildNodes(node), callScope, templateName);
      TEMPLATE_NESTING++;
      try {
        return renderTemplateElement(called, callScope, calledName, templateAttrMap(called));
      } finally {
        TEMPLATE_NESTING--;
      }
    }
    if (attrs["t-foreach"] !== undefined) {
      const list = templateEvaluate(attrs["t-foreach"], scope, templateName);
      const as = attrs["t-as"] || "item";
      if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(as)) return "";
      const items = templateIterable(list);
      let out = "";
      for (let i = 0; i < items.length; i++) {
        const [key, value] = items[i];
        const child = Object.create(scope);
        child[as] = value;
        child[as + "_index"] = i;
        child[as + "_key"] = key;
        child[as + "_value"] = Array.isArray(list) ? value : key;
        child[as + "_first"] = i === 0;
        child[as + "_last"] = i === items.length - 1;
        const childAttrs = Object.assign(Object.create(null), attrs);
        delete childAttrs["t-foreach"];
        delete childAttrs["t-as"];
        if (childAttrs["t-if"] !== undefined
            && !sdk.Expression.isTruthy(
              templateEvaluate(childAttrs["t-if"], child, templateName)))
          continue;
        out += renderTemplateElement(node, child, templateName, childAttrs);
      }
      return out;
    }
    if (attrs["t-set"] !== undefined) {
      const name = attrs["t-set"];
      if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) return "";
      scope[name] = attrs["t-value"] !== undefined
        ? templateEvaluate(attrs["t-value"], scope, templateName)
        : renderTemplateChildren(templateChildNodes(node), scope, templateName);
      return "";
    }
    if (attrs["t-esc"] !== undefined) {
      const inner = templateEscape(
        templateString(templateEvaluate(attrs["t-esc"], scope, templateName)));
      if (tag === "t" || tag === "") return inner;
      return "<" + tag + templateAttributes(attrs, scope, templateName) + ">"
        + inner + "</" + tag + ">";
    }
    if (attrs["t-out"] !== undefined) {
      const inner = templateOutput(templateEvaluate(attrs["t-out"], scope, templateName));
      if (tag === "t" || tag === "") return inner;
      return "<" + tag + templateAttributes(attrs, scope, templateName) + ">"
        + inner + "</" + tag + ">";
    }
    if (tag === "t") return renderTemplateChildren(templateChildNodes(node), scope, templateName);
    if (!tag) return "";
    const inner = renderTemplateChildren(templateChildNodes(node), scope, templateName);
    return "<" + tag + templateAttributes(attrs, scope, templateName) + ">" + inner
      + (TEMPLATE_VOID_TAGS.has(tag) ? "" : "</" + tag + ">");
  }

  /** Renders a registered template name with the given expression scope; null when unknown. */
  runtime.renderTemplate = function renderTemplate(name, scope) {
    const template = runtime.templates[name];
    if (!template) return null;
    const base = scope && typeof scope === "object" ? scope : Object.create(null);
    return renderTemplateElement(template, base, name, templateAttrMap(template));
  };

  /** Convenience factory creating a ViewBuilder bound to the shell service container. */
  runtime.createViewBuilder = function createViewBuilder(env, gate) {
    return new runtime.ViewBuilder(env, gate);
  };

  // Materialize canonical OWS view descriptions for all built-in view types.
  if (typeof runtime.resolveViewDescription === "function")
    for (const type of ["search", "list", "form", "kanban", "graph", "pivot",
      "calendar", "dashboard", "map"])
      runtime.resolveViewDescription(type);

  if (typeof sdk.define === "function")
    sdk.define("web.runtime", [], () => runtime);
})();
