"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { loadSdk } = require("./helpers");

function reply(payload, status) {
  return { ok: (status || 200) < 400, status: status || 200, json: async () => payload };
}

test("WCR-ORM-001/002/004 RPCClient posts call_kw to the model/method path and broadcasts outcomes", async () => {
  const sdk = loadSdk();
  const calls = [];
  const events = [];
  sdk.rpcBus.on("RPC:RESPONSE", (payload) => events.push(payload));
  global.fetch = async (url, options) => {
    calls.push({ url, options });
    if (url.includes("fail.model")) {
      return reply({ error: { code: 200, message: "Validation failed", data: {
        name: "odoo.exceptions.ValidationError", arguments: ["bad value"], debug: "trace"
      } } }, 200);
    }
    return reply({ result: { id: 9 } });
  };
  const client = new sdk.RPCClient({ uid: 4 });
  const result = await client.callKw("res.partner", "write", [[1], { name: "A" }], { context: { lang: "fr_FR" } });
  assert.deepEqual(result, { id: 9 });
  assert.ok(calls[0].url.endsWith("/web/dataset/call_kw/res.partner/write"), calls[0].url);
  assert.equal(calls[0].options.method, "POST");
  assert.deepEqual(events[0].result, { id: 9 });
  assert.equal(events[0].data.url, calls[0].url);

  await assert.rejects(() => client.callKw("fail.model", "write", [[1], {}], {}), (error) => {
    assert.ok(error instanceof sdk.RPCError);
    assert.equal(error.name, "RPC_ERROR");
    assert.equal(error.code, 200);
    assert.equal(error.message, "Validation failed");
    assert.equal(error.exceptionName, "odoo.exceptions.ValidationError");
    assert.equal(error.subType, "bad value");
    assert.deepEqual(error.data.arguments, ["bad value"]);
    return true;
  });
  assert.equal(events[1].error.name, "RPC_ERROR");
  assert.equal(events[1].error.exceptionName, "odoo.exceptions.ValidationError");
});

test("WCR-ORM-003 network failure still rejects with ConnectionLostError", async () => {
  const sdk = loadSdk();
  global.fetch = async () => { throw new TypeError("network down"); };
  const client = new sdk.RPCClient({ uid: 1 });
  await assert.rejects(() => client.callKw("res.partner", "search_read", [[]], {}), (error) =>
    error instanceof sdk.ConnectionLostError && error.name === "ConnectionLostError");
});

