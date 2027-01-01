import * as sdk from "../sdk/index.js";
import "./component.js";
import "./registry.js";
import "./icon.js";
import "./store.js";
import "./html-editor.js";
import "./fields.js";
import "./widgets.js";
import "./binding.js";
import "./view.js";
import "./shell.js";
import "./menu.js";
import "./chrome.js";
import "./navbar.js";
import "./cog.js";
import "./control-panel.js";
import "./action-container.js";
import "./search-view.js";
import "./list-view.js";
import "./form-view.js";
import "./kanban-view.js";
import "./chart-view.js";
import "./map-view.js";
import "./gantt-view.js";
import "./bridge.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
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
    if (sdk.SearchModel && typeof sdk.SearchModel.setStorage === "function")
      sdk.SearchModel.setStorage(localStorage);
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

  /** JWC-LAYOUT-004 viewport breakpoints: compact < 600, medium 600-1023, wide >= 1024. */
  runtime.VIEWPORT_BREAKPOINTS = Object.freeze({ compact: 600, medium: 1024 });
  /** Odoo 20 MEDIAS_BREAKPOINTS: inclusive upper bounds in CSS px. */
  runtime.MEDIAS_BREAKPOINTS = Object.freeze({
    XS: 575, SM: 767, MD: 991, LG: 1199, XL: 1399, XXL: Infinity
  });
  runtime.viewportSize = function viewportSize(width) {
    const value = Number(width);
    const w = Number.isFinite(value) && value > 0 ? value : 1280;
    if (w <= runtime.MEDIAS_BREAKPOINTS.XS) return "XS";
    if (w <= runtime.MEDIAS_BREAKPOINTS.SM) return "SM";
    if (w <= runtime.MEDIAS_BREAKPOINTS.MD) return "MD";
    if (w <= runtime.MEDIAS_BREAKPOINTS.LG) return "LG";
    if (w <= runtime.MEDIAS_BREAKPOINTS.XL) return "XL";
    return "XXL";
  };
  /** Odoo isSmall(): true for XS and SM (below 768 CSS px). */
  runtime.isSmall = function isSmall(value) {
    const w = value && typeof value === "object"
      ? (value.size !== undefined ? value.size : value.width) : value;
    if (w === "XS" || w === "SM") return true;
    if (w === "MD" || w === "LG" || w === "XL" || w === "XXL") return false;
    return runtime.viewportSize(w) === "XS" || runtime.viewportSize(w) === "SM";
  };
  /** Small-screen override from action.mobile_view_mode (default kanban). */
  runtime.mobileViewMode = function mobileViewMode(action, viewport) {
    if (!runtime.isSmall(viewport)) return null;
    const mobile = action && typeof action === "object" ? action.mobile_view_mode : null;
    return typeof mobile === "string" && mobile ? mobile : "kanban";
  };
  runtime.viewportMode = function viewportMode(width) {
    const value = Number(width);
    if (!Number.isFinite(value) || value <= 0) return "wide";
    if (value < runtime.VIEWPORT_BREAKPOINTS.compact) return "compact";
    if (value < runtime.VIEWPORT_BREAKPOINTS.medium) return "medium";
    return "wide";
  };

  /** Detects coarse/touch pointers through injected or global matchMedia. */
  runtime.isCoarsePointer = function isCoarsePointer(win) {
    const host = win || (typeof window !== "undefined" ? window : null);
    const matchMedia = host && typeof host.matchMedia === "function"
      ? host.matchMedia.bind(host) : null;
    if (!matchMedia) return false;
    try {
      if (matchMedia("(pointer: coarse)").matches) return true;
      if (matchMedia("(hover: none)").matches) return true;
    } catch (error) { return false; }
    return false;
  };

  /**
   * Observes viewport width and pointer modality, publishes data-viewport and
   * data-pointer on the document element and reports {width, height, mode,
   * coarse} immediately and whenever resize, matchMedia or ResizeObserver fire.
   */
  runtime.observeViewport = function observeViewport(target, onChange, win) {
    const doc = target && target.documentElement ? target
      : ((target && target.ownerDocument) || (typeof document !== "undefined" ? document : null));
    const host = win || (typeof window !== "undefined" ? window : null);
    const listeners = [];
    const compute = () => {
      const explicitWidth = host && typeof host.innerWidth === "number" ? host.innerWidth : 0;
      const rootWidth = doc && doc.documentElement && doc.documentElement.clientWidth
        ? doc.documentElement.clientWidth : 0;
      const width = explicitWidth || rootWidth || 1280;
      const height = (host && typeof host.innerHeight === "number" ? host.innerHeight : 800);
      return { width: width, height: height, mode: runtime.viewportMode(width),
        size: runtime.viewportSize(width), small: runtime.isSmall(width),
        coarse: runtime.isCoarsePointer(host) };
    };
    const emit = () => {
      const state = compute();
      const root = doc && doc.documentElement;
      if (root && typeof root.setAttribute === "function") {
        root.setAttribute("data-viewport", state.mode);
        if (state.coarse) root.setAttribute("data-pointer", "coarse");
        else if (typeof root.removeAttribute === "function") root.removeAttribute("data-pointer");
      }
      const body = doc && doc.body;
      if (body && body.classList) {
        if (state.coarse) body.classList.add("o_touch_device");
        else body.classList.remove("o_touch_device");
      }
      if (typeof onChange === "function") onChange(state);
      return state;
    };
    if (host && typeof host.addEventListener === "function") {
      host.addEventListener("resize", emit);
      if (typeof host.removeEventListener === "function")
        listeners.push(() => host.removeEventListener("resize", emit));
    }
    if (host && typeof host.matchMedia === "function") {
      let query = null;
      try { query = host.matchMedia("(pointer: coarse)"); } catch (error) { query = null; }
      if (query) {
        if (typeof query.addEventListener === "function") {
          query.addEventListener("change", emit);
          listeners.push(() => query.removeEventListener("change", emit));
        } else if (typeof query.addListener === "function") {
          query.addListener(emit);
          listeners.push(() => query.removeListener(emit));
        }
      }
    }
    let observer = null;
    if (typeof ResizeObserver === "function" && doc && doc.documentElement) {
      try {
        observer = new ResizeObserver(emit);
        observer.observe(doc.documentElement);
      } catch (error) { observer = null; }
    }
    emit();
    return function dispose() {
      for (const off of listeners) off();
      if (observer && typeof observer.disconnect === "function") observer.disconnect();
    };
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
    const registered = [];
    for (const node of doc.getElementsByTagName("t")) {
      let name = null;
      if (typeof node.getAttribute === "function") name = node.getAttribute("t-name");
      else if (Array.isArray(node.attributes))
        name = (node.attributes.find((a) => a.name === "t-name") || {}).value;
      if (name) {
        runtime.templates[name] = node;
        registered.push(name);
      }
    }
    if (runtime.compiledTemplates && registered.length) {
      for (const [key, entry] of Array.from(runtime.compiledTemplates.entries())) {
        if (entry && registered.includes(entry.name)) runtime.compiledTemplates.delete(key);
      }
    }
    if (typeof runtime.invalidateTemplateCaches === "function") runtime.invalidateTemplateCaches();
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

  /** Full outer HTML of a template node, used as the compile cache key. */
  function templateOuterHtml(node) {
    if (!node) return "";
    if (typeof node.outerHTML === "string") return node.outerHTML;
    if (templateIsText(node)) return templateText(node);
    const attrs = Array.from(node.attributes || []).map(
      (a) => " " + a.name + '="' + String(a.value == null ? "" : a.value) + '"').join("");
    const tag = String(node.tagName || "t").toLowerCase();
    const inner = Array.from(node.childNodes || []).map(templateOuterHtml).join("");
    return "<" + tag + attrs + ">" + inner + "</" + tag + ">";
  }

  function findTemplateTag(root, wanted) {
    if (!root || typeof root !== "object") return null;
    if (!templateIsText(root) && templateTag(root) === wanted) return root;
    for (const child of templateChildNodes(root)) {
      const found = findTemplateTag(child, wanted);
      if (found) return found;
    }
    return null;
  }

  /**
   * Islands handoff: OWL-style mounting never reuses server-rendered nodes. The
   * placeholder is cleared and re-rendered from the registered template, then a
   * reactive effect keeps the island in sync with its local state through the
   * QWeb compiler and minimal DOM reconciliation.
   */
  runtime.mountIsland = function mountIsland(host, templateName, state) {
    if (!host || !runtime.templates[templateName]) return null;
    const render = () => {
      const data = typeof state === "function" ? state() : (state || {});
      const markup = runtime.renderTemplate(templateName, data);
      if (markup === null) return;
      runtime.patchElement(host, markup);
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
   * QWeb-to-component compiler: a directive whitelist per compiler, compiled
   * templates cached by compiler name plus outer HTML, forbidden directives
   * reported instead of silently accepted. t-esc escapes values, t-out escapes
   * unless wrapped in markSafe(), t-if/t-elif/t-else, t-foreach/t-as/t-key,
   * t-set/t-value, t-att-* and t-call are supported.
   * ------------------------------------------------------------------------- */
  runtime.OWL_DIRECTIVE_WHITELIST = new Set(["t-name", "t-esc", "t-out", "t-if",
    "t-elif", "t-else", "t-foreach", "t-as", "t-key", "t-set", "t-value", "t-call", "t-slot"]);
  runtime.compiledTemplates = new Map();

  function compilerNameOf(compiler) {
    if (!compiler) return "default";
    if (typeof compiler.compilerName === "string" && compiler.compilerName) return compiler.compilerName;
    if (typeof compiler.name === "string" && compiler.name) return compiler.name;
    if (compiler.constructor && compiler.constructor.name) return compiler.constructor.name;
    return "default";
  }

  function compilerWhitelistOf(compiler) {
    if (!compiler) return runtime.OWL_DIRECTIVE_WHITELIST;
    if (compiler.directives instanceof Set) return compiler.directives;
    const own = compiler.OWL_DIRECTIVE_WHITELIST
      || (compiler.constructor && compiler.constructor.OWL_DIRECTIVE_WHITELIST);
    return own instanceof Set ? own : runtime.OWL_DIRECTIVE_WHITELIST;
  }

  function compilerFor(compiler) {
    if (!compiler) return runtime.templateCompiler;
    if (compiler instanceof runtime.QWebCompiler) return compiler;
    if (typeof compiler === "function") return new compiler();
    if (typeof compiler === "object" && typeof compiler.compile === "function") return compiler;
    return runtime.templateCompiler;
  }

  /** OWL-style compiler: whitelist validation and name + outer HTML caching. */
  runtime.QWebCompiler = class QWebCompiler {
    constructor(name, whitelist) {
      this.name = typeof name === "string" && name ? name : "QWebCompiler";
      this.directives = new Set(whitelist || runtime.OWL_DIRECTIVE_WHITELIST);
    }

    collectDirectives(node, found) {
      if (!node || typeof node !== "object") return found;
      if (templateIsText(node) || node.nodeType === 8) return found;
      const attrs = templateAttrMap(node);
      for (const key of Object.keys(attrs)) {
        if (!key.startsWith("t-")) continue;
        if (key.startsWith("t-att-")) continue;
        if (!found.includes(key)) found.push(key);
      }
      for (const child of templateChildNodes(node))
        this.collectDirectives(child, found);
      return found;
    }

    validate(node, templateName, compilerName) {
      const errors = [];
      const directives = this.collectDirectives(node, []).sort();
      for (const directive of directives) {
        if (directive === "t-att-" || directive.startsWith("t-att-")) continue;
        if (this.directives.has(directive)) continue;
        const error = {
          directive: directive,
          template: templateName || null,
          compiler: compilerName || this.name,
          message: "Forbidden directive " + directive + " used in arch"
            + (templateName ? " (" + templateName + ")" : "")
        };
        errors.push(error);
        if (typeof console !== "undefined" && console && typeof console.error === "function")
          console.error("[jodoo] " + error.message);
      }
      return { directives: directives, errors: errors };
    }

    compile(templateName) {
      const node = runtime.templates[templateName];
      if (!node) return null;
      const compilerName = compilerNameOf(this);
      const key = compilerName + "|" + templateOuterHtml(node);
      const cached = runtime.compiledTemplates.get(key);
      if (cached) return cached;
      const checked = this.validate(node, templateName, compilerName);
      const compiled = {
        name: templateName,
        compiler: compilerName,
        cacheKey: key,
        template: node,
        directives: checked.directives,
        errors: checked.errors
      };
      runtime.compiledTemplates.set(key, compiled);
      return compiled;
    }
  };

  /** Compiles a registered template name; cached by compiler name + outer HTML. */
  runtime.compileTemplate = function compileTemplate(templateName, compiler) {
    const instance = compilerFor(compiler);
    return instance.compile(templateName);
  };

  /**
   * Compiles a form arch into one FormRenderer template (no t-name collection)
   * plus an optional ButtonBox sub-template when the arch has a header.
   */
  runtime.compileFormArch = function compileFormArch(arch, compiler) {
    const instance = compilerFor(compiler);
    const compilerName = compilerNameOf(instance);
    const source = typeof arch === "string" ? arch : templateOuterHtml(arch);
    const key = compilerName + "|FormRenderer|" + source;
    const cached = runtime.compiledTemplates.get(key);
    if (cached) return cached;
    let root = arch && typeof arch === "object" ? arch : null;
    if (!root) {
      try {
        const doc = new DOMParser().parseFromString(String(source || ""), "application/xml");
        const broken = !doc || !doc.documentElement
          || (typeof doc.getElementsByTagName === "function"
            && doc.getElementsByTagName("parsererror").length > 0);
        if (!broken) root = doc.documentElement;
      } catch (e) { root = null; }
    }
    if (!root) return null;
    const checked = instance.validate(root, "FormRenderer", compilerName);
    const templateNode = { nodeType: 1, tagName: "t",
      attributes: [{ name: "t-name", value: "FormRenderer" }], childNodes: [root] };
    const subTemplates = [];
    let buttonBox = null;
    const header = findTemplateTag(root, "header");
    if (header) {
      subTemplates.push("ButtonBox");
      buttonBox = { nodeType: 1, tagName: "t",
        attributes: [{ name: "t-name", value: "ButtonBox" }],
        childNodes: templateChildNodes(header) };
    }
    const compiled = {
      name: "FormRenderer",
      templateName: "FormRenderer",
      compiler: compilerName,
      cacheKey: key,
      template: templateNode,
      buttonBox: buttonBox,
      subTemplates: subTemplates,
      directives: checked.directives,
      errors: checked.errors,
      source: source
    };
    runtime.compiledTemplates.set(key, compiled);
    return compiled;
  };

  runtime.invalidateTemplateCaches = function invalidateTemplateCaches() {
    if (sdk && typeof sdk.invalidateDerivedCaches === "function") sdk.invalidateDerivedCaches();
  };
  runtime.templateCompiler = new runtime.QWebCompiler("default", runtime.OWL_DIRECTIVE_WHITELIST);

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
      return sdk.Expression.evaluate(ast, scope, { allowEnvFunctions: true });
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
      const compiled = runtime.compileTemplate(calledName);
      if (!compiled || TEMPLATE_NESTING > 64) return "";
      const callScope = Object.create(scope);
      renderTemplateChildren(templateChildNodes(node), callScope, templateName);
      TEMPLATE_NESTING++;
      try {
        return renderTemplateElement(compiled.template, callScope, calledName,
          templateAttrMap(compiled.template));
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
      return "<" + tag + templateAttributes(attrs, scope, templateName)
        + templateKeyAttr(attrs, scope, templateName, tag) + ">"
        + inner + "</" + tag + ">";
    }
    if (attrs["t-out"] !== undefined) {
      const inner = templateOutput(templateEvaluate(attrs["t-out"], scope, templateName));
      if (tag === "t" || tag === "") return inner;
      return "<" + tag + templateAttributes(attrs, scope, templateName)
        + templateKeyAttr(attrs, scope, templateName, tag) + ">"
        + inner + "</" + tag + ">";
    }
    if (tag === "t") return renderTemplateChildren(templateChildNodes(node), scope, templateName);
    if (!tag) return "";
    const inner = renderTemplateChildren(templateChildNodes(node), scope, templateName);
    return "<" + tag + templateAttributes(attrs, scope, templateName)
      + templateKeyAttr(attrs, scope, templateName, tag) + ">" + inner
      + (TEMPLATE_VOID_TAGS.has(tag) ? "" : "</" + tag + ">");
  }

  /** Emits the keyed-iteration marker consumed by minimal DOM reconciliation. */
  function templateKeyAttr(attrs, scope, templateName, tag) {
    if (attrs["t-key"] === undefined || tag === "t" || !tag) return "";
    const value = templateString(templateEvaluate(attrs["t-key"], scope, templateName));
    return ' data-t-key="' + templateEscape(value) + '"';
  }

  /** Renders a registered template name with the given expression scope; null when unknown. */
  runtime.renderTemplate = function renderTemplate(name, scope, compiler) {
    const compiled = runtime.compileTemplate(name, compiler);
    if (!compiled) return null;
    const base = scope && typeof scope === "object" ? scope : Object.create(null);
    return renderTemplateElement(compiled.template, base, name,
      templateAttrMap(compiled.template));
  };

  /** Convenience factory creating a ViewBuilder bound to the shell service container. */
  runtime.createViewBuilder = function createViewBuilder(env, gate) {
    return new runtime.ViewBuilder(env, gate);
  };

  // Materialize canonical OWS view descriptions for all built-in view types.
  if (typeof runtime.resolveViewDescription === "function")
    for (const type of ["search", "list", "form", "kanban", "graph", "pivot",
      "calendar", "dashboard", "map", "gantt"])
      runtime.resolveViewDescription(type);

  // Registry changes invalidate derived caches (labels, compiled templates).
  if (sdk.registry && typeof sdk.registry.category === "function") {
    for (const categoryName of ["views", "fields", "view_widgets", "form_compilers",
      "formatters", "actions", "action_handlers", "error_handlers", "error_dialogs",
      "error_notifications", "systray", "services"]) {
      try {
        const category = sdk.registry.category(categoryName);
        if (category && typeof category.addEventListener === "function")
          category.addEventListener("UPDATE", () => {
            runtime.invalidateTemplateCaches();
          });
      } catch (e) { /* registry category unavailable */ }
    }
  }

  if (typeof sdk.define === "function")
    sdk.define("web.runtime", [], () => runtime);
export {};
