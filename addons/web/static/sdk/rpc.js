import { EventBus } from "./bus.js";

const sdk = { EventBus };

  class JodooError extends Error {
    constructor(message, status, data) {
      super(String(message || "RPC error"));
      this.name = "JodooError";
      this.status = status;
      this.data = data;
    }
  }
  class JodooAccessError extends JodooError {
    constructor(message, status, data) { super(message, status, data); this.name = "JodooAccessError"; }
  }
  class JodooValidationError extends JodooError {
    constructor(message, status, data) { super(message, status, data); this.name = "JodooValidationError"; }
  }
  /** OWS WCR-ORM-001: server error field becomes an RPCError with the Odoo shape. */
  class RPCError extends Error {
    constructor(error) {
      const raw = error && typeof error === "object" ? error : {};
      const data = raw.data && typeof raw.data === "object" ? raw.data : {};
      const message = raw.message !== undefined && raw.message !== null
        ? String(raw.message) : (typeof error === "string" ? error : "RPC error");
      super(message);
      this.name = "RPC_ERROR";
      this.code = raw.code !== undefined && raw.code !== null ? raw.code : null;
      this.data = data;
      this.exceptionName = data.name || null;
      this.subType = Array.isArray(data.arguments) && data.arguments.length
        ? String(data.arguments[0]) : null;
      const params = data.params && typeof data.params === "object" ? data.params : null;
      if (params && Object.prototype.hasOwnProperty.call(params, "model"))
        this.model = params.model;
    }
  }
  /** OWS WCR-ORM-001: network failure becomes ConnectionLostError. */
  class ConnectionLostError extends Error {
    constructor(message, url) {
      super(String(message || "Connection lost. Check your network or server."));
      this.name = "ConnectionLostError";
      this.url = url;
    }
  }
  /** OWS WCR-ORM-001: aborted RPC promise rejects with ConnectionAbortedError. */
  class ConnectionAbortedError extends Error {
    constructor(message, url) {
      super(String(message || "RPC request aborted."));
      this.name = "ConnectionAbortedError";
      this.url = url;
    }
  }
  /** OWS WCR-ORM-001: HTTP 413 becomes RequestEntityTooLargeError. */
  class RequestEntityTooLargeError extends Error {
    constructor(message, url) {
      super(String(message || "Request entity too large."));
      this.name = "RequestEntityTooLargeError";
      this.status = 413;
      this.url = url;
    }
  }

  function networkError(cause, url) {
    const message = cause && cause.message && !/failed to fetch/i.test(cause.message)
      ? cause.message : "Connection lost. Check your network or server.";
    return new ConnectionLostError(message, url);
  }

  function parseError(status, payload) {
    const raw = payload && payload.error;
    if (raw && typeof raw === "object" && !Array.isArray(raw)) {
      const error = new RPCError(raw);
      if (error.code === null) error.code = status;
      return error;
    }
    const message = raw ? String(raw) : "HTTP " + status;
    if (status === 403 || /access|forbidden|denied/i.test(message))
      return new JodooAccessError(message, status, payload);
    if (/invalid|validation|unknown|required/i.test(message))
      return new JodooValidationError(message, status, payload);
    return new JodooError(message, status, payload);
  }

  /** OWS WCR-ORM-002: every request outcome is broadcast on rpcBus. */
  const rpcBus = new EventBus();
  sdk.rpcBus = rpcBus;
  const router = sdk.router || { cache: undefined };
  sdk.router = router;

  /** OWS §13.4 JWC-ORM-001: mutating methods that invalidate cached view payloads. */
  const UPDATE_METHODS = ["unlink", "web_unlink", "create", "write", "web_save",
    "web_save_offline", "web_save_multi", "action_archive", "action_unarchive"];
  const VIEW_CACHE_MODELS = ["ir.ui.view", "ir.filters"];

  function serializeQuery(params) {
    const q = new URLSearchParams();
    for (const key of Object.keys(params || {})) {
      const value = params[key];
      if (value === undefined || value === null || value === "") continue;
      q.set(key, typeof value === "object" ? JSON.stringify(value) : String(value));
    }
    return q.toString();
  }

  /** JWC-VIEW-003: clear cached get_views payloads on view/filter mutations. */
  function isViewCacheMutation(payload) {
    if (!payload || payload.error || !payload.data) return false;
    const data = payload.data;
    const url = String(data.url || "");
    const params = data.params && typeof data.params === "object" ? data.params : {};
    let model = params.model;
    let method = params.method;
    const path = url.split("?")[0];
    const match = path.match(/^\/web\/dataset\/call_kw\/([^/]+)\/([^/]+)$/);
    if (match) {
      try { model = decodeURIComponent(match[1]); method = decodeURIComponent(match[2]); }
      catch (e) { return false; }
    } else if (path === "/web/dataset/call_kw") {
      model = params.model;
      method = params.method;
    } else if (path === "/jsonrpc" && params.params && typeof params.params === "object") {
      model = params.params.model;
      method = params.params.method;
    } else return false;
    return VIEW_CACHE_MODELS.includes(String(model)) && UPDATE_METHODS.includes(String(method));
  }

  function emitRequest(data, settings) {
    if (rpcBus) rpcBus.emit("RPC:REQUEST", { data: data, settings: settings });
  }

  function emitResponse(data, settings, outcome) {
    if (!rpcBus) return;
    rpcBus.emit("RPC:RESPONSE", Object.assign({ data: data, settings: settings }, outcome));
  }

  function broadcast(outcome) {
    emitResponse({ url: "", params: {} }, {}, outcome);
  }

  /** OWS WCR-ORM-001: RAM and IndexedDB RPC cache with maxAge and update policy. */
  class RPCCache {
    constructor(options) {
      const opt = options || {};
      this.storage = opt.storage === "indexedDB" || opt.storage === "disk" ? "indexedDB" : "ram";
      this.maxAge = Number.isFinite(opt.maxAge) ? opt.maxAge : 5 * 60 * 1000;
      this.update = opt.update === "always" ? "always" : "once";
      this._ram = new Map();
      this._dbName = opt.dbName || "webclient_rpc_cache";
      this._storeName = opt.store || "rpc";
      this._db = null;
      this._opening = null;
      this.namespace = opt.namespace == null ? "" : String(opt.namespace);
    }

    static key(url, params) {
      return String(url) + "|" + JSON.stringify(params || {});
    }

    key(url, params) {
      const base = RPCCache.key(url, params);
      return this.namespace ? this.namespace + "|" + base : base;
    }

    setNamespace(value) {
      this.namespace = value == null ? "" : String(value);
      return this;
    }

    async get(key) {
      const now = Date.now();
      if (this.storage !== "indexedDB") {
        const entry = this._ram.get(key);
        if (!entry) return undefined;
        if (now - entry.timestamp >= this.maxAge) {
          this._ram.delete(key);
          return undefined;
        }
        return entry.value;
      }
      const db = await this._open();
      if (!db) return undefined;
      return new Promise((resolve) => {
        try {
          const tx = db.transaction(this._storeName, "readonly");
          const req = tx.objectStore(this._storeName).get(key);
          req.onsuccess = () => {
            const entry = req.result;
            if (!entry || now - entry.timestamp >= this.maxAge) {
              if (entry) {
                try {
                  const del = db.transaction(this._storeName, "readwrite")
                    .objectStore(this._storeName).delete(key);
                  del.onerror = () => {};
                } catch (e) { /* ignore storage failures */ }
              }
              resolve(undefined);
            } else resolve(entry.value);
          };
          req.onerror = () => resolve(undefined);
        } catch (e) { resolve(undefined); }
      });
    }

    async set(key, value) {
      const entry = { value: value, timestamp: Date.now() };
      if (this.storage !== "indexedDB") {
        this._ram.set(key, entry);
        return;
      }
      const db = await this._open();
      if (!db) return;
      return new Promise((resolve) => {
        try {
          const tx = db.transaction(this._storeName, "readwrite");
          tx.objectStore(this._storeName).put(entry, key);
          tx.oncomplete = () => resolve();
          tx.onerror = () => resolve();
          tx.onabort = () => resolve();
        } catch (e) { resolve(); }
      });
    }

    async clear() {
      this._ram.clear();
      if (this.storage !== "indexedDB") return;
      const db = await this._open();
      if (!db) return;
      return new Promise((resolve) => {
        try {
          const tx = db.transaction(this._storeName, "readwrite");
          tx.objectStore(this._storeName).clear();
          tx.oncomplete = () => resolve();
          tx.onerror = () => resolve();
        } catch (e) { resolve(); }
      });
    }

    _open() {
      if (this._db) return Promise.resolve(this._db);
      if (this._opening) return this._opening;
      if (typeof indexedDB === "undefined" || !indexedDB) return Promise.resolve(null);
      this._opening = new Promise((resolve) => {
        try {
          const req = indexedDB.open(this._dbName, 1);
          req.onupgradeneeded = () => {
            const db = req.result;
            if (!db.objectStoreNames.contains(this._storeName))
              db.createObjectStore(this._storeName);
          };
          req.onsuccess = () => { this._db = req.result; resolve(this._db); };
          req.onerror = () => resolve(null);
          req.onblocked = () => resolve(null);
        } catch (e) { resolve(null); }
      });
      return this._opening;
    }
  }

  const ALLOWED_RPC_SETTINGS = ["cache", "silent", "xhr", "headers", "method"];

  function checkSettings(settings) {
    const clean = {};
    for (const key of Object.keys(settings || {})) {
      if (!ALLOWED_RPC_SETTINGS.includes(key))
        throw new Error("Unsupported RPC setting: " + key);
      clean[key] = settings[key];
    }
    if (clean.cache && clean.xhr)
      throw new Error("RPC settings cache and xhr are mutually exclusive");
    return clean;
  }

  function isRouterCacheDisabled() {
    const value = sdk.router && sdk.router.cache;
    return value === 0 || value === "" || value === "false" || value === false;
  }

  /** OWS WCR-ORM-001/002: Odoo rpc(url, params, settings) contract. */
  function rpc(url, params, settings) {
    let clean;
    try {
      clean = checkSettings(settings);
    } catch (error) {
      return Promise.reject(error);
    }
    const verb = String(clean.method || "POST").toUpperCase();
    if (verb !== "GET" && verb !== "POST")
      return Promise.reject(new Error("Unsupported RPC method: " + verb));
    const query = verb === "GET" ? serializeQuery(params) : "";
    const fullUrl = query ? String(url) + (String(url).includes("?") ? "&" : "?") + query : String(url);
    const data = { url: fullUrl,
      params: verb === "GET" ? {} : (params && typeof params === "object" ? params : {}) };
    emitRequest(data, clean);
    const cache = clean.cache && !isRouterCacheDisabled() && !rpc.offline && rpc.cache
      ? rpc.cache : null;
    const cacheKey = cache
      ? (typeof cache.key === "function" ? cache.key(data.url, data.params)
        : RPCCache.key(data.url, data.params)) : null;
    const updatePolicy = (clean.cache && typeof clean.cache === "object" && clean.cache.update)
      || (cache ? cache.update : "once");
    let settled = false;
    let finish;
    const cacheCallback = clean.cache && typeof clean.cache === "object"
      ? clean.cache.callback : null;
    const notifyCacheCallback = (value) => {
      if (typeof cacheCallback !== "function") return;
      try { cacheCallback(value); } catch (e) { /* cache callback is observational */ }
    };
    const promise = new Promise((resolve, reject) => {
      finish = (error, result) => {
        if (settled) return;
        settled = true;
        if (error) {
          if (error instanceof ConnectionLostError) rpc.offline = true;
          emitResponse(data, clean, { error: error });
          reject(error);
        } else {
          rpc.offline = false;
          if (cache) Promise.resolve(cache.set(cacheKey, result)).catch(() => {});
          notifyCacheCallback(result);
          emitResponse(data, clean, { result: result });
          resolve(result);
        }
      };
    });
    promise.abort = (rejectError) => {
      const error = rejectError instanceof Error ? rejectError
        : new ConnectionAbortedError(typeof rejectError === "string" ? rejectError : undefined, data.url);
      if (clean.xhr && typeof clean.xhr.abort === "function") {
        try { clean.xhr.abort(); } catch (e) { /* ignore */ }
      }
      finish(error);
    };
    if (cache && updatePolicy !== "always") {
      Promise.resolve(cache.get(cacheKey)).then((cached) => {
        if (settled) return;
        if (cached !== undefined) finish(null, cached);
        else dispatch();
      }).catch(() => { if (!settled) dispatch(); });
    } else {
      dispatch();
    }

    function dispatch() {
      if (settled) return;
      if (clean.xhr) return sendXhr();
      let response;
      const headers = verb === "GET"
        ? Object.assign({}, clean.headers || {})
        : Object.assign({ "Content-Type": "application/json" }, clean.headers || {});
      const options = verb === "GET"
        ? { method: "GET", headers: headers }
        : { method: "POST", headers: headers, body: JSON.stringify(data.params) };
      Promise.resolve().then(() => fetch(data.url, options)).then((res) => {
        response = res;
        if (response.status === 413)
          throw new RequestEntityTooLargeError(undefined, data.url);
        if (response.status === 502)
          throw new ConnectionLostError(undefined, data.url);
        return response.json();
      }).then((payload) => {
        if (settled) return;
        if (!response.ok || payload && payload.error) {
          finish(parseError(response.status, payload));
          return;
        }
        finish(null, payload && payload.result !== undefined ? payload.result : payload);
      }).catch((cause) => {
        if (settled) return;
        finish(cause instanceof RequestEntityTooLargeError || cause instanceof ConnectionLostError
          ? cause : (cause instanceof RPCError ? cause : networkError(cause, data.url)));
      });
    }

    function sendXhr() {
      const xhr = clean.xhr;
      try {
        xhr.open(verb, data.url, true);
        if (verb === "POST") xhr.setRequestHeader("Content-Type", "application/json");
        for (const key of Object.keys(clean.headers || {}))
          xhr.setRequestHeader(key, clean.headers[key]);
        xhr.onload = () => {
          if (settled) return;
          if (xhr.status === 413)
            return finish(new RequestEntityTooLargeError(undefined, data.url));
          if (xhr.status === 502)
            return finish(new ConnectionLostError(undefined, data.url));
          let payload;
          try { payload = JSON.parse(xhr.responseText); }
          catch (cause) { return finish(new ConnectionLostError(undefined, data.url)); }
          if (xhr.status < 200 || xhr.status >= 300 || payload && payload.error)
            return finish(parseError(xhr.status, payload));
          return finish(null, payload && payload.result !== undefined ? payload.result : payload);
        };
        xhr.onerror = () => finish(networkError(null, data.url));
        xhr.onabort = () => {};
        xhr.send(verb === "GET" ? null : JSON.stringify(data.params));
      } catch (cause) {
        finish(networkError(cause, data.url));
      }
    }
    return promise;
  }
  rpc.offline = false;
  rpc.cache = new RPCCache();
  rpc.setCache = function setCache(cache) {
    rpc.cache = cache || null;
    return rpc.cache;
  };
  if (rpcBus) {
    rpcBus.on("CLEAR-CACHES", () => {
      if (rpc.cache) Promise.resolve(rpc.cache.clear()).catch(() => {});
    });
    rpcBus.on("RPC:RESPONSE", (payload) => {
      if (isViewCacheMutation(payload) && rpc.cache)
        Promise.resolve(rpc.cache.clear()).catch(() => {});
    });
  }

  class RPCClient {
    constructor(options) {
      const opt = options || {};
      this.endpoint = String(opt.endpoint || "").replace(/\/$/, "");
      this.uid = opt.uid || 1;
      this.context = opt.context || {};
    }

    static query(params) { return serializeQuery(params); }

    static list(value) { return Array.isArray(value) ? value.join(",") : value; }

    async request(path, params, method, settings) {
      const verb = String(method || "GET").toUpperCase();
      const clean = path.startsWith("/") ? path : "/" + path;
      let url = this.endpoint + clean, options;
      if (settings && Object.keys(settings).length) {
        if (verb === "GET") {
          const query = RPCClient.query(params);
          if (query) url += "?" + query;
        }
        const payload = verb === "GET" ? {}
          : Object.assign({}, params || {}, { uid: this.uid });
        return rpc(url, payload, Object.assign({}, settings, { method: verb }));
      }
      if (verb === "GET") {
        const query = RPCClient.query(params);
        if (query) url += "?" + query;
        options = { method: "GET" };
      } else {
        options = {
          method: verb,
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(Object.assign({}, params || {}, { uid: this.uid }))
        };
      }
      const data = { url: url, params: params || {} };
      emitRequest(data, {});
      let response;
      try {
        response = await fetch(url, options);
      } catch (cause) {
        const error = networkError(cause, url);
        emitResponse(data, {}, { error: error });
        throw error;
      }
      const payload = await response.json().catch(() => ({}));
      if (!response.ok || payload.error) {
        const error = parseError(response.status, payload);
        emitResponse(data, {}, { error: error });
        throw error;
      }
      const result = payload.result !== undefined ? payload.result : payload;
      emitResponse(data, {}, { result: result });
      return result;
    }

    session() { return this.request("/web/session", { uid: this.uid }); }
    getSessionInfo() { return this.request("/web/session/get_session_info", { uid: this.uid }); }
    switchCompany(companyId) {
      return this.request("/web/session/switch_company", {
        uid: this.uid, company_id: Number(companyId)
      }, "POST");
    }
    versionInfo() { return this.request("/web/webclient/version_info", {}); }
    bootstrap() { return this.request("/web/bootstrap", { uid: this.uid }); }
    apps() { return this.request("/web/apps", { uid: this.uid }); }
    loadMenus(debug) {
      const params = { uid: this.uid };
      if (debug) params.debug = debug;
      return this.request("/web/webclient/load_menus", params);
    }
    action(params, settings) {
      return this.request("/web/action/load",
        Object.assign({ uid: this.uid }, params), "GET", settings);
    }
    runAction(params) {
      return this.request("/web/action/run", Object.assign({ uid: this.uid }, params), "POST");
    }
    loadViews(model, views, options, settings) {
      const params = { model: model, views: RPCClient.list(views), uid: this.uid };
      const opt = options || {};
      for (const key of ["toolbar", "load_filters", "action_id", "embedded_action_id",
        "embedded_parent_res_id", "mobile", "debug", "view_id"])
        if (opt[key] !== undefined && opt[key] !== null && opt[key] !== "")
          params[key] = opt[key];
      const cache = settings === undefined ? { cache: { type: "disk" } } : settings;
      return this.request("/web/dataset/load_views", params, "GET", cache);
    }
    searchRead(model, domain, fields, sort, limit, offset) {
      return this.request("/web/dataset/search_read", {
        model: model, domain: domain || [], fields: RPCClient.list(fields), sort: sort,
        limit: limit, offset: offset, uid: this.uid
      });
    }
    readGroup(model, groupby, domain, aggregates) {
      return this.request("/web/dataset/read_group", {
        model: model, groupby: RPCClient.list(groupby || []),
        domain: domain || [], aggregates: RPCClient.list(aggregates || []), uid: this.uid
      });
    }
    callKw(model, method, args, kwargs, settings) {
      const m = encodeURIComponent(String(model || ""));
      const name = encodeURIComponent(String(method || ""));
      return this.request("/web/dataset/call_kw/" + m + "/" + name, {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: this.uid
      }, "POST", settings);
    }
    callButton(model, method, args, kwargs) {
      const m = encodeURIComponent(String(model || ""));
      const name = encodeURIComponent(String(method || ""));
      return this.request("/web/dataset/call_button/" + m + "/" + name, {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: this.uid
      }, "POST");
    }
    rpc(model, method, args, kwargs) {
      return this.request("/jsonrpc", {
        jsonrpc: "2.0", method: "call",
        params: { model: model, method: method, args: args || [], kwargs: kwargs || {}, context: Object.assign({ uid: this.uid }, this.context) }
      }, "POST");
    }
    async controller(method, path, body) {
      const verb = String(method || "GET").toUpperCase();
      const url = path + (path.includes("?") ? "&" : "?") + "uid=" + encodeURIComponent(this.uid);
      const options = { method: verb };
      if (body !== undefined && body !== null) {
        options.headers = { "Content-Type": "application/json" };
        options.body = JSON.stringify(body);
      }
      let response;
      try {
        response = await fetch(url, options);
      } catch (cause) {
        const error = networkError(cause, url);
        broadcast({ error: error });
        throw error;
      }
      const data = await response.json().catch(() => ({}));
      if (!response.ok || data.error) {
        const error = parseError(response.status, data);
        broadcast({ error: error });
        throw error;
      }
      const result = data.result !== undefined ? data.result : data;
      broadcast({ result: result });
      return result;
    }
  }

  sdk.UPDATE_METHODS = UPDATE_METHODS;
  sdk.RPCClient = RPCClient;
  sdk.rpc = rpc;
  sdk.RPCCache = RPCCache;
  sdk.RPCError = RPCError;
  sdk.JodooError = JodooError;
  sdk.JodooAccessError = JodooAccessError;
  sdk.JodooValidationError = JodooValidationError;
  sdk.ConnectionLostError = ConnectionLostError;
  sdk.ConnectionAbortedError = ConnectionAbortedError;
  sdk.RequestEntityTooLargeError = RequestEntityTooLargeError;

export { rpcBus, router, UPDATE_METHODS, RPCClient, rpc, RPCCache, RPCError, JodooError,
  JodooAccessError, JodooValidationError, ConnectionLostError,
  ConnectionAbortedError, RequestEntityTooLargeError };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
