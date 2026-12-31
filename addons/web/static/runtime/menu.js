const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** Parses Odoo's flat menu map into hierarchical apps, sections and actionable items. */
  class MenuTree {
    constructor(menus) {
      this.raw = MenuTree.normalize(menus) || {};
      this.apps = this.parse();
    }

    /** Normalizes legacy { root: "root", menus } envelopes and Odoo web_menus maps. */
    static normalize(menus) {
      const raw = menus || {};
      return raw.menus && typeof raw.menus === "object" && typeof raw.root === "string"
        ? raw.menus : raw;
    }

    static actionIdOf(raw) {
      if (typeof raw === "number" && Number.isFinite(raw)) return raw;
      if (typeof raw === "string") {
        const match = raw.match(/\d+/);
        return match ? Number(match[0]) : null;
      }
      return null;
    }

    /** Accepts Odoo web_menus actionID/actionModel and legacy action_id/action_model. */
    static actionOf(node) {
      if (!node) return null;
      const modernId = node.actionID !== undefined && node.actionID !== false
        && node.actionID !== null ? MenuTree.actionIdOf(node.actionID) : null;
      if (modernId !== null && node.actionModel) {
        const action = { action_model: node.actionModel, action_id: modernId };
        if (typeof node.actionPath === "string" && node.actionPath)
          action.action_path = node.actionPath;
        return action;
      }
      const id = MenuTree.actionIdOf(node.action_id);
      if (id === null || !node.action_model) return null;
      return { action_model: node.action_model, action_id: id };
    }

    /** JWC-MENU-003: menu selection uses actionID, never the raw action payload. */
    selectMenu(node) {
      if (!node) return null;
      const action = MenuTree.actionOf(node);
      if (action) return action;
      const target = typeof node === "object" ? node.id : node;
      const current = this.raw[String(target)];
      return MenuTree.actionOf(current);
    }

    /** JWC-MENU-003: switching the active application uses appID. */
    setCurrentMenu(node) {
      const target = node && typeof node === "object" ? node : this.raw[String(node)];
      if (!target) return null;
      const appId = target.appID !== undefined && target.appID !== false && target.appID !== null
        ? target.appID : (target.app_id !== undefined && target.app_id !== null ? target.app_id : target.id);
      const app = this.raw[String(appId)];
      return app || null;
    }

    parse() {
      const raw = this.raw;
      const node = (id) => raw[String(id)];
      const collect = (ids, seen) => {
        const items = [];
        for (const id of ids || []) {
          const current = node(id);
          if (!current) continue;
          const action = MenuTree.actionOf(current);
          if (action && !seen.has(action.action_id)) {
            seen.add(action.action_id);
            items.push({ id: current.id ?? Number(id), name: current.name, action: action });
          }
          items.push(...collect(current.children || [], seen));
        }
        return items;
      };
      const apps = [];
      const roots = (raw.root && raw.root.children) || [];
      for (const mid of roots) {
        const app = node(mid);
        if (!app) continue;
        const seen = new Set();
        const subsections = (app.children || []).map((cid) => {
          const sub = node(cid);
          if (!sub) return null;
          const items = collect(sub.children || [], seen);
          const action = MenuTree.actionOf(sub);
          if (!items.length && !action) return null;
          if (!items.length && action) seen.add(action.action_id);
          return { id: sub.id ?? Number(cid), title: sub.name, action: action, items: items };
        }).filter(Boolean);
        const appAction = MenuTree.actionOf(app)
          || (subsections.find((s) => s.items.length) || {}).items?.[0]?.action
          || subsections.find((s) => s.action)?.action || null;
        apps.push({ id: app.id ?? Number(mid), name: app.name,
          action: appAction, subsections: subsections });
      }
      return apps;
    }

    firstActionableItem(app) {
      if (!app) return null;
      for (const section of app.subsections || []) {
        for (const item of section.items || []) if (item.action) return item;
        if (section.action) return { id: section.id, name: section.title, action: section.action };
      }
      return app.action ? { id: app.id, name: app.name, action: app.action } : null;
    }

    findMenuItemById(id) {
      const target = String(id);
      for (const app of this.apps) {
        if (String(app.id) === target) {
          const item = this.firstActionableItem(app) || { id: app.id, name: app.name, action: app.action };
          return { app: app, item: item };
        }
        for (const section of app.subsections || []) {
          if (String(section.id) === target && section.action)
            return { app: app, item: { id: section.id, name: section.title, action: section.action } };
          for (const item of section.items || [])
            if (String(item.id) === target) return { app: app, item: item };
        }
      }
      return null;
    }

    findMenuEntryByActionId(id) {
      const target = Number(id);
      for (const app of this.apps) {
        for (const section of app.subsections || []) {
          if (section.action && section.action.action_id === target)
            return { app: app, item: { id: section.id, name: section.title, action: section.action } };
          for (const item of section.items || [])
            if (item.action && item.action.action_id === target)
              return { app: app, item: item };
        }
      }
      return null;
    }
  }

  /** JWC-MENU-003: per user/session menu cache keyed by { debug }. */
  class MenuService {
    constructor(options) {
      const opt = options || {};
      this.client = opt.client || null;
      this.storage = opt.storage || null;
      this.uid = opt.uid != null ? opt.uid : (this.client && this.client.uid) || 1;
      this.debug = opt.debug || "";
      this._memory = new Map();
      this.loaded = false;
      this.menus = {};
      this.tree = new MenuTree({});
    }

    cacheKey(uid, debug) {
      const user = uid != null ? uid : this.uid;
      return "jodoo.menus." + String(user) + "." + JSON.stringify({ debug: debug || "" });
    }

    _read(key) {
      try {
        if (this.storage && typeof this.storage.getItem === "function") {
          const raw = this.storage.getItem(key);
          return raw ? JSON.parse(raw) : null;
        }
      } catch (e) { /* unavailable storage falls back to memory */ }
      return this._memory.has(key) ? this._memory.get(key) : null;
    }

    _write(key, value) {
      try {
        if (this.storage && typeof this.storage.setItem === "function")
          this.storage.setItem(key, JSON.stringify(value));
        else this._memory.set(key, value);
      } catch (e) { this._memory.set(key, value); }
    }

    static parse(menus) {
      const flat = MenuTree.normalize(menus);
      return new MenuTree(menus && typeof menus === "object" ? menus : flat);
    }

    /** Returns cached menus for the current debug mode or fetches /web/webclient/load_menus. */
    load(options) {
      const opt = options || {};
      const debug = opt.debug !== undefined ? opt.debug : this.debug;
      const key = this.cacheKey(opt.uid, debug);
      const cached = this._read(key);
      if (cached && cached.debug === (debug || "") && cached.menus) {
        this.menus = cached.menus;
        this.tree = new MenuTree(cached.menus);
        this.loaded = true;
        this.debug = debug || "";
        return Promise.resolve(this.tree);
      }
      if (!this.client || typeof this.client.request !== "function")
        return Promise.reject(new Error("MenuService requires an RPC client"));
      const params = { uid: opt.uid != null ? opt.uid : this.uid };
      if (debug) params.debug = debug;
      return this.client.request("/web/webclient/load_menus", params).then((payload) => {
        const flat = MenuTree.normalize(payload);
        this.menus = flat;
        this.tree = new MenuTree(payload);
        this.loaded = true;
        this.debug = debug || "";
        this._write(key, { debug: debug || "", menus: payload });
        return this.tree;
      });
    }

    selectMenu(menu) { return this.tree.selectMenu(menu); }
    setCurrentMenu(menu) { return this.tree.setCurrentMenu(menu); }
  }

  runtime.MenuTree = MenuTree;
  runtime.MenuService = MenuService;
export { MenuTree, MenuService };
