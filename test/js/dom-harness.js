"use strict";
/** Zero-dependency DOM + HTTP harness for executing the real browser webclient in Node. */
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { stripEsmSyntax } = require("./helpers");

const ROOT = path.resolve(__dirname, "../..");
const STATIC = path.join(ROOT, "addons/web/static");
const SDK_ORDER = ["bus", "decimal", "reactive", "registry", "loader", "attachment", "expr",
  "wasm", "domain", "modifiers", "arch", "rpc", "session", "orm", "onchange", "action",
  "search", "shell"];
const RUNTIME_ORDER = ["component", "registry", "icon", "store", "html-editor", "fields", "widgets", "binding", "view", "shell", "menu", "chrome",
  "navbar", "cog", "control-panel", "action-container", "search-view", "list-view", "form-view",
  "kanban-view", "chart-view", "map-view", "gantt-view", "bridge", "index"];
const VOID_TAGS = new Set(["meta", "link", "input", "br", "img", "hr", "source", "area", "base", "col"]);
const AUTO_CLOSE = {
  p: new Set(["p", "div", "table", "h3", "h4"]),
  td: new Set(["td", "th", "tr"]),
  th: new Set(["td", "th", "tr"]),
  tr: new Set(["tr", "thead", "tbody", "table"]),
  option: new Set(["option", "select"])
};

function decodeEntities(text) {
  return String(text).replace(/&(lt|gt|amp|quot|apos|#39);/g, (_, e) => ({
    lt: "<", gt: ">", amp: "&", quot: '"', apos: "'", "#39": "'"
  })[e]);
}