test("WCR-ORM-001/002 rpc(url, params, settings) enforces settings, cache, abort and error mapping", async () => {
  const sdk = loadSdk();
  const requests = [];
  const events = [];
  const offReq = sdk.rpcBus.on("RPC:REQUEST", (payload) => events.push({ type: "REQUEST", payload }));
  const offRes = sdk.rpcBus.on("RPC:RESPONSE", (payload) => events.push({ type: "RESPONSE", payload }));

  let status = 200;
  let body = { result: { id: 7 } };
  let fetchCount = 0;
  global.fetch = async (url, options) => {
    fetchCount++;
    requests.push({ url, options });
    return { ok: status < 400, status, json: async () => body };
  };

  const data = { url: "/web/dataset/call_kw/res.partner/write", params: { model: "res.partner" } };
  const result = await sdk.rpc(data.url, data.params, { headers: { "X-Test": "1" }, silent: true });
  assert.deepEqual(result, { id: 7 });
  assert.deepEqual(requests[0].options.headers, { "Content-Type": "application/json", "X-Test": "1" });
  assert.deepEqual(events[0], { type: "REQUEST", payload: { data, settings: { headers: { "X-Test": "1" }, silent: true } } });
  assert.equal(events[1].type, "RESPONSE");
  assert.deepEqual(events[1].payload.data, data);
  assert.deepEqual(events[1].payload.settings, { headers: { "X-Test": "1" }, silent: true });
  assert.deepEqual(events[1].payload.result, { id: 7 });

  // cache + xhr and unknown settings are rejected
  await assert.rejects(() => sdk.rpc(data.url, {}, { cache: true, xhr: {} }), /cache.*xhr/i);
  await assert.rejects(() => sdk.rpc(data.url, {}, { timeout: 5 }), /unsupported rpc setting/i);

  // RAM cache honours maxAge, update=once/always, CLEAR-CACHES and router cache disable
  sdk.rpc.setCache(new sdk.RPCCache({ storage: "ram", maxAge: 10000, update: "once" }));
  const cachedUrl = "/web/dataset/call_kw/res.partner/read";
  const cachedParams = { args: [[7]] };
  await sdk.rpc(cachedUrl, cachedParams, { cache: { type: "ram" } });
  await sdk.rpc(cachedUrl, cachedParams, { cache: { type: "ram" } });
  assert.equal(fetchCount, 2, "a cached request must not hit fetch again");
  const callbackValues = [];
  await sdk.rpc(cachedUrl, cachedParams, {
    cache: { type: "disk", callback: (value) => callbackValues.push(value) }
  });
  assert.equal(callbackValues.length, 1, "cache callback must receive the cached result");
  await sdk.rpc(cachedUrl, cachedParams, { cache: { type: "ram", update: "always" } });
  assert.equal(fetchCount, 3, "update=always must refresh the cache");
  sdk.router.cache = 0;
  await sdk.rpc(cachedUrl, cachedParams, { cache: { type: "ram" } });
  assert.equal(fetchCount, 4, "router cache=0 must disable rpc caching");
  sdk.router.cache = undefined;
  sdk.rpcBus.emit("CLEAR-CACHES");
  await sdk.rpc(cachedUrl, cachedParams, { cache: { type: "ram" } });
  assert.equal(fetchCount, 5, "CLEAR-CACHES must invalidate the rpc cache");
  sdk.rpc.setCache(null);

  // A generation/registry namespace isolates cached metadata across deployments
  let versionedFetches = 0;
  global.fetch = () => { versionedFetches += 1;
    return Promise.resolve({ ok: true, status: 200, json: () => Promise.resolve({ result: { string: "New Label" } }) }); };
  const namespaced = new sdk.RPCCache({ storage: "ram", update: "once" });
  namespaced.setNamespace("2:hash-a");
  sdk.rpc.setCache(namespaced);
  const viewsUrl = "/web/dataset/load_views?model=demo.order";
  const first = await sdk.rpc(viewsUrl, {}, { cache: { type: "ram" } });
  namespaced.setNamespace("3:hash-b");
  const second = await sdk.rpc(viewsUrl, {}, { cache: { type: "ram" } });
  assert.equal(versionedFetches, 2, "changing the cache namespace must bypass stale metadata");
  assert.deepEqual(first, second);
  sdk.rpc.setCache(null);

  // abort rejects with ConnectionAbortedError and broadcasts the outcome
  global.fetch = () => new Promise(() => {});
  const pending = sdk.rpc("/web/slow", { a: 1 });
  pending.abort();
  await assert.rejects(() => pending, (error) =>
    error instanceof sdk.ConnectionAbortedError && error.name === "ConnectionAbortedError");
  assert.equal(events[events.length - 1].payload.error.name, "ConnectionAbortedError");

  global.fetch = async (url, options) => {
    requests.push({ url, options });
    if (status === 413) return { ok: false, status: 413, json: async () => ({}) };
    if (status === 502) return { ok: false, status: 502, json: async () => ({}) };
    if (status === "non-json") return { ok: true, status: 200, json: async () => { throw new SyntaxError("bad json"); } };
    return { ok: false, status: 200, json: async () => body };
  };
  status = 413;
  await assert.rejects(() => sdk.rpc("/big", {}), (error) =>
    error instanceof sdk.RequestEntityTooLargeError && error.name === "RequestEntityTooLargeError");
  status = 502;
  await assert.rejects(() => sdk.rpc("/bad-gateway", {}), (error) =>
    error instanceof sdk.ConnectionLostError && error.name === "ConnectionLostError");
  status = "non-json";
  await assert.rejects(() => sdk.rpc("/not-json", {}), (error) =>
    error instanceof sdk.ConnectionLostError && error.name === "ConnectionLostError");
  status = 200;
  body = { error: { code: 200, message: "denied", data: { name: "odoo.exceptions.AccessError", params: { model: "res.partner" } } } };
  await assert.rejects(() => sdk.rpc("/denied", {}), (error) =>
    error instanceof sdk.RPCError && error.model === "res.partner"
    && error.exceptionName === "odoo.exceptions.AccessError");

  global.fetch = async () => { throw new TypeError("Failed to fetch"); };
  await assert.rejects(() => sdk.rpc("/offline", {}), (error) =>
    error instanceof sdk.ConnectionLostError && error.name === "ConnectionLostError");

  offReq();
  offRes();
});

