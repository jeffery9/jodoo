(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;

  /** Progressive shell surface identifiers modelled on apps/web-client. */
  const SHELL_SURFACES = Object.freeze({
    NAVBAR: "chrome.navbar",
    APP_SWITCHER: "chrome.app_switcher",
    CONTROL_PANEL: "chrome.control_panel",
    WORKSPACE: "chrome.workspace",
    DIALOGS: "chrome.dialogs",
    STATUS_BAR: "chrome.status_bar",
    COMMAND_PALETTE: "chrome.command_palette",
    DRAWER: "chrome.drawer"
  });
  const CORE_SHELL_SURFACES = Object.freeze([
    SHELL_SURFACES.NAVBAR, SHELL_SURFACES.APP_SWITCHER,
    SHELL_SURFACES.CONTROL_PANEL, SHELL_SURFACES.WORKSPACE, SHELL_SURFACES.DIALOGS
  ]);

  /** Ordered shell surface registry; addons can override a surface with sequence. */
  const shellSurfaceRegistry = new runtime.RuntimeRegistry("shell_surface");

  function registerShellSurface(id, entry, options) {
    if (typeof id !== "string" || !id) return false;
    if (typeof entry !== "function" && (typeof entry !== "object" || entry === null))
      return false;
    shellSurfaceRegistry.add(id, entry, options);
    return true;
  }
  function isShellSurfaceImplemented(id) { return shellSurfaceRegistry.has(id); }
  function missingCoreShellSurfaces() {
    return CORE_SHELL_SURFACES.filter((id) => !shellSurfaceRegistry.has(id));
  }
  function renderSurface(id, context) {
    const entries = shellSurfaceRegistry.getEntries().filter(([key]) => key === id);
    if (!entries.length) return null;
    const fn = entries[entries.length - 1][1];
    return typeof fn === "function" ? fn(context || {}) : fn;
  }

  /** Mounts a shell surface when implemented, otherwise renders a fallback outlet. */
  class ShellOutlet extends runtime.Component {
    static get viewType() { return "shell-outlet"; }
    html() {
      const surface = this.props.surface;
      const rendered = renderSurface(surface, this.props.context);
      if (rendered !== null && rendered !== undefined) return String(rendered);
      return this.props.fallback || "";
    }
  }

  runtime.SHELL_SURFACES = SHELL_SURFACES;
  runtime.CORE_SHELL_SURFACES = CORE_SHELL_SURFACES;
  runtime.shellSurfaceRegistry = shellSurfaceRegistry;
  runtime.registerShellSurface = registerShellSurface;
  runtime.isShellSurfaceImplemented = isShellSurfaceImplemented;
  runtime.missingCoreShellSurfaces = missingCoreShellSurfaces;
  runtime.renderSurface = renderSurface;
  runtime.ShellOutlet = ShellOutlet;

  // Default core surface implementations; addons may override by (re)registering.
  for (const id of CORE_SHELL_SURFACES)
    registerShellSurface(id, (ctx) => (ctx && ctx.label ? String(ctx.label) : ""), { sequence: 50 });
  void sdk;
})();
