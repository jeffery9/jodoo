"use strict";
const test = require("node:test");
const assert = require("node:assert/strict");
const { createHarness } = require("./dom-harness");

test("OWS §8.1 NavBar, MenuDropdown and UserMenu class identities are exposed", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const document = h.document;
  assert.equal(typeof runtime.NavBar, "function");
  assert.equal(typeof runtime.MenuDropdown, "function");
  assert.equal(typeof runtime.UserMenu, "function");
  assert.equal(runtime.NavBar.template, "web.NavBar");
  assert.equal(runtime.MenuDropdown.template, "web.MenuDropdown");
  assert.equal(runtime.UserMenu.template, "web.UserMenu");
  assert.ok(document.querySelector('.o_main_navbar [data-shell-surface="chrome.navbar"]')
    || document.querySelector('[data-shell-surface="chrome.navbar"]'));
  assert.ok(document.getElementById("systray"), "navbar must provide a systray outlet");
  assert.equal(sdk.registry.category("systray").get("web.user_menu").Component, runtime.UserMenu);
  assert.equal(sdk.registry.category("systray").getEntries()[0][0], "web.user_menu");
});

test("OWS §8.1 canonical Registry orders by sequence and emits UPDATE events", () => {
  const h = createHarness({ deferApp: true });
  const reg = h.sandbox.jodooSDK.registry.category("systray");
  const events = [];
  const unsubscribe = reg.addEventListener("UPDATE", (e) => events.push(e.type));
  reg.add("alpha", { label: "A" }, { sequence: 40 });
  reg.add("beta", { label: "B" }, { sequence: 10 });
  assert.deepEqual(Array.from(reg.getEntries(), ([k]) => k),
    ["web.user_menu", "beta", "alpha", "web.company_switcher"]);
  assert.deepEqual(Array.from(reg.getAll(), (v) => v.label), [undefined, "B", "A", undefined]);
  assert.equal(events.length, 2);
  reg.remove("beta");
  assert.equal(events.length, 3);
  unsubscribe();
  reg.add("gamma", {}, { sequence: 5 });
  assert.equal(events.length, 3);
});

test("OWS NavBar consumes systray with isDisplayed guard and reversed sequence order", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const systray = sdk.registry.category("systray");
  class Probe extends runtime.Component {
    html() { return '<span class="probe">' + escapeHtml(this.props.item.key) + "</span>"; }
  }
  function escapeHtml(v) { return runtime.escapeHtml(v); }
  systray.add("visible.first", { Component: Probe, isDisplayed: () => true }, { sequence: 10 });
  systray.add("hidden.item", { Component: Probe, isDisplayed: () => false }, { sequence: 20 });
  systray.add("throwing.item", { Component: Probe, isDisplayed: () => { throw new Error("boom"); } },
    { sequence: 30 });
  systray.add("visible.last", { Component: Probe }, { sequence: 40 });

  const bar = new runtime.NavBar({}, { services: h.sdk.services });
  assert.deepEqual(Array.from(bar.systrayItems, (i) => i.key),
    ["visible.last", "visible.first", "web.user_menu"]);
  bar.systrayItems = []; // Odoo compatibility setter must be a no-op
  assert.equal(bar.systrayItems.length, 3);
});

test("OWS UserMenu consumes user_menuitems factories filtered by show and sorted by sequence", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const items = sdk.registry.category("user_menuitems");
  items.add("hidden", () => ({ type: "component", label: "Hidden", show: () => false }), { sequence: 5 });
  items.add("late", () => ({ type: "component", label: "Late" }), { sequence: 200 });
  const menu = new runtime.UserMenu({}, { services: sdk.services });
  assert.deepEqual(Array.from(menu.getElements(), (i) => (i.contentComponent || i).label),
    ["My Profile", "Late", "About"]);
  assert.ok(menu.html().includes('data-action="my-profile"'));
  assert.ok(menu.html().includes('data-action="about"'));
  assert.ok(menu.html().includes(">My Profile<"));
  assert.ok(menu.html().includes(">About<"));
});