test("JWC-ORM-001 ORM service merges context and implements Odoo CRUD and web_* methods", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 2,
    async callKw(model, method, args, kwargs) {
      calls.push({ model, method, args, kwargs });
      if (method === "web_save") return [{ id: 5, display_name: "Saved" }];
      if (method === "web_read") return [{ id: 1, display_name: "Partner A" }];
      if (method === "web_search_read") return { records: [{ id: 1 }], length: 10 };
      if (method === "web_read_group") return { groups: [{ state: "done" }], length: 1 };
      return true;
    }
  };
  const orm = new sdk.ORMManager(client, { context: () => ({ lang: "en_US", uid: 2 }) });
  await orm.call("res.partner", "write", [[1], { name: "A" }], { context: { lang: "fr_FR" } });
  assert.equal(calls[0].model, "res.partner");
  assert.equal(calls[0].method, "write");
  assert.deepEqual(calls[0].kwargs.context, { lang: "fr_FR", uid: 2 });

  assert.deepEqual(await orm.read("res.partner", [], ["name"]), []);
  assert.equal(await orm.unlink("res.partner", []), true);
  assert.equal(calls.length, 1, "empty id lists must short-circuit");

  await orm.create("res.partner", { name: "A" });
  assert.equal(calls[1].method, "create");
  await orm.write("res.partner", [1], { name: "B" });
  assert.equal(calls[2].method, "write");
  await orm.unlink("res.partner", [1]);
  assert.equal(calls[3].method, "unlink");
  await orm.webUnlink("res.partner", [1]);
  assert.equal(calls[4].method, "web_unlink");

  const spec = { fields: { name: {} } };
  assert.deepEqual(await orm.webSave("res.partner", [], { name: "New" }, spec),
    [{ id: 5, display_name: "Saved" }]);
  assert.equal(calls[5].method, "web_save");
  assert.deepEqual(calls[5].args[0], [{ name: "New" }]);
  assert.deepEqual(calls[5].args[1], spec);
  await orm.webSave("res.partner", [5], { name: "Edit" }, spec);
  assert.deepEqual(calls[6].args[0], [{ id: 5, name: "Edit" }]);
  await orm.webSaveMulti("res.partner", [5, 6], [{ name: "A" }, { name: "B" }], spec);
  assert.deepEqual(calls[7].args[0], [{ id: 5, name: "A" }, { id: 6, name: "B" }]);

  assert.deepEqual(await orm.webRead("res.partner", [1], { fields: { display_name: {} } }),
    [{ id: 1, display_name: "Partner A" }]);
  assert.equal(calls[8].method, "web_read");
  assert.deepEqual(calls[8].args, [[1], { fields: { display_name: {} } }]);
  assert.deepEqual(await orm.webRead("res.partner", [], spec), []);

  const searched = await orm.webSearchRead("res.partner", [["name", "ilike", "a"]], {
    specification: spec, limit: 5, order: "name"
  });
  assert.deepEqual(searched, { records: [{ id: 1 }], length: 10 });
  assert.equal(calls[9].method, "web_search_read");
  assert.deepEqual(calls[9].args[0], [["name", "ilike", "a"]]);
  assert.equal(calls[9].kwargs.limit, 5);

  const grouped = await orm.webReadGroup("res.partner", [], ["state"], ["__count"]);
  assert.deepEqual(grouped, { groups: [{ state: "done" }], length: 1 });
  assert.equal(calls[10].method, "web_read_group");
  assert.deepEqual(calls[10].args, [[], ["state"], ["__count"]]);
});

test("JWC-ORM-002 relation helpers use display_name, name_create, name_search and silent web_search_read", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 1,
    async callKw(model, method, args) {
      calls.push({ model, method, args });
      if (method === "name_create") return [8, "Beta"];
      if (method === "name_search") return [{ id: 3, name: "Alpha" }, [4, "Gamma"]];
      if (method === "web_search_read") return { records: [{ id: 1, display_name: "Partner A" }], length: 1 };
      return true;
    }
  };
  const orm = new sdk.ORMManager(client, { context: () => ({ uid: 1 }) });
  assert.deepEqual(await orm.nameCreate("res.partner", "Beta"), [8, "Beta"]);
  assert.equal(calls[0].method, "name_create");
  assert.deepEqual(await orm.nameSearch("res.partner", "a", [], "ilike"), [[3, "Alpha"], [4, "Gamma"]]);
  assert.equal(calls[1].method, "name_search");
  assert.equal(calls[1].args[2], 100, "name_search defaults to limit 100");

  const names = new sdk.DisplayNames(client);
  await names.load("res.partner", [1]);
  assert.equal(calls[2].method, "web_search_read");
  assert.deepEqual(calls[2].args[0], [["id", "in", [1]]]);
  assert.equal(names.get("res.partner", 1), "Partner A");
  assert.equal(calls.some((c) => c.method === "name_get"), false,
    "display labels must not depend on name_get");
});

test("JWC-ORM-003 onchange uses the canonical four-argument model call and dispatches warnings", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 1,
    async callKw(model, method, args, kwargs) {
      calls.push({ model, method, args, kwargs });
      return { value: { subtotal: 6 }, warning: { title: "Note", message: "Updated" } };
    }
  };
  const bus = new sdk.EventBus();
  const warnings = [];
  bus.on("onchange:warning", (w) => warnings.push(w));
  const manager = new sdk.OnchangeManager(client, { bus, context: () => ({ uid: 1, lang: "en_US" }) });
  const record = new sdk.RecordProxy("sale.order.line", { qty: 2, price: 3 }, client);
  const result = await manager.run(record, "qty", { qty: "qty,price" });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].model, "sale.order.line");
  assert.equal(calls[0].method, "onchange");
  assert.deepEqual(calls[0].args[0], []);
  assert.deepEqual(calls[0].args[1], { qty: 2, price: 3 });
  assert.deepEqual(calls[0].args[2], ["qty"]);
  assert.equal(calls[0].args[3].qty, "qty,price");
  assert.equal(calls[0].kwargs.context.lang, "en_US");
  assert.equal(record.get("subtotal"), 6);
  assert.equal(warnings.length, 1);
  assert.equal(result.warning.title, "Note");
});

