"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");
const { mockBackend } = require("./mocks");

function installFileReader(sandbox) {
  sandbox.FileReader = class FileReader {
    readAsDataURL(file) {
      this.result = "data:" + (file.type || "application/octet-stream") + ";base64," + file._base64;
      if (typeof this.onload === "function") this.onload();
    }
  };
}

test("Attachment SDK validates download URLs and calls /web/content with bound payloads", async () => {
  const h = createHarness({
    deferApp: true,
    onBeforeApp: installFileReader,
    handlers: {
      "/web/content": (entry) => ({
        id: 12, name: entry.body.name, url: "/web/content/12",
        file_size: entry.body.datas.length, uid: entry.params.uid
      }),
      "/web/dataset/search_read": () => ({ records: [
        { id: 12, name: "note.txt", mimetype: "text/plain", file_size: 5 }
      ] })
    }
  });
  const sdk = h.sdk;
  assert.equal(sdk.Attachment.downloadUrl(42), "/web/content/42");
  assert.equal(sdk.Attachment.downloadUrl(" 12 "), "/web/content/12");
  for (const unsafe of [null, "", "0", "-1", "12/../../etc", "12?x=1", "javascript:alert(1)", "abc"])
    assert.equal(sdk.Attachment.downloadUrl(unsafe), null, "unsafe id must be rejected: " + unsafe);

  const client = new sdk.RPCClient({ uid: 1 });
  const manager = new sdk.AttachmentManager(client);
  assert.throws(() => manager.upload("res.partner", 7, "", "aGVsbG8="), /name is required/);
  assert.throws(() => manager.upload("res.partner", 7, "note.txt", ""), /base64 datas are required/);

  const created = await manager.upload("res.partner", 7, "note.txt", "aGVsbG8=", "text/plain");
  assert.equal(created.id, 12);
  assert.equal(created.url, "/web/content/12");
  assert.equal(created.uid, "1");
  const upload = h.calls.find((c) => c.route === "/web/content");
  assert.equal(upload.method, "POST");
  assert.equal(upload.body.name, "note.txt");
  assert.equal(upload.body.res_model, "res.partner");
  assert.equal(upload.body.res_id, 7);
  assert.equal(upload.body.datas, "aGVsbG8=");
  assert.equal(upload.body.mimetype, "text/plain");

  const rows = await manager.list("res.partner", 7);
  assert.equal(rows.length, 1);
  assert.equal(rows[0].name, "note.txt");
  const list = h.calls.find((c) => c.route === "/web/dataset/search_read");
  assert.deepEqual(JSON.parse(list.params.domain),
    [["res_model", "=", "res.partner"], ["res_id", "=", 7]]);

  const fromFile = await manager.uploadFile("res.partner", 7,
    { name: "file.txt", type: "text/plain", _base64: "d29ybGQ=" });
  assert.equal(fromFile.name, "file.txt");
  const uploads = h.calls.filter((c) => c.route === "/web/content");
  assert.equal(uploads.length, 2);
  assert.equal(uploads[1].body.datas, "d29ybGQ=");
  assert.equal(manager.downloadUrl(12), "/web/content/12");
});

test("FormView shows safe attachment download links and refreshes after an upload", async () => {
  const backend = mockBackend();
  const h = createHarness({
    deferApp: true,
    onBeforeApp: installFileReader,
    handlers: {
      "/web/content": (entry) => ({
        id: 13, name: entry.body.name, url: "/web/content/13", file_size: 5
      }),
      "/web/dataset/search_read": (entry) => {
        const domain = entry.params.domain ? JSON.parse(entry.params.domain) : [];
        if (Array.isArray(domain) && domain.some((leaf) =>
          Array.isArray(leaf) && leaf[0] === "res_model"))
          return { records: [
            { id: 13, name: "report.txt", mimetype: "text/plain", file_size: 5 },
            { id: "javascript:alert(1)", name: "evil.txt", mimetype: "text/plain" }
          ] };
        return { records: [{ id: 7, name: "Acme", state: "todo" }] };
      }
    }
  });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const bus = new sdk.EventBus();
  const services = new sdk.services.constructor();
  services.register("bus", () => bus);
  services.register("session", () => ({ uid: 1 }));
  const client = new sdk.RPCClient({ uid: 1 });
  services.register("onchange", () => new sdk.OnchangeManager(client, { bus }));
  const notifications = [];
  bus.on("notify", (p) => notifications.push(p));

  const dataset = {
    searchRead: (model, domain, fields, sort, limit, offset) =>
      client.request("/web/dataset/search_read", {
        model: model, domain: sdk.Domain.toRPC(sdk.Domain.parse(domain || [])),
        fields: sdk.RPCClient.list(fields), sort: sort, limit: limit,
        offset: offset, uid: 1
      })
  };
  const form = new runtime.FormView({
    model: "res.partner", resId: 7,
    client: client,
    dataset: dataset,
    fields: backend["/web/dataset/load_views"].fields,
    irByType: backend["/web/dataset/load_views"].views
  }, services);
  form.mount(h.byId("content"));
  await h.settle(12);

  const panel = h.byId("content").querySelector(".o_attachments");
  assert.ok(panel, "attachment panel must render in inline form sheet");
  const links = panel.querySelectorAll(".o_attachment_list a");
  assert.equal(links.length, 1, "unsafe attachment ids must be skipped");
  assert.equal(links[0].getAttribute("href"), "/web/content/13");
  assert.equal(links[0].textContent, "report.txt");

  const input = panel.querySelector("[data-action='attachment-upload']");
  assert.ok(input, "upload input must be present");
  input.files = [{ name: "report.txt", type: "text/plain", _base64: "aGVsbG8=" }];
  input.dispatch("change");
  await h.settle(12);

  const posts = h.calls.filter((c) => c.route === "/web/content" && c.method === "POST");
  assert.equal(posts.length, 1);
  assert.equal(posts[0].body.name, "report.txt");
  assert.equal(posts[0].body.datas, "aGVsbG8=");
  assert.equal(posts[0].body.res_model, "res.partner");
  assert.equal(posts[0].body.res_id, 7);
  assert.equal(notifications.some((n) => n.message === "Attached" && n.level === "ok"), true);
  form.unmount();
});

