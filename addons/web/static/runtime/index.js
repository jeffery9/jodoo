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

  /** Convenience factory creating a ViewBuilder bound to the shell service container. */
  runtime.createViewBuilder = function createViewBuilder(env, gate) {
    return new runtime.ViewBuilder(env, gate);
  };

  // Materialize canonical OWCS view descriptions for all built-in view types.
  if (typeof runtime.resolveViewDescription === "function")
    for (const type of ["search", "list", "form", "kanban", "graph", "pivot",
      "calendar", "dashboard"])
      runtime.resolveViewDescription(type);

  if (typeof sdk.define === "function")
    sdk.define("web.runtime", [], () => runtime);
})();