test("JWC-DATA-001/002 JWC-ORM-004 SessionManager loads full session_info, derives odoo.info and caches capability queries", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 2,
    async getSessionInfo() {
      return {
        uid: 2, is_system: false, is_admin: false, is_public: false,
        is_internal_user: true, is_regular_user: true,
        registry_hash: "abc123", user_context: { lang: "en_US", tz: "UTC" }, db: "jodoo",
        server_version: "19.0", server_version_info: [19, 0, 0, "final", 0, "e"],
        server_serie: "19.0", name: "Ada", username: "ada", partner_id: 5,
        partner_display_name: "Ada Lovelace", partner_write_date: "2026-01-01 00:00:00",
        quick_login: false, device_salt: "salt", support_url: "https://www.jodoo.com/support",
        "web.base.url": "http://localhost:8080", test_mode: false,
        profile_session: null, profile_collectors: {}, profile_params: {},
        translation_hash: "tr1", show_effect: true,
        active_ids_limit: 20000, max_file_upload_size: 134217728, home_action_id: 9,
        view_info: {
          list: { display_name: "List", icon: "oi-view-list", multi_record: true },
          form: { display_name: "Form", icon: "oi-view-form", multi_record: false }
        },
        groups: { "base.group_user": true, "base.group_allow_export": true },
        currencies: { 1: { symbol: "$" } }, user_settings: {},
        bundle_params: { lang: "en_US", debug: "" },
        user_companies: {
          current_company: 1,
          allowed_companies: { 1: { id: 1, name: "Acme", sequence: 10, child_ids: [], parent_id: false } },
          disallowed_ancestor_companies: { 9: { id: 9, name: "Group", sequence: 10, child_ids: [1], parent_id: false } }
        }
      };
    },
    async callKw(model, method, args, kwargs, settings) {
      calls.push({ model, method, args, kwargs, settings });
      if (model === "res.users" && method === "has_group") return true;
      if (method === "has_access") return false;
      return true;
    },
    async versionInfo() { return { server_version: "19.0", server_version_info: [19, 0, 0, "final", 0, "e"], server_serie: "19.0" }; }
  };
  const bus = new sdk.EventBus();
  const session = new sdk.SessionManager(client, bus, { storage: global.localStorage });
  await session.load();
  assert.equal(session.uid, 2);
  assert.equal(session.isAdmin, false);
  assert.equal(session.isSystem, false);
  assert.equal(session.isPublic, false);
  assert.equal(session.isInternalUser, true);
  assert.equal(session.isRegularUser, true);
  assert.equal(session.registryHash, "abc123");
  assert.equal(session.partnerDisplayName, "Ada Lovelace");
  assert.equal(session.partnerWriteDate, "2026-01-01 00:00:00");
  assert.equal(session.deviceSalt, "salt");
  assert.equal(session.supportUrl, "https://www.jodoo.com/support");
  assert.equal(session.webBaseUrl, "http://localhost:8080");
  assert.equal(session.translationHash, "tr1");
  assert.equal(session.showEffect, true);
  assert.equal(session.username, "ada");
  assert.equal(session.partnerId, 5);
  assert.equal(session.viewInfo.list.display_name, "List");
  assert.equal(session.viewInfo.list.icon, "oi-view-list");
  assert.equal(session.viewInfo.form.multi_record, false);
  assert.equal(session.activeIdsLimit, 20000);
  assert.equal(session.maxFileUploadSize, 134217728);
  assert.equal(session.homeActionId, 9);
  assert.deepEqual(session.bundleParams, { lang: "en_US", debug: "" });
  assert.deepEqual(session.userCompanies.disallowed_ancestor_companies, {
    9: { id: 9, name: "Group", sequence: 10, child_ids: [1], parent_id: false }
  });
  assert.equal(session.odooInfo.db, "jodoo");
  assert.equal(session.odooInfo.server_version, "19.0");
  assert.equal(session.odooInfo.isEnterprise, true);
  assert.deepEqual(session.odooInfo.server_version_info, [19, 0, 0, "final", 0, "e"]);
  assert.equal(sdk.versionInfo.isEnterprise([19, 0, 0, "final", 0]), false);
  assert.equal(sdk.versionInfo.documentationUrl("user", {
    server_version_info: [19, 0, 0, "final", 0, "e"]
  }, "en_US"), "https://www.odoo.com/documentation/19.0/en/user");
  assert.equal(sdk.versionInfo.documentationUrl("user", {
    server_version_info: [20, 0, "~1", "alpha", 1]
  }, "fr_FR"), "https://www.odoo.com/documentation/master/fr/user");

  assert.equal(session.hasGroup("base.group_user_regular"), true,
    "is_regular_user must pre-seed base.group_user_regular");
  assert.equal(session.hasGroup("base.group_user"), true,
    "internal flag and session_info.groups must pre-seed base.group_user");
  assert.equal(calls.length, 0);
  assert.equal(await session.hasGroup("sale.group_sale_manager"), true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].model, "res.users");
  assert.equal(calls[0].method, "has_group");
  assert.deepEqual(calls[0].args, [2, "sale.group_sale_manager"]);
  assert.equal(calls[0].kwargs.context.uid, 2);
  assert.equal(calls[0].settings.cache.type, "disk");
  assert.equal(typeof calls[0].settings.cache.callback, "function");
  await session.hasGroup("sale.group_sale_manager");
  assert.equal(calls.length, 1, "group capability results must be cached");

  assert.equal(await session.hasAccess("res.partner", [1, 2], "write"), false);
  assert.equal(calls.length, 2);
  assert.equal(calls[1].model, "res.partner");
  assert.equal(calls[1].method, "has_access");
  assert.deepEqual(calls[1].args, [[1, 2], "write"]);
  assert.equal(calls[1].settings, undefined, "has_access must not be disk-cached");
  await session.hasAccess("res.partner", [1, 2], "write");
  assert.equal(calls.length, 2, "access capability results must be cached in memory");

  let restarted = 0;
  bus.on("session:server-restarted", () => restarted++);
  assert.equal(await session.pollVersion(), false);
  client.versionInfo = async () => ({ server_version: "19.0", server_version_info: [19, 0, 0, "final", 0, "e", 1], server_serie: "19.0" });
  assert.equal(await session.pollVersion(), true);
  assert.equal(restarted, 1);
});

