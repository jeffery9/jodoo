"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

test("RealtimeBus connects over WebSocket, subscribes channels and delivers notifications", () => {
  const sdk = loadSdk();
  const events = [];
  const eventBus = new sdk.EventBus();
  eventBus.on("realtime", (m) => events.push(m));
  let socket;
  const wsFactory = () => {
    socket = {
      sent: [],
      listeners: {},
      addEventListener(type, fn) { this.listeners[type] = fn; },
      send(text) { this.sent.push(JSON.parse(text)); },
      close() { this.closed = true; },
      open() { this.listeners.open(); },
      message(data) { this.listeners.message({ data: data }); }
    };
    return socket;
  };
  const bus = new sdk.RealtimeBus({
    uid: 2,
    busPort: 8069,
    channels: [["res.users", 2], "database"],
    eventBus,
    wsFactory
  });
  bus.connect();
  assert.equal(bus.mode, "websocket");
  socket.open();
  assert.deepEqual(socket.sent[0], {
    event: "subscribe",
    channels: ['["res.users",2]', "database"]
  });
  socket.message(JSON.stringify({ event: "message",
    message: { id: 7, channel: '["res.users",2]', message: '{"kind":"record_update"}' } }));
  assert.equal(events.length, 1);
  assert.equal(bus.last, 7);
  bus.subscribe(["res.users", 3]);
  assert.deepEqual(socket.sent[1], { event: "subscribe", channels: ['["res.users",3]'] });
  bus.unsubscribe("database");
  assert.deepEqual(socket.sent[2], { event: "unsubscribe", channels: ["database"] });
  bus.stop();
  assert.equal(socket.closed, true);
});

test("RealtimeBus falls back to /longpolling/poll and advances the last id", async () => {
  const sdk = loadSdk();
  const polls = [];
  const notifications = [];
  const bus = new sdk.RealtimeBus({
    uid: 2,
    channels: [["res.users", 2]],
    once: true,
    fetch: async (url, init) => {
      polls.push({ url, body: JSON.parse(init.body) });
      return { ok: true, status: 200, json: async () => ({
        result: [{ id: 11, channel: '["res.users",2]', message: '{"kind":"reload"}' }]
      }) };
    },
    onNotification: (payload) => notifications.push(payload)
  });
  await bus.connect();
  assert.equal(bus.mode, "polling");
  assert.equal(polls[0].url, "/longpolling/poll");
  assert.deepEqual(polls[0].body.params.channels, ['["res.users",2]']);
  assert.equal(polls[0].body.params.last, 0);
  assert.deepEqual(notifications, [{ kind: "reload" }]);
  assert.equal(bus.last, 11);
});

test("RealtimeBus stops polling when the bus is disabled (404)", async () => {
  const sdk = loadSdk();
  let polls = 0;
  const bus = new sdk.RealtimeBus({
    uid: 2,
    fetch: async () => { polls++; return { ok: false, status: 404, json: async () => ({}) }; }
  });
  await bus.connect();
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(polls, 1, "a 404 bus-disabled response must stop the polling loop");
  assert.equal(bus.stopped, true);
});

test("RealtimeBus switches to long-polling when the WebSocket closes", async () => {
  const sdk = loadSdk();
  let closed = false;
  const wsFactory = () => ({
    addEventListener(type, fn) { this[type] = fn; },
    send() {},
    close() { this.closeCalled = true; }
  });
  const bus = new sdk.RealtimeBus({
    uid: 2,
    busPort: 8069,
    once: true,
    wsFactory,
    fetch: async () => {
      closed = true;
      return { ok: true, status: 200, json: async () => ({ result: [] }) };
    }
  });
  bus.connect();
  bus.socket.close();
  await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(closed, true);
  assert.equal(bus.mode, "polling");
});
