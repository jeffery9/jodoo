(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};

  /**
   * DOM-free reactive core: dependency tracking, effects, computed values and
   * batching. Keys are per-target property descriptors so effects unsubscribe
   * automatically on every re-run and on disposal.
   */
  let active = null;
  let batchDepth = 0;
  let flushQueued = false;
  const queue = new Set();
  const RAW_TO_PROXY = new WeakMap();
  const PROXY_TO_RAW = new WeakMap();
  const MAX_RUNS = 100;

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
    while (queue.size > 0 && rounds < 16) {
      const entries = Array.from(queue);
      queue.clear();
      for (const entry of entries) run(entry);
      rounds++;
    }
  }

  function cleanup(entry) {
    for (const k of entry.deps) k.effects.delete(entry);
    entry.deps.clear();
  }

  function run(entry) {
    if (entry.disposed || !entry.dirty) return;
    entry.dirty = false;
    if (entry.runs >= MAX_RUNS) return;
    entry.runs++;
    cleanup(entry);
    const prev = active;
    active = entry;
    entry.running = true;
    try {
      entry.fn();
    } finally {
      entry.running = false;
      active = prev;
    }
  }

  function effect(fn) {
    if (typeof fn !== "function") throw new Error("effect requires a function");
    const entry = { fn: fn, deps: new Set(), disposed: false, dirty: false,
      running: false, runs: 0 };
    const prev = active;
    active = entry;
    entry.running = true;
    try {
      entry.fn();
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

  function reactive(target) {
    if (!target || typeof target !== "object") return target;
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
          ? reactive(value) : value;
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

  const Reactive = { key, track, trigger, effect, computed, batch, untrack, toRaw, reactive, flush };
  sdk.Reactive = Reactive;
})();