test("JWC-DATA-003 ErrorDispatcher evaluates sequenced handlers and maps full dotted Odoo exceptions", () => {
  const sdk = loadSdk();
  const handlers = sdk.registry.category("error_handlers");
  const notifications = sdk.registry.category("error_notifications");
  const dialogs = sdk.registry.category("error_dialogs");
  assert.ok(notifications && dialogs, "error_notifications and error_dialogs categories must exist");
  const notified = [];
  const opened = [];
  const reloaded = [];
  const dispatcher = new sdk.ErrorDispatcher({
    user: { isInternalUser: true },
    debugMode: { isActive: () => false },
    testMode: false,
    notify: (descriptor) => notified.push(descriptor),
    openDialog: (entry) => opened.push(entry),
    reload: () => reloaded.push(true)
  });
  const entries = handlers.getEntries();
  for (const key of ["swallowAllVisitorErrors", "rpcErrorHandler", "requestEntityTooLargeHandler", "defaultHandler"])
    assert.ok(entries.some(([name]) => name === key), "missing built-in handler: " + key);
  assert.equal(handlers.meta.get("swallowAllVisitorErrors").sequence, 0);
  assert.equal(handlers.meta.get("rpcErrorHandler").sequence, 97);
  assert.equal(handlers.meta.get("requestEntityTooLargeHandler").sequence, 99);
  assert.equal(handlers.meta.get("defaultHandler").sequence, 100);

  const order = [];
  handlers.add("test.first", () => { order.push("first"); return false; }, { sequence: 10 });
  handlers.add("test.stop", () => { order.push("stop"); return true; }, { sequence: 20 });
  assert.equal(dispatcher.handle(new sdk.RPCError({ message: "x", data: { name: "odoo.exceptions.ValidationError" } })), true);
  assert.deepEqual(order, ["first", "stop"]);
  assert.equal(notified.length, 0, "a handling plugin that returns true stops the chain");

  handlers.remove("test.stop");
  handlers.remove("test.first");
  const userError = new sdk.RPCError({ message: "Invalid value", data: { name: "odoo.exceptions.UserError" } });
  assert.equal(dispatcher.handle(userError), true);
  assert.equal(opened.length, 1, "UserError must open a dialog");
  assert.equal(opened[0].name, "odoo.exceptions.UserError");
  assert.equal(sdk.odooExceptionTitleMap["odoo.exceptions.UserError"], "User Error");

  const expired = new sdk.RPCError({ message: "expired", data: { name: "odoo.http.session.SessionExpiredException" } });
  dispatcher.handle(expired);
  const expiredNote = notified.find((n) => /session expired/i.test(n.title));
  assert.ok(expiredNote, "session expiry must map to a notification");
  assert.equal(expiredNote.sticky, true);
  assert.ok(Array.isArray(expiredNote.buttons) && expiredNote.buttons.some((b) => b.action === "reload"));

  const timeout = new sdk.RPCError({ code: 504, message: "gateway timeout", data: {} });
  dispatcher.handle(timeout);
  assert.equal(opened[1].name, "504");
  assert.equal(opened[1].dialog, sdk.ErrorDialogs.Error504Dialog);

  const unknown = new sdk.RPCError({ message: "boom", data: { name: "custom.UnknownError" } });
  dispatcher.handle(unknown);
  assert.equal(opened[2].name, "RPCErrorDialog");
  assert.equal(opened[2].dialog, sdk.ErrorDialogs.RPCErrorDialog);

  for (const name of ["odoo.exceptions.AccessDenied", "odoo.exceptions.AccessError", "odoo.exceptions.MissingError",
    "odoo.exceptions.UserError", "odoo.exceptions.ValidationError",
    "odoo.addons.web.controllers.action.MissingActionError",
    "odoo.addons.base.models.ir_actions.ServerActionWithWarningsError",
    "odoo.exceptions.RedirectWarning", "odoo.addons.base.models.ir_model.UnlinkBlockedError",
    "odoo.http.session.SessionExpiredException", "werkzeug.exceptions.Forbidden", "504"])
    assert.ok(dialogs.get(name), "missing error dialog descriptor: " + name);
  for (const name of ["WarningDialog", "RedirectWarningDialog", "UnlinkBlockedErrorDialog",
    "SessionExpiredDialog", "Error504Dialog", "RPCErrorDialog"])
    assert.equal(typeof sdk.ErrorDialogs[name], "function", "missing dialog class: " + name);

  const visitorDispatcher = new sdk.ErrorDispatcher({
    user: { isInternalUser: false },
    debugMode: { isActive: () => false },
    testMode: false
  });
  assert.equal(visitorDispatcher.handle(unknown), true, "visitor errors are swallowed without debug/test mode");
  handlers.remove("swallowAllVisitorErrors");
  new sdk.ErrorDispatcher({ user: { isInternalUser: false },
    debugMode: { isActive: () => true }, testMode: false });
  assert.equal(handlers.get("swallowAllVisitorErrors")(unknown, {}), false,
    "debug mode must not swallow visitor errors");
});

