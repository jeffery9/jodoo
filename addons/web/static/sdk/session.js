import { EventBus } from "./bus.js";
import { rpcBus, ConnectionLostError } from "./rpc.js";

const sdk = { EventBus, rpcBus, ConnectionLostError };

  let defaultStorage = null;

  /** JWC-DATA-002: derive Odoo version info and documentation URLs from server_version_info. */
  const versionInfo = {
    isEnterprise(info) {
      const list = Array.isArray(info) ? info : (info && info.server_version_info);
      return Array.isArray(list) && list.length > 0 && list[list.length - 1] === "e";
    },
    derive(payload) {
      const p = payload && typeof payload === "object" ? payload : {};
      const list = Array.isArray(p.server_version_info) ? p.server_version_info.slice() : [];
      return {
        db: p.db || null,
        server_version: p.server_version || null,
        server_version_info: list,
        isEnterprise: versionInfo.isEnterprise(list)
      };
    },
    /** Equivalent of Odoo urls.js documentation URL selection. */
    documentationUrl(kind, info, language) {
      const payload = info && typeof info === "object" ? info : {};
      const list = Array.isArray(payload.server_version_info) ? payload.server_version_info : [];
      const rawVersion = String(payload.server_version || (list.length ? list[0] : "1.0") || "1.0");
      const serie = list.includes("final")
        ? (String(list[0]) + "." + String(list[1])).replace(/~/g, "-") : "master";
      const lang = String(language || "en").toLowerCase().startsWith("fr") ? "fr" : "en";
      const base = "https:" + "//www.odoo.com/documentation/";
      const docs = {
        documentation: base + serie + "/" + lang + "/" + (kind || "user"),
        support: base + serie + "/support"
      };
      return docs[kind] || docs.documentation;
    }
  };
  sdk.versionInfo = versionInfo;

  /** Holds the caller identity and broadcasts uid changes to the shell. */
  class SessionManager {
    constructor(client, bus, options) {
      const opts = options || {};
      this.client = client;
      this.bus = bus || new sdk.EventBus();
      this.storage = "storage" in opts ? opts.storage : defaultStorage;
      this.uid = Number(client && client.uid) || 1;
      this.name = null;
      this.username = null;
      this.companyId = null;
      this.generation = 0;
      this.userContext = {};
      this.db = null;
      this.serverVersion = null;
      this.serverVersionInfo = [];
      this.serverSerie = null;
      this.isSystem = false;
      this.isAdmin = false;
      this.isPublic = false;
      this.isInternalUser = false;
      this.isRegularUser = false;
      this.partnerId = null;
      this.partnerDisplayName = null;
      this.partnerWriteDate = null;
      this.registryHash = null;
      this.quickLogin = false;
      this.deviceSalt = null;
      this.supportUrl = null;
      this.webBaseUrl = null;
      this.testMode = false;
      this.profileSession = null;
      this.profileCollectors = {};
      this.profileParams = {};
      this.translationHash = null;
      this.showEffect = false;
      this.activeIdsLimit = 20000;
      this.maxFileUploadSize = null;
      this.homeActionId = null;
      this.viewInfo = {};
      this.groups = {};
      this.currencies = {};
      this.userSettings = {};
      this.bundleParams = {};
      this.userCompanies = null;
      this.odooInfo = null;
      this.offline = false;
      this.raw = null;
      this._versionSignature = null;
      this._seededGroups = new Map();
      this._groupCache = new Map();
      this._accessCache = new Map();
      const rpcBus = sdk.rpcBus;
      if (rpcBus && typeof rpcBus.on === "function" && !opts.detached) {
        this._offRpc = rpcBus.on("RPC:RESPONSE", (payload) => {
          const offline = !!(payload && payload.error instanceof sdk.ConnectionLostError);
          if (offline !== this.offline) {
            this.offline = offline;
            this.bus.emit("session:connection", offline);
          }
        });
      }
    }

    context(extra) { return Object.assign({ uid: this.uid }, this.userContext, extra || {}); }

    _readStorage(key) {
      try {
        if (!this.storage || typeof this.storage.getItem !== "function") return null;
        const raw = this.storage.getItem(key);
        return raw ? JSON.parse(raw) : null;
      } catch (e) { return null; }
    }

    _writeStorage(key, value) {
      try {
        if (this.storage && typeof this.storage.setItem === "function")
          this.storage.setItem(key, JSON.stringify(value));
      } catch (e) { /* storage may be unavailable or full */ }
    }

    _seedGroups(groups) {
      const seeded = new Map();
      if (this.isInternalUser) seeded.set("base.group_user", true);
      if (this.isRegularUser) seeded.set("base.group_user_regular", true);
      if (this.isSystem) seeded.set("base.group_system", true);
      if (this.isAdmin) seeded.set("base.group_erp_manager", true);
      if (this.isPublic) seeded.set("base.group_public", true);
      const source = groups && typeof groups === "object" ? groups : this.groups;
      for (const key of Object.keys(source || {}))
        seeded.set(key, source[key] === true || source[key] === 1 || source[key] === "true");
      this._seededGroups = seeded;
    }

    applyInfo(data, version) {
      const info = data && typeof data === "object" ? data : {};
      const user = info.user && typeof info.user === "object" ? info.user : {};
      this.raw = info;
      if (info.uid !== undefined) {
        this.uid = Number(info.uid) || this.uid;
        if (this.client) this.client.uid = this.uid;
      }
      if (info.name !== undefined || user.name !== undefined)
        this.name = info.name || user.name || this.name;
      if (info.username !== undefined || info.login !== undefined || user.login !== undefined)
        this.username = info.username || info.login || user.login || this.username;
      if (info.company_id !== undefined || user.company_id !== undefined)
        this.companyId = info.company_id || user.company_id || this.companyId;
      if (info.generation !== undefined) this.generation = Number(info.generation) || this.generation;
      if (info.user_context !== undefined || info.context !== undefined)
        this.userContext = info.user_context || info.context || {};
      if (info.db !== undefined) this.db = info.db;
      if (info.is_system !== undefined) this.isSystem = info.is_system === true;
      if (info.is_admin !== undefined) this.isAdmin = info.is_admin === true;
      if (info.is_public !== undefined) this.isPublic = info.is_public === true;
      if (info.is_internal_user !== undefined) this.isInternalUser = info.is_internal_user === true;
      if (info.is_regular_user !== undefined) this.isRegularUser = info.is_regular_user === true;
      if (info.partner_id !== undefined) this.partnerId = info.partner_id;
      if (info.partner_display_name !== undefined) this.partnerDisplayName = info.partner_display_name;
      if (info.partner_write_date !== undefined) this.partnerWriteDate = info.partner_write_date;
      if (info.registry_hash !== undefined) this.registryHash = info.registry_hash;
      if (info.quick_login !== undefined) this.quickLogin = info.quick_login === true;
      if (info.device_salt !== undefined) this.deviceSalt = info.device_salt;
      if (info.support_url !== undefined) this.supportUrl = info.support_url;
      if (info["web.base.url"] !== undefined) this.webBaseUrl = info["web.base.url"];
      if (info.test_mode !== undefined) this.testMode = info.test_mode === true;
      if (info.profile_session !== undefined) this.profileSession = info.profile_session;
      if (info.profile_collectors !== undefined)
        this.profileCollectors = info.profile_collectors && typeof info.profile_collectors === "object"
          ? info.profile_collectors : {};
      if (info.profile_params !== undefined)
        this.profileParams = info.profile_params && typeof info.profile_params === "object"
          ? info.profile_params : {};
      if (info.translation_hash !== undefined) this.translationHash = info.translation_hash;
      if (info.show_effect !== undefined) this.showEffect = info.show_effect === true;
      if (info.active_ids_limit !== undefined)
        this.activeIdsLimit = Number(info.active_ids_limit) || 20000;
      if (info.max_file_upload_size !== undefined)
        this.maxFileUploadSize = info.max_file_upload_size === null ? null : Number(info.max_file_upload_size);
      if (info.home_action_id !== undefined) this.homeActionId = info.home_action_id;
      if (info.view_info !== undefined) this.viewInfo = info.view_info && typeof info.view_info === "object" ? info.view_info : {};
      if (info.groups !== undefined) this.groups = info.groups && typeof info.groups === "object" ? Object.assign({}, info.groups) : {};
      if (info.currencies !== undefined) this.currencies = info.currencies && typeof info.currencies === "object" ? info.currencies : {};
      if (info.user_settings !== undefined) this.userSettings = info.user_settings && typeof info.user_settings === "object" ? info.user_settings : {};
      if (info.bundle_params !== undefined) this.bundleParams = info.bundle_params && typeof info.bundle_params === "object" ? info.bundle_params : {};
      if (info.user_companies !== undefined) this.userCompanies = info.user_companies && typeof info.user_companies === "object" ? info.user_companies : null;
      if (info.server_version !== undefined || (version && version.server_version !== undefined))
        this.serverVersion = info.server_version || (version && version.server_version) || this.serverVersion;
      if (Array.isArray(info.server_version_info) || (version && Array.isArray(version.server_version_info)))
        this.serverVersionInfo = (Array.isArray(info.server_version_info)
          ? info.server_version_info : version.server_version_info).slice();
      if (info.server_serie !== undefined || (version && version.server_serie !== undefined))
        this.serverSerie = info.server_serie || (version && version.server_serie) || this.serverSerie;
      this.odooInfo = versionInfo.derive({
        db: this.db,
        server_version: this.serverVersion,
        server_version_info: this.serverVersionInfo
      });
      this._versionSignature = JSON.stringify([this.serverVersion, this.serverVersionInfo, this.serverSerie]);
      this._seedGroups(info.groups);
      return this;
    }

    async load() {
      const data = typeof this.client.getSessionInfo === "function"
        ? await this.client.getSessionInfo() : await this.client.session();
      this.applyInfo(data);
      this.bus.emit("session:loaded", this);
      return this;
    }

    /** JWC-ORM-004: disk-cached call_kw res.users.has_group with callback, seeded from session flags. */
    hasGroup(group) {
      const name = String(group || "");
      if (!name || !this.uid) return false;
      if (this._seededGroups.has(name)) return !!this._seededGroups.get(name);
      if (this._groupCache.has(name)) return this._groupCache.get(name);
      if (!this.client || typeof this.client.callKw !== "function") return false;
      let pending;
      try {
        pending = Promise.resolve(this.client.callKw("res.users", "has_group",
          [this.uid, name], { context: this.context() }, {
            cache: { type: "disk", callback: (value) => { this._groupCache.set(name, !!value); } }
          }))
          .then((value) => {
            const ok = !!value;
            this._groupCache.set(name, ok);
            return ok;
          })
          .catch(() => false);
      } catch (e) { pending = Promise.resolve(false); }
      this._groupCache.set(name, pending);
      return pending;
    }

    /** JWC-ORM-004: in-memory only call_kw model.has_access keyed by [model, operation, ids]. */
    hasAccess(model, ids, operation) {
      const list = Array.isArray(ids) ? ids.slice() : (ids === undefined || ids === null ? [] : [ids]);
      const key = JSON.stringify([String(model || ""), String(operation || "read"), list]);
      if (this._accessCache.has(key)) return this._accessCache.get(key);
      if (!this.client || typeof this.client.callKw !== "function") return Promise.resolve(false);
      let pending;
      try {
        pending = Promise.resolve(this.client.callKw(String(model || ""), "has_access",
          [list, String(operation || "read")], { context: this.context() }))
          .then((value) => {
            const ok = !!value;
            this._accessCache.set(key, ok);
            return ok;
          })
          .catch(() => false);
      } catch (e) { pending = Promise.resolve(false); }
      this._accessCache.set(key, pending);
      return pending;
    }

    /** JWC-DATA-002: offline reachability ping using /web/webclient/version_info. */
    async pingVersion() {
      if (!this.client || typeof this.client.versionInfo !== "function") return false;
      try {
        await this.client.versionInfo();
        if (this.offline) {
          this.offline = false;
          this.bus.emit("session:connection", false);
        }
        return true;
      } catch (error) {
        if (error instanceof sdk.ConnectionLostError) this.offline = true;
        return false;
      }
    }

    /** JWC-DATA-002: called after a home action; true when the server restarted. */
    async pollVersion() {
      if (!this.client || typeof this.client.versionInfo !== "function") return false;
      const info = await this.client.versionInfo();
      const signature = JSON.stringify([
        info && info.server_version, info && info.server_version_info, info && info.server_serie
      ]);
      if (this._versionSignature === null) {
        this._versionSignature = signature;
        return false;
      }
      if (signature !== this._versionSignature) {
        this.bus.emit("session:server-restarted", info);
        return true;
      }
      return false;
    }

    /** Runtime injects browser localStorage; SDK never accesses the global directly. */
    static setStorage(storage) {
      defaultStorage = storage === undefined ? null : storage;
      return SessionManager;
    }
  }

  sdk.SessionManager = SessionManager;

export { versionInfo, SessionManager };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
