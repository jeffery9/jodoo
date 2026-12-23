(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  let defaultStorage = null;

  /** Holds the caller identity and broadcasts uid changes to the shell. */
  class SessionManager {
    constructor(client, bus, options) {
      const opts = options || {};
      this.client = client;
      this.bus = bus || new sdk.EventBus();
      this.storage = "storage" in opts ? opts.storage : defaultStorage;
      this.uid = Number(client && client.uid) || 1;
      this.name = null;
      this.companyId = null;
      this.generation = 0;
      this.userContext = {};
    }

    context(extra) { return Object.assign({ uid: this.uid }, this.userContext, extra || {}); }

    async load() {
      const data = await this.client.session();
      this.uid = Number(data.uid) || this.uid;
      this.name = data.name || null;
      this.companyId = data.company_id || null;
      this.generation = Number(data.generation) || 0;
      this.userContext = data.user_context || {};
      this.bus.emit("session:loaded", this);
      return this;
    }

    async setUid(uid) {
      const next = Number(uid) || 1;
      await this.client.setUid(next);
      this.uid = next;
      this.client.uid = next;
      try {
        if (this.storage) this.storage.setItem("jodoo_uid", String(next));
      } catch (e) { /* storage may be unavailable */ }
      this.bus.emit("session:changed", this);
      return this;
    }

    /** Runtime injects browser localStorage; SDK never accesses the global directly. */
    static setStorage(storage) {
      defaultStorage = storage === undefined ? null : storage;
      return SessionManager;
    }
  }

  sdk.SessionManager = SessionManager;
})();