test("JWC-DATA-003 ErrorServicePlugin installs global error listeners and builds uncaught error classes", () => {
  const sdk = loadSdk();
  const target = { addEventListener(type, fn) { (this.handlers ||= {})[type] = fn; },
    removeEventListener() {} };
  const handled = [];
  const dispatcher = { handle: (error) => handled.push(error) };
  const manager = new sdk.PluginManager({}, {
    window: target, dispatcher: dispatcher,
    user: { isInternalUser: true }, debugMode: { isActive: () => false }, testMode: false
  });
  manager.startPlugins([sdk.ErrorServicePlugin]);
  assert.equal(sdk.ErrorServicePlugin.sequence, 1);
  target.handlers.error({ message: "ResizeObserver loop completed" });
  target.handlers.error({ message: "boom", filename: "https://third.party/app.js" });
  target.handlers.unhandledrejection({ reason: Object.assign(new Error("aborted"), { name: "AbortError" }) });
  target.handlers.unhandledrejection({ reason: "rejected" });
  assert.equal(handled.length, 2);
  assert.equal(handled[0].name, "ThirdPartyScriptError");
  assert.equal(handled[1].name, "UncaughtPromiseError");
  assert.equal(sdk.UncaughtClientError, sdk.UncaughtClientError);
});


test("JWC-MENU-003 JWC-VIEW-004 JWC-ACTION-008 RPCClient calls load_menus, load_views options and call_button paths", async () => {
  const sdk = loadSdk();
  const calls = [];
  global.fetch = async (url, options) => {
    calls.push({ url: String(url), options: options || {} });
    if (String(url).includes("load_menus")) return reply({ root: { id: "root", children: [] } });
    if (String(url).includes("load_views")) return reply({ views: {}, models: {} });
    if (String(url).includes("call_button")) return reply({ type: "ir.actions.act_window", name: "Done" });
    return reply({ result: true });
  };
  const client = new sdk.RPCClient({ uid: 3 });
  const menus = await client.loadMenus("assets");
  assert.equal(menus.root.id, "root");
  assert.ok(calls[0].url.includes("/web/webclient/load_menus"));
  assert.ok(calls[0].url.includes("debug=assets"));
  assert.ok(calls[0].url.includes("uid=3"));
  await client.loadMenus();
  assert.equal(calls[1].url.includes("debug="), false);
  await client.loadViews("todo.task", ["list", "form", "search"], {
    toolbar: true, load_filters: true, action_id: 9, embedded_action_id: 2,
    embedded_parent_res_id: 4, mobile: true, debug: "1", ignored: "x"
  });
  assert.ok(calls[2].url.includes("/web/dataset/load_views"));
  for (const part of ["toolbar=true", "load_filters=true", "action_id=9",
    "embedded_action_id=2", "embedded_parent_res_id=4", "mobile=true", "debug=1", "views=list%2Cform%2Csearch"])
    assert.ok(calls[2].url.includes(part), "missing load_views option: " + part + " in " + calls[2].url);
  assert.equal(calls[2].url.includes("ignored="), false);
  const action = await client.callButton("todo.task", "open_doc", [[7]], { context: { lang: "fr_FR" } });
  assert.equal(action.type, "ir.actions.act_window");
  assert.ok(calls[3].url.includes("/web/dataset/call_button/todo.task/open_doc"));
  assert.equal(calls[3].options.method, "POST");
  const body = JSON.parse(calls[3].options.body);
  assert.deepEqual(body.args, [[7]]);
  assert.deepEqual(body.kwargs, { context: { lang: "fr_FR" } });
  assert.equal(body.uid, 3);
});