function serializeAttributes(attrs) {
  return Object.keys(attrs).map((k) => {
    const v = attrs[k];
    return v === "" ? " " + k : ' ' + k + '="' + String(v).replace(/"/g, "&quot;") + '"';
  }).join("");
}

class Element {
  constructor(tagName, attributes, ownerDocument) {
    this.tagName = String(tagName || "div").toUpperCase();
    this.localName = this.tagName.toLowerCase();
    this.attributes = Object.assign(Object.create(null), attributes || {});
    this.ownerDocument = ownerDocument;
    this.children = [];
    this.parentNode = null;
    this.listeners = Object.create(null);
    this._text = "";
    this._classList = null;
    this._dataset = null;
    this.onkeydown = null;
    this._valueInitialized = this.localName === "input" || this.localName === "textarea";
    this._value = this.attributes.value !== undefined ? this.attributes.value : "";
    this._checked = this.attributes.checked !== undefined;
  }

  get id() { return this.attributes.id || ""; }
  get name() { return this.attributes.name || ""; }
  setAttribute(name, value) {
    this.attributes[String(name)] = String(value);
    if (name === "checked") this._checked = true;
  }
  getAttribute(name) { return this.attributes[String(name)] !== undefined ? this.attributes[String(name)] : null; }
  hasAttribute(name) { return this.attributes[String(name)] !== undefined; }
  removeAttribute(name) {
    delete this.attributes[String(name)];
    if (name === "checked") this._checked = false;
  }
  get disabled() { return this.attributes.disabled !== undefined; }
  set disabled(value) {
    if (value) this.attributes.disabled = "";
    else delete this.attributes.disabled;
  }
  get required() { return this.attributes.required !== undefined; }
  set required(value) {
    if (value) this.attributes.required = "";
    else delete this.attributes.required;
  }
  get hidden() { return this.attributes.hidden !== undefined; }
  set hidden(value) {
    if (value) this.attributes.hidden = "";
    else delete this.attributes.hidden;
  }
  get checked() { return this._checked; }
  set checked(value) { this._checked = Boolean(value); }
  get type() { return this.attributes.type || (this.localName === "button" ? "submit" : "text"); }
  get className() { return this.attributes.class || ""; }
  set className(v) { this.attributes.class = String(v); }
  get firstChild() { return this.children[0] || null; }

  get classList() {
    if (!this._classList) {
      const self = this;
      this._classList = {
        contains(name) { return self.className.split(/\s+/).includes(name); },
        add(name) {
          const parts = self.className.split(/\s+/).filter(Boolean);
          if (!parts.includes(name)) parts.push(name);
          self.className = parts.join(" ");
        },
        remove(name) {
          self.className = self.className.split(/\s+/).filter((p) => p && p !== name).join(" ");
        },
        toggle(name, force) {
          const has = this.contains(name);
          if (force === undefined ? has : !force) this.remove(name);
          else this.add(name);
          return force === undefined ? !has : !!force;
        }
      };
    }
    return this._classList;
  }

  get dataset() {
    if (!this._dataset) {
      const self = this;
      this._dataset = new Proxy(Object.create(null), {
        get(_, key) {
          if (typeof key !== "string") return undefined;
          const attr = "data-" + key.replace(/[A-Z]/g, (c) => "-" + c.toLowerCase());
          return self.attributes[attr];
        },
        set(_, key, value) {
          const attr = "data-" + key.replace(/[A-Z]/g, (c) => "-" + c.toLowerCase());
          self.attributes[attr] = String(value);
          return true;
        },
        has(_, key) {
          const attr = "data-" + key.replace(/[A-Z]/g, (c) => "-" + c.toLowerCase());
          return attr in self.attributes;
        }
      });
    }
    return this._dataset;
  }

  get value() {
    if (this.localName === "select") {
      const options = this.querySelectorAll("option");
      const selected = options.find((o) => o.attributes.selected !== undefined);
      if (this._valueInitialized === false) return selected ? selected.value : (options[0] ? options[0].value : "");
      return this._value;
    }
    return this._value;
  }
  set value(v) {
    this._value = String(v == null ? "" : v);
    this._valueInitialized = true;
    if (this.localName === "select")
      for (const o of this.querySelectorAll("option"))
        if (o.value === this._value) o.attributes.selected = "";
        else delete o.attributes.selected;
  }

  get textContent() {
    if (this.localName === "#text") return this._text;
    if (this.children.length) return this.children.map((c) => c.textContent).join("");
    return this._text;
  }
  set textContent(v) {
    this._text = String(v == null ? "" : v);
    this.children = [];
  }
  get innerHTML() {
    if (this.localName === "#text") return this._text;
    return this.children.map((c) => c.outerHTML).join("")
      + (this.children.length ? "" : this._text.replace(/&/g, "&amp;").replace(/</g, "&lt;"));
  }
  get outerHTML() {
    if (this.localName === "#text")
      return this._text.replace(/&/g, "&amp;").replace(/</g, "&lt;");
    return "<" + this.localName + serializeAttributes(this.attributes) + ">"
      + this.innerHTML + (VOID_TAGS.has(this.localName) ? "" : "</" + this.localName + ">");
  }
  set innerHTML(html) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = "";
    if (html == null || html === "") return;
    const parsed = parseHtmlFragment(String(html), this.ownerDocument);
    for (const node of parsed.slice()) this.appendChild(node);
    this._valueInitialized = false;
  }

  appendChild(node) {
    if (node.parentNode) node.parentNode.removeChild(node);
    node.parentNode = this;
    this.children.push(node);
    return node;
  }
  insertBefore(node, ref) {
    if (!ref) return this.appendChild(node);
    if (node.parentNode) node.parentNode.removeChild(node);
    const index = this.children.indexOf(ref);
    if (index < 0) return this.appendChild(node);
    node.parentNode = this;
    this.children.splice(index, 0, node);
    return node;
  }
  removeChild(node) {
    const index = this.children.indexOf(node);
    if (index >= 0) {
      this.children.splice(index, 1);
      node.parentNode = null;
    }
    return node;
  }
  remove() { if (this.parentNode) this.parentNode.removeChild(this); }
  contains(node) {
    let current = node;
    while (current) {
      if (current === this) return true;
      current = current.parentNode;
    }
    return false;
  }

  addEventListener(type, fn) {
    if (!this.listeners[type]) this.listeners[type] = [];
    this.listeners[type].push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners[type] || [];
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }
  dispatch(type, extra) {
    const event = Object.assign({
      type: type, target: this, currentTarget: this, bubbles: true,
      defaultPrevented: false,
      preventDefault() { this.defaultPrevented = true; },
      stopPropagation() { this._stopped = true; }
    }, extra || {});
    let node = this;
    while (node) {
      event.currentTarget = node;
      for (const fn of (node.listeners[type] || []).slice()) fn(event);
      if (type === "keydown" && typeof node.onkeydown === "function") node.onkeydown(event);
      if (event._stopped || !event.bubbles) break;
      node = node.parentNode || (node === this.ownerDocument.documentElement
        || node === this.ownerDocument ? null : null);
    }
    return event;
  }
  click() { return this.dispatch("click"); }
  fireChange() { return this.dispatch("change"); }
  fireInput() { return this.dispatch("input"); }

  matches(selector) {
    return selector.split(",").some((part) => matchesCompound(this, part.trim()));
  }
  closest(selector) {
    let node = this;
    while (node && node.tagName) {
      if (node.matches(selector)) return node;
      node = node.parentNode;
    }
    return null;
  }
  querySelectorAll(selector) {
    const out = [];
    const groups = String(selector || "").split(",").map((s) => s.trim()).filter(Boolean);
    const walk = (node) => {
      for (const child of node.children) {
        if (groups.some((g) => matchesDescendant(child, g))) out.push(child);
        walk(child);
      }
    };
    walk(this);
    return out;
  }
  querySelector(selector) { return this.querySelectorAll(selector)[0] || null; }
}

