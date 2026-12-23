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
        '<div class="card" data-action="select-app" data-app="' + i + '"><h3>'
        + escapeHtml(a.name) + '</h3><p>' + escapeHtml(a.summary || a.category || "")
        + "</p></div>").join("") + "</div>";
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
      let html = '<div class="group">' + escapeHtml(chosen ? chosen.name : "Applications") + "</div>";
      for (const m of list) {
        html += '<button type="button" data-action="open-menu" data-menu="'
          + escapeHtml(m.id) + '">' + escapeHtml(m.name) + "</button>";
        for (const cid of m.children || []) {
          const c = menus[cid];
          if (c) html += '<button type="button" class="sub" data-action="open-menu" data-menu="'
            + escapeHtml(c.id) + '">' + escapeHtml(c.name) + "</button>";
        }
      }
      return '<div data-region="nav">' + html + "</div>";
    }

    onAction(action, event, target) {
      if (action !== "open-menu") return;
      const menu = (this.props.store.get("menus") || {})[target.dataset.menu];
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

  /** View type switcher rendered from the shell store's loaded view descriptors. */
  class ViewSwitcher extends runtime.Component {
    static get viewType() { return "chrome-view-switcher"; }

    html() {
      const store = this.props.store;
      const modes = Object.keys(store.get("views") || {});
      const active = store.get("viewType");
      return '<div data-region="view-switcher">' + modes.map((m) =>
        '<button type="button" data-action="switch-view" class="' + (active === m ? "active" : "")
        + '" data-view="' + escapeHtml(m) + '">' + escapeHtml(m) + "</button>").join("") + "</div>";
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
      this.regions.apps.mountInto(hosts.apps);
      this.regions.nav.mountInto(hosts.nav);
      this.regions.tabs.mountInto(hosts.tabs);
      this.regions.viewSwitcher.mountInto(hosts.viewSwitcher);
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
