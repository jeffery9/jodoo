"use strict";
const path = require("node:path");

const ROOT = path.resolve(__dirname, "../..");
const SDK_DIR = path.join(ROOT, "addons/web/static/sdk");
const SDK_ORDER = ["bus", "decimal", "expr", "domain", "wasm", "modifiers", "arch", "rpc",
  "session", "reactive", "orm", "onchange", "action", "registry", "search", "shell", "loader", "attachment"];
const RUNTIME_ORDER = ["component", "registry", "icon", "store", "html-editor", "fields", "widgets", "binding", "view", "shell", "menu", "chrome",
  "navbar", "cog", "control-panel", "action-container", "search-view", "list-view", "form-view",
  "kanban-view", "chart-view", "map-view", "bridge", "index"];

function decodeEntities(text) {
  return String(text).replace(/&(lt|gt|amp|quot|apos|#39);/g, (_, e) => ({
    lt: "<", gt: ">", amp: "&", quot: '"', apos: "'", "#39": "'"
  })[e]);
}

/** Minimal XML reader for ArchCompiler tests; no third-party DOM dependency. */
function parseElement(xml, pos) {
  const start = xml.indexOf("<", pos);
  if (start < 0) return { node: null, pos: xml.length };
  if (xml.startsWith("<!--", start)) {
    const end = xml.indexOf("-->", start + 4);
    return parseElement(xml, end < 0 ? xml.length : end + 3);
  }
  if (xml[start + 1] === "/") {
    const end = xml.indexOf(">", start);
    return { node: null, pos: end < 0 ? xml.length : end + 1, close: xml.slice(start + 2, end).trim() };
  }
  let cursor = start + 1;
  let nameMatch = /^[^\s/>]+/.exec(xml.slice(cursor));
  if (!nameMatch) throw new Error("malformed XML tag");
  const tagName = nameMatch[0];
  cursor += tagName.length;
  let tailEnd = -1;
  for (let i = cursor; i < xml.length; i++) {
    if (xml[i] === '"' || xml[i] === "'") {
      const quote = xml[i++];
      while (i < xml.length && xml[i] !== quote) i++;
      continue;
    }
    if (xml[i] === ">") { tailEnd = i; break; }
  }
  if (tailEnd < 0) throw new Error("unterminated XML tag");
  const head = xml.slice(cursor, tailEnd);
  const selfClosing = head.endsWith("/");
  const attributes = [];
  const attrRe = /([a-zA-Z_:][\w:.-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')/g;
  let m;
  while ((m = attrRe.exec(head)) !== null)
    attributes.push({ name: m[1], value: decodeEntities(m[2] !== undefined ? m[2] : m[3]) });
  const element = { tagName: tagName, attributes: attributes, childNodes: [], nodeType: 1 };
  if (selfClosing) return { node: element, pos: tailEnd + 1 };
  cursor = tailEnd + 1;
  while (cursor < xml.length) {
    const next = xml.indexOf("<", cursor);
    if (next < 0) {
      const text = decodeEntities(xml.slice(cursor));
      if (text.trim()) element.childNodes.push({ nodeType: 3, nodeValue: text });
      break;
    }
    const text = decodeEntities(xml.slice(cursor, next));
    if (text.trim()) element.childNodes.push({ nodeType: 3, nodeValue: text });
    const child = parseElement(xml, next);
    if (child.close) {
      if (child.close !== tagName) throw new Error("mismatched closing tag: " + child.close);
      return { node: element, pos: child.pos };
    }
    if (child.node) element.childNodes.push(child.node);
    cursor = child.pos;
  }
  throw new Error("unclosed XML tag: " + tagName);
}

class MiniDOMParser {
  parseFromString(xml) {
    try {
      const parsed = parseElement(String(xml), 0);
      if (!parsed.node) throw new Error("no root element");
      return {
        documentElement: parsed.node,
        getElementsByTagName() { return []; }
      };
    } catch (e) {
      return {
        documentElement: { tagName: "parsererror", attributes: [], childNodes: [] },
        getElementsByTagName(name) { return name === "parsererror" ? [{}] : []; }
      };
    }
  }
}

/** Loads the layered SDK into a clean global window and returns window.jodooSDK. */
function loadSdk() {
  global.window = global;
  global.DOMParser = MiniDOMParser;
  global.localStorage = {
    _values: new Map(),
    getItem(k) { return this._values.has(k) ? this._values.get(k) : null; },
    setItem(k, v) { this._values.set(k, String(v)); }
  };
  delete global.jodooSDK;
  delete global.odoo;
  delete global.define;
  delete global.require;
  for (const name of SDK_ORDER) {
    const file = path.join(SDK_DIR, name + ".js");
    delete require.cache[require.resolve(file)];
    require(file);
  }
  // Mirror runtime/index.js DOM capability injection for the semantic SDK.
  global.jodooSDK.ArchCompiler.setParser((xml) => new MiniDOMParser().parseFromString(xml));
  global.jodooSDK.SessionManager.setStorage(global.localStorage);
  return global.jodooSDK;
}

function readAsset(relative) {
  return require("node:fs").readFileSync(path.join(ROOT, relative), "utf8");
}

module.exports = { ROOT, SDK_DIR, SDK_ORDER, RUNTIME_ORDER, loadSdk, readAsset,
  MiniDOMParser };