test("JWC-VIEW-003/004 loadViews uses disk cache and invalidates on ir.ui.view and ir.filters UPDATE_METHODS", async () => {
  const sdk = loadSdk();
  const client = new sdk.RPCClient({ uid: 1 });
  assert.ok(Array.isArray(sdk.UPDATE_METHODS) && sdk.UPDATE_METHODS.includes("web_save"));
  let fetches = 0;
  const payload = { views: { list: { arch: "<list/>", id: 1, custom_view_id: 2 } }, models: {} };
  global.fetch = async (url, options) => {
    fetches++;
    assert.equal(options.method, "GET", "cached loadViews must use GET");
    return reply(payload);
  };
  const cache = new sdk.RPCCache({ storage: "ram", maxAge: 60000 });
  sdk.rpc.setCache(cache);
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  assert.equal(fetches, 1, "cached loadViews must not refetch");
  await client.loadViews("todo.task", ["form"], { toolbar: true });
  assert.equal(fetches, 2, "distinct view requests must use distinct cache keys");
  sdk.rpcBus.emit("RPC:RESPONSE", {
    data: { url: "/web/dataset/call_kw/ir.ui.view/read", params: {} }, settings: {}, result: []
  });
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  assert.equal(fetches, 2, "read calls must not invalidate cached views");
  sdk.rpcBus.emit("RPC:RESPONSE", {
    data: { url: "/web/dataset/call_kw/ir.ui.view/write", params: {} }, settings: {}, result: true
  });
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  assert.equal(fetches, 3, "ir.ui.view UPDATE_METHODS must clear cached views");
  sdk.rpcBus.emit("RPC:RESPONSE", {
    data: { url: "/web/dataset/call_kw", params: { model: "ir.filters", method: "create" } },
    settings: {}, result: 5
  });
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  assert.equal(fetches, 4, "ir.filters UPDATE_METHODS must clear cached views");
  sdk.rpcBus.emit("RPC:RESPONSE", {
    data: { url: "/jsonrpc", params: {
      jsonrpc: "2.0", method: "call",
      params: { model: "ir.ui.view", method: "create", args: [], kwargs: {} }
    } }, settings: {}, result: 5
  });
  await client.loadViews("todo.task", ["list"], { toolbar: true });
  assert.equal(fetches, 5, "/jsonrpc ir.ui.view mutations must clear cached views");
  sdk.rpc.setCache(null);
});