test("web.UserMenu renders from its QWeb template with escaped item data", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  assert.ok(runtime.templates["web.UserMenu"], "web.UserMenu template must be registered");
  assert.equal(Object.prototype.hasOwnProperty.call(runtime.UserMenu.prototype, "html"), false,
    "UserMenu must render through its template, not an html() override");
  sdk.registry.category("user_menuitems").add("hostile", () => ({
    type: "component", sequence: 99,
    contentComponent: { action: 'x" onclick="evil', label: "<img src=x>" }
  }), { sequence: 99 });
  const markup = new runtime.UserMenu({}, { services: sdk.services }).html();
  assert.ok(markup.includes('data-region="user-menu-items"'));
  assert.ok(markup.includes('class="o_menu_item"'));
  assert.ok(markup.includes('data-action="my-profile"'));
  assert.ok(markup.includes(">My Profile<"));
  assert.ok(markup.includes("&lt;img src=x&gt;"));
  assert.ok(markup.includes("data-action=\"x&quot; onclick=&quot;evil\""));
  assert.ok(!markup.includes("<img"));
});

test("OWS NavBar mounts systray extensions and refreshes on registry UPDATE", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const document = h.document;
  const systray = sdk.registry.category("systray");
  const systrayHost = document.getElementById("systray");
  const userMenuHost = document.querySelector("#user-menu .o_dropdown_menu");
  assert.ok(userMenuHost);
  const bar = new runtime.NavBar({}, { services: sdk.services });
  bar.mount({ systray: systrayHost, userMenu: userMenuHost });
  assert.ok(userMenuHost.innerHTML.includes('data-action="my-profile"'));
  assert.ok(systrayHost.querySelector('[data-systray-key="web.user_menu"]') === null,
    "web.user_menu owns the existing #user-menu outlet");

  systray.add("probe.systray", {
    Component: class extends runtime.Component {
      html() { return '<span class="systray-probe">' + escapeHtml(this.props.item.key) + "</span>"; }
    }
  }, { sequence: 50 });
  function escapeHtml(v) { return runtime.escapeHtml(v); }
  const slot = systrayHost.querySelector('[data-systray-key="probe.systray"]');
  assert.ok(slot, "NavBar must render a slot for a newly registered systray entry");
  assert.ok(slot.innerHTML.includes("probe.systray"), "NavBar must mount the systray component");

  systray.add("probe.second", { Component: class extends runtime.Component {
    html() { return "<span>second</span>"; }
  } }, { sequence: 60 });
  assert.ok(systrayHost.querySelector('[data-systray-key="probe.systray"]').innerHTML
    .includes("probe.systray"), "subsequent registry UPDATE must keep mounted systray components");

  systray.remove("probe.second");
  systray.remove("probe.systray");
  assert.equal(systrayHost.querySelector('[data-systray-key="probe.systray"]'), null);
  bar.unmount();
});

test("Odoo 20 systray renders QWeb slot hosts and composes registry components", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  assert.ok(runtime.templates["web.NavBar"], "web.NavBar QWeb template must be registered");
  assert.ok(runtime.templates["web.MenuDropdown"], "web.MenuDropdown QWeb template must be registered");
  class SystrayProbe extends runtime.Component {
    static get template() { return "web.MenuDropdown"; }
    get label() { return this.props.item.key; }
  }
  sdk.registry.category("systray").add("probe.qweb", {
    Component: SystrayProbe, isDisplayed: () => true
  }, { sequence: 25 });
  const bar = new runtime.NavBar({}, { services: sdk.services });
  bar.mount({ systray: h.document.getElementById("systray"), userMenu: null });
  const slot = h.document.querySelector('#systray [data-slot="systray:probe.qweb"]');
  assert.ok(slot, "NavBar must expose a data-slot host for the systray item");
  assert.ok(slot.textContent.includes("probe.qweb"), "systray component must mount inside its slot");
  bar.unmount();
});

