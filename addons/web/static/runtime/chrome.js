(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Applications grid: Odoo-style app drawer with search filtering and selection. */
  class AppsGrid extends runtime.Component {
    static get viewType() { return "chrome-apps"; }

    constructor(props, env) {
      super(props, env);
      this.query = "";
      this.delegate("input", 'input[data-action="app-search"]', (event, input) => {
        this.query = String(input.value || "");
        this.render();
      });
    }

    filteredApps() {
      const apps = (this.props.store && this.props.store.get("apps")) || [];
      const indexed = apps.map((app, i) => ({ app: app, i: i }));
      const q = this.query.trim().toLowerCase();
      if (!q) return indexed;
      return indexed.filter(({ app }) => [app.name, app.summary, app.category]
        .some((v) => String(v || "").toLowerCase().includes(q)));
    }

    html() {
      return '<div data-region="apps-search" class="o_app_drawer_search_container">'
        + '<input type="search" class="o_app_drawer_search" data-action="app-search"'
        + ' placeholder="Search apps..." aria-label="Search applications" value="'
        + escapeHtml(this.query) + '"></div>'
        + '<div data-region="apps" class="o_app_drawer_list">'
        + this.filteredApps().map(({ app, i }) =>
          '<div class="card o_app_card" data-action="select-app" data-app="' + i + '">'
          + '<div class="o_app_icon" aria-hidden="true">'
          + escapeHtml(String(app.name || "?").slice(0, 1).toUpperCase()) + "</div>"
          + '<div class="o_app_meta"><h3 class="o_app_name">' + escapeHtml(app.name)
          + '</h3><p class="o_app_summary">' + escapeHtml(app.summary || app.category || "")
          + "</p></div></div>").join("") + "</div>";
    }

    onAction(action, event, target) {
      if (action !== "select-app") return;
      const apps = this.props.store.get("apps") || [];
      const app = apps[Number(target.dataset.app)];
      if (app && this.props.onSelectApp) this.props.onSelectApp(app);
    }
  }

  /** Hierarchical menu navigation rendered from the shell store with Odoo active state. */
  class MenuNav extends runtime.Component {
    static get viewType() { return "chrome-nav"; }

    constructor(props, env) {
      super(props, env);
      this.openMenuId = null;
    }

    itemsHtml(ids, menus, activeId, depth) {
      let html = depth
        ? '<div class="o_menu_section_dropdown" role="menu">'
        : '<div class="o_menu_section_entries">';
      for (const id of ids) {
        const m = menus[id];
        if (!m) continue;
        const subs = (m.children || []).filter((cid) => menus[cid]);
        const active = activeId != null && String(activeId) === String(m.id);
        const open = this.openMenuId != null && String(this.openMenuId) === String(m.id);
        const cls = "o_menu_section_link" + (subs.length ? " has-dropdown" : "")
          + (active ? " active" : "");
        html += '<div class="o_menu_section_item' + (active ? " active" : "")
          + (open ? " open" : "") + '">'
          + '<button type="button" class="' + cls + '"'
          + ' data-action="' + (subs.length ? "toggle-menu" : "open-menu")
          + '" data-menu="' + escapeHtml(m.id) + '"'
          + (subs.length ? ' aria-haspopup="true" aria-expanded="'
            + (open ? "true" : "false") + '"' : "")
          + (active ? ' aria-current="page"' : "")
          + '>' + escapeHtml(m.name) + "</button>";
        if (subs.length) html += this.itemsHtml(subs, menus, activeId, depth + 1);
        html += "</div>";
      }
      return html + "</div>";
    }

    html() {
      const store = this.props.store;
      const menus = store.get("menus") || {};
      const activeApp = store.get("activeApp");
      const ids = (menus.root && menus.root.children) || [];
      const items = ids.map((id) => menus[id]).filter(Boolean);
      const chosen = activeApp
        ? items.find((m) => String(m.id) === String(activeApp.menuId)) : null;
      const list = chosen ? [chosen] : items;
      const activeId = store.get("activeMenuId")
        || (chosen ? null : (activeApp && activeApp.menuId));
      return '<div data-region="nav"><section class="o_menu_section">'
        + this.itemsHtml(list.map((m) => m.id), menus, activeId, 0)
        + "</section></div>";
    }

    closeDropdowns() {
      this.openMenuId = null;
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
      document.addEventListener("click", this._outside);
      document.addEventListener("keydown", this._escape);
    }

    onWillUnmount() {
      if (this._outside) document.removeEventListener("click", this._outside);
      if (this._escape) document.removeEventListener("keydown", this._escape);
      this._outside = null;
      this._escape = null;
    }

    onAction(action, event, target) {
      if (action === "toggle-menu") {
        const id = String(target.dataset.menu);
        if (this.openMenuId === id) this.closeDropdowns();
        else {
          this.openMenuId = id;
          this.render();
        }
      }
      if (action !== "open-menu" && action !== "toggle-menu") return;
      const menu = (this.props.store.get("menus") || {})[target.dataset.menu];
      if (action === "open-menu") this.closeDropdowns();
      if (menu && this.props.onOpenMenu) this.props.onOpenMenu(menu);
    }
  }

  /** Tab strip using declarative event delegation instead of per-render listeners. */
  class TabBar extends runtime.Component {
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

    html() {
      const store = this.props.store;
      const tabs = store.get("tabs") || [];
      const active = store.get("activeTab");
      return '<div data-region="tabs">' + tabs.map((t, i) =>
        '<button type="button" class="tab' + (active === i ? " active" : "")
        + '" data-tab="' + i + '">' + escapeHtml(t.title)
        + '<span class="close" data-close="' + i + '">x</span></button>').join("") + "</div>";
    }
  }

  /** Icon view switcher matching Odoo's control-panel view buttons. */
  const VIEW_ICONS = {
    list: "\u2630", form: "\u25A4", kanban: "\u25A6", graph: "\u25B7",
    pivot: "\u25A9", calendar: "\u25A3", dashboard: "\u25A0"
  };
  class ViewSwitcher extends runtime.Component {
    static get viewType() { return "chrome-view-switcher"; }

    html() {
      const store = this.props.store;
      const modes = runtime.switchableViewModes(store.get("views"));
      const active = store.get("viewType");
      return '<div data-region="view-switcher" class="o_view_switcher_buttons">' + modes.map((m) =>
        '<button type="button" data-action="switch-view" class="o_view_switcher_button'
        + (active === m ? " active" : "") + '" data-view="' + escapeHtml(m)
        + '" title="' + escapeHtml(m[0].toUpperCase() + m.slice(1)) + '" aria-label="'
        + escapeHtml(m) + '" aria-pressed="' + (active === m ? "true" : "false") + '">'
        + '<span aria-hidden="true">' + (VIEW_ICONS[m] || "\u25A1") + "</span>"
        + '<span class="o_view_switcher_label">' + escapeHtml(m) + "</span></button>").join("") + "</div>";
    }

    onAction(action, event, target) {
      if (action === "switch-view" && this.props.onSwitchView)
        this.props.onSwitchView(target.dataset.view);
    }
  }

  /**
   * Composition root for core shell chrome. Each region is a child component
   * mounted into the real DOM node; app.js only wires callbacks and calls refresh().
   */
  class ShellChrome extends runtime.Component {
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
})();
