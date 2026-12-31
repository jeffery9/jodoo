import * as sdk from "../sdk/index.js";
import { Component } from "./component.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  if (!sdk || !sdk.registry) throw new Error("jodooSDK registry is required for NavBar");
  const systrayRegistry = sdk.registry.category("systray");
  const userMenuRegistry = sdk.registry.category("user_menuitems");

  /** Odoo web.MenuDropdown identity used by navbar menus and dropdowns. */
  class MenuDropdown extends Component {
    static get template() { return "web.MenuDropdown"; }
  }

  /** Resolves the authoritative session service from env or the service registry. */
  function sessionService(env) {
    const services = env && env.services;
    if (services && typeof services.get === "function") {
      try {
        const session = services.get("session");
        if (session) return session;
      } catch (e) { /* fall back to the registry alias */ }
    }
    try { return sdk.registry.category("services").get("session"); }
    catch (e) { return null; }
  }

  /** Odoo 20 systray company switcher: shown only for multi-company users. */
  function companySwitcherDisplayed(env) {
    const session = sessionService(env);
    const companies = session && session.userCompanies
      && session.userCompanies.allowed_companies;
    return !!(companies && Object.keys(companies).length > 1);
  }

  class CompanySwitcher extends Component {
    static get template() { return "web.CompanySwitcher"; }

    companies() {
      const session = sessionService(this.env);
      const uc = (session && session.userCompanies) || {};
      const allowed = uc.allowed_companies || {};
      const current = uc.current_company;
      return Object.keys(allowed).map((key) => {
        const company = allowed[key] || {};
        return {
          id: company.id != null ? company.id : key,
          name: company.name || ("Company " + key),
          active: Number(company.id != null ? company.id : key) === Number(current)
        };
      });
    }

    currentCompanyName() {
      const active = this.companies().find((company) => company.active);
      return active ? active.name : "";
    }

    onAction(action, event, target) {
      if (action !== "switch-company" || !target) return;
      const id = Number(target.dataset.companyId);
      if (!id) return;
      const session = sessionService(this.env);
      const client = session && session.client;
      if (!client || typeof client.switchCompany !== "function") return;
      Promise.resolve(client.switchCompany(id)).then((payload) => {
        if (this.el && typeof this.el.open === "boolean") this.el.open = false;
        if (session && typeof session.applyInfo === "function") session.applyInfo(payload);
        const bus = (this.env && this.env.bus)
          || (sdk.GlobalBusPlugin && sdk.GlobalBusPlugin.bus);
        if (bus && typeof bus.emit === "function") bus.emit("company:switched", payload);
      }).catch((error) => {
        const bus = (this.env && this.env.bus)
          || (sdk.GlobalBusPlugin && sdk.GlobalBusPlugin.bus);
        if (bus && typeof bus.emit === "function")
          bus.emit("notify", {
            message: (error && error.message) || "Company switch failed", type: "danger"
          });
      });
    }
  }

  /** Odoo web.UserMenu identity: consumes user_menuitems factories, filters
   * via show(), and sorts by sequence with Odoo's default of 100.
   */
  class UserMenu extends Component {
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

    onAction(action, event, target) {
      if (!action) return;
      this.emit("user-menu:selected", { action: action, label: target.dataset.userMenuItem });
    }
  }

  /** Odoo registers UserMenu as a systray item at sequence 0. */
  const systrayItem = { Component: UserMenu };
  if (!systrayRegistry.contains("web.user_menu"))
    systrayRegistry.add("web.user_menu", systrayItem, { sequence: 0 });

  /** Odoo 20 systray company switcher; sequence places it next to the user menu. */
  if (!systrayRegistry.contains("web.company_switcher"))
    systrayRegistry.add("web.company_switcher", {
      Component: CompanySwitcher, isDisplayed: companySwitcherDisplayed
    }, { sequence: 2000 });

  /** Odoo's default user menu entry for My Profile. */
  if (!userMenuRegistry.contains("web.profile"))
    userMenuRegistry.add("web.profile", () => ({
      type: "component",
      contentComponent: { action: "my-profile", label: "My Profile" },
      sequence: 10,
      show: () => true
    }), { sequence: 10 });

  /** Odoo's user menu entry for the About dialog showing release identity. */
  if (!userMenuRegistry.contains("web.about"))
    userMenuRegistry.add("web.about", () => ({
      type: "component",
      contentComponent: { action: "about", label: "About" },
      sequence: 1000,
      show: () => true
    }), { sequence: 1000 });

  /**
   * OWS §8.1 NavBar identity: consumes registry.category("systray"),
   * guards each entry by isDisplayed(env) and reverses sequence order.
   */
  class NavBar extends Component {
    static get template() { return "web.NavBar"; }
    static get components() { return { MenuDropdown: MenuDropdown, UserMenu: UserMenu }; }

    constructor(props, env) {
      super(props, env);
      this.systrayRegistry = systrayRegistry;
      this.userMenuRegistry = userMenuRegistry;
      this.userMenu = null;
      this.hosts = {};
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

    /** Systray registry items rendered into data-slot hosts (user menu owns #user-menu). */
    systraySlots() { return this.systrayItems.filter((item) => item.key !== "web.user_menu"); }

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

    /** Renders [data-slot] hosts from the QWeb template and mounts systray Components. */
    refresh() {
      if (!this.mounted) return this;
      const visible = this.systrayItems;
      const slots = this.systraySlots();
      const keys = new Set(slots.map((item) => "systray:" + item.key));
      this.children = this.children.filter((entry) => {
        if (keys.has(entry.slot)) return true;
        if (entry.child.mounted) entry.child.unmount();
        return false;
      });
      const mounted = new Set(this.children.map((entry) => entry.slot));
      for (const item of slots) {
        if (mounted.has("systray:" + item.key) || typeof item.Component !== "function") continue;
        const component = new item.Component(
          Object.assign({ env: this.env, item: item }, this.props), this.env);
        this.add(component, "systray:" + item.key);
      }
      this.renderNow();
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
      for (const entry of this.children) entry.child.unmount();
      this.children = [];
      if (this.userMenu) {
        this.userMenu.unmount();
        this.userMenu = null;
      }
      this.el = null;
      this.mounted = false;
      return this;
    }
  }

  runtime.MenuDropdown = MenuDropdown;
  runtime.UserMenu = UserMenu;
  runtime.CompanySwitcher = CompanySwitcher;
  runtime.NavBar = NavBar;
  runtime.systrayItem = systrayItem;
  if (window.odoo && typeof window.odoo === "object")
    Object.assign(window.odoo, { NavBar: NavBar, MenuDropdown: MenuDropdown, UserMenu: UserMenu });
export { MenuDropdown, UserMenu, CompanySwitcher, NavBar, systrayItem };