test("FormView chatter renders escaped tracked notifications and posts comments via message_post", async () => {
  const backend = mockBackend();
  const h = createHarness({
    deferApp: true,
    handlers: {
      "/web/dataset/search_read": (entry) => {
        const domain = entry.params.domain ? JSON.parse(entry.params.domain) : [];
        if (Array.isArray(domain) && domain.some((leaf) =>
          Array.isArray(leaf) && leaf[0] === "res_model"))
          return { records: [] };
        return { records: [{ id: 7, name: "Acme", state: "todo" }], chatter: true };
      },
      "/web/dataset/call_kw": (entry) => {
        assert.equal(entry.body.model, "mail.message");
        assert.equal(entry.body.method, "search_read");
        return [
          { id: 1, subject: "state changed", body: "state: open -> done",
            message_type: "notification", tracked_field: "state",
            old_value: "open", new_value: "done" },
          { id: 2, body: "<img src=x onerror=alert(1)>", message_type: "comment" }
        ];
      },
      "/jsonrpc": (entry) => ({ result: [3] })
    }
  });
  const sdk = h.sdk;
  const runtime = h.sandbox.jodooRuntime;
  const services = new sdk.services.constructor();
  const bus = new sdk.EventBus();
  services.register("bus", () => bus);
  services.register("session", () => ({ uid: 1 }));
  const client = new sdk.RPCClient({ uid: 1 });
  services.register("onchange", () => new sdk.OnchangeManager(client, { bus }));
  const dataset = {
    searchRead: (model, domain, fields, sort, limit, offset) =>
      client.request("/web/dataset/search_read", {
        model: model, domain: sdk.Domain.toRPC(sdk.Domain.parse(domain || [])),
        fields: sdk.RPCClient.list(fields), sort: sort, limit: limit,
        offset: offset, uid: 1
      })
  };
  const form = new runtime.FormView({
    model: "res.partner", resId: 7, client, dataset,
    fields: backend["/web/dataset/load_views"].fields,
    irByType: backend["/web/dataset/load_views"].views
  }, services);
  form.mount(h.byId("content"));
  await h.settle(12);

  const panel = h.byId("content").querySelector(".o_chatter");
  assert.ok(panel, "chatter panel must render for mail.thread models");
  assert.equal(h.calls.filter((c) => c.route.startsWith("/web/dataset/call_kw/")).length, 1);
  const messages = panel.querySelectorAll(".o_chatter_message");
  assert.equal(messages.length, 2);
  assert.equal(messages[0].querySelector(".o_chatter_tracked").textContent,
    "state: open → done");
  assert.equal(panel.querySelectorAll("img").length, 0, "chatter bodies must be escaped");
  assert.ok(panel.textContent.includes("<img src=x onerror=alert(1)>"));

  const composer = panel.querySelector("[data-action='chatter-body']");
  composer.value = "We are on it";
  composer.dispatch("input");
  panel.querySelector("[data-action='chatter-post']").dispatch("click");
  await h.settle(12);
  const posts = h.calls.filter((c) => c.route === "/jsonrpc"
    && c.body && c.body.params && c.body.params.method === "message_post");
  assert.equal(posts.length, 1);
  assert.equal(posts[0].body.params.model, "res.partner");
  assert.deepEqual(posts[0].body.params.args[0], [7]);
  assert.equal(posts[0].body.params.args[1], "We are on it");
  assert.equal(composer.value, "");
});
