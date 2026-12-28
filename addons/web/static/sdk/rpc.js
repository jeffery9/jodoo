(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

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
    }
  }
  /** OWS WCR-ORM-003: network failure becomes ConnectionLostError. */
  class ConnectionLostError extends Error {
    constructor(message, url) {
      super(String(message || "Connection lost. Check your network or server."));
      this.name = "ConnectionLostError";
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
  const rpcBus = sdk.EventBus ? new sdk.EventBus() : null;
  sdk.rpcBus = rpcBus;

  function broadcast(outcome) {
    if (!rpcBus) return;
    rpcBus.emit("RPC:RESPONSE", outcome);
  }

  class RPCClient {
    constructor(options) {
      const opt = options || {};
      this.endpoint = String(opt.endpoint || "").replace(/\/$/, "");
      this.uid = opt.uid || 1;
      this.context = opt.context || {};
    }

    static query(params) {
      const q = new URLSearchParams();
      for (const key of Object.keys(params || {})) {
        const value = params[key];
        if (value === undefined || value === null || value === "") continue;
        q.set(key, typeof value === "object" ? JSON.stringify(value) : String(value));
      }
      return q.toString();
    }

    static list(value) { return Array.isArray(value) ? value.join(",") : value; }

    async request(path, params, method) {
      const verb = String(method || "GET").toUpperCase();
      const clean = path.startsWith("/") ? path : "/" + path;
      let url = this.endpoint + clean, options;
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
      let response;
      try {
        response = await fetch(url, options);
      } catch (cause) {
        const error = networkError(cause, url);
        broadcast({ error: error });
        throw error;
      }
      const payload = await response.json().catch(() => ({}));
      if (!response.ok || payload.error) {
        const error = parseError(response.status, payload);
        broadcast({ error: error });
        throw error;
      }
      const result = payload.result !== undefined ? payload.result : payload;
      broadcast({ result: result });
      return result;
    }

    session() { return this.request("/web/session", { uid: this.uid }); }
    getSessionInfo() { return this.request("/web/session/get_session_info", { uid: this.uid }); }
    versionInfo() { return this.request("/web/webclient/version_info", {}); }
    setUid(uid) { this.uid = Number(uid) || 1; return this.request("/web/session", { action: "set_uid", uid: this.uid }, "POST"); }
    bootstrap() { return this.request("/web/bootstrap", { uid: this.uid }); }
    apps() { return this.request("/web/apps", { uid: this.uid }); }
    loadMenus(debug) {
      const params = { uid: this.uid };
      if (debug) params.debug = debug;
      return this.request("/web/webclient/load_menus", params);
    }
    action(params) { return this.request("/web/action/load", Object.assign({ uid: this.uid }, params)); }
    runAction(params) {
      return this.request("/web/action/run", Object.assign({ uid: this.uid }, params), "POST");
    }
    loadViews(model, views, options) {
      const params = { model: model, views: RPCClient.list(views), uid: this.uid };
      const opt = options || {};
      for (const key of ["toolbar", "load_filters", "action_id", "embedded_action_id",
        "embedded_parent_res_id", "mobile", "debug"])
        if (opt[key] !== undefined && opt[key] !== null && opt[key] !== "")
          params[key] = opt[key];
      return this.request("/web/dataset/load_views", params);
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
    callKw(model, method, args, kwargs) {
      const m = encodeURIComponent(String(model || ""));
      const name = encodeURIComponent(String(method || ""));
      return this.request("/web/dataset/call_kw/" + m + "/" + name, {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: this.uid
      }, "POST");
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

  sdk.RPCClient = RPCClient;
  sdk.RPCError = RPCError;
  sdk.JodooError = JodooError;
  sdk.JodooAccessError = JodooAccessError;
  sdk.JodooValidationError = JodooValidationError;
  sdk.ConnectionLostError = ConnectionLostError;
})();
