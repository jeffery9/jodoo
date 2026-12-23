(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  /** Closed, dependency-free event bus for decoupled shell and SDK notifications. */
  class EventBus {
    constructor() { this.handlers = Object.create(null); }

    on(type, handler) {
      if (typeof type !== "string" || typeof handler !== "function")
        throw new Error("invalid event subscription");
      (this.handlers[type] || (this.handlers[type] = [])).push({ handler: handler, once: false });
      return () => this.off(type, handler);
    }

    once(type, handler) {
      if (typeof type !== "string" || typeof handler !== "function")
        throw new Error("invalid event subscription");
      (this.handlers[type] || (this.handlers[type] = [])).push({ handler: handler, once: true });
      return () => this.off(type, handler);
    }

    off(type, handler) {
      const list = this.handlers[type];
      if (!list) return;
      this.handlers[type] = list.filter((entry) => entry.handler !== handler);
    }

    emit(type, payload) {
      const list = (this.handlers[type] || []).slice();
      for (const entry of list) {
        if (entry.once) this.off(type, entry.handler);
        entry.handler(payload);
      }
      return list.length;
    }

    clear() { this.handlers = Object.create(null); }
  }

  sdk.EventBus = EventBus;
})();
