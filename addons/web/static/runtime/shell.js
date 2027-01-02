import * as sdk from "../sdk/index.js";
import { Component } from "./component.js";
import { RuntimeRegistry } from "./registry.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Whitelist mirrored from /web/profile PROFILE_EDITABLE on the server. */
  const PROFILE_EDITABLE_FIELDS = new Set(
    ["name", "email", "phone", "lang", "tz", "function", "signature"]);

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
  const shellSurfaceRegistry = new RuntimeRegistry("shell_surface", "shell_surfaces");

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
    return { id: key, entry, sequence: shellSurfaceRegistry.sequenceOf(key) };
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
  /** Only same-origin relative paths and fragments may be rendered into a handoff link. */
  function safeHref(url) {
    if (typeof url !== "string" || !url.trim()) return null;
    const trimmed = url.trim();
    if (/^[a-z][a-z0-9+.-]*:/i.test(trimmed) || trimmed.startsWith("//")
      || trimmed.startsWith("\\")) return null;
    return trimmed;
  }
  function fallbackNoticeHtml(surface, reason, url) {
    const href = safeHref(url);
    return '<div class="o_shell_fallback" data-surface-fallback="' + escapeHtml(surface)
      + '" data-fallback-reason="' + escapeHtml(reason || "unimplemented-shell-surface")
      + '" role="status"><strong>Handing over to the jodoo core Web Client</strong>'
      + '<p>The shell does not implement "' + escapeHtml(surface) + '" yet.</p>'
      + (href ? '<a class="o_shell_fallback_link" href="' + escapeHtml(href)
        + '">Open in the core shell</a>' : "") + "</div>";
  }

  /** DOM built fallback notice; text and attributes are never parsed as markup. */
  function fallbackNoticeElement(surface, reason, url) {
    const href = safeHref(url);
    const notice = runtime.dom.create("div", {
      class: "o_shell_fallback",
      "data-surface-fallback": surface,
      "data-fallback-reason": reason || "unimplemented-shell-surface",
      role: "status"
    }, [
      runtime.dom.create("strong", { text: "Handing over to the jodoo core Web Client" }),
      runtime.dom.create("p",
        { text: 'The shell does not implement "' + String(surface == null ? "" : surface) + '" yet.' })
    ]);
    if (href) notice.appendChild(runtime.dom.create("a", {
      class: "o_shell_fallback_link", href: href, text: "Open in the core shell"
    }));
    return notice;
  }

  /**
   * Progressive shell outlet bound to a real DOM region. Native core surfaces
   * leave the existing DOM untouched; addon surfaces take over the region;
   * missing surfaces render a fallback notice with a manual handoff link.
   */
  class ShellOutlet extends Component {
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
        runtime.dom.replace(this.el, fallbackNoticeElement(surface,
          this.props.reason || "unimplemented-shell-surface",
          buildFallbackUrl({ surface: surface, reason: this.props.reason || "unimplemented-shell-surface" })));
        this.el.dataset.shellActive = "fallback";
        return this;
      }
      const rendered = renderSurface(surface, this.props.context);
      if (rendered === null || rendered === undefined) {
        this.el.dataset.shellActive = "native";
        return this;
      }
      if (typeof runtime.patchElement === "function") runtime.patchElement(this.el, String(rendered));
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
      const text = String(message);
      const kind = level || "info";
      // OWS NotificationPlugin de-duplicates identical consecutive messages.
      const last = this.items[this.items.length - 1];
      if (last && last.message === text && last.level === kind) {
        last.count = (last.count || 1) + 1;
        last.time = time;
        last.at = Date.now();
        return last;
      }
      const entry = {
        id: this.seq++,
        message: text,
        level: kind,
        time: time,
        at: Date.now(),
        count: 1,
        read: false
      };
      this.items.push(entry);
      if (this.items.length > this.limit) this.items.shift();
      return entry;
    }
    markAllAsRead() { for (const entry of this.items) entry.read = true; return this; }
    clearAll() { this.items = []; return this; }
  }

  /** JWC-SERVICE-003 DOM overlay rendering dialogs and the modal-open body class. */
  /** Resolves a dialog rootRef signal or function to a DOM mount target. */
  function resolveRootRef(ref) {
    let current = ref;
    for (let i = 0; i < 4 && current; i++) {
      if (typeof current === "function") {
        try { current = current(); } catch (e) { return null; }
        continue;
      }
      if (typeof current !== "object") return null;
      if (typeof current.appendChild === "function") return current;
      if (current.el) { current = current.el; continue; }
      if (typeof current.getValue === "function") {
        try { current = current.getValue(); } catch (e) { return null; }
        continue;
      }
      if (current.value) { current = current.value; continue; }
      return null;
    }
    return null;
  }

  class OverlayPlugin extends sdk.OverlayPlugin {
    constructor(env, config) {
      super(env, config);
      const cfg = config || {};
      this.document = cfg.document || null;
      this.root = cfg.root || (this.document && this.document.body) || null;
      this.bodyClass = "modal-open";
    }
    add(entry) {
      super.add(entry);
      if (this.document && this.document.body)
        this.document.body.classList.add(this.bodyClass);
      const target = resolveRootRef(entry && entry.rootRef)
        || resolveRootRef(entry && entry.options && entry.options.rootRef)
        || this.root;
      const html = entry && entry.instance && typeof entry.instance.html === "function"
        ? String(entry.instance.html()) : "";
      if (target && html) {
        const node = runtime.dom.create("div", { class: "modal o_dialog dialog-overlay" });
        runtime.patchElement(node, html);
        target.appendChild(node);
        entry.overlayNode = node;
      }
      return this;
    }
    remove(entry) {
      super.remove(entry);
      if (entry && entry.overlayNode && entry.overlayNode.parentNode)
        entry.overlayNode.parentNode.removeChild(entry.overlayNode);
      if (entry) entry.overlayNode = null;
      if (this.document && this.document.body && !this.entries.length)
        this.document.body.classList.remove(this.bodyClass);
      return this;
    }
  }
  runtime.OverlayPlugin = OverlayPlugin;
  runtime.resolveRootRef = resolveRootRef;

  /** About dialog renders release identity from the web.About QWeb template. */
  class AboutDialog {
    constructor(env, props) {
      this.env = env;
      this.props = props || {};
    }
    html() { return runtime.renderTemplate("web.About", this.props); }
  }
  runtime.AboutDialog = AboutDialog;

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
          if (patch) outlet.updateProps({
            context: Object.assign({}, outlet.props.context, patch)
          });
          outlet.render();
        }
      }
    };
  }

  /** Searchable command palette with no dynamic code evaluation (runtime DOM surface). */
  class CommandPalette {
    constructor(options) {
      const opts = options || {};
      this.commands = new Map();
      this.root = opts.root || null;
      this.queryText = "";
      this.activeIndex = 0;
      this.opened = false;
      this.onSelect = opts.onSelect || null;
    }

    register(command) {
      if (!command || typeof command.id !== "string" || !command.id
          || typeof command.title !== "string" || !command.title
          || typeof command.run !== "function")
        throw new Error("invalid command");
      this.commands.set(command.id, command);
      return this;
    }

    unregister(id) { return this.commands.delete(id); }

    query(text) {
      const terms = String(text || "").toLowerCase().trim().split(/\s+/).filter(Boolean);
      const scored = [];
      for (const cmd of this.commands.values()) {
        const hay = [cmd.title, cmd.category || "", (cmd.keywords || []).join(" ")]
          .join(" ").toLowerCase();
        let score = 0;
        let matched = true;
        for (const term of terms) {
          if (!hay.includes(term)) { matched = false; break; }
          score += cmd.title.toLowerCase().includes(term) ? 3 : 1;
        }
        if (matched) scored.push({ command: cmd, score: score });
      }
      scored.sort((a, b) => b.score - a.score
        || a.command.title.localeCompare(b.command.title));
      return scored.map((s) => s.command);
    }

    open() {
      this.opened = true;
      this.queryText = "";
      this.activeIndex = 0;
      this.render();
      return this;
    }

    close() {
      this.opened = false;
      if (this.root) this.root.hidden = true;
      return this;
    }

    toggle() { return this.opened ? this.close() : this.open(); }
    isOpen() { return this.opened; }

    search(text) {
      this.queryText = String(text || "");
      this.activeIndex = 0;
      this.render();
      return this.query(this.queryText);
    }

    move(delta) {
      const matches = this.query(this.queryText);
      if (!matches.length) return;
      this.activeIndex = (this.activeIndex + delta + matches.length) % matches.length;
      this.render();
    }

    execute(id) {
      const cmd = typeof id === "string"
        ? this.commands.get(id) : this.query(this.queryText)[this.activeIndex];
      if (!cmd) return false;
      this.close();
      cmd.run();
      if (this.onSelect) this.onSelect(cmd);
      return true;
    }

    render() {
      const root = this.root || (typeof document !== "undefined"
        ? document.getElementById("command-palette") : null);
      if (!root || !this.opened) return;
      this.root = root;
      const matches = this.query(this.queryText);
      let input = root.querySelector(".palette-input");
      let list = root.querySelector("#command-palette-list");
      if (!input || !list) {
        input = runtime.dom.create("input", {
          class: "palette-input", type: "search", role: "combobox",
          "aria-expanded": "true", "aria-controls": "command-palette-list",
          placeholder: "Search commands...", value: this.queryText
        });
        list = runtime.dom.create("div",
          { id: "command-palette-list", class: "palette-list", role: "listbox" });
        runtime.dom.replace(root, [runtime.dom.create("div",
          { class: "palette-dialog" }, [input, list])]);
      }
      if (input.value !== this.queryText) input.value = this.queryText;
      const options = matches.map((cmd, i) => runtime.dom.create("button", {
        type: "button", role: "option", "aria-selected": String(i === this.activeIndex),
        class: "palette-item" + (i === this.activeIndex ? " active" : ""),
        "data-command": cmd.id
      }, [
        runtime.dom.create("span", { text: cmd.title }),
        runtime.dom.create("small", { text: cmd.category || "" })
      ]));
      runtime.dom.replace(list, options.length ? options : [runtime.dom.create("div",
        { class: "empty-state", text: "No matching commands" })]);
      root.hidden = false;
      if (typeof input.focus === "function" && root.ownerDocument
          && root.ownerDocument.activeElement !== input) input.focus();
    }
  }

  /** Accessible side drawer for contextual details without losing shell state. */
  class Drawer {
    constructor(options) {
      const opts = options || {};
      this.root = opts.root || null;
      this.opened = false;
      this.restoreFocus = null;
    }

    open(title, content) {
      const root = this.root || (typeof document !== "undefined"
        ? document.getElementById("drawer") : null);
      if (!root) return this;
      this.root = root;
      this.restoreFocus = typeof document !== "undefined" ? document.activeElement : null;
      const header = runtime.dom.create("div", { class: "drawer-header" }, [
        runtime.dom.create("h3", { text: title }),
        runtime.dom.create("button", { type: "button", class: "drawer-close",
          "aria-label": "Close drawer", text: "\u00D7" })
      ]);
      runtime.dom.replace(root, [runtime.dom.create("div",
        { class: "drawer-panel", role: "document" },
        [header, runtime.dom.create("div", { class: "drawer-body" }, content)])]);
      root.hidden = false;
      this.opened = true;
      return this;
    }

    close() {
      this.opened = false;
      if (this.root) this.root.hidden = true;
      if (this.restoreFocus && typeof this.restoreFocus.focus === "function")
        this.restoreFocus.focus();
      return this;
    }

    isOpen() { return this.opened; }
  }

  /** Light/dark theme controller persisted in local storage without inline scripts. */
  class Theme {
    constructor(options) {
      const opts = options || {};
      this.storage = opts.storage !== undefined ? opts.storage
        : (typeof localStorage !== "undefined" ? localStorage : null);
      this.doc = opts.document !== undefined ? opts.document
        : (typeof document !== "undefined" ? document : null);
      this.stored = this.storage ? this.storage.getItem("jodoo_theme") : null;
      this.value = this.stored === "dark" ? "dark" : "light";
    }

    init() { return this.set(this.value); }
    current() { return this.value; }

    set(theme) {
      this.value = theme === "dark" ? "dark" : "light";
      if (this.storage) this.storage.setItem("jodoo_theme", this.value);
      if (this.doc && this.doc.documentElement)
        this.doc.documentElement.setAttribute("data-theme", this.value);
      return this.value;
    }

    toggle() { return this.set(this.value === "dark" ? "light" : "dark"); }
  }

  /** DOM-bound shell interactions owned by runtime; app.js only composes this object. */
  class ShellUi {
    constructor(config) {
      this.cfg = config || {};
      this.searchTimer = null;
      this.profileBuilder = null;
      this._bind();
    }

    get $() { return this.cfg.$; }
    get state() { return this.cfg.state; }
    get notifications() { return this.cfg.notifications; }
    get bus() { return this.cfg.bus; }

    notify(message, level) {
      const plugin = this.cfg.notification;
      if (plugin && typeof plugin.add === "function") {
        const types = { error: "danger", warn: "warning", ok: "success", info: "info" };
        const close = plugin.add(message,
          { type: types[level] || "info", level: level || "info" });
        const entry = Array.isArray(plugin.items)
          ? plugin.items.find((item) => item.close === close) : null;
        return entry && entry.legacy ? entry.legacy : entry;
      }
      const entry = this.notifications.push(message, level);
      this.bus.emit("notify", entry);
      return entry;
    }
    fail(e) {
      const dispatcher = this.cfg.errorDispatcher;
      if (dispatcher && typeof dispatcher.handle === "function"
          && dispatcher.handle(e, { notify: (descriptor) => this._notifyDescriptor(descriptor) }))
        return;
      return this.notify(e && e.message ? e.message : e, "error");
    }

    _notifyDescriptor(descriptor, error) {
      const d = descriptor && typeof descriptor === "object" ? descriptor : {};
      const text = d.message && d.title ? d.title + ": " + d.message
        : (d.message || d.title || (error && error.message) || String(descriptor));
      const level = d.type === "warning" ? "warn" : (d.type === "info" ? "info" : "error");
      return this.notify(text, level);
    }

    setAppDrawer(open) {
      const layout = this.cfg.document.querySelector(".o_web_client");
      if (layout) layout.classList.toggle("o_app_drawer_open", !!open);
      // Odoo's Home Menu replaces the app navbar; the systray stays visible.
      const body = this.cfg.document.body;
      if (body) body.classList.toggle("o_home_menu", !!open);
      const toggle = this.$("apps-toggle");
      if (toggle) toggle.setAttribute("aria-expanded", !!open ? "true" : "false");
    }

    setFormMode(mode) {
      if (this.cfg.controlPanel)
        this.cfg.controlPanel.update({ mode: mode === "edit" ? "edit" : "read" });
    }

    showApps() {
      const cfg = this.cfg;
      const leave = typeof cfg.confirmLeaveDirty === "function" ? cfg.confirmLeaveDirty() : true;
      if (leave && typeof leave.then === "function")
        return leave.then((allowed) => { if (allowed) this._showAppsNow(); return allowed; });
      if (leave === false) return false;
      return this._showAppsNow();
    }

    _showAppsNow() {
      const cfg = this.cfg;
      this.setFormMode("read");
      this.$("apps").hidden = false;
      this.setAppDrawer(true);
      if (cfg.state) {
        cfg.state.breadcrumbs = [];
        cfg.state.activeBreadcrumb = null;
      }
      cfg.actionContainer.setAction(null, "Home");
      cfg.chrome.refresh();
      cfg.history.replaceState(null, "", cfg.location.pathname + cfg.location.search);
    }

    closeApps() {
      const cfg = this.cfg;
      this.$("apps").hidden = true;
      this.setAppDrawer(false);
      const app = cfg.state.activeApp;
      cfg.actionContainer.setAction(cfg.state.action,
        cfg.state.actionName || (app && (app.shortDesc || app.name)) || "Home");
      cfg.chrome.refresh();
    }

    toggleApps() {
      const layout = this.cfg.document.querySelector(".o_web_client.o_app_drawer_open");
      if (layout) this.closeApps();
      else this.showApps();
    }

    selectApp(app, item) {
      const cfg = this.cfg;
      const proceed = () => {
        cfg.state.activeApp = app;
        const appId = app.menuId != null ? app.menuId : app.id;
        const tree = cfg.menuTree();
        const parsed = tree.apps.find((a) => String(a.id) === String(appId))
          || tree.apps.find((a) => a.name === app.name);
        const chosen = item || tree.firstActionableItem(parsed);
        cfg.state.activeMenuId = String((chosen && chosen.id) || appId || "");
        cfg.state.breadcrumbs = [];
        cfg.state.activeBreadcrumb = null;
        this.$("apps").hidden = true;
        this.setAppDrawer(false);
        cfg.actionContainer.setAction(null, app.shortDesc || app.name);
        cfg.chrome.refresh();
        if (chosen && chosen.action) this.openMenuAction(chosen.action, chosen.name);
      };
      const guard = typeof cfg.guardNavigation === "function"
        ? cfg.guardNavigation : cfg.confirmLeaveDirty;
      if (typeof guard === "function") {
        const allowed = guard();
        if (allowed && typeof allowed.then === "function") {
          allowed.then((ok) => { if (ok) proceed(); });
          return;
        }
        if (allowed === false) return;
      }
      proceed();
    }

    openMenuAction(action, label) {
      const cfg = this.cfg;
      if (!action || !action.action_model || !action.action_id) return;
      if (label) {
        cfg.state.actionName = label;
        cfg.actionContainer.setAction(null, label);
      }
      cfg.state.action = null;
      const params = {
        action_model: action.action_model, action_id: action.action_id, uid: cfg.session.uid
      };
      if (action.action_path) params.action_path = action.action_path;
      cfg.client.request("/web/action/load", params)
        .then((act) => cfg.actions.doAction(act)).catch((e) => {
          if (typeof cfg.clearWorkspaceOnError === "function") cfg.clearWorkspaceOnError();
          this.fail(e);
        });
    }

    openMenu(menu) {
      if (!menu) return;
      const action = runtime.MenuTree && typeof runtime.MenuTree.actionOf === "function"
        ? runtime.MenuTree.actionOf(menu)
        : (menu.action_model && menu.action_id
          ? { action_model: menu.action_model, action_id: menu.action_id } : null);
      if (!action) return;
      this.openMenuAction(action, menu.name);
    }

    openView(model, modes, domain, options) {
      this.setAppDrawer(false);
      this.$("apps").hidden = true;
      return this.cfg.actionContainer.openView(model, modes, domain, options);
    }

    renderActiveView(renderSearch) {
      return this.cfg.actionContainer.renderActiveView(renderSearch);
    }

    openForm(model, id) {
      if (this.cfg.actionContainer && typeof this.cfg.actionContainer.openForm === "function")
        return this.cfg.actionContainer.openForm(model, id);
      const modal = this.$("modal");
      modal.hidden = false;
      this.setFormMode("edit");
      const ctx = this.cfg.viewContext();
      ctx.model = model;
      ctx.resId = id;
      ctx.dialog = true;
      this.cfg.formBuilder.mount("form", ctx, modal);
    }

    openMyProfile() {
      const cfg = this.cfg;
      const menu = this.$("user-menu");
      if (menu) menu.removeAttribute("open");
      if (!this.profileBuilder) {
        // Profile edits whitelisted fields only; avoid res.users dataset onchange RPCs
        // that non-superusers cannot run under record-level ACLs.
        const profileEnv = {
          get: (name) => name === "onchange"
            ? { run: () => Promise.resolve(null) } : cfg.services.get(name),
          has: (name) => cfg.services.has(name),
          names: () => cfg.services.names()
        };
        this.profileBuilder = new runtime.ViewBuilder(profileEnv, cfg.gate);
      }
      return cfg.client.request("/web/profile", { uid: cfg.session.uid }).then((data) => {
        const ir = data.ir ? cfg.sdk.ArchCompiler.compile(null, data.ir)
          : cfg.sdk.ArchCompiler.compile(data.arch, null);
        if (!ir) throw new Error("My Profile form is unavailable");
        const modal = this.$("modal");
        modal.hidden = false;
        const ctx = cfg.viewContext();
        ctx.model = "res.users";
        ctx.resId = data.id || cfg.session.uid;
        ctx.dialog = true;
        ctx.inline = false;
        ctx.fields = data.fields || {};
        ctx.irByType = Object.assign({}, cfg.state.ir, { form: ir });
        ctx.dataset = Object.assign({}, cfg.dataset, {
          searchRead: () => Promise.resolve({ records: [data], total: 1 })
        });
        const profileFields = data.fields || {};
        const editableValues = (raw) => {
          const out = {};
          for (const [key, value] of Object.entries(raw || {})) {
            const meta = profileFields[key];
            if (PROFILE_EDITABLE_FIELDS.has(key) && !(meta && meta.readonly)) out[key] = value;
          }
          return out;
        };
        ctx.client = Object.assign({}, cfg.client, {
          callKw: (model, method, args, kwargs) => method === "write"
            ? cfg.client.request("/web/profile",
              { uid: cfg.session.uid, values: editableValues(args && args[1]) }, "POST")
              .then((res) => {
                const name = res && res.name;
                if (name) {
                  const label = this.$("user-name");
                  if (label) label.textContent = String(name);
                  const initial = this.$("user-avatar-initial");
                  if (initial) initial.textContent = String(name).trim().slice(0, 1).toUpperCase();
                }
                return res;
              })
              .catch((e) => { this.notify(e && e.message ? e.message : e, "error"); throw e; })
            : cfg.client.callKw(model, method, args, kwargs)
        });
        this.profileBuilder.mount("form", ctx, modal);
        return data;
      }).catch((e) => this.fail(e));
    }

    /** Shows the authoritative release identity from /web/webclient/version_info. */
    openAbout() {
      const cfg = this.cfg;
      const menu = this.$("user-menu");
      if (menu) menu.removeAttribute("open");
      return Promise.resolve(cfg.client.versionInfo ? cfg.client.versionInfo() : {}).then((info) => {
        const payload = info && typeof info === "object" ? info : {};
        const tuple = Array.isArray(payload.server_version_info) ? payload.server_version_info : [];
        const product = String(payload.product || "jodoo");
        const props = {
          product: product,
          version: String(payload.server_version || payload.version || ""),
          serie: String(payload.server_serie || ""),
          edition: String(payload.edition || "community"),
          codename: String(payload.codename || ""),
          versionInfoText: tuple.length ? tuple.map(String).join(".") : String(payload.server_version || ""),
          documentationUrl: cfg.sdk.versionInfo.documentationUrl("user", payload,
            cfg.session && cfg.session.user_context && cfg.session.user_context.lang)
        };
        return cfg.dialog.add(runtime.AboutDialog, props, { title: "About " + product });
      }).catch((e) => this.fail(e));
    }

    updateNotificationBadge() {
      const badge = this.$("notification-count");
      if (badge) badge.textContent = String(this.notifications.unreadCount);
    }

    showNotifications() {
      const entries = this.notifications.entries();
      const body = [];
      if (entries.length) {
        body.push(runtime.dom.create("div", { class: "o_notification_actions" }, [
          runtime.dom.create("button",
            { type: "button", "data-action": "mark-read", text: "Mark all as read" }),
          runtime.dom.create("button",
            { type: "button", "data-action": "clear-notifications", text: "Clear all" })
        ]));
        for (const n of entries.slice().reverse()) {
          const toast = runtime.dom.create("div",
            { class: "toast " + String(n.level == null ? "" : n.level),
              "data-notification-id": String(n.id) });
          if (!n.read) toast.appendChild(runtime.dom.create("span",
            { class: "unread-dot", "aria-label": "unread" }));
          toast.appendChild(runtime.dom.text(n.message));
          if (n.count > 1) toast.appendChild(runtime.dom.text(" \u00D7" + n.count));
          if (n.time) toast.appendChild(runtime.dom.create("time", { text: n.time }));
          body.push(toast);
        }
      } else {
        body.push(runtime.dom.create("div", { class: "empty-state", role: "status" }, [
          runtime.dom.create("strong", { text: "No notifications" }),
          runtime.dom.create("p", { text: "Recent messages appear here." })
        ]));
      }
      this.cfg.drawer.open("Notification center (" + this.notifications.unreadCount + " unread)",
        body);
    }

    registerShellCommands() {
      const cfg = this.cfg;
      cfg.palette.register({ id: "shell:apps", title: "Go to Home", category: "Shell",
        keywords: ["home", "apps"], run: () => this.showApps() });
      cfg.palette.register({ id: "shell:theme", title: "Toggle color theme", category: "Settings",
        keywords: ["dark", "light"], run: () => cfg.theme.toggle() });
      cfg.palette.register({ id: "shell:notifications", title: "Notification center", category: "Shell",
        keywords: ["messages", "history"], run: () => this.showNotifications() });
      cfg.palette.register({ id: "user:profile", title: "My Profile", category: "Settings",
        keywords: ["account", "user", "preferences"], run: () => this.openMyProfile() });
      for (const app of cfg.state.apps)
        cfg.palette.register({ id: "app:" + app.name, title: app.name, category: "Applications",
          keywords: [app.summary || "", app.category || ""], run: () => this.selectApp(app) });
      const ids = (cfg.state.menus.root && cfg.state.menus.root.children) || [];
      for (const id of ids) {
        const menu = cfg.state.menus[id];
        if (!menu) continue;
        const action = runtime.MenuTree && typeof runtime.MenuTree.actionOf === "function"
          ? runtime.MenuTree.actionOf(menu)
          : (menu.action_model && menu.action_id
            ? { action_model: menu.action_model, action_id: menu.action_id } : null);
        if (!action) continue;
        cfg.palette.register({ id: "menu:" + id, title: menu.name, category: "Menus",
          keywords: [menu.name], run: () => this.openMenu(menu) });
      }
    }

    bindHydratedDom() {
      const cfg = this.cfg;
      const root = this.$("content");
      if (!root || root.dataset.ssr !== "1") return;
      root.querySelectorAll("button[data-detail]").forEach((el) => {
        el.addEventListener("click", () => {
          const records = cfg.viewStore.get("records");
          const rec = records.find((r) => String(r.id) === el.dataset.detail);
          if (!rec) return;
          const cols = Object.keys(cfg.state.fields).filter((k) => k !== "id"
            && records.some((r) => r[k] !== undefined));
          const rows = cols.map((k) => runtime.dom.create("p", {}, [
            runtime.dom.create("strong", { text: (cfg.state.fields[k].string || k) + ":" }),
            runtime.dom.text(" " + (rec[k] == null ? "" : String(rec[k])))
          ]));
          cfg.drawer.open(rec.name || "#" + rec.id, rows);
        });
      });
      root.querySelectorAll("button[data-edit]").forEach((el) =>
        el.addEventListener("click", () => this.openForm(cfg.state.model, Number(el.dataset.edit))));
      const newBtn = root.querySelector("#new-record");
      if (newBtn) newBtn.addEventListener("click", () => this.openForm(cfg.state.model, null));
      root.querySelectorAll("th[data-sort]").forEach((el) =>
        el.addEventListener("click", () => {
          const col = el.dataset.sort;
          cfg.state.order = cfg.state.order === col ? col + " desc" : col;
          this.renderActiveView();
        }));
      this.bindHydratedObjectButtons(root);
    }

    bindHydratedObjectButtons(root) {
      const cfg = this.cfg;
      root.querySelectorAll("button[data-object-button]").forEach((el) => {
        el.addEventListener("click", (e) => {
          e.stopPropagation();
          const ids = el.hasAttribute("data-ids") ? JSON.parse(el.dataset.ids || "[]") : [];
          const call = typeof cfg.dataset.callButton === "function"
            ? cfg.dataset.callButton(cfg.state.model, el.dataset.objectButton, [ids],
              { context: cfg.search.context })
            : cfg.dataset.callKw(cfg.state.model, el.dataset.objectButton, [ids],
              { context: cfg.search.context });
          call.then((result) => {
            if (result && typeof result === "object" && typeof result.type === "string"
                && cfg.actions && typeof cfg.actions.doAction === "function") {
              return cfg.actions.doAction(result);
            }
            this.notify(el.dataset.objectButton + " executed", "ok");
            this.renderActiveView();
            return result;
          }).catch((err) => this.fail(err));
        });
      });
    }

    _bind() {
      const cfg = this.cfg;
      const $ = cfg.$;
      cfg.bus.on("notify", (entry) => {
        const box = $("notifications");
        if (!box) return;
        const item = cfg.document.createElement("div");
        item.className = "toast " + entry.level;
        item.textContent = entry.message;
        box.appendChild(item);
        cfg.setTimeout(() => item.remove(), 4000);
        this.updateNotificationBadge();
      });
      cfg.bus.on("onchange:warning", (w) => {
        this.notify(w && (w.message || w.title) ? (w.message || w.title) : "Warning", "warn");
      });
      cfg.bus.on("download", (file) => {
        if (typeof Blob === "function" && typeof URL !== "undefined" && URL.createObjectURL) {
          const url = URL.createObjectURL(new Blob([file.content], { type: file.mime }));
          const link = cfg.document.createElement("a");
          link.href = url;
          link.download = file.filename;
          cfg.document.body.appendChild(link);
          link.click();
          link.remove();
          cfg.setTimeout(() => URL.revokeObjectURL(url), 1000);
        }
        this.notify("Exported " + file.filename, "ok");
      });
      $("drawer").addEventListener("click", (e) => {
        const target = e.target && e.target.closest ? e.target.closest("[data-action]") : null;
        if (!target) return;
        if (target.dataset.action === "mark-read") {
          this.notifications.markAllAsRead();
          this.updateNotificationBadge();
          this.showNotifications();
        } else if (target.dataset.action === "clear-notifications") {
          this.notifications.clearAll();
          this.updateNotificationBadge();
          this.showNotifications();
        }
      });
      const bind = (id, type, handler) => {
        const el = $(id);
        if (el) el.addEventListener(type, handler);
      };
      bind("apps-toggle", "click", () => this.toggleApps());
      if (cfg.document && cfg.document.body)
        cfg.document.body.addEventListener("click", (e) => {
          const close = e.target && e.target.closest && e.target.closest('[data-action="close-dialog"], .dialog-overlay');
          if (close && (close.dataset.action === "close-dialog" || close === e.target))
            cfg.dialog.closeTop("close");
        });
      bind("command-open", "click", () => cfg.palette.open());
      bind("theme-toggle", "click", () => cfg.theme.toggle());
      bind("notification-open", "click", () => this.showNotifications());
      bind("user-menu", "click", (e) => {
        const item = e.target.closest && e.target.closest('[data-action="my-profile"]');
        if (item) return this.openMyProfile();
        const about = e.target.closest && e.target.closest('[data-action="about"]');
        if (about) this.openAbout();
      });
      bind("command-palette", "click", (e) => {
        if (e.target === $("command-palette")) return cfg.palette.close();
        const item = e.target.closest("[data-command]");
        if (item) cfg.palette.execute(item.dataset.command);
      });
      bind("command-palette", "input", (e) => {
        if (e.target.classList.contains("palette-input")) cfg.palette.search(e.target.value);
      });
      bind("drawer", "click", (e) => {
        if (e.target === $("drawer") || e.target.classList.contains("drawer-close"))
          cfg.drawer.close();
      });
      cfg.document.addEventListener("input", (e) => {
        if (!e.target || e.target.id !== "search-input") return;
        if (this.searchTimer) cfg.clearTimeout(this.searchTimer);
        const text = e.target.value;
        this.searchTimer = cfg.setTimeout(() => {
          cfg.search.setText(text);
          this.renderActiveView(false);
        }, 300);
      });
      cfg.window.addEventListener("hashchange", () => cfg.onHashChange());
      cfg.document.addEventListener("keydown", (e) => {
        if ((e.ctrlKey || e.metaKey) && e.key === "k") {
          e.preventDefault();
          cfg.palette.toggle();
        } else if (e.key === "Escape") {
          cfg.palette.close();
          cfg.drawer.close();
          if (cfg.document.querySelector(".o_web_client.o_app_drawer_open")) this.closeApps();
        } else if (e.altKey && !e.ctrlKey && !e.metaKey) {
          const key = String(e.key || "").toLowerCase();
          if (key === "alt") {
            if (cfg.document.body) cfg.document.body.classList.add("o_alt_hotkeys");
          } else if (key === "h" || /^[1-9]$/.test(key)) {
            const el = cfg.document.querySelector('[data-hotkey="' + key + '"]');
            if (el) {
              e.preventDefault();
              el.click();
            }
          }
        } else if (cfg.palette.isOpen() && (e.key === "ArrowDown" || e.key === "ArrowUp")) {
          e.preventDefault();
          cfg.palette.move(e.key === "ArrowDown" ? 1 : -1);
        } else if (cfg.palette.isOpen() && e.key === "Enter") {
          e.preventDefault();
          cfg.palette.execute();
        }
      });
      const clearHotkeys = () => {
        if (cfg.document.body) cfg.document.body.classList.remove("o_alt_hotkeys");
      };
      cfg.document.addEventListener("keyup", (e) => {
        if (e.key === "Alt") clearHotkeys();
      });
      cfg.window.addEventListener("blur", clearHotkeys);
    }
  }

  /** Odoo-style fallback filters and group-bys derived from field metadata. */
  function enrichSearchSpec(search, fields) {
    const meta = fields || {};
    if (typeof search.setFieldMeta === "function") search.setFieldMeta(meta);
    if (!search.spec.filters.length) {
      for (const [name, field] of Object.entries(meta)) {
        if (!field || field.type !== "selection" || !Array.isArray(field.selection)) continue;
        const options = field.selection.map((s) => Array.isArray(s) ? [s[0], s[1] || s[0]] : [s, s]);
        const label = field.string || name;
        for (const [code, text] of options) {
          if (!/^[a-zA-Z0-9_]+$/.test(String(code))) continue;
          search.spec.filters.push({
            name: "filter_" + name + "_" + code,
            string: label + ": " + text,
            domain: "[('" + name + "','=','" + code + "')]",
            context: "", separator: "/", defaultFilter: false
          });
        }
      }
    }
    if (!search.spec.filters.some((f) => f.name === "archived") && meta.active) {
      search.spec.filters.push({
        name: "archived", string: "Archived",
        domain: "[('active','=',False)]", context: "{'active_test': False}",
        separator: "/", defaultFilter: false
      });
    }
    if (!search.spec.groupbys.length) {
      for (const [name, field] of Object.entries(meta)) {
        if (!field || (field.type !== "selection" && field.type !== "many2one")) continue;
        search.spec.groupbys.push({ name: name, string: field.string || name,
          domain: "", context: "" });
      }
    }
    return search;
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
  runtime.fallbackNoticeElement = fallbackNoticeElement;
  runtime.ShellOutlet = ShellOutlet;
  runtime.installShellOutlets = installShellOutlets;
  runtime.NotificationCenter = NotificationCenter;
  runtime.extractSessionState = extractSessionState;
  runtime.CommandPalette = CommandPalette;
  runtime.Drawer = Drawer;
  runtime.Theme = Theme;
  runtime.ShellUi = ShellUi;
  runtime.enrichSearchSpec = enrichSearchSpec;
export { OverlayPlugin, resolveRootRef, AboutDialog, SHELL_SURFACES, CORE_SHELL_SURFACES, FALLBACK_QUERY_PARAM, FALLBACK_QUERY_VALUE, FALLBACK_HEADER, HANDOFF_GUARD_PREFIX, HANDOFF_GUARD_WINDOW_MS, shellSurfaceRegistry, registerShellSurface, removeShellSurface, isShellSurfaceImplemented, missingCoreShellSurfaces, registerCoreShellSurfaces, resolveSurface, renderSurface, isSwitchableView, switchableViewModes, viewSurfaceId, actionSurfaceId, resolveViewSurface, resolveClientActionSurface, isFallbackRequested, buildFallbackUrl, handoffToFallback, fallbackNoticeHtml, fallbackNoticeElement, ShellOutlet, installShellOutlets, NotificationCenter, extractSessionState, CommandPalette, Drawer, Theme, ShellUi, enrichSearchSpec };
