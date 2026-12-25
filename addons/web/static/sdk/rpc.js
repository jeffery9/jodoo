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
  /** OWCS WCR-ORM-003: network failure becomes ConnectionLostError. */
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
    const message = payload && payload.error ? payload.error : "HTTP " + status;
    if (status === 403 || /access|forbidden|denied/i.test(String(message)))
      return new JodooAccessError(message, status, payload);
    if (/invalid|validation|unknown|required/i.test(String(message)))
      return new JodooValidationError(message, status, payload);
    return new JodooError(message, status, payload);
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
        throw networkError(cause, url);
      }
      const payload = await response.json().catch(() => ({}));
      if (!response.ok || payload.error) throw parseError(response.status, payload);
      return payload.result !== undefined ? payload.result : payload;
    }

    session() { return this.request("/web/session", { uid: this.uid }); }
    setUid(uid) { this.uid = Number(uid) || 1; return this.request("/web/session", { action: "set_uid", uid: this.uid }, "POST"); }
    bootstrap() { return this.request("/web/bootstrap", { uid: this.uid }); }
    apps() { return this.request("/web/apps", { uid: this.uid }); }
    action(params) { return this.request("/web/action/load", Object.assign({ uid: this.uid }, params)); }
    runAction(params) {
      return this.request("/web/action/run", Object.assign({ uid: this.uid }, params), "POST");
    }
    loadViews(model, views) {
      return this.request("/web/dataset/load_views",
        { model: model, views: RPCClient.list(views), uid: this.uid });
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
      return this.request("/web/dataset/call_kw", {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: this.uid
      }, "POST");
    }
    rpc(model, method, args, kwargs) {
      return this.request("/jsonrpc", {
        jsonrpc: "2.0", method: "call",
        params: { model: model, method: method, args: args || [], kwargs: kwargs || {}, context: Object.assign({ uid: this.uid }, this.context) }
      }, "POST");
    }
    controller(method, path, body) {
      const verb = String(method || "GET").toUpperCase();
      const url = path + (path.includes("?") ? "&" : "?") + "uid=" + encodeURIComponent(this.uid);
      const options = { method: verb };
      if (body !== undefined && body !== null) {
        options.headers = { "Content-Type": "application/json" };
        options.body = JSON.stringify(body);
      }
      return fetch(url, options).then((r) => r.json().then((data) => {
        if (!r.ok || data.error) throw parseError(r.status, data);
        return data.result !== undefined ? data.result : data;
      })).catch((cause) => {
        if (cause instanceof JodooError || cause instanceof ConnectionLostError) throw cause;
        throw networkError(cause, url);
      });
    }
  }

  sdk.RPCClient = RPCClient;
  sdk.JodooError = JodooError;
  sdk.JodooAccessError = JodooAccessError;
  sdk.JodooValidationError = JodooValidationError;
  sdk.ConnectionLostError = ConnectionLostError;
})();
