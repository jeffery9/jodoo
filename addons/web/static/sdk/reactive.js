const sdk = {};

  /**
   * DOM-free reactive core: dependency tracking, effects, computed values and
   * batching. Keys are per-target property descriptors so effects unsubscribe
   * automatically on every re-run and on disposal.
   */
  let active = null;
  let batchDepth = 0;
  let flushQueued = false;
  let errorHandler = null;
  const queue = new Set();
  const RAW_TO_PROXY = new WeakMap();
  const PROXY_TO_RAW = new WeakMap();
  const MAX_RUNS = 100;
  const MAX_FLUSH_ROUNDS = 16;

  function reportError(error, info) {
    const details = Object.assign({ code: "effect-error", label: "effect" }, info || {});
    if (typeof errorHandler === "function") {
      try {
        errorHandler(error, details);
        return;
      } catch (handlerError) {
        error = handlerError;
        details.code = "error-handler-failed";
      }
    }
    if (typeof console !== "undefined" && console && typeof console.error === "function")
      console.error("[jodoo] reactive " + details.code + " (" + details.label + ")", error);
  }

  function setErrorHandler(fn) {
    errorHandler = typeof fn === "function" ? fn : null;
    return errorHandler;
  }

  function key(prop) { return { prop: prop, effects: new Set() }; }

  function track(k) {
    if (!active) return;
    active.deps.add(k);
    k.effects.add(active);
  }

  function trigger(k) {
    for (const entry of Array.from(k.effects)) {
      if (entry.disposed || entry.running) continue;
      entry.dirty = true;
      queue.add(entry);
    }
    if (batchDepth === 0) scheduleFlush();
  }

  function scheduleFlush() {
    if (flushQueued) return;
    flushQueued = true;
    if (typeof queueMicrotask === "function") queueMicrotask(flush);
    else Promise.resolve().then(flush);
  }

  function flush() {
    flushQueued = false;
    let rounds = 0;
    while (queue.size > 0 && rounds < MAX_FLUSH_ROUNDS) {
      const entries = Array.from(queue);
      queue.clear();
      for (const entry of entries) run(entry);
      rounds++;
    }
    if (queue.size > 0) {
      const pending = Array.from(queue);
      queue.clear();
      for (const entry of pending) entry.dirty = false;
      reportError(new Error("reactive flush did not settle after " + MAX_FLUSH_ROUNDS + " rounds"), {
        code: "flush-unsettled",
        label: pending.map((entry) => entry.label).join(","),
        pending: pending.length,
        rounds: rounds
      });
    }
  }

  function cleanup(entry) {
    for (const k of entry.deps) k.effects.delete(entry);
    entry.deps.clear();
  }

  function run(entry) {
    if (entry.disposed || !entry.dirty) return;
    entry.dirty = false;
    if (entry.runs >= MAX_RUNS) {
      entry.disposed = true;
      cleanup(entry);
      reportError(new Error("reactive effect exceeded " + MAX_RUNS + " runs"), {
        code: "effect-cycle",
        label: entry.label,
        runs: entry.runs,
        limit: MAX_RUNS
      });
      return;
    }
    entry.runs++;
    cleanup(entry);
    const prev = active;
    active = entry;
    entry.running = true;
    try {
      entry.fn();
    } catch (error) {
      reportError(error, { code: "effect-error", label: entry.label, runs: entry.runs });
    } finally {
      entry.running = false;
      active = prev;
    }
  }

  function effect(fn, label) {
    if (typeof fn !== "function") throw new Error("effect requires a function");
    const entry = { fn: fn, deps: new Set(), disposed: false, dirty: false,
      running: false, runs: 0,
      label: typeof label === "string" && label ? label : "effect" };
    const prev = active;
    active = entry;
    entry.running = true;
    try {
      entry.fn();
    } catch (error) {
      reportError(error, { code: "effect-error", label: entry.label, runs: entry.runs });
    } finally {
      entry.running = false;
      active = prev;
    }
    return function dispose() {
      if (entry.disposed) return;
      entry.disposed = true;
      cleanup(entry);
      queue.delete(entry);
    };
  }

  function computed(fn) {
    if (typeof fn !== "function") throw new Error("computed requires a function");
    const out = key("computed");
    let value;
    const stop = effect(() => {
      value = fn();
      trigger(out);
    });
    return {
      get value() { track(out); return value; },
      dispose() { stop(); }
    };
  }

  function batch(fn) {
    batchDepth++;
    try {
      return fn();
    } finally {
      batchDepth--;
      if (batchDepth === 0) flush();
    }
  }

  function untrack(fn) {
    const prev = active;
    active = null;
    try { return fn(); }
    finally { active = prev; }
  }

  function toRaw(value) {
    return PROXY_TO_RAW.has(value) ? PROXY_TO_RAW.get(value) : value;
  }

  /** Brand-checked built-ins reject a Proxy receiver, so never wrap them. */
  function isOpaqueBuiltIn(value) {
    if (!value || typeof value !== "object") return false;
    const tag = Object.prototype.toString.call(value);
    return tag !== "[object Object]" && tag !== "[object Array]";
  }

  function reactive(target) {
    if (!target || typeof target !== "object") return target;
    if (isOpaqueBuiltIn(target)) return target;
    if (PROXY_TO_RAW.has(target)) return target;
    if (RAW_TO_PROXY.has(target)) return RAW_TO_PROXY.get(target);
    const keys = new Map();
    const keyOf = (prop) => {
      let k = keys.get(prop);
      if (!k) { k = key(prop); keys.set(prop, k); }
      return k;
    };
    const proxy = new Proxy(target, {
      get(obj, prop, receiver) {
        if (prop === "__reactive_raw__") return obj;
        track(keyOf(prop));
        const value = Reflect.get(obj, prop, receiver);
        return value && typeof value === "object" && !PROXY_TO_RAW.has(value)
          && !isOpaqueBuiltIn(value) ? reactive(value) : value;
      },
      set(obj, prop, value, receiver) {
        const raw = toRaw(value);
        const had = Object.prototype.hasOwnProperty.call(obj, prop);
        const prev = obj[prop];
        const ok = Reflect.set(obj, prop, raw, receiver);
        if (ok && (!had || !Object.is(prev, raw))) trigger(keyOf(prop));
        return ok;
      },
      deleteProperty(obj, prop) {
        const had = Object.prototype.hasOwnProperty.call(obj, prop);
        const ok = Reflect.deleteProperty(obj, prop);
        if (ok && had) trigger(keyOf(prop));
        return ok;
      }
    });
    RAW_TO_PROXY.set(target, proxy);
    PROXY_TO_RAW.set(proxy, target);
    return proxy;
  }

  const Reactive = { key, track, trigger, effect, computed, batch, untrack, toRaw,
    reactive, flush, setErrorHandler };
  sdk.Reactive = Reactive;

export { Reactive };
Object.assign((globalThis.jodooSDK = globalThis.jodooSDK || {}), sdk);
