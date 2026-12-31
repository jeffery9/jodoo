const sdk = {};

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

  /** Odoo-style realtime bus: WebSocket with /longpolling/poll fallback. */
  class RealtimeBus {
    constructor(options) {
      const opts = options || {};
      this.uid = opts.uid || 1;
      this.channels = (opts.channels || []).map((c) => this.channel(c));
      this.busPort = opts.busPort || 0;
      this.eventBus = opts.eventBus || null;
      this.pollPath = opts.pollPath || "/longpolling/poll";
      this.last = opts.last || 0;
      this.mode = "idle";
      this.stopped = false;
      this.once = !!opts.once;
      this.onNotification = opts.onNotification || null;
      this.wsFactory = opts.wsFactory || null;
      this.fetch = opts.fetch || ((url, init) => fetch(url, init));
      this.socket = null;
    }

    channel(name) { return typeof name === "string" ? name : JSON.stringify(name); }

    subscribe(channel) {
      const canon = this.channel(channel);
      if (!this.channels.includes(canon)) this.channels.push(canon);
      if (this.socket) this.send({ event: "subscribe", channels: [canon] });
    }

    unsubscribe(channel) {
      const canon = this.channel(channel);
      this.channels = this.channels.filter((c) => c !== canon);
      if (this.socket) this.send({ event: "unsubscribe", channels: [canon] });
    }

    send(payload) {
      if (!this.socket) return;
      try { this.socket.send(JSON.stringify(payload)); } catch (_) { /* closed */ }
    }

    connect() {
      if (this.busPort > 0 && this.wsFactory) return this.connectWebSocket();
      return this.startPolling();
    }

    connectWebSocket() {
      const loc = typeof window !== "undefined" && window.location
        ? window.location : { protocol: "http:", hostname: "127.0.0.1" };
      const proto = loc.protocol === "https:" ? "wss:" : "ws:";
      const url = `${proto}//${loc.hostname}:${this.busPort}/websocket`;
      let socket;
      try { socket = this.wsFactory(url); }
      catch (_) { return this.startPolling(); }
      if (!socket) return this.startPolling();
      this.socket = socket;
      this.mode = "websocket";
      const onOpen = () => this.send({ event: "subscribe", channels: this.channels });
      const onMessage = (event) => this.receive(event);
      const onClose = () => {
        this.socket = null;
        if (!this.stopped) this.startPolling();
      };
      if ("addEventListener" in socket) {
        socket.addEventListener("open", onOpen);
        socket.addEventListener("message", onMessage);
        socket.addEventListener("close", onClose);
      } else {
        socket.onopen = onOpen;
        socket.onmessage = onMessage;
        socket.onclose = onClose;
      }
      return Promise.resolve(socket);
    }

    receive(event) {
      let msg;
      try { msg = JSON.parse(String(event.data)); } catch (_) { return; }
      if (msg.event === "message" && msg.message) this.deliver(msg.message);
    }

    deliver(message) {
      const id = Number(message.id);
      if (Number.isFinite(id) && id > this.last) this.last = id;
      if (this.eventBus) this.eventBus.emit("realtime", message);
      if (this.onNotification) {
        let payload = message.message;
        try { payload = JSON.parse(payload); } catch (_) { /* plain text */ }
        this.onNotification(payload, message);
      }
    }

    async startPolling() {
      this.mode = "polling";
      while (!this.stopped) {
        try {
          const res = await this.fetch(this.pollPath, {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
              params: { channels: this.channels, last: this.last, timeout: 10 }
            })
          });
          if (res.status === 404) { this.stopped = true; break; }
          if (!res.ok) throw new Error("poll failed: " + res.status);
          const body = await res.json();
          for (const message of (Array.isArray(body.result) ? body.result : [])) this.deliver(message);
        } catch (_) {
          if (this.stopped || this.once) break;
          await new Promise((resolve) => setTimeout(resolve, 1000));
        }
        if (this.once) break;
      }
    }

    stop() {
      this.stopped = true;
      if (this.socket) {
        try { this.socket.close(); } catch (_) { /* already closed */ }
        this.socket = null;
      }
    }
  }

  sdk.RealtimeBus = RealtimeBus;

export { EventBus, RealtimeBus };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
