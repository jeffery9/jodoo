(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;
  if (!sdk || !sdk.registry) throw new Error("jodooSDK registry is required for NavBar");
  const escapeHtml = runtime.escapeHtml;
  const findByAttr = runtime.findByAttr;
  const systrayRegistry = sdk.registry.category("systray");
  const userMenuRegistry = sdk.registry.category("user_menuitems");

  /** Odoo web.MenuDropdown identity used by navbar menus and dropdowns. */
  class MenuDropdown extends runtime.Component {
    static get template() { return "web.MenuDropdown"; }
  }

  /**
   * Odoo web.UserMenu identity: consumes user_menuitems factories, filters
   * via show(), and sorts by sequence with Odoo's default of 100.
   */
  class UserMenu extends runtime.Component {
    static get template() { return "web.UserMenu"; }
    static get components() { return { MenuDropdown: MenuDropdown }; }

    getElements() {
      const elements = [];
      for (const factory of userMenuRegistry.getAll()) {
        try {
          const item = typeof factory === "function" ? factory(this.env) : factory;
          if (!item || item.type !== "component") continue;
          if (typeof item.show === "function" && !item.show()) continue;
          elements.push(item);
        } catch (e) { /* a faulty user menu factory must never crash the navbar */ }
      }
      return elements.sort((a, b) => (a.sequence || 100) - (b.sequence || 100));
    }

    html() {
      return '<div data-region="user-menu-items" class="o_user_menu_items">'
        + this.getElements().map((item) => {
          const content = item.contentComponent || item;
          const label = item.label || content.label || "";
          const action = item.action || content.action || "";
          return '<button type="button" class="o_menu_item" data-action="' + escapeHtml(action)
            + '" data-user-menu-item="' + escapeHtml(label) + '">' + escapeHtml(label) + "</button>";
        }).join("") + "</div>";
    }

    onAction(action, event, target) {
      if (!action) return;
      this.emit("user-menu:selected", { action: action, label: target.dataset.userMenuItem });
    }
  }

  /** Odoo registers UserMenu as a systray item at sequence 0. */
  const systrayItem = { Component: UserMenu };
  if (!systrayRegistry.contains("web.user_menu"))
    systrayRegistry.add("web.user_menu", systrayItem, { sequence: 0 });

  /** Odoo's default user menu entry for My Profile. */
  if (!userMenuRegistry.contains("web.profile"))
    userMenuRegistry.add("web.profile", () => ({
      type: "component",
      contentComponent: { action: "my-profile", label: "My Profile" },
      sequence: 10,
      show: () => true
    }), { sequence: 10 });

  /**
   * OWCS §8.1 NavBar identity: consumes registry.category("systray"),
   * guards each entry by isDisplayed(env) and reverses sequence order.
   */
  class NavBar extends runtime.Component {
    static get template() { return "web.NavBar"; }
    static get components() { return { MenuDropdown: MenuDropdown, UserMenu: UserMenu }; }

    constructor(props, env) {
      super(props, env);
      this.systrayRegistry = systrayRegistry;
      this.userMenuRegistry = userMenuRegistry;
      this.items = Object.create(null);
      this.userMenu = null;
      this.hosts = {};
      this._slotSignature = null;
      this._onRegistryUpdate = () => this.refresh();
      systrayRegistry.addEventListener("UPDATE", this._onRegistryUpdate);
      userMenuRegistry.addEventListener("UPDATE", this._onRegistryUpdate);
    }

    get systrayItems() {
      return systrayRegistry.getEntries()
        .map(([key, value]) => Object.assign({ key: key }, value))
        .filter((item) => {
          if (!("isDisplayed" in item)) return true;
          if (typeof item.isDisplayed !== "function") return false;
          try { return Boolean(item.isDisplayed(this.env)); }
          catch (e) { return false; }
        })
        .reverse();
    }

    // Odoo's NavBar defines a dummy setter to prevent Enterprise/Website patch conflicts.
    set systrayItems(_) {}

    mount(hosts) {
      if (this.mounted) return this;
      this.hosts = hosts || {};
      this.el = this.hosts.systray || null;
      this.mounted = true;
      this.refresh();
      return this;
    }

    refresh() {
      if (!this.mounted) return this;
      const visible = this.systrayItems;
      const keys = new Set(visible.map((item) => item.key));
      for (const [key, component] of Object.entries(this.items)) {
        if (!keys.has(key)) {
          component.unmount();
          delete this.items[key];
        }
      }
      const slots = visible.filter((item) => item.key !== "web.user_menu");
      const signature = slots.map((item) => item.key).join("\u0000");
      if (this._slotSignature !== signature) {
        for (const [key, component] of Object.entries(this.items)) {
          component.unmount();
          delete this.items[key];
        }
        if (this.el)
          this.el.innerHTML = slots.map((item) =>
            '<div class="o_systray_item" data-systray-key="' + escapeHtml(item.key) + '"></div>'
          ).join("");
        this._slotSignature = signature;
      }
      for (const item of slots) {
        if (this.items[item.key]) {
          this.items[item.key].render();
          continue;
        }
        if (typeof item.Component !== "function") continue;
        const host = this.el && findByAttr(this.el, "data-systray-key", item.key);
        if (!host) continue;
        const component = new item.Component(
          Object.assign({ env: this.env, item: item }, this.props), this.env);
        component.mountInto(host);
        this.items[item.key] = component;
      }
      if (this.hosts.userMenu) {
        if (!this.userMenu) {
          const entry = visible.find((item) => item.key === "web.user_menu") || systrayItem;
          const Ctor = typeof entry.Component === "function" ? entry.Component : UserMenu;
          this.userMenu = new Ctor(Object.assign({ env: this.env }, this.props), this.env);
          this.userMenu.mountInto(this.hosts.userMenu);
        } else this.userMenu.render();
      }
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      systrayRegistry.removeEventListener("UPDATE", this._onRegistryUpdate);
      userMenuRegistry.removeEventListener("UPDATE", this._onRegistryUpdate);
      for (const component of Object.values(this.items)) component.unmount();
      this.items = Object.create(null);
      if (this.userMenu) {
        this.userMenu.unmount();
        this.userMenu = null;
      }
      this.el = null;
      this._slotSignature = null;
      this.mounted = false;
      return this;
    }
  }

  runtime.MenuDropdown = MenuDropdown;
  runtime.UserMenu = UserMenu;
  runtime.NavBar = NavBar;
  runtime.systrayItem = systrayItem;
  if (window.odoo && typeof window.odoo === "object")
    Object.assign(window.odoo, { NavBar: NavBar, MenuDropdown: MenuDropdown, UserMenu: UserMenu });
})();
