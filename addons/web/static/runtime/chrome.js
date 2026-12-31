import { Component } from "./component.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  const DEFAULT_APP_ICON = "/web/static/img/default_icon_app.png";
  const SAFE_ICON_DATA = /^data:image\/(?:png|jpeg|webp);base64,[A-Za-z0-9+/=]+$/;
  const SAFE_ICON_PATH = /^\/web\/(?:static\/img|content|image)\/[A-Za-z0-9._\/-]+$/;

  /** Resolves the built-in default icon unless the app provides a safe image. */
  function safeAppIconSrc(app) {
    const raw = app && app.webIconData != null ? String(app.webIconData).trim() : "";
    if (!raw) return DEFAULT_APP_ICON;
    if (SAFE_ICON_DATA.test(raw) && raw.length <= 200000) return raw;
    if ((raw === DEFAULT_APP_ICON || SAFE_ICON_PATH.test(raw)) && !raw.includes("..")) return raw;
    return null;
  }

  /** Applications grid: Odoo-style app drawer with search filtering and selection. */
  class AppsGrid extends Component {
    static get template() { return "web.AppsGrid"; }
    static get viewType() { return "chrome-apps"; }

    constructor(props, env) {
      super(props, env);
      this._appsState = this.useState({ query: "" });
      this._queryKey = this.useComputed(() =>
        String(this._appsState.query || "").trim().toLowerCase());
      this.delegate("input", 'input[data-action="app-search"]', (event, input) => {
        this._appsState.query = String(input.value || "");
      });
    }

    get query() { return this._appsState.query; }

    filteredApps() {
      const apps = (this.props.store && this.props.store.get("apps")) || [];
      const indexed = apps.map((app, i) => ({ app: app, i: i }));
      const q = this._queryKey ? this._queryKey.value : String(this.query || "").trim().toLowerCase();
      if (!q) return indexed;
      return indexed.filter(({ app }) => [app.name, app.shortDesc, app.summary, app.category]
        .some((v) => String(v || "").toLowerCase().includes(q)));
    }

    menuRoot(app) {
      const menus = (this.props.store && this.props.store.get("menus")) || {};
      return menus[String(app.menuId != null ? app.menuId : app.id)] || null;
    }

    isCurrentApp(app) {
      const active = this.props.store && this.props.store.get("activeApp");
      const activeId = active && (active.menuId != null ? active.menuId : active.id);
      return activeId != null
        && String(app.menuId != null ? app.menuId : app.id) === String(activeId);
    }

    appLabel(app) {
      return String(app.shortDesc || app.name || "");
    }

    appSummary(app) {
      return String(app.summary || app.category || "");
    }

    appIconMarkup(app) {
      const fa = runtime.iconHtml(app.webIcon, null);
      if (fa) return runtime.markSafe ? runtime.markSafe(fa) : fa;
      const src = safeAppIconSrc(app);
      if (src) {
        const img = '<img class="o_app_icon_img" src="' + runtime.escapeHtml(src) + '" alt="">';
        return runtime.markSafe ? runtime.markSafe(img) : img;
      }
      const fallback = runtime.escapeHtml(
        String(app.shortDesc || app.name || "?").slice(0, 1).toUpperCase());
      return runtime.markSafe ? runtime.markSafe(fallback) : fallback;
    }

    onAction(action, event, target) {
      if (action !== "select-app") return;
      const apps = this.props.store.get("apps") || [];
      const app = apps[Number(target.dataset.app)];
      if (app && this.props.onSelectApp) this.props.onSelectApp(app);
    }
  }

  /** Hierarchical menu navigation rendered from the shell store with Odoo active state. */
  class MenuNav extends Component {
    static get template() { return "web.MenuNav"; }
    static get viewType() { return "chrome-nav"; }
    static get MAX_TOP_SECTIONS() { return 7; }
    static get MAX_MENU_INDENT() { return 8; }
    static get CLOSE_DELAY() { return 250; }

    constructor(props, env) {
      super(props, env);
      this.openMenuId = null;
      this.moreOpen = false;
      this._closeTimer = null;
      this._pointerInside = false;
      this._onResize = () => { if (this.mounted) this.render(); };
      if (typeof window !== "undefined" && window.addEventListener)
        window.addEventListener("resize", this._onResize);
    }

    onWillUnmount() {
      if (this._closeTimer !== null) clearTimeout(this._closeTimer);
      if (typeof window !== "undefined" && window.removeEventListener)
        window.removeEventListener("resize", this._onResize);
    }

    /** Odoo NavBar fits top sections before systray and moves the rest into More. */
    maxTopSections() {
      const width = (typeof window !== "undefined" && window.innerWidth)
        || (this.el && this.el.clientWidth) || 1500;
      return Math.max(2, Math.min(MenuNav.MAX_TOP_SECTIONS, Math.floor((width - 380) / 130)));
    }

    navState() {
      const store = this.props.store;
      const menus = (store && store.get("menus")) || {};
      const activeApp = store ? store.get("activeApp") : null;
      const ids = (menus.root && menus.root.children) || [];
      const roots = ids.map((id) => menus[id]).filter(Boolean);
      const appId = activeApp && (activeApp.menuId != null ? activeApp.menuId : activeApp.id);
      const chosen = activeApp
        ? roots.find((m) => String(m.id) === String(appId)) : null;
      const chosenKids = chosen
        ? (chosen.children || []).map((cid) => menus[cid]).filter(Boolean) : [];
      // Odoo CE shows empty navbar sections on home and only the current app's
      // children as sections once an application is selected. Flat menu trees
      // without child sections keep the app root itself visible.
      const list = chosen ? (chosenKids.length ? chosenKids : [chosen]) : [];
      const activeId = store && store.get("activeMenuId")
        ? store.get("activeMenuId") : (chosenKids.length ? null : appId);
      return { menus: menus, list: list, activeId: activeId,
        section: chosen ? chosen.id : null };
    }

    /** Ancestor ids of the expanded menu so nested flyouts keep parent dropdowns visible. */
    openPath() {
      const menus = (this.props.store && this.props.store.get("menus")) || {};
      const open = new Set();
      let cur = this.openMenuId == null ? null : String(this.openMenuId);
      const seen = new Set();
      while (cur != null && !seen.has(cur)) {
        seen.add(cur);
        open.add(cur);
        const node = menus[cur];
        if (!node) break;
        let parent = node.parent_id != null ? node.parent_id
          : (node.parentId !== undefined && node.parentId !== false ? node.parentId : null);
        if (parent == null || parent === 0 || parent === "0" || parent === "root"
            || parent === false) {
          for (const candidate of Object.values(menus)) {
            if (candidate && Array.isArray(candidate.children)
                && candidate.children.some((cid) => String(cid) === cur)) {
              parent = candidate.id;
              break;
            }
          }
        }
        if (parent == null || parent === 0 || parent === "0" || parent === "root"
            || parent === false) break;
        cur = String(parent);
      }
      return open;
    }

    menuEntry(m, state, depth, position, section) {
      const menus = state.menus;
      const activeId = state.activeId;
      const subs = (m.children || []).filter((cid) => menus[cid]);
      const active = activeId != null && String(activeId) === String(m.id);
      const openIds = state.openIds || this.openPath();
      const open = openIds.has(String(m.id));
      const hotkey = depth === 0 && position < MenuNav.MAX_TOP_SECTIONS
        ? String((position + 1) % 10) : "";
      const action = runtime.MenuTree && typeof runtime.MenuTree.actionOf === "function"
        ? runtime.MenuTree.actionOf(m) : null;
      const cls = "o_menu_section_link" + (subs.length ? " has-dropdown" : "")
        + (depth === 0 ? " o_nav_entry" : " sub dropdown-item")
        + (depth > 1 ? " o_dropdown_menu_group_entry" : "")
        + (active ? " active" : "");
      return {
        menu: m, name: m.name, menuId: String(m.id),
        tag: depth === 0 || subs.length ? "button" : "a",
        cls: cls, active: active, open: open, hasChildren: subs.length > 0,
        action: subs.length ? "toggle-menu" : "open-menu",
        xmlid: m.xmlid ? String(m.xmlid) : null,
        section: section != null ? String(section) : null,
        hotkey: hotkey || null,
        href: action ? "#menu_id=" + m.id : null,
        haspopup: subs.length ? "true" : null,
        expanded: subs.length ? (open ? "true" : "false") : null,
        depthAttr: depth > 0 ? String(Math.min(depth, MenuNav.MAX_MENU_INDENT)) : null,
        current: active ? "page" : null,
        depth: depth, activeId: activeId, sectionValue: section,
        openIds: openIds
      };
    }

    topEntries() {
      const state = this.navState();
      state.openIds = this.openPath();
      const visible = state.list;
      const limit = this.maxTopSections();
      const more = visible.length > limit;
      const shown = more ? visible.slice(0, limit - 1) : visible;
      return {
        shown: shown.map((m, i) => this.menuEntry(m, state, 0, i, state.section)),
        more: more,
        extra: more
          ? visible.slice(shown.length).map((m) => this.menuEntry(m, state, 1, 0, state.section))
          : []
      };
    }

    childNodes(entry) {
      const menus = this.navState().menus;
      const state = { menus: menus, activeId: entry.activeId,
        section: entry.sectionValue, openIds: entry.openIds };
      const m = entry.menu;
      const subs = (m.children || []).filter((cid) => menus[cid]);
      const nodes = [];
      for (const cid of subs) {
        const child = menus[cid];
        if (!child) continue;
        const childSubs = (child.children || []).filter((gid) => menus[gid]);
        if (childSubs.length && entry.depth > 0) {
          nodes.push({ group: true, label: child.name,
            depth: String(Math.min(entry.depth + 1, MenuNav.MAX_MENU_INDENT)),
            xmlid: child.xmlid ? String(child.xmlid) : null });
        }
        const childSection = entry.sectionValue != null ? entry.sectionValue
          : (m.app_id || (m.appID !== undefined && m.appID !== false ? m.appID : m.id));
        nodes.push({ entry: this.menuEntry(child, state, entry.depth + 1, 0, childSection) });
      }
      return nodes;
    }

    cancelClose() {
      if (this._closeTimer !== null) {
        clearTimeout(this._closeTimer);
        this._closeTimer = null;
      }
    }

    scheduleClose() {
      if (this.openMenuId === null && !this.moreOpen) return;
      this.cancelClose();
      const nav = this;
      this._closeTimer = setTimeout(function () {
        nav._closeTimer = null;
        nav.closeDropdowns();
      }, MenuNav.CLOSE_DELAY);
    }

    closeDropdowns() {
      this.cancelClose();
      this.openMenuId = null;
      this.moreOpen = false;
      if (this.el) this.render();
    }

    onMounted() {
      this._outside = (event) => {
        if (!this.el || !event.target) return;
        // A delegated toggle may re-render before this click reaches document,
        // detaching event.target from this.el; composedPath still records the origin.
        const path = typeof event.composedPath === "function" ? event.composedPath() : null;
        if (path ? path.includes(this.el) : this.el.contains(event.target)) return;
        this.closeDropdowns();
      };
      this._escape = (event) => {
        if (event.key === "Escape") this.closeDropdowns();
      };
      // Odoo CE Dropdown: hovering another entry switches only while a dropdown
      // in the same navbar group is already open.
      this._hover = (event) => {
        if (this.openMenuId === null || !event.target || !event.target.closest) return;
        const item = event.target.closest(".o_menu_section_item");
        if (!item || !this.el.contains(item)) return;
        const link = item.querySelector(".o_menu_section_link");
        const id = link && link.dataset.menu;
        if (id && id !== String(this.openMenuId)) {
          this.cancelClose();
          this.openMenuId = id;
          this.render();
        }
      };
      // Moving focus or the pointer away from the navbar closes open dropdowns
      // after a short grace period so focus can travel between entries.
      this._leave = () => {
        this._pointerInside = false;
        this.scheduleClose();
      };
      this._enter = () => {
        this._pointerInside = true;
        this.cancelClose();
      };
      this._focusOut = (event) => {
        const next = event.relatedTarget;
        if (next && typeof next.nodeType === "number" && this.el.contains(next)) {
          this.cancelClose();
          return;
        }
        // A click-triggered render detaches the focused button and emits
        // focusout with no relatedTarget while the pointer stays in the navbar.
        if (!next && this._pointerInside) return;
        this.scheduleClose();
      };
      this._focusIn = () => this.cancelClose();
      document.addEventListener("click", this._outside);
      document.addEventListener("keydown", this._escape);
      this.el.addEventListener("mouseover", this._hover);
      this.el.addEventListener("mouseleave", this._leave);
      this.el.addEventListener("mouseenter", this._enter);
      this.el.addEventListener("focusout", this._focusOut);
      this.el.addEventListener("focusin", this._focusIn);
    }

    onWillUnmount() {
      this.cancelClose();
      if (this._outside) document.removeEventListener("click", this._outside);
      if (this._escape) document.removeEventListener("keydown", this._escape);
      if (this._hover && this.el) this.el.removeEventListener("mouseover", this._hover);
      if (this._leave && this.el) this.el.removeEventListener("mouseleave", this._leave);
      if (this._enter && this.el) this.el.removeEventListener("mouseenter", this._enter);
      if (this._focusOut && this.el) this.el.removeEventListener("focusout", this._focusOut);
      if (this._focusIn && this.el) this.el.removeEventListener("focusin", this._focusIn);
      this._outside = null;
      this._escape = null;
      this._hover = null;
      this._leave = null;
      this._enter = null;
      this._focusOut = null;
      this._focusIn = null;
    }

    onAction(action, event, target) {
      if (event && typeof event.preventDefault === "function" && target.tagName === "A")
        event.preventDefault();
      if (action === "toggle-menu") {
        this.cancelClose();
        const id = String(target.dataset.menu);
        if (this.openMenuId === id) this.closeDropdowns();
        else {
          this.moreOpen = false;
          this.openMenuId = id;
          this.render();
        }
        return;
      }
      if (action === "toggle-more") {
        this.cancelClose();
        this.moreOpen = !this.moreOpen;
        this.render();
        return;
      }
      if (action !== "open-menu") return;
      const menu = (this.props.store.get("menus") || {})[target.dataset.menu];
      this.closeDropdowns();
      if (menu && this.props.onOpenMenu) this.props.onOpenMenu(menu);
    }
  }

  /** Tab strip using declarative event delegation instead of per-render listeners. */
  class TabBar extends Component {
    static get template() { return "web.TabBar"; }
    static get viewType() { return "chrome-tabs"; }

    constructor(props, env) {
      super(props, env);
      this.delegate("click", "button[data-tab]", (event, button) => {
        if (!this.props.onActivateTab) return;
        if (event.target && event.target.dataset && event.target.dataset.close !== undefined)
          this.props.onActivateTab("close", Number(event.target.dataset.close));
        else this.props.onActivateTab("activate", Number(button.dataset.tab));
      });
    }

    tabs() {
      const store = this.props.store;
      const tabs = (store && store.get("tabs")) || [];
      const active = store && store.get("activeTab");
      return tabs.map((tab, index) => ({
        index: index, title: tab.title, icon: tab.icon, active: active === index
      }));
    }

    tabIconMarkup(icon) {
      const markup = runtime.iconHtml(icon, "");
      return runtime.markSafe ? runtime.markSafe(markup) : markup;
    }
  }

  /** Icon view switcher matching Odoo's control-panel view buttons. */
  const VIEW_ICONS = {
    list: "\u2630", form: "\u25A4", kanban: "\u25A6", graph: "\u25B7",
    pivot: "\u25A9", calendar: "\u25A3", dashboard: "\u25A0"
  };
  const VIEW_FA_ICONS = {
    list: "fa fa-list", form: "fa fa-file", kanban: "fa fa-th-large",
    graph: "fa fa-bar-chart", pivot: "fa fa-table", calendar: "fa fa-calendar",
    dashboard: "fa fa-home"
  };
  class ViewSwitcher extends Component {
    static get template() { return "web.ViewSwitcher"; }
    static get viewType() { return "chrome-view-switcher"; }

    constructor(props, env) {
      super(props, env);
      this._switcherState = this.useState({ version: 0 });
      // JWC-SURF-003: react to action container and search state updates.
      this.on("ACTION_MANAGER:UPDATE", () => { this._switcherState.version += 1; });
      this.on("search:changed", () => { this._switcherState.version += 1; });
    }

    viewModes() {
      void this._switcherState.version;
      const store = this.props.store;
      return runtime.switchableViewModes(store && store.get("views"));
    }

    isActiveView(mode) {
      return this.props.store && this.props.store.get("viewType") === mode;
    }

    viewTitle(mode) {
      const text = String(mode);
      return text[0].toUpperCase() + text.slice(1);
    }

    viewIconMarkup(mode) {
      const fallback = runtime.escapeHtml(VIEW_ICONS[mode] || "\u25A1");
      const markup = runtime.iconHtml(VIEW_FA_ICONS[mode], fallback);
      return runtime.markSafe ? runtime.markSafe(markup) : markup;
    }

    onAction(action, event, target) {
      if (action === "switch-view" && this.props.onSwitchView)
        this.props.onSwitchView(target.dataset.view);
    }

    /** JWC-SURF-003 hotkey switching: Alt+1..Alt+9 selects the corresponding view mode. */
    onKeydown(event) {
      if (!event || !event.altKey || event.ctrlKey || event.metaKey) return false;
      const n = Number(event.key);
      if (!Number.isInteger(n) || n < 1 || n > 9) return false;
      const mode = this.viewModes()[n - 1];
      if (!mode || typeof this.props.onSwitchView !== "function") return false;
      this.props.onSwitchView(mode);
      if (event.preventDefault) event.preventDefault();
      return true;
    }

    onMounted() {
      const doc = (this.env && this.env.document)
        || (typeof document !== "undefined" ? document : null);
      if (doc && typeof doc.addEventListener === "function") {
        this._keydown = (event) => this.onKeydown(event);
        doc.addEventListener("keydown", this._keydown);
      }
    }

    onWillUnmount() {
      const doc = (this.env && this.env.document)
        || (typeof document !== "undefined" ? document : null);
      if (doc && this._keydown && typeof doc.removeEventListener === "function")
        doc.removeEventListener("keydown", this._keydown);
    }
  }

  /**
   * Composition root for core shell chrome. Each region is a child component
   * mounted into the real DOM node; app.js only wires callbacks and calls refresh().
   */
  class ShellChrome extends Component {
    constructor(props, env) {
      super(props, env);
      this.regions = Object.create(null);
      this.add(this.regions.apps = new AppsGrid(props, env));
      this.add(this.regions.nav = new MenuNav(props, env));
      this.add(this.regions.tabs = new TabBar(props, env));
      this.add(this.regions.viewSwitcher = new ViewSwitcher(props, env));
    }

    mount(hosts) {
      if (this.mounted) return this;
      this.mounted = true;
      if (hosts.apps) this.regions.apps.mountInto(hosts.apps);
      if (hosts.nav) this.regions.nav.mountInto(hosts.nav);
      if (hosts.tabs) this.regions.tabs.mountInto(hosts.tabs);
      if (hosts.viewSwitcher) this.regions.viewSwitcher.mountInto(hosts.viewSwitcher);
      this.onMounted();
      return this;
    }

    refresh() {
      for (const region of Object.values(this.regions)) region.render();
      return this;
    }

    updateProps(nextProps) {
      super.updateProps(nextProps);
      const next = this.props;
      for (const region of Object.values(this.regions)) region.updateProps(next);
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      for (const region of Object.values(this.regions)) region.unmount();
      this.mounted = false;
      return this;
    }
  }

  runtime.AppsGrid = AppsGrid;
  runtime.MenuNav = MenuNav;
  runtime.TabBar = TabBar;
  runtime.ViewSwitcher = ViewSwitcher;
  runtime.ShellChrome = ShellChrome;
export { AppsGrid, MenuNav, TabBar, ViewSwitcher, ShellChrome };
