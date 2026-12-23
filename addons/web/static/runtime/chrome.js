(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Applications grid: renders from the shell store and emits selection actions. */
  class AppsGrid extends runtime.Component {
    static get viewType() { return "chrome-apps"; }

    html() {
      const apps = (this.props.store && this.props.store.get("apps")) || [];
      return '<div data-region="apps">' + apps.map((a, i) =>
        '<div class="card o_app_card" data-action="select-app" data-app="' + i + '">'
        + '<div class="o_app_icon" aria-hidden="true">'
        + escapeHtml(String(a.name || "?").slice(0, 1).toUpperCase()) + "</div>"
        + '<div class="o_app_meta"><h3 class="o_app_name">' + escapeHtml(a.name)
        + '</h3><p class="o_app_summary">' + escapeHtml(a.summary || a.category || "")
        + "</p></div></div>").join("") + "</div>";
    }

    onAction(action, event, target) {
      if (action !== "select-app") return;
      const apps = this.props.store.get("apps") || [];
      const app = apps[Number(target.dataset.app)];
      if (app && this.props.onSelectApp) this.props.onSelectApp(app);
    }
  }

  /** Hierarchical menu navigation rendered from the shell store. */
  class MenuNav extends runtime.Component {
    static get viewType() { return "chrome-nav"; }

    html() {
      const store = this.props.store;
      const menus = store.get("menus") || {};
      const activeApp = store.get("activeApp");
      const ids = (menus.root && menus.root.children) || [];
      const items = ids.map((id) => menus[id]).filter(Boolean);
      const chosen = activeApp
        ? items.find((m) => String(m.id) === String(activeApp.menuId)) : null;
      const list = chosen ? [chosen] : items;
      let html = '<section class="o_menu_section"><div class="o_menu_section_entries">';
      for (const m of list) {
        const subs = (m.children || []).map((cid) => menus[cid]).filter(Boolean);
        const cls = "o_menu_section_link" + (subs.length ? " has-dropdown" : "");
        html += '<div class="o_menu_section_item">'
          + '<button type="button" class="' + cls + '"'
          + ' data-action="' + (subs.length ? "toggle-menu" : "open-menu")
          + '" data-menu="' + escapeHtml(m.id) + '"'
          + (subs.length ? ' aria-haspopup="true" aria-expanded="false"' : "")
          + '>' + escapeHtml(m.name) + "</button>";
        if (subs.length) {
          html += '<div class="o_menu_section_dropdown" role="menu">';
          for (const c of subs)
            html += '<button type="button" role="menuitem" class="o_menu_section_link sub"'
              + ' data-action="open-menu" data-menu="'
              + escapeHtml(c.id) + '">' + escapeHtml(c.name) + "</button>";
          html += "</div>";
        }
        html += "</div>";
      }
      html += "</div></section>";
      return '<div data-region="nav">' + html + "</div>";
    }

    onMounted() {
      this._outside = (event) => {
        if (!this.el || !event.target || this.el.contains(event.target)) return;
        this.el.querySelectorAll(".o_menu_section_item.open").forEach((el) => {
          el.classList.remove("open");
          const link = el.querySelector(".o_menu_section_link");
          if (link) link.setAttribute("aria-expanded", "false");
        });
      };
      document.addEventListener("click", this._outside);
    }

    onWillUnmount() {
      if (this._outside) document.removeEventListener("click", this._outside);
      this._outside = null;
    }

    onAction(action, event, target) {
      if (action === "toggle-menu") {
        const item = target.closest ? target.closest(".o_menu_section_item") : null;
        if (item && this.el) {
          const wasOpen = item.classList.contains("open");
          this.el.querySelectorAll(".o_menu_section_item.open").forEach((el) => {
            el.classList.remove("open");
            const link = el.querySelector(".o_menu_section_link");
            if (link) link.setAttribute("aria-expanded", "false");
          });
          if (!wasOpen) {
            item.classList.add("open");
            target.setAttribute("aria-expanded", "true");
          }
        }
      }
      if (action !== "open-menu" && action !== "toggle-menu") return;
      const menu = (this.props.store.get("menus") || {})[target.dataset.menu];
      if (menu && this.props.onOpenMenu) this.props.onOpenMenu(menu);
      if (action === "open-menu" && this.el)
        this.el.querySelectorAll(".o_menu_section_item.open").forEach((el) => el.classList.remove("open"));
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
