(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  /** Action stack and handler admission rules; server actions are never executed. */
  class ActionManager {
    constructor(client) {
      this.client = client || null;
      this.bus = new sdk.EventBus();
      this.stack = [];
      this.dialogStack = [];
      this.handlers = new Map();
      this.dispatcher = null;
    }

    get currentAction() { return this.stack.length ? this.stack[this.stack.length - 1] : null; }
    get breadcrumbs() { return this.stack.map((a) => a.name || a.res_model || a.type); }

    registerActionHandler(type, handler) {
      if (typeof type !== "string" || !type || type === "ir.actions.server"
          || type.startsWith("__") || typeof handler !== "function")
        throw new Error("invalid action handler: " + type);
      this.handlers.set(type, handler);
      return this;
    }

    setDispatcher(fn) { this.dispatcher = typeof fn === "function" ? fn : null; return this; }

    async loadAction(params) {
      if (!this.client) throw new Error("No RPC client attached");
      return this.client.action(params);
    }

    async doAction(action) {
      if (!action || typeof action !== "object") return null;
      const handler = this.handlers.get(action.type);
      if (handler) {
        const result = await handler(action, this);
        if (result && typeof result === "object" && result !== action) return this.doAction(result);
        if (result === undefined || result === null) return null;
      }
      if (action.type === "ir.actions.server") {
        this.bus.emit("action:rejected", action);
        return null;
      }
      if (action.type === "ir.actions.act_window_close") { this.close(); return null; }
      const index = this.stack.length;
      this.stack.push(action);
      this.bus.emit("action:opened", { action: action, index: index });
      if (this.dispatcher) await this.dispatcher(action, index);
      return action;
    }

    close() {
      if (!this.stack.length) return null;
      const removed = this.stack.pop();
      this.bus.emit("action:closed", removed);
      if (this.dispatcher) this.dispatcher(null, this.stack.length - 1);
      return removed;
    }
  }

  sdk.ActionManager = ActionManager;
})();
