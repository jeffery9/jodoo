"use strict";
const path = require("node:path");
const fs = require("node:fs");
const vm = require("node:vm");

const ROOT = path.resolve(__dirname, "../..");
const SDK_DIR = path.join(ROOT, "addons/web/static/sdk");
const SDK_ORDER = ["bus", "decimal", "reactive", "registry", "loader", "attachment", "expr",
  "wasm", "domain", "modifiers", "arch", "rpc", "session", "orm", "onchange", "action",
  "search", "shell"];
const RUNTIME_ORDER = ["component", "registry", "icon", "store", "html-editor", "fields", "widgets", "binding", "view", "shell", "menu", "chrome",
  "navbar", "cog", "control-panel", "action-container", "search-view", "list-view", "form-view",
  "kanban-view", "chart-view", "map-view", "gantt-view", "bridge", "index"];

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

/** Strips native ES module syntax to mirror the deterministic asset/bundle compiler. */
function stripEsmSyntax(source, ns) {
  const namespace = ns === "runtime" ? "globalThis.jodooRuntime" : "globalThis.jodooSDK";
  const out = [];
  let inImport = false;
  let inExportList = false;
  for (const line of source.split("\n")) {
    const trimmed = line.trim();
    if (inExportList) {
      if (trimmed.endsWith(";") || trimmed.endsWith("= sdk;")) inExportList = false;
      continue;
    }
    if (inImport) {
      if (trimmed.endsWith(";")) inImport = false;
      continue;
    }
    const ns = /^\s*import\s*\*\s*as\s*([\w$]+)\s*from\s*"[^"]+";\s*$/.exec(line);
    if (ns) {
      out.push("const " + ns[1] + " = globalThis.jodooSDK;");
      continue;
    }
    const imp = /^\s*import\s*\{([^}]+)\}\s*from\s*"([^"]+)";\s*$/.exec(line);
    if (imp) {
      const decls = imp[1].split(",").map((s) => s.trim()).filter(Boolean)
        .map((n) => n + " = " + namespace + "." + n);
      if (decls.length) out.push("const " + decls.join(", ") + ";");
      continue;
    }
    if (trimmed.startsWith("import ") && trimmed.endsWith(";") && !trimmed.includes("(")) continue;
    if (trimmed.startsWith("import ") && !trimmed.includes("(")) {
      if (!trimmed.endsWith(";")) inImport = true;
      continue;
    }
    if (trimmed.startsWith("export * from ")
            || (trimmed.startsWith("export {") && trimmed.includes(" from "))) continue;
    if (trimmed.startsWith("export {") || trimmed.startsWith("export const {")) {
      if (!trimmed.endsWith(";")) inExportList = true;
      continue;
    }
    out.push(trimmed.startsWith("export ") ? line.replace(/^(\s*)export /, "$1") : line);
  }
  return out.join("\n");
}

/** Loads the native ES module SDK into a clean global window and returns window.jodooSDK. */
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
  const bundled = SDK_ORDER.map((name) => {
    const file = path.join(SDK_DIR, name + ".js");
    return "{\n" + stripEsmSyntax(fs.readFileSync(file, "utf8"), "sdk") + "\n}";
  }).join("\n");
  vm.runInThisContext("{\n" + bundled + "\n}", { filename: "sdk.bundle.js" });
  // Mirror runtime/index.js DOM capability injection for the semantic SDK.
  global.jodooSDK.ArchCompiler.setParser((xml) => new MiniDOMParser().parseFromString(xml));
  global.jodooSDK.SessionManager.setStorage(global.localStorage);
  return global.jodooSDK;
}

function readAsset(relative) {
  return require("node:fs").readFileSync(path.join(ROOT, relative), "utf8");
}

module.exports = { ROOT, SDK_DIR, SDK_ORDER, RUNTIME_ORDER, loadSdk, stripEsmSyntax, readAsset,
  MiniDOMParser };
