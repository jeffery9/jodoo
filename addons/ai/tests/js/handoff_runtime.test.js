"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const ADDON = path.join(__dirname, "../..");
const SOURCE = fs.readFileSync(
  path.join(ADDON, "static/handoff/runtime.js"), "utf8");
const CSS = fs.readFileSync(
  path.join(ADDON, "static/handoff/runtime.css"), "utf8");

function tick(ms) { return new Promise((resolve) => setTimeout(resolve, ms || 0)); }

function createRuntime(options) {
  const opts = options || {};
  const calls = [];
  const responses = opts.responses || {};
  const sent = [];
  const posted = [];
  const removedFrames = [];
  let bootRemoved = false;
  const bootEl = {
    textContent: JSON.stringify(opts.boot || {
      page_id: 7,
      session_token: "s".repeat(32),
      csrf_token: "c".repeat(32)
    }),
    remove() { bootRemoved = true; }
  };
  const statusEl = { textContent: "" };
  const frame = {
    src: "",
    parentNode: {
      removeChild(node) { removedFrames.push(node); }
    },
    listeners: {},
    addEventListener(type, fn) { this.listeners[type] = fn; },
    contentWindow: {
      postMessage(message, targetOrigin, transfer) {
        posted.push({ message, targetOrigin, transfer });
      }
    }
  };
  const windowListeners = {};
  const windowObject = {
    location: {
      pathname: opts.pathname || "/web/ai/handoff/7/token-value",
      origin: "http://localhost:8069"
    },
    addEventListener(type, fn) { windowListeners[type] = fn; }
  };
  const channelState = { port1: null, port2: null, transfer: null, sent };
  class FakeMessageChannel {
    constructor() {
      this.port1 = {
        onmessage: null,
        postMessage(message) { sent.push(message); }
      };
      this.port2 = { id: "port2" };
      channelState.port1 = this.port1;
      channelState.port2 = this.port2;
      channelState.transfer = this.port2;
    }
  }
  function fakeFetch(url, init) {
    calls.push({ url, init: init || {} });
    const key = (init && init.method ? init.method : "GET") + " " + url;
    const handler = responses[key] || responses[url] || { status: 200, body: {} };
    const status = handler.status || 200;
    const body = handler.body !== undefined ? handler.body : {};
    return Promise.resolve({
      ok: status >= 200 && status < 300,
      status,
      json: () => Promise.resolve(body)
    });
  }
  const documentObject = {
    getElementById(id) {
      if (id === "jodoo-handoff-boot") return bootEl;
      if (id === "jodoo-handoff-status") return statusEl;
      if (id === "jodoo-handoff-frame") return frame;
      return null;
    }
  };
  const sandbox = {
    document: documentObject,
    window: windowObject,
    MessageChannel: FakeMessageChannel,
    fetch: fakeFetch,
    JSON,
    Promise,
    console
  };
  vm.runInNewContext(SOURCE, sandbox, { filename: "runtime.js" });
  return {
    calls, responses, sent, posted, removedFrames, statusEl, frame, windowListeners,
    channelState,
    bootRemoved: () => bootRemoved,
    load() { frame.listeners.load(); },
    fromFrame(data) { windowListeners.message({ source: frame.contentWindow, data }); },
    fromOtherSource(data) { windowListeners.message({ source: {}, data }); }
  };
}

test("handoff runtime loads the document only in the sandboxed frame and transfers a MessageChannel port after load", () => {
  const runtime = createRuntime({});
  assert.equal(runtime.bootRemoved(), true, "boot data element must be removed after parsing");
  assert.equal(runtime.frame.src, "/web/ai/handoff/7/token-value/document");
  assert.equal(runtime.posted.length, 0, "port must be transferred after frame load");
  assert.deepEqual(runtime.removedFrames, []);

  runtime.fromOtherSource({ type: "jodoo.handoff.ready" });
  assert.equal(runtime.posted.length, 0, "messages from other sources must be ignored");

  runtime.load();
  assert.equal(runtime.posted.length, 1, "port must be transferred after load");
  const handshake = runtime.posted[0];
  assert.equal(handshake.targetOrigin, "*");
  assert.equal(handshake.transfer.length, 1);
  assert.equal(handshake.transfer[0], runtime.channelState.transfer);
  assert.equal(handshake.message.type, "jodoo.handoff.init");

  runtime.fromFrame({ type: "jodoo.handoff.ready" });
  assert.equal(runtime.posted.length, 1, "bridge must be initialized only once");
});

