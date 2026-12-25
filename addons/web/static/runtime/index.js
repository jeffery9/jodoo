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

  /** QWeb templates declared by installed addons, keyed by their t-name. */
  runtime.templates = Object.create(null);
  runtime.registerTemplates = function registerTemplates(xml) {
    const doc = new DOMParser().parseFromString(String(xml || ""), "application/xml");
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
