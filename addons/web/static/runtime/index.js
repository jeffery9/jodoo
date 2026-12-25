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
    // text/html keeps the fragment inert; Chromium's XML document viewer emits
    // an inline style that the strict CSP rejects for application/xml documents.
    const doc = new DOMParser().parseFromString(String(xml || ""), "text/html");
    if (!doc || !doc.documentElement || typeof doc.getElementsByTagName !== "function") return runtime.templates;
    for (const node of doc.getElementsByTagName("t")) {
      let name = null;
      if (typeof node.getAttribute === "function") name = node.getAttribute("t-name");
      else if (Array.isArray(node.attributes))
        name = (node.attributes.find((a) => a.name === "t-name") || {}).value;
      if (name) runtime.templates[name] = node;
    }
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

  /** Convenience factory creating a ViewBuilder bound to the shell service container. */
  runtime.createViewBuilder = function createViewBuilder(env, gate) {
    return new runtime.ViewBuilder(env, gate);
  };

  // Materialize canonical OWCS view descriptions for all built-in view types.
  if (typeof runtime.resolveViewDescription === "function")
    for (const type of ["search", "list", "form", "kanban", "graph", "pivot",
      "calendar", "dashboard", "map"])
      runtime.resolveViewDescription(type);

  if (typeof sdk.define === "function")
    sdk.define("web.runtime", [], () => runtime);
})();