test("handoff runtime bridge accepts only describe, call_kw, complete and revoke with ok result or ok error envelopes", async () => {
  const runtime = createRuntime({
    responses: {
      "GET /web/ai/handoff/7/token-value/describe": {
        status: 200,
        body: { page_id: 7, name: "Bridge", state: "published" }
      },
      "POST /web/ai/handoff/7/token-value/call_kw": {
        status: 200,
        body: { result: [{ id: 1, name: "Alpha" }], generation: 3 }
      },
      "POST /web/ai/handoff/7/token-value/complete": {
        status: 200,
        body: { page_id: 7, state: "completed", version: 1, decision: "approve" }
      },
      "GET /web/ai/handoff/7/token-value/receipt": {
        status: 200,
        body: { page_id: 7, state: "completed", result: { decision: "approve" } }
      }
    }
  });
  runtime.load();
  const port = runtime.channelState.port1;

  port.onmessage({ data: { id: 1, method: "describe", params: {} } });
  await tick();
  assert.equal(runtime.calls.length, 1);
  assert.equal(runtime.calls[0].url, "/web/ai/handoff/7/token-value/describe");
  assert.equal(runtime.calls[0].init.method, "GET");
  assert.equal(runtime.calls[0].init.headers["X-Jodoo-Page-Session"], "s".repeat(32));
  assert.equal(runtime.calls[0].init.headers["X-Jodoo-CSRF"], undefined);
  assert.equal(runtime.calls[0].init.credentials, "same-origin");
  assert.deepEqual(JSON.parse(JSON.stringify(runtime.sent[0])), {
    id: 1, ok: true, result: { page_id: 7, name: "Bridge", state: "published" }
  });

  port.onmessage({
    data: {
      id: 2,
      method: "call_kw",
      params: { model: "res.partner", method: "search_read", args: [[]], kwargs: {} }
    }
  });
  await tick();
  assert.equal(runtime.calls.length, 2);
  assert.equal(runtime.calls[1].url, "/web/ai/handoff/7/token-value/call_kw");
  assert.equal(runtime.calls[1].init.method, "POST");
  assert.equal(runtime.calls[1].init.headers["X-Jodoo-CSRF"], "c".repeat(32));
  assert.deepEqual(JSON.parse(runtime.calls[1].init.body), {
    model: "res.partner", method: "search_read", args: [[]], kwargs: {}
  });
  assert.deepEqual(JSON.parse(JSON.stringify(runtime.sent[1])), {
    id: 2, ok: true, result: { result: [{ id: 1, name: "Alpha" }], generation: 3 }
  });

  port.onmessage({ data: { id: 3, method: "http_request", params: { url: "https://evil" } } });
  await tick();
  assert.equal(runtime.calls.length, 2, "unknown bridge methods must not issue requests");
  assert.equal(runtime.sent[2].id, 3);
  assert.equal(runtime.sent[2].ok, false);
  assert.equal(runtime.sent[2].error.status, 400);
  assert.equal(runtime.sent[2].error.type, "urn:jodoo:problem:handoff/client");

  port.onmessage({
    data: { id: 4, method: "complete", params: { decision: "approve" } }
  });
  await tick();
  assert.equal(runtime.calls[2].url, "/web/ai/handoff/7/token-value/complete");
  assert.equal(runtime.sent[3].id, 4);
  assert.equal(runtime.sent[3].ok, true);
  assert.equal(runtime.removedFrames.length, 1, "completed page frame must be discarded");
  assert.equal(runtime.calls[3].url, "/web/ai/handoff/7/token-value/receipt");
  assert.equal(runtime.calls[3].init.headers["X-Jodoo-Page-Session"], "s".repeat(32));
  assert.match(runtime.statusEl.textContent, /^Completed:/);

  port.onmessage({ data: { id: 5, method: "describe", params: {} } });
  await tick();
  assert.equal(runtime.calls.length, 4, "terminal page must not resume operations");
  assert.equal(runtime.sent[4].ok, false);
  assert.equal(runtime.sent[4].error.status, 404);
});

test("handoff runtime uses the embed shell base_path for the document and Page API calls", async () => {
  const runtime = createRuntime({
    boot: {
      page_id: 7,
      session_token: "s".repeat(32),
      csrf_token: "c".repeat(32),
      base_path: "/web/ai/handoff/7/embed-token"
    },
    responses: {
      "GET /web/ai/handoff/7/embed-token/describe": {
        status: 200,
        body: { page_id: 7, state: "published" }
      }
    }
  });
  assert.equal(runtime.frame.src, "/web/ai/handoff/7/embed-token/document");
  runtime.load();
  runtime.fromFrame({ type: "jodoo.handoff.ready" });
  runtime.channelState.port1.onmessage({ data: { id: 1, method: "describe", params: {} } });
  await tick();
  assert.equal(runtime.calls[0].url, "/web/ai/handoff/7/embed-token/describe");
  assert.equal(runtime.sent[0].ok, true);
});

test("handoff runtime turns problem responses and revocation into terminal state and never uses persistent storage", async () => {
  const runtime = createRuntime({
    responses: {
      "POST /web/ai/handoff/7/token-value/revoke": {
        status: 200,
        body: { page_id: 7, state: "revoked" }
      }
    }
  });
  runtime.load();
  const port = runtime.channelState.port1;
  port.onmessage({ data: { id: 1, method: "revoke", params: { reason: "done" } } });
  await tick();
  assert.equal(runtime.sent[0].ok, true);
  assert.equal(runtime.removedFrames.length, 1);
  assert.match(runtime.statusEl.textContent, /revoked/i);

  const denied = createRuntime({
    responses: {
      "GET /web/ai/handoff/7/token-value/describe": {
        status: 404,
        body: {
          type: "urn:jodoo:problem:handoff/not-found",
          title: "Not Found",
          status: 404,
          detail: "handoff page is not available",
          instance: "/web/ai/handoff/7/<redacted>/describe"
        }
      }
    }
  });
  denied.load();
  denied.channelState.port1.onmessage({ data: { id: 1, method: "describe", params: {} } });
  await tick();
  assert.equal(denied.sent[0].ok, false);
  assert.equal(denied.sent[0].error.status, 404);
  assert.equal(denied.removedFrames.length, 1);

  for (const forbidden of ["localStorage", "sessionStorage", "indexedDB", "document.cookie",
    "innerHTML", "eval(", "new Function", "http://", "https://"]) {
    assert.equal(SOURCE.includes(forbidden), false, "runtime must not use " + forbidden);
  }
  assert.equal(CSS.includes("http://") || CSS.includes("https://"), false,
    "runtime CSS must not load external resources");
  assert.match(SOURCE, /event\.source/);
});