test("About dialog renders release identity from the version info payload", () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const info = {
    product: "jodoo", edition: "community", version: "0.0.1", codename: "",
    server_version: "0.0.1", server_version_info: [0, 0, 1, "final", 0], server_serie: "0.0"
  };
  const props = {
    product: info.product, version: info.server_version, serie: info.server_serie,
    edition: info.edition, codename: info.codename,
    versionInfoText: info.server_version_info.map(String).join("."),
    documentationUrl: sdk.versionInfo.documentationUrl("user", info, "en")
  };
  const markup = new runtime.AboutDialog({}, props).html();
  assert.ok(runtime.templates["web.About"], "web.About template must be registered");
  assert.ok(markup.includes('data-dialog="about"'));
  assert.ok(markup.includes('data-about-version="true">0.0.1<'));
  assert.ok(markup.includes('data-about-serie="true">0.0<'));
  assert.ok(markup.includes('data-about-edition="true">community<'));
  assert.ok(markup.includes('data-about-info="true">0.0.1.final.0<'));
  assert.ok(markup.includes("https://www.odoo.com/documentation/0.0/en/user"));
  assert.equal(sdk.versionInfo.documentationUrl("user", {
    server_version: "19.0", server_version_info: [19, 0, 0, "alpha", 1]
  }, "en"), "https://www.odoo.com/documentation/master/en/user");
  assert.equal(sdk.versionInfo.documentationUrl("user", {
    server_version: "18.0", server_version_info: [18, "0~1", "final", 0]
  }, "fr"), "https://www.odoo.com/documentation/18.0-1/fr/user");
});

test("Odoo 20 systray company switcher renders allowed companies and switches session company", async () => {
  const h = createHarness({ deferApp: true });
  const runtime = h.sandbox.jodooRuntime;
  const sdk = h.sandbox.jodooSDK;
  const entry = sdk.registry.category("systray").get("web.company_switcher");
  assert.equal(typeof runtime.CompanySwitcher, "function");
  assert.equal(runtime.CompanySwitcher.template, "web.CompanySwitcher");
  assert.ok(runtime.templates["web.CompanySwitcher"], "web.CompanySwitcher template must be registered");
  assert.equal(entry.Component, runtime.CompanySwitcher);

  const events = [];
  const fakeBus = { emit: (type, payload) => events.push({ type: type, payload: payload }) };
  const fakeSession = {
    userCompanies: {
      current_company: 1,
      allowed_company_ids: [1],
      allowed_companies: { "1": { id: 1, name: "Alpha" }, "2": { id: 2, name: "Beta" } }
    },
    client: { uid: 1, switchCompany: (id) => Promise.resolve({ uid: 1, company: { id: id } }) },
    applyInfo(payload) { this.userCompanies.current_company = payload.company.id; }
  };
  const env = { services: { get: (name) => name === "session" ? fakeSession : null }, bus: fakeBus };
  assert.equal(entry.isDisplayed(env), true);
  assert.equal(entry.isDisplayed({ services: { get: () => null } }), false);

  const host = h.document.getElementById("systray");
  const switcher = new runtime.CompanySwitcher({}, env);
  switcher.mountInto(host);
  assert.ok(host.textContent.includes("Alpha"), "current company name must be shown");
  const buttons = host.querySelectorAll('[data-action="switch-company"]');
  assert.equal(buttons.length, 2);
  assert.equal(buttons[0].getAttribute("aria-pressed"), "true");
  assert.equal(buttons[1].getAttribute("aria-pressed"), "false");

  buttons[1].click();
  await h.settle(4);
  assert.deepEqual(events.filter((e) => e.type === "company:switched")
    .map((e) => e.payload.company.id), [2]);
  assert.equal(fakeSession.userCompanies.current_company, 2);
  switcher.unmount();
});