function matchesSimple(el, token) {
  if (!token) return true;
  if (token === "*") return true;
  const re = /^([a-z0-9-]*)?(?:(?:[#.][\w-]+)|(?:\[[^\]]+\]))*$/i;
  const m = re.exec(token);
  if (!m) return false;
  if (m[1] && el.localName !== m[1].toLowerCase()) return false;
  const rest = token.slice((m[1] || "").length);
  const parts = rest.match(/[#.][\w-]+|\[[^\]]+\]/g) || [];
  for (const part of parts) {
    if (part[0] === "#") { if (el.id !== part.slice(1)) return false; }
    else if (part[0] === ".") { if (!el.classList.contains(part.slice(1))) return false; }
    else {
      const inner = part.slice(1, -1);
      const eq = /^([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s]+))$/.exec(inner);
      if (eq) {
        const key = eq[1];
        const expected = eq[2] !== undefined ? eq[2] : (eq[3] !== undefined ? eq[3] : eq[4]);
        const actual = key === "class" ? el.className : el.attributes[key];
        if (actual !== expected) return false;
      } else {
        if (!(inner in el.attributes)) return false;
      }
    }
  }
  return true;
}

function matchesCompound(el, selector) {
  const parts = selector.trim().split(/\s+/).filter(Boolean);
  if (!parts.length) return false;
  if (!matchesSimple(el, parts[parts.length - 1])) return false;
  let node = el.parentNode;
  for (let i = parts.length - 2; i >= 0; i--) {
    let found = false;
    while (node && node.tagName) {
      if (matchesSimple(node, parts[i])) { found = true; node = node.parentNode; break; }
      node = node.parentNode;
    }
    if (!found) return false;
  }
  return true;
}

function matchesDescendant(el, selector) {
  const parts = selector.trim().split(/\s+/).filter(Boolean);
  return matchesSimple(el, parts[parts.length - 1]);
}

function parseHtmlFragment(html, doc) {
  const root = new Element("#document-fragment", {}, doc);
  const stack = [root];
  let i = 0;
  while (i < html.length) {
    const lt = html.indexOf("<", i);
    if (lt < 0) {
      const text = decodeEntities(html.slice(i));
      if (text.trim()) {
        const node = new Element("#text", {}, doc);
        node._text = text;
        stack[stack.length - 1].appendChild(node);
      }
      break;
    }
    if (lt > i) {
      const text = decodeEntities(html.slice(i, lt));
      if (text.trim()) {
        const node = new Element("#text", {}, doc);
        node._text = text;
        stack[stack.length - 1].appendChild(node);
      }
    }
    if (html.startsWith("<!--", lt)) {
      i = html.indexOf("-->", lt + 4);
      i = i < 0 ? html.length : i + 3;
      continue;
    }
    if (html[lt + 1] === "/") {
      const end = html.indexOf(">", lt + 2);
      const tag = html.slice(lt + 2, end).trim().toLowerCase();
      for (let s = stack.length - 1; s > 0; s--) {
        if (stack[s].localName === tag) { stack.length = s; break; }
      }
      i = end + 1;
      continue;
    }
    let cursor = lt + 1;
    const nameMatch = /^[a-zA-Z][\w:-]*/.exec(html.slice(cursor));
    if (!nameMatch) { i = lt + 1; continue; }
    const tag = nameMatch[0].toLowerCase();
    cursor += tag.length;
    let tailEnd = -1;
    for (let j = cursor; j < html.length; j++) {
      if (html[j] === '"' || html[j] === "'") {
        const quote = html[j++];
        while (j < html.length && html[j] !== quote) j++;
        continue;
      }
      if (html[j] === ">") { tailEnd = j; break; }
    }
    if (tailEnd < 0) break;
    const head = html.slice(cursor, tailEnd);
    const explicitClose = head.endsWith("/");
    const selfClosing = explicitClose || VOID_TAGS.has(tag);
    const attrs = Object.create(null);
    const attrRe = /([a-zA-Z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')|([a-zA-Z_:][\w:.-]*)/g;
    let m;
    while ((m = attrRe.exec(explicitClose ? head.slice(0, -1) : head)) !== null) {
      const key = m[1] || m[4];
      attrs[key] = m[2] !== undefined ? decodeEntities(m[2])
        : (m[3] !== undefined ? decodeEntities(m[3]) : "");
    }
    const auto = AUTO_CLOSE[stack[stack.length - 1].localName];
    if (auto && auto.has(tag)) stack.pop();
    const el = new Element(tag, attrs, doc);
    stack[stack.length - 1].appendChild(el);
    if (!selfClosing) stack.push(el);
    i = tailEnd + 1;
  }
  return root.children;
}

class Document {
  constructor() {
    this.documentElement = new Element("html", {}, this);
    this.body = new Element("body", {}, this);
    this.head = new Element("head", {}, this);
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.listeners = Object.create(null);
  }
  createElement(tag) { return new Element(tag, {}, this); }
  getElementById(id) { return this.body.querySelectorAll("*").find((e) => e.id === id)
    || this.head.querySelectorAll("*").find((e) => e.id === id) || null; }
  querySelectorAll(sel) { return this.documentElement.querySelectorAll(sel); }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }
  addEventListener(type, fn) {
    if (!this.listeners[type]) this.listeners[type] = [];
    this.listeners[type].push(fn);
  }
  removeEventListener(type, fn) {
    const list = this.listeners[type];
    if (!list) return;
    const index = list.indexOf(fn);
    if (index >= 0) list.splice(index, 1);
  }
  dispatch(type, extra) {
    const event = Object.assign({ type: type, target: this, currentTarget: this,
      bubbles: true, defaultPrevented: false,
      preventDefault() { this.defaultPrevented = true; },
      stopPropagation() { this._stopped = true; } }, extra || {});
    for (const fn of (this.listeners[type] || []).slice()) fn(event);
    return event;
  }
}

function parseIndexHtml() {
  const html = fs.readFileSync(path.join(STATIC, "index.html"), "utf8");
  const bodyMatch = /<body[^>]*>([\s\S]*)<\/body>/i.exec(html);
  const headMatch = /<head[^>]*>([\s\S]*)<\/head>/i.exec(html);
  const doc = new Document();
  for (const node of parseHtmlFragment(bodyMatch ? bodyMatch[1] : "", doc).slice())
    doc.body.appendChild(node);
  for (const node of parseHtmlFragment(headMatch ? headMatch[1] : "", doc).slice())
    doc.head.appendChild(node);
  return doc;
}

/** Minimal XML DOM adapter so SDK ArchCompiler can parse arch strings in Node. */
function xmlNodeOf(el) {
  if (el.localName === "#text") return { nodeType: 3, nodeValue: el._text, childNodes: [] };
  return {
    nodeType: 1,
    tagName: el.tagName,
    attributes: Object.keys(el.attributes).map((name) => ({ name, value: el.attributes[name] })),
    childNodes: el.children.map(xmlNodeOf)
  };
}

class DOMParserShim {
  parseFromString(xml) {
    const roots = parseHtmlFragment(String(xml || ""), new Document())
      .filter((node) => node.localName !== "#text");
    const documentElement = roots.length ? xmlNodeOf(roots[0]) : null;
    const all = [];
    const collect = (node) => {
      if (node.nodeType !== 1) return;
      all.push(node);
      for (const child of node.childNodes) collect(child);
    };
    if (documentElement) collect(documentElement);
    return {
      documentElement: documentElement,
      getElementsByTagName(tag) {
        const wanted = String(tag || "").toLowerCase();
        return all.filter((node) => node.tagName.toLowerCase() === wanted);
      }
    };
  }
}

/** Builds an isolated browser-like sandbox and executes the real SDK + app.js. */
function createHarness(options) {
  const opt = options || {};
  const document = opt.document || parseIndexHtml();
  const calls = [];
  const storage = new Map();
  const session = new Map();
  const timers = new Set();
  const handlers = opt.handlers || {};
  const sandbox = {
    document: document,
    addEventListener(type, fn) { document.addEventListener(type, fn); },
    localStorage: {
      getItem(k) { return storage.has(k) ? storage.get(k) : null; },
      setItem(k, v) { storage.set(k, String(v)); },
      removeItem(k) { storage.delete(k); }
    },
    sessionStorage: {
      getItem(k) { return session.has(k) ? session.get(k) : null; },
      setItem(k, v) { session.set(k, String(v)); },
      removeItem(k) { session.delete(k); }
    },
    location: Object.assign({ hash: "", pathname: "/web", search: "" }, opt.location || {}),
    history: { replaceState(_state, _title, url) {
      if (typeof url === "string" && url.startsWith("#")) sandbox.location.hash = url.slice(1);
    } },
    URLSearchParams: URLSearchParams,
    DOMParser: DOMParserShim,
    setTimeout(fn, delay) {
      const id = setTimeout(() => { timers.delete(id); fn(); }, delay || 0);
      timers.add(id);
      return id;
    },
    clearTimeout(id) { clearTimeout(id); timers.delete(id); },
    console: console,
    fetch(url, init) {
      const verb = String((init && init.method) || "GET").toUpperCase();
      const parsed = new URL(String(url), "http://localhost");
      const route = parsed.pathname;
      const params = Object.fromEntries(parsed.searchParams);
      let body = {};
      if (init && init.body) { try { body = JSON.parse(init.body); } catch (e) { body = {}; } }
      const entry = { route: route, method: verb, params: params, body: body, url: String(url) };
      calls.push(entry);
      if (opt.onFetch) {
        const custom = opt.onFetch(entry);
        if (custom) return Promise.resolve(custom);
      }
      const handler = handlers[route]
        || (route.startsWith("/web/dataset/call_kw/") ? handlers["/web/dataset/call_kw"] : undefined);
      const result = typeof handler === "function" ? handler(entry) : handler;
      if (result === undefined) {
        return Promise.resolve({ ok: false, status: 404, json: () => Promise.resolve({ error: "no mock for " + route }) });
      }
      return Promise.resolve({ ok: result.ok !== false, status: result.status || 200,
        json: () => Promise.resolve(result) });
    }
  };
  sandbox.window = sandbox;
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  for (const name of SDK_ORDER) {
    vm.runInContext("{" + stripEsmSyntax(fs.readFileSync(path.join(STATIC, "sdk", name + ".js"), "utf8")) + "}",
      sandbox, { filename: name + ".js" });
  }
  for (const name of RUNTIME_ORDER) {
    vm.runInContext("{" + stripEsmSyntax(fs.readFileSync(path.join(STATIC, "runtime", name + ".js"), "utf8"), "runtime") + "}",
      sandbox, { filename: "runtime/" + name + ".js" });
  }
  const xmlDir = path.join(STATIC, "src", "xml");
  if (fs.existsSync(xmlDir)) {
    for (const file of fs.readdirSync(xmlDir).filter((f) => f.endsWith(".xml")).sort())
      sandbox.jodooRuntime.registerTemplates(
        fs.readFileSync(path.join(xmlDir, file), "utf8"));
  }
  if (typeof opt.onBeforeApp === "function") opt.onBeforeApp(sandbox);
  if (!opt.deferApp)
    vm.runInContext("{" + stripEsmSyntax(fs.readFileSync(path.join(STATIC, "app.js"), "utf8"), "runtime") + "\n}",
      sandbox, { filename: "app.js" });
  return {
    sandbox: sandbox, document: document, calls: calls,
    sdk: sandbox.jodooSDK, app: sandbox.jodoo,
    byId(id) { return document.getElementById(id); },
    html(id) { const el = document.getElementById(id); return el ? el.innerHTML : ""; },
    openApp(index) {
      const cards = document.querySelectorAll('#apps [data-action="select-app"]');
      const card = cards[index || 0];
      if (!card) throw new Error("no application card at index " + (index || 0));
      card.click();
    },
    async settle(rounds) {
      for (let i = 0; i < (rounds || 8); i++)
        await new Promise((resolve) => setImmediate(resolve));
    },
    async finishTimers() {
      for (const id of Array.from(timers)) {
        clearTimeout(id);
        timers.delete(id);
      }
      await this.settle(2);
    }
  };
}

module.exports = { ROOT, STATIC, SDK_ORDER, RUNTIME_ORDER, Element, Document,
  parseHtmlFragment, parseIndexHtml, createHarness };