test("JWC-ORM-001 ORM plugin exposes silent, cache, scoped, x2ManyCommands and full CRUD surface", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 1,
    async callKw(model, method, args, kwargs, settings) {
      calls.push({ model, method, args, kwargs, settings });
      if (method === "formatted_read_group")
        return { groups: [{ state: "done", __extra_domain: [["state", "=", "done"]] }], length: 1 };
      if (method === "formatted_read_grouping_sets")
        return { sets: [{ groups: [{ state: "done", __extra_domain: [["state", "=", "done"]] }] }] };
      if (method === "search") return [1, 2];
      if (method === "search_read") return [{ id: 1, name: "A" }];
      if (method === "search_count") return 2;
      return true;
    }
  };
  const orm = new sdk.ORMManager(client, { context: () => ({ uid: 1, lang: "en_US" }) });
  assert.deepEqual(sdk.x2ManyCommands,
    { CREATE: 0, UPDATE: 1, DELETE: 2, UNLINK: 3, LINK: 4, CLEAR: 5, SET: 6 });
  for (const method of sdk.UPDATE_METHODS)
    assert.ok(typeof method === "string");
  assert.equal(sdk.UPDATE_METHODS.length, 9);

  await orm.silent.call("res.partner", "write", [[1], { name: "A" }], { context: { lang: null } });
  assert.deepEqual(calls[0].settings, { silent: true });
  assert.deepEqual(calls[0].kwargs.context, { uid: 1 });
  await orm.cache({ type: "disk" }).call("res.partner", "read", [[1], ["name"]]);
  assert.deepEqual(calls[1].settings, { cache: { type: "disk" } });

  const bus = new sdk.EventBus();
  bus.on("ACTION_MANAGER:UPDATE", () => {});
  const scoped = sdk.ORMManager.scoped(orm, { abort: () => false });
  await scoped.silent.call("res.partner", "search", [[]]);
  assert.deepEqual(calls[2].settings, { silent: true });
  const aborted = sdk.ORMManager.scoped(orm, { abort: () => true });
  await assert.rejects(() => aborted.call("res.partner", "search", [[]]), /aborted/);
  assert.equal(calls.length, 3);

  const grouped = await orm.formattedReadGroup("res.partner",
    [["active", "=", true]], ["state"], ["__count"]);
  assert.deepEqual(grouped.groups[0].__domain,
    ["&", ["active", "=", true], ["state", "=", "done"]]);
  assert.equal(calls[3].method, "formatted_read_group");
  const sets = await orm.formattedReadGroupingSets("res.partner", [], [["state"]], ["__count"]);
  assert.deepEqual(sets.sets[0].groups[0].__domain, [["state", "=", "done"]]);
  assert.equal(calls[4].method, "formatted_read_grouping_sets");

  await orm.webResequence("todo.task", [1, 2], "sequence", 1);
  assert.equal(calls[5].method, "web_resequence");
  assert.deepEqual(calls[5].args, [[1, 2], "sequence", 1]);
  assert.deepEqual(calls[5].kwargs.specification, {});
  assert.deepEqual(await orm.search("res.partner", [["name", "ilike", "a"]]), [1, 2]);
  assert.equal(calls[6].method, "search");
  assert.deepEqual(await orm.searchRead("res.partner", [["name", "ilike", "a"]], ["name"]),
    [{ id: 1, name: "A" }]);
  assert.equal(calls[7].method, "search_read");
  assert.equal(await orm.searchCount("res.partner", [["name", "ilike", "a"]]), 2);
  assert.equal(calls[8].method, "search_count");
});

test("JWC-ORM-002 DisplayNames implements Odoo 20 name_service batching, sentinel and invalidation", async () => {
  const sdk = loadSdk();
  const calls = [];
  const client = {
    uid: 1,
    async callKw(model, method, args, kwargs, settings) {
      calls.push({ model, method, args, kwargs, settings });
      return { records: [{ id: 1, display_name: "Alpha" }, { id: 2, display_name: "Beta" }], length: 2 };
    }
  };
  const orm = new sdk.ORMManager(client, { context: () => ({ uid: 1 }) });
  const bus = new sdk.EventBus();
  const names = new sdk.DisplayNames(client, { orm, bus });
  const labels = await names.loadDisplayNames("res.partner", [1, 2, 1, "3"]);
  assert.equal(labels[0], "Alpha");
  assert.equal(labels[1], "Beta");
  assert.equal(labels[2], "Alpha");
  assert.equal(labels[3], sdk.ERROR_INACCESSIBLE_OR_MISSING);
  assert.equal(calls.length, 1, "concurrent ids must batch into one silent web_search_read");
  assert.equal(calls[0].method, "web_search_read");
  assert.deepEqual(calls[0].settings, { silent: true });
  assert.deepEqual(calls[0].args[0], [["id", "in", [1, 2, 3]]]);
  assert.deepEqual(calls[0].kwargs.specification, { display_name: {} });
  assert.deepEqual(calls[0].kwargs.context, { uid: 1, active_test: false });
  assert.deepEqual(await names.loadDisplayNames("res.partner", [1, 2, 3]),
    ["Alpha", "Beta", sdk.ERROR_INACCESSIBLE_OR_MISSING]);
  assert.equal(calls.length, 1, "one Promise must be cached per (model, id)");
  names.addDisplayNames("res.partner", [{ id: 7, display_name: "Seeded" }]);
  assert.deepEqual(await names.loadDisplayNames("res.partner", [7]), ["Seeded"]);
  assert.equal(calls.length, 1);
  bus.emit("ACTION_MANAGER:UPDATE", {});
  assert.equal(names.get("res.partner", 1), null, "ACTION_MANAGER:UPDATE clears the label cache");
  await names.loadDisplayNames("res.partner", [1]);
  assert.equal(calls.length, 2);
  names.clearCache();
  assert.equal(names.get("res.partner", 1), null);
  await assert.rejects(() => names.loadDisplayNames("res.partner", [0]), /Invalid ID/);
  await assert.rejects(() => names.loadDisplayNames("res.partner", ["bad"]), /Invalid ID/);
});
