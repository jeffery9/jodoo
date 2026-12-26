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
      return indexed.filter(({ app }) => [app.name, app.shortDesc, app.summary, app.category]
        .some((v) => String(v || "").toLowerCase().includes(q)));
    }

    html() {
      const store = this.props.store;
      const menus = store.get("menus") || {};
      const active = store.get("activeApp");
      const activeId = active && (active.menuId != null ? active.menuId : active.id);
      return '<div data-region="apps-search" class="o_app_drawer_search_container">'
        + '<input type="search" class="o_app_drawer_search" data-action="app-search"'
        + ' placeholder="Search apps..." aria-label="Search applications" value="'
        + escapeHtml(this.query) + '"></div>'
        + '<div data-region="apps" class="o_app_drawer_list">'
        + this.filteredApps().map(({ app, i }) => {
          const root = menus[String(app.menuId != null ? app.menuId : app.id)];
          const current = activeId != null
            && String(app.menuId != null ? app.menuId : app.id) === String(activeId);
          const xmlid = root && root.xmlid
            ? ' data-menu-xmlid="' + escapeHtml(root.xmlid) + '"' : "";
          const section = root ? ' data-section="' + escapeHtml(root.id) + '"' : "";
          return '<div class="card o_app_card' + (current ? " focus" : "") + '"'
            + ' data-action="select-app" data-app="' + i + '"'
            + (current ? ' aria-current="page"' : "") + xmlid + section + ">"
            + '<div class="o_app_icon" aria-hidden="true">'
            + runtime.iconHtml(app.webIcon,
              escapeHtml(String(app.shortDesc || app.name || "?").slice(0, 1).toUpperCase()))
            + "</div>"
            + '<div class="o_app_meta"><h3 class="o_app_name">'
            + escapeHtml(app.shortDesc || app.name)
            + '</h3><p class="o_app_summary">' + escapeHtml(app.summary || app.category || "")
            + "</p></div></div>";
        }).join("") + "</div>";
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
    static get MAX_TOP_SECTIONS() { return 10; }
    static get MAX_MENU_INDENT() { return 8; }

    constructor(props, env) {
      super(props, env);
      this.openMenuId = null;
      this.moreOpen = false;
    }

    entryHtml(m, menus, activeId, depth, position, section) {
      const subs = (m.children || []).filter((cid) => menus[cid]);
      const active = activeId != null && String(activeId) === String(m.id);
      const open = this.openMenuId != null && String(this.openMenuId) === String(m.id);
      const hotkey = depth === 0 && position < MenuNav.MAX_TOP_SECTIONS
        ? String((position + 1) % 10) : "";
      const xmlid = m.xmlid ? ' data-menu-xmlid="' + escapeHtml(m.xmlid) + '"' : "";
      const sectionAttr = section != null ? ' data-section="' + escapeHtml(section) + '"' : "";
      const hotkeyAttr = hotkey ? ' data-hotkey="' + hotkey + '"' : "";
      const href = m.action_model && m.action_id
        ? ' href="#menu_id=' + escapeHtml(m.id) + '"' : "";
      const cls = "o_menu_section_link" + (subs.length ? " has-dropdown" : "")
        + (depth === 0 ? " o_nav_entry" : " sub dropdown-item")
        + (depth > 1 ? " o_dropdown_menu_group_entry" : "")
        + (active ? " active" : "");
      const indent = depth > 0
        ? ' data-depth="' + Math.min(depth, MenuNav.MAX_MENU_INDENT) + '"' : "";
      const tag = depth === 0 || subs.length ? "button" : "a";
      const typeAttr = tag === "button" ? ' type="button"' : "";
      const openAttr = subs.length
        ? ' aria-haspopup="true" aria-expanded="' + (open ? "true" : "false") + '"'
        : "";
      const head = '<' + tag + typeAttr + ' class="' + cls + '"'
        + ' data-action="' + (subs.length ? "toggle-menu" : "open-menu") + '"'
        + ' data-menu="' + escapeHtml(m.id) + '"'
        + xmlid + sectionAttr + hotkeyAttr + href + openAttr + indent
        + (active ? ' aria-current="page"' : "")
        + '>' + escapeHtml(m.name) + "</" + tag + ">";
      if (!subs.length)
        return '<div class="o_menu_section_item' + (active ? " active" : "")
          + (open ? " open" : "") + '">' + head + "</div>";
      let menu = '<div class="o_menu_section_dropdown" role="menu">';
      for (const cid of subs) {
        const child = menus[cid];
        if (!child) continue;
        const childSubs = (child.children || []).filter((gid) => menus[gid]);
        if (childSubs.length && depth > 0)
          menu += '<div class="dropdown-menu_group dropdown-header" data-depth="'
            + Math.min(depth + 1, MenuNav.MAX_MENU_INDENT) + '"' + (child.xmlid
              ? ' data-menu-xmlid="' + escapeHtml(child.xmlid) + '"' : "")
            + ">" + escapeHtml(child.name) + "</div>";
        menu += this.entryHtml(child, menus, activeId, depth + 1, 0,
                section != null ? section : m.app_id || m.id);
      }
      return '<div class="o_menu_section_item' + (active ? " active" : "")
        + (open ? " open" : "") + '">' + head + menu + "</div>";
    }

    itemsHtml(ids, menus, activeId, depth, section) {
      let html = depth
        ? '<div class="o_menu_section_dropdown" role="menu">'
        : '<div class="o_menu_section_entries">';
      const visible = ids.map((id) => menus[id]).filter(Boolean);
      const more = !depth && visible.length > MenuNav.MAX_TOP_SECTIONS;
      const shown = more ? visible.slice(0, MenuNav.MAX_TOP_SECTIONS - 1) : visible;
      for (let i = 0; i < shown.length; i++)
        html += this.entryHtml(shown[i], menus, activeId, depth, i, section);
      if (more) {
        let extra = '<div class="o_menu_section_dropdown" role="menu">';
        for (const m of visible.slice(shown.length))
          extra += this.entryHtml(m, menus, activeId, 1, 0, section);
        extra += "</div>";
        html += '<div class="o_menu_sections_more' + (this.moreOpen ? " open" : "") + '">'
          + '<button type="button" class="o_menu_section_link has-dropdown"'
          + ' data-action="toggle-more" aria-haspopup="true" aria-expanded="'
          + (this.moreOpen ? "true" : "false") + '"'
          + ' title="More Menu" aria-label="More Menu">+</button>'
          + extra + "</div>";
      }
      return html + "</div>";
    }

    html() {
      const store = this.props.store;
      const menus = store.get("menus") || {};
      const activeApp = store.get("activeApp");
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
      const activeId = store.get("activeMenuId") || (chosenKids.length ? null : appId);
      return '<div data-region="nav"><section class="o_menu_section">'
        + this.itemsHtml(list.map((m) => m.id), menus, activeId, 0,
                chosen ? chosen.id : null)
        + "</section></div>";
    }

    closeDropdowns() {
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
          this.openMenuId = id;
          this.render();
        }
      };
      document.addEventListener("click", this._outside);
      document.addEventListener("keydown", this._escape);
      this.el.addEventListener("mouseover", this._hover);
    }

    onWillUnmount() {
      if (this._outside) document.removeEventListener("click", this._outside);
      if (this._escape) document.removeEventListener("keydown", this._escape);
      if (this._hover && this.el) this.el.removeEventListener("mouseover", this._hover);
      this._outside = null;
      this._escape = null;
      this._hover = null;
    }

    onAction(action, event, target) {
      if (event && typeof event.preventDefault === "function" && target.tagName === "A")
        event.preventDefault();
      if (action === "toggle-menu") {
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
        + '" data-tab="' + i + '">' + runtime.iconHtml(t.icon, "")
        + escapeHtml(t.title)
        + '<span class="close" data-close="' + i + '">x</span></button>').join("") + "</div>";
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
        + '<span aria-hidden="true">'
        + runtime.iconHtml(VIEW_FA_ICONS[m], escapeHtml(VIEW_ICONS[m] || "\u25A1"))
        + "</span>"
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
