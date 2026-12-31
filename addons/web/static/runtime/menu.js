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

  /** JWC-MENU-003: IndexedDB webclient_menu cache, background refetch and selection side effects. */
  class MenuService {
    constructor(options) {
      const opt = options || {};
      this.client = opt.client || null;
      this.storage = opt.storage || null;
      this.uid = opt.uid != null ? opt.uid : (this.client && this.client.uid) || 1;
      this.debug = opt.debug || "";
      this.debugMode = opt.debugMode || null;
      this.bus = opt.bus || (opt.env && opt.env.bus) || null;
      this.sessionStorage = opt.sessionStorage
        || (typeof sessionStorage !== "undefined" ? sessionStorage : null);
      this.registryHash = opt.registryHash
        || (opt.session && opt.session.registryHash) || null;
      this.actionService = opt.actionService || null;
      this._memory = new Map();
      this._inflight = new Map();
      this._lastMenusPromise = null;
      this._background = Promise.resolve();
      this._signature = null;
      this._lastAppliedChanged = false;
      this._currentApp = null;
      this._childrenTree = null;
      this._menuDb = null;
      this._menuOpening = null;
      this._state = null;
      this._computed = null;
      this.loaded = false;
      this.menus = {};
      this.tree = new MenuTree({});
      this._initComputed();
    }

    /** Reactive computed values for getAll, getApps and getCurrentApp. */
    _initComputed() {
      const reactive = globalThis.jodooSDK && globalThis.jodooSDK.Reactive;
      if (!reactive || typeof reactive.computed !== "function"
          || typeof reactive.reactive !== "function") return;
      this._state = reactive.reactive({ menus: {}, currentAppId: null });
      this._computed = {
        all: reactive.computed(() => this.getAll()),
        apps: reactive.computed(() => this.getApps()),
        currentApp: reactive.computed(() => this.getCurrentApp())
      };
    }

    cacheKey(uid, debug) {
      const user = uid != null ? uid : this.uid;
      return "jodoo.menus." + String(user) + "." + JSON.stringify({ debug: debug || "" });
    }

    /** IndexedDB key: JSON.stringify({debug: debugMode.isActive()}). */
    idbKey(debug) {
      const active = this.debugMode && typeof this.debugMode.isActive === "function"
        ? this.debugMode.isActive() : Boolean(debug);
      return JSON.stringify({ debug: Boolean(active) });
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

    /** IndexedDB database webclient_menu, version session.registry_hash, store menu. */
    _openMenuDb() {
      if (this._menuDb) return Promise.resolve(this._menuDb);
      if (this._menuOpening) return this._menuOpening;
      if (typeof indexedDB === "undefined" || !indexedDB) return Promise.resolve(null);
      const numeric = Number(this.registryHash);
      const version = Number.isInteger(numeric) && numeric > 0 ? numeric : 1;
      this._menuOpening = new Promise((resolve) => {
        try {
          const req = indexedDB.open("webclient_menu", version);
          req.onupgradeneeded = () => {
            const db = req.result;
            if (!db.objectStoreNames.contains("menu")) db.createObjectStore("menu");
          };
          req.onsuccess = () => { this._menuDb = req.result; resolve(this._menuDb); };
          req.onerror = () => resolve(null);
          req.onblocked = () => resolve(null);
        } catch (e) { resolve(null); }
      });
      return this._menuOpening;
    }

    _idbGet(key) {
      return this._openMenuDb().then((db) => {
        if (!db) return null;
        return new Promise((resolve) => {
          try {
            const req = db.transaction("menu", "readonly").objectStore("menu").get(key);
            req.onsuccess = () => resolve(req.result || null);
            req.onerror = () => resolve(null);
          } catch (e) { resolve(null); }
        });
      });
    }

    _idbSet(key, value) {
      this._openMenuDb().then((db) => {
        if (!db) return;
        try {
          const tx = db.transaction("menu", "readwrite");
          tx.objectStore("menu").put(value, key);
        } catch (e) { /* IndexedDB write failure is non-fatal */ }
      }).catch(() => {});
    }

    static parse(menus) {
      const flat = MenuTree.normalize(menus);
      return new MenuTree(menus && typeof menus === "object" ? menus : flat);
    }

    get loadMenusPromise() {
      if (this._inflight.size) return this._inflight.values().next().value;
      return this._lastMenusPromise;
    }

    _applyMenus(payload, debug) {
      const flat = MenuTree.normalize(payload) || {};
      const signature = JSON.stringify(flat);
      const changed = signature !== this._signature;
      this.menus = flat;
      this._signature = signature;
      this.tree = new MenuTree(flat);
      this._childrenTree = null;
      this.loaded = true;
      this.debug = debug || "";
      if (this._state) this._state.menus = flat;
      return changed;
    }

    _emitChanged(reason) {
      if (!this.bus || typeof this.bus.emit !== "function") return;
      this.bus.emit("MENUS:APP-CHANGED", {
        registryHash: this.registryHash,
        reason: reason,
        currentApp: this.getCurrentApp()
      });
    }

    /** Deduplicates concurrent fetches by debug/user key. */
    _fetchMenus(uid, debug, key) {
      if (this._inflight.has(key)) return this._inflight.get(key);
      if (!this.client || typeof this.client.request !== "function")
        return Promise.reject(new Error("MenuService requires an RPC client"));
      const params = { uid: uid };
      if (debug) params.debug = debug;
      const promise = this.client.request("/web/webclient/load_menus", params).then((payload) => {
        this._lastAppliedChanged = this._applyMenus(payload, debug);
        this._write(key, { debug: debug || "", menus: payload });
        this._idbSet(this.idbKey(debug), payload);
        return this.tree;
      });
      const tracked = promise.finally(() => { this._inflight.delete(key); });
      this._inflight.set(key, tracked);
      this._lastMenusPromise = tracked;
      return tracked;
    }

    _refetch(uid, debug, key) {
      return this._fetchMenus(uid, debug, key).then(() => {
        if (this._lastAppliedChanged) this._emitChanged("background");
        return this.tree;
      });
    }

    /** Cache hit renders immediately and refetches in the background. */
    load(options) {
      const opt = options || {};
      const debug = opt.debug !== undefined ? opt.debug : this.debug;
      const uid = opt.uid != null ? opt.uid : this.uid;
      const key = this.cacheKey(uid, debug);
      const cached = this._read(key);
      if (cached && cached.debug === (debug || "") && cached.menus) {
        this._applyMenus(cached.menus, debug);
        this._background = Promise.resolve().then(() => this._refetch(uid, debug, key));
        return Promise.resolve(this.tree);
      }
      if (typeof indexedDB === "undefined" || !indexedDB)
        return this._fetchMenus(uid, debug, key);
      return this._idbGet(this.idbKey(debug)).then((idbMenus) => {
        if (idbMenus && idbMenus.root) {
          this._applyMenus(idbMenus, debug);
          this._write(key, { debug: debug || "", menus: idbMenus });
          this._background = Promise.resolve().then(() => this._refetch(uid, debug, key));
          return this.tree;
        }
        return this._fetchMenus(uid, debug, key);
      });
    }

    /** Forces a backend refetch and emits MENUS:APP-CHANGED when the map changed. */
    reload(options) {
      const opt = options || {};
      const debug = opt.debug !== undefined ? opt.debug : this.debug;
      const uid = opt.uid != null ? opt.uid : this.uid;
      return this._fetchMenus(uid, debug, this.cacheKey(uid, debug)).then(() => {
        if (this._lastAppliedChanged) this._emitChanged("reload");
        return this.tree;
      });
    }

    getAll() {
      const menus = this._state ? this._state.menus : this.menus;
      return Object.values(menus || {}).filter((menu) => menu && menu.id !== "root");
    }

    getApps() {
      return new MenuTree(this._state ? this._state.menus : this.menus).apps;
    }

    getCurrentApp() {
      const active = this._state ? this._state.currentAppId : this._currentApp;
      if (active == null) return null;
      return this.getApps().find((app) => String(app.id) === String(active)) || null;
    }

    /** Cached childrenTree projection, invalidated when menus change. */
    getMenuAsTree() {
      if (!this._childrenTree) this._childrenTree = this.tree;
      return this._childrenTree;
    }

    /** JWC-MENU-003: selectMenu uses actionID and dispatches through the action service. */
    selectMenu(menu, actionService) {
      if (!menu || !menu.actionID) return null;
      const action = MenuTree.actionOf(menu);
      const service = actionService || this.actionService || null;
      if (service && typeof service.doAction === "function")
        service.doAction(menu.actionID, {
          clearBreadcrumbs: true,
          onActionReady: () => this.setCurrentMenu(menu)
        });
      return action;
    }

    /** JWC-MENU-003: setCurrentMenu uses appID, persists menu_id and emits on app change. */
    setCurrentMenu(menu, options) {
      const app = this.tree.setCurrentMenu(menu);
      if (!app) return null;
      const appId = app.appID !== undefined && app.appID !== false && app.appID !== null
        ? app.appID : app.id;
      const previous = this._currentApp;
      this._currentApp = appId;
      if (this._state) this._state.currentAppId = appId;
      if (this.sessionStorage && typeof this.sessionStorage.setItem === "function")
        this.sessionStorage.setItem("menu_id", String(appId));
      if (previous !== appId) this._emitChanged("current_menu");
      return app;
    }
  }

  runtime.MenuTree = MenuTree;
  runtime.MenuService = MenuService;
export { MenuTree, MenuService };
