(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /** Progressive shell surface identifiers modelled on apps/web-client. */
  const SHELL_SURFACES = Object.freeze({
    NAVBAR: "chrome.navbar",
    APP_SWITCHER: "chrome.app_switcher",
    CONTROL_PANEL: "chrome.control_panel",
    WORKSPACE: "chrome.workspace",
    DIALOGS: "chrome.dialogs",
    STATUS_BAR: "chrome.status_bar",
    COMMAND_PALETTE: "chrome.command_palette",
    DRAWER: "chrome.drawer",
    USER_MENU: "chrome.user_menu",
    LOGIN_PORTAL: "chrome.login_portal"
  });
  const CORE_SHELL_SURFACES = Object.freeze([
    SHELL_SURFACES.NAVBAR, SHELL_SURFACES.APP_SWITCHER,
    SHELL_SURFACES.CONTROL_PANEL, SHELL_SURFACES.WORKSPACE, SHELL_SURFACES.DIALOGS
  ]);

  /** Native shell marker and guard constants modelled on apps/web-client/src/shell/nativeFallback.ts. */
  const FALLBACK_QUERY_PARAM = "webclient";
  const FALLBACK_QUERY_VALUE = "core";
  const FALLBACK_HEADER = "X-WebClient-Shell";
  const HANDOFF_GUARD_PREFIX = "jodoo_shell_fallback:";
  const HANDOFF_GUARD_WINDOW_MS = 5000;

  /** Ordered shell surface registry; addons can override a surface with sequence. */
  const shellSurfaceRegistry = new runtime.RuntimeRegistry("shell_surface");

  function registerShellSurface(id, entry, options) {
    if (typeof id !== "string" || !id) return false;
    if (typeof entry !== "function" && (typeof entry !== "object" || entry === null))
      return false;
    shellSurfaceRegistry.add(id, entry, options);
    return true;
  }
  function removeShellSurface(id) { return shellSurfaceRegistry.remove(id); }
  function isShellSurfaceImplemented(id) { return shellSurfaceRegistry.has(id); }
  function missingCoreShellSurfaces() {
    return CORE_SHELL_SURFACES.filter((id) => !shellSurfaceRegistry.has(id));
  }
  function resolveSurface(id) {
    const entries = shellSurfaceRegistry.getEntries().filter(([key]) => key === id);
    if (!entries.length) return null;
    const [key, entry] = entries[entries.length - 1];
    return { id: key, entry, sequence: shellSurfaceRegistry.sequences.get(key) };
  }
  function renderSurface(id, context) {
    const resolved = resolveSurface(id);
    if (!resolved) return null;
    const entry = resolved.entry;
    if (entry && entry.native === true) return null;
    const fn = typeof entry === "function" ? entry
      : (entry && typeof entry.render === "function" ? entry.render : null);
    if (fn) return fn(context || {});
    return entry && typeof entry.html === "string" ? entry.html : null;
  }

  /** Declares the jodoo core shell surfaces before the addon bridge flushes queued overrides. */
  function registerCoreShellSurfaces() {
    for (const id of Object.values(SHELL_SURFACES)) {
      if (isShellSurfaceImplemented(id)) continue;
      registerShellSurface(id, { label: "jodoo core " + id, native: true }, { sequence: 0 });
    }
  }

  /** Search views configure the control panel; they are not switchable main views. */
  const NON_SWITCHABLE_VIEW_TYPES = new Set(["search"]);
  function isSwitchableView(viewType) {
    return !NON_SWITCHABLE_VIEW_TYPES.has(String(viewType || ""));
  }
  function switchableViewModes(views) {
    return Object.keys(views || {}).filter((mode) => isSwitchableView(mode));
  }

  /** View and client-action surface resolution; null means hand over to the core shell. */
  function viewSurfaceId(viewType) {
    const key = String(viewType || "") === "tree" ? "list" : String(viewType || "");
    return key ? "view." + key : "";
  }
  function actionSurfaceId(tag) { return tag ? "action." + String(tag) : ""; }
  function resolveViewSurface(viewType, registry) {
    const key = String(viewType || "") === "tree" ? "list" : String(viewType || "");
    if (!key) return null;
    const custom = registry && typeof registry.has === "function" ? registry.has(key) : false;
    if (!custom && !runtime.viewRegistry.has(key)) return null;
    return { surface: viewSurfaceId(key), viewType: key, component: runtime.viewRegistry.find(key) };
  }
  function resolveClientActionSurface(tag) {
    if (!tag) return null;
    const entry = runtime.actionRegistry.find(tag);
    if (!entry) return null;
    return { surface: actionSurfaceId(tag), tag: String(tag), component: entry };
  }

  function currentHref(env) {
    if (env && env.href) return env.href;
    if (typeof window !== "undefined" && window.location && window.location.href)
      return window.location.href;
    return "/web";
  }
  function queryParamOf(href, name) {
    const match = String(href || "").match(new RegExp("[?&]" + name + "=([^&#]*)"));
    return match ? decodeURIComponent(match[1]) : null;
  }
  function isFallbackRequested(href) {
    return queryParamOf(href || currentHref(), FALLBACK_QUERY_PARAM) === FALLBACK_QUERY_VALUE;
  }
  function setQueryParam(query, name, value) {
    const filtered = query.split("&").filter((part) => part
      && !new RegExp("^" + name + "=").test(part));
    filtered.push(name + "=" + encodeURIComponent(value));
    return filtered.join("&");
  }
  function buildFallbackUrl(request, env) {
    const req = request || {};
    const sourceHref = req.href || currentHref(env);
    const hashAt = sourceHref.indexOf("#");
    const fragment = hashAt >= 0 ? sourceHref.slice(hashAt) : "";
    const beforeHash = hashAt >= 0 ? sourceHref.slice(0, hashAt) : sourceHref;
    const qAt = beforeHash.indexOf("?");
    let path = qAt >= 0 ? beforeHash.slice(0, qAt) : beforeHash;
    let query = qAt >= 0 ? beforeHash.slice(qAt + 1) : "";
    const action = req.action;
    if (action && action.type === "ir.actions.client" && action.id !== undefined && action.id !== null
        && /^\/(odoo|web|scoped_app)(\/|$)/.test(path)) {
      const prefix = path.startsWith("/scoped_app") ? "scoped_app"
        : path.startsWith("/odoo") ? "odoo" : "web";
      path = "/" + prefix + "/action-" + action.id;
    }
    query = setQueryParam(query, FALLBACK_QUERY_PARAM, FALLBACK_QUERY_VALUE);
    if (req.surface) query = setQueryParam(query, "surface", String(req.surface));
    if (req.reason) query = setQueryParam(query, "reason", String(req.reason));
    if (req.viewType) query = setQueryParam(query, "view_type", String(req.viewType));
    return path + "?" + query + (action && action.type === "ir.actions.client" ? "" : fragment);
  }
  function handoffToFallback(request, env) {
    const req = request || {};
    const sourceHref = req.href || currentHref(env);
    const url = buildFallbackUrl(req, env);
    if (isFallbackRequested(sourceHref))
      return { navigated: false, url, reason: "already-core" };
    const now = (env && env.now) || Date.now;
    const storage = env && "storage" in env ? env.storage
      : (typeof sessionStorage !== "undefined" ? sessionStorage : null);
    const guardKey = HANDOFF_GUARD_PREFIX + url;
    if (storage) {
      try {
        const previous = Number(storage.getItem(guardKey) || 0);
        if (previous && now() - previous < HANDOFF_GUARD_WINDOW_MS)
          return { navigated: false, url, reason: "loop-guard" };
        storage.setItem(guardKey, String(now()));
      } catch (e) { /* storage may be unavailable in private mode */ }
    }
    const canNavigate = typeof window !== "undefined" && window.location
      && typeof window.location.assign === "function";
    const assign = (env && env.assign)
      || ((target) => { if (canNavigate) window.location.assign(target); });
    if (!env || !env.assign) {
      if (!canNavigate) return { navigated: false, url, reason: "navigation-unavailable" };
    }
    assign(url);
    return { navigated: true, url, reason: "navigated" };
  }
  function fallbackNoticeHtml(surface, reason, url) {
    return '<div class="o_shell_fallback" data-surface-fallback="' + escapeHtml(surface)
      + '" data-fallback-reason="' + escapeHtml(reason || "unimplemented-shell-surface")
      + '" role="status"><strong>Handing over to the jodoo core Web Client</strong>'
      + '<p>The shell does not implement "' + escapeHtml(surface) + '" yet.</p>'
      + (url ? '<a class="o_shell_fallback_link" href="' + escapeHtml(url)
        + '">Open in the core shell</a>' : "") + "</div>";
  }

  /**
   * Progressive shell outlet bound to a real DOM region. Native core surfaces
   * leave the existing DOM untouched; addon surfaces take over the region;
   * missing surfaces render a fallback notice with a manual handoff link.
   */
  class ShellOutlet extends runtime.Component {
    static get viewType() { return "shell-outlet"; }
    mount(container) {
      if (!container) throw new Error("mount container is required");
      if (this.mounted) return this;
      this.el = container;
      this.mounted = true;
      this.onMounted();
      this.render();
      return this;
    }
    unmount() {
      if (!this.mounted) return this;
      this.onWillUnmount();
      for (const off of this.subscriptions) off();
      this.subscriptions = [];
      if (this.el) this.el.dataset.shellActive = "inactive";
      this.el = null;
      this.mounted = false;
      return this;
    }
    html() {
      const surface = this.props.surface;
      const rendered = renderSurface(surface, this.props.context);
      return rendered === null || rendered === undefined ? null : String(rendered);
    }
    render() {
      if (!this.el) return this;
      const surface = this.props.surface;
      if (!resolveSurface(surface)) {
        this.el.innerHTML = fallbackNoticeHtml(surface,
          this.props.reason || "unimplemented-shell-surface",
          buildFallbackUrl({ surface: surface, reason: this.props.reason || "unimplemented-shell-surface" }));
        this.el.dataset.shellActive = "fallback";
        return this;
      }
      const rendered = renderSurface(surface, this.props.context);
      if (rendered === null || rendered === undefined) {
        this.el.dataset.shellActive = "native";
        return this;
      }
      this.el.innerHTML = String(rendered);
      this.el.dataset.shellActive = "addon";
      return this;
    }
  }

  /** Extracts session metadata modelled on apps/web-client/src/auth/state.ts. */
  function extractSessionState(sessionInfo) {
    const info = sessionInfo && typeof sessionInfo === "object" ? sessionInfo : {};
    const rawCompanies = info.user_companies || {};
    const current = rawCompanies.current_company;
    const companyId = typeof current === "number" ? current
      : (Array.isArray(current) && typeof current[0] === "number" ? current[0]
        : (typeof info.company_id === "number" ? info.company_id : null));
    const home = info.home_action_id;
    const homeActionId = typeof home === "number" && home > 0 ? home
      : (Array.isArray(home) && typeof home[0] === "number" ? home[0] : null);
    return {
      uid: typeof info.uid === "number" ? info.uid : null,
      name: typeof info.name === "string" ? info.name : null,
      db: typeof info.db === "string" ? info.db : null,
      companyId: companyId,
      userCompanies: rawCompanies.allowed_companies || {},
      currencies: info.currencies || {},
      userContext: info.user_context || {},
      csrfToken: typeof info.csrf_token === "string" ? info.csrf_token : null,
      homeActionId: homeActionId
    };
  }

  /** Typed notification center modelled on apps/web-client/src/layout/notification.ts. */
  class NotificationCenter {
    constructor(limit) {
      this.items = [];
      this.seq = 1;
      this.limit = limit || 50;
    }
    get length() { return this.items.length; }
    get unreadCount() { return this.items.filter((n) => !n.read).length; }
    entries() { return this.items.slice(); }
    push(message, level) {
      const now = new Date();
      const time = typeof now.toLocaleTimeString === "function"
        ? now.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }) : "";
      const entry = {
        id: this.seq++,
        message: String(message),
        level: level || "info",
        time: time,
        at: Date.now(),
        read: false
      };
      this.items.push(entry);
      if (this.items.length > this.limit) this.items.shift();
      return entry;
    }
    markAllAsRead() { for (const entry of this.items) entry.read = true; return this; }
    clearAll() { this.items = []; return this; }
  }

  /** Mounts outlets on every [data-shell-surface] region of the real shell markup. */
  function installShellOutlets(env, context) {
    const outlets = new Map();
    const nodes = document.querySelectorAll("[data-shell-surface]");
    for (const node of nodes) {
      const surface = node.getAttribute("data-shell-surface");
      if (!surface) continue;
      const outlet = new ShellOutlet({ surface, context: context || {} }, env);
      outlet.mount(node);
      outlets.set(surface, outlet);
    }
    return {
      outlets,
      refresh(patch) {
        for (const outlet of outlets.values()) {
          if (patch) Object.assign(outlet.props.context, patch);
          outlet.render();
        }
      }
    };
  }

  runtime.SHELL_SURFACES = SHELL_SURFACES;
  runtime.CORE_SHELL_SURFACES = CORE_SHELL_SURFACES;
  runtime.FALLBACK_QUERY_PARAM = FALLBACK_QUERY_PARAM;
  runtime.FALLBACK_QUERY_VALUE = FALLBACK_QUERY_VALUE;
  runtime.FALLBACK_HEADER = FALLBACK_HEADER;
  runtime.HANDOFF_GUARD_PREFIX = HANDOFF_GUARD_PREFIX;
  runtime.HANDOFF_GUARD_WINDOW_MS = HANDOFF_GUARD_WINDOW_MS;
  runtime.shellSurfaceRegistry = shellSurfaceRegistry;
  runtime.registerShellSurface = registerShellSurface;
  runtime.removeShellSurface = removeShellSurface;
  runtime.isShellSurfaceImplemented = isShellSurfaceImplemented;
  runtime.missingCoreShellSurfaces = missingCoreShellSurfaces;
  runtime.registerCoreShellSurfaces = registerCoreShellSurfaces;
  // Core surfaces are declared before the addon bridge can flush queued overrides.
  registerCoreShellSurfaces();
  runtime.resolveSurface = resolveSurface;
  runtime.renderSurface = renderSurface;
  runtime.isSwitchableView = isSwitchableView;
  runtime.switchableViewModes = switchableViewModes;
  runtime.viewSurfaceId = viewSurfaceId;
  runtime.actionSurfaceId = actionSurfaceId;
  runtime.resolveViewSurface = resolveViewSurface;
  runtime.resolveClientActionSurface = resolveClientActionSurface;
  runtime.isFallbackRequested = isFallbackRequested;
  runtime.buildFallbackUrl = buildFallbackUrl;
  runtime.handoffToFallback = handoffToFallback;
  runtime.fallbackNoticeHtml = fallbackNoticeHtml;
  runtime.ShellOutlet = ShellOutlet;
  runtime.installShellOutlets = installShellOutlets;
  runtime.NotificationCenter = NotificationCenter;
  runtime.extractSessionState = extractSessionState;
  void sdk;
})();
