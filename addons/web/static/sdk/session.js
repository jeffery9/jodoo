(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  /** Holds the caller identity and broadcasts uid changes to the shell. */
  class SessionManager {
    constructor(client, bus) {
      this.client = client;
      this.bus = bus || new sdk.EventBus();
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
      try { localStorage.setItem("jodoo_uid", String(next)); } catch (e) { /* storage may be unavailable */ }
      this.bus.emit("session:changed", this);
      return this;
    }
  }

  sdk.SessionManager = SessionManager;
})();
